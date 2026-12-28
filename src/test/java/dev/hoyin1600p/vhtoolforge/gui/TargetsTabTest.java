package dev.hoyin1600p.vhtoolforge.gui;

import dev.hoyin1600p.vhtoolforge.model.Settings;
import dev.hoyin1600p.vhtoolforge.stat.BaseType;
import dev.hoyin1600p.vhtoolforge.stat.StatIds;
import dev.hoyin1600p.vhtoolforge.stat.Stats;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class TargetsTabTest {
    private static final Set<String> LEGACY_AFFINITIES = Set.of(
            StatIds.WOODEN_AFFINITY, StatIds.ORNATE_AFFINITY, StatIds.GILDED_AFFINITY,
            StatIds.LIVING_AFFINITY, StatIds.COIN_AFFINITY);

    private static Settings settings(BaseType type) {
        Settings s = new Settings();
        s.baseType = type.name();
        return s;
    }

    private static Set<String> shownIds(Settings s, boolean looterSupported) {
        Set<String> shown = new LinkedHashSet<>();
        for (Stats.Flag f : Stats.FLAGS) {
            if (TargetsTab.showFlag(f, s, looterSupported)) shown.add(f.id());
        }
        return shown;
    }

    @Test
    void showFlagHidesLegacyAffinitiesOnPick() {
        Set<String> shown = shownIds(settings(BaseType.PICK), true);
        assertEquals(Set.of(
                StatIds.SOULBOUND, StatIds.PICKING, StatIds.AXING, StatIds.SHOVELLING, StatIds.REAPING,
                StatIds.LOOTER_AFFINITY, StatIds.SMELTING, StatIds.PULVERIZING, StatIds.HYDROVOID), shown);
        for (String legacy : LEGACY_AFFINITIES) assertFalse(shown.contains(legacy));
        assertFalse(shown.contains(StatIds.HAMMERING));
    }

    @Test
    void showFlagIncludesHammeringOnHammerAndStillHidesLegacyAffinities() {
        Set<String> shown = shownIds(settings(BaseType.HAMMER), true);
        assertEquals(Set.of(
                StatIds.SOULBOUND, StatIds.PICKING, StatIds.AXING, StatIds.SHOVELLING, StatIds.REAPING,
                StatIds.HAMMERING, StatIds.LOOTER_AFFINITY,
                StatIds.SMELTING, StatIds.PULVERIZING, StatIds.HYDROVOID), shown);
        for (String legacy : LEGACY_AFFINITIES) assertFalse(shown.contains(legacy));
    }

    @Test
    void showFlagHidesLooterWhenUnsupportedWhileKeepingLegacyHidden() {
        Set<String> shown = shownIds(settings(BaseType.PICK), false);
        assertEquals(Set.of(
                StatIds.SOULBOUND, StatIds.PICKING, StatIds.AXING, StatIds.SHOVELLING, StatIds.REAPING,
                StatIds.SMELTING, StatIds.PULVERIZING, StatIds.HYDROVOID), shown);
        assertFalse(shown.contains(StatIds.LOOTER_AFFINITY));
        for (String legacy : LEGACY_AFFINITIES) assertFalse(shown.contains(legacy));
    }
}
