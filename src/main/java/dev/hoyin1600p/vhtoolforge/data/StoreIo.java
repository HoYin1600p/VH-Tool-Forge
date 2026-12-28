package dev.hoyin1600p.vhtoolforge.data;

import com.google.gson.JsonParseException;
import dev.hoyin1600p.vhtoolforge.VHToolForge;
import dev.hoyin1600p.vhtoolforge.model.Jewel;
import dev.hoyin1600p.vhtoolforge.util.JsonUtil;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.function.Function;
import java.util.function.Predicate;

/** Disk I/O, backups, atomic JSON writes, and migration orchestration for {@link Store}. */
final class StoreIo {
    record LoadSource(Path path, boolean usingLegacy, Store blocked) {}

    private StoreIo() {}

    static Store loadMultiplayer(Path f, Path legacyPlain, String key, Predicate<Jewel> reparsed) {
        Path legacy = null;
        if (WorldKeyResolver.probeFile(f) == Store.FilePresence.MISSING
                && legacyPlain != null && !legacyPlain.equals(f)
                && WorldKeyResolver.probeFile(legacyPlain) == Store.FilePresence.PRESENT) {
            int ver = WorldKeyResolver.readSchemaVersion(legacyPlain);
            if (ver == 0 || ver == 1) legacy = legacyPlain;
        }
        return loadFrom(f, legacy, key, reparsed, false);
    }

    static Store loadFromCachedResolution(Store.SpResolution res, Path f, Path savesDir, String levelName,
                                          String folder, String key, Path candidateLegacy,
                                          Predicate<Jewel> reparsed, Function<Path, String> levelNameReader) {
        if (!res.plainChecked()) {
            return loadSingleplayer(f, savesDir, levelName, folder, key, candidateLegacy, reparsed, levelNameReader);
        }
        int ver = res.plainVer();
        if (ver >= 2 || ver < 0) return loadFrom(f, null, key, reparsed, false);
        if (res.ambiguousLegacy()) return loadFrom(f, null, key, reparsed, true);
        return loadFrom(f, candidateLegacy, key, reparsed, false);
    }

    static Store loadSingleplayer(Path f, Path savesDir, String levelName, String folder, String key,
                                  Path candidateLegacy, Predicate<Jewel> reparsed,
                                  Function<Path, String> levelNameReader) {
        Store.FilePresence fP = WorldKeyResolver.probeFile(f);
        if (fP == Store.FilePresence.UNREADABLE) {
            return Store.writeProtected(key, "Unreadable store file: " + f);
        }
        if (fP == Store.FilePresence.PRESENT) {
            int ver = WorldKeyResolver.readSchemaVersion(f);
            if (ver >= 2 || ver < 0) return loadFrom(f, null, key, reparsed, false);
        }
        boolean ambiguous = folder != null && savesDir != null
                && WorldKeyResolver.isAmbiguousLegacy(savesDir, levelName, folder, levelNameReader);
        Path legacy = ambiguous ? null : candidateLegacy;
        return loadFrom(f, legacy, key, reparsed, ambiguous);
    }

    static Store loadFrom(Path f, Path legacy, String key, Predicate<Jewel> reparsed, boolean ambiguousLegacy) {
        LoadSource ls = resolveLoadSource(f, legacy, key, ambiguousLegacy);
        if (ls.blocked() != null) return ls.blocked();
        if (ls.path() == null) return Store.newStore(key);

        Store s = readStoreJson(ls.path(), f, key);
        if (s.loadFailed) return s;

        Store rejected = checkLoadedSchema(s, ls.path(), key, ls.usingLegacy(), ambiguousLegacy);
        if (rejected != null) return rejected;

        s.assignWorldKey(key);
        StoreMigration.validateAndSanitize(s);
        if (s.schemaVersion < Store.CURRENT_SCHEMA) {
            applySchemaMigration(s, ls.path(), f, legacy, ls.usingLegacy(), reparsed);
        } else {
            s.needsRescan = s.hasSourcesNeedingRescan();
        }
        return s;
    }

    static LoadSource resolveLoadSource(Path f, Path legacy, String key, boolean ambiguousLegacy) {
        Store.FilePresence fP = WorldKeyResolver.probeFile(f);
        if (fP == Store.FilePresence.UNREADABLE) {
            return new LoadSource(null, false, Store.writeProtected(key, "Unreadable store file: " + f));
        }
        Store.FilePresence legacyP = (!ambiguousLegacy && fP == Store.FilePresence.MISSING
                && legacy != null && !legacy.equals(f))
                ? WorldKeyResolver.probeFile(legacy) : Store.FilePresence.MISSING;
        if (legacyP == Store.FilePresence.UNREADABLE) {
            return new LoadSource(null, false, Store.writeProtected(key, "Unreadable legacy store file: " + legacy));
        }
        boolean usingLegacy = legacyP == Store.FilePresence.PRESENT;
        Path source = fP == Store.FilePresence.PRESENT ? f : (usingLegacy ? legacy : null);
        return new LoadSource(source, usingLegacy, null);
    }

