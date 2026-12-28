package dev.hoyin1600p.vhtoolforge.plan;

import dev.hoyin1600p.vhtoolforge.data.Store;
import dev.hoyin1600p.vhtoolforge.model.Jewel;
import dev.hoyin1600p.vhtoolforge.model.Settings;
import dev.hoyin1600p.vhtoolforge.model.Source;
import dev.hoyin1600p.vhtoolforge.pack.PackConfig;
import dev.hoyin1600p.vhtoolforge.stat.BaseType;
import dev.hoyin1600p.vhtoolforge.stat.StatIds;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Covers the Planner helpers that run without Minecraft (nothing here touches ToolMaterial or the pack config). */
class PlannerTest {
    private static Settings settings(BaseType type) {
        Settings s = new Settings();
        s.baseType = type.name();
        return s;
    }

    @Test
    void rankCountSkipsHammerSizeOnNonHammers() {
        assertEquals(8, Planner.rankCount(settings(BaseType.PICK)));
        assertEquals(9, Planner.rankCount(settings(BaseType.HAMMER)));
    }

    @Test
    void unknownBaseTypeCountsAsPick() {
        Settings s = new Settings();
        s.baseType = "NOT_A_TYPE";
        assertEquals(8, Planner.rankCount(s));
    }

    @Test
    void weightFallsWithRankAndUnrankedIsOne() {
        Settings s = settings(BaseType.PICK);
        assertEquals(1, Planner.weight(s, null));
        assertEquals(9, Planner.weight(s, 1));
        assertEquals(2, Planner.weight(s, 8));
        assertEquals(1, Planner.weight(s, 20));
        assertEquals(10, Planner.weight(settings(BaseType.HAMMER), 1));
    }

    @Test
    void requiredFlagsAreTickedMustHavesOnly() {
        Settings s = settings(BaseType.PICK);
        s.flags.addAll(List.of(StatIds.PICKING, StatIds.AXING, StatIds.HAMMERING, StatIds.SOULBOUND,
                StatIds.LOOTER_AFFINITY, StatIds.SMELTING, StatIds.HYDROVOID));
        // Own base flag (picking), base-only (hammering) and nice-to-have (soulbound) are left out.
        assertEquals(Set.of(StatIds.AXING, StatIds.LOOTER_AFFINITY, StatIds.SMELTING, StatIds.HYDROVOID), Planner.requiredFlags(s));
        // When Looter Affinity is unsupported by the active VH build, it is filtered out.
        assertEquals(Set.of(StatIds.AXING, StatIds.SMELTING, StatIds.HYDROVOID), Planner.requiredFlags(s, false));
    }

    @Test
    void requiredFlagsIgnoresLegacyAffinities() {
        Settings s = settings(BaseType.PICK);
        s.flags.addAll(List.of(
                StatIds.WOODEN_AFFINITY, StatIds.ORNATE_AFFINITY, StatIds.GILDED_AFFINITY,
                StatIds.LIVING_AFFINITY, StatIds.COIN_AFFINITY,
                StatIds.LOOTER_AFFINITY, StatIds.SMELTING));
        assertEquals(Set.of(StatIds.LOOTER_AFFINITY, StatIds.SMELTING), Planner.requiredFlags(s, true));
        assertEquals(Set.of(StatIds.SMELTING), Planner.requiredFlags(s, false));
    }

    @Test
    void resolveTickedUniqueUsesPoolOrMarksOverMaxLevel() {
        PackConfig.UniqueJewel u = new PackConfig.UniqueJewel(
                "the_vault:kaleidoscope", "Kaleidoscope", new PackConfig.SizeRange(0, 0, 1),
                Map.of(), Set.of(StatIds.COIN_AFFINITY), List.of(), null, true);
        Settings.UniqueChoice c = new Settings.UniqueChoice();
        c.on = true;

        Jewel ownedInRange = new Jewel();
        ownedInRange.sourceKey = "chest1";
        ownedInRange.uniqueKey = "the_vault:kaleidoscope";
        ownedInRange.level = 50;
        assertSame(ownedInRange, Planner.resolveTickedUnique(u, c, 60, List.of(ownedInRange), List.of(ownedInRange), Set.of("chest1")));

        Jewel ownedOverMax = new Jewel();
        ownedOverMax.sourceKey = "chest1";
        ownedOverMax.uniqueKey = "the_vault:kaleidoscope";
        ownedOverMax.level = 85;
        Jewel placeholderOver = Planner.resolveTickedUnique(u, c, 60, List.of(), List.of(ownedOverMax), Set.of("chest1"));
        assertNotNull(placeholderOver);
        assertEquals(Jewel.Kind.UNIQUE_TICKED, placeholderOver.kind);
        assertTrue(placeholderOver.overMaxLevel);

        Jewel placeholderDisabledSource = Planner.resolveTickedUnique(u, c, 60, List.of(), List.of(ownedOverMax), Set.of());
        assertFalse(placeholderDisabledSource.overMaxLevel);
    }

