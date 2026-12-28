package dev.hoyin1600p.vhtoolforge.solve;

import dev.hoyin1600p.vhtoolforge.model.Craft;
import dev.hoyin1600p.vhtoolforge.model.Jewel;
import dev.hoyin1600p.vhtoolforge.stat.StatIds;
import dev.hoyin1600p.vhtoolforge.stat.Stats;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Picks jewels for one tool.
 * <ol>
 *   <li>Ticked unique jewels go in first.</li>
 *   <li>Every must-have yes/no stat is covered next: from storage when that costs no more space than
 *       crafting it, otherwise a craft placeholder reserves the recipe's size.</li>
 *   <li>Remaining capacity goes to the number targets (and nice-to-have flags) by weighted score:
 *       greedy by gain per size, then swap/removal local search, from a few starting orders.</li>
 * </ol>
 * Pure Java so it can be unit-tested without Minecraft.
 */
public final class Solver {
    /** Smallest score gain that counts as an improvement. */
    private static final double TOLERANCE = 1e-12;
    /** Weight of the preference for using less capacity, relative to one unit of score. */
    private static final double CAPACITY_TIEBREAK = 1e-4;
    /** Cap on swap/removal rounds per starting order. */
    private static final int LOCAL_SEARCH_PASSES = 40;
    /** Number of greedy starting orders tried (see {@code optimize}). */
    private static final int GREEDY_ORDERS = 3;
    /** Tiny penalty per crafted jewel so stored jewels always beat crafting an identical jewel. */
    private static final double CRAFT_PENALTY = 1e-5;
    /** Upper bound on copies generated for a single fixed-value numeric craft. */
    private static final int MAX_CRAFT_COPIES = 256;
    /** Node cap for the bounded branch-and-bound fallback when greedy required-flag covering exceeds capacity. */
    private static final int MAX_REQUIRED_FLAG_NODES = 10_000;
    /** The four individual chest affinities covered by Looter Affinity. */
    private static final List<String> CHEST_LIST = List.of(
            StatIds.WOODEN_AFFINITY, StatIds.ORNATE_AFFINITY, StatIds.GILDED_AFFINITY, StatIds.LIVING_AFFINITY);
    private static final Set<String> CHEST_AFFINITIES = Set.copyOf(CHEST_LIST);

    /** A number target: the wanted total, the tool's base value, the priority weight and an optional cap on what jewels may add. */
    public record NumGoal(String stat, double target, double base, double weight, double jewelCap) {}

    /** Everything the solver needs for one tool: capacity, goals, flags and the jewels to pick from. */
    public static final class Input {
        public int capacity;
        public String baseFlag;
        public boolean hammer;
        public List<NumGoal> goals = new ArrayList<>();
        public Set<String> requiredFlags = new LinkedHashSet<>();
        public Set<String> niceFlags = new LinkedHashSet<>();
        public List<Jewel> pool = new ArrayList<>();
        public List<Jewel> forced = new ArrayList<>();
        public Map<String, Craft> crafts = new HashMap<>();
        public Map<String, Craft> numCrafts = new HashMap<>();
        public boolean craftStatJewels;
    }

    /** The solver's pick and how well it meets the targets. */
    public static final class Result {
        public List<Jewel> selected = new ArrayList<>();
        public int used;
        public int capacity;
        public boolean over;
        public List<String> missing = new ArrayList<>();
        public List<Jewel> crafts = new ArrayList<>();
        public double score;
        public double maxScore;

        /** The score as a fraction of the best possible score; 1 when there is nothing to score. */
        public double percent() {
            return maxScore <= 0 ? 1 : score / maxScore;
        }

        /** Total extra capacity granted by negative-size jewels (e.g. Geode) in the selection. */
        public int addedCapacity() {
            int added = 0;
            for (Jewel j : selected) if (j.size < 0) added += -j.size;
            return added;
        }

        /** Base capacity plus any extra capacity added by negative-size jewels. */
        public int effectiveCapacity() {
            return capacity + addedCapacity();
        }

        /** Total capacity consumed by positive-size jewels in the selection. */
        public int positiveUsed() {
            int pos = 0;
            for (Jewel j : selected) if (j.size > 0) pos += j.size;
            return pos;
        }
    }

    /** Stat totals of a selection (jewel contributions only; bases are added by the caller). */
    public static final class Totals {
        public final Map<String, Double> nums = new HashMap<>();
        public final Set<String> flags = new HashSet<>();

        /** True if this flag is present, treating Looter Affinity as equivalent to the four chest affinities. */
        public boolean hasFlag(String flag) {
            if (flags.contains(flag)) return true;
            if (CHEST_AFFINITIES.contains(flag) && flags.contains(StatIds.LOOTER_AFFINITY)) return true;
            return StatIds.LOOTER_AFFINITY.equals(flag) && flags.containsAll(CHEST_AFFINITIES);
        }
    }

    /** Adds up the stats of a selection, applying the per-stat caps on what jewels may add. */
    public static Totals totals(Input in, List<Jewel> sel) {
        Totals t = new Totals();
        if (in.baseFlag != null) t.flags.add(in.baseFlag);
        for (Jewel j : sel) {
            for (String f : j.flags) if (!StatIds.HAMMERING.equals(f)) t.flags.add(f);
            for (Map.Entry<String, Double> e : j.nums.entrySet()) {
                if (StatIds.HAMMER_SIZE.equals(e.getKey()) && !in.hammer) continue;
                t.nums.merge(e.getKey(), e.getValue(), Double::sum);
            }
        }
        for (NumGoal g : in.goals) {
            if (g.jewelCap() > 0 && t.nums.containsKey(g.stat())) t.nums.put(g.stat(), Math.min(g.jewelCap(), t.nums.get(g.stat())));
        }
        return t;
    }

    static double score(Input in, List<Jewel> sel) {
        Totals t = totals(in, sel);
        double s = 0;
        for (NumGoal g : in.goals) {
            double total = g.base() + t.nums.getOrDefault(g.stat(), 0.0);
            s += g.weight() * Math.min(1.0, total / g.target());
        }
        for (String f : in.niceFlags) if (t.hasFlag(f)) s += 1;
        return s;
    }

    static double maxScore(Input in) {
        double m = in.niceFlags.size();
        for (NumGoal g : in.goals) m += g.weight();
        return m;
    }