    static Store readStoreJson(Path source, Path f, String key) {
        try (Reader r = Files.newBufferedReader(source, StandardCharsets.UTF_8)) {
            Store s = JsonUtil.PRETTY_GSON.fromJson(r, Store.class);
            if (s == null) throw new JsonParseException("Empty store file");
            return s;
        } catch (Exception e) {
            VHToolForge.LOG.error("Could not read {}; starting empty", source, e);
            backupCorrupt(source, f);
            Store empty = Store.newStore(key);
            empty.loadFailed = true;
            empty.loadError = e.getMessage() != null ? e.getMessage() : e.toString();
            return empty;
        }
    }

    static void backupCorrupt(Path source, Path f) {
        try {
            if (f.getParent() != null) Files.createDirectories(f.getParent());
            Files.copy(source, f.resolveSibling(f.getFileName() + ".corrupt-" + System.currentTimeMillis()),
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException copyEx) {
            VHToolForge.LOG.warn("Could not back up corrupt store {}", source, copyEx);
        }
    }

    static Store checkLoadedSchema(Store s, Path source, String key,
                                   boolean usingLegacy, boolean ambiguousLegacy) {
        // Legacy filename fallback is strictly for v1 stores; never claim another world's v2+ store.
        if (usingLegacy && s.schemaVersion >= 2) return Store.newStore(key);
        // When sibling worlds collide on the legacy filename, never migrate or overwrite a v1 file in place.
        if (ambiguousLegacy && s.schemaVersion < 2) {
            VHToolForge.LOG.warn("Skipping ambiguous legacy v1 store {} for key {}", source, key);
            return Store.writeProtected(key, "Ambiguous legacy v1 store preserved untouched.");
        }
        if (s.schemaVersion < 0) {
            VHToolForge.LOG.warn("Invalid negative store schema v{} in {}; refusing to overwrite",
                    s.schemaVersion, source);
            return Store.writeProtected(key, "Invalid negative store schema version " + s.schemaVersion);
        }
        if (s.schemaVersion > Store.CURRENT_SCHEMA) {
            VHToolForge.LOG.warn(
                    "Unsupported newer store schema v{} in {} (supported up to v{}); refusing to overwrite",
                    s.schemaVersion, source, Store.CURRENT_SCHEMA);
            return Store.writeProtected(key, "Unsupported newer store schema v" + s.schemaVersion
                    + " (supported up to v" + Store.CURRENT_SCHEMA + ").");
        }
        return null;
    }

    private static void applySchemaMigration(Store s, Path source, Path f, Path legacy,
                                             boolean usingLegacy, Predicate<Jewel> reparsed) {
        backupPreMigration(s, source, f);
        if (!StoreMigration.migrate(s, reparsed)) return;
        boolean saved = s.saveTo(f);
        if (usingLegacy && (!saved || !retireLegacy(legacy))) {
            s.pendingLegacyRetirement = legacy;
        }
    }

    static void backupPreMigration(Store s, Path source, Path f) {
        try {
            if (f.getParent() != null) Files.createDirectories(f.getParent());
            String bakSuffix = ".v" + (s.schemaVersion <= 1 ? 1 : s.schemaVersion) + ".bak";
            Files.copy(source, f.resolveSibling(f.getFileName() + bakSuffix), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            VHToolForge.LOG.warn("Could not back up pre-migration store {}", source, e);
        }
    }

    static boolean retireLegacy(Path legacy) {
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

    static boolean writeAtomic(Store s, Path f) {
        if (f.getParent() != null) {
            try {
                Files.createDirectories(f.getParent());
            } catch (IOException e) {
                VHToolForge.LOG.error("Could not save {}", f, e);
                return false;
            }
        }
        if (Files.isRegularFile(f)) {
            try {
                Files.copy(f, f.resolveSibling(f.getFileName() + ".bak"), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
            }
        }
        try {
            Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                JsonUtil.PRETTY_GSON.toJson(s, w);
            }
            try {
                Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (Exception e) {
            VHToolForge.LOG.error("Could not save {}", f, e);
            return false;
        }
    }
}
