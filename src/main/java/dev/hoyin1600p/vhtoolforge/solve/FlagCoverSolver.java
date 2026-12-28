package dev.hoyin1600p.vhtoolforge.solve;

import dev.hoyin1600p.vhtoolforge.model.Craft;
import dev.hoyin1600p.vhtoolforge.model.Jewel;
import dev.hoyin1600p.vhtoolforge.stat.StatIds;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Covers must-have yes/no flags using greedy cost-per-flag selection, backward pruning,
 * and a bounded branch-and-bound fallback when greedy exceeds capacity or leaves flags missing.
 */
final class FlagCoverSolver {
    /** Node cap for the bounded branch-and-bound fallback when greedy required-flag covering exceeds capacity. */
    private static final int MAX_REQUIRED_FLAG_NODES = 10_000;

    private enum OptionKind { SINGLE, BUNDLE, CRAFT }

    private record FlagOption(OptionKind kind, List<Jewel> jewels, int totalSize, int covered, double cost,
                              boolean feasible, int crafts, double secondary) {
        boolean beats(FlagOption other) {
            if (other == null) return true;
            if (this.feasible != other.feasible) return this.feasible;
            if (Math.abs(this.cost - other.cost) > Solver.TOLERANCE) return this.cost < other.cost;
            if (this.crafts != other.crafts) return this.crafts < other.crafts;
            if (this.covered != other.covered) return this.covered > other.covered;
            if (this.totalSize != other.totalSize) return this.totalSize < other.totalSize;
            if (this.kind != other.kind && (this.kind == OptionKind.SINGLE || other.kind == OptionKind.SINGLE)
                    && (this.kind == OptionKind.BUNDLE || other.kind == OptionKind.BUNDLE)) {
                return this.kind == OptionKind.SINGLE;
            }
            return this.secondary > other.secondary + Solver.TOLERANCE;
        }
    }

    private record FlagCand(Jewel jewel, int mask, int size, int isCraft, double secondary) {}

    private static final class FlagSearchState {
        final Solver.Input in;
        final List<Jewel> forced;
        final List<FlagCand> cands;
        final int reqMask;
        final int looterBit;
        final int chestMask;
        final int capacity;
        final int maxCrafts;
        final int maxNodes;
        final boolean[] used;
        final Set<String> usedUniques = new HashSet<>();
        final List<Jewel> cur = new ArrayList<>();
        int nodes;
        int bestSize = Integer.MAX_VALUE;
        int bestCrafts = Integer.MAX_VALUE;
        double bestSecondary = -1.0;
        List<Jewel> bestJewels;

        FlagSearchState(Solver.Input in, List<Jewel> forced, List<FlagCand> cands, int reqMask, int looterBit,
                        int chestMask, int capacity, int maxCrafts, int maxNodes) {
            this.in = in;
            this.forced = forced;
            this.cands = cands;
            this.reqMask = reqMask;
            this.looterBit = looterBit;
            this.chestMask = chestMask;
            this.capacity = capacity;
            this.maxCrafts = maxCrafts;
            this.maxNodes = maxNodes;
            this.used = new boolean[cands.size()];
        }

        int effective(int haveMask) {
            int eff = haveMask;
            if (looterBit >= 0 && (eff & (1 << looterBit)) != 0) eff |= chestMask;
            if (chestMask != 0 && (eff & chestMask) == chestMask && looterBit >= 0) eff |= (1 << looterBit);
            return eff;
        }
    }

    /**
     * Covers every must-have flag not already provided by {@code locked}: comparing single stored jewels,
     * multi-jewel chest-affinity bundles (for Looter Affinity), and crafts on the same feasibility and
     * {@code size / covered} basis, else reporting the flag missing in {@code r}.
     * Returns an optional feasible alternative with strictly fewer crafts so the caller can check
     * whether it preserves all numeric and nice-to-have target scores.
     */
    static List<Jewel> coverRequiredFlags(Solver.Input in, List<Jewel> locked, Solver.Result r) {
        int forcedCount = locked.size();
        runGreedyCovering(in, locked, r);
        pruneRedundantLocked(in, locked, forcedCount, r.missing);
        resolveGreedyDeficit(in, locked, forcedCount, r);
        return findFewerCraftsAlternative(in, locked, forcedCount, r.missing);
    }