    /** Picks the jewels for one tool; the class description lists the steps. */
    public static Result solve(Input in) {
        Result r = new Result();
        r.capacity = in.capacity;
        r.maxScore = maxScore(in);

        // 1-2: forced uniques, then must-have flags.
        List<Jewel> locked = new ArrayList<>(in.forced);
        List<Jewel> fewerCrafts = coverRequiredFlags(in, locked, r);
        int lockedUsed = locked.stream().mapToInt(j -> j.size).sum();
        if (lockedUsed > in.capacity) {
            r.selected = locked;
            r.used = lockedUsed;
            r.over = true;
            r.score = score(in, locked);
            collectCrafts(r);
            return r;
        }
        if (in.goals.isEmpty() && in.niceFlags.isEmpty()) {
            List<Jewel> chosen = fewerCrafts != null ? fewerCrafts : locked;
            r.selected = chosen;
            r.used = chosen.stream().mapToInt(j -> j.size).sum();
            r.score = score(in, chosen);
            collectCrafts(r);
            return r;
        }

        // 3: score the rest, from a few greedy starting orders, then drop any craft made redundant by step 3
        // and refill the freed capacity.
        List<Jewel> best = optimizeAndPrune(in, locked, r.missing);
        if (fewerCrafts != null) {
            List<Jewel> alt = optimizeAndPrune(in, fewerCrafts, r.missing);
            if (shouldAdoptFewerCrafts(in, best, alt)) best = alt;
        }
        r.selected = best;
        r.used = best.stream().mapToInt(j -> j.size).sum();
        r.score = score(in, best);
        collectCrafts(r);
        return r;
    }

    private static List<Jewel> optimizeAndPrune(Input in, List<Jewel> locked, List<String> missing) {
        List<Jewel> current = locked;
        int maxPasses = locked.size() + 2;
        for (int pass = 0; pass < maxPasses; pass++) {
            List<Jewel> sel = optimizeSelection(in, current);
            List<Jewel> pruned = pruneRedundantCrafts(in, sel, missing);
            if (pruned.size() == sel.size() || pruned.equals(current)) return pruned;
            current = pruned;
        }
        return current;
    }

    private static List<Jewel> optimizeSelection(Input in, List<Jewel> locked) {
        List<Jewel> rawCandidates = candidates(in, locked);
        List<Cand> candidates = new ArrayList<>(rawCandidates.size());
        for (Jewel j : rawCandidates) candidates.add(new Cand(j, candidateKey(j)));
        List<Jewel> best = null;
        double bestObj = -Double.MAX_VALUE;
        for (int order = 0; order < GREEDY_ORDERS; order++) {
            List<Jewel> sel = optimize(in, locked, candidates, order);
            double o = objective(in, sel);
            if (o > bestObj) {
                bestObj = o;
                best = sel;
            }
        }
        return best;
    }

    private static boolean shouldAdoptFewerCrafts(Input in, List<Jewel> orig, List<Jewel> alt) {
        double origNum = numScore(in, orig);
        double altNum = numScore(in, alt);
        double origNice = niceScore(in, orig);
        double altNice = niceScore(in, alt);
        if (altNum < origNum - 1e-9 || altNice < origNice - 1e-9) return false;
        if (altNum > origNum + 1e-9 || altNice > origNice + 1e-9) return true;
        int origCrafts = 0;
        int altCrafts = 0;
        for (Jewel j : orig) if (j.kind == Jewel.Kind.CRAFT) origCrafts++;
        for (Jewel j : alt) if (j.kind == Jewel.Kind.CRAFT) altCrafts++;
        if (altCrafts != origCrafts) return altCrafts < origCrafts && totalSize(alt) <= totalSize(orig);
        return totalSize(alt) < totalSize(orig);
    }

    private static int totalSize(List<Jewel> sel) {
        int s = 0;
        for (Jewel j : sel) s += j.size;
        return s;
    }

    private static double numScore(Input in, List<Jewel> sel) {
        Totals t = totals(in, sel);
        double s = 0;
        for (NumGoal g : in.goals) {
            double total = g.base() + t.nums.getOrDefault(g.stat(), 0.0);
            s += g.weight() * Math.min(1.0, total / g.target());
        }
        return s;
    }

    private static double niceScore(Input in, List<Jewel> sel) {
        Totals t = totals(in, sel);
        double s = 0;
        for (String f : in.niceFlags) if (t.hasFlag(f)) s += 1;
        return s;
    }

    /**
     * Drops any non-forced {@link Jewel.Kind#CRAFT} placeholder made redundant by jewels added during
     * step 3, provided required flags, numeric score, nice-to-have score, and capacity are preserved.
     */
    private static List<Jewel> pruneRedundantCrafts(Input in, List<Jewel> sel, List<String> missing) {
        Set<Jewel> forcedSet = new HashSet<>(in.forced);
        Set<String> coveredRequired = new LinkedHashSet<>(in.requiredFlags);
        coveredRequired.removeAll(missing);
        List<Jewel> result = new ArrayList<>(sel);
        int curUsed = 0;
        for (Jewel j : result) curUsed += j.size;
        double baseNum = numScore(in, result);
        double baseNice = niceScore(in, result);

        for (int i = result.size() - 1; i >= 0; i--) {
            Jewel cand = result.get(i);
            if (cand.kind != Jewel.Kind.CRAFT || forcedSet.contains(cand)) continue;
            int nextUsed = curUsed - cand.size;
            if (nextUsed > in.capacity) continue;
            List<Jewel> without = new ArrayList<>(result.size() - 1);
            for (int k = 0; k < result.size(); k++) if (k != i) without.add(result.get(k));
            Totals t = totals(in, without);
            boolean reqOk = true;
            for (String req : coveredRequired) {
                if (!t.hasFlag(req)) {
                    reqOk = false;
                    break;
                }
            }
            if (!reqOk) continue;
            double nextNum = numScore(in, without);
            double nextNice = niceScore(in, without);
            if (nextNum >= baseNum - 1e-9 && nextNice >= baseNice - 1e-9) {
                result = without;
                curUsed = nextUsed;
                baseNum = nextNum;
                baseNice = nextNice;
            }
        }
        return result;
    }

    private static void collectCrafts(Result r) {
        r.crafts.clear();
        for (Jewel j : r.selected) if (j.kind == Jewel.Kind.CRAFT) r.crafts.add(j);
    }

    private static boolean jewelSatisfies(Jewel j, String flag) {
        if (j.flags.contains(flag)) return true;
        if (CHEST_AFFINITIES.contains(flag) && j.flags.contains(StatIds.LOOTER_AFFINITY)) return true;
        return StatIds.LOOTER_AFFINITY.equals(flag) && j.flags.containsAll(CHEST_AFFINITIES);
    }

