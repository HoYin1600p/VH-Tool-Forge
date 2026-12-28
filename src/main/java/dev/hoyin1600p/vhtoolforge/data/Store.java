package dev.hoyin1600p.vhtoolforge.data;

import com.google.gson.JsonParseException;
import dev.hoyin1600p.vhtoolforge.VHToolForge;
import dev.hoyin1600p.vhtoolforge.model.Jewel;
import dev.hoyin1600p.vhtoolforge.model.Settings;
import dev.hoyin1600p.vhtoolforge.model.Source;
import dev.hoyin1600p.vhtoolforge.model.SourceKeys;
import dev.hoyin1600p.vhtoolforge.pack.PackConfig;
import dev.hoyin1600p.vhtoolforge.util.JsonUtil;
import dev.hoyin1600p.vhtoolforge.util.ModPaths;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Everything the mod remembers for one world or server: the planner settings, scanned storages,
 * the jewels found in them, and which planned jewels are already in the backpack.
 * Kept locally in {@code config/vhtoolforge/data/<world>.json}.
 */
public final class Store {
    public static final int CURRENT_SCHEMA = 3;
    static final String UNREADABLE_LEVEL_NAME = "\0UNREADABLE";
    private static final long SAVE_DEBOUNCE_MS = 1500L;
    private static final long SAVE_RETRY_MS = 10_000L;
    private static volatile Predicate<Jewel> reparser = j -> false;

    /** Installs the SNBT reparser used during schema migration (default returns false). */
    public static void configureReparser(Predicate<Jewel> fn) {
        reparser = fn != null ? fn : j -> false;
    }

    public int schemaVersion;
    public String worldId;
    public Settings settings = new Settings();
    public List<Source> sources = new ArrayList<>();
    public List<Jewel> jewels = new ArrayList<>();
    /**
     * The plan being collected. Locked when collecting starts, so jewels leaving storage
     * do not change it mid-way. Null when no plan is locked.
     */
    public List<Jewel> plan;
    /** Active player UUID when {@link #plan} was locked (used to isolate plans on multiplayer). */
    public String planOwnerUuid;
    public Set<String> collected = new LinkedHashSet<>();
    /** Planned jewel ids whose deposit was interrupted in flight; skipped by {@link #toCollect} until replanned. */
    public Set<String> uncertainCollected = new LinkedHashSet<>();

    public transient boolean needsRescan;
    public transient boolean loadFailed;
    public transient String loadError;
    private transient boolean dirty;
    private transient long dirtySince;
    private transient long nextRetryAt;
    private transient long revision;
    private transient Path pendingLegacyRetirement;

    enum FilePresence { MISSING, PRESENT, UNREADABLE }

    record SpResolution(String key, boolean ambiguousLegacy, int plainVer, boolean plainChecked) {}

    private record LoadSource(Path path, boolean usingLegacy, Store blocked) {}

    private transient String worldKey;
    private static final Map<String, Store> PENDING_UNSAVED = new HashMap<>();
    private static Store current;
    private static Object cachedSpServer;
    private static SpResolution cachedSpRes;

    /** The store for the world the player is in now (loaded on first use, switched when the world changes). */
    public static Store get() {
        String key = worldKey();
        if (current == null || !key.equals(current.worldKey)) {
            if (current != null) {
                current.flushBeforeUnload();
                retainIfUnsaved(current);
                PackConfig.invalidate();
            }
            Store pending = PENDING_UNSAVED.get(key);
            current = pending != null ? pending : load(key);
        }
        return current;
    }

    /** True if any unloaded/switched-away world store still has unsaved changes waiting for retry. */
    static boolean hasPendingUnsaved() {
        return !PENDING_UNSAVED.isEmpty();
    }

