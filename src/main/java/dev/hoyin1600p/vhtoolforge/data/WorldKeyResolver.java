package dev.hoyin1600p.vhtoolforge.data;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.hoyin1600p.vhtoolforge.model.SourceKeys;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.function.Function;

/** Resolves stable world/server store keys and inspects store/level.dat files on disk. */
final class WorldKeyResolver {
    private WorldKeyResolver() {}

    static String multiplayerWorldKey(Path dataDir, String serverIp) {
        String raw = serverIp == null ? "" : serverIp;
        String safe = sanitize(raw);
        String plain = SourceKeys.SERVER_PREFIX + safe;
        return safe.equals(raw) ? plain : plain + "_" + sha256Hex8(raw);
    }

    static Store.FilePresence probeFile(Path p) {
        if (p == null) return Store.FilePresence.MISSING;
        try {
            BasicFileAttributes attrs = Files.readAttributes(p, BasicFileAttributes.class);
            return attrs.isRegularFile() ? Store.FilePresence.PRESENT : Store.FilePresence.UNREADABLE;
        } catch (NoSuchFileException e) {
            return Store.FilePresence.MISSING;
        } catch (IOException | SecurityException | UncheckedIOException e) {
            return Store.FilePresence.UNREADABLE;
        }
    }

    static String singleplayerWorldKey(Path dataDir, Path savesDir, String levelName, String folder,
                                       Function<Path, String> levelNameReader) {
        return resolveSingleplayerKey(dataDir, savesDir, levelName, folder, levelNameReader).key();
    }

    static Store.SpResolution resolveSingleplayerKey(Path dataDir, Path savesDir, String levelName, String folder,
                                                     Function<Path, String> levelNameReader) {
        String safe = sanitize(folder);
        String plainKey = SourceKeys.LOCAL_PREFIX + safe;
        String hashedKey = SourceKeys.LOCAL_PREFIX + safe + "_" + sha256Hex8(folder);
        if (!safe.equals(folder)) return new Store.SpResolution(hashedKey, false, 0, false);
        if (dataDir != null && probeFile(dataDir.resolve(hashedKey + ".json")) != Store.FilePresence.MISSING) {
            return new Store.SpResolution(hashedKey, false, 0, false);
        }
        if (dataDir != null) {
            Path plainFile = dataDir.resolve(plainKey + ".json");
            Store.FilePresence plainPresence = probeFile(plainFile);
            if (plainPresence == Store.FilePresence.UNREADABLE) {
                return new Store.SpResolution(plainKey, false, -1, true);
            }
            if (plainPresence == Store.FilePresence.PRESENT) {
                int ver = readSchemaVersion(plainFile);
                if (ver < 0 || ver >= 2) return new Store.SpResolution(plainKey, false, ver, true);
                boolean ambiguous = savesDir != null && isAmbiguousLegacy(savesDir, levelName, folder, levelNameReader);
                if (!plainKey.equalsIgnoreCase(SourceKeys.LOCAL_PREFIX + sanitize(levelName)) || ambiguous) {
                    return new Store.SpResolution(hashedKey, true, ver, true);
                }
                return new Store.SpResolution(plainKey, false, ver, true);
            }
        }
        return new Store.SpResolution(plainKey, false, 0, false);
    }

    static int readSchemaVersion(Path p) {
        try (Reader r = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
            JsonElement el = JsonParser.parseReader(r);
            if (!el.isJsonObject()) return -1;
            JsonObject obj = el.getAsJsonObject();
            if (!obj.has("schemaVersion")) return 0;
            JsonElement v = obj.get("schemaVersion");
            if (!v.isJsonPrimitive() || !v.getAsJsonPrimitive().isNumber()) return -1;
            return v.getAsInt();
        } catch (Exception e) {
            return -1;
        }
    }

    static boolean isAmbiguousLegacy(Path savesDir, String levelName, String currentFolder,
                                     Function<Path, String> levelNameReader) {
        if (savesDir == null || !Files.isDirectory(savesDir) || levelName == null || currentFolder == null) {
            return false;
        }
        String safeLevel = sanitize(levelName);
        try (var stream = Files.list(savesDir)) {
            for (Path sibling : stream.toList()) {
                if (isMatchingSibling(sibling, levelName, safeLevel, currentFolder, levelNameReader)) {
                    return true;
                }
            }
        } catch (IOException | SecurityException | UncheckedIOException e) {
            return true;
        }
        return false;
    }

    private static boolean isMatchingSibling(Path sibling, String levelName, String safeLevel,
                                             String currentFolder, Function<Path, String> levelNameReader) {
        if (!Files.isDirectory(sibling)) return false;
        Path namePath = sibling.getFileName();
        if (namePath == null) return false;
        String other = namePath.toString();
        if (other.equals(currentFolder)) return false;
        String baseOther = other.replaceFirst(" \\(\\d+\\)$", "");
        if (other.equalsIgnoreCase(levelName)
                || sanitize(other).equalsIgnoreCase(safeLevel)
                || baseOther.equalsIgnoreCase(levelName)
                || sanitize(baseOther).equalsIgnoreCase(safeLevel)) {
            return true;
        }
        if (levelNameReader == null) return false;
        String siblingLevelName = levelNameReader.apply(sibling);
        if (Store.UNREADABLE_LEVEL_NAME.equals(siblingLevelName)) return true;
        return siblingLevelName != null && sanitize(siblingLevelName).equalsIgnoreCase(safeLevel);
    }

    static String readLevelDatName(Path worldDir) {
        return readLevelDatName(worldDir, WorldKeyResolver::readSingleLevelDat);
    }

    static String readLevelDatName(Path worldDir, Function<Path, String> singleDatReader) {
        if (worldDir == null) return null;
        Path mainDat = worldDir.resolve("level.dat");
        Path oldDat = worldDir.resolve("level.dat_old");
        Store.FilePresence mainP = probeFile(mainDat);
        if (mainP == Store.FilePresence.UNREADABLE) return Store.UNREADABLE_LEVEL_NAME;
        if (mainP == Store.FilePresence.PRESENT) {
            String name = singleDatReader.apply(mainDat);
            return (name != null && !name.isBlank()) ? name : Store.UNREADABLE_LEVEL_NAME;
        }
        Store.FilePresence oldP = probeFile(oldDat);
        if (oldP == Store.FilePresence.MISSING) return null;
        if (oldP == Store.FilePresence.UNREADABLE) return Store.UNREADABLE_LEVEL_NAME;
        String name = singleDatReader.apply(oldDat);
        return (name != null && !name.isBlank()) ? name : Store.UNREADABLE_LEVEL_NAME;
    }

    private static String readSingleLevelDat(Path levelDat) {
        try (InputStream in = Files.newInputStream(levelDat)) {
            CompoundTag root = NbtIo.readCompressed(in);
            if (!root.contains("Data")) return null;
            String name = root.getCompound("Data").getString("LevelName");
            return name == null || name.isBlank() ? null : name;
        } catch (Exception | LinkageError e) {
            return null;
        }
    }

    static String sanitize(String raw) {
        return raw.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    static String sha256Hex8(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(s.getBytes(StandardCharsets.UTF_8))).substring(0, 8);
        } catch (NoSuchAlgorithmException e) {
            return String.format(Locale.ROOT, "%08x", s.hashCode());
        }
    }
}