    private static int coveredBy(Jewel j, Set<String> haveFlags, Set<String> need) {
        Set<String> after = new HashSet<>(haveFlags);
        after.addAll(j.flags);
        return countCovered(after, need);
    }

    private static int countCovered(Set<String> after, Set<String> need) {
        boolean hasLooter = after.contains(StatIds.LOOTER_AFFINITY);
        boolean hasAllChests = after.containsAll(CHEST_AFFINITIES);
        int covered = 0;
        for (String f : need) {
            if (after.contains(f)
                    || (CHEST_AFFINITIES.contains(f) && hasLooter)
                    || (StatIds.LOOTER_AFFINITY.equals(f) && hasAllChests)) {
                covered++;
            }
        }
        return covered;
    }

    private enum OptionKind { SINGLE, BUNDLE, CRAFT }

    private record FlagOption(OptionKind kind, List<Jewel> jewels, int totalSize, int covered, double cost,
                              boolean feasible, int crafts, double secondary) {
        boolean beats(FlagOption other) {
            if (other == null) return true;
            if (this.feasible != other.feasible) return this.feasible;
            if (Math.abs(this.cost - other.cost) > TOLERANCE) return this.cost < other.cost;
            if (this.crafts != other.crafts) return this.crafts < other.crafts;
            if (this.covered != other.covered) return this.covered > other.covered;
            if (this.totalSize != other.totalSize) return this.totalSize < other.totalSize;
            if (this.kind != other.kind && (this.kind == OptionKind.SINGLE || other.kind == OptionKind.SINGLE)
                    && (this.kind == OptionKind.BUNDLE || other.kind == OptionKind.BUNDLE)) {
                return this.kind == OptionKind.SINGLE;
            }
            return this.secondary > other.secondary + TOLERANCE;
        }
    }

