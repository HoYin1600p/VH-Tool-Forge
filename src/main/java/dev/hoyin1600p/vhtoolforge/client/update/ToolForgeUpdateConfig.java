package dev.hoyin1600p.vhtoolforge.client.update;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.hoyin1600p.vhtoolforge.VHToolForge;
import dev.hoyin1600p.vhtoolforge.util.JsonUtil;
import dev.hoyin1600p.vhtoolforge.util.ModPaths;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;

/**
 * JSON-backed client preferences for update notifications ({@code config/vhtoolforge/updates.json}).
 * Missing, unreadable, or invalid values fail closed to checks enabled with {@link UpdateNoticeFilter#CRITICAL}.
 */
public final class ToolForgeUpdateConfig {
    private static final String KEY_ENABLED = "checkForUpdates";
    private static final String KEY_TYPES = "updateTypes";

    private static volatile boolean loaded;
    private static volatile boolean checkForUpdates = true;
    private static volatile UpdateNoticeFilter updateTypes = UpdateNoticeFilter.CRITICAL;

    private ToolForgeUpdateConfig() {
    }

    /** Returns whether asynchronous update checks are enabled. */
    public static boolean updateChecksEnabled() {
        ensureLoaded();
        return checkForUpdates;
    }

    /** Updates, persists immediately, and applies whether update checks are enabled. */
    public static void setUpdateChecksEnabled(boolean enabled) {
        synchronized (ToolForgeUpdateConfig.class) {
            ensureLoaded();
            checkForUpdates = enabled;
            saveTo(ModPaths.updatesConfigFile(), checkForUpdates, updateTypes);
        }
        UpdateNoticeService.setEnabled(enabled);
    }

    /** Returns the active update-notice filter (defaults to {@link UpdateNoticeFilter#CRITICAL}). */
    public static UpdateNoticeFilter updateNoticeFilter() {
        ensureLoaded();
        return updateTypes;
    }

    /** Updates, persists immediately, and applies the active update-notice filter. */
    public static void setUpdateNoticeFilter(UpdateNoticeFilter filter) {
        UpdateNoticeFilter requested = Objects.requireNonNull(filter, "filter");
        synchronized (ToolForgeUpdateConfig.class) {
            ensureLoaded();
            updateTypes = requested;
            saveTo(ModPaths.updatesConfigFile(), checkForUpdates, updateTypes);
        }
        UpdateNoticeService.setFilter(requested);
    }

    private static synchronized void ensureLoaded() {
        if (loaded) return;
        Values values = loadFrom(ModPaths.updatesConfigFile());
        checkForUpdates = values.checkForUpdates();
        updateTypes = values.updateTypes();
        loaded = true;
    }

    record Values(boolean checkForUpdates, UpdateNoticeFilter updateTypes) {
        static final Values DEFAULTS = new Values(true, UpdateNoticeFilter.CRITICAL);
    }

    static Values loadFrom(Path path) {
        if (path == null || !Files.isRegularFile(path)) return Values.DEFAULTS;
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            JsonObject obj = JsonParser.parseReader(reader).getAsJsonObject();
            Boolean rawEnabled = JsonUtil.optBool(obj, KEY_ENABLED);
            boolean enabled = rawEnabled != null ? rawEnabled : Values.DEFAULTS.checkForUpdates();
            String rawTypes = JsonUtil.optString(obj, KEY_TYPES);
            UpdateNoticeFilter filter = UpdateNoticeFilter.fromConfigValue(rawTypes, UpdateNoticeFilter.CRITICAL);
            return new Values(enabled, filter);
        } catch (IOException | IllegalStateException | JsonParseException | SecurityException e) {
            VHToolForge.LOG.warn("Could not read update preferences from {}; using defaults", path, e);
            return Values.DEFAULTS;
        }
    }

    static boolean saveTo(Path path, boolean enabled, UpdateNoticeFilter filter) {
        if (path == null) return false;
        JsonObject obj = new JsonObject();
        obj.addProperty(KEY_ENABLED, enabled);
        obj.addProperty(KEY_TYPES, (filter == null ? UpdateNoticeFilter.CRITICAL : filter).name());
        Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
        try {
            if (path.getParent() != null) Files.createDirectories(path.getParent());
            try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                JsonUtil.PRETTY_GSON.toJson(obj, writer);
            }
            try {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException | SecurityException e) {
            VHToolForge.LOG.warn("Could not write update preferences to {}", path, e);
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException cleanupEx) {
                VHToolForge.LOG.debug("Could not delete temp update config {}", tmp, cleanupEx);
            }
            return false;
        }
    }
}