    private static void runGreedyCovering(Solver.Input in, List<Jewel> locked, Solver.Result r) {
        Set<String> need = new LinkedHashSet<>(in.requiredFlags);
        Solver.Totals lockedTotals = Solver.totals(in, locked);
        need.removeIf(lockedTotals::hasFlag);
        while (!need.isEmpty()) {
            String flag = need.iterator().next();
            FlagOption chosen = bestGreedyOption(in, locked, flag, need);
            if (chosen != null) {
                locked.addAll(chosen.jewels());
                Solver.Totals after = Solver.totals(in, locked);
                need.removeIf(after::hasFlag);
            } else {
                r.missing.add(flag);
                need.remove(flag);
            }
        }
    }

    private static FlagOption bestGreedyOption(Solver.Input in, List<Jewel> locked, String flag, Set<String> need) {
        Solver.Totals currentTotals = Solver.totals(in, locked);
        Set<String> currentFlags = currentTotals.flags;
        int remaining = in.capacity - Solver.totalSize(locked);
        FlagOption chosen = bestSingleOption(in, locked, flag, need, currentTotals, remaining);
        if (StatIds.LOOTER_AFFINITY.equals(flag)) {
            FlagOption bundle = bestChestBundleOption(in, locked, need, currentTotals, remaining);
            if (bundle != null && bundle.beats(chosen)) chosen = bundle;
        }
        FlagOption direct = craftOption(in, flag, in.crafts.get(flag), currentFlags, need, remaining);
        if (direct != null && direct.beats(chosen)) chosen = direct;
        if (isChestAffinity(flag)) {
            FlagOption looter = craftOption(
                    in, StatIds.LOOTER_AFFINITY, in.crafts.get(StatIds.LOOTER_AFFINITY), currentFlags, need, remaining);
            if (looter != null && looter.beats(chosen)) chosen = looter;
        }
        return chosen;
    }

    private static boolean isChestAffinity(String flag) {
        return Solver.CHEST_AFFINITIES.contains(flag);
    }

    private static FlagOption bestSingleOption(Solver.Input in, List<Jewel> locked, String flag, Set<String> need,
                                               Solver.Totals currentTotals, int remaining) {
        FlagOption chosen = null;
        for (Jewel j : in.pool) {
            if (locked.contains(j) || Solver.clashesUnique(locked, j) || !Solver.jewelSatisfies(j, flag)) continue;
            int covered = Solver.coveredBy(j, currentTotals.flags, need);
            if (covered <= 0) continue;
            FlagOption opt = new FlagOption(OptionKind.SINGLE, List.of(j), j.size, covered,
                    (double) j.size / covered, j.size <= remaining, 0, secondaryContribution(j, in, currentTotals));
            if (opt.beats(chosen)) chosen = opt;
        }
        return chosen;
    }

    private static FlagOption bestChestBundleOption(Solver.Input in, List<Jewel> locked, Set<String> need,
                                                    Solver.Totals currentTotals, int remaining) {
        List<Jewel> chestBundle = ChestBundleFinder.findChestBundle(in, currentTotals, locked, currentTotals.flags);
        if (chestBundle == null || chestBundle.isEmpty()) return null;
        int totalSize = 0;
        int craftCount = 0;
        Set<String> afterBundle = new HashSet<>(currentTotals.flags);
        for (Jewel bj : chestBundle) {
            totalSize += bj.size;
            if (bj.kind == Jewel.Kind.CRAFT) craftCount++;
            afterBundle.addAll(bj.flags);
        }
        int covered = Solver.countCovered(afterBundle, need);
        if (covered <= 0) return null;
        List<Jewel> withBundle = new ArrayList<>(locked.size() + chestBundle.size());
        withBundle.addAll(locked);
        withBundle.addAll(chestBundle);
        double bundleSec = (Solver.numScore(in, withBundle) + Solver.niceScore(in, withBundle))
                - (Solver.numScore(in, locked) + Solver.niceScore(in, locked));
        return new FlagOption(OptionKind.BUNDLE, chestBundle, totalSize, covered,
                (double) totalSize / covered, totalSize <= remaining, craftCount, bundleSec);
    }

