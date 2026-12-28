package dev.hoyin1600p.vhtoolforge.data;

import dev.hoyin1600p.vhtoolforge.model.Jewel;
import dev.hoyin1600p.vhtoolforge.model.Source;
import dev.hoyin1600p.vhtoolforge.plan.Planner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StoreTest {
    private static Jewel storedJewel(String id, String sourceKey, String snbt, double speed) {
        Jewel j = new Jewel();
        j.id = id;
        j.sourceKey = sourceKey;
        j.snbt = snbt;
        j.size = 10;
        j.level = 50;
        j.nums.put("mining_speed", speed);
        return j;
    }

    @Test
    void migratesV1StoreFromDiskAndCreatesBackup(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("local_world.json");
        String v1Json = """
                {
                  "settings": {
                    "extraCapacity": true,
                    "extraCapacityAmount": 100,
                    "craftStatJewels": true
                  },
                  "sources": [{"key": "chest:0", "kind": "CONTAINER", "label": "Chest"}],
                  "jewels": [
                    {
                      "id": "chest:0|abc|1",
                      "sourceKey": "chest:0",
                      "kind": "STORED",
                      "size": 10,
                      "level": 50,
                      "nums": {"mining_speed": 5.0},
                      "snbt": "{vaultGearData:{}}"
                    }
                  ],
                  "plan": [{"id": "chest:0|abc|1", "sourceKey": "chest:0", "kind": "STORED"}],
                  "collected": ["chest:0|abc|1"]
                }
                """;
        Files.writeString(file, v1Json, StandardCharsets.UTF_8);

        AtomicInteger reparsedCount = new AtomicInteger();
        Store s = Store.loadFrom(file, null, "local_world", j -> {
            reparsedCount.incrementAndGet();
            j.nums.put("mining_speed", 7.5);
            return false;
        });

        assertFalse(s.loadFailed);
        assertEquals("local_world", s.worldId);
        assertEquals(Store.CURRENT_SCHEMA, s.schemaVersion);
        assertEquals(10, s.settings.extraCapacityAmount);
        assertFalse(s.settings.extraCapacity);
        assertNull(s.plan);
        assertTrue(s.collected.isEmpty());
        assertTrue(s.needsRescan);
        assertTrue(s.hasSourcesNeedingRescan());
        assertTrue(s.source("chest:0").needsRescan);
        assertEquals(1, reparsedCount.get());
        assertEquals(7.5, s.jewels.get(0).nums.get("mining_speed"));

        Path v1Bak = dir.resolve("local_world.json.v1.bak");
        assertTrue(Files.isRegularFile(v1Bak));
        assertEquals(v1Json, Files.readString(v1Bak, StandardCharsets.UTF_8));

        // Reloading preserves persisted per-source needsRescan and does not re-migrate
        Store reloaded = Store.loadFrom(file, null, "local_world", j -> {
            reparsedCount.incrementAndGet();
            return true;
        });
        assertEquals(Store.CURRENT_SCHEMA, reloaded.schemaVersion);
        assertEquals("local_world", reloaded.worldId);
        assertTrue(reloaded.needsRescan);
        assertTrue(reloaded.hasSourcesNeedingRescan());
        assertTrue(reloaded.source("chest:0").needsRescan);
        assertEquals(1, reparsedCount.get());

        // replaceSourceTo clears needsRescan on that source, syncs Store.needsRescan, and persists it
        Source fresh = new Source();
        fresh.key = "chest:0";
        fresh.kind = Source.Kind.CONTAINER;
        fresh.label = "Chest";
        reloaded.replaceSourceTo(fresh, List.of(storedJewel("chest:0|def|1", "chest:0", "{}", 9.0)), file);
        assertFalse(reloaded.source("chest:0").needsRescan);
        assertFalse(reloaded.hasSourcesNeedingRescan());
        assertFalse(reloaded.needsRescan);

        Store afterRescan = Store.loadFrom(file, null, "local_world", j -> {
            reparsedCount.incrementAndGet();
            return true;
        });
        assertFalse(afterRescan.source("chest:0").needsRescan);
        assertFalse(afterRescan.hasSourcesNeedingRescan());
        assertFalse(afterRescan.needsRescan);
        assertEquals(1, reparsedCount.get());
    }

    @Test
    void migrateNoOpsOnCurrentSchemaAndHandlesReparseResults() {
        Store current = new Store();
        current.schemaVersion = Store.CURRENT_SCHEMA;
        current.settings.extraCapacity = true;
        current.settings.extraCapacityAmount = 10;
        current.plan = List.of(storedJewel("j1", "src", "{}", 1.0));
        current.collected.add("j1");

        assertFalse(Store.migrate(current, null));
        assertNotNull(current.plan);
        assertEquals(1, current.collected.size());

        // Null predicate marks all existing sources as needing rescan
        Store v1NullReparse = new Store();
        Source srcA = new Source();
        srcA.key = "srcA";
        v1NullReparse.sources.add(srcA);
        assertTrue(Store.migrate(v1NullReparse, null));
        assertTrue(srcA.needsRescan);
        assertTrue(v1NullReparse.needsRescan);

        // Successful reparse leaves source needsRescan false; throwing reparse marks only failing source
        Store v1Partial = new Store();
        Source okSrc = new Source();
        okSrc.key = "okSrc";
        Source badSrc = new Source();
        badSrc.key = "badSrc";
        v1Partial.sources.addAll(List.of(okSrc, badSrc));
        v1Partial.jewels.addAll(List.of(
                storedJewel("ok|1", "okSrc", "{}", 1.0),
                storedJewel("bad|1", "badSrc", "{}", 2.0)));
        v1Partial.settings.extraCapacity = true;
        v1Partial.settings.extraCapacityAmount = 10;

        assertTrue(Store.migrate(v1Partial, j -> {
            if ("badSrc".equals(j.sourceKey)) throw new RuntimeException("boom");
            return true;
        }));
        assertFalse(okSrc.needsRescan);
        assertTrue(badSrc.needsRescan);
        assertTrue(v1Partial.needsRescan);
        assertTrue(v1Partial.settings.extraCapacity);
        assertEquals(10, v1Partial.settings.extraCapacityAmount);
        assertEquals(Store.CURRENT_SCHEMA, v1Partial.schemaVersion);
    }

    @Test
    void migratesLegacyV1FileAndRetiresIt(@TempDir Path dir) throws Exception {
        Path legacy = dir.resolve("local_My_World.json");
        Path modern = dir.resolve("local_My_World_deadbeef.json");
        Files.writeString(legacy, """
                {"settings": {"extraCapacity": true, "extraCapacityAmount": 100}, "jewels": []}
                """, StandardCharsets.UTF_8);

        Store s = Store.loadFrom(modern, legacy, "local_My_World_deadbeef", j -> true);

        assertFalse(s.loadFailed);
        assertEquals("local_My_World_deadbeef", s.worldId);
        assertEquals(Store.CURRENT_SCHEMA, s.schemaVersion);
        assertEquals(10, s.settings.extraCapacityAmount);
        assertFalse(s.settings.extraCapacity);
        assertTrue(Files.isRegularFile(modern));
        assertTrue(Files.isRegularFile(dir.resolve("local_My_World_deadbeef.json.v1.bak")));
        assertFalse(Files.exists(legacy));
        assertTrue(Files.isRegularFile(dir.resolve("local_My_World.json.migrated-v1")));
    }

    @Test
    void schema2LegacyFileIsNotImportedByAnotherWorld(@TempDir Path dir) throws Exception {
        Path legacy = dir.resolve("local_My_World.json");
        Path modern = dir.resolve("local_My_World_cafe1234.json");
        String legacyV2 = """
                {
                  "schemaVersion": 2,
                  "worldId": "local_My_World",
                  "jewels": [{"id": "old|1", "sourceKey": "old", "kind": "STORED"}]
                }
                """;
        Files.writeString(legacy, legacyV2, StandardCharsets.UTF_8);

        Store s = Store.loadFrom(modern, legacy, "local_My_World_cafe1234", j -> true);

        assertFalse(s.loadFailed);
        assertEquals("local_My_World_cafe1234", s.worldId);
        assertEquals(Store.CURRENT_SCHEMA, s.schemaVersion);
        assertTrue(s.jewels.isEmpty());
        assertFalse(Files.exists(modern));
        assertTrue(Files.isRegularFile(legacy));
        assertEquals(legacyV2, Files.readString(legacy, StandardCharsets.UTF_8));
    }

    @Test
    void corruptFileSetsLoadFailedBacksUpAndSuppressesDirtyFlush(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("broken.json");
        String corruptContent = "{ not valid json !!!";
        Files.writeString(file, corruptContent, StandardCharsets.UTF_8);

        Store s = Store.loadFrom(file, null, "broken", null);

        assertTrue(s.loadFailed);
        assertNotNull(s.loadError);
        List<Path> backups;
        try (var stream = Files.list(dir)) {
            backups = stream.filter(p -> p.getFileName().toString().startsWith("broken.json.corrupt-")).toList();
        }
        assertEquals(1, backups.size());
        assertEquals(corruptContent, Files.readString(backups.get(0), StandardCharsets.UTF_8));

        // markDirty / flushIfDueTo / saveTo must be silent no-ops under loadFailed
        s.settings.maxLevel = 77;
        s.markDirty();
        assertFalse(s.isDirty());
        s.flushIfDueTo(file);
        s.saveTo(file);
        assertEquals(corruptContent, Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    void saveCreatesBakClearsDirtyAndBacksOffOnWriteFailure(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("good.json");
        Store s = Store.loadFrom(file, null, "good", null);
        assertEquals(Store.CURRENT_SCHEMA, s.schemaVersion);
        assertEquals("good", s.worldId);

        s.markDirty();
        assertTrue(s.isDirty());
        s.saveTo(file);
        assertFalse(s.isDirty());
        assertEquals(0L, s.nextRetryAt());
        assertTrue(Files.isRegularFile(file));
        assertFalse(Files.isRegularFile(dir.resolve("good.json.bak")));

        s.settings.maxLevel = 80;
        s.markDirty();
        s.saveTo(file);
        assertFalse(s.isDirty());
        assertTrue(Files.isRegularFile(dir.resolve("good.json.bak")));

        // Force write failure by making <target>.tmp a non-empty directory
        Path badTarget = dir.resolve("unwritable.json");
        Path blockingTmpDir = dir.resolve("unwritable.json.tmp");
        Files.createDirectories(blockingTmpDir);
        Files.writeString(blockingTmpDir.resolve("keep"), "x", StandardCharsets.UTF_8);

        s.markDirty();
        s.saveTo(badTarget);
        assertTrue(s.isDirty());
        assertTrue(s.nextRetryAt() > System.currentTimeMillis() - 1000L);
        assertFalse(s.shouldFlush());
        s.flushIfDueTo(badTarget);
        assertFalse(Files.exists(badTarget));
    }

    @Test
    void removeMatchingJewelAndRestoreBatch() {
        Store s = new Store();
        Jewel byId = storedJewel("src|h1|1", "src", "{a:1}", 2.0);
        Jewel bySnbt = storedJewel("src|h2|1", "src", "{a:2}", 3.0);
        Jewel byFp = storedJewel("src|h3|1", "src", "{a:3,extra:9}", 4.0);
        Jewel otherSource = storedJewel("other|h4|1", "other", "{a:4}", 5.0);
        s.jewels.addAll(List.of(byId, bySnbt, byFp, otherSource));

        // 1. Exact ID match
        assertTrue(s.removeMatchingJewel(storedJewel("src|h1|1", "src", "{different}", 99.0), j -> "fp"));
        assertEquals(3, s.jewels.size());

        // 2. SNBT match after rescan ID shift
        assertTrue(s.removeMatchingJewel(storedJewel("src|h2|99", "src", "{a:2}", 99.0), j -> null));
        assertEquals(2, s.jewels.size());

        // 3. Fingerprint match within same sourceKey
        assertTrue(s.removeMatchingJewel(
                storedJewel("src|new|1", "src", "{reordered:true}", 4.0),
                j -> j.sourceKey + "|" + j.nums.get("mining_speed")));
        assertEquals(1, s.jewels.size());
        assertEquals("other|h4|1", s.jewels.get(0).id);

        // 4. Different sourceKey does not match even with identical SNBT/fingerprint
        assertFalse(s.removeMatchingJewel(
                storedJewel("src|x|1", "src", "{a:4}", 5.0),
                j -> String.valueOf(j.nums.get("mining_speed"))));
        assertEquals(1, s.jewels.size());

        // 5. restoreBatch unmarks collected and re-adds missing jewels without duplicating existing ones
        s.collected.add(byId.id);
        s.collected.add(otherSource.id);
        s.restoreBatch(List.of(byId, otherSource));
        assertTrue(s.collected.isEmpty());
        assertEquals(2, s.jewels.size());
        assertTrue(s.jewels.stream().anyMatch(j -> "src|h1|1".equals(j.id)));
        assertEquals(1, s.jewels.stream().filter(j -> "other|h4|1".equals(j.id)).count());
    }

    @Test
    void failedMigrationWriteKeepsLegacyIntactUntilRetry(@TempDir Path dir) throws Exception {
        Path legacy = dir.resolve("local_My_World.json");
        Path modern = dir.resolve("local_My_World_deadbeef.json");
        Path blockingTmpDir = dir.resolve("local_My_World_deadbeef.json.tmp");
        Path sentinel = blockingTmpDir.resolve("keep");
        Files.createDirectories(blockingTmpDir);
        Files.writeString(sentinel, "x", StandardCharsets.UTF_8);

        String legacyV1 = """
                {
                  "settings": {"extraCapacity": true, "extraCapacityAmount": 100},
                  "sources": [{"key": "chest:0", "kind": "CONTAINER", "label": "Chest"}],
                  "jewels": [{"id": "chest:0|a|1", "sourceKey": "chest:0", "kind": "STORED", "snbt": "{}"}]
                }
                """;
        Files.writeString(legacy, legacyV1, StandardCharsets.UTF_8);

        Store failedAttempt = Store.loadFrom(modern, legacy, "local_My_World_deadbeef", j -> true);
        assertTrue(failedAttempt.isDirty());
        assertTrue(Files.isRegularFile(legacy));
        assertFalse(Files.exists(dir.resolve("local_My_World.json.migrated-v1")));
        assertFalse(Files.exists(modern));

        // Removing the obstruction lets the same instance's retry save and retire legacy cleanly
        Files.delete(sentinel);
        Files.delete(blockingTmpDir);

        assertTrue(failedAttempt.saveTo(modern));
        assertFalse(failedAttempt.isDirty());
        assertEquals(1, failedAttempt.jewels.size());
        assertTrue(Files.isRegularFile(modern));
        assertFalse(Files.exists(legacy));
        assertTrue(Files.isRegularFile(dir.resolve("local_My_World.json.migrated-v1")));

        // Subsequent load reads the migrated modern file directly
        Store reloaded = Store.loadFrom(modern, legacy, "local_My_World_deadbeef", j -> true);
        assertFalse(reloaded.loadFailed);
        assertEquals(Store.CURRENT_SCHEMA, reloaded.schemaVersion);
        assertEquals(1, reloaded.jewels.size());
    }

    @Test
    void directSaveFailureOnCleanStoreMarksDirtyBacksOffAndFlushesOnUnload(@TempDir Path dir) throws Exception {
        Store s = new Store();
        s.schemaVersion = Store.CURRENT_SCHEMA;
        assertFalse(s.isDirty());

        Path target = dir.resolve("direct.json");
        Path blockingTmpDir = dir.resolve("direct.json.tmp");
        Path sentinel = blockingTmpDir.resolve("keep");
        Files.createDirectories(blockingTmpDir);
        Files.writeString(sentinel, "x", StandardCharsets.UTF_8);

        assertFalse(s.saveTo(target));
        assertTrue(s.isDirty());
        assertTrue(s.nextRetryAt() > System.currentTimeMillis() - 1000L);
        assertFalse(s.shouldFlush());
        assertFalse(Files.exists(target));

        Files.delete(sentinel);
        Files.delete(blockingTmpDir);

        // flushBeforeUnloadTo ignores retry backoff and clears dirty on success
        assertFalse(s.shouldFlush());
        s.flushBeforeUnloadTo(target);
        assertFalse(s.isDirty());
        assertEquals(0L, s.nextRetryAt());
        assertTrue(Files.isRegularFile(target));

        // Load-failed store ignores flushBeforeUnloadTo
        s.loadFailed = true;
        s.settings.maxLevel = 99;
        String before = Files.readString(target, StandardCharsets.UTF_8);
        s.flushBeforeUnloadTo(target);
        assertEquals(before, Files.readString(target, StandardCharsets.UTF_8));

        // flushCurrent is a safe no-op when no store is loaded
        Store.flushCurrent();
    }

    @Test
    void replaceSourceKeysRemovesAliasPreservesEnabledAndIncrementsRevision(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("chest_alias.json");
        Store s = Store.loadFrom(file, null, "chest_alias", j -> true);
        assertEquals(0L, s.revision());

        Source legacyHalf = new Source();
        legacyHalf.key = "CONTAINER@minecraft:overworld@10,64,20";
        legacyHalf.label = "Chest";
        legacyHalf.enabled = false;
        legacyHalf.needsRescan = true;
        s.sources.add(legacyHalf);
        s.jewels.add(storedJewel(legacyHalf.key + "|a|1", legacyHalf.key, "{a:1}", 1.0));
        s.needsRescan = true;

        Source canonical = new Source();
        canonical.key = "CONTAINER@minecraft:overworld@9,64,20";
        canonical.label = "Double Chest";
        canonical.enabled = true;
        canonical.needsRescan = true;

        s.replaceSourceKeysTo(
                canonical,
                List.of(storedJewel(canonical.key + "|b|1", canonical.key, "{b:2}", 2.0)),
                List.of(legacyHalf.key),
                file);

        assertEquals(1L, s.revision());
        assertNull(s.source(legacyHalf.key));
        assertNotNull(s.source(canonical.key));
        assertFalse(s.source(canonical.key).enabled);
        assertFalse(s.source(canonical.key).needsRescan);
        assertFalse(s.hasSourcesNeedingRescan());
        assertFalse(s.needsRescan);
        assertEquals(1, s.jewels.size());
        assertEquals(canonical.key, s.jewels.get(0).sourceKey);

        // When exact src.key already exists, prefer its enabled state over alias
        Source aliasEnabled = new Source();
        aliasEnabled.key = "CONTAINER@minecraft:overworld@11,64,20";
        aliasEnabled.enabled = true;
        s.sources.add(aliasEnabled);
        s.jewels.add(storedJewel(aliasEnabled.key + "|c|1", aliasEnabled.key, "{c:3}", 3.0));

        Source rescanned = new Source();
        rescanned.key = canonical.key;
        rescanned.label = "Double Chest";
        rescanned.enabled = true;

        s.replaceSourceKeysTo(
                rescanned,
                List.of(storedJewel(canonical.key + "|d|1", canonical.key, "{d:4}", 4.0)),
                List.of(aliasEnabled.key),
                file);

        assertEquals(2L, s.revision());
        assertNull(s.source(aliasEnabled.key));
        assertFalse(s.source(canonical.key).enabled);
        assertEquals(1, s.jewels.size());
    }

    @Test
    void migrationDisablesLegacyGenericHandheldSourceAndMarksRescan() {
        Store s = new Store();
        Source handheld = new Source();
        handheld.key = "CONTAINER@minecraft:overworld@handheld";
        handheld.label = "Backpack";
        handheld.enabled = true;
        Source normal = new Source();
        normal.key = "CONTAINER@minecraft:overworld@1,64,2";
        normal.label = "Chest";
        normal.enabled = true;
        s.sources.addAll(List.of(handheld, normal));
        s.jewels.addAll(List.of(
                storedJewel(handheld.key + "|h|1", handheld.key, "{}", 1.0),
                storedJewel(normal.key + "|n|1", normal.key, "{}", 2.0)));

        assertTrue(Store.migrate(s, j -> true));
        assertFalse(handheld.enabled);
        assertTrue(handheld.needsRescan);
        assertTrue(normal.enabled);
        assertFalse(normal.needsRescan);
        // Disabled legacy @handheld does not nag via hasSourcesNeedingRescan()
        assertFalse(s.needsRescan);
        assertFalse(s.hasSourcesNeedingRescan());
    }

    @Test
    void aliasMergeRemapsLockedPlanPreservesCollectedAndWorksWithToCollect(@TempDir Path dir) {
        Path file = dir.resolve("plan_remap.json");
        Store s = Store.loadFrom(file, null, "plan_remap", j -> true);

        String oldKey = "CONTAINER@minecraft:overworld@10,64,20";
        String newKey = "CONTAINER@minecraft:overworld@9,64,20";
        Source oldSrc = new Source();
        oldSrc.key = oldKey;
        oldSrc.kind = Source.Kind.CONTAINER;
        oldSrc.enabled = true;
        s.sources.add(oldSrc);

        Jewel collectedJewel = storedJewel(oldKey + "|h1|1", oldKey, "{a:1}", 2.0);
        Jewel remainingJewel = storedJewel(oldKey + "|h2|1", oldKey, "{a:2}", 3.0);
        s.jewels.addAll(List.of(collectedJewel, remainingJewel));
        s.plan = List.of(
                storedJewel(collectedJewel.id, oldKey, "{a:1}", 2.0),
                storedJewel(remainingJewel.id, oldKey, "{a:2}", 3.0));
        s.collected.add(collectedJewel.id);

        Source canonical = new Source();
        canonical.key = newKey;
        canonical.kind = Source.Kind.CONTAINER;
        Jewel rescannedRemaining = storedJewel(newKey + "|new|1", newKey, "{a:2}", 3.0);

        s.replaceSourceKeysTo(canonical, List.of(rescannedRemaining), List.of(oldKey), file);

        // Plan sourceKey remapped while id stays intact so collected remains valid
        assertEquals(newKey, s.plan.get(0).sourceKey);
        assertEquals(collectedJewel.id, s.plan.get(0).id);
        assertEquals(newKey, s.plan.get(1).sourceKey);
        assertTrue(s.collected.contains(collectedJewel.id));

        List<Jewel> pending = s.toCollect(newKey);
        assertEquals(1, pending.size());
        assertEquals(remainingJewel.id, pending.get(0).id);
        assertTrue(s.toCollect(oldKey).isEmpty());

        assertTrue(s.removeMatchingJewel(pending.get(0), j -> null));
        assertTrue(s.jewels.isEmpty());
    }

    @Test
    void rescanningLegacyHandheldPreservesEnabledOrLeavesUuidIndependent(@TempDir Path dir) {
        Path file = dir.resolve("handheld_rescan.json");
        Store s = new Store();
        Source handheld = new Source();
        handheld.key = "CONTAINER@minecraft:overworld@handheld";
        handheld.kind = Source.Kind.CONTAINER;
        handheld.enabled = true;
        s.sources.add(handheld);
        assertTrue(Store.migrate(s, j -> true));
        assertFalse(handheld.enabled);
        assertTrue(handheld.needsRescan);
        assertFalse(s.hasSourcesNeedingRescan());

        // Rescanning the same legacy @handheld key clears needsRescan and preserves exactOld.enabled (false)
        Source sameKeyRescan = new Source();
        sameKeyRescan.key = handheld.key;
        sameKeyRescan.kind = Source.Kind.CONTAINER;
        s.replaceSourceKeysTo(sameKeyRescan, List.of(), List.of(), file);
        assertFalse(s.source(handheld.key).enabled);
        assertFalse(s.source(handheld.key).needsRescan);

        // Scanning a UUID-backed handheld keeps legacy @handheld disabled and ignored
        Store s2 = new Store();
        Source legacy2 = new Source();
        legacy2.key = "CONTAINER@minecraft:overworld@handheld";
        legacy2.kind = Source.Kind.CONTAINER;
        s2.sources.add(legacy2);
        assertTrue(Store.migrate(s2, j -> true));

        Source uuidBp = new Source();
        uuidBp.key = "CONTAINER@global@handheld:bp-uuid-1";
        uuidBp.kind = Source.Kind.CONTAINER;
        s2.replaceSourceKeysTo(uuidBp, List.of(), List.of(), file);
        assertFalse(s2.source(legacy2.key).enabled);
        assertTrue(s2.source(uuidBp.key).enabled);
        assertFalse(s2.hasSourcesNeedingRescan());
    }

    @Test
    void sanitizesNullElementsAndNullSettingsCollectionsOnLoad(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("null_nested.json");
        Files.writeString(file, """
                {
                  "schemaVersion": 2,
                  "settings": {
                    "targets": null,
                    "flags": null,
                    "uniques": null
                  },
                  "sources": [
                    null,
                    {"key": "no_kind"},
                    {"key": "ok", "kind": "CONTAINER", "label": "Chest"},
                    {"key": "no_label", "kind": "AE2"}
                  ],
                  "jewels": [
                    null,
                    {"id": "ok|1", "sourceKey": "ok", "snbt": "{}", "nums": {"mining_speed": null}, "flags": [null, "smelting"], "extras": null}
                  ],
                  "plan": [{"id": "ok|1", "sourceKey": "ok", "snbt": "{}"}],
                  "collected": [null, "ok|1"]
                }
                """, StandardCharsets.UTF_8);

        Store s = Store.loadFrom(file, null, "null_nested", j -> true);
        assertFalse(s.loadFailed);
        assertNotNull(s.settings.targets);
        assertNotNull(s.settings.flags);
        assertNotNull(s.settings.uniques);
        assertEquals(2, s.sources.size());
        assertEquals("ok", s.sources.get(0).key);
        assertEquals("ME Network", s.source("no_label").label);
        assertEquals(1, s.jewels.size());
        assertTrue(s.jewels.get(0).nums.isEmpty());
        assertEquals(1, s.jewels.get(0).flags.size());
        assertNotNull(s.jewels.get(0).extras);
        assertEquals(1, s.plan.size());
        assertEquals(1, s.collected.size());
    }

    @Test
    void quarantinesInvalidStoredJewelsMarksSourceAndInvalidatesUnsafePlan(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("bad_stored.json");
        Files.writeString(file, """
                {
                  "schemaVersion": 2,
                  "sources": [{"key": "chest:1", "kind": "CONTAINER", "label": "Chest"}],
                  "jewels": [
                    {"id": "chest:1|missing_snbt|1", "sourceKey": "chest:1", "kind": "STORED"},
                    {"id": "craft:smelting", "kind": "CRAFT", "name": "Smelting"},
                    {"id": "chest:1|good|1", "sourceKey": "chest:1", "kind": "STORED", "snbt": "{ok:1}"}
                  ],
                  "plan": [
                    {"id": "chest:1|missing_snbt|1", "sourceKey": "chest:1", "kind": "STORED"}
                  ],
                  "collected": ["chest:1|missing_snbt|1"]
                }
                """, StandardCharsets.UTF_8);

        Store s = Store.loadFrom(file, null, "bad_stored", j -> true);
        assertEquals(2, s.jewels.size());
        assertTrue(s.source("chest:1").needsRescan);
        assertTrue(s.needsRescan);
        assertTrue(s.hasSourcesNeedingRescan());
        assertNull(s.plan);
        assertTrue(s.collected.isEmpty());
    }

    @Test
    void exactIdRemovalAndRestoreRequireMatchingSourceKey() {
        Store s = new Store();
        Jewel other = storedJewel("shared_id", "srcB", "{b:1}", 2.0);
        s.jewels.add(other);

        // Target with same id but different sourceKey must not remove srcB's jewel
        assertFalse(s.removeMatchingJewel(storedJewel("shared_id", "srcA", "{a:1}", 1.0), j -> null));
        assertEquals(1, s.jewels.size());

        // restoreBatch checks (id, sourceKey) pair so srcA's jewel is still restored
        Jewel targetA = storedJewel("shared_id", "srcA", "{a:1}", 1.0);
        s.collected.add(targetA.id);
        s.restoreBatch(List.of(targetA));
        assertTrue(s.collected.isEmpty());
        assertEquals(2, s.jewels.size());
    }

    @Test
    void unloadCurrentClearsCachedStore() {
        Store prev = Store.currentForTest();
        try {
            Store cached = new Store();
            cached.schemaVersion = Store.CURRENT_SCHEMA;
            Store.setCurrentForTest(cached);
            Store.unloadCurrent();
            assertNull(Store.currentForTest());
        } finally {
            Store.setCurrentForTest(prev);
        }
    }

    @Test
    void retiresLegacyPositionKeyedEnderChestAndPlacedBackpackAliases(@TempDir Path dir) {
        Path file = dir.resolve("alias_retire.json");
        Store s = Store.loadFrom(file, null, "alias_retire", j -> true);

        Source oldPos = new Source();
        oldPos.key = "CONTAINER@minecraft:overworld@5,64,5";
        oldPos.kind = Source.Kind.CONTAINER;
        oldPos.label = "Ender Chest";
        oldPos.enabled = true;
        s.sources.add(oldPos);
        s.jewels.add(storedJewel(oldPos.key + "|e|1", oldPos.key, "{e:1}", 1.0));

        Source ender = new Source();
        ender.key = "CONTAINER@global@ender_chest:player-uuid";
        ender.kind = Source.Kind.CONTAINER;
        ender.label = "Ender Chest";
        s.replaceSourceKeysTo(
                ender,
                List.of(storedJewel(ender.key + "|e2|1", ender.key, "{e:1}", 1.0)),
                List.of(oldPos.key),
                file);

        assertNull(s.source(oldPos.key));
        assertNotNull(s.source(ender.key));
        assertEquals(1, s.jewels.size());
        assertEquals(ender.key, s.jewels.get(0).sourceKey);
    }

    @Test
    void failedUnloadRetainsDirtyStoreInPendingUnsavedUntilRetrySucceeds(@TempDir Path dir) throws Exception {
        Store prev = Store.currentForTest();
        Store.clearPendingUnsavedForTest();
        try {
            Path target = dir.resolve("server_test.json");
            Path blockingTmpDir = dir.resolve("server_test.json.tmp");
            Path sentinel = blockingTmpDir.resolve("keep");
            Files.createDirectories(blockingTmpDir);
            Files.writeString(sentinel, "x", StandardCharsets.UTF_8);

            Store dirty = Store.loadFrom(target, null, "server_test", j -> true);
            dirty.settings.maxLevel = 73;
            dirty.markDirty();
            Store.setCurrentForTest(dirty);

            Store.unloadCurrentTo(target);
            assertNull(Store.currentForTest());
            assertTrue(Store.hasPendingUnsaved());
            assertEquals(dirty, Store.pendingUnsaved("server_test"));
            assertFalse(Files.exists(target));

            // Removing the obstruction and calling retryPendingUnsavedTo flushes automatically
            Files.delete(sentinel);
            Files.delete(blockingTmpDir);

            Store.makeRetryDueForTest(dirty);
            Store.retryPendingUnsavedTo(target);
            assertFalse(Store.hasPendingUnsaved());
            assertNull(Store.pendingUnsaved("server_test"));
            assertTrue(Files.isRegularFile(target));
        } finally {
            Store.clearPendingUnsavedForTest();
            Store.setCurrentForTest(prev);
        }
    }

    @Test
    void schema2To3DisablesWirelessWithoutWipingPlanAndReenablesOnRescan(@TempDir Path dir) {
        Path file = dir.resolve("v2_wireless.json");
        Store s = new Store();
        s.schemaVersion = 2;
        s.worldId = "server_play.example.com";
        Source wireless = new Source();
        wireless.key = "AE2@minecraft:overworld@wireless";
        wireless.kind = Source.Kind.AE2;
        wireless.enabled = true;
        Source legacyEnder = new Source();
        legacyEnder.key = "CONTAINER@minecraft:overworld@5,64,5";
        legacyEnder.kind = Source.Kind.CONTAINER;
        legacyEnder.label = "Ender Chest";
        legacyEnder.enabled = true;
        s.sources.addAll(List.of(wireless, legacyEnder));

        Jewel planned = storedJewel(wireless.key + "|p|1", wireless.key, "{p:1}", 2.0);
        s.plan = List.of(planned);
        s.collected.add(planned.id);

        assertTrue(Store.migrate(s, j -> {
            throw new AssertionError("schema 2->3 must not reparse jewels");
        }));
        assertEquals(Store.CURRENT_SCHEMA, s.schemaVersion);
        assertFalse(wireless.enabled);
        assertTrue(wireless.needsRescan);
        // Legacy server Ender Chest keeps user's enabled state intact and only sets needsRescan
        assertTrue(legacyEnder.enabled);
        assertTrue(legacyEnder.needsRescan);
        // Plan and collected are preserved across schema 2->3
        assertNotNull(s.plan);
        assertEquals(1, s.collected.size());
        // Disabled @wireless does not nag; legacy position Ender Chest still does until rescanned/forgotten
        assertTrue(s.hasSourcesNeedingRescan());

        s.sources.remove(legacyEnder);
        assertFalse(s.hasSourcesNeedingRescan());

        // Rescanning the same @wireless key clears needsRescan and preserves exactOld.enabled (false)
        Source rescanned = new Source();
        rescanned.key = wireless.key;
        rescanned.kind = Source.Kind.AE2;
        s.replaceSourceKeysTo(rescanned, List.of(), List.of(), file);
        assertFalse(s.source(wireless.key).enabled);
        assertFalse(s.source(wireless.key).needsRescan);
    }

    @Test
    void schema2To3BackupWritesV2BakWithoutOverwritingV1Bak(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("server_baks.json");
        Path v1Bak = dir.resolve("server_baks.json.v1.bak");
        Path v2Bak = dir.resolve("server_baks.json.v2.bak");
        Files.writeString(v1Bak, "{\"v1\":true}", StandardCharsets.UTF_8);
        String v2Json = """
                {
                  "schemaVersion": 2,
                  "worldId": "server_baks",
                  "sources": [{"key": "AE2@minecraft:overworld@wireless", "kind": "AE2", "label": "ME", "enabled": true}],
                  "jewels": []
                }
                """;
        Files.writeString(file, v2Json, StandardCharsets.UTF_8);

        Store s = Store.loadFrom(file, null, "server_baks", j -> true);
        assertEquals(Store.CURRENT_SCHEMA, s.schemaVersion);
        assertEquals("{\"v1\":true}", Files.readString(v1Bak, StandardCharsets.UTF_8));
        assertTrue(Files.isRegularFile(v2Bak));
        assertEquals(v2Json, Files.readString(v2Bak, StandardCharsets.UTF_8));
    }

    @Test
    void legacyLocalizedEnderChestMigrationPreservesEnabledAndRescansCleanly(@TempDir Path dir) {
        Path file = dir.resolve("server_ender.json");
        Store s = new Store();
        s.schemaVersion = 2;
        s.worldId = "server_ender";
        Source en = new Source();
        en.key = "CONTAINER@minecraft:overworld@1,64,1";
        en.kind = Source.Kind.CONTAINER;
        en.label = "Ender Chest";
        en.enabled = true;
        Source de = new Source();
        de.key = "CONTAINER@minecraft:overworld@2,64,2";
        de.kind = Source.Kind.CONTAINER;
        de.label = "Endertruhe";
        de.enabled = false;
        s.sources.addAll(List.of(en, de));

        assertTrue(Store.migrate(s, null));
        assertTrue(en.enabled);
        assertTrue(en.needsRescan);
        assertFalse(de.enabled);
        assertTrue(de.needsRescan);

        Source enUuid = new Source();
        enUuid.key = "CONTAINER@global@ender_chest:uuid-en";
        enUuid.kind = Source.Kind.CONTAINER;
        enUuid.label = "Ender Chest";
        s.replaceSourceKeysTo(enUuid, List.of(), List.of(en.key), file);
        assertTrue(s.source(enUuid.key).enabled);
        assertFalse(s.source(enUuid.key).needsRescan);

        Source deUuid = new Source();
        deUuid.key = "CONTAINER@global@ender_chest:uuid-de";
        deUuid.kind = Source.Kind.CONTAINER;
        deUuid.label = "Endertruhe";
        s.replaceSourceKeysTo(deUuid, List.of(), List.of(de.key), file);
        assertFalse(s.source(deUuid.key).enabled);
        assertFalse(s.source(deUuid.key).needsRescan);
    }

    @Test
    void planOwnerUuidIsolatesMultiplayerPlans() {
        Store server = new Store();
        server.worldId = "server_play.example.com";
        server.plan = List.of(storedJewel("s|1", "src", "{}", 1.0));
        server.planOwnerUuid = "uuid-a";

        assertTrue(server.isPlanOwnedBy("uuid-a"));
        assertFalse(server.isPlanOwnedBy("uuid-b"));
        assertFalse(server.isPlanOwnedBy(null));

        // Legacy null-owner plans are quarantined on multiplayer until unlocked/replanned
        server.planOwnerUuid = null;
        assertFalse(server.isPlanOwnedBy("uuid-b"));

        // Singleplayer plans remain usable regardless of owner UUID
        Store sp = new Store();
        sp.worldId = "local_world";
        sp.plan = List.of(storedJewel("s|1", "src", "{}", 1.0));
        sp.planOwnerUuid = "uuid-a";
        assertTrue(sp.isPlanOwnedBy("uuid-b"));
        sp.planOwnerUuid = null;
        assertTrue(sp.isPlanOwnedBy(null));
    }

    @Test
    void futureSchemaSetsLoadFailedAndRefusesOverwrite(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("server_future.json");
        String futureJson = """
                {
                  "schemaVersion": 99,
                  "worldId": "server_future",
                  "futureField": {"keep": true}
                }
                """;
        Files.writeString(file, futureJson, StandardCharsets.UTF_8);

        Store s = Store.loadFrom(file, null, "server_future", j -> true);
        assertTrue(s.loadFailed);
        assertNotNull(s.loadError);
        assertTrue(s.loadError.contains("v99"));
        assertFalse(s.saveTo(file));
        assertEquals(futureJson, Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    void recognizesCrossLanguageMc118EnderChestLabels(@TempDir Path dir) throws Exception {
        assertTrue(Store.isLegacyEnderChestLabel("Ender Chest"));
        assertTrue(Store.isLegacyEnderChestLabel("Endertruhe"));
        assertTrue(Store.isLegacyEnderChestLabel("Baule di ender"));
        assertTrue(Store.isLegacyEnderChestLabel("Skrzynia Endu"));
        assertTrue(Store.isLegacyEnderChestLabel("末影箱"));
        assertTrue(Store.isLegacyEnderChestLabel("エンダーチェスト"));
        assertTrue(Store.isLegacyEnderChestLabel("Baú de ender"));
        assertTrue(Store.isLegacyEnderChestLabel("Эндер-сундук"));
        assertTrue(Store.isLegacyEnderChestLabel("엔더 상자"));
        assertTrue(Store.isLegacyEnderChestLabel("終界箱"));
        assertTrue(Store.isLegacyEnderChestLabel("Enderkista"));
        assertFalse(Store.isLegacyEnderChestLabel("Chest"));

        // Schema-3 server_* stores also flag legacy position-keyed Ender Chests without changing enabled
        Path file = dir.resolve("server_v3_ender.json");
        Files.writeString(file, """
                {
                  "schemaVersion": 3,
                  "worldId": "server_v3_ender",
                  "sources": [
                    {"key": "CONTAINER@minecraft:overworld@1,64,1", "kind": "CONTAINER", "label": "Эндер-сундук", "enabled": true},
                    {"key": "CONTAINER@minecraft:overworld@2,64,2", "kind": "CONTAINER", "label": "終界箱", "enabled": false}
                  ]
                }
                """, StandardCharsets.UTF_8);
        Store s = Store.loadFrom(file, null, "server_v3_ender", j -> true);
        assertTrue(s.source("CONTAINER@minecraft:overworld@1,64,1").needsRescan);
        assertTrue(s.source("CONTAINER@minecraft:overworld@1,64,1").enabled);
        assertTrue(s.source("CONTAINER@minecraft:overworld@2,64,2").needsRescan);
        assertFalse(s.source("CONTAINER@minecraft:overworld@2,64,2").enabled);
        assertTrue(s.hasSourcesNeedingRescan());
    }

    @Test
    void uncertainCollectedBlocksToCollectAndClearsOnReplan() {
        Store s = new Store();
        s.worldId = "local_test";
        Source src = new Source();
        src.key = "src";
        src.kind = Source.Kind.CONTAINER;
        src.label = "Chest";
        s.sources.add(src);
        Jewel j1 = storedJewel("src|1", "src", "{a:1}", 2.0);
        Jewel j2 = storedJewel("src|2", "src", "{a:2}", 3.0);
        s.plan = List.of(j1, j2);
        s.uncertainCollected.add(j1.id);

        List<Jewel> pending = s.toCollect("src");
        assertEquals(1, pending.size());
        assertEquals(j2.id, pending.get(0).id);

        s.uncertainCollected.clear();
        assertEquals(2, s.toCollect("src").size());

        // needsRescan or missing source returns empty from toCollect
        src.needsRescan = true;
        assertTrue(s.toCollect("src").isEmpty());
        assertTrue(s.toCollect("missing").isEmpty());
    }

    @Test
    void detectsAmbiguousLegacySiblingWorldFolders(@TempDir Path root) throws Exception {
        Path savesDir = root.resolve("saves");
        Path dataDir = root.resolve("data");
        Files.createDirectories(savesDir);
        Files.createDirectories(dataDir);
        Files.createDirectories(savesDir.resolve("Test"));
        assertFalse(Store.isAmbiguousLegacy(savesDir, "Test", "Test"));
        assertEquals("local_Test", Store.singleplayerWorldKey(dataDir, savesDir, "Test", "Test"));

        Files.createDirectories(savesDir.resolve("Test (1)"));
        assertTrue(Store.isAmbiguousLegacy(savesDir, "Test", "Test"));
        assertTrue(Store.isAmbiguousLegacy(savesDir, "Test", "Test (1)"));
        assertFalse(Store.isAmbiguousLegacy(savesDir, "OtherWorld", "OtherWorld"));

        String legacyV1 = """
                {"settings": {"extraCapacity": true, "extraCapacityAmount": 100}, "jewels": []}
                """;
        Path legacyFile = dataDir.resolve("local_Test.json");
        Files.writeString(legacyFile, legacyV1, StandardCharsets.UTF_8);

        // Open Test first, then Test (1)
        String keyTest = Store.singleplayerWorldKey(dataDir, savesDir, "Test", "Test");
        String keyTest1 = Store.singleplayerWorldKey(dataDir, savesDir, "Test", "Test (1)");
        assertTrue(keyTest.startsWith("local_Test_"));
        assertTrue(keyTest1.startsWith("local_Test__1__"));
        assertFalse(keyTest.equals(keyTest1));

        Store sTest = Store.loadFrom(dataDir.resolve(keyTest + ".json"), legacyFile, keyTest, j -> true, true);
        Store sTest1 = Store.loadFrom(dataDir.resolve(keyTest1 + ".json"), legacyFile, keyTest1, j -> true, true);
        assertEquals(keyTest, sTest.worldId);
        assertEquals(keyTest1, sTest1.worldId);
        assertEquals(legacyV1, Files.readString(legacyFile, StandardCharsets.UTF_8));

        // Open Test (1) first, then Test — legacy file remains untouched either way
        Store sTest1Rev = Store.loadFrom(dataDir.resolve(keyTest1 + ".json"), legacyFile, keyTest1, j -> true, true);
        Store sTestRev = Store.loadFrom(dataDir.resolve(keyTest + ".json"), legacyFile, keyTest, j -> true, true);
        assertEquals(keyTest1, sTest1Rev.worldId);
        assertEquals(keyTest, sTestRev.worldId);
        assertEquals(legacyV1, Files.readString(legacyFile, StandardCharsets.UTF_8));

        // Direct ambiguous primary file with schema < 2 is write-protected (loadFailed) and refuses overwrite
        Store directBlocked = Store.loadFrom(legacyFile, null, "local_Test", j -> true, true);
        assertTrue(directBlocked.loadFailed);
        assertNotNull(directBlocked.loadError);
        assertFalse(directBlocked.saveTo(legacyFile));
        directBlocked.markDirty();
        directBlocked.flushIfDueTo(legacyFile);
        assertEquals(legacyV1, Files.readString(legacyFile, StandardCharsets.UTF_8));
    }

    @Test
    void singleplayerKeyStaysStableWhenSiblingCreatedOrRemoved(@TempDir Path root) throws Exception {
        Path savesDir = root.resolve("saves");
        Path dataDir = root.resolve("data");
        Files.createDirectories(savesDir.resolve("Test"));
        Files.createDirectories(dataDir);

        // Create and save schema-3 store for Test
        String initialKey = Store.singleplayerWorldKey(dataDir, savesDir, "Test", "Test");
        assertEquals("local_Test", initialKey);
        Path storeFile = dataDir.resolve(initialKey + ".json");
        Store s = Store.loadFrom(storeFile, null, initialKey, j -> true);
        s.settings.maxLevel = 77;
        assertTrue(s.saveTo(storeFile));

        // Creating sibling "Test (1)" must NOT change Test's key or lose its data
        Files.createDirectories(savesDir.resolve("Test (1)"));
        String keyWithSibling = Store.singleplayerWorldKey(dataDir, savesDir, "Test", "Test");
        assertEquals("local_Test", keyWithSibling);
        Store reloadedWithSibling = Store.loadFrom(storeFile, null, keyWithSibling, j -> true);
        assertEquals(Integer.valueOf(77), reloadedWithSibling.settings.maxLevel);

        // Removing sibling "Test (1)" keeps Test's key and data intact
        Files.delete(savesDir.resolve("Test (1)"));
        String keyAfterRemove = Store.singleplayerWorldKey(dataDir, savesDir, "Test", "Test");
        assertEquals("local_Test", keyAfterRemove);
        Store reloadedAfterRemove = Store.loadFrom(storeFile, null, keyAfterRemove, j -> true);
        assertEquals(Integer.valueOf(77), reloadedAfterRemove.settings.maxLevel);
    }

    @Test
    void renamedSanitizedCollisionAndCorruptPlainFileHandledSafely(@TempDir Path root) throws Exception {
        Path savesDir = root.resolve("saves");
        Path dataDir = root.resolve("data");
        Files.createDirectories(savesDir.resolve("A_B"));
        Files.createDirectories(savesDir.resolve("A B"));
        Files.createDirectories(dataDir);

        String legacyV1 = """
                {"settings": {"extraCapacity": true, "extraCapacityAmount": 100}, "jewels": []}
                """;
        Path plainAB = dataDir.resolve("local_A_B.json");
        Files.writeString(plainAB, legacyV1, StandardCharsets.UTF_8);

        // Renamed world A_B (levelName "Beta") vs world A B (levelName "A B") in both orders
        String keyRenamed = Store.singleplayerWorldKey(dataDir, savesDir, "Beta", "A_B");
        String keySpaced = Store.singleplayerWorldKey(dataDir, savesDir, "A B", "A B");
        assertTrue(keyRenamed.startsWith("local_A_B_"));
        assertTrue(keySpaced.startsWith("local_A_B_"));
        assertFalse(keyRenamed.equals(keySpaced));
        assertEquals(keySpaced, Store.singleplayerWorldKey(dataDir, savesDir, "A B", "A B"));
        assertEquals(keyRenamed, Store.singleplayerWorldKey(dataDir, savesDir, "Beta", "A_B"));
        assertEquals(legacyV1, Files.readString(plainAB, StandardCharsets.UTF_8));

        // Corrupt plain file (ver < 0) with sibling folder still returns plainKey so loadFailed triggers
        Path corruptSaves = root.resolve("corruptSaves");
        Path corruptData = root.resolve("corruptData");
        Files.createDirectories(corruptSaves.resolve("World"));
        Files.createDirectories(corruptSaves.resolve("World (1)"));
        Files.createDirectories(corruptData);
        Path corruptPlain = corruptData.resolve("local_World.json");
        Files.writeString(corruptPlain, "{not valid json", StandardCharsets.UTF_8);

        String corruptKey = Store.singleplayerWorldKey(corruptData, corruptSaves, "World", "World");
        assertEquals("local_World", corruptKey);
        Store loadedCorrupt = Store.loadFrom(corruptPlain, null, corruptKey, j -> true);
        assertTrue(loadedCorrupt.loadFailed);
    }

    @Test
    void loadsFullEnderChestNamesResourceAndPersistsLegacyEnderChecked(@TempDir Path dir) throws Exception {
        assertTrue(Store.isLegacyEnderChestLabel("Enderitová truhla"));
        assertTrue(Store.isLegacyEnderChestLabel("Ender-arkku"));
        assertTrue(Store.isLegacyEnderChestLabel("Ender Sandığı"));

        Path file = dir.resolve("server_checked.json");
        Store s = Store.loadFrom(file, null, "server_checked", j -> true);
        Source posEnder = new Source();
        posEnder.key = "CONTAINER@minecraft:overworld@1,64,1";
        posEnder.kind = Source.Kind.CONTAINER;
        posEnder.label = "Ender Chest";
        s.replaceSourceKeysTo(posEnder, List.of(), List.of(), file);
        assertTrue(s.source(posEnder.key).legacyEnderChecked);
        assertFalse(s.source(posEnder.key).needsRescan);

        // Reloading must NOT re-flag a freshly scanned schema-3 source named "Ender Chest"
        Store reloaded = Store.loadFrom(file, null, "server_checked", j -> true);
        assertTrue(reloaded.source(posEnder.key).legacyEnderChecked);
        assertFalse(reloaded.source(posEnder.key).needsRescan);
        assertFalse(reloaded.hasSourcesNeedingRescan());
    }

    @Test
    void forceDisabledOverridesPriorEnabledAndWirelessRescanRule(@TempDir Path dir) {
        Path file = dir.resolve("force_disabled.json");
        Store s = Store.loadFrom(file, null, "force_disabled", j -> true);
        Source wireless = new Source();
        wireless.key = "AE2@minecraft:overworld@wireless";
        wireless.kind = Source.Kind.AE2;
        wireless.enabled = false;
        wireless.needsRescan = true;
        s.sources.add(wireless);

        Source rescanned = new Source();
        rescanned.key = wireless.key;
        rescanned.kind = Source.Kind.AE2;
        rescanned.enabled = true;
        s.replaceSourceKeysTo(rescanned, List.of(), List.of(), true, file);
        assertFalse(s.source(wireless.key).enabled);
        assertFalse(s.source(wireless.key).needsRescan);
        assertTrue(s.source(wireless.key).legacyEnderChecked);
    }

    @Test
    void caseInsensitiveSiblingCollisionAndNegativeSchemaHandledSafely(@TempDir Path root) throws Exception {
        Path savesDir = root.resolve("saves");
        Path dataDir = root.resolve("data");
        Files.createDirectories(savesDir.resolve("A_B"));
        Files.createDirectories(savesDir.resolve("a b"));
        Files.createDirectories(dataDir);

        String legacyV1 = """
                {"settings": {"extraCapacity": true, "extraCapacityAmount": 100}, "jewels": []}
                """;
        Path plainAB = dataDir.resolve("local_A_B.json");
        Files.writeString(plainAB, legacyV1, StandardCharsets.UTF_8);

        assertTrue(Store.isAmbiguousLegacy(savesDir, "A_B", "A_B"));
        assertTrue(Store.isAmbiguousLegacy(savesDir, "a b", "a b"));
        String k1 = Store.singleplayerWorldKey(dataDir, savesDir, "A_B", "A_B");
        String k2 = Store.singleplayerWorldKey(dataDir, savesDir, "a b", "a b");
        assertTrue(k1.startsWith("local_A_B_"));
        assertTrue(k2.startsWith("local_a_b_"));
        assertFalse(k1.equalsIgnoreCase(k2));
        // Reverse order yields identical keys and leaves legacy file untouched
        assertEquals(k2, Store.singleplayerWorldKey(dataDir, savesDir, "a b", "a b"));
        assertEquals(k1, Store.singleplayerWorldKey(dataDir, savesDir, "A_B", "A_B"));
        assertEquals(legacyV1, Files.readString(plainAB, StandardCharsets.UTF_8));

        // Negative schema version sets loadFailed and refuses overwrite
        Path negFile = dataDir.resolve("server_neg.json");
        String negJson = """
                {"schemaVersion": -1, "worldId": "server_neg", "jewels": []}
                """;
        Files.writeString(negFile, negJson, StandardCharsets.UTF_8);
        Store neg = Store.loadFrom(negFile, null, "server_neg", j -> true);
        assertTrue(neg.loadFailed);
        assertNotNull(neg.loadError);
        assertFalse(neg.saveTo(negFile));
        neg.markDirty();
        neg.flushIfDueTo(negFile);
        assertEquals(negJson, Files.readString(negFile, StandardCharsets.UTF_8));
    }

    @Test
    void numberedSuffixSanitizedCaseInsensitiveCollisionPreservesLegacyFile(@TempDir Path root) throws Exception {
        Path savesDir = root.resolve("saves");
        Path dataDir = root.resolve("data");
        Files.createDirectories(savesDir.resolve("A_B"));
        Files.createDirectories(savesDir.resolve("a b (1)"));
        Files.createDirectories(dataDir);

        String legacyV1 = """
                {"settings": {"extraCapacity": true, "extraCapacityAmount": 100}, "jewels": []}
                """;
        Path plainAB = dataDir.resolve("local_A_B.json");
        Files.writeString(plainAB, legacyV1, StandardCharsets.UTF_8);

        assertTrue(Store.isAmbiguousLegacy(savesDir, "A_B", "A_B"));
        assertTrue(Store.isAmbiguousLegacy(savesDir, "a b", "a b (1)"));

        // Opening order 1: A_B then a b (1)
        String kAB = Store.singleplayerWorldKey(dataDir, savesDir, "A_B", "A_B");
        String kab1 = Store.singleplayerWorldKey(dataDir, savesDir, "a b", "a b (1)");
        assertTrue(kAB.startsWith("local_A_B_"));
        assertTrue(kab1.startsWith("local_a_b__1__"));
        assertFalse(kAB.equalsIgnoreCase(kab1));
        assertEquals(legacyV1, Files.readString(plainAB, StandardCharsets.UTF_8));

        // Opening order 2: a b (1) then A_B
        assertEquals(kab1, Store.singleplayerWorldKey(dataDir, savesDir, "a b", "a b (1)"));
        assertEquals(kAB, Store.singleplayerWorldKey(dataDir, savesDir, "A_B", "A_B"));
        assertEquals(legacyV1, Files.readString(plainAB, StandardCharsets.UTF_8));
    }

    @Test
    void siblingLevelDatDisplayNameCollisionPreservesLegacyFileInBothOrders(@TempDir Path root) throws Exception {
        Path savesDir = root.resolve("saves");
        Path dataDir = root.resolve("data");
        Path origDir = savesDir.resolve("Original");
        Path sharedDir = savesDir.resolve("Shared");
        Files.createDirectories(origDir);
        Files.createDirectories(sharedDir);
        Files.createDirectories(dataDir);

        String legacyV1 = """
                {"settings": {"extraCapacity": true, "extraCapacityAmount": 100}, "jewels": []}
                """;
        Path legacyShared = dataDir.resolve("local_Shared.json");
        Files.writeString(legacyShared, legacyV1, StandardCharsets.UTF_8);

        java.util.function.Function<Path, String> fakeLevelNames = dir -> {
            String name = dir.getFileName().toString();
            return ("Original".equals(name) || "Shared".equals(name)) ? "Shared" : null;
        };

        assertTrue(Store.isAmbiguousLegacy(savesDir, "Shared", "Original", fakeLevelNames));
        assertTrue(Store.isAmbiguousLegacy(savesDir, "Shared", "Shared", fakeLevelNames));

        String keyOrig = Store.singleplayerWorldKey(dataDir, savesDir, "Shared", "Original", fakeLevelNames);
        String keyShared = Store.singleplayerWorldKey(dataDir, savesDir, "Shared", "Shared", fakeLevelNames);
        assertEquals("local_Original", keyOrig);
        assertTrue(keyShared.startsWith("local_Shared_"));

        // Order 1: Original then Shared
        Store sOrig1 = Store.loadFrom(dataDir.resolve(keyOrig + ".json"), null, keyOrig, j -> true, true);
        Store sShared1 = Store.loadFrom(dataDir.resolve(keyShared + ".json"), null, keyShared, j -> true, true);
        assertEquals(keyOrig, sOrig1.worldId);
        assertEquals(keyShared, sShared1.worldId);
        assertEquals(legacyV1, Files.readString(legacyShared, StandardCharsets.UTF_8));

        // Order 2: Shared then Original
        Store sShared2 = Store.loadFrom(dataDir.resolve(keyShared + ".json"), null, keyShared, j -> true, true);
        Store sOrig2 = Store.loadFrom(dataDir.resolve(keyOrig + ".json"), null, keyOrig, j -> true, true);
        assertEquals(keyShared, sShared2.worldId);
        assertEquals(keyOrig, sOrig2.worldId);
        assertEquals(legacyV1, Files.readString(legacyShared, StandardCharsets.UTF_8));

        // Direct attempt to load local_Shared.json under ambiguity is write-protected
        Store blocked = Store.loadFrom(legacyShared, null, "local_Shared", j -> true, true);
        assertTrue(blocked.loadFailed);
        assertFalse(blocked.saveTo(legacyShared));
        assertEquals(legacyV1, Files.readString(legacyShared, StandardCharsets.UTF_8));
    }

    @Test
    void skipsSiblingReadsForSchema3AndFailsClosedOnUnreadableLevelDat(@TempDir Path root) throws Exception {
        Path savesDir = root.resolve("saves");
        Path dataDir = root.resolve("data");
        Path active = savesDir.resolve("Main");
        Path sibling = savesDir.resolve("Other");
        Path nonWorld = savesDir.resolve("backups");
        Files.createDirectories(active);
        Files.createDirectories(sibling);
        Files.createDirectories(nonWorld);
        Files.createDirectories(dataDir);

        // 1. Established schema-3 store performs ZERO sibling level.dat reads
        Path v3File = dataDir.resolve("local_Main.json");
        Files.writeString(v3File, "{\"schemaVersion\": 3, \"worldId\": \"local_Main\"}", StandardCharsets.UTF_8);
        AtomicInteger reads = new AtomicInteger();
        Store loadedV3 = Store.loadSingleplayer(v3File, savesDir, "Main", "Main", "local_Main", v3File,
                j -> true, dir -> {
                    reads.incrementAndGet();
                    return "Other";
                });
        assertEquals(Store.CURRENT_SCHEMA, loadedV3.schemaVersion);
        assertEquals(0, reads.get());

        // 2. Non-world dir (no level.dat / level.dat_old) returns null (not ambiguous)
        assertNull(Store.readLevelDatName(nonWorld, p -> "should_not_be_called"));

        // 3. Present-but-corrupt level.dat returns UNREADABLE_LEVEL_NAME (never trusts stale level.dat_old)
        Path mainDat = sibling.resolve("level.dat");
        Path oldDat = sibling.resolve("level.dat_old");
        Files.writeString(mainDat, "corrupt", StandardCharsets.UTF_8);
        Files.writeString(oldDat, "valid-old", StandardCharsets.UTF_8);
        assertEquals(Store.UNREADABLE_LEVEL_NAME, Store.readLevelDatName(sibling,
                p -> p.getFileName().toString().equals("level.dat_old") ? "RecoveredName" : null));

        // 3b. Missing level.dat with readable level.dat_old falls back to level.dat_old
        Files.delete(mainDat);
        assertEquals("RecoveredName", Store.readLevelDatName(sibling,
                p -> p.getFileName().toString().equals("level.dat_old") ? "RecoveredName" : null));

        // 4. Both unreadable -> UNREADABLE_LEVEL_NAME -> fails closed in isAmbiguousLegacy and preserves v1 file
        Files.writeString(mainDat, "corrupt", StandardCharsets.UTF_8);
        assertEquals(Store.UNREADABLE_LEVEL_NAME, Store.readLevelDatName(sibling, p -> null));
        assertTrue(Store.isAmbiguousLegacy(savesDir, "Main", "Main",
                dir -> Store.UNREADABLE_LEVEL_NAME));
        Path legacyV1 = dataDir.resolve("local_Unreadable.json");
        String v1Text = "{\"settings\": {\"extraCapacity\": true, \"extraCapacityAmount\": 100}, \"jewels\": []}";
        Files.writeString(legacyV1, v1Text, StandardCharsets.UTF_8);
        Store blockedUnreadable = Store.loadSingleplayer(legacyV1, savesDir, "Main", "Main", "local_Unreadable", legacyV1,
                j -> true, dir -> Store.UNREADABLE_LEVEL_NAME);
        assertTrue(blockedUnreadable.loadFailed);
        assertEquals(v1Text, Files.readString(legacyV1, StandardCharsets.UTF_8));
    }

    @Test
    void replaceSourceKeysDoesNotRewriteForeignPlanOrForeignEnderTarget(@TempDir Path dir) {
        Path file = dir.resolve("server_foreign.json");
        Store s = Store.loadFrom(file, null, "server_foreign", j -> true);
        Source oldSrc = new Source();
        oldSrc.key = "CONTAINER@minecraft:overworld@1,64,1";
        oldSrc.kind = Source.Kind.CONTAINER;
        oldSrc.label = "Ender Chest";
        s.sources.add(oldSrc);
        Jewel planned = storedJewel(oldSrc.key + "|p|1", oldSrc.key, "{p:1}", 2.0);
        s.plan = List.of(planned);
        s.planOwnerUuid = "owner-uuid";

        // 1. Foreign player rescanning into their own Ender Chest key must not rewrite owner's plan
        Source foreignEnder = new Source();
        foreignEnder.key = "CONTAINER@global@ender_chest:other-uuid";
        foreignEnder.kind = Source.Kind.CONTAINER;
        foreignEnder.label = "Ender Chest";
        s.replaceSourceKeysTo(foreignEnder, List.of(), List.of(oldSrc.key), false, file, "other-uuid");
        assertEquals(oldSrc.key, s.plan.get(0).sourceKey);

        // 2. Even when activeUuid owns the plan, rewriting onto a foreign @ender_chest:<uuid> target is blocked
        s.replaceSourceKeysTo(foreignEnder, List.of(), List.of(oldSrc.key), false, file, "owner-uuid");
        assertEquals(oldSrc.key, s.plan.get(0).sourceKey);
    }

    @Test
    void multiplayerWorldKeyAlwaysHashesUnsafeIpAndMigratesLegacyV1(@TempDir Path dataDir) throws Exception {
        String ip = "play.example.com:25565";
        String hashed = Store.multiplayerWorldKey(dataDir, ip);
        assertTrue(hashed.startsWith("server_play.example.com_25565_"));

        Path plainFile = dataDir.resolve("server_play.example.com_25565.json");
        Path hashedFile = dataDir.resolve(hashed + ".json");

        // Always returns hashed even if plain file is v3, corrupt -1, or unreadable directory
        String v3Text = "{\"schemaVersion\": 3, \"worldId\": \"server_play.example.com_25565\"}";
        Files.writeString(plainFile, v3Text, StandardCharsets.UTF_8);
        assertEquals(hashed, Store.multiplayerWorldKey(dataDir, ip));
        Store sNoMigrateV3 = Store.loadMultiplayer(hashedFile, plainFile, hashed, j -> true);
        assertEquals(hashed, sNoMigrateV3.worldId);
        assertFalse(Files.exists(hashedFile));
        assertEquals(v3Text, Files.readString(plainFile, StandardCharsets.UTF_8));

        String corruptText = "{\"schemaVersion\": -1}";
        Files.writeString(plainFile, corruptText, StandardCharsets.UTF_8);
        assertEquals(hashed, Store.multiplayerWorldKey(dataDir, ip));
        Store sNoMigrateCorrupt = Store.loadMultiplayer(hashedFile, plainFile, hashed, j -> true);
        assertFalse(sNoMigrateCorrupt.loadFailed);
        assertEquals(corruptText, Files.readString(plainFile, StandardCharsets.UTF_8));

        // Session 1: legacy v1 plain file migrates cleanly to hashedFile and retires plainFile
        Files.writeString(plainFile, "{\"schemaVersion\": 1, \"settings\": {\"extraCapacity\": true, \"extraCapacityAmount\": 100}, \"jewels\": []}",
                StandardCharsets.UTF_8);
        Store session1 = Store.loadMultiplayer(hashedFile, plainFile, hashed, j -> true);
        assertEquals(hashed, session1.worldId);
        assertEquals(Store.CURRENT_SCHEMA, session1.schemaVersion);
        assertEquals(10, session1.settings.extraCapacityAmount);
        assertTrue(Files.isRegularFile(hashedFile));
        assertFalse(Files.exists(plainFile));
        assertTrue(Files.isRegularFile(dataDir.resolve("server_play.example.com_25565.json.migrated-v1")));

        // Session 2: loads migrated hashedFile directly
        Store session2 = Store.loadMultiplayer(hashedFile, plainFile, hashed, j -> true);
        assertEquals(hashed, session2.worldId);
        assertEquals(Store.CURRENT_SCHEMA, session2.schemaVersion);
    }

    @Test
    void cachedSpResolutionDistinguishesUncheckedFromInvalidNegativeSchema(@TempDir Path root) throws Exception {
        Path savesDir = root.resolve("saves");
        Path dataDir = root.resolve("data");
        Files.createDirectories(savesDir.resolve("World"));
        Files.createDirectories(savesDir.resolve("World (1)"));
        Files.createDirectories(dataDir);

        Path legacyV1 = dataDir.resolve("local_World.json");
        String v1Text = "{\"settings\": {\"extraCapacity\": true, \"extraCapacityAmount\": 100}, \"jewels\": []}";
        Files.writeString(legacyV1, v1Text, StandardCharsets.UTF_8);

        // plainChecked == false falls through to loadSingleplayer ambiguity check
        Store.SpResolution unchecked = new Store.SpResolution("local_World", false, 0, false);
        Store blocked = Store.loadFromCachedResolution(unchecked, legacyV1, savesDir, "World", "World", "local_World",
                legacyV1, j -> true, dir -> null);
        assertTrue(blocked.loadFailed);
        assertEquals(v1Text, Files.readString(legacyV1, StandardCharsets.UTF_8));

        // plainChecked == true with negative schema -2 goes directly to loadFrom -> loadFailed without collision
        Path negFile = dataDir.resolve("local_Neg.json");
        String negText = "{\"schemaVersion\": -2}";
        Files.writeString(negFile, negText, StandardCharsets.UTF_8);
        Store.SpResolution checkedNeg = new Store.SpResolution("local_Neg", false, -2, true);
        Store neg = Store.loadFromCachedResolution(checkedNeg, negFile, savesDir, "Neg", "Neg", "local_Neg",
                negFile, j -> true, dir -> null);
        assertTrue(neg.loadFailed);
        assertTrue(neg.loadError.contains("-2"));
        assertEquals(negText, Files.readString(negFile, StandardCharsets.UTF_8));
    }

    @Test
    void validateAndSanitizeFiltersNonFiniteValuesAndClearsPlanOwner(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("nonfinite.json");
        Files.writeString(file, """
                {
                  "schemaVersion": 3,
                  "settings": {
                    "targets": {
                      "mining_speed": {"value": 10.0, "rank": 1},
                      "durability": {"value": 1e309, "rank": 2}
                    }
                  },
                  "sources": [{"key": "src", "kind": "CONTAINER", "label": "Chest"}],
                  "jewels": [
                    {"id": "src|1", "sourceKey": "src", "snbt": "{}", "nums": {"mining_speed": 2.0, "reach": 1e309}}
                  ],
                  "plan": [{"id": "src|bad", "sourceKey": "src", "kind": "STORED"}],
                  "planOwnerUuid": "uuid-a",
                  "collected": ["src|bad"]
                }
                """, StandardCharsets.UTF_8);

        Store s = Store.loadFrom(file, null, "nonfinite", j -> true);
        assertTrue(s.settings.targets.containsKey("mining_speed"));
        assertFalse(s.settings.targets.containsKey("durability"));
        assertTrue(s.jewels.get(0).nums.containsKey("mining_speed"));
        assertFalse(s.jewels.get(0).nums.containsKey("reach"));
        assertTrue(s.source("src").needsRescan);
        assertNull(s.plan);
        assertNull(s.planOwnerUuid);
        assertTrue(s.collected.isEmpty());

        // Plan jewel with valid snbt/id/sourceKey but non-finite double in nums also clears plan & planOwnerUuid
        Path planNonFinite = dir.resolve("plan_nonfinite.json");
        Files.writeString(planNonFinite, """
                {
                  "schemaVersion": 3,
                  "sources": [{"key": "src", "kind": "CONTAINER", "label": "Chest"}],
                  "jewels": [{"id": "src|1", "sourceKey": "src", "snbt": "{}", "nums": {"mining_speed": 2.0}}],
                  "plan": [{"id": "src|1", "sourceKey": "src", "kind": "STORED", "snbt": "{}", "nums": {"mining_speed": 1e309}}],
                  "planOwnerUuid": "uuid-a",
                  "collected": ["src|1"]
                }
                """, StandardCharsets.UTF_8);

        Store s2 = Store.loadFrom(planNonFinite, null, "plan_nonfinite", j -> true);
        assertTrue(s2.source("src").needsRescan);
        assertNull(s2.plan);
        assertNull(s2.planOwnerUuid);
        assertTrue(s2.collected.isEmpty());
    }

    @Test
    void retainIfUnsavedAndProbeFileBehavior(@TempDir Path dir) throws Exception {
        Store.clearPendingUnsavedForTest();
        try {
            Store dirty = Store.loadFrom(dir.resolve("local_keep.json"), null, "local_keep", j -> true);
            dirty.markDirty();
            Store.retainIfUnsaved(dirty);
            assertTrue(Store.hasPendingUnsaved());
            assertEquals(dirty, Store.pendingUnsaved("local_keep"));
        } finally {
            Store.clearPendingUnsavedForTest();
        }

        assertEquals(Store.FilePresence.MISSING, Store.probeFile(dir.resolve("absent")));
        Path regular = dir.resolve("present.json");
        Files.writeString(regular, "{}", StandardCharsets.UTF_8);
        assertEquals(Store.FilePresence.PRESENT, Store.probeFile(regular));
        assertEquals(Store.FilePresence.UNREADABLE, Store.probeFile(dir));
    }

    @Test
    void sanitizesLegacyAffinitySettingsWithoutTouchingJewelFlags(@TempDir Path dir) throws Exception {
        Path chestFile = dir.resolve("local_chest_affinities.json");
        Files.writeString(chestFile, """
                {
                  "schemaVersion": 3,
                  "settings": {
                    "flags": ["wooden_affinity", "ornate_affinity", "smelting"]
                  },
                  "sources": [{"key": "src", "kind": "CONTAINER", "label": "Chest"}],
                  "jewels": [
                    {
                      "id": "src|j1|1",
                      "sourceKey": "src",
                      "kind": "STORED",
                      "size": 10,
                      "flags": ["wooden_affinity", "coin_affinity"],
                      "snbt": "{}"
                    }
                  ]
                }
                """, StandardCharsets.UTF_8);
        Store chestStore = Store.loadFrom(chestFile, null, "local_chest_affinities", j -> true);
        assertFalse(chestStore.loadFailed);
        assertFalse(chestStore.isDirty());
        assertEquals(3, chestStore.schemaVersion);
        assertTrue(chestStore.settings.flags.contains("looter_affinity"));
        assertTrue(chestStore.settings.flags.contains("smelting"));
        assertFalse(chestStore.settings.flags.contains("wooden_affinity"));
        assertFalse(chestStore.settings.flags.contains("ornate_affinity"));
        assertTrue(chestStore.jewels.get(0).flags.contains("wooden_affinity"));
        assertTrue(chestStore.jewels.get(0).flags.contains("coin_affinity"));

        // Save + reload idempotence and older-VH planner contract (unsupported Looter drops cleanly).
        assertTrue(chestStore.saveTo(chestFile));
        Store chestReloaded = Store.loadFrom(chestFile, null, "local_chest_affinities", j -> true);
        assertEquals(3, chestReloaded.schemaVersion);
        assertEquals(chestStore.settings.flags, chestReloaded.settings.flags);
        assertEquals(Set.of("smelting"), Planner.requiredFlags(chestReloaded.settings, false));
        assertEquals(Set.of("looter_affinity", "smelting"),
                Planner.requiredFlags(chestReloaded.settings, true));

        Path coinOnlyFile = dir.resolve("local_coin_only.json");
        Files.writeString(coinOnlyFile, """
                {
                  "schemaVersion": 3,
                  "settings": {
                    "flags": ["coin_affinity", "hydrovoid"]
                  }
                }
                """, StandardCharsets.UTF_8);
        Store coinStore = Store.loadFrom(coinOnlyFile, null, "local_coin_only", j -> true);
        assertFalse(coinStore.isDirty());
        assertFalse(coinStore.settings.flags.contains("coin_affinity"));
        assertFalse(coinStore.settings.flags.contains("looter_affinity"));
        assertTrue(coinStore.settings.flags.contains("hydrovoid"));

        Path mixedFile = dir.resolve("local_mixed.json");
        Files.writeString(mixedFile, """
                {
                  "schemaVersion": 3,
                  "settings": {
                    "flags": ["gilded_affinity", "living_affinity", null, "coin_affinity", "looter_affinity", "smelting"]
                  },
                  "sources": [{"key": "src", "kind": "CONTAINER", "label": "Chest"}],
                  "jewels": [
                    {
                      "id": "src|p1|1",
                      "sourceKey": "src",
                      "kind": "STORED",
                      "size": 10,
                      "flags": ["gilded_affinity", "living_affinity", "coin_affinity"],
                      "snbt": "{}"
                    }
                  ],
                  "plan": [
                    {
                      "id": "src|p1|1",
                      "sourceKey": "src",
                      "kind": "STORED",
                      "size": 10,
                      "flags": ["gilded_affinity", "living_affinity", "coin_affinity"],
                      "snbt": "{}"
                    }
                  ]
                }
                """, StandardCharsets.UTF_8);
        Store mixedStore = Store.loadFrom(mixedFile, null, "local_mixed", j -> true);
        assertFalse(mixedStore.isDirty());
        assertEquals(Set.of("looter_affinity", "smelting"), mixedStore.settings.flags);
        assertEquals(Set.of("gilded_affinity", "living_affinity", "coin_affinity"),
                mixedStore.jewels.get(0).flags);
        assertNotNull(mixedStore.plan);
        assertEquals(Set.of("gilded_affinity", "living_affinity", "coin_affinity"),
                mixedStore.plan.get(0).flags);
    }
}
