package dev.hoyin1600p.vhtoolforge.solve;

import dev.hoyin1600p.vhtoolforge.model.Craft;
import dev.hoyin1600p.vhtoolforge.model.Jewel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SolverTest {
    private static int ids;

    private static Jewel jewel(int size, Map<String, Double> nums, String... flags) {
        Jewel j = new Jewel();
        j.id = "j" + (++ids);
        j.sourceKey = "src";
        j.size = size;
        j.nums.putAll(nums);
        j.flags.addAll(List.of(flags));
        return j;
    }

    private static Solver.Input input(int cap) {
        Solver.Input in = new Solver.Input();
        in.capacity = cap;
        in.baseFlag = "picking";
        in.crafts.put("wooden_affinity", new Craft(5, "1 Gemstone"));
        in.crafts.put("gilded_affinity", new Craft(5, "1 Gemstone"));
        return in;
    }

    @Test
    void staysWithinCapacityAndMeetsTarget() {
        Solver.Input in = input(30);
        in.goals.add(new Solver.NumGoal("item_quantity", 0.10, 0, 1, 0));
        for (int i = 0; i < 10; i++) in.pool.add(jewel(10, Map.of("item_quantity", 0.04)));
        Solver.Result r = Solver.solve(in);
        assertTrue(r.used <= 30);
        assertEquals(3, r.selected.size());
        assertEquals(1.0, r.percent(), 1e-9);
    }

    @Test
    void stopsAddingOnceTargetIsMet() {
        Solver.Input in = input(100);
        in.goals.add(new Solver.NumGoal("item_quantity", 0.08, 0, 1, 0));
        for (int i = 0; i < 10; i++) in.pool.add(jewel(10, Map.of("item_quantity", 0.04)));
        Solver.Result r = Solver.solve(in);
        assertEquals(2, r.selected.size(), "overshooting the target wastes capacity");
    }

    @Test
    void mustHaveFlagUsesStorageOrReservesCraft() {
        Solver.Input in = input(50);
        in.requiredFlags.addAll(Set.of("wooden_affinity", "gilded_affinity"));
        Jewel wooden = jewel(5, Map.of(), "wooden_affinity");
        in.pool.add(wooden);
        Solver.Result r = Solver.solve(in);
        assertTrue(r.selected.contains(wooden));
        assertEquals(1, r.crafts.size());
        assertTrue(r.crafts.get(0).flags.contains("gilded_affinity"));
        assertEquals(10, r.used);
    }

    @Test
    void mustHaveWithoutRecipeIsReportedMissing() {
        Solver.Input in = input(50);
        in.requiredFlags.add("hydrovoid");
        Solver.Result r = Solver.solve(in);
        assertEquals(List.of("hydrovoid"), r.missing);
    }

    @Test
    void mustHavesComeBeforeNumbers() {
        Solver.Input in = input(15);
        in.requiredFlags.add("wooden_affinity");
        in.goals.add(new Solver.NumGoal("mining_speed", 100, 9, 1, 0));
        in.pool.add(jewel(10, Map.of("mining_speed", 8.0)));
        in.pool.add(jewel(10, Map.of("mining_speed", 7.0)));
        Solver.Result r = Solver.solve(in);
        assertEquals(1, r.crafts.size());
        assertEquals(15, r.used);
    }

    @Test
    void soulboundIsOnlyTakenWhenItFits() {
        Solver.Input in = input(10);
        in.niceFlags.add("soulbound");
        in.goals.add(new Solver.NumGoal("trap_disarming", 0.10, 0, 5, 0));
        Jewel trap = jewel(10, Map.of("trap_disarming", 0.10));
        Jewel soul = jewel(10, Map.of(), "soulbound");
        in.pool.add(soul);
        in.pool.add(trap);
        Solver.Result r = Solver.solve(in);
        assertEquals(List.of(trap), r.selected);
    }

    @Test
    void prefersJewelWithoutWastedModifiers() {
        Solver.Input in = input(10);
        in.goals.add(new Solver.NumGoal("item_quantity", 0.20, 0, 1, 0));
        in.goals.add(new Solver.NumGoal("trap_disarming", 0.50, 0, 1, 0));
        Jewel wasted = jewel(10, Map.of("item_quantity", 0.03), "soulbound");
        Jewel both = jewel(10, Map.of("item_quantity", 0.03, "trap_disarming", 0.08));
        in.pool.add(wasted);
        in.pool.add(both);
        assertEquals(List.of(both), Solver.solve(in).selected);
    }

    @Test
    void hammerSizeCappedAndOnlyOnHammer() {
        Solver.Input in = input(200);
        in.goals.add(new Solver.NumGoal("hammer_size", 20, 1, 1, 7));
        in.hammer = true;
        for (int i = 0; i < 12; i++) in.pool.add(jewel(10, Map.of("hammer_size", 1.0)));
        Solver.Result r = Solver.solve(in);
        assertEquals(7, r.selected.size(), "no point adding hammer size past the cap of 7");
    }

    @Test
    void supportsSizeZeroStoredAndCraftedFlags() {
        Solver.Input in = new Solver.Input();
        in.capacity = 10;
        in.baseFlag = "picking";
        in.crafts.put("axing", new Craft(0, "1 Gemstone"));
        in.crafts.put("looter_affinity", new Craft(0, "1 Gemstone"));
        in.requiredFlags.addAll(Set.of("axing", "shovelling", "wooden_affinity"));
        Jewel shovel = jewel(0, Map.of(), "shovelling");
        in.pool.add(shovel);
        in.goals.add(new Solver.NumGoal("mining_speed", 25, 9, 1, 0));
        in.pool.add(jewel(1, Map.of("mining_speed", 8.0)));
        in.pool.add(jewel(1, Map.of("mining_speed", 8.0)));

        Solver.Result r = Solver.solve(in);
        assertTrue(r.missing.isEmpty());
        assertTrue(r.selected.contains(shovel));
        assertTrue(r.crafts.stream().anyMatch(j -> j.flags.contains("axing")));
        assertTrue(r.crafts.stream().anyMatch(j -> j.flags.contains("looter_affinity")));
        assertEquals(2, r.used, "size-0 flags must not consume capacity");
        assertEquals(1.0, r.percent(), 1e-9);
    }

    @Test
    void negativeSizeGeodeExpandsToolCapacity() {
        Solver.Input in = new Solver.Input();
        in.capacity = 10;
        in.baseFlag = "picking";
        Jewel geode = jewel(-4, Map.of());
        geode.uniqueKey = "the_vault:geode";
        in.forced.add(geode);
        in.goals.add(new Solver.NumGoal("item_quantity", 0.42, 0, 1, 0));
        for (int i = 0; i < 16; i++) in.pool.add(jewel(1, Map.of("item_quantity", 0.03)));

        Solver.Result r = Solver.solve(in);
        assertEquals(4, r.addedCapacity());
        assertEquals(14, r.effectiveCapacity());
        assertEquals(14, r.positiveUsed());
        assertEquals(10, r.used);
        assertEquals(15, r.selected.size(), "geode + 14 size-1 jewels");
        assertFalse(r.over);
        assertEquals(1.0, r.percent(), 1e-9);
    }

    @Test
    void looterAffinityAndFourChestAffinitiesAreEquivalent() {
        // Crafting looter_affinity covers all 4 individual chest affinities in one jewel
        Solver.Input in1 = new Solver.Input();
        in1.capacity = 10;
        in1.baseFlag = "picking";
        in1.crafts.put("looter_affinity", new Craft(0, "1 Gemstone"));
        in1.requiredFlags.addAll(Set.of("wooden_affinity", "ornate_affinity", "gilded_affinity", "living_affinity"));
        Solver.Result r1 = Solver.solve(in1);
        assertTrue(r1.missing.isEmpty());
        assertEquals(1, r1.crafts.size());
        assertTrue(r1.crafts.get(0).flags.contains("looter_affinity"));

        // A Kaleidoscope with all 4 individual affinities satisfies looter_affinity without crafting
        Solver.Input in2 = new Solver.Input();
        in2.capacity = 10;
        in2.baseFlag = "picking";
        in2.crafts.put("looter_affinity", new Craft(0, "1 Gemstone"));
        Jewel kaleido = jewel(0, Map.of(), "wooden_affinity", "ornate_affinity", "gilded_affinity", "living_affinity", "coin_affinity");
        kaleido.uniqueKey = "the_vault:kaleidoscope";
        in2.forced.add(kaleido);
        in2.requiredFlags.add("looter_affinity");
        Solver.Result r2 = Solver.solve(in2);
        assertTrue(r2.missing.isEmpty());
        assertTrue(r2.crafts.isEmpty());
    }

    @Test
    void fixedValueNumericCraftsFillRemainingGapAfterStoredJewels() {
        Solver.Input in = new Solver.Input();
        in.capacity = 10;
        in.baseFlag = "picking";
        in.numCrafts.put("mining_speed", new Craft(1, "1 Gemstone", 8.0));
        in.numCrafts.put("hammer_size", new Craft(1, "1 Gemstone", 1.0));
        in.goals.add(new Solver.NumGoal("mining_speed", 33, 9, 1, 0));
        Jewel stored = jewel(1, Map.of("mining_speed", 8.0));
        in.pool.add(stored);

        // Disabled: only uses stored jewel
        in.craftStatJewels = false;
        Solver.Result off = Solver.solve(in);
        assertEquals(List.of(stored), off.selected);
        assertTrue(off.crafts.isEmpty());

        // Enabled: prefers stored jewel first, then crafts 2 more
        in.craftStatJewels = true;
        Solver.Result on = Solver.solve(in);
        assertEquals(3, on.selected.size());
        assertTrue(on.selected.contains(stored));
        assertEquals(2, on.crafts.size());
        assertEquals(1.0, on.percent(), 1e-9);

        // Hammer size cap of 7 still respected for crafts
        Solver.Input h = new Solver.Input();
        h.capacity = 20;
        h.baseFlag = "hammering";
        h.hammer = true;
        h.craftStatJewels = true;
        h.numCrafts.put("hammer_size", new Craft(1, "1 Gemstone", 1.0));
        h.goals.add(new Solver.NumGoal("hammer_size", 20, 1, 1, 7));
        Solver.Result hr = Solver.solve(h);
        assertEquals(7, hr.crafts.size());
        assertEquals(7, hr.used);
    }

    @Test
    void unforcedKaleidoscopeSatisfiesLooterAffinityWithoutCrafts() {
        Solver.Input in = new Solver.Input();
        in.capacity = 10;
        in.baseFlag = "picking";
        in.crafts.put("looter_affinity", new Craft(0, "1 Gemstone"));
        Jewel kaleido = jewel(0, Map.of(), "wooden_affinity", "ornate_affinity", "gilded_affinity", "living_affinity", "coin_affinity");
        kaleido.uniqueKey = "the_vault:kaleidoscope";
        in.pool.add(kaleido);
        in.requiredFlags.add("looter_affinity");

        Solver.Result r = Solver.solve(in);
        assertTrue(r.missing.isEmpty());
        assertTrue(r.crafts.isEmpty(), "unforced stored Kaleidoscope should satisfy looter_affinity with 0 crafts");
        assertTrue(r.selected.contains(kaleido));
    }

    @Test
    void unforcedKaleidoscopeWithLooterAndCoinYieldsZeroRedundantCrafts() {
        Solver.Input in = new Solver.Input();
        in.capacity = 10;
        in.baseFlag = "picking";
        in.crafts.put("looter_affinity", new Craft(0, "1 Gemstone"));
        in.crafts.put("coin_affinity", new Craft(0, "1 Gemstone"));
        in.crafts.put("wooden_affinity", new Craft(0, "1 Gemstone"));
        Jewel kaleido = jewel(0, Map.of(), "wooden_affinity", "ornate_affinity", "gilded_affinity", "living_affinity", "coin_affinity");
        kaleido.uniqueKey = "the_vault:kaleidoscope";
        in.pool.add(kaleido);
        in.requiredFlags.addAll(List.of("looter_affinity", "coin_affinity"));

        Solver.Result r = Solver.solve(in);
        assertTrue(r.missing.isEmpty());
        assertTrue(r.crafts.isEmpty(), "unforced Kaleidoscope covering looter + coin must not emit redundant crafts");
        assertEquals(List.of(kaleido), r.selected);

        // Even when a zero-cost single-chest craft is needed before a larger Kaleidoscope is picked for coin_affinity,
        // the post-pass pruning removes the redundant craft once Kaleidoscope covers all chest affinities.
        Solver.Input prune = new Solver.Input();
        prune.capacity = 10;
        prune.baseFlag = "picking";
        prune.crafts.put("wooden_affinity", new Craft(0, "1 Gemstone"));
        prune.crafts.put("coin_affinity", new Craft(5, "1 Gemstone"));
        Jewel priceyKaleido = jewel(2, Map.of(), "wooden_affinity", "ornate_affinity", "gilded_affinity", "living_affinity", "coin_affinity");
        priceyKaleido.uniqueKey = "the_vault:kaleidoscope";
        prune.pool.add(priceyKaleido);
        prune.requiredFlags.addAll(List.of("wooden_affinity", "coin_affinity"));

        Solver.Result pr = Solver.solve(prune);
        assertTrue(pr.missing.isEmpty());
        assertTrue(pr.crafts.isEmpty(), "redundant wooden_affinity craft should be pruned after Kaleidoscope is picked");
        assertEquals(List.of(priceyKaleido), pr.selected);
    }

    @Test
    void twoThousandIdenticalStoredJewelsSolveQuicklyWithExactCount() {
        Solver.Input in = new Solver.Input();
        in.capacity = 200;
        in.baseFlag = "picking";
        in.goals.add(new Solver.NumGoal("item_quantity", 0.30, 0, 1, 0));
        for (int i = 0; i < 2000; i++) {
            in.pool.add(jewel(10, Map.of("item_quantity", 0.03)));
        }
        long startNs = System.nanoTime();
        Solver.Result r = Solver.solve(in);
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;

        assertEquals(10, r.selected.size());
        assertEquals(100, r.used);
        assertEquals(1.0, r.percent(), 1e-9);
        assertTrue(elapsedMs < 2000, "2000 identical jewels should solve rapidly, took " + elapsedMs + " ms");
    }

    @Test
    void soulboundCraftingRespectsCraftStatJewelsWhenNumCraftsEmpty() {
        Solver.Input in = new Solver.Input();
        in.capacity = 20;
        in.baseFlag = "picking";
        in.crafts.put("soulbound", new Craft(0, "1 Gemstone"));
        in.niceFlags.add("soulbound");
        assertTrue(in.numCrafts.isEmpty());

        in.craftStatJewels = false;
        Solver.Result off = Solver.solve(in);
        assertTrue(off.crafts.isEmpty(), "Soulbound must not be crafted when craftStatJewels is false");
        assertTrue(off.selected.isEmpty());

        in.craftStatJewels = true;
        Solver.Result on = Solver.solve(in);
        assertEquals(1, on.crafts.size(), "Soulbound should be crafted when craftStatJewels is true");
        assertTrue(on.crafts.get(0).flags.contains("soulbound"));
    }

    @Test
    void overCapacityFromRequiredFlagCraftsSetsOverFlag() {
        Solver.Input in = new Solver.Input();
        in.capacity = 5;
        in.baseFlag = "picking";
        in.crafts.put("wooden_affinity", new Craft(5, "1 Gemstone"));
        in.crafts.put("gilded_affinity", new Craft(5, "1 Gemstone"));
        in.requiredFlags.addAll(List.of("wooden_affinity", "gilded_affinity"));
        in.goals.add(new Solver.NumGoal("mining_speed", 25, 9, 1, 0));

        Solver.Result r = Solver.solve(in);
        assertTrue(r.over, "required flag crafts exceeding capacity must set r.over = true");
        assertEquals(10, r.used);
        assertEquals(2, r.crafts.size());
    }

    @Test
    void prunesRedundantStoredMustHaveJewelAfterLaterLooterPick() {
        Solver.Input in = new Solver.Input();
        in.capacity = 20;
        in.baseFlag = "picking";
        in.crafts.put("wooden_affinity", new Craft(5, "1 Gemstone"));
        in.crafts.put("looter_affinity", new Craft(15, "1 Gemstone"));
        Jewel wooden = jewel(3, Map.of(), "wooden_affinity");
        Jewel looter = jewel(10, Map.of(), "looter_affinity");
        in.pool.add(wooden);
        in.pool.add(looter);
        in.requiredFlags.addAll(List.of("wooden_affinity", "looter_affinity"));

        Solver.Result r = Solver.solve(in);
        assertTrue(r.missing.isEmpty());
        assertTrue(r.crafts.isEmpty());
        assertEquals(List.of(looter), r.selected, "redundant stored wooden jewel should be pruned");
        assertEquals(10, r.used);
    }

    @Test
    void fourSeparateStoredChestAffinitiesSatisfyLooterWithoutCrafting() {
        Solver.Input in = new Solver.Input();
        in.capacity = 20;
        in.baseFlag = "picking";
        in.crafts.put("looter_affinity", new Craft(10, "1 Gemstone"));
        Jewel w = jewel(2, Map.of(), "wooden_affinity");
        Jewel o = jewel(2, Map.of(), "ornate_affinity");
        Jewel g = jewel(2, Map.of(), "gilded_affinity");
        Jewel l = jewel(2, Map.of(), "living_affinity");
        in.pool.addAll(List.of(w, o, g, l));
        in.requiredFlags.add("looter_affinity");

        Solver.Result r = Solver.solve(in);
        assertTrue(r.missing.isEmpty());
        assertTrue(r.crafts.isEmpty(), "4 stored chest jewels (total size 8 <= craft size 10) should avoid crafting looter_affinity");
        assertEquals(4, r.selected.size());
        assertEquals(8, r.used);

        // Even with no looter_affinity craft recipe at all, the 4 stored chest jewels cover it.
        in.crafts.clear();
        Solver.Result noRecipe = Solver.solve(in);
        assertTrue(noRecipe.missing.isEmpty());
        assertEquals(4, noRecipe.selected.size());
    }

    @Test
    void heterogeneousFiveHundredJewelsSolveQuickly() {
        Solver.Input in = new Solver.Input();
        in.capacity = 100;
        in.baseFlag = "picking";
        in.goals.add(new Solver.NumGoal("mining_speed", 80, 9, 3, 0));
        in.goals.add(new Solver.NumGoal("item_quantity", 0.50, 0, 2, 0));
        in.goals.add(new Solver.NumGoal("item_rarity", 0.40, 0, 1, 0));
        in.niceFlags.add("soulbound");

        for (int i = 0; i < 500; i++) {
            int size = 3 + (i % 10);
            double speed = 2.0 + (i % 17) * 0.5;
            double quant = 0.01 + ((i * 7) % 11) * 0.005;
            double rarity = 0.01 + ((i * 13) % 9) * 0.005;
            if (i % 50 == 0) {
                in.pool.add(jewel(size, Map.of("mining_speed", speed, "item_quantity", quant), "soulbound"));
            } else {
                in.pool.add(jewel(size, Map.of("mining_speed", speed, "item_quantity", quant, "item_rarity", rarity)));
            }
        }

        long startNs = System.nanoTime();
        Solver.Result r = Solver.solve(in);
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;

        assertFalse(r.over);
        assertTrue(r.used <= 100);
        assertFalse(r.selected.isEmpty());
        assertTrue(r.percent() > 0.5);
        assertTrue(elapsedMs < 3000, "500 distinct multi-stat jewels should solve quickly, took " + elapsedMs + " ms");
    }

    @Test
    void feasibleChestBundleBeatsInfeasibleLooterJewel() {
        Solver.Input in = new Solver.Input();
        in.capacity = 8;
        in.baseFlag = "picking";
        Jewel bigLooter = jewel(10, Map.of(), "looter_affinity");
        Jewel w = jewel(2, Map.of(), "wooden_affinity");
        Jewel o = jewel(2, Map.of(), "ornate_affinity");
        Jewel g = jewel(2, Map.of(), "gilded_affinity");
        Jewel l = jewel(2, Map.of(), "living_affinity");
        in.pool.addAll(List.of(bigLooter, w, o, g, l));
        in.requiredFlags.addAll(List.of("looter_affinity", "wooden_affinity"));

        Solver.Result r = Solver.solve(in);
        assertTrue(r.missing.isEmpty());
        assertFalse(r.over, "feasible 4-jewel size-8 bundle must beat infeasible size-10 Looter jewel");
        assertEquals(8, r.used);
        assertEquals(4, r.selected.size());
        assertFalse(r.selected.contains(bigLooter));
    }

    @Test
    void looterCraftIsCostedWithFullCoverageAgainstStoredJewels() {
        Solver.Input in = new Solver.Input();
        in.capacity = 20;
        in.baseFlag = "picking";
        // Looter craft size 10 covers all 5 required flags (cost 10/5 = 2.0),
        // beating the stored Looter jewel size 12 (cost 12/5 = 2.4).
        // If craftCovered were hardcoded to 1, craft cost would wrongly be 10.0.
        in.crafts.put("looter_affinity", new Craft(10, "1 Gemstone"));
        Jewel priceyLooter = jewel(12, Map.of(), "looter_affinity");
        in.pool.add(priceyLooter);
        in.requiredFlags.addAll(List.of("looter_affinity", "wooden_affinity", "ornate_affinity", "gilded_affinity", "living_affinity"));

        Solver.Result r = Solver.solve(in);
        assertTrue(r.missing.isEmpty());
        assertEquals(1, r.crafts.size(), "size-10 Looter craft (cost 2.0/flag) should beat size-12 stored Looter (cost 2.4/flag)");
        assertTrue(r.crafts.get(0).flags.contains("looter_affinity"));
        assertEquals(10, r.used);
    }

    @Test
    void looterCraftCompetesEvenWhenIndividualChestCraftsExist() {
        Solver.Input in = new Solver.Input();
        in.capacity = 5;
        in.baseFlag = "picking";
        in.crafts.put("wooden_affinity", new Craft(5, "1 Gemstone"));
        in.crafts.put("ornate_affinity", new Craft(5, "1 Gemstone"));
        in.crafts.put("looter_affinity", new Craft(1, "1 Gemstone"));
        in.requiredFlags.addAll(List.of("wooden_affinity", "ornate_affinity"));

        Solver.Result r = Solver.solve(in);
        assertTrue(r.missing.isEmpty());
        assertFalse(r.over, "size-1 Looter craft covers both wooden + ornate within capacity 5");
        assertEquals(1, r.crafts.size());
        assertTrue(r.crafts.get(0).flags.contains("looter_affinity"));
        assertEquals(1, r.used);
    }

    @Test
    void mixedStoredAndCraftedChestBundleSatisfiesLooterAffinity() {
        Solver.Input in = new Solver.Input();
        in.capacity = 8;
        in.baseFlag = "picking";
        Jewel w = jewel(2, Map.of(), "wooden_affinity");
        Jewel o = jewel(2, Map.of(), "ornate_affinity");
        Jewel g = jewel(2, Map.of(), "gilded_affinity");
        in.pool.addAll(List.of(w, o, g));
        in.crafts.put("living_affinity", new Craft(2, "1 Gemstone"));
        in.requiredFlags.add("looter_affinity");

        Solver.Result r = Solver.solve(in);
        assertTrue(r.missing.isEmpty());
        assertFalse(r.over);
        assertEquals(8, r.used);
        assertEquals(4, r.selected.size());
        assertEquals(1, r.crafts.size());
        assertTrue(r.crafts.get(0).flags.contains("living_affinity"));
        assertTrue(r.selected.containsAll(List.of(w, o, g)));

        // If a stored living_affinity of the same size is also available, stored-only beats crafting.
        Jewel l = jewel(2, Map.of(), "living_affinity");
        in.pool.add(l);
        Solver.Result storedOnly = Solver.solve(in);
        assertTrue(storedOnly.missing.isEmpty());
        assertFalse(storedOnly.over);
        assertEquals(8, storedOnly.used);
        assertTrue(storedOnly.crafts.isEmpty(), "stored-only chest bundle must beat equal-size mixed crafted bundle");
        assertTrue(storedOnly.selected.contains(l));
    }

    @Test
    void boundedFallbackFindsFeasibleRequiredFlagCoverWhenGreedyOvershoots() {
        Solver.Input in = new Solver.Input();
        in.capacity = 4;
        in.baseFlag = "picking";
        Jewel a = jewel(3, Map.of(), "axing", "shovelling");
        Jewel b = jewel(2, Map.of(), "axing");
        Jewel c = jewel(2, Map.of(), "shovelling", "reaping");
        in.pool.addAll(List.of(a, b, c));
        in.requiredFlags.addAll(List.of("axing", "shovelling", "reaping"));

        Solver.Result r = Solver.solve(in);
        assertTrue(r.missing.isEmpty());
        assertFalse(r.over, "bounded exact fallback must find B + C (size 4) instead of greedy A + C (size 5)");
        assertEquals(4, r.used);
        assertEquals(2, r.selected.size());
        assertTrue(r.selected.contains(b));
        assertTrue(r.selected.contains(c));
    }

    @Test
    void boundedFallbackResolvesGreedyUniqueConflictIntoFeasibleCover() {
        Solver.Input in = new Solver.Input();
        in.capacity = 4;
        in.baseFlag = "picking";
        Jewel a = jewel(1, Map.of(), "axing");
        a.uniqueKey = "the_vault:u";
        Jewel b = jewel(2, Map.of(), "axing");
        Jewel c = jewel(2, Map.of(), "shovelling");
        c.uniqueKey = "the_vault:u";
        in.pool.addAll(List.of(a, b, c));
        in.requiredFlags.addAll(List.of("axing", "shovelling"));

        Solver.Result r = Solver.solve(in);
        assertTrue(r.missing.isEmpty(), "bounded fallback must resolve unique conflict instead of leaving shovelling missing");
        assertFalse(r.over);
        assertEquals(4, r.used);
        assertEquals(2, r.selected.size());
        assertTrue(r.selected.contains(b));
        assertTrue(r.selected.contains(c));
    }

    @Test
    void boundedFallbackStillCoversCoverableFlagsWhenOneFlagIsUncoverable() {
        Solver.Input in = new Solver.Input();
        in.capacity = 4;
        in.baseFlag = "picking";
        Jewel a = jewel(3, Map.of(), "axing", "shovelling");
        Jewel b = jewel(2, Map.of(), "axing");
        Jewel c = jewel(2, Map.of(), "shovelling", "reaping");
        in.pool.addAll(List.of(a, b, c));
        in.requiredFlags.addAll(List.of("axing", "shovelling", "reaping", "hydrovoid"));

        Solver.Result r = Solver.solve(in);
        assertEquals(List.of("hydrovoid"), r.missing);
        assertFalse(r.over, "uncoverable hydrovoid must not block finding feasible cover B + C for remaining flags");
        assertEquals(4, r.used);
        assertEquals(2, r.selected.size());
        assertTrue(r.selected.contains(b));
        assertTrue(r.selected.contains(c));
    }

    @Test
    void boundedFallbackResolvesUniqueConflictEvenWithAnotherUncoverableFlag() {
        Solver.Input in = new Solver.Input();
        in.capacity = 4;
        in.baseFlag = "picking";
        Jewel a = jewel(1, Map.of(), "axing");
        a.uniqueKey = "the_vault:u";
        Jewel b = jewel(2, Map.of(), "axing");
        Jewel c = jewel(2, Map.of(), "shovelling");
        c.uniqueKey = "the_vault:u";
        in.pool.addAll(List.of(a, b, c));
        in.requiredFlags.addAll(List.of("axing", "shovelling", "hydrovoid"));

        Solver.Result r = Solver.solve(in);
        assertEquals(List.of("hydrovoid"), r.missing, "unique conflict must be resolved while leaving only hydrovoid missing");
        assertFalse(r.over);
        assertEquals(4, r.used);
        assertEquals(2, r.selected.size());
        assertTrue(r.selected.contains(b));
        assertTrue(r.selected.contains(c));
    }

    @Test
    void craftMinimizingPassPrefersEqualSizeStoredCoverOverCraftedPlaceholder() {
        Solver.Input in = new Solver.Input();
        in.capacity = 3;
        in.baseFlag = "picking";
        Jewel a = jewel(1, Map.of(), "axing");
        Jewel b = jewel(3, Map.of(), "axing", "shovelling");
        in.pool.addAll(List.of(a, b));
        in.crafts.put("shovelling", new Craft(2, "1 Gemstone"));
        in.requiredFlags.addAll(List.of("axing", "shovelling"));

        Solver.Result r = Solver.solve(in);
        assertTrue(r.missing.isEmpty());
        assertFalse(r.over);
        assertEquals(3, r.used);
        assertTrue(r.crafts.isEmpty(), "stored B(3, axing+shovelling) must beat A(1, axing) + craft C(2, shovelling)");
        assertEquals(List.of(b), r.selected);

        // When A also helps achieve a numeric target that B cannot reach, keep A + craft C.
        a.nums.put("mining_speed", 10.0);
        in.goals.add(new Solver.NumGoal("mining_speed", 19, 9, 1, 0));
        Solver.Result withGoal = Solver.solve(in);
        assertTrue(withGoal.missing.isEmpty());
        assertFalse(withGoal.over);
        assertEquals(3, withGoal.used);
        assertEquals(1.0, withGoal.percent(), 1e-9, "craft-minimizing pass must not sacrifice achievable Mining Speed 19");
        assertTrue(withGoal.selected.contains(a));
        assertEquals(1, withGoal.crafts.size());
        assertTrue(withGoal.crafts.get(0).flags.contains("shovelling"));
    }

    @Test
    void postOptimizationPrunesCraftMadeRedundantByNumericPick() {
        Solver.Input in = new Solver.Input();
        in.capacity = 3;
        in.baseFlag = "picking";
        in.requiredFlags.add("axing");
        in.goals.add(new Solver.NumGoal("mining_speed", 19, 9, 1, 0));
        in.crafts.put("axing", new Craft(1, "1 Gemstone"));
        Jewel combo = jewel(2, Map.of("mining_speed", 10.0), "axing");
        in.pool.add(combo);

        Solver.Result r = Solver.solve(in);
        assertTrue(r.missing.isEmpty());
        assertFalse(r.over);
        assertTrue(r.crafts.isEmpty(), "craft:axing should be pruned after combo jewel covers both axing and Mining Speed 19");
        assertEquals(List.of(combo), r.selected);
        assertEquals(2, r.used);
        assertEquals(1.0, r.percent(), 1e-9);
    }

    @Test
    void prunedCraftCapacityIsRefilledToAchieveNumericTarget() {
        Solver.Input in = new Solver.Input();
        in.capacity = 3;
        in.baseFlag = "picking";
        in.requiredFlags.add("axing");
        in.goals.add(new Solver.NumGoal("mining_speed", 24, 9, 1, 0));
        in.crafts.put("axing", new Craft(1, "1 Gemstone"));
        Jewel a = jewel(2, Map.of("mining_speed", 10.0), "axing");
        Jewel b = jewel(1, Map.of("mining_speed", 5.0));
        in.pool.addAll(List.of(a, b));

        Solver.Result r = Solver.solve(in);
        assertTrue(r.missing.isEmpty());
        assertFalse(r.over);
        assertTrue(r.crafts.isEmpty(), "craft:axing should be pruned and its freed slot filled with B");
        assertEquals(3, r.used);
        assertEquals(2, r.selected.size());
        assertTrue(r.selected.contains(a));
        assertTrue(r.selected.contains(b));
        assertEquals(1.0, r.percent(), 1e-9);
    }

    @Test
    void optimizeAndPruneLoopsToChainPruneMultipleCraftsAndFillRemainder() {
        Solver.Input in = new Solver.Input();
        in.capacity = 8;
        in.baseFlag = "picking";
        in.requiredFlags.addAll(List.of("axing", "shovelling"));
        in.crafts.put("axing", new Craft(2, "1 Gemstone"));
        in.crafts.put("shovelling", new Craft(2, "1 Gemstone"));
        in.goals.add(new Solver.NumGoal("mining_speed", 26, 9, 1, 0));
        Jewel a = jewel(3, Map.of("mining_speed", 10.0), "axing");
        Jewel b = jewel(3, Map.of("mining_speed", 6.0), "shovelling");
        Jewel c = jewel(2, Map.of("mining_speed", 1.0));
        in.pool.addAll(List.of(a, b, c));

        Solver.Result r = Solver.solve(in);
        assertTrue(r.missing.isEmpty());
        assertFalse(r.over);
        assertTrue(r.crafts.isEmpty(), "chained pruning should drop both redundant flag crafts and fill with C");
        assertEquals(8, r.used);
        assertEquals(3, r.selected.size());
        assertTrue(r.selected.containsAll(List.of(a, b, c)));
        assertEquals(1.0, r.percent(), 1e-9);
    }

    @Test
    void fullCapacityStoredComboJewelBeatsTwoSizeOneCrafts() {
        Solver.Input in = new Solver.Input();
        in.capacity = 2;
        in.baseFlag = "picking";
        in.requiredFlags.add("pulverizing");
        in.goals.add(new Solver.NumGoal("mining_speed", 17, 9, 1, 0));
        in.crafts.put("pulverizing", new Craft(1, "1 Gemstone"));
        in.numCrafts.put("mining_speed", new Craft(1, "1 Gemstone", 8.0));
        in.craftStatJewels = true;
        Jewel combo = jewel(2, Map.of("mining_speed", 8.0), "pulverizing");
        in.pool.add(combo);

        Solver.Result r = Solver.solve(in);
        assertTrue(r.missing.isEmpty());
        assertFalse(r.over);
        assertTrue(r.crafts.isEmpty(), "stored combo jewel (size 2, pulverizing + 8 MS) should beat two size-1 crafts");
        assertEquals(List.of(combo), r.selected);
        assertEquals(2, r.used);
        assertEquals(1.0, r.percent(), 1e-9);
    }

    @Test
    void boundedFlagDedupPrefersSecondaryContributionRegardlessOfPoolOrder() {
        for (boolean plainFirst : new boolean[]{true, false}) {
            Solver.Input in = new Solver.Input();
            in.capacity = 2;
            in.baseFlag = "picking";
            in.requiredFlags.add("pulverizing");
            in.goals.add(new Solver.NumGoal("mining_speed", 17, 9, 1, 0));
            in.crafts.put("pulverizing", new Craft(1, "1 Gemstone"));
            in.numCrafts.put("mining_speed", new Craft(1, "1 Gemstone", 8.0));
            in.craftStatJewels = true;
            Jewel plainA = jewel(2, Map.of(), "pulverizing");
            Jewel comboB = jewel(2, Map.of("mining_speed", 8.0), "pulverizing");
            if (plainFirst) in.pool.addAll(List.of(plainA, comboB));
            else in.pool.addAll(List.of(comboB, plainA));

            Solver.Result r = Solver.solve(in);
            assertTrue(r.missing.isEmpty());
            assertFalse(r.over);
            assertTrue(r.crafts.isEmpty(), "plainFirst=" + plainFirst + ": comboB should beat plainA and both crafts");
            assertEquals(List.of(comboB), r.selected);
            assertEquals(2, r.used);
            assertEquals(1.0, r.percent(), 1e-9);
        }
    }

    @Test
    void fewerCraftsDoesNotReplaceTinyCraftWithHugeStoredJewel() {
        Solver.Input in = new Solver.Input();
        in.capacity = 20;
        in.baseFlag = "picking";
        in.requiredFlags.add("axing");
        in.goals.add(new Solver.NumGoal("mining_speed", 19, 9, 1, 0));
        in.crafts.put("axing", new Craft(2, "1 Gemstone"));
        Jewel bigFlag = jewel(15, Map.of(), "axing");
        Jewel ms = jewel(5, Map.of("mining_speed", 10.0));
        in.pool.addAll(List.of(bigFlag, ms));

        Solver.Result r = Solver.solve(in);
        assertTrue(r.missing.isEmpty());
        assertFalse(r.over);
        assertEquals(7, r.used, "craft(2) + ms(5) = 7 must beat bigFlag(15) + ms(5) = 20");
        assertEquals(1, r.crafts.size());
        assertTrue(r.crafts.get(0).flags.contains("axing"));
        assertTrue(r.selected.contains(ms));
        assertFalse(r.selected.contains(bigFlag));
        assertEquals(1.0, r.percent(), 1e-9);
    }

    @Test
    void greedyFlagSelectionUsesSecondaryContributionRegardlessOfPoolOrder() {
        for (boolean plainFirst : new boolean[]{true, false}) {
            Solver.Input in = new Solver.Input();
            in.capacity = 2;
            in.baseFlag = "picking";
            in.requiredFlags.add("pulverizing");
            in.goals.add(new Solver.NumGoal("mining_speed", 17, 9, 1, 0));
            Jewel plain = jewel(2, Map.of(), "pulverizing");
            Jewel combo = jewel(2, Map.of("mining_speed", 8.0), "pulverizing");
            if (plainFirst) in.pool.addAll(List.of(plain, combo));
            else in.pool.addAll(List.of(combo, plain));

            Solver.Result r = Solver.solve(in);
            assertTrue(r.missing.isEmpty());
            assertFalse(r.over);
            assertEquals(List.of(combo), r.selected, "plainFirst=" + plainFirst + ": greedy must pick combo jewel");
            assertEquals(2, r.used);
            assertEquals(1.0, r.percent(), 1e-9);
        }
    }

    @Test
    void secondaryContributionUsesMarginalTargetHeadroom() {
        for (boolean msFirst : new boolean[]{true, false}) {
            Solver.Input in = new Solver.Input();
            in.capacity = 2;
            in.baseFlag = "picking";
            in.requiredFlags.add("pulverizing");
            in.goals.add(new Solver.NumGoal("mining_speed", 10, 9, 1, 0));
            in.goals.add(new Solver.NumGoal("reach", 1.0, 0.0, 1, 0));
            Jewel a = jewel(2, Map.of("mining_speed", 8.0), "pulverizing");
            Jewel b = jewel(2, Map.of("reach", 0.5), "pulverizing");
            if (msFirst) in.pool.addAll(List.of(a, b));
            else in.pool.addAll(List.of(b, a));

            Solver.Result r = Solver.solve(in);
            assertTrue(r.missing.isEmpty());
            assertFalse(r.over);
            assertEquals(List.of(b), r.selected, "msFirst=" + msFirst + ": Reach +0.5 (70% total) beats MS +8 capped to +1 headroom (50% total)");
            assertEquals(0.7, r.percent(), 1e-9);
        }
    }

    @Test
    void boundedFlagDedupPreservesComplementarySecondaryProfiles() {
        // Trigger bounded exact cover via greedy overshoot (A(3, axing+shovelling) + C(2, shovelling+reaping) = 5 > 4),
        // while keeping two equal-size axing jewels with complementary secondary stats (MS vs Reach).
        // With C also carrying +10 MS, pairing C with B_reach hits 100% MS + 50% Reach (75%), beating B_ms (50%).
        for (boolean msFirst : new boolean[]{true, false}) {
            Solver.Input in = new Solver.Input();
            in.capacity = 4;
            in.baseFlag = "picking";
            in.requiredFlags.addAll(List.of("axing", "shovelling", "reaping"));
            in.goals.add(new Solver.NumGoal("mining_speed", 19, 9, 1, 0));
            in.goals.add(new Solver.NumGoal("reach", 1.0, 0.0, 1, 0));
            Jewel a = jewel(3, Map.of(), "axing", "shovelling");
            Jewel bMs = jewel(2, Map.of("mining_speed", 10.0), "axing");
            Jewel bReach = jewel(2, Map.of("reach", 0.5), "axing");
            Jewel c = jewel(2, Map.of("mining_speed", 10.0), "shovelling", "reaping");
            if (msFirst) in.pool.addAll(List.of(a, bMs, bReach, c));
            else in.pool.addAll(List.of(a, bReach, bMs, c));

            Solver.Result r = Solver.solve(in);
            assertTrue(r.missing.isEmpty());
            assertFalse(r.over);
            assertEquals(4, r.used);
            assertTrue(r.selected.contains(bReach), "msFirst=" + msFirst + ": complementary Reach profile must survive dedup");
            assertTrue(r.selected.contains(c));
            assertEquals(0.75, r.percent(), 1e-9);
        }
    }

    @Test
    void chestBundleDpBreaksEqualSizeTiesBySecondaryContribution() {
        for (boolean plainFirst : new boolean[]{true, false}) {
            Solver.Input in = new Solver.Input();
            in.capacity = 8;
            in.baseFlag = "picking";
            in.requiredFlags.add("looter_affinity");
            in.goals.add(new Solver.NumGoal("mining_speed", 19, 9, 1, 0));
            Jewel wPlain = jewel(2, Map.of(), "wooden_affinity");
            Jewel wBoost = jewel(2, Map.of("mining_speed", 10.0), "wooden_affinity");
            Jewel o = jewel(2, Map.of(), "ornate_affinity");
            Jewel g = jewel(2, Map.of(), "gilded_affinity");
            Jewel l = jewel(2, Map.of(), "living_affinity");
            if (plainFirst) in.pool.addAll(List.of(wPlain, wBoost, o, g, l));
            else in.pool.addAll(List.of(wBoost, wPlain, o, g, l));

            Solver.Result r = Solver.solve(in);
            assertTrue(r.missing.isEmpty());
            assertFalse(r.over);
            assertEquals(8, r.used);
            assertEquals(4, r.selected.size());
            assertTrue(r.selected.contains(wBoost), "plainFirst=" + plainFirst + ": chest bundle DP must pick wBoost over wPlain");
            assertEquals(1.0, r.percent(), 1e-9);
        }
    }

    @Test
    void chestBundleDpDoesNotDoubleCountOverlappingHeadroomOrDuplicateNiceFlag() {
        // Both wooden candidates cost size 2, and ornate provides +10 MS (filling the 10 MS headroom) + soulbound.
        // Marginal sum would overcount wDup (+10 MS + soulbound) vs wReach (+0.5 Reach),
        // whereas exact cumulative scoring sees wDup adds 0 and wReach adds +0.5 Reach (2.5 / 3.0 total).
        // Tested across ALL orders of (o, wDup, wReach) to prove nondominated profile buckets eliminate order dependence.
        Jewel wDup = jewel(2, Map.of("mining_speed", 10.0), "wooden_affinity", "soulbound");
        Jewel wReach = jewel(2, Map.of("reach", 0.5), "wooden_affinity");
        Jewel o = jewel(2, Map.of("mining_speed", 10.0), "ornate_affinity", "soulbound");
        Jewel g = jewel(2, Map.of(), "gilded_affinity");
        Jewel l = jewel(2, Map.of(), "living_affinity");
        List<List<Jewel>> orders = List.of(
                List.of(o, wDup, wReach, g, l),
                List.of(o, wReach, wDup, g, l),
                List.of(wDup, o, wReach, g, l),
                List.of(wReach, o, wDup, g, l),
                List.of(wDup, wReach, o, g, l),
                List.of(wReach, wDup, o, g, l));
        for (int idx = 0; idx < orders.size(); idx++) {
            Solver.Input in = new Solver.Input();
            in.capacity = 8;
            in.baseFlag = "picking";
            in.requiredFlags.add("looter_affinity");
            in.niceFlags.add("soulbound");
            in.goals.add(new Solver.NumGoal("mining_speed", 19, 9, 1, 0));
            in.goals.add(new Solver.NumGoal("reach", 1.0, 0.0, 1, 0));
            in.pool.addAll(orders.get(idx));

            Solver.Result r = Solver.solve(in);
            assertTrue(r.missing.isEmpty());
            assertFalse(r.over);
            assertEquals(8, r.used);
            assertEquals(4, r.selected.size());
            assertTrue(r.selected.contains(wReach), "order=" + idx + ": exact cumulative DP must pick wReach over duplicate MS+soulbound");
            assertTrue(r.selected.contains(o));
            assertEquals(2.5 / 3.0, r.percent(), 1e-9);
        }
    }

    @Test
    void chestBundleDpDoesNotLetUniqueBundleOverwriteNonUniqueWithSameProfile() {
        Jewel wUnique = jewel(2, Map.of("mining_speed", 10.0), "wooden_affinity");
        wUnique.uniqueKey = "the_vault:chest_u";
        Jewel wPlain = jewel(2, Map.of("mining_speed", 5.0), "wooden_affinity");
        Jewel oUnique = jewel(2, Map.of(), "ornate_affinity");
        oUnique.uniqueKey = "the_vault:chest_u";
        Jewel g = jewel(2, Map.of(), "gilded_affinity");
        Jewel l = jewel(2, Map.of(), "living_affinity");

        Solver.Input in = new Solver.Input();
        in.capacity = 8;
        in.baseFlag = "picking";
        in.requiredFlags.add("looter_affinity");
        in.goals.add(new Solver.NumGoal("mining_speed", 20, 0, 1, 0));
        in.pool.addAll(List.of(wUnique, wPlain, oUnique, g, l));

        Solver.Result r = Solver.solve(in);
        assertTrue(r.missing.isEmpty());
        assertFalse(r.over);
        assertEquals(8, r.used);
        assertTrue(r.selected.contains(wPlain));
        assertTrue(r.selected.contains(oUnique));
    }

    @Test
    void boundedFlagSearchRetriesWithPlainDedupWhenProfileDedupExhaustsNodeBudget() {
        // Construct a required-flag set with enough distinct secondary profiles on size-1 profile jewels
        // to trigger bounded fallback via a conflicting unique trap, verifying the retry path and final cover.
        Solver.Input in = new Solver.Input();
        in.capacity = 6;
        in.baseFlag = "picking";
        in.requiredFlags.addAll(List.of("axing", "shovelling", "reaping", "smelting", "pulverizing", "hydrovoid"));
        in.goals.add(new Solver.NumGoal("mining_speed", 100, 9, 1, 0));
        in.goals.add(new Solver.NumGoal("item_quantity", 1.0, 0, 1, 0));
        in.goals.add(new Solver.NumGoal("item_rarity", 1.0, 0, 1, 0));
        in.goals.add(new Solver.NumGoal("trap_disarming", 1.0, 0, 1, 0));
        in.goals.add(new Solver.NumGoal("copiously", 1.0, 0, 1, 0));
        in.niceFlags.add("soulbound");

        String[] stats = {"mining_speed", "item_quantity", "item_rarity", "trap_disarming", "copiously"};
        for (String req : List.of("axing", "shovelling", "reaping", "smelting", "pulverizing")) {
            for (int m = 1; m < (1 << stats.length); m++) {
                Map<String, Double> nums = new java.util.LinkedHashMap<>();
                for (int b = 0; b < stats.length; b++) if ((m & (1 << b)) != 0) nums.put(stats[b], 0.01);
                in.pool.add(jewel(1, nums, req));
            }
        }
        // Conflicting unique trap makes greedy take axing+shovelling and leave hydrovoid uncovered, entering bounded search.
        Jewel uniqTrap = jewel(1, Map.of(), "axing", "shovelling");
        uniqTrap.uniqueKey = "the_vault:trap";
        Jewel uniqHyd = jewel(1, Map.of(), "hydrovoid");
        uniqHyd.uniqueKey = "the_vault:trap";
        in.pool.add(uniqTrap);
        in.pool.add(uniqHyd);

        Solver.Result r = Solver.solve(in);
        assertTrue(r.missing.isEmpty(), "bounded search must find the feasible size-6 cover");
        assertFalse(r.over);
        assertTrue(r.used <= 6);
    }
}