    private static FlagOption craftOption(Solver.Input in, String craftFlag, Craft craft,
                                          Set<String> currentFlags, Set<String> need, int remaining) {
        if (craft == null) return null;
        Jewel craftJewel = Solver.craftPlaceholder(craftFlag, craft);
        int covered = Math.max(1, Solver.coveredBy(craftJewel, currentFlags, need));
        return new FlagOption(OptionKind.CRAFT, List.of(craftJewel), craft.size(), covered,
                (double) craft.size() / covered, craft.size() <= remaining, 1, 0.0);
    }

    private static void pruneRedundantLocked(Solver.Input in, List<Jewel> locked, int forcedCount, List<String> missing) {
        Set<String> coveredRequired = new LinkedHashSet<>(in.requiredFlags);
        coveredRequired.removeAll(missing);
        for (int i = locked.size() - 1; i >= forcedCount; i--) {
            List<Jewel> without = new ArrayList<>(locked.size() - 1);
            for (int k = 0; k < locked.size(); k++) if (k != i) without.add(locked.get(k));
            Solver.Totals t = Solver.totals(in, without);
            boolean allCovered = true;
            for (String req : coveredRequired) {
                if (!t.hasFlag(req)) {
                    allCovered = false;
                    break;
                }
            }
            if (allCovered) locked.remove(i);
        }
    }

    private static void resolveGreedyDeficit(Solver.Input in, List<Jewel> locked, int forcedCount, Solver.Result r) {
        int totalUsed = Solver.totalSize(locked);
        if ((totalUsed <= in.capacity && r.missing.isEmpty()) || in.requiredFlags.isEmpty()) return;
        List<Jewel> feasible = solveRequiredFlagsBounded(in, locked, forcedCount, in.requiredFlags);
        if (feasible == null) {
            List<Jewel> forced = locked.subList(0, forcedCount);
            Set<String> coverable = coverableFlags(in, forced, Solver.totals(in, forced));
            if (!coverable.isEmpty() && coverable.size() < in.requiredFlags.size()) {
                List<Jewel> alt = solveRequiredFlagsBounded(in, locked, forcedCount, coverable);
                if (alt != null) {
                    int altMissing = countMissing(in, alt);
                    int greedyMissing = r.missing.size();
                    if (altMissing < greedyMissing || (altMissing == greedyMissing && totalUsed > in.capacity)) {
                        feasible = alt;
                    }
                }
            }
        }
        if (feasible == null) return;
        locked.clear();
        locked.addAll(feasible);
        Solver.Totals finalTotals = Solver.totals(in, locked);
        r.missing.clear();
        for (String req : in.requiredFlags) {
            if (!finalTotals.hasFlag(req)) r.missing.add(req);
        }
    }

    private static List<Jewel> findFewerCraftsAlternative(Solver.Input in, List<Jewel> locked,
                                                         int forcedCount, List<String> missing) {
        int finalUsed = Solver.totalSize(locked);
        int finalCrafts = 0;
        for (Jewel j : locked) if (j.kind == Jewel.Kind.CRAFT) finalCrafts++;
        int forcedCrafts = 0;
        for (int i = 0; i < forcedCount; i++) if (locked.get(i).kind == Jewel.Kind.CRAFT) forcedCrafts++;
        int addedCrafts = finalCrafts - forcedCrafts;
        if (finalUsed > in.capacity || addedCrafts <= 0 || in.requiredFlags.isEmpty()) return null;
        Set<String> targetSet = new LinkedHashSet<>(in.requiredFlags);
        targetSet.removeAll(missing);
        if (targetSet.isEmpty()) return null;
        boolean hasSecondaryGoals = !in.goals.isEmpty() || !in.niceFlags.isEmpty();
        int altMaxSize = hasSecondaryGoals ? in.capacity : Math.min(in.capacity, finalUsed);
        return solveRequiredFlagsBounded(in, locked, forcedCount, targetSet, altMaxSize, addedCrafts - 1);
    }

