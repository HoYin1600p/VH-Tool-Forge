package dev.hoyin1600p.vhtoolforge.solve;

import dev.hoyin1600p.vhtoolforge.model.Craft;
import dev.hoyin1600p.vhtoolforge.model.Jewel;
import dev.hoyin1600p.vhtoolforge.stat.StatIds;
import dev.hoyin1600p.vhtoolforge.stat.Stats;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Picks jewels for one tool.
 * <ol>
 *   <li>Ticked unique jewels go in first.</li>
 *   <li>Every must-have yes/no stat is covered next (see {@link FlagCoverSolver}): from storage when
 *       that costs no more space than crafting it, otherwise a craft placeholder reserves the recipe's size.</li>
 *   <li>Remaining capacity goes to the number targets (and nice-to-have flags) by weighted score:
 *       greedy by gain per size, then swap/removal local search, from a few starting orders.</li>
 * </ol>
 * Pure Java so it can be unit-tested without Minecraft.
 */
public final class Solver {
    /** Smallest score gain that counts as an improvement. */
    static final double TOLERANCE = 1e-12;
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
    /** The four individual chest affinities covered by Looter Affinity. */
    static final List<String> CHEST_LIST = List.of(
            StatIds.WOODEN_AFFINITY, StatIds.ORNATE_AFFINITY, StatIds.GILDED_AFFINITY, StatIds.LIVING_AFFINITY);
    static final Set<String> CHEST_AFFINITIES = Set.copyOf(CHEST_LIST);

