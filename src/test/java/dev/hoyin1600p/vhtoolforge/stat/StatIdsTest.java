package dev.hoyin1600p.vhtoolforge.stat;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StatIdsTest {
    @Test
    void numberStatIdsAreVhAttributePaths() {
        assertEquals("mining_speed", StatIds.MINING_SPEED);
        assertEquals("item_quantity", StatIds.ITEM_QUANTITY);
        assertEquals("item_rarity", StatIds.ITEM_RARITY);
        assertEquals("trap_disarming", StatIds.TRAP_DISARMING);
        assertEquals("copiously", StatIds.COPIOUSLY);
        assertEquals("immortality", StatIds.IMMORTALITY);
        assertEquals("durability", StatIds.DURABILITY);
        assertEquals("reach", StatIds.REACH);
        assertEquals("hammer_size", StatIds.HAMMER_SIZE);
    }

    @Test
    void flagStatIdsAreVhAttributePaths() {
        assertEquals("soulbound", StatIds.SOULBOUND);
        assertEquals("picking", StatIds.PICKING);
        assertEquals("axing", StatIds.AXING);
        assertEquals("shovelling", StatIds.SHOVELLING);
        assertEquals("reaping", StatIds.REAPING);
        assertEquals("hammering", StatIds.HAMMERING);
        assertEquals("looter_affinity", StatIds.LOOTER_AFFINITY);
        assertEquals("wooden_affinity", StatIds.WOODEN_AFFINITY);
        assertEquals("ornate_affinity", StatIds.ORNATE_AFFINITY);
        assertEquals("gilded_affinity", StatIds.GILDED_AFFINITY);
        assertEquals("living_affinity", StatIds.LIVING_AFFINITY);
        assertEquals("coin_affinity", StatIds.COIN_AFFINITY);
        assertEquals("smelting", StatIds.SMELTING);
        assertEquals("pulverizing", StatIds.PULVERIZING);
        assertEquals("hydrovoid", StatIds.HYDROVOID);
        assertEquals("jewel_size", StatIds.JEWEL_SIZE);
        assertTrue(Stats.flag(StatIds.LOOTER_AFFINITY) != null);
        assertEquals("Looter Affinity", Stats.name(StatIds.LOOTER_AFFINITY));
        Set<String> legacy = Set.of(
                StatIds.WOODEN_AFFINITY, StatIds.ORNATE_AFFINITY, StatIds.GILDED_AFFINITY,
                StatIds.LIVING_AFFINITY, StatIds.COIN_AFFINITY);
        for (String id : legacy) {
            Stats.Flag flag = Stats.flag(id);
            assertNotNull(flag, "legacy metadata must remain for " + id);
            assertFalse(flag.selectable(), "legacy flag must not be selectable: " + id);
        }
        for (Stats.Flag f : Stats.FLAGS) {
            assertEquals(!legacy.contains(f.id()), f.selectable(), "selectable mismatch for " + f.id());
        }
        assertEquals(List.of(
                StatIds.WOODEN_AFFINITY, StatIds.ORNATE_AFFINITY,
                StatIds.GILDED_AFFINITY, StatIds.LIVING_AFFINITY), StatIds.CHEST_AFFINITY_LIST);
        assertEquals(Set.of(
                StatIds.WOODEN_AFFINITY, StatIds.ORNATE_AFFINITY,
                StatIds.GILDED_AFFINITY, StatIds.LIVING_AFFINITY), StatIds.CHEST_AFFINITIES);
        assertFalse(StatIds.CHEST_AFFINITIES.contains(StatIds.COIN_AFFINITY));
        assertFalse(StatIds.CHEST_AFFINITIES.contains(StatIds.LOOTER_AFFINITY));
    }

    @Test
    void baseTypesKeepSavedIdsAndOrder() {
        assertEquals(List.of("PICK", "AXE", "SHOVEL", "HAMMER", "SICKLE"),
                Arrays.stream(BaseType.values()).map(BaseType::name).toList());
    }

    @Test
    void eachBaseTypeHasItsFlag() {
        assertEquals("picking", BaseType.PICK.flagId());
        assertEquals("axing", BaseType.AXE.flagId());
        assertEquals("shovelling", BaseType.SHOVEL.flagId());
        assertEquals("hammering", BaseType.HAMMER.flagId());
        assertEquals("reaping", BaseType.SICKLE.flagId());
    }

    @Test
    void onlyTheHammerIsAHammer() {
        for (BaseType t : BaseType.values()) assertEquals(t == BaseType.HAMMER, t.isHammer());
    }

    @Test
    void fromIdMapsSavedIdsAndDefaultsToPick() {
        for (BaseType t : BaseType.values()) assertEquals(t, BaseType.fromId(t.name()));
        assertEquals(BaseType.PICK, BaseType.fromId("SPEAR"));
        assertEquals(BaseType.PICK, BaseType.fromId("hammer"));
        assertEquals(BaseType.PICK, BaseType.fromId(""));
        assertEquals(BaseType.PICK, BaseType.fromId(null));
        assertTrue(BaseType.fromId("HAMMER").isHammer());
        assertFalse(BaseType.fromId("SPEAR").isHammer());
    }
}