    /** Required flags with at least one eligible non-forced candidate (or craft), independent of greedy conflicts. */
    private static Set<String> coverableFlags(Solver.Input in, List<Jewel> forced, Solver.Totals forcedTotals) {
        Set<String> availableFlags = new HashSet<>(forcedTotals.flags);
        for (Jewel j : in.pool) {
            if (forced.contains(j) || Solver.clashesUnique(forced, j)) continue;
            availableFlags.addAll(j.flags);
        }
        availableFlags.addAll(in.crafts.keySet());
        boolean hasLooter = availableFlags.contains(StatIds.LOOTER_AFFINITY);
        boolean hasAllChests = availableFlags.containsAll(Solver.CHEST_AFFINITIES);
        Set<String> out = new LinkedHashSet<>();
        for (String req : in.requiredFlags) {
            if (availableFlags.contains(req)
                    || (Solver.CHEST_AFFINITIES.contains(req) && hasLooter)
                    || (StatIds.LOOTER_AFFINITY.equals(req) && hasAllChests)) {
                out.add(req);
            }
        }
        return out;
    }

    private static int countMissing(Solver.Input in, List<Jewel> sel) {
        Solver.Totals t = Solver.totals(in, sel);
        int miss = 0;
        for (String req : in.requiredFlags) if (!t.hasFlag(req)) miss++;
        return miss;
    }

    /**
     * Compact signature of the unsatisfied secondary goal numeric stats and nice-to-have flags
     * a jewel touches, so bounded flag dedup preserves complementary secondary profiles.
     */
    private static String secondaryProfile(Jewel j, Solver.Input in, Solver.Totals baseTotals) {
        StringBuilder sb = new StringBuilder(32);
        for (Solver.NumGoal g : in.goals) {
            if (g.target() <= 0) continue;
            Double v = j.nums.get(g.stat());
            if (v == null || v <= 0) continue;
            double fromBase = baseTotals.nums.getOrDefault(g.stat(), 0.0);
            if (g.base() + fromBase >= g.target() - Solver.TOLERANCE) continue;
            if (g.jewelCap() > 0 && fromBase >= g.jewelCap() - Solver.TOLERANCE) continue;
            sb.append('N').append(g.stat()).append(',');
        }
        for (String f : in.niceFlags) {
            if (!baseTotals.hasFlag(f) && Solver.jewelSatisfies(j, f)) sb.append('F').append(f).append(',');
        }
        return sb.toString();
    }

    /**
     * Marginal weighted numeric goal progress (capped by remaining target headroom and {@code jewelCap})
     * plus nice-to-have flag coverage not already satisfied by {@code baseTotals}.
     */
    private static double secondaryContribution(Jewel j, Solver.Input in, Solver.Totals baseTotals) {
        double s = 0;
        for (Solver.NumGoal g : in.goals) {
            if (g.target() <= 0) continue;
            Double v = j.nums.get(g.stat());
            if (v == null || v <= 0) continue;
            double fromBase = baseTotals.nums.getOrDefault(g.stat(), 0.0);
            double headroom = Math.max(0.0, g.target() - (g.base() + fromBase));
            if (headroom <= 0) continue;
            double add = g.jewelCap() > 0 ? Math.min(v, Math.max(0.0, g.jewelCap() - fromBase)) : v;
            add = Math.min(add, headroom);
            if (add > 0) s += g.weight() * (add / g.target());
        }
        for (String f : in.niceFlags) {
            if (!baseTotals.hasFlag(f) && Solver.jewelSatisfies(j, f)) s += 1.0;
        }
        return s;
    }

