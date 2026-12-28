package dev.hoyin1600p.vhtoolforge.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import dev.hoyin1600p.vhtoolforge.VHToolForge;
import dev.hoyin1600p.vhtoolforge.model.Jewel;
import dev.hoyin1600p.vhtoolforge.model.Settings;
import dev.hoyin1600p.vhtoolforge.model.Source;
import dev.hoyin1600p.vhtoolforge.pack.PackConfig;
import dev.hoyin1600p.vhtoolforge.scan.JewelReader;
import dev.hoyin1600p.vhtoolforge.util.ModPaths;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.world.level.storage.LevelResource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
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
    private static final long SAVE_DEBOUNCE_MS = 1500L;
    private static final long SAVE_RETRY_MS = 10_000L;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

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
    public static boolean hasPendingUnsaved() {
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
            return multiplayerWorldKey(ModPaths.dataDir(), server.ip);
        }
        Object sp = mc.getSingleplayerServer();
        if (sp != null) {
            if (sp == cachedSpServer && cachedSpRes != null) return cachedSpRes.key();
            Path root = mc.getSingleplayerServer().getWorldPath(LevelResource.ROOT).normalize();
            Path fileName = root.getFileName();
            String levelName = mc.getSingleplayerServer().getWorldData().getLevelName();
            String folder = fileName != null ? fileName.toString() : levelName;
            SpResolution res = resolveSingleplayerKey(ModPaths.dataDir(), root.getParent(), levelName, folder,
                    Store::readLevelDatName);
            cachedSpServer = sp;
            cachedSpRes = res;
            return res.key();
        }
        cachedSpServer = null;
        cachedSpRes = null;
        return "unknown";
    }

    static String multiplayerWorldKey(Path dataDir, String serverIp) {
        String raw = serverIp == null ? "" : serverIp;
        String safe = sanitize(raw);
        String plain = "server_" + safe;
        return safe.equals(raw) ? plain : plain + "_" + sha1Hex8(raw);
    }

    static FilePresence probeFile(Path p) {
        if (p == null) return FilePresence.MISSING;
        try {
            BasicFileAttributes attrs = Files.readAttributes(p, BasicFileAttributes.class);
            return attrs.isRegularFile() ? FilePresence.PRESENT : FilePresence.UNREADABLE;
        } catch (NoSuchFileException e) {
            return FilePresence.MISSING;
        } catch (IOException | SecurityException | UncheckedIOException e) {
            return FilePresence.UNREADABLE;
        }
    }

    /**
     * Resolves a stable single-player store key independently of sibling world folders once a store exists:
     * 1) unsafe folder names or an existing/unreadable hashed file use {@code local_<safe>_<hash8>};
     * 2) an existing schema-2+ or corrupt/unreadable ({@code ver < 0}) plain file keeps {@code local_<safe>}
     *    (so {@code loadFrom} applies {@code loadFailed} protection on corrupt files);
     * 3) an existing schema-0/1 plain file with a display-name mismatch or colliding sibling worlds switches
     *    to {@code local_<safe>_<hash8>} so the legacy v1 file stays untouched;
     * 4) otherwise uses {@code local_<safe>}.
     */
    static String singleplayerWorldKey(Path dataDir, Path savesDir, String levelName, String folder) {
        return resolveSingleplayerKey(dataDir, savesDir, levelName, folder, Store::readLevelDatName).key();
    }

    static String singleplayerWorldKey(Path dataDir, Path savesDir, String levelName, String folder,
                                       Function<Path, String> levelNameReader) {
        return resolveSingleplayerKey(dataDir, savesDir, levelName, folder, levelNameReader).key();
    }

    static SpResolution resolveSingleplayerKey(Path dataDir, Path savesDir, String levelName, String folder,
                                               Function<Path, String> levelNameReader) {
        String safe = sanitize(folder);
        String plainKey = "local_" + safe;
        String hashedKey = "local_" + safe + "_" + sha1Hex8(folder);
        if (!safe.equals(folder)) return new SpResolution(hashedKey, false, 0, false);
        if (dataDir != null && probeFile(dataDir.resolve(hashedKey + ".json")) != FilePresence.MISSING) {
            return new SpResolution(hashedKey, false, 0, false);
        }
        if (dataDir != null) {
            Path plainFile = dataDir.resolve(plainKey + ".json");
            FilePresence plainPresence = probeFile(plainFile);
            if (plainPresence == FilePresence.UNREADABLE) {
                return new SpResolution(plainKey, false, -1, true);
            }
            if (plainPresence == FilePresence.PRESENT) {
                int ver = readSchemaVersion(plainFile);
                if (ver < 0 || ver >= 2) return new SpResolution(plainKey, false, ver, true);
                boolean ambiguous = savesDir != null && isAmbiguousLegacy(savesDir, levelName, folder, levelNameReader);
                if (!plainKey.equalsIgnoreCase("local_" + sanitize(levelName)) || ambiguous) {
                    return new SpResolution(hashedKey, true, ver, true);
                }
                return new SpResolution(plainKey, false, ver, true);
            }
        }
        return new SpResolution(plainKey, false, 0, false);
    }

    private static int readSchemaVersion(Path p) {
        try (Reader r = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
            com.google.gson.JsonElement el = com.google.gson.JsonParser.parseReader(r);
            if (!el.isJsonObject()) return -1;
            com.google.gson.JsonObject obj = el.getAsJsonObject();
            if (!obj.has("schemaVersion")) return 0;
            com.google.gson.JsonElement v = obj.get("schemaVersion");
            if (!v.isJsonPrimitive() || !v.getAsJsonPrimitive().isNumber()) return -1;
            return v.getAsInt();
        } catch (Exception e) {
            return -1;
        }
    }

    static final String UNREADABLE_LEVEL_NAME = "\0UNREADABLE";

    /** True if another sibling world folder in {@code savesDir} could share the legacy {@code local_<levelName>.json} key. */
    static boolean isAmbiguousLegacy(Path savesDir, String levelName, String currentFolder) {
        return isAmbiguousLegacy(savesDir, levelName, currentFolder, Store::readLevelDatName);
    }

    static boolean isAmbiguousLegacy(Path savesDir, String levelName, String currentFolder,
                                     Function<Path, String> levelNameReader) {
        if (savesDir == null || !Files.isDirectory(savesDir) || levelName == null || currentFolder == null) {
            return false;
        }
        String safeLevel = sanitize(levelName);
        try (var stream = Files.list(savesDir)) {
            for (Path sibling : stream.toList()) {
                if (!Files.isDirectory(sibling)) continue;
                Path namePath = sibling.getFileName();
                if (namePath == null) continue;
                String other = namePath.toString();
                if (other.equals(currentFolder)) continue;
                String baseOther = other.replaceFirst(" \\(\\d+\\)$", "");
                if (other.equalsIgnoreCase(levelName)
                        || sanitize(other).equalsIgnoreCase(safeLevel)
                        || baseOther.equalsIgnoreCase(levelName)
                        || sanitize(baseOther).equalsIgnoreCase(safeLevel)) {
                    return true;
                }
                if (levelNameReader != null) {
                    String siblingLevelName = levelNameReader.apply(sibling);
                    if (UNREADABLE_LEVEL_NAME.equals(siblingLevelName)) return true;
                    if (siblingLevelName != null && sanitize(siblingLevelName).equalsIgnoreCase(safeLevel)) {
                        return true;
                    }
                }
            }
        } catch (IOException | SecurityException | UncheckedIOException e) {
            return true;
        }
        return false;
    }

    private static String readLevelDatName(Path worldDir) {
        return readLevelDatName(worldDir, Store::readSingleLevelDat);
    }

    static String readLevelDatName(Path worldDir, Function<Path, String> singleDatReader) {
        if (worldDir == null) return null;
        Path mainDat = worldDir.resolve("level.dat");
        Path oldDat = worldDir.resolve("level.dat_old");
        FilePresence mainP = probeFile(mainDat);
        if (mainP == FilePresence.UNREADABLE) return UNREADABLE_LEVEL_NAME;
        if (mainP == FilePresence.PRESENT) {
            String name = singleDatReader.apply(mainDat);
            return (name != null && !name.isBlank()) ? name : UNREADABLE_LEVEL_NAME;
        }
        FilePresence oldP = probeFile(oldDat);
        if (oldP == FilePresence.MISSING) return null;
        if (oldP == FilePresence.UNREADABLE) return UNREADABLE_LEVEL_NAME;
        String name = singleDatReader.apply(oldDat);
        return (name != null && !name.isBlank()) ? name : UNREADABLE_LEVEL_NAME;
    }

    private static String readSingleLevelDat(Path levelDat) {
        try (InputStream in = Files.newInputStream(levelDat)) {
            net.minecraft.nbt.CompoundTag root = net.minecraft.nbt.NbtIo.readCompressed(in);
            if (!root.contains("Data")) return null;
            String name = root.getCompound("Data").getString("LevelName");
            return name == null || name.isBlank() ? null : name;
        } catch (Exception | LinkageError e) {
            return null;
        }
    }

    private static String sanitize(String raw) {
        return raw.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static String sha1Hex8(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            return HexFormat.of().formatHex(md.digest(s.getBytes(StandardCharsets.UTF_8))).substring(0, 8);
        } catch (NoSuchAlgorithmException e) {
            return String.format("%08x", s.hashCode());
        }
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
            String safe = sanitize(raw);
            Path legacyPlain = safe.equals(raw) ? null : file("server_" + safe);
            return loadMultiplayer(f, legacyPlain, key, JewelReader::reparseFromSnbt);
        }
        var sp = mc.getSingleplayerServer();
        if (sp == null) {
            return loadFrom(f, null, key, JewelReader::reparseFromSnbt, false);
        }
        String levelName = sp.getWorldData().getLevelName();
        Path root = sp.getWorldPath(LevelResource.ROOT).normalize();
        Path folderPath = root.getFileName();
        String folder = folderPath != null ? folderPath.toString() : levelName;
        Path candidateLegacy = file("local_" + sanitize(levelName));
        if (sp == cachedSpServer && cachedSpRes != null && key.equals(cachedSpRes.key())) {
            return loadFromCachedResolution(cachedSpRes, f, root.getParent(), levelName, folder, key,
                    candidateLegacy, JewelReader::reparseFromSnbt, Store::readLevelDatName);
        }
        return loadSingleplayer(f, root.getParent(), levelName, folder, key,
                candidateLegacy, JewelReader::reparseFromSnbt, Store::readLevelDatName);
    }

    static Store loadMultiplayer(Path f, Path legacyPlain, String key, Predicate<Jewel> reparsed) {
        Path legacy = null;
        if (probeFile(f) == FilePresence.MISSING && legacyPlain != null && !legacyPlain.equals(f)
                && probeFile(legacyPlain) == FilePresence.PRESENT) {
            int ver = readSchemaVersion(legacyPlain);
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
            int ver = readSchemaVersion(f);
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
        FilePresence fP = probeFile(f);
        if (fP == FilePresence.UNREADABLE) {
            return writeProtected(key, "Unreadable store file: " + f);
        }
        FilePresence legacyP = (!ambiguousLegacy && fP == FilePresence.MISSING && legacy != null && !legacy.equals(f))
                ? probeFile(legacy) : FilePresence.MISSING;
        if (legacyP == FilePresence.UNREADABLE) {
            return writeProtected(key, "Unreadable legacy store file: " + legacy);
        }
        boolean usingLegacy = legacyP == FilePresence.PRESENT;
        Path source = fP == FilePresence.PRESENT ? f : (usingLegacy ? legacy : null);
        if (source == null) {
            return newStore(key);
        }

        Store s;
        try (Reader r = Files.newBufferedReader(source, StandardCharsets.UTF_8)) {
            s = GSON.fromJson(r, Store.class);
            if (s == null) throw new JsonParseException("Empty store file");
        } catch (Exception e) {
            VHToolForge.LOG.error("Could not read {}; starting empty", source, e);
            try {
                if (f.getParent() != null) Files.createDirectories(f.getParent());
                Files.copy(source, f.resolveSibling(f.getFileName() + ".corrupt-" + System.currentTimeMillis()),
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException copyEx) {
                VHToolForge.LOG.warn("Could not back up corrupt store {}", source, copyEx);
            }
            s = newStore(key);
            s.loadFailed = true;
            s.loadError = e.getMessage() != null ? e.getMessage() : e.toString();
            return s;
        }

        // Legacy filename fallback is strictly for v1 stores; never claim another world's v2+ store.
        if (usingLegacy && s.schemaVersion >= 2) {
            return newStore(key);
        }

        // When sibling worlds collide on the legacy filename, never migrate or overwrite a v1 file in place.
        if (ambiguousLegacy && s.schemaVersion < 2) {
            VHToolForge.LOG.warn("Skipping ambiguous legacy v1 store {} for key {}", source, key);
            return writeProtected(key, "Ambiguous legacy v1 store preserved untouched.");
        }

        if (s.schemaVersion < 0) {
            VHToolForge.LOG.warn("Invalid negative store schema v{} in {}; refusing to overwrite",
                    s.schemaVersion, source);
            Store blocked = newStore(key);
            blocked.loadFailed = true;
            blocked.loadError = "Invalid negative store schema version " + s.schemaVersion;
            return blocked;
        }

        if (s.schemaVersion > CURRENT_SCHEMA) {
            VHToolForge.LOG.warn("Unsupported newer store schema v{} in {} (supported up to v{}); refusing to overwrite",
                    s.schemaVersion, source, CURRENT_SCHEMA);
            Store blocked = newStore(key);
            blocked.loadFailed = true;
            blocked.loadError = "Unsupported newer store schema v" + s.schemaVersion
                    + " (supported up to v" + CURRENT_SCHEMA + ").";
            return blocked;
        }

        s.worldKey = key;
        s.worldId = key;
        validateAndSanitize(s);
        if (s.schemaVersion < CURRENT_SCHEMA) {
            try {
                if (f.getParent() != null) Files.createDirectories(f.getParent());
                Files.copy(source, f.resolveSibling(f.getFileName() + ".v" + (s.schemaVersion <= 1 ? 1 : s.schemaVersion) + ".bak"),
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                VHToolForge.LOG.warn("Could not back up pre-migration store {}", source, e);
            }
            if (migrate(s, reparsed)) {
                boolean saved = s.saveTo(f);
                if (usingLegacy) {
                    if (saved) {
                        if (!retireLegacy(legacy)) s.pendingLegacyRetirement = legacy;
                    } else {
                        s.pendingLegacyRetirement = legacy;
                    }
                }
            }
        } else {
            s.needsRescan = s.hasSourcesNeedingRescan();
        }
        return s;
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

    private static void validateAndSanitize(Store s) {
        ensureCollections(s);
        if (s.settings.targets == null) s.settings.targets = new LinkedHashMap<>();
        else s.settings.targets.values().removeIf(t -> t == null || (t.value != null && !Double.isFinite(t.value)));
        if (s.settings.flags == null) s.settings.flags = new LinkedHashSet<>();
        else s.settings.flags.removeIf(Objects::isNull);
        if (s.settings.uniques == null) s.settings.uniques = new LinkedHashMap<>();
        else s.settings.uniques.values().removeIf(Objects::isNull);

        s.sources.removeIf(src -> src == null || src.key == null || src.kind == null);
        for (Source src : s.sources) {
            if (src.label == null || src.label.isBlank()) {
                src.label = switch (src.kind) {
                    case AE2 -> "ME Network";
                    case RS -> "RS Grid";
                    case CONTAINER -> "Container";
                };
            }
        }
        Set<String> invalidSources = new LinkedHashSet<>();
        s.jewels.removeIf(j -> {
            boolean bad = isInvalidJewel(j, invalidSources, false);
            if (bad && j != null && !isBlank(j.sourceKey)) invalidSources.add(j.sourceKey);
            return bad;
        });
        if (s.plan != null) {
            boolean badPlan = false;
            for (Jewel pj : s.plan) {
                if (isInvalidJewel(pj, invalidSources, true)) {
                    if (pj != null && !isBlank(pj.sourceKey)) invalidSources.add(pj.sourceKey);
                    badPlan = true;
                }
            }
            if (badPlan) {
                s.plan = null;
                s.planOwnerUuid = null;
                s.collected.clear();
                s.uncertainCollected.clear();
            }
        }
        for (Source src : s.sources) {
            if (invalidSources.contains(src.key) || (!src.legacyEnderChecked && isLegacyServerEnderChest(s, src))) {
                src.needsRescan = true;
            }
        }
        s.collected.removeIf(Objects::isNull);
        s.uncertainCollected.removeIf(Objects::isNull);
    }

    private static boolean isInvalidJewel(Jewel j, Set<String> invalidSources, boolean strictNums) {
        if (j == null) return true;
        boolean removedNonFinite = false;
        if (j.nums == null) {
            j.nums = new LinkedHashMap<>();
        } else {
            removedNonFinite = j.nums.values().removeIf(v -> v == null || !Double.isFinite(v));
            if (removedNonFinite && !isBlank(j.sourceKey)) invalidSources.add(j.sourceKey);
        }
        if (j.flags == null) j.flags = new LinkedHashSet<>();
        else j.flags.removeIf(Objects::isNull);
        if (j.extras == null) j.extras = new LinkedHashSet<>();
        else j.extras.removeIf(Objects::isNull);
        if (j.kind == null) j.kind = Jewel.Kind.STORED;
        if (strictNums && removedNonFinite) return true;
        if (j.kind == Jewel.Kind.STORED) {
            return isBlank(j.id) || isBlank(j.sourceKey) || isBlank(j.snbt);
        }
        return false;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static Store newStore(String key) {
        Store s = new Store();
        s.schemaVersion = CURRENT_SCHEMA;
        s.worldKey = key;
        s.worldId = key;
        ensureCollections(s);
        return s;
    }

    private static void ensureCollections(Store s) {
        if (s.settings == null) s.settings = new Settings();
        if (s.sources == null) s.sources = new ArrayList<>();
        if (s.jewels == null) s.jewels = new ArrayList<>();
        if (s.collected == null) s.collected = new LinkedHashSet<>();
        if (s.uncertainCollected == null) s.uncertainCollected = new LinkedHashSet<>();
    }

    /** Migrates a deserialized store to {@link #CURRENT_SCHEMA}; returns true if any migration ran. */
    public static boolean migrate(Store s, Predicate<Jewel> reparsed) {
        if (s == null || s.schemaVersion >= CURRENT_SCHEMA) return false;
        ensureCollections(s);
        if (s.schemaVersion < 2) {
            if (s.settings.extraCapacityAmount == 100) {
                s.settings.extraCapacityAmount = 10;
                s.settings.extraCapacity = false;
            }
            s.plan = null;
            s.planOwnerUuid = null;
            s.collected.clear();
            s.uncertainCollected.clear();
            Set<String> failedSources = new LinkedHashSet<>();
            if (reparsed != null && !s.jewels.isEmpty()) {
                for (Jewel j : s.jewels) {
                    if (j == null) continue;
                    boolean ok;
                    try {
                        ok = reparsed.test(j);
                    } catch (Exception e) {
                        ok = false;
                    }
                    if (!ok && j.sourceKey != null) {
                        failedSources.add(j.sourceKey);
                    }
                }
            }
            for (Source src : s.sources) {
                if (src == null) continue;
                if (reparsed == null || failedSources.contains(src.key)) {
                    src.needsRescan = true;
                }
            }
        }
        if (s.schemaVersion < 3) {
            for (Source src : s.sources) {
                if (src == null) continue;
                if (isLegacyAmbiguousKey(src.key)) {
                    src.enabled = false;
                    src.needsRescan = true;
                } else if (!src.legacyEnderChecked && isLegacyServerEnderChest(s, src)) {
                    src.needsRescan = true;
                }
            }
        }
        s.needsRescan = s.hasSourcesNeedingRescan();
        s.schemaVersion = CURRENT_SCHEMA;
        return true;
    }

    private static final Set<String> LEGACY_ENDER_NAMES = loadLegacyEnderNames();

    private static Set<String> loadLegacyEnderNames() {
        Set<String> names = new LinkedHashSet<>();
        names.add("ender chest");
        try (InputStream in = Store.class.getResourceAsStream("/assets/vhtoolforge/ender_chest_names.txt")) {
            if (in != null) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        String trimmed = line.trim().toLowerCase(java.util.Locale.ROOT);
                        if (!trimmed.isEmpty()) names.add(trimmed);
                    }
                }
            } else {
                VHToolForge.LOG.warn("Missing /assets/vhtoolforge/ender_chest_names.txt; falling back to English name");
            }
        } catch (IOException e) {
            VHToolForge.LOG.warn("Could not read ender_chest_names.txt; falling back to English name", e);
        }
        return Set.copyOf(names);
    }

    /** True if {@code label} matches a known English/localized vanilla Ender Chest display name. */
    public static boolean isLegacyEnderChestLabel(String label) {
        if (label == null || label.isBlank()) return false;
        String lower = label.toLowerCase(java.util.Locale.ROOT);
        if (LEGACY_ENDER_NAMES.contains(lower)) return true;
        String localized = localizedEnderChestName();
        return localized != null && localized.equalsIgnoreCase(label);
    }

    private static boolean isLegacyAmbiguousKey(String key) {
        return key != null && (key.endsWith("@handheld") || key.endsWith("@wireless"));
    }

    private static boolean isLegacyServerEnderChest(Store s, Source src) {
        String wk = s.worldKey != null ? s.worldKey : s.worldId;
        if (wk == null || !wk.startsWith("server_")) return false;
        if (src.key == null || !src.key.startsWith("CONTAINER@") || src.key.contains("@ender_chest")) return false;
        if (isLegacyAmbiguousKey(src.key)) return false;
        if (!isPositionContainerKey(src.key)) return false;
        return isLegacyEnderChestLabel(src.label);
    }

    private static String localizedEnderChestName() {
        try {
            return net.minecraft.world.level.block.Blocks.ENDER_CHEST.getName().getString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isPositionContainerKey(String key) {
        int lastAt = key.lastIndexOf('@');
        if (lastAt < 0 || lastAt + 1 >= key.length()) return false;
        return key.substring(lastAt + 1).matches("-?\\d+,-?\\d+,-?\\d+");
    }

    /** True if any active scanned source still needs a rescan after migration. */
    public boolean hasSourcesNeedingRescan() {
        for (Source src : sources) {
            if (src != null && src.needsRescan) {
                if (!src.enabled && isLegacyAmbiguousKey(src.key)) continue;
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
                GSON.toJson(this, w);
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

    /** Replaces a storage's jewel list with a fresh scan. */
    public void replaceSource(Source src, List<Jewel> found) {
        replaceSourceKeysTo(src, found, Collections.emptyList(), file(worldKey));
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
        if (plan != null && src.key != null && isPlanOwnedBy(activeUuid)) {
            boolean foreignEnderTarget = src.key.startsWith("CONTAINER@global@ender_chest:")
                    && (activeUuid == null || !src.key.equals("CONTAINER@global@ender_chest:" + activeUuid));
            if (!foreignEnderTarget) {
                for (Jewel pj : plan) {
                    if (pj != null && pj.sourceKey != null && keysToRemove.contains(pj.sourceKey)) {
                        pj.sourceKey = src.key;
                    }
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
        if (plan == null || wk == null || !wk.startsWith("server_")) {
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