    @Test
    void unknownSizeUniqueHasSizeKnownFalse() {
        PackConfig.UniqueJewel unknown = new PackConfig.UniqueJewel(
                "the_vault:mystery", "Mystery", new PackConfig.SizeRange(0, 0, 1),
                Map.of(), Set.of(), List.of(), null, false);
        assertFalse(unknown.sizeKnown());
    }

    @Test
    void requiredFlagsEmptyWhenNothingTicked() {
        assertTrue(Planner.requiredFlags(settings(BaseType.AXE)).isEmpty());
    }

    @Test
    void eligibleSourceKeysExcludesDisabledAndNeedsRescanSources() {
        Store store = new Store();
        Source ok = new Source();
        ok.key = "ok";
        ok.kind = Source.Kind.CONTAINER;
        ok.enabled = true;
        Source disabled = new Source();
        disabled.key = "disabled";
        disabled.kind = Source.Kind.CONTAINER;
        disabled.enabled = false;
        Source stale = new Source();
        stale.key = "stale";
        stale.kind = Source.Kind.CONTAINER;
        stale.enabled = true;
        stale.needsRescan = true;
        store.sources.addAll(List.of(ok, disabled, stale));

        assertEquals(Set.of("ok"), Planner.eligibleSourceKeys(store));
    }

    @Test
    void eligibleSourceKeysIsolatesEnderChestsPerPlayerOnMultiplayer() {
        Store store = new Store();
        store.settings = new Settings();
        Source chest = new Source();
        chest.key = "CONTAINER@minecraft:overworld@1,64,2";
        chest.kind = Source.Kind.CONTAINER;
        Source acctA = new Source();
        acctA.key = "CONTAINER@global@ender_chest:uuid-a";
        acctA.kind = Source.Kind.CONTAINER;
        Source acctB = new Source();
        acctB.key = "CONTAINER@global@ender_chest:uuid-b";
        acctB.kind = Source.Kind.CONTAINER;
        Source legacyUnsuffixed = new Source();
        legacyUnsuffixed.key = "CONTAINER@global@ender_chest";
        legacyUnsuffixed.kind = Source.Kind.CONTAINER;
        store.sources.addAll(List.of(chest, acctA, acctB, legacyUnsuffixed));

        // Singleplayer keeps legacy unsuffixed Ender Chest and active player's suffixed Ender Chest
        store.worldId = "local_world";
        assertEquals(Set.of(chest.key, acctB.key, legacyUnsuffixed.key),
                Planner.eligibleSourceKeys(store, "uuid-b"));
        assertEquals(Set.of(chest.key, legacyUnsuffixed.key),
                Planner.eligibleSourceKeys(store, null));

        // Multiplayer excludes both other accounts and unsuffixed legacy Ender Chests
        store.worldId = "server_play.example.com";
        assertEquals(Set.of(chest.key, acctB.key),
                Planner.eligibleSourceKeys(store, "uuid-b"));
        assertEquals(Set.of(chest.key),
                Planner.eligibleSourceKeys(store, null));
    }

    @Test
    void baseHelpersFollowBaseType() {
        assertEquals(StatIds.HAMMERING, Planner.baseFlag(settings(BaseType.HAMMER)));
        assertTrue(Planner.hammer(settings(BaseType.HAMMER)));
        assertEquals(StatIds.AXING, Planner.baseFlag(settings(BaseType.AXE)));
    }
}