    private static List<Jewel> solveRequiredFlagsBounded(Solver.Input in, List<Jewel> locked,
                                                         int forcedCount, Set<String> coveredRequired) {
        return solveRequiredFlagsBounded(in, locked, forcedCount, coveredRequired, in.capacity, Integer.MAX_VALUE);
    }

    private static List<Jewel> solveRequiredFlagsBounded(Solver.Input in, List<Jewel> locked, int forcedCount,
                                                         Set<String> coveredRequired, int maxSize, int maxCrafts) {
        List<Jewel> forced = new ArrayList<>(locked.subList(0, forcedCount));
        Solver.Totals forcedTotals = Solver.totals(in, forced);
        int forcedUsed = Solver.totalSize(forced);
        Set<String> uncovered = new LinkedHashSet<>(coveredRequired);
        uncovered.removeIf(forcedTotals::hasFlag);
        if (uncovered.isEmpty()) return forcedUsed <= maxSize ? forced : null;

        Map<String, Integer> bitOf = new HashMap<>();
        int[] masks = assignFlagBits(uncovered, forcedTotals.flags, bitOf);
        if (masks == null) return null;
        int reqMask = masks[0], looterBit = masks[1], chestMask = masks[2];

        FlagSearchState st = runFlagSearch(
                in, forced, forcedTotals, bitOf, looterBit, chestMask, reqMask, forcedUsed, maxSize, maxCrafts, true);
        if (st == null) return null;
        if (st.nodes > st.maxNodes && st.bestJewels == null) {
            // Retry with plain (mask, isCraft, uniqueKey) dedup so expanded secondary profiles
            // never push a solvable cover past MAX_REQUIRED_FLAG_NODES.
            FlagSearchState retry = runFlagSearch(
                    in, forced, forcedTotals, bitOf, looterBit, chestMask, reqMask, forcedUsed, maxSize, maxCrafts, false);
            if (retry != null) st = retry;
        }
        if (st.bestJewels == null || st.bestSize > maxSize || st.bestCrafts > maxCrafts) return null;
        List<Jewel> result = new ArrayList<>(forced.size() + st.bestJewels.size());
        result.addAll(forced);
        result.addAll(st.bestJewels);
        return result;
    }

    /** Returns {@code {reqMask, looterBit, chestMask}}, or null if more than 30 bits are needed. */
    private static int[] assignFlagBits(Set<String> uncovered, Set<String> forcedFlags, Map<String, Integer> bitOf) {
        int nextBit = 0;
        int reqMask = 0;
        for (String f : uncovered) {
            Integer existing = bitOf.get(f);
            if (existing == null) {
                if (nextBit >= 30) return null;
                existing = nextBit++;
                bitOf.put(f, existing);
            }
            reqMask |= 1 << existing;
        }
        int looterBit = bitOf.getOrDefault(StatIds.LOOTER_AFFINITY, -1);
        int chestMask = 0;
        for (String cf : Solver.CHEST_LIST) {
            Integer b = bitOf.get(cf);
            if (b == null && looterBit >= 0 && !forcedFlags.contains(cf)) {
                if (nextBit >= 30) return null;
                b = nextBit++;
                bitOf.put(cf, b);
            }
            if (b != null) chestMask |= 1 << b;
        }
        return new int[]{reqMask, looterBit, chestMask};
    }

    private static FlagSearchState runFlagSearch(Solver.Input in, List<Jewel> forced, Solver.Totals forcedTotals,
                                                 Map<String, Integer> bitOf, int looterBit, int chestMask,
                                                 int reqMask, int forcedUsed, int maxSize, int maxCrafts,
                                                 boolean includeSecondaryProfile) {
        List<FlagCand> raw = buildFlagCandidates(
                in, forced, forcedTotals, bitOf, looterBit, chestMask, reqMask, includeSecondaryProfile);
        int minNegSum = 0;
        for (FlagCand fc : raw) if (fc.size < 0) minNegSum += fc.size;
        if (forcedUsed + minNegSum > maxSize) return null;
        FlagSearchState st = new FlagSearchState(
                in, forced, raw, reqMask, looterBit, chestMask, maxSize, maxCrafts, MAX_REQUIRED_FLAG_NODES);
        searchRequiredFlags(st, 0, forcedUsed, 0, minNegSum);
        return st;
    }