    /** Returns the active player's UUID string, or null when Minecraft/player is unavailable (e.g. unit tests). */
    public static String activePlayerUuid() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.player != null && mc.player.getUUID() != null) {
                return mc.player.getUUID().toString();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** Returns this store's world key (may be null for unsaved synthetic test instances). */
    public String getWorldKey() {
        return worldKey;
    }

    /** Retains a dirty, non-load-failed store so it can be retried after disconnect or world switch. */
    public static void retainIfUnsaved(Store s) {
        if (s != null && s.dirty && !s.loadFailed && s.worldKey != null) {
            PENDING_UNSAVED.put(s.worldKey, s);
        }
    }

    /** Flushes the currently loaded store, if any, without resolving or loading a world store. */
    public static void flushCurrent() {
        if (current != null) {
            current.flushBeforeUnload();
        }
    }

    /** Flushes and drops the currently loaded store and cached pack config so reconnect reloads fresh state. */
    public static void unloadCurrent() {
        if (current != null) {
            current.flushBeforeUnload();
            retainIfUnsaved(current);
            current = null;
        }
        cachedSpServer = null;
        cachedSpRes = null;
        PackConfig.invalidate();
    }

    static void unloadCurrentTo(Path f) {
        if (current != null) {
            current.flushBeforeUnloadTo(f);
            retainIfUnsaved(current);
            current = null;
        }
        cachedSpServer = null;
        cachedSpRes = null;
        PackConfig.invalidate();
    }

    static Store pendingUnsaved(String key) {
        return PENDING_UNSAVED.get(key);
    }

    /** Retries saving any unloaded or switched-away dirty stores whose retry backoff has elapsed. */
    public static void retryPendingUnsaved() {
        if (PENDING_UNSAVED.isEmpty()) return;
        for (Store s : new ArrayList<>(PENDING_UNSAVED.values())) {
            if (s != null && !s.loadFailed) {
                s.flushIfDue();
            }
        }
    }

    static void retryPendingUnsavedTo(Path f) {
        if (PENDING_UNSAVED.isEmpty()) return;
        for (Store s : new ArrayList<>(PENDING_UNSAVED.values())) {
            if (s != null && !s.loadFailed) {
                s.flushIfDueTo(f);
            }
        }
    }

    static void makeRetryDueForTest(Store s) {
        s.dirtySince = 0L;
        s.nextRetryAt = 0L;
    }

    static void clearPendingUnsavedForTest() {
        PENDING_UNSAVED.clear();
    }

    static Store currentForTest() {
        return current;
    }

    static void setCurrentForTest(Store s) {
        current = s;
    }

    private static String worldKey() {
        Minecraft mc = Minecraft.getInstance();
        ServerData server = mc.getCurrentServer();
        if (server != null) {
            cachedSpServer = null;
            cachedSpRes = null;
            return WorldKeyResolver.multiplayerWorldKey(ModPaths.dataDir(), server.ip);
        }
        Object sp = mc.getSingleplayerServer();
        if (sp != null) {
            if (sp == cachedSpServer && cachedSpRes != null) return cachedSpRes.key();
            Path root = mc.getSingleplayerServer().getWorldPath(LevelResource.ROOT).normalize();
            Path fileName = root.getFileName();
            String levelName = mc.getSingleplayerServer().getWorldData().getLevelName();
            String folder = fileName != null ? fileName.toString() : levelName;
            SpResolution res = WorldKeyResolver.resolveSingleplayerKey(ModPaths.dataDir(), root.getParent(),
                    levelName, folder, WorldKeyResolver::readLevelDatName);
            cachedSpServer = sp;
            cachedSpRes = res;
            return res.key();
        }
        cachedSpServer = null;
        cachedSpRes = null;
        return "unknown";
    }

    static String multiplayerWorldKey(Path dataDir, String serverIp) {
        return WorldKeyResolver.multiplayerWorldKey(dataDir, serverIp);
    }

    static FilePresence probeFile(Path p) {
        return WorldKeyResolver.probeFile(p);
    }

    static String singleplayerWorldKey(Path dataDir, Path savesDir, String levelName, String folder) {
        return WorldKeyResolver.singleplayerWorldKey(dataDir, savesDir, levelName, folder,
                WorldKeyResolver::readLevelDatName);
    }

    static String singleplayerWorldKey(Path dataDir, Path savesDir, String levelName, String folder,
                                       Function<Path, String> levelNameReader) {
        return WorldKeyResolver.singleplayerWorldKey(dataDir, savesDir, levelName, folder, levelNameReader);
    }

    static SpResolution resolveSingleplayerKey(Path dataDir, Path savesDir, String levelName, String folder,
                                               Function<Path, String> levelNameReader) {
        return WorldKeyResolver.resolveSingleplayerKey(dataDir, savesDir, levelName, folder, levelNameReader);
    }

    static boolean isAmbiguousLegacy(Path savesDir, String levelName, String currentFolder) {
        return WorldKeyResolver.isAmbiguousLegacy(savesDir, levelName, currentFolder,
                WorldKeyResolver::readLevelDatName);
    }

    static boolean isAmbiguousLegacy(Path savesDir, String levelName, String currentFolder,
                                     Function<Path, String> levelNameReader) {
        return WorldKeyResolver.isAmbiguousLegacy(savesDir, levelName, currentFolder, levelNameReader);
    }

    static String readLevelDatName(Path worldDir, Function<Path, String> singleDatReader) {
        return WorldKeyResolver.readLevelDatName(worldDir, singleDatReader);
    }

    private static Path file(String key) {
        return ModPaths.dataDir().resolve(key + ".json");
    }

    private static Store load(String key) {
        Store pending = PENDING_UNSAVED.get(key);
        if (pending != null) return pending;
        Path f = file(key);
        Minecraft mc = Minecraft.getInstance();
        var server = mc.getCurrentServer();
        if (server != null) {
            String raw = server.ip == null ? "" : server.ip;
            String safe = WorldKeyResolver.sanitize(raw);
            Path legacyPlain = safe.equals(raw) ? null : file(SourceKeys.SERVER_PREFIX + safe);
            return loadMultiplayer(f, legacyPlain, key, reparser);
        }
        var sp = mc.getSingleplayerServer();
        if (sp == null) {
            return loadFrom(f, null, key, reparser, false);
        }
        String levelName = sp.getWorldData().getLevelName();
        Path root = sp.getWorldPath(LevelResource.ROOT).normalize();
        Path folderPath = root.getFileName();
        String folder = folderPath != null ? folderPath.toString() : levelName;
        Path candidateLegacy = file(SourceKeys.LOCAL_PREFIX + WorldKeyResolver.sanitize(levelName));
        if (sp == cachedSpServer && cachedSpRes != null && key.equals(cachedSpRes.key())) {
            return loadFromCachedResolution(cachedSpRes, f, root.getParent(), levelName, folder, key,
                    candidateLegacy, reparser, WorldKeyResolver::readLevelDatName);
        }
        return loadSingleplayer(f, root.getParent(), levelName, folder, key,
                candidateLegacy, reparser, WorldKeyResolver::readLevelDatName);
    }

    static Store loadMultiplayer(Path f, Path legacyPlain, String key, Predicate<Jewel> reparsed) {
        Path legacy = null;
        if (probeFile(f) == FilePresence.MISSING && legacyPlain != null && !legacyPlain.equals(f)
                && probeFile(legacyPlain) == FilePresence.PRESENT) {
            int ver = WorldKeyResolver.readSchemaVersion(legacyPlain);
            if (ver == 0 || ver == 1) {
                legacy = legacyPlain;
            }
        }
        return loadFrom(f, legacy, key, reparsed, false);
    }

    static Store loadFromCachedResolution(SpResolution res, Path f, Path savesDir, String levelName, String folder,
                                          String key, Path candidateLegacy, Predicate<Jewel> reparsed,
                                          Function<Path, String> levelNameReader) {
        if (!res.plainChecked()) {
            return loadSingleplayer(f, savesDir, levelName, folder, key, candidateLegacy, reparsed, levelNameReader);
        }
        int ver = res.plainVer();
        if (ver >= 2 || ver < 0) {
            return loadFrom(f, null, key, reparsed, false);
        }
        if (res.ambiguousLegacy()) {
            return loadFrom(f, null, key, reparsed, true);
        }
        return loadFrom(f, candidateLegacy, key, reparsed, false);
    }

    static Store loadSingleplayer(Path f, Path savesDir, String levelName, String folder, String key,
                                  Path candidateLegacy, Predicate<Jewel> reparsed,
                                  Function<Path, String> levelNameReader) {
        FilePresence fP = probeFile(f);
        if (fP == FilePresence.UNREADABLE) {
            return writeProtected(key, "Unreadable store file: " + f);
        }
        if (fP == FilePresence.PRESENT) {
            int ver = WorldKeyResolver.readSchemaVersion(f);
            if (ver >= 2 || ver < 0) {
                return loadFrom(f, null, key, reparsed, false);
            }
        }
        boolean ambiguous = folder != null && savesDir != null
                && isAmbiguousLegacy(savesDir, levelName, folder, levelNameReader);
        Path legacy = ambiguous ? null : candidateLegacy;
        return loadFrom(f, legacy, key, reparsed, ambiguous);
    }

    static Store loadFrom(Path f, Path legacy, String key, Predicate<Jewel> reparsed) {
        return loadFrom(f, legacy, key, reparsed, false);
    }

    static Store loadFrom(Path f, Path legacy, String key, Predicate<Jewel> reparsed, boolean ambiguousLegacy) {
        LoadSource ls = resolveLoadSource(f, legacy, key, ambiguousLegacy);
        if (ls.blocked() != null) return ls.blocked();
        if (ls.path() == null) return newStore(key);

        Store s = readStoreJson(ls.path(), f, key);
        if (s.loadFailed) return s;

        Store rejected = checkLoadedSchema(s, ls.path(), key, ls.usingLegacy(), ambiguousLegacy);
        if (rejected != null) return rejected;

        s.worldKey = key;
        s.worldId = key;
        StoreMigration.validateAndSanitize(s);
        if (s.schemaVersion < CURRENT_SCHEMA) {
            applySchemaMigration(s, ls.path(), f, legacy, ls.usingLegacy(), reparsed);
        } else {
            s.needsRescan = s.hasSourcesNeedingRescan();
        }
        return s;
    }

    private static LoadSource resolveLoadSource(Path f, Path legacy, String key, boolean ambiguousLegacy) {
        FilePresence fP = probeFile(f);
        if (fP == FilePresence.UNREADABLE) {
            return new LoadSource(null, false, writeProtected(key, "Unreadable store file: " + f));
        }
        FilePresence legacyP = (!ambiguousLegacy && fP == FilePresence.MISSING && legacy != null && !legacy.equals(f))
                ? probeFile(legacy) : FilePresence.MISSING;
        if (legacyP == FilePresence.UNREADABLE) {
            return new LoadSource(null, false, writeProtected(key, "Unreadable legacy store file: " + legacy));
        }
        boolean usingLegacy = legacyP == FilePresence.PRESENT;
        Path source = fP == FilePresence.PRESENT ? f : (usingLegacy ? legacy : null);
        return new LoadSource(source, usingLegacy, null);
    }

    private static Store readStoreJson(Path source, Path f, String key) {
        try (Reader r = Files.newBufferedReader(source, StandardCharsets.UTF_8)) {
            Store s = JsonUtil.PRETTY_GSON.fromJson(r, Store.class);
            if (s == null) throw new JsonParseException("Empty store file");
            return s;
        } catch (Exception e) {
            VHToolForge.LOG.error("Could not read {}; starting empty", source, e);
            backupCorrupt(source, f);
            Store empty = newStore(key);
            empty.loadFailed = true;
            empty.loadError = e.getMessage() != null ? e.getMessage() : e.toString();
            return empty;
        }
    }

    private static void backupCorrupt(Path source, Path f) {
        try {
            if (f.getParent() != null) Files.createDirectories(f.getParent());
            Files.copy(source, f.resolveSibling(f.getFileName() + ".corrupt-" + System.currentTimeMillis()),
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException copyEx) {
            VHToolForge.LOG.warn("Could not back up corrupt store {}", source, copyEx);
        }
    }

    private static Store checkLoadedSchema(Store s, Path source, String key,
                                           boolean usingLegacy, boolean ambiguousLegacy) {
        // Legacy filename fallback is strictly for v1 stores; never claim another world's v2+ store.
        if (usingLegacy && s.schemaVersion >= 2) return newStore(key);
        // When sibling worlds collide on the legacy filename, never migrate or overwrite a v1 file in place.
        if (ambiguousLegacy && s.schemaVersion < 2) {
            VHToolForge.LOG.warn("Skipping ambiguous legacy v1 store {} for key {}", source, key);
            return writeProtected(key, "Ambiguous legacy v1 store preserved untouched.");
        }
        if (s.schemaVersion < 0) {
            VHToolForge.LOG.warn("Invalid negative store schema v{} in {}; refusing to overwrite",
                    s.schemaVersion, source);
            return writeProtected(key, "Invalid negative store schema version " + s.schemaVersion);
        }
        if (s.schemaVersion > CURRENT_SCHEMA) {
            VHToolForge.LOG.warn("Unsupported newer store schema v{} in {} (supported up to v{}); refusing to overwrite",
                    s.schemaVersion, source, CURRENT_SCHEMA);
            return writeProtected(key, "Unsupported newer store schema v" + s.schemaVersion
                    + " (supported up to v" + CURRENT_SCHEMA + ").");
        }
        return null;
    }

    private static void applySchemaMigration(Store s, Path source, Path f, Path legacy,
                                             boolean usingLegacy, Predicate<Jewel> reparsed) {
        try {
            if (f.getParent() != null) Files.createDirectories(f.getParent());
            String bakSuffix = ".v" + (s.schemaVersion <= 1 ? 1 : s.schemaVersion) + ".bak";
            Files.copy(source, f.resolveSibling(f.getFileName() + bakSuffix), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            VHToolForge.LOG.warn("Could not back up pre-migration store {}", source, e);
        }
        if (!StoreMigration.migrate(s, reparsed)) return;
        boolean saved = s.saveTo(f);
        if (usingLegacy && (!saved || !retireLegacy(legacy))) {
            s.pendingLegacyRetirement = legacy;
        }
    }

    private static boolean retireLegacy(Path legacy) {
        if (legacy == null || !Files.exists(legacy)) return true;
        try {
            Files.move(legacy, legacy.resolveSibling(legacy.getFileName() + ".migrated-v1"),
                    StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException e) {
            VHToolForge.LOG.warn("Could not retire migrated legacy store {}", legacy, e);
            return false;
        }
    }

    private static Store writeProtected(String key, String reason) {
        Store blocked = newStore(key);
        blocked.loadFailed = true;
        blocked.loadError = reason;
        return blocked;
    }

    private static Store newStore(String key) {
        Store s = new Store();
        s.schemaVersion = CURRENT_SCHEMA;
        s.worldKey = key;
        s.worldId = key;
        StoreMigration.ensureCollections(s);
        return s;
    }

    /** Migrates a deserialized store to {@link #CURRENT_SCHEMA}; returns true if any migration ran. */
    public static boolean migrate(Store s, Predicate<Jewel> reparsed) {
        return StoreMigration.migrate(s, reparsed);
    }

    /** True if {@code label} matches a known English/localized vanilla Ender Chest display name. */
    public static boolean isLegacyEnderChestLabel(String label) {
        return StoreMigration.isLegacyEnderChestLabel(label);
    }

    /** True if any active scanned source still needs a rescan after migration. */
    public boolean hasSourcesNeedingRescan() {
        for (Source src : sources) {
            if (src != null && src.needsRescan) {
                if (!src.enabled && SourceKeys.isLegacyAmbiguousKey(src.key)) continue;
                return true;
            }
        }
        return false;
    }

    /** Marks the store as needing a debounced save. */
    public void markDirty() {
        if (loadFailed) return;
        if (!dirty) {
            dirty = true;
            dirtySince = System.currentTimeMillis();
        }
    }

    /** Monotonically incremented whenever scanned source data changes. */
    public long revision() {
        return revision;
    }

    /** Performs one immediate best-effort save if dirty and not load-failed; returns true if no unsaved state remains. */
    public boolean flushBeforeUnload() {
        if (loadFailed) return false;
        if (!dirty) return true;
        return saveTo(file(worldKey));
    }

    boolean flushBeforeUnloadTo(Path f) {
        if (loadFailed) return false;
        if (!dirty) return true;
        return saveTo(f);
    }

    /** Saves the store if {@link #markDirty()} was called at least {@link #SAVE_DEBOUNCE_MS} ago. */
    public void flushIfDue() {
        if (loadFailed) return;
        if (shouldFlush()) save();
    }

    void flushIfDueTo(Path f) {
        if (loadFailed) return;
        if (shouldFlush()) saveTo(f);
    }

    boolean shouldFlush() {
        long now = System.currentTimeMillis();
        return dirty && now - dirtySince >= SAVE_DEBOUNCE_MS && now >= nextRetryAt;
    }

    boolean isDirty() {
        return dirty;
    }

    long nextRetryAt() {
        return nextRetryAt;
    }

    /** Writes the store to its world's JSON file, through a temporary file so a crash cannot leave half a file. */
    public void save() {
        if (loadFailed) {
            VHToolForge.LOG.warn("Refusing to overwrite {} after failed load ({})", worldKey, loadError);
            return;
        }
        saveTo(file(worldKey));
    }

    boolean saveTo(Path f) {
        if (loadFailed) {
            VHToolForge.LOG.warn("Refusing to overwrite {} after failed load ({})", f, loadError);
            return false;
        }
        if (worldKey != null) worldId = worldKey;
        try {
            if (f.getParent() != null) Files.createDirectories(f.getParent());
            if (Files.isRegularFile(f)) {
                try {
                    Files.copy(f, f.resolveSibling(f.getFileName() + ".bak"), StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException ignored) {
                }
            }
            Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                JsonUtil.PRETTY_GSON.toJson(this, w);
            }
            try {
                Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
            }
            dirty = false;
            nextRetryAt = 0L;
            if (worldKey != null && PENDING_UNSAVED.get(worldKey) == this) {
                PENDING_UNSAVED.remove(worldKey);
            }
            if (pendingLegacyRetirement != null && retireLegacy(pendingLegacyRetirement)) {
                pendingLegacyRetirement = null;
            }
            return true;
        } catch (Exception e) {
            long now = System.currentTimeMillis();
            dirty = true;
            dirtySince = now;
            nextRetryAt = now + SAVE_RETRY_MS;
            VHToolForge.LOG.error("Could not save {}", f, e);
            return false;
        }
    }

    /** The scanned storage with this key, or null. */
    public Source source(String key) {
        if (key == null) return null;
        for (Source s : sources) if (s != null && key.equals(s.key)) return s;
        return null;
    }

    void replaceSourceTo(Source src, List<Jewel> found, Path f) {
        replaceSourceKeysTo(src, found, Collections.emptyList(), f);
    }

    /** Replaces a storage (and any legacy/duplicate alias keys) with a fresh scan. */
    public void replaceSourceKeys(Source src, List<Jewel> found, Collection<String> aliasKeys) {
        replaceSourceKeysTo(src, found, aliasKeys, false, file(worldKey));
    }

    /** Replaces a storage (and any alias keys) with a fresh scan, optionally forcing it disabled. */
    public void replaceSourceKeys(Source src, List<Jewel> found, Collection<String> aliasKeys, boolean forceDisabled) {
        replaceSourceKeysTo(src, found, aliasKeys, forceDisabled, file(worldKey));
    }

    void replaceSourceKeysTo(Source src, List<Jewel> found, Collection<String> aliasKeys, Path f) {
        replaceSourceKeysTo(src, found, aliasKeys, false, f);
    }

    void replaceSourceKeysTo(Source src, List<Jewel> found, Collection<String> aliasKeys, boolean forceDisabled, Path f) {
        replaceSourceKeysTo(src, found, aliasKeys, forceDisabled, f, activePlayerUuid());
    }

    void replaceSourceKeysTo(Source src, List<Jewel> found, Collection<String> aliasKeys, boolean forceDisabled,
                             Path f, String activeUuid) {
        Set<String> keysToRemove = new LinkedHashSet<>();
        if (src.key != null) keysToRemove.add(src.key);
        if (aliasKeys != null) {
            for (String alias : aliasKeys) {
                if (alias != null) keysToRemove.add(alias);
            }
        }
        Source exactOld = source(src.key);
        if (exactOld != null) {
            src.enabled = exactOld.enabled;
        } else {
            boolean matchedAlias = false;
            boolean anyAliasEnabled = false;
            for (Source s : sources) {
                if (s != null && keysToRemove.contains(s.key)) {
                    matchedAlias = true;
                    if (s.enabled) anyAliasEnabled = true;
                }
            }
            if (matchedAlias) src.enabled = anyAliasEnabled;
        }
        if (forceDisabled) {
            src.enabled = false;
        }
        sources.removeIf(s -> s != null && keysToRemove.contains(s.key));
        src.needsRescan = false;
        src.legacyEnderChecked = true;
        sources.add(src);
        jewels.removeIf(j -> j != null && keysToRemove.contains(j.sourceKey));
        jewels.addAll(found);
        if (plan != null && src.key != null && isPlanOwnedBy(activeUuid)
                && !SourceKeys.isForeignEnderChestKey(src.key, activeUuid)) {
            for (Jewel pj : plan) {
                if (pj != null && pj.sourceKey != null && keysToRemove.contains(pj.sourceKey)) {
                    pj.sourceKey = src.key;
                }
            }
        }
        needsRescan = hasSourcesNeedingRescan();
        revision++;
        saveTo(f);
    }

    /** Removes a storage and the jewels scanned from it. */
    public void forgetSource(String key) {
        sources.removeIf(s -> s != null && key.equals(s.key));
        jewels.removeIf(j -> j != null && key.equals(j.sourceKey));
        needsRescan = hasSourcesNeedingRescan();
        revision++;
        save();
    }

    /** Freezes these jewels as the plan and clears the collected marks. */
    public void lockPlan(List<Jewel> selected) {
        lockPlan(selected, activePlayerUuid());
    }

    /** Freezes these jewels as the plan owned by {@code ownerUuid} and clears the collected marks. */
    public void lockPlan(List<Jewel> selected, String ownerUuid) {
        plan = new ArrayList<>(selected);
        planOwnerUuid = ownerUuid;
        collected.clear();
        uncertainCollected.clear();
        save();
    }

    /** Drops the locked plan and the collected marks. */
    public void unlockPlan() {
        plan = null;
        planOwnerUuid = null;
        collected.clear();
        uncertainCollected.clear();
        save();
    }

    /** True if the locked plan may be collected by {@code playerUuid}; returns false for unowned or foreign plans on {@code server_*}. */
    public boolean isPlanOwnedBy(String playerUuid) {
        String wk = worldKey != null ? worldKey : worldId;
        if (plan == null || wk == null || !wk.startsWith(SourceKeys.SERVER_PREFIX)) {
            return true;
        }
        return planOwnerUuid != null && planOwnerUuid.equals(playerUuid);
    }

    /** True if the locked plan belongs to the active player (returns false for unowned or foreign plans on {@code server_*}). */
    public boolean isPlanOwnedByCurrentPlayer() {
        return isPlanOwnedBy(activePlayerUuid());
    }

    /** Planned jewels in a storage that are not in the backpack yet. */
    public List<Jewel> toCollect(String sourceKey) {
        List<Jewel> out = new ArrayList<>();
        if (plan == null || !isPlanOwnedByCurrentPlayer()) return out;
        Source src = source(sourceKey);
        if (src == null || src.needsRescan) return out;
        for (Jewel j : plan) {
            if (sourceKey.equals(j.sourceKey) && !collected.contains(j.id) && !uncertainCollected.contains(j.id)) {
                out.add(j);
            }
        }
        return out;
    }

    /**
     * Removes the first jewel matching {@code target} by exact id, else by matching {@code sourceKey} and
     * non-null {@code snbt}, else by matching {@code sourceKey} and non-null fingerprint.
     */
    public boolean removeMatchingJewel(Jewel target, Function<Jewel, String> fingerprinter) {
        if (target == null || jewels.isEmpty()) return false;
        if (target.id != null) {
            for (int i = 0; i < jewels.size(); i++) {
                Jewel j = jewels.get(i);
                if (target.id.equals(j.id) && Objects.equals(target.sourceKey, j.sourceKey)) {
                    jewels.remove(i);
                    return true;
                }
            }
        }
        if (target.snbt != null) {
            for (int i = 0; i < jewels.size(); i++) {
                Jewel j = jewels.get(i);
                if (Objects.equals(target.sourceKey, j.sourceKey) && target.snbt.equals(j.snbt)) {
                    jewels.remove(i);
                    return true;
                }
            }
        }
        if (fingerprinter != null) {
            String targetFp = fingerprinter.apply(target);
            if (targetFp != null) {
                for (int i = 0; i < jewels.size(); i++) {
                    Jewel j = jewels.get(i);
                    if (Objects.equals(target.sourceKey, j.sourceKey) && targetFp.equals(fingerprinter.apply(j))) {
                        jewels.remove(i);
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Rolls back a committed deposit batch when the server bounces items back to the cursor late. */
    public void restoreBatch(List<Jewel> batch) {
        if (batch == null || batch.isEmpty()) return;
        for (Jewel j : batch) {
            if (j == null) continue;
            if (j.id != null) collected.remove(j.id);
            boolean present = false;
            if (j.id != null) {
                for (Jewel existing : jewels) {
                    if (j.id.equals(existing.id) && Objects.equals(j.sourceKey, existing.sourceKey)) {
                        present = true;
                        break;
                    }
                }
            }
            if (!present) jewels.add(j);
        }
    }
}
