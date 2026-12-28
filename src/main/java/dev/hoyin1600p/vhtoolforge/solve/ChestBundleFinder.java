package dev.hoyin1600p.vhtoolforge.solve;

import dev.hoyin1600p.vhtoolforge.model.Craft;
import dev.hoyin1600p.vhtoolforge.model.Jewel;
import dev.hoyin1600p.vhtoolforge.stat.StatIds;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 4-bit bitmask DP finding a minimum-size, minimum-craft set of distinct stored jewels and/or
 * individual chest-affinity crafts covering all missing chest affinities.
 */
final class ChestBundleFinder {
    private static final int MAX_BUNDLE_STATES_PER_MASK = 16;

    private record BundleState(int size, int crafts, double secondary, List<Jewel> jewels) {
        boolean beats(BundleState other) {
            if (other == null) return true;
            if (this.size != other.size) return this.size < other.size;
            if (this.crafts != other.crafts) return this.crafts < other.crafts;
            if (Math.abs(this.secondary - other.secondary) > Solver.TOLERANCE) return this.secondary > other.secondary;
            return this.jewels.size() < other.jewels.size();
        }
    }

    /**
     * Retains distinct secondary-stat and unique-key profiles (capped at
     * {@link #MAX_BUNDLE_STATES_PER_MASK} per mask) at equal {@code (size, crafts)} to reduce
     * pool-order sensitivity during tie-breaking. Returns null if no cover exists.
     */
    @SuppressWarnings("unchecked")
    static List<Jewel> findChestBundle(Solver.Input in, Solver.Totals baseTotals,
                                       List<Jewel> locked, Set<String> currentFlags) {
        int needMask = computeNeedMask(currentFlags);
        if (needMask == 0) return List.of();
        int states = 1 << Solver.CHEST_LIST.size();
        int[] dpSize = new int[states];
        int[] dpCrafts = new int[states];
        Arrays.fill(dpSize, Integer.MAX_VALUE);
        Arrays.fill(dpCrafts, Integer.MAX_VALUE);
        Map<String, BundleState>[] dpStates = new Map[states];
        for (int s = 0; s < states; s++) dpStates[s] = new LinkedHashMap<>();
        dpSize[0] = 0;
        dpCrafts[0] = 0;
        dpStates[0].put("", new BundleState(0, 0, bundleSecondary(in, baseTotals, List.of()), List.of()));

        for (Jewel j : collectOptions(in, locked, needMask)) {
            int mask = chestMaskFor(j, needMask);
            if (mask != 0) applyJewel(in, baseTotals, j, mask, dpSize, dpCrafts, dpStates);
        }
        BundleState best = null;
        for (BundleState bs : dpStates[needMask].values()) {
            if (bs.beats(best)) best = bs;
        }
        return best == null ? null : best.jewels;
    }

    private static int computeNeedMask(Set<String> currentFlags) {
        int needMask = 0;
        for (int b = 0; b < Solver.CHEST_LIST.size(); b++) {
            if (!currentFlags.contains(Solver.CHEST_LIST.get(b))) needMask |= 1 << b;
        }
        return needMask;
    }

    private static List<Jewel> collectOptions(Solver.Input in, List<Jewel> locked, int needMask) {
        List<Jewel> options = new ArrayList<>(in.pool.size() + Solver.CHEST_LIST.size());
        for (Jewel j : in.pool) {
            if (!locked.contains(j) && !Solver.clashesUnique(locked, j)) options.add(j);
        }
        for (int b = 0; b < Solver.CHEST_LIST.size(); b++) {
            if ((needMask & (1 << b)) == 0) continue;
            String cf = Solver.CHEST_LIST.get(b);
            Craft c = in.crafts.get(cf);
            if (c != null) options.add(Solver.craftPlaceholder(cf, c));
        }
        return options;
    }

    private static int chestMaskFor(Jewel j, int needMask) {
        int mask = 0;
        for (int b = 0; b < Solver.CHEST_LIST.size(); b++) {
            if ((needMask & (1 << b)) != 0 && j.flags.contains(Solver.CHEST_LIST.get(b))) mask |= 1 << b;
        }
        return mask;
    }

    private static void applyJewel(Solver.Input in, Solver.Totals baseTotals, Jewel j, int mask,
                                   int[] dpSize, int[] dpCrafts, Map<String, BundleState>[] dpStates) {
        int isCraft = j.kind == Jewel.Kind.CRAFT ? 1 : 0;
        for (int cur = dpSize.length - 1; cur >= 0; cur--) {
            if (dpSize[cur] == Integer.MAX_VALUE) continue;
            int next = cur | mask;
            if (next == cur) continue;
            int candSize = dpSize[cur] + j.size;
            int candCrafts = dpCrafts[cur] + isCraft;
            if (candSize > dpSize[next] || (candSize == dpSize[next] && candCrafts > dpCrafts[next])) continue;
            boolean resetNext = candSize < dpSize[next] || candCrafts < dpCrafts[next];
            for (BundleState prev : dpStates[cur].values()) {
                if (hasUniqueClash(prev.jewels, j.uniqueKey)) continue;
                List<Jewel> list = new ArrayList<>(prev.jewels.size() + 1);
                list.addAll(prev.jewels);
                list.add(j);
                BundleState cand = new BundleState(candSize, candCrafts, bundleSecondary(in, baseTotals, list), list);
                String profile = bundleSecondaryProfile(in, baseTotals, list);
                if (resetNext) {
                    dpSize[next] = candSize;
                    dpCrafts[next] = candCrafts;
                    dpStates[next].clear();
                    dpStates[next].put(profile, cand);
                    resetNext = false;
                } else {
                    recordCandidate(dpStates[next], profile, cand);
                }
            }
        }
    }