    private static List<FlagCand> buildFlagCandidates(Solver.Input in, List<Jewel> forced, Solver.Totals forcedTotals,
                                                      Map<String, Integer> bitOf, int looterBit, int chestMask,
                                                      int reqMask, boolean includeSecondaryProfile) {
        List<FlagCand> raw = new ArrayList<>();
        Map<String, FlagCand> bestNonNeg = new HashMap<>();
        for (Jewel j : in.pool) {
            if (forced.contains(j) || Solver.clashesUnique(forced, j)) continue;
            addFlagCandidate(raw, bestNonNeg, in, forcedTotals, j, 0, bitOf, looterBit, chestMask, includeSecondaryProfile);
        }
        for (Map.Entry<String, Craft> e : in.crafts.entrySet()) {
            Jewel cj = Solver.craftPlaceholder(e.getKey(), e.getValue());
            addFlagCandidate(raw, bestNonNeg, in, forcedTotals, cj, 1, bitOf, looterBit, chestMask, includeSecondaryProfile);
        }
        raw.addAll(bestNonNeg.values());
        raw.sort((a, b) -> compareFlagCandidates(a, b, reqMask));
        return raw;
    }

    private static void addFlagCandidate(List<FlagCand> raw, Map<String, FlagCand> bestNonNeg, Solver.Input in,
                                         Solver.Totals forcedTotals, Jewel j, int isCraft,
                                         Map<String, Integer> bitOf, int looterBit, int chestMask,
                                         boolean includeSecondaryProfile) {
        int mask = flagCandMask(j, bitOf, looterBit, chestMask);
        if (mask == 0) return;
        FlagCand fc = new FlagCand(j, mask, j.size, isCraft, secondaryContribution(j, in, forcedTotals));
        if (j.size < 0) {
            raw.add(fc);
            return;
        }
        String uk = isCraft == 0 && j.uniqueKey != null ? j.uniqueKey : "";
        String dk = mask + "|" + isCraft + "|" + uk;
        if (includeSecondaryProfile) dk += "|" + secondaryProfile(j, in, forcedTotals);
        FlagCand prev = bestNonNeg.get(dk);
        if (prev == null || fc.size < prev.size
                || (fc.size == prev.size && fc.secondary > prev.secondary + Solver.TOLERANCE)) {
            bestNonNeg.put(dk, fc);
        }
    }

    private static int compareFlagCandidates(FlagCand a, FlagCand b, int reqMask) {
        int ac = Math.max(1, Integer.bitCount(a.mask & reqMask));
        int bc = Math.max(1, Integer.bitCount(b.mask & reqMask));
        int cmp = Double.compare((double) a.size / ac, (double) b.size / bc);
        if (cmp != 0) return cmp;
        cmp = Integer.compare(a.size, b.size);
        if (cmp != 0) return cmp;
        cmp = Integer.compare(a.isCraft, b.isCraft);
        if (cmp != 0) return cmp;
        return Double.compare(b.secondary, a.secondary);
    }

    private static int flagCandMask(Jewel j, Map<String, Integer> bitOf, int looterBit, int chestMask) {
        int mask = 0;
        if (j.flags.contains(StatIds.LOOTER_AFFINITY)) {
            if (looterBit >= 0) mask |= 1 << looterBit;
            mask |= chestMask;
        }
        for (String f : j.flags) {
            Integer b = bitOf.get(f);
            if (b != null) mask |= 1 << b;
        }
        return mask;
    }

