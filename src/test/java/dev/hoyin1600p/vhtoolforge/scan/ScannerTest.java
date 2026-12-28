package dev.hoyin1600p.vhtoolforge.scan;

import dev.hoyin1600p.vhtoolforge.model.Jewel;
import dev.hoyin1600p.vhtoolforge.model.Source;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ScannerTest {
    private static Source source(String key, Source.Kind kind) {
        Source s = new Source();
        s.key = key;
        s.kind = kind;
        return s;
    }

    private static Jewel jewel(String sourceKey, String snbt) {
        Jewel j = new Jewel();
        j.sourceKey = sourceKey;
        j.snbt = snbt;
        return j;
    }

    @Test
    void doubleChestKeysCanonicalizeRegardlessOfClickedHalf() {
        String dim = "minecraft:overworld";
        assertTrue(Scanner.compareCoords(10, 64, -5, 11, 64, -5) < 0);
        assertEquals(
                Scanner.canonicalChestKey(dim, 11, 64, -5),
                Scanner.otherChestHalfKey(dim, 10, 64, -5, 11, 64, -5)
        );
        assertEquals(
                Scanner.canonicalChestKey(dim, 11, 64, -5),
                Scanner.otherChestHalfKey(dim, 11, 64, -5, 10, 64, -5)
        );
        assertEquals("CONTAINER@minecraft:overworld@10,64,-5", Scanner.canonicalChestKey(dim, 10, 64, -5));
    }

    @Test
    void enderChestKeyIsGlobalAcrossPositionsAndDimensionsAndPerPlayer() {
        assertEquals("CONTAINER@global@ender_chest", Scanner.enderChestKey());
        String p1 = "11111111-1111-1111-1111-111111111111";
        String p2 = "22222222-2222-2222-2222-222222222222";
        assertEquals("CONTAINER@global@ender_chest:" + p1, Scanner.enderChestKey(p1));
        assertNotEquals(Scanner.enderChestKey(p1), Scanner.enderChestKey(p2));
        assertEquals("CONTAINER@global@ender_chest", Scanner.enderChestKey("  "));
    }

    @Test
    void placedSophisticatedStorageBlockUsesPositionKeyEvenWithUuid() {
        String uuid = "123e4567-e89b-12d3-a456-426614174000";
        assertEquals(
                "CONTAINER@minecraft:overworld@10,64,20",
                Scanner.sophisticatedIdentityKey(false, "minecraft:overworld", 10, 64, 20, uuid)
        );
    }

    @Test
    void placedBackpackUsesUuidKey() {
        String uuid = "123e4567-e89b-12d3-a456-426614174000";
        assertEquals(
                "CONTAINER@global@handheld:" + uuid,
                Scanner.sophisticatedIdentityKey(true, "minecraft:overworld", 10, 64, 20, uuid)
        );
    }

    @Test
    void nestedBackpackUsesItsOwnUuidKey() {
        String parentUuid = "123e4567-e89b-12d3-a456-426614174000";
        String childUuid = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
        String parentKey = Scanner.sophisticatedIdentityKey(true, "minecraft:overworld", 10, 64, 20, parentUuid);
        String childKey = Scanner.sophisticatedIdentityKey(true, "minecraft:overworld", 10, 64, 20, childUuid);
        assertEquals("CONTAINER@global@handheld:" + childUuid, childKey);
        assertNotEquals(parentKey, childKey);
    }

    @Test
    void handheldBackpackUuidKeyIsDimensionIndependent() {
        String uuid = "123e4567-e89b-12d3-a456-426614174000";
        String overworld = Scanner.handheldKey("minecraft:overworld", uuid);
        String nether = Scanner.handheldKey("minecraft:the_nether", uuid);
        String vault = Scanner.handheldKey("the_vault:vault", uuid);

        assertEquals("CONTAINER@global@handheld:" + uuid, overworld);
        assertEquals(overworld, nether);
        assertEquals(overworld, vault);
    }

    @Test
    void genericHandheldWithoutUuidKeepsDimension() {
        assertEquals("CONTAINER@minecraft:overworld@handheld", Scanner.handheldKey("minecraft:overworld", null));
        assertEquals("CONTAINER@minecraft:the_nether@handheld", Scanner.handheldKey("minecraft:the_nether", "  "));
    }

    @Test
    void buildSourceKeyFormatsKindDimensionAndLocation() {
        assertEquals("AE2@minecraft:overworld@1,2,3", Scanner.buildSourceKey(Source.Kind.AE2, "minecraft:overworld", "1,2,3"));
        assertEquals("RS@minecraft:overworld@4,5,6", Scanner.buildSourceKey(Source.Kind.RS, "minecraft:overworld", "4,5,6"));
        assertEquals("RS@the_vault:vault@wireless", Scanner.buildSourceKey(Source.Kind.RS, "the_vault:vault", "wireless"));
        assertEquals("AE2@global@grid:12345", Scanner.buildSourceKey(Source.Kind.AE2, "global", "grid:12345"));
        assertEquals("RS@global@node:minecraft:overworld:10,64,20",
                Scanner.buildSourceKey(Source.Kind.RS, "global", "node:minecraft:overworld:10,64,20"));
    }

    @Test
    void enderChestIdentityRequiresThreeRowsAndMatchingTitle() {
        // TranslatableComponent("container.enderchest") + 3 rows matches independently of click-binding/container flag
        assertTrue(Scanner.isEnderChestIdentity(3, "Ender Chest", "container.enderchest", "Ender Chest", false));
        assertTrue(Scanner.isEnderChestIdentity(3, "Truhe", "container.enderchest", "Ender Chest", false));
        // Plain-text title still requires corroborating block or PlayerEnderChestContainer
        assertTrue(Scanner.isEnderChestIdentity(3, "Ender Chest", null, "Ender Chest", true));
        assertFalse(Scanner.isEnderChestIdentity(3, "Ender Chest", null, "Ender Chest", false));
        // Wrong row count or unrelated title is rejected
        assertFalse(Scanner.isEnderChestIdentity(6, "Ender Chest", "container.enderchest", "Ender Chest", true));
        assertFalse(Scanner.isEnderChestIdentity(3, "Chest", "container.chest", "Ender Chest", true));
    }

    @Test
    void findMatchingNetworkKeysDetectsDuplicatesWithoutMutating() {
        Source wired = source("AE2@minecraft:overworld@1,2,3", Source.Kind.AE2);
        Source wireless = source("AE2@minecraft:overworld@wireless", Source.Kind.AE2);
        Source rs = source("RS@minecraft:overworld@4,5,6", Source.Kind.RS);
        List<Source> sources = List.of(wired, rs);
        List<Jewel> jewels = List.of(
                jewel(wired.key, "{id:1}"),
                jewel(wired.key, "{id:2}"),
                jewel(rs.key, "{id:1}"),
                jewel(rs.key, "{id:2}")
        );
        List<Jewel> found = List.of(
                jewel(wireless.key, "{id:2}"),
                jewel(wireless.key, "{id:1}")
        );

        List<String> matches = Scanner.findMatchingNetworkKeys(wireless, found, sources, jewels);
        assertEquals(List.of(wired.key), matches);
        // Existing lists remain untouched
        assertEquals(2, sources.size());
        assertEquals(4, jewels.size());
    }

    @Test
    void shouldForceDisableDuplicateCoversAllFiveCases() {
        Source otherAccepted = source("AE2@minecraft:overworld@wireless", Source.Kind.AE2);
        otherAccepted.allowDuplicateNetwork = true;
        Source otherNotAccepted = source("AE2@minecraft:overworld@9,9,9", Source.Kind.AE2);
        otherNotAccepted.allowDuplicateNetwork = false;

        // 1. New source (old == null)
        assertTrue(Scanner.shouldForceDisableDuplicate(true, null, List.of(otherAccepted)));

        // 2. Old source needsRescan
        Source rescan = source("AE2@minecraft:overworld@1,2,3", Source.Kind.AE2);
        rescan.needsRescan = true;
        rescan.allowDuplicateNetwork = true;
        assertTrue(Scanner.shouldForceDisableDuplicate(true, rescan, List.of(otherAccepted)));

        // 3. Accepted on this side
        Source thisAccepted = source("AE2@minecraft:overworld@1,2,3", Source.Kind.AE2);
        thisAccepted.allowDuplicateNetwork = true;
        assertFalse(Scanner.shouldForceDisableDuplicate(true, thisAccepted, List.of(otherNotAccepted)));

        // 4. Accepted on every matched enabled source (other side)
        Source oldPlain = source("AE2@minecraft:overworld@1,2,3", Source.Kind.AE2);
        assertFalse(Scanner.shouldForceDisableDuplicate(true, oldPlain, List.of(otherAccepted)));

        // 5. Not accepted on this side or all matched enabled sources
        assertTrue(Scanner.shouldForceDisableDuplicate(true, oldPlain, List.of(otherNotAccepted)));
        assertTrue(Scanner.shouldForceDisableDuplicate(true, oldPlain, List.of(otherAccepted, otherNotAccepted)));

        // No duplicate detected
        assertFalse(Scanner.shouldForceDisableDuplicate(false, null, List.of()));
    }

    @Test
    void isDuplicateCountedHandlesEnableBDisableARescanA() {
        Source b = source("AE2@minecraft:overworld@wireless", Source.Kind.AE2);
        b.enabled = true;
        b.allowDuplicateNetwork = true;

        Source a = source("AE2@minecraft:overworld@1,2,3", Source.Kind.AE2);
        a.enabled = false;
        a.allowDuplicateNetwork = false;
        a.needsRescan = false;

        boolean forceDisabled = Scanner.shouldForceDisableDuplicate(true, a, List.of(b));
        assertFalse(forceDisabled);
        assertFalse(Scanner.isDuplicateCounted(forceDisabled, a, a.key));

        // When A is enabled and accepted, counted is true
        a.enabled = true;
        assertTrue(Scanner.isDuplicateCounted(false, a, a.key));

        // Force-disabled is never counted
        assertFalse(Scanner.isDuplicateCounted(true, a, a.key));

        // Legacy @wireless needsRescan counts once re-enabled when not force-disabled
        Source legacyWireless = source("AE2@minecraft:overworld@wireless", Source.Kind.AE2);
        legacyWireless.enabled = false;
        legacyWireless.needsRescan = true;
        assertTrue(Scanner.isDuplicateCounted(false, legacyWireless, legacyWireless.key));
        assertFalse(Scanner.isDuplicateCounted(true, legacyWireless, legacyWireless.key));
    }

    @Test
    void isPositionContainerKeyAcceptsOnlyCoordinateContainers() {
        assertTrue(Scanner.isPositionContainerKey("CONTAINER@minecraft:overworld@10,64,-20"));
        assertTrue(Scanner.isPositionContainerKey("CONTAINER@minecraft:the_nether@-5,12,0"));

        assertFalse(Scanner.isPositionContainerKey(null));
        assertFalse(Scanner.isPositionContainerKey("AE2@minecraft:overworld@0,0,0"));
        assertFalse(Scanner.isPositionContainerKey("RS@minecraft:overworld@0,0,0"));
        assertFalse(Scanner.isPositionContainerKey("CONTAINER@global@ender_chest:abc-123"));
        assertFalse(Scanner.isPositionContainerKey("CONTAINER@minecraft:overworld@handheld"));
        assertFalse(Scanner.isPositionContainerKey("CONTAINER@minecraft:overworld@handheld:abc-123"));
        assertFalse(Scanner.isPositionContainerKey("CONTAINER@minecraft:overworld@wireless"));
        assertFalse(Scanner.isPositionContainerKey("CONTAINER@minecraft:overworld@notcoords"));
    }
}