    /**
     * A number target: the wanted total, the tool's base value, the priority weight,
     * and an optional cap on what jewels may add.
     */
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
            if (g.jewelCap() > 0 && t.nums.containsKey(g.stat())) {
                t.nums.put(g.stat(), Math.min(g.jewelCap(), t.nums.get(g.stat())));
            }
        }
        return t;
    }

    static double score(Input in, List<Jewel> sel) {
        return numScore(in, sel) + niceScore(in, sel);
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
        List<Jewel> fewerCrafts = FlagCoverSolver.coverRequiredFlags(in, locked, r);
        int lockedUsed = totalSize(locked);
        if (lockedUsed > in.capacity) {
            return finish(in, r, locked, lockedUsed, true);
        }
        if (in.goals.isEmpty() && in.niceFlags.isEmpty()) {
            List<Jewel> chosen = fewerCrafts != null ? fewerCrafts : locked;
            return finish(in, r, chosen, totalSize(chosen), false);
        }

        // 3: score the rest, from a few greedy starting orders, then drop redundant crafts and refill.
        List<Jewel> best = optimizeAndPrune(in, locked, r.missing);
        if (fewerCrafts != null) {
            List<Jewel> alt = optimizeAndPrune(in, fewerCrafts, r.missing);
            if (shouldAdoptFewerCrafts(in, best, alt)) best = alt;
        }
        return finish(in, r, best, totalSize(best), false);
    }

    private static Result finish(Input in, Result r, List<Jewel> selected, int used, boolean over) {
        r.selected = selected;
        r.used = used;
        r.over = over;
        r.score = score(in, selected);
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
        int origCrafts = countCrafts(orig);
        int altCrafts = countCrafts(alt);
        if (altCrafts != origCrafts) return altCrafts < origCrafts && totalSize(alt) <= totalSize(orig);
        return totalSize(alt) < totalSize(orig);
    }

    private static int countCrafts(List<Jewel> sel) {
        int c = 0;
        for (Jewel j : sel) if (j.kind == Jewel.Kind.CRAFT) c++;
        return c;
    }

    static int totalSize(List<Jewel> sel) {
        int s = 0;
        for (Jewel j : sel) s += j.size;
        return s;
    }

    static double numScore(Input in, List<Jewel> sel) {
        Totals t = totals(in, sel);
        double s = 0;
        for (NumGoal g : in.goals) {
            double total = g.base() + t.nums.getOrDefault(g.stat(), 0.0);
            s += g.weight() * Math.min(1.0, total / g.target());
        }
        return s;
    }

    static double niceScore(Input in, List<Jewel> sel) {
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
        int curUsed = totalSize(result);
        double baseNum = numScore(in, result);
        double baseNice = niceScore(in, result);

        for (int i = result.size() - 1; i >= 0; i--) {
            Jewel cand = result.get(i);
            if (cand.kind != Jewel.Kind.CRAFT || forcedSet.contains(cand)) continue;
            int nextUsed = curUsed - cand.size;
            if (nextUsed > in.capacity) continue;
            List<Jewel> without = new ArrayList<>(result.size() - 1);
            for (int k = 0; k < result.size(); k++) if (k != i) without.add(result.get(k));
            if (!coversAll(totals(in, without), coveredRequired)) continue;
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

    private static boolean coversAll(Totals t, Set<String> required) {
        for (String req : required) if (!t.hasFlag(req)) return false;
        return true;
    }

    private static void collectCrafts(Result r) {
        r.crafts.clear();
        for (Jewel j : r.selected) if (j.kind == Jewel.Kind.CRAFT) r.crafts.add(j);
    }

    static boolean jewelSatisfies(Jewel j, String flag) {
        if (j.flags.contains(flag)) return true;
        if (CHEST_AFFINITIES.contains(flag) && j.flags.contains(StatIds.LOOTER_AFFINITY)) return true;
        return StatIds.LOOTER_AFFINITY.equals(flag) && j.flags.containsAll(CHEST_AFFINITIES);
    }

    static int coveredBy(Jewel j, Set<String> haveFlags, Set<String> need) {
        Set<String> after = new HashSet<>(haveFlags);
        after.addAll(j.flags);
        return countCovered(after, need);
    }

    static int countCovered(Set<String> after, Set<String> need) {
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

    static Jewel craftPlaceholder(String flag, Craft craft) {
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
        if (in.craftStatJewels) addCraftCandidates(in, locked, extraPoolCap, candidates);
        return candidates;
    }

    private static void addCraftCandidates(Input in, List<Jewel> locked, int extraPoolCap, List<Jewel> candidates) {
        Totals lockedTotals = totals(in, locked);
        int availCap = Math.max(0, in.capacity - totalSize(locked)) + extraPoolCap;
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
        appendNumsKey(sb, j.nums);
        sb.append('|');
        appendFlagsKey(sb, j.flags);
        return sb.toString();
    }

    private static void appendNumsKey(StringBuilder sb, Map<String, Double> nums) {
        if (nums.isEmpty()) return;
        if (nums.size() == 1) {
            Map.Entry<String, Double> e = nums.entrySet().iterator().next();
            sb.append(e.getKey()).append('=').append(e.getValue() == 0.0 ? 0.0 : e.getValue());
            return;
        }
        List<Map.Entry<String, Double>> entries = new ArrayList<>(nums.entrySet());
        entries.sort(Map.Entry.comparingByKey());
        for (int i = 0; i < entries.size(); i++) {
            if (i > 0) sb.append(',');
            Map.Entry<String, Double> e = entries.get(i);
            sb.append(e.getKey()).append('=').append(e.getValue() == 0.0 ? 0.0 : e.getValue());
        }
    }

    private static void appendFlagsKey(StringBuilder sb, Set<String> flagSet) {
        if (flagSet.isEmpty()) return;
        if (flagSet.size() == 1) {
            sb.append(flagSet.iterator().next());
            return;
        }
        List<String> flags = new ArrayList<>(flagSet);
        flags.sort(String::compareTo);
        for (int i = 0; i < flags.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(flags.get(i));
        }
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
        int used = totalSize(sel);
        int crafts = countCrafts(sel);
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

    private static boolean fits(Input in, List<Jewel> sel, int used, Jewel j) {
        return used + j.size <= in.capacity && !clashesUnique(sel, j);
    }

    private static List<Jewel> optimize(Input in, List<Jewel> locked, List<Cand> candidates, int order) {
        Selection st = new Selection();
        List<Jewel> start = new ArrayList<>(locked);
        st.set(start, totalSize(locked), objective(in, start));
        Set<Jewel> lockedSet = new HashSet<>(locked);

        greedy(in, st, candidates, order);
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
                if (selSet.contains(j) || !fits(in, sel, st.used, j) || !seenKeys.add(c.key())) continue;
                sel.add(j);
                double d = objective(in, sel) - st.objective;
                sel.remove(sel.size() - 1);
                if (d <= TOLERANCE) continue;
                double key = greedyKey(d, j.size, order);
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

    private static double greedyKey(double delta, int size, int order) {
        if (size <= 0) return order == 1 ? delta : delta * 1e6 * (1 - size);
        return switch (order) {
            case 1 -> delta;
            case 2 -> delta / Math.sqrt(size);
            default -> delta / size;
        };
    }

    /** Applies the first improving removal or one-for-one swap of an unlocked jewel; false if there is none. */
    private static boolean removeOrSwap(Input in, Selection st, Set<Jewel> lockedSet, List<Cand> candidates) {
        Set<String> seenOutKeys = new HashSet<>();
        for (int i = 0; i < st.jewels.size(); i++) {
            Jewel out = st.jewels.get(i);
            if (lockedSet.contains(out) || !seenOutKeys.add(candidateKey(out))) continue;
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
            if (trySwapIn(in, st, without, usedWithout, candidates)) return true;
        }
        return false;
    }

    private static boolean trySwapIn(Input in, Selection st, List<Jewel> without,
                                     int usedWithout, List<Cand> candidates) {
        Set<String> seenKeys = new HashSet<>();
        for (Cand c : candidates) {
            Jewel j = c.jewel();
            if (st.jewelSet.contains(j) || !fits(in, without, usedWithout, j) || !seenKeys.add(c.key())) continue;
            without.add(j);
            double v = objective(in, without);
            if (v > st.objective + TOLERANCE) {
                st.set(without, usedWithout + j.size, v);
                return true;
            }
            without.remove(without.size() - 1);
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

    static boolean clashesUnique(List<Jewel> sel, Jewel j) {
        if (j.uniqueKey == null) return false;
        for (Jewel s : sel) if (j.uniqueKey.equals(s.uniqueKey)) return true;
        return false;
    }

    private Solver() {}
}