    private static boolean hasUniqueClash(List<Jewel> jewels, String uniqueKey) {
        if (uniqueKey == null) return false;
        for (Jewel ex : jewels) {
            if (uniqueKey.equals(ex.uniqueKey)) return true;
        }
        return false;
    }

    private static void recordCandidate(Map<String, BundleState> bucket, String profile, BundleState cand) {
        BundleState existing = bucket.get(profile);
        if (existing != null) {
            if (cand.beats(existing)) bucket.put(profile, cand);
            return;
        }
        if (bucket.size() < MAX_BUNDLE_STATES_PER_MASK) {
            bucket.put(profile, cand);
            return;
        }
        String worstKey = null;
        BundleState worst = null;
        for (Map.Entry<String, BundleState> entry : bucket.entrySet()) {
            if (worst == null || worst.beats(entry.getValue())) {
                worst = entry.getValue();
                worstKey = entry.getKey();
            }
        }
        if (worstKey != null && cand.beats(worst)) {
            bucket.remove(worstKey);
            bucket.put(profile, cand);
        }
    }

    /** Exact cumulative numeric and nice-to-have score of {@code baseTotals} plus {@code bundle}. */
    private static double bundleSecondary(Solver.Input in, Solver.Totals baseTotals, List<Jewel> bundle) {
        Map<String, Double> nums = new HashMap<>(baseTotals.nums);
        Set<String> flags = new HashSet<>(baseTotals.flags);
        for (Jewel bj : bundle) {
            for (String f : bj.flags) if (!StatIds.HAMMERING.equals(f)) flags.add(f);
            for (Map.Entry<String, Double> e : bj.nums.entrySet()) {
                if (StatIds.HAMMER_SIZE.equals(e.getKey()) && !in.hammer) continue;
                nums.merge(e.getKey(), e.getValue(), Double::sum);
            }
        }
        double s = 0;
        for (Solver.NumGoal g : in.goals) {
            if (g.target() <= 0) continue;
            double v = nums.getOrDefault(g.stat(), 0.0);
            if (g.jewelCap() > 0) v = Math.min(g.jewelCap(), v);
            s += g.weight() * Math.min(1.0, (g.base() + v) / g.target());
        }
        boolean hasLooter = flags.contains(StatIds.LOOTER_AFFINITY);
        boolean hasAllChests = flags.containsAll(Solver.CHEST_AFFINITIES);
        for (String f : in.niceFlags) {
            if (flags.contains(f)
                    || (Solver.CHEST_AFFINITIES.contains(f) && hasLooter)
                    || (StatIds.LOOTER_AFFINITY.equals(f) && hasAllChests)) {
                s += 1.0;
            }
        }
        return s;
    }

    private static String bundleSecondaryProfile(Solver.Input in, Solver.Totals baseTotals, List<Jewel> bundle) {
        Set<String> touchedNums = new HashSet<>();
        Set<String> touchedFlags = new HashSet<>();
        List<String> uniques = new ArrayList<>();
        for (Jewel bj : bundle) {
            if (bj.uniqueKey != null && !uniques.contains(bj.uniqueKey)) uniques.add(bj.uniqueKey);
            for (String f : bj.flags) if (!StatIds.HAMMERING.equals(f)) touchedFlags.add(f);
            for (Map.Entry<String, Double> e : bj.nums.entrySet()) {
                if (e.getValue() > 0) touchedNums.add(e.getKey());
            }
        }
        StringBuilder sb = new StringBuilder(32);
        appendGoalProfile(sb, in, baseTotals, touchedNums);
        appendNiceFlagProfile(sb, in, baseTotals, touchedFlags);
        if (!uniques.isEmpty()) {
            uniques.sort(String::compareTo);
            sb.append("|U");
            for (String u : uniques) sb.append(u).append(',');
        }
        return sb.toString();
    }

    private static void appendGoalProfile(StringBuilder sb, Solver.Input in, Solver.Totals baseTotals,
                                          Set<String> touchedNums) {
        for (Solver.NumGoal g : in.goals) {
            if (StatIds.HAMMER_SIZE.equals(g.stat()) && !in.hammer) continue;
            if (g.target() <= 0 || !touchedNums.contains(g.stat())) continue;
            double fromBase = baseTotals.nums.getOrDefault(g.stat(), 0.0);
            if (g.base() + fromBase >= g.target() - Solver.TOLERANCE) continue;
            if (g.jewelCap() > 0 && fromBase >= g.jewelCap() - Solver.TOLERANCE) continue;
            sb.append('N').append(g.stat()).append(',');
        }
    }

    private static void appendNiceFlagProfile(StringBuilder sb, Solver.Input in, Solver.Totals baseTotals,
                                              Set<String> touchedFlags) {
        boolean hasLooter = touchedFlags.contains(StatIds.LOOTER_AFFINITY);
        boolean hasAllChests = touchedFlags.containsAll(Solver.CHEST_AFFINITIES);
        for (String f : in.niceFlags) {
            if (baseTotals.hasFlag(f)) continue;
            if (touchedFlags.contains(f)
                    || (Solver.CHEST_AFFINITIES.contains(f) && hasLooter)
                    || (StatIds.LOOTER_AFFINITY.equals(f) && hasAllChests)) {
                sb.append('F').append(f).append(',');
            }
        }
    }

    private ChestBundleFinder() {}
}