    private static void searchRequiredFlags(FlagSearchState st, int haveMask, int usedSize, int crafts, int remNegSum) {
        if (++st.nodes > st.maxNodes) return;
        int eff = st.effective(haveMask);
        int missing = st.reqMask & ~eff;
        if (missing == 0) {
            recordCompleteCover(st, usedSize, crafts);
            return;
        }
        int lb = usedSize + remNegSum;
        if (lb > st.capacity || crafts > st.maxCrafts) return;
        if (st.bestJewels != null && (lb > st.bestSize || (lb == st.bestSize && crafts > st.bestCrafts))) return;

        int branchMask = missing;
        if (st.looterBit >= 0 && (missing & (1 << st.looterBit)) != 0) {
            int missingChests = st.chestMask & ~eff;
            if (missingChests != 0) branchMask = missingChests;
        }
        int bestBit = pickMrvBit(st, branchMask);
        if (bestBit < 0) return;

        int bm = 1 << bestBit;
        for (int i = 0; i < st.cands.size(); i++) {
            if (st.nodes > st.maxNodes) return;
            if (st.used[i]) continue;
            FlagCand fc = st.cands.get(i);
            if ((fc.mask & bm) == 0) continue;
            String uk = fc.jewel.uniqueKey;
            if (uk != null && st.usedUniques.contains(uk)) continue;
            int nextRemNeg = fc.size < 0 ? remNegSum - fc.size : remNegSum;
            st.used[i] = true;
            if (uk != null) st.usedUniques.add(uk);
            st.cur.add(fc.jewel);
            searchRequiredFlags(st, haveMask | fc.mask, usedSize + fc.size, crafts + fc.isCraft, nextRemNeg);
            st.cur.remove(st.cur.size() - 1);
            if (uk != null) st.usedUniques.remove(uk);
            st.used[i] = false;
        }
    }

    private static void recordCompleteCover(FlagSearchState st, int usedSize, int crafts) {
        if (usedSize > st.capacity || crafts > st.maxCrafts) return;
        if (st.bestJewels != null && (usedSize > st.bestSize || (usedSize == st.bestSize && crafts > st.bestCrafts))) {
            return;
        }
        List<Jewel> combined = new ArrayList<>(st.forced.size() + st.cur.size());
        combined.addAll(st.forced);
        combined.addAll(st.cur);
        double secondary = Solver.numScore(st.in, combined) + Solver.niceScore(st.in, combined);
        boolean better = st.bestJewels == null
                || usedSize < st.bestSize
                || (usedSize == st.bestSize && crafts < st.bestCrafts)
                || (usedSize == st.bestSize && crafts == st.bestCrafts && secondary > st.bestSecondary + Solver.TOLERANCE)
                || (usedSize == st.bestSize && crafts == st.bestCrafts
                && Math.abs(secondary - st.bestSecondary) <= Solver.TOLERANCE && st.cur.size() < st.bestJewels.size());
        if (better) {
            st.bestSize = usedSize;
            st.bestCrafts = crafts;
            st.bestSecondary = secondary;
            st.bestJewels = new ArrayList<>(st.cur);
        }
    }

    private static int pickMrvBit(FlagSearchState st, int branchMask) {
        int bestBit = -1;
        int bestCount = Integer.MAX_VALUE;
        for (int m = branchMask; m != 0; m &= (m - 1)) {
            int bit = Integer.numberOfTrailingZeros(m);
            int bm = 1 << bit;
            int cnt = 0;
            for (int i = 0; i < st.cands.size(); i++) {
                if (st.used[i]) continue;
                FlagCand fc = st.cands.get(i);
                if ((fc.mask & bm) == 0) continue;
                if (fc.jewel.uniqueKey != null && st.usedUniques.contains(fc.jewel.uniqueKey)) continue;
                cnt++;
            }
            if (cnt == 0) return -1;
            if (cnt < bestCount) {
                bestCount = cnt;
                bestBit = bit;
            }
        }
        return bestBit;
    }

    private FlagCoverSolver() {}
}
