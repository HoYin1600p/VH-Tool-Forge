package dev.hoyin1600p.vhtoolforge.client.update;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ToolForgeUpdateConfigTest {
    @Test
    void missingFileReturnsSafeDefaults(@TempDir Path dir) {
        ToolForgeUpdateConfig.Values values = ToolForgeUpdateConfig.loadFrom(dir.resolve("updates.json"));
        assertTrue(values.checkForUpdates());
        assertEquals(UpdateNoticeFilter.CRITICAL, values.updateTypes());
    }

    @Test
    void saveAndLoadRoundTrip(@TempDir Path dir) {
        Path file = dir.resolve("updates.json");
        assertTrue(ToolForgeUpdateConfig.saveTo(file, false, UpdateNoticeFilter.ALL));
        ToolForgeUpdateConfig.Values loaded = ToolForgeUpdateConfig.loadFrom(file);
        assertFalse(loaded.checkForUpdates());
        assertEquals(UpdateNoticeFilter.ALL, loaded.updateTypes());
    }

    @Test
    void corruptJsonFallsBackToCriticalDefault(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("updates.json");
        Files.writeString(file, "{not valid json", StandardCharsets.UTF_8);
        ToolForgeUpdateConfig.Values loaded = ToolForgeUpdateConfig.loadFrom(file);
        assertTrue(loaded.checkForUpdates());
        assertEquals(UpdateNoticeFilter.CRITICAL, loaded.updateTypes());
    }

    @Test
    void invalidTypeAndCaseInsensitiveAllAreHandled(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("updates.json");
        Files.writeString(file, "{\"checkForUpdates\": false, \"updateTypes\": \"BOGUS\"}", StandardCharsets.UTF_8);
        ToolForgeUpdateConfig.Values invalid = ToolForgeUpdateConfig.loadFrom(file);
        assertFalse(invalid.checkForUpdates());
        assertEquals(UpdateNoticeFilter.CRITICAL, invalid.updateTypes());

        Files.writeString(file, "{\"checkForUpdates\": true, \"updateTypes\": \"all\"}", StandardCharsets.UTF_8);
        ToolForgeUpdateConfig.Values all = ToolForgeUpdateConfig.loadFrom(file);
        assertTrue(all.checkForUpdates());
        assertEquals(UpdateNoticeFilter.ALL, all.updateTypes());
    }
}