    /**
     * Covers every must-have flag not already provided by {@code locked}: comparing single stored jewels,
     * multi-jewel chest-affinity bundles (for Looter Affinity), and crafts on the same feasibility and
     * {@code size / covered} basis, else reporting the flag missing in {@code r}.
     * Returns an optional equivalent-or-smaller feasible alternative with strictly fewer crafts so the
     * caller can check whether it preserves all numeric and nice-to-have target scores.
     */
    private static List<Jewel> coverRequiredFlags(Input in, List<Jewel> locked, Result r) {
        int forcedCount = locked.size();
        Set<String> need = new LinkedHashSet<>(in.requiredFlags);
        Totals lockedTotals = totals(in, locked);
        need.removeIf(lockedTotals::hasFlag);
        while (!need.isEmpty()) {
            String flag = need.iterator().next();
            Totals currentTotals = totals(in, locked);
            Set<String> currentFlags = currentTotals.flags;
            int lockedUsed = 0;
            for (Jewel j : locked) lockedUsed += j.size;
            int remaining = in.capacity - lockedUsed;

            FlagOption chosen = null;

            for (Jewel j : in.pool) {
                if (locked.contains(j) || clashesUnique(locked, j) || !jewelSatisfies(j, flag)) continue;
                int covered = coveredBy(j, currentFlags, need);
                if (covered <= 0) continue;
                FlagOption opt = new FlagOption(OptionKind.SINGLE, List.of(j), j.size, covered,
                        (double) j.size / covered, j.size <= remaining, 0, secondaryContribution(j, in, currentTotals));
                if (opt.beats(chosen)) chosen = opt;
            }

            if (StatIds.LOOTER_AFFINITY.equals(flag)) {
                List<Jewel> chestBundle = findChestBundle(in, currentTotals, locked, currentFlags);
                if (chestBundle != null && !chestBundle.isEmpty()) {
                    int totalSize = 0;
                    int craftCount = 0;
                    Set<String> afterBundle = new HashSet<>(currentFlags);
                    for (Jewel bj : chestBundle) {
                        totalSize += bj.size;
                        if (bj.kind == Jewel.Kind.CRAFT) craftCount++;
                        afterBundle.addAll(bj.flags);
                    }
                    int covered = countCovered(afterBundle, need);
                    if (covered > 0) {
                        List<Jewel> withBundle = new ArrayList<>(locked.size() + chestBundle.size());
                        withBundle.addAll(locked);
                        withBundle.addAll(chestBundle);
                        double bundleSec = (numScore(in, withBundle) + niceScore(in, withBundle))
                                - (numScore(in, locked) + niceScore(in, locked));
                        FlagOption opt = new FlagOption(OptionKind.BUNDLE, chestBundle, totalSize, covered,
                                (double) totalSize / covered, totalSize <= remaining, craftCount, bundleSec);
                        if (opt.beats(chosen)) chosen = opt;
                    }
                }
            }

            Craft directCraft = in.crafts.get(flag);
            if (directCraft != null) {
                Jewel craftJewel = craftPlaceholder(flag, directCraft);
                int covered = Math.max(1, coveredBy(craftJewel, currentFlags, need));
                FlagOption opt = new FlagOption(OptionKind.CRAFT, List.of(craftJewel), directCraft.size(), covered,
                        (double) directCraft.size() / covered, directCraft.size() <= remaining, 1, 0.0);
                if (opt.beats(chosen)) chosen = opt;
            }

            if (CHEST_AFFINITIES.contains(flag)) {
                Craft looterCraft = in.crafts.get(StatIds.LOOTER_AFFINITY);
                if (looterCraft != null) {
                    Jewel craftJewel = craftPlaceholder(StatIds.LOOTER_AFFINITY, looterCraft);
                    int covered = Math.max(1, coveredBy(craftJewel, currentFlags, need));
                    FlagOption opt = new FlagOption(OptionKind.CRAFT, List.of(craftJewel), looterCraft.size(), covered,
                            (double) looterCraft.size() / covered, looterCraft.size() <= remaining, 1, 0.0);
                    if (opt.beats(chosen)) chosen = opt;
                }
            }

            if (chosen != null) {
                locked.addAll(chosen.jewels());
                Totals after = totals(in, locked);
                need.removeIf(after::hasFlag);
            } else {
                r.missing.add(flag);
                need.remove(flag);
            }
        }

        // Prune any jewel added above (craft or stored) that became redundant once later picks covered its flags.
        // Never prune in.forced (indices < forcedCount).
        Set<String> coveredRequired = new LinkedHashSet<>(in.requiredFlags);
        coveredRequired.removeAll(r.missing);
        for (int i = locked.size() - 1; i >= forcedCount; i--) {
            List<Jewel> without = new ArrayList<>(locked.size() - 1);
            for (int k = 0; k < locked.size(); k++) if (k != i) without.add(locked.get(k));
            Totals t = totals(in, without);
            boolean allCovered = true;
            for (String req : coveredRequired) {
                if (!t.hasFlag(req)) {
                    allCovered = false;
                    break;
                }
            }
            if (allCovered) locked.remove(i);
        }

        // If greedy covering exceeded capacity or left any required flag missing (e.g. unique conflict),
        // try a bounded exact search over all original required flags to find a feasible cover.
        // If that fails (e.g. one genuinely uncoverable flag), retry on flags that are independently
        // coverable so greedy unique conflicts and overshoots are still resolved.
        int totalUsed = 0;
        for (Jewel j : locked) totalUsed += j.size;
        if ((totalUsed > in.capacity || !r.missing.isEmpty()) && !in.requiredFlags.isEmpty()) {
            List<Jewel> feasible = solveRequiredFlagsBounded(in, locked, forcedCount, in.requiredFlags);
            if (feasible == null) {
                List<Jewel> forced = locked.subList(0, forcedCount);
                Set<String> coverable = coverableFlags(in, forced, totals(in, forced));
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
            if (feasible != null) {
                locked.clear();
                locked.addAll(feasible);
                Totals finalTotals = totals(in, locked);
                r.missing.clear();
                for (String req : in.requiredFlags) {
                    if (!finalTotals.hasFlag(req)) r.missing.add(req);
                }
            }
        }

        // If the cover fits capacity but added crafted placeholders, check whether a feasible cover
        // exists with strictly fewer crafts (preferring stored jewels over crafting). When numeric or
        // nice-to-have goals exist, search up to full capacity so a full-size stored combo jewel can
        // compete via optimizeAndPrune + shouldAdoptFewerCrafts; otherwise cap at finalUsed so smaller
        // flag crafts still beat larger flag-only stored jewels.
        int finalUsed = 0;
        int finalCrafts = 0;
        for (Jewel j : locked) {
            finalUsed += j.size;
            if (j.kind == Jewel.Kind.CRAFT) finalCrafts++;
        }
        int forcedCrafts = 0;
        for (int i = 0; i < forcedCount; i++) if (locked.get(i).kind == Jewel.Kind.CRAFT) forcedCrafts++;
        int addedCrafts = finalCrafts - forcedCrafts;
        if (finalUsed <= in.capacity && addedCrafts > 0 && !in.requiredFlags.isEmpty()) {
            Set<String> targetSet = new LinkedHashSet<>(in.requiredFlags);
            targetSet.removeAll(r.missing);
            if (!targetSet.isEmpty()) {
                boolean hasSecondaryGoals = !in.goals.isEmpty() || !in.niceFlags.isEmpty();
                int altMaxSize = hasSecondaryGoals ? in.capacity : Math.min(in.capacity, finalUsed);
                return solveRequiredFlagsBounded(in, locked, forcedCount, targetSet, altMaxSize, addedCrafts - 1);
            }
        }
        return null;
    }

    /** Required flags that have at least one eligible non-forced candidate (or craft), independent of greedy conflicts. */
    private static Set<String> coverableFlags(Input in, List<Jewel> forced, Totals forcedTotals) {
        Set<String> availableFlags = new HashSet<>(forcedTotals.flags);
        for (Jewel j : in.pool) {
            if (forced.contains(j) || clashesUnique(forced, j)) continue;
            availableFlags.addAll(j.flags);
        }
        availableFlags.addAll(in.crafts.keySet());
        boolean hasLooter = availableFlags.contains(StatIds.LOOTER_AFFINITY);
        boolean hasAllChests = availableFlags.containsAll(CHEST_AFFINITIES);
        Set<String> out = new LinkedHashSet<>();
        for (String req : in.requiredFlags) {
            if (availableFlags.contains(req)
                    || (CHEST_AFFINITIES.contains(req) && hasLooter)
                    || (StatIds.LOOTER_AFFINITY.equals(req) && hasAllChests)) {
                out.add(req);
            }
        }
        return out;
    }

    private static int countMissing(Input in, List<Jewel> sel) {
        Totals t = totals(in, sel);
        int miss = 0;
        for (String req : in.requiredFlags) if (!t.hasFlag(req)) miss++;
        return miss;
    }

    private record FlagCand(Jewel jewel, int mask, int size, int isCraft, double secondary) {}

    /**
     * Compact signature of the unsatisfied secondary goal numeric stats and nice-to-have flags
     * a jewel touches, so bounded flag dedup preserves complementary secondary profiles.
     */
    private static String secondaryProfile(Jewel j, Input in, Totals baseTotals) {
        StringBuilder sb = new StringBuilder(32);
        for (NumGoal g : in.goals) {
            if (g.target() <= 0) continue;
            Double v = j.nums.get(g.stat());
            if (v == null || v <= 0) continue;
            double fromBase = baseTotals.nums.getOrDefault(g.stat(), 0.0);
            if (g.base() + fromBase >= g.target() - TOLERANCE) continue;
            if (g.jewelCap() > 0 && fromBase >= g.jewelCap() - TOLERANCE) continue;
            sb.append('N').append(g.stat()).append(',');
        }
        for (String f : in.niceFlags) {
            if (!baseTotals.hasFlag(f) && jewelSatisfies(j, f)) sb.append('F').append(f).append(',');
        }
        return sb.toString();
    }

    /**
     * Marginal weighted numeric goal progress (capped by remaining target headroom and {@code jewelCap})
     * plus nice-to-have flag coverage not already satisfied by {@code baseTotals}.
     */
    private static double secondaryContribution(Jewel j, Input in, Totals baseTotals) {
        double s = 0;
        for (NumGoal g : in.goals) {
            if (g.target() <= 0) continue;
            Double v = j.nums.get(g.stat());
            if (v == null || v <= 0) continue;
            double fromBase = baseTotals.nums.getOrDefault(g.stat(), 0.0);
            double headroom = Math.max(0.0, g.target() - (g.base() + fromBase));
            if (headroom <= 0) continue;
            double add = v;
            if (g.jewelCap() > 0) add = Math.min(add, Math.max(0.0, g.jewelCap() - fromBase));
            add = Math.min(add, headroom);
            if (add > 0) s += g.weight() * (add / g.target());
        }
        for (String f : in.niceFlags) {
            if (!baseTotals.hasFlag(f) && jewelSatisfies(j, f)) s += 1.0;
        }
        return s;
    }

    private static final class FlagSearchState {
        final Input in;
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

        FlagSearchState(Input in, List<Jewel> forced, List<FlagCand> cands, int reqMask, int looterBit, int chestMask,
                        int capacity, int maxCrafts, int maxNodes) {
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
     * Bounded branch-and-bound set cover over uncovered required flags, preserving forced jewels
     * and unique constraints and handling bidirectional Looter / chest-affinity equivalence.
     * Returns a full replacement list for {@code locked} if a cover within {@code in.capacity} is found, else null.
     */
    private static List<Jewel> solveRequiredFlagsBounded(Input in, List<Jewel> locked, int forcedCount, Set<String> coveredRequired) {
        return solveRequiredFlagsBounded(in, locked, forcedCount, coveredRequired, in.capacity, Integer.MAX_VALUE);
    }

    private static List<Jewel> solveRequiredFlagsBounded(Input in, List<Jewel> locked, int forcedCount,
                                                         Set<String> coveredRequired, int maxSize, int maxCrafts) {
        List<Jewel> forced = new ArrayList<>(locked.subList(0, forcedCount));
        Totals forcedTotals = totals(in, forced);
        int forcedUsed = 0;
        for (Jewel j : forced) forcedUsed += j.size;

        Set<String> uncovered = new LinkedHashSet<>(coveredRequired);
        uncovered.removeIf(forcedTotals::hasFlag);
        if (uncovered.isEmpty()) return forcedUsed <= maxSize ? forced : null;

        Map<String, Integer> bitOf = new HashMap<>();
        int nextBit = 0;
        int reqMask = 0;
        for (String f : uncovered) {
            int b = bitOf.computeIfAbsent(f, k -> -1);
            if (b < 0) {
                if (nextBit >= 30) return null;
                b = nextBit++;
                bitOf.put(f, b);
            }
            reqMask |= 1 << b;
        }
        int looterBit = bitOf.getOrDefault(StatIds.LOOTER_AFFINITY, -1);
        int chestMask = 0;
        if (looterBit >= 0) {
            for (String cf : CHEST_LIST) {
                if (forcedTotals.flags.contains(cf)) continue;
                int b = bitOf.getOrDefault(cf, -1);
                if (b < 0) {
                    if (nextBit >= 30) return null;
                    b = nextBit++;
                    bitOf.put(cf, b);
                }
                chestMask |= 1 << b;
            }
        } else {
            for (String cf : CHEST_LIST) {
                Integer b = bitOf.get(cf);
                if (b != null) chestMask |= 1 << b;
            }
        }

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

    private static FlagSearchState runFlagSearch(Input in, List<Jewel> forced, Totals forcedTotals,
                                                 Map<String, Integer> bitOf, int looterBit, int chestMask,
                                                 int reqMask, int forcedUsed, int maxSize, int maxCrafts,
                                                 boolean includeSecondaryProfile) {
        List<FlagCand> raw = new ArrayList<>();
        Map<String, FlagCand> bestNonNeg = new HashMap<>();
        for (Jewel j : in.pool) {
            if (forced.contains(j) || clashesUnique(forced, j)) continue;
            int mask = flagCandMask(j, bitOf, looterBit, chestMask);
            if (mask == 0) continue;
            FlagCand fc = new FlagCand(j, mask, j.size, 0, secondaryContribution(j, in, forcedTotals));
            if (j.size < 0) {
                raw.add(fc);
            } else {
                String dk = mask + "|0|" + (j.uniqueKey == null ? "" : j.uniqueKey);
                if (includeSecondaryProfile) dk += "|" + secondaryProfile(j, in, forcedTotals);
                FlagCand prev = bestNonNeg.get(dk);
                if (prev == null || fc.size < prev.size
                        || (fc.size == prev.size && fc.secondary > prev.secondary + TOLERANCE)) {
                    bestNonNeg.put(dk, fc);
                }
            }
        }
        for (Map.Entry<String, Craft> e : in.crafts.entrySet()) {
            Jewel cj = craftPlaceholder(e.getKey(), e.getValue());
            int mask = flagCandMask(cj, bitOf, looterBit, chestMask);
            if (mask == 0) continue;
            FlagCand fc = new FlagCand(cj, mask, cj.size, 1, secondaryContribution(cj, in, forcedTotals));
            if (cj.size < 0) {
                raw.add(fc);
            } else {
                String dk = mask + "|1|";
                if (includeSecondaryProfile) dk += secondaryProfile(cj, in, forcedTotals);
                FlagCand prev = bestNonNeg.get(dk);
                if (prev == null || fc.size < prev.size
                        || (fc.size == prev.size && fc.secondary > prev.secondary + TOLERANCE)) {
                    bestNonNeg.put(dk, fc);
                }
            }
        }
        raw.addAll(bestNonNeg.values());
        raw.sort((a, b) -> {
            int ac = Math.max(1, Integer.bitCount(a.mask & reqMask));
            int bc = Math.max(1, Integer.bitCount(b.mask & reqMask));
            int cmp = Double.compare((double) a.size / ac, (double) b.size / bc);
            if (cmp != 0) return cmp;
            cmp = Integer.compare(a.size, b.size);
            if (cmp != 0) return cmp;
            cmp = Integer.compare(a.isCraft, b.isCraft);
            if (cmp != 0) return cmp;
            return Double.compare(b.secondary, a.secondary);
        });

        int minNegSum = 0;
        for (FlagCand fc : raw) if (fc.size < 0) minNegSum += fc.size;
        if (forcedUsed + minNegSum > maxSize) return null;

        FlagSearchState st = new FlagSearchState(
                in, forced, raw, reqMask, looterBit, chestMask, maxSize, maxCrafts, MAX_REQUIRED_FLAG_NODES);
        searchRequiredFlags(st, 0, forcedUsed, 0, minNegSum);
        return st;
    }

    private static int flagCandMask(Jewel j, Map<String, Integer> bitOf, int looterBit, int chestMask) {
        int mask = 0;
        boolean hasLooter = j.flags.contains(StatIds.LOOTER_AFFINITY);
        if (hasLooter) {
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
            if (usedSize <= st.capacity && crafts <= st.maxCrafts
                    && (st.bestJewels == null || usedSize < st.bestSize
                    || (usedSize == st.bestSize && crafts <= st.bestCrafts))) {
                List<Jewel> combined = new ArrayList<>(st.forced.size() + st.cur.size());
                combined.addAll(st.forced);
                combined.addAll(st.cur);
                double secondary = numScore(st.in, combined) + niceScore(st.in, combined);
                boolean better = st.bestJewels == null
                        || usedSize < st.bestSize
                        || (usedSize == st.bestSize && crafts < st.bestCrafts)
                        || (usedSize == st.bestSize && crafts == st.bestCrafts && secondary > st.bestSecondary + TOLERANCE)
                        || (usedSize == st.bestSize && crafts == st.bestCrafts
                        && Math.abs(secondary - st.bestSecondary) <= TOLERANCE && st.cur.size() < st.bestJewels.size());
                if (better) {
                    st.bestSize = usedSize;
                    st.bestCrafts = crafts;
                    st.bestSecondary = secondary;
                    st.bestJewels = new ArrayList<>(st.cur);
                }
            }
            return;
        }
        int lb = usedSize + remNegSum;
        if (lb > st.capacity || crafts > st.maxCrafts) return;
        if (st.bestJewels != null && (lb > st.bestSize || (lb == st.bestSize && crafts > st.bestCrafts))) return;

        // Branch on an uncovered required bit (if Looter is missing, pick an uncovered chest bit so bundles are explored).
        int branchMask = missing;
        if (st.looterBit >= 0 && (missing & (1 << st.looterBit)) != 0) {
            int missingChests = st.chestMask & ~eff;
            if (missingChests != 0) branchMask = missingChests;
        }

        // MRV: pick the bit with fewest remaining eligible candidates.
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
            if (cnt == 0) return;
            if (cnt < bestCount) {
                bestCount = cnt;
                bestBit = bit;
            }
        }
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

    /** Upper bound on nondominated secondary profiles retained per bitmask in {@code findChestBundle}. */
    private static final int MAX_BUNDLE_STATES_PER_MASK = 16;

    private record BundleState(int size, int crafts, double secondary, List<Jewel> jewels) {
        boolean beats(BundleState other) {
            if (other == null) return true;
            if (this.size != other.size) return this.size < other.size;
            if (this.crafts != other.crafts) return this.crafts < other.crafts;
            if (Math.abs(this.secondary - other.secondary) > TOLERANCE) return this.secondary > other.secondary;
            return this.jewels.size() < other.jewels.size();
        }
    }

    /** Exact cumulative numeric and nice-to-have score of {@code baseTotals} plus {@code bundle}. */
    private static double bundleSecondary(Input in, Totals baseTotals, List<Jewel> bundle) {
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
        for (NumGoal g : in.goals) {
            if (g.target() <= 0) continue;
            double v = nums.getOrDefault(g.stat(), 0.0);
            if (g.jewelCap() > 0) v = Math.min(g.jewelCap(), v);
            s += g.weight() * Math.min(1.0, (g.base() + v) / g.target());
        }
        boolean hasLooter = flags.contains(StatIds.LOOTER_AFFINITY);
        boolean hasAllChests = flags.containsAll(CHEST_AFFINITIES);
        for (String f : in.niceFlags) {
            if (flags.contains(f)
                    || (CHEST_AFFINITIES.contains(f) && hasLooter)
                    || (StatIds.LOOTER_AFFINITY.equals(f) && hasAllChests)) {
                s += 1.0;
            }
        }
        return s;
    }

    /**
     * Compact signature of unsatisfied secondary goals and nice-to-have flags touched by {@code bundle},
     * so {@code findChestBundle} retains complementary profiles at equal {@code (size, crafts)}.
     */
    private static String bundleSecondaryProfile(Input in, Totals baseTotals, List<Jewel> bundle) {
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
        for (NumGoal g : in.goals) {
            if (StatIds.HAMMER_SIZE.equals(g.stat()) && !in.hammer) continue;
            if (g.target() <= 0 || !touchedNums.contains(g.stat())) continue;
            double fromBase = baseTotals.nums.getOrDefault(g.stat(), 0.0);
            if (g.base() + fromBase >= g.target() - TOLERANCE) continue;
            if (g.jewelCap() > 0 && fromBase >= g.jewelCap() - TOLERANCE) continue;
            sb.append('N').append(g.stat()).append(',');
        }
        boolean hasLooter = touchedFlags.contains(StatIds.LOOTER_AFFINITY);
        boolean hasAllChests = touchedFlags.containsAll(CHEST_AFFINITIES);
        for (String f : in.niceFlags) {
            if (baseTotals.hasFlag(f)) continue;
            if (touchedFlags.contains(f)
                    || (CHEST_AFFINITIES.contains(f) && hasLooter)
                    || (StatIds.LOOTER_AFFINITY.equals(f) && hasAllChests)) {
                sb.append('F').append(f).append(',');
            }
        }
        if (!uniques.isEmpty()) {
            uniques.sort(String::compareTo);
            sb.append("|U");
            for (String u : uniques) sb.append(u).append(',');
        }
        return sb.toString();
    }

    /**
     * 4-bit bitmask DP finding a minimum-total-size, minimum-craft set of distinct stored jewels
     * and/or individual chest-affinity crafts covering all missing chest affinities. Retains distinct
     * secondary-stat and unique-key profiles (capped at {@link #MAX_BUNDLE_STATES_PER_MASK} per mask)
     * at equal {@code (size, crafts)} to reduce pool-order sensitivity during tie-breaking.
     */
    private static List<Jewel> findChestBundle(Input in, Totals baseTotals, List<Jewel> locked, Set<String> currentFlags) {
        int needMask = 0;
        for (int b = 0; b < CHEST_LIST.size(); b++) {
            if (!currentFlags.contains(CHEST_LIST.get(b))) needMask |= 1 << b;
        }
        if (needMask == 0) return List.of();
        int states = 1 << CHEST_LIST.size();
        int[] dpSize = new int[states];
        int[] dpCrafts = new int[states];
        Arrays.fill(dpSize, Integer.MAX_VALUE);
        Arrays.fill(dpCrafts, Integer.MAX_VALUE);
        @SuppressWarnings("unchecked")
        Map<String, BundleState>[] dpStates = new Map[states];
        for (int s = 0; s < states; s++) dpStates[s] = new LinkedHashMap<>();
        dpSize[0] = 0;
        dpCrafts[0] = 0;
        dpStates[0].put("", new BundleState(0, 0, bundleSecondary(in, baseTotals, List.of()), List.of()));

        List<Jewel> options = new ArrayList<>(in.pool.size() + CHEST_LIST.size());
        for (Jewel j : in.pool) {
            if (!locked.contains(j) && !clashesUnique(locked, j)) options.add(j);
        }
        for (int b = 0; b < CHEST_LIST.size(); b++) {
            if ((needMask & (1 << b)) == 0) continue;
            String cf = CHEST_LIST.get(b);
            Craft c = in.crafts.get(cf);
            if (c != null) options.add(craftPlaceholder(cf, c));
        }

        for (Jewel j : options) {
            int mask = 0;
            for (int b = 0; b < CHEST_LIST.size(); b++) {
                if ((needMask & (1 << b)) != 0 && j.flags.contains(CHEST_LIST.get(b))) mask |= 1 << b;
            }
            if (mask == 0) continue;
            int isCraft = j.kind == Jewel.Kind.CRAFT ? 1 : 0;
            for (int cur = states - 1; cur >= 0; cur--) {
                if (dpSize[cur] == Integer.MAX_VALUE) continue;
                int next = cur | mask;
                if (next == cur) continue;
                int candSize = dpSize[cur] + j.size;
                int candCrafts = dpCrafts[cur] + isCraft;
                if (candSize > dpSize[next] || (candSize == dpSize[next] && candCrafts > dpCrafts[next])) continue;
                boolean resetNext = candSize < dpSize[next] || candCrafts < dpCrafts[next];
                for (BundleState prev : dpStates[cur].values()) {
                    if (j.uniqueKey != null) {
                        boolean clash = false;
                        for (Jewel ex : prev.jewels) {
                            if (j.uniqueKey.equals(ex.uniqueKey)) {
                                clash = true;
                                break;
                            }
                        }
                        if (clash) continue;
                    }
                    List<Jewel> list = new ArrayList<>(prev.jewels.size() + 1);
                    list.addAll(prev.jewels);
                    list.add(j);
                    double candSec = bundleSecondary(in, baseTotals, list);
                    BundleState cand = new BundleState(candSize, candCrafts, candSec, list);
                    if (resetNext) {
                        dpSize[next] = candSize;
                        dpCrafts[next] = candCrafts;
                        dpStates[next].clear();
                        dpStates[next].put(bundleSecondaryProfile(in, baseTotals, list), cand);
                        resetNext = false;
                    } else {
                        String profile = bundleSecondaryProfile(in, baseTotals, list);
                        Map<String, BundleState> bucket = dpStates[next];
                        BundleState existing = bucket.get(profile);
                        if (existing != null) {
                            if (cand.beats(existing)) bucket.put(profile, cand);
                        } else if (bucket.size() < MAX_BUNDLE_STATES_PER_MASK) {
                            bucket.put(profile, cand);
                        } else {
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
                    }
                }
            }
        }
        BundleState best = null;
        for (BundleState bs : dpStates[needMask].values()) {
            if (bs.beats(best)) best = bs;
        }
        return best == null ? null : best.jewels;
    }

    private static Jewel craftPlaceholder(String flag, Craft craft) {
        Jewel c = new Jewel();
        c.id = "craft:" + flag;
        c.kind = Jewel.Kind.CRAFT;
        c.name = Stats.name(flag) + " Jewel";
        c.size = craft.size();
        c.flags.add(flag);
        c.craftCost = craft.cost();
        return c;
    }

    /**
     * Pool jewels worth scoring (plus optional fixed-value craft candidates): not locked,
     * not a duplicate of a locked unique, and touching a goal or nice flag.
     */
    private static List<Jewel> candidates(Input in, List<Jewel> locked) {
        Set<String> lockedUniques = new HashSet<>();
        for (Jewel j : locked) if (j.uniqueKey != null) lockedUniques.add(j.uniqueKey);
        List<Jewel> candidates = new ArrayList<>();
        int extraPoolCap = 0;
        for (Jewel j : in.pool) {
            if (locked.contains(j)) continue;
            if (j.uniqueKey != null && lockedUniques.contains(j.uniqueKey)) continue;
            if (!contributes(in, j)) continue;
            candidates.add(j);
            if (j.size < 0) extraPoolCap += -j.size;
        }
        if (in.craftStatJewels) {
            Totals lockedTotals = totals(in, locked);
            int lockedUsed = locked.stream().mapToInt(j -> j.size).sum();
            int availCap = Math.max(0, in.capacity - lockedUsed) + extraPoolCap;
            for (NumGoal g : in.goals) {
                Craft c = in.numCrafts.get(g.stat());
                if (c == null || c.value() == null || c.value() <= 0) continue;
                double lockedStat = lockedTotals.nums.getOrDefault(g.stat(), 0.0);
                double needAmt = Math.max(0, g.target() - g.base() - lockedStat);
                if (g.jewelCap() > 0) needAmt = Math.min(needAmt, Math.max(0, g.jewelCap() - lockedStat));
                if (needAmt <= 1e-9) continue;
                int maxCopies = (int) Math.ceil(needAmt / c.value() - 1e-9);
                if (c.size() > 0) maxCopies = Math.min(maxCopies, availCap / c.size());
                maxCopies = Math.min(maxCopies, MAX_CRAFT_COPIES);
                for (int i = 0; i < maxCopies; i++) {
                    Jewel cj = new Jewel();
                    cj.id = "craft:" + g.stat() + "#" + i;
                    cj.kind = Jewel.Kind.CRAFT;
                    cj.name = Stats.name(g.stat()) + " Jewel";
                    cj.size = c.size();
                    cj.nums.put(g.stat(), c.value());
                    cj.craftCost = c.cost();
                    candidates.add(cj);
                }
            }
            for (String f : in.niceFlags) {
                if (lockedTotals.hasFlag(f)) continue;
                Craft c = in.crafts.get(f);
                if (c != null) candidates.add(craftPlaceholder(f, c));
            }
        }
        return candidates;
    }

    private record Cand(Jewel jewel, String key) {}

    private static String candidateKey(Jewel j) {
        if (j.kind == Jewel.Kind.CRAFT) {
            String ck = craftKey(j);
            return ck != null ? "C|" + ck : "C|" + storedKey(j);
        }
        return "S|" + storedKey(j);
    }

    private static String storedKey(Jewel j) {
        StringBuilder sb = new StringBuilder(64);
        sb.append(j.size).append('|');
        if (j.uniqueKey != null) sb.append(j.uniqueKey);
        sb.append('|');
        if (!j.nums.isEmpty()) {
            if (j.nums.size() == 1) {
                Map.Entry<String, Double> e = j.nums.entrySet().iterator().next();
                sb.append(e.getKey()).append('=').append(e.getValue() == 0.0 ? 0.0 : e.getValue());
            } else {
                List<Map.Entry<String, Double>> entries = new ArrayList<>(j.nums.entrySet());
                entries.sort(Map.Entry.comparingByKey());
                for (int i = 0; i < entries.size(); i++) {
                    if (i > 0) sb.append(',');
                    Map.Entry<String, Double> e = entries.get(i);
                    sb.append(e.getKey()).append('=').append(e.getValue() == 0.0 ? 0.0 : e.getValue());
                }
            }
        }
        sb.append('|');
        if (!j.flags.isEmpty()) {
            if (j.flags.size() == 1) {
                sb.append(j.flags.iterator().next());
            } else {
                List<String> flags = new ArrayList<>(j.flags);
                flags.sort(String::compareTo);
                for (int i = 0; i < flags.size(); i++) {
                    if (i > 0) sb.append(',');
                    sb.append(flags.get(i));
                }
            }
        }
        return sb.toString();
    }

    private static String craftKey(Jewel j) {
        if (j.kind != Jewel.Kind.CRAFT || j.id == null) return null;
        int hash = j.id.indexOf('#');
        return hash < 0 ? j.id : j.id.substring(0, hash);
    }

    private static boolean contributes(Input in, Jewel j) {
        for (NumGoal g : in.goals) if (j.nums.containsKey(g.stat())) return true;
        for (String f : in.niceFlags) if (jewelSatisfies(j, f)) return true;
        return false;
    }

    /** Score, with tiny preferences for using less capacity and preferring stored jewels over crafting. */
    private static double objective(Input in, List<Jewel> sel) {
        int used = 0;
        int crafts = 0;
        for (Jewel j : sel) {
            used += j.size;
            if (j.kind == Jewel.Kind.CRAFT) crafts++;
        }
        return score(in, sel) - CAPACITY_TIEBREAK * used / Math.max(1, in.capacity) - CRAFT_PENALTY * crafts;
    }

    /** A working selection: its jewels, their total size and its objective value. */
    private static final class Selection {
        List<Jewel> jewels;
        Set<Jewel> jewelSet;
        int used;
        double objective;

        void set(List<Jewel> jewels, int used, double objective) {
            this.jewels = jewels;
            this.jewelSet = new HashSet<>(jewels);
            this.used = used;
            this.objective = objective;
        }
    }

    /** Whether {@code j} still fits in the capacity (given {@code used}) and does not repeat a unique already in {@code sel}. */
    private static boolean fits(Input in, List<Jewel> sel, int used, Jewel j) {
        return used + j.size <= in.capacity && !clashesUnique(sel, j);
    }

    private static List<Jewel> optimize(Input in, List<Jewel> locked, List<Cand> candidates, int order) {
        Selection st = new Selection();
        List<Jewel> start = new ArrayList<>(locked);
        st.set(start, locked.stream().mapToInt(j -> j.size).sum(), objective(in, start));
        Set<Jewel> lockedSet = new HashSet<>(locked);

        greedy(in, st, candidates, order);

        // Local search: drop useless jewels, swap one for one, then fill gaps.
        for (int pass = 0; pass < LOCAL_SEARCH_PASSES; pass++) {
            boolean improved = removeOrSwap(in, st, lockedSet, candidates);
            if (!improved) improved = fillGaps(in, st, candidates);
            if (!improved) break;
        }
        return st.jewels;
    }

    /** Greedy: order 0 = best gain per size, 1 = best absolute gain, 2 = gain per size favouring bigger jewels. */
    private static void greedy(Input in, Selection st, List<Cand> candidates, int order) {
        List<Jewel> sel = st.jewels;
        Set<Jewel> selSet = st.jewelSet;
        while (true) {
            Jewel pick = null;
            double pickKey = TOLERANCE;
            Set<String> seenKeys = new HashSet<>();
            for (Cand c : candidates) {
                Jewel j = c.jewel();
                if (selSet.contains(j) || !fits(in, sel, st.used, j)) continue;
                if (!seenKeys.add(c.key())) continue;
                sel.add(j);
                double d = objective(in, sel) - st.objective;
                sel.remove(sel.size() - 1);
                if (d <= TOLERANCE) continue;
                double key;
                if (j.size <= 0) {
                    key = order == 1 ? d : d * 1e6 * (1 - j.size);
                } else {
                    key = switch (order) {
                        case 1 -> d;
                        case 2 -> d / Math.sqrt(j.size);
                        default -> d / j.size;
                    };
                }
                if (key > pickKey) {
                    pickKey = key;
                    pick = j;
                }
            }
            if (pick == null) break;
            sel.add(pick);
            selSet.add(pick);
            st.used += pick.size;
            st.objective = objective(in, sel);
        }
    }

    /** Applies the first improving removal or one-for-one swap of an unlocked jewel; false if there is none. */
    private static boolean removeOrSwap(Input in, Selection st, Set<Jewel> lockedSet, List<Cand> candidates) {
        Set<String> seenOutKeys = new HashSet<>();
        for (int i = 0; i < st.jewels.size(); i++) {
            Jewel out = st.jewels.get(i);
            if (lockedSet.contains(out)) continue;
            if (!seenOutKeys.add(candidateKey(out))) continue;
            List<Jewel> without = new ArrayList<>(st.jewels);
            without.remove(i);
            int usedWithout = st.used - out.size;
            if (usedWithout <= in.capacity) {
                double ow = objective(in, without);
                if (ow > st.objective + TOLERANCE) {
                    st.set(without, usedWithout, ow);
                    return true;
                }
            }
            Set<String> seenKeys = new HashSet<>();
            for (Cand c : candidates) {
                Jewel j = c.jewel();
                if (st.jewelSet.contains(j) || !fits(in, without, usedWithout, j)) continue;
                if (!seenKeys.add(c.key())) continue;
                without.add(j);
                double v = objective(in, without);
                if (v > st.objective + TOLERANCE) {
                    st.set(without, usedWithout + j.size, v);
                    return true;
                }
                without.remove(without.size() - 1);
            }
        }
        return false;
    }

    /** Adds every candidate that still fits and improves the objective; true if any was added. */
    private static boolean fillGaps(Input in, Selection st, List<Cand> candidates) {
        boolean improved = false;
        Set<String> rejectedKeys = new HashSet<>();
        for (Cand c : candidates) {
            Jewel j = c.jewel();
            if (st.jewelSet.contains(j) || !fits(in, st.jewels, st.used, j)) continue;
            if (rejectedKeys.contains(c.key())) continue;
            st.jewels.add(j);
            double v = objective(in, st.jewels);
            if (v > st.objective + TOLERANCE) {
                st.jewelSet.add(j);
                st.used += j.size;
                st.objective = v;
                improved = true;
            } else {
                st.jewels.remove(st.jewels.size() - 1);
                rejectedKeys.add(c.key());
            }
        }
        return improved;
    }

    private static boolean clashesUnique(List<Jewel> sel, Jewel j) {
        if (j.uniqueKey == null) return false;
        for (Jewel s : sel) if (j.uniqueKey.equals(s.uniqueKey)) return true;
        return false;
    }

    private Solver() {}
}
