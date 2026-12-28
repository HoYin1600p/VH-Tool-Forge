package dev.hoyin1600p.vhtoolforge.plan;

import dev.hoyin1600p.vhtoolforge.data.Store;
import dev.hoyin1600p.vhtoolforge.model.Jewel;
import dev.hoyin1600p.vhtoolforge.model.Settings;
import dev.hoyin1600p.vhtoolforge.model.Source;
import dev.hoyin1600p.vhtoolforge.model.SourceKeys;
import dev.hoyin1600p.vhtoolforge.pack.PackConfig;
import dev.hoyin1600p.vhtoolforge.solve.Solver;
import dev.hoyin1600p.vhtoolforge.stat.BaseType;
import dev.hoyin1600p.vhtoolforge.stat.StatIds;
import dev.hoyin1600p.vhtoolforge.stat.Stats;
import dev.hoyin1600p.vhtoolforge.stat.VhAttributes;
import iskallia.vault.item.tool.ToolMaterial;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Turns the player's settings and scanned jewels into a solver run. */
public final class Planner {
    /** The tool material chosen in the settings; chromatic iron if it is unknown. */
    public static ToolMaterial material(Settings s) {
        try {
            return ToolMaterial.valueOf(s.material);
        } catch (IllegalArgumentException | NullPointerException e) {
            return ToolMaterial.CHROMATIC_IRON_INGOT;
        }
    }

    /** The yes/no stat id of the chosen base type. */
    public static String baseFlag(Settings s) {
        return BaseType.fromId(s.baseType).flagId();
    }

    /** True when the chosen base type is a hammer. */
    public static boolean hammer(Settings s) {
        return BaseType.fromId(s.baseType).isHammer();
    }

    /** The chosen tool's capacity, plus the prestige capacity the player entered if ticked. */
    public static int capacity(Settings s) {
        return material(s).getCapacity() + (s.extraCapacity ? Math.max(0, s.extraCapacityAmount) : 0);
    }

    /** Number of stats the priority dropdown offers on this tool (Hammer Size only on hammers). */
    public static int rankCount(Settings s) {
        int n = 0;
        for (Stats.Num num : Stats.NUMS) if (!num.hammerOnly() || hammer(s)) n++;
        return n;
    }

    /** Rank 1 weighs most; unranked stats share the lowest weight (1). */
    public static double weight(Settings s, Integer rank) {
        if (rank == null) return 1;
        return Math.max(1, rankCount(s) + 2 - rank);
    }

    /** The stat's base value on the chosen tool; hammer-only stats have one only on hammers. */
    public static double base(Settings s, Stats.Num n) {
        if (n.hammerOnly()) return hammer(s) ? n.base() : 0;
        return n.base();
    }

    /** Must-have yes/no stats (ticked, not the base type's own, not nice-to-have), assuming Looter Affinity support. */
    public static Set<String> requiredFlags(Settings s) {
        return requiredFlags(s, true);
    }

    /**
     * Must-have yes/no stats, optionally excluding {@link StatIds#LOOTER_AFFINITY}
     * when unsupported by the VH build.
     */
    public static Set<String> requiredFlags(Settings s, boolean includeLooter) {
        Set<String> out = new LinkedHashSet<>();
        String base = baseFlag(s);
        for (Stats.Flag f : Stats.FLAGS) {
            if (!f.selectable() || f.baseOnly() || f.niceToHave() || f.id().equals(base)) continue;
            if (!includeLooter && StatIds.LOOTER_AFFINITY.equals(f.id())) continue;
            if (s.flags.contains(f.id())) out.add(f.id());
        }
        return out;
    }

    private static boolean safeSupportsLooter() {
        try {
            return VhAttributes.supportsLooterAffinity();
        } catch (LinkageError | RuntimeException e) {
            return false;
        }
    }

    /** Builds the solver input from the settings and the scanned jewels. */
    public static Solver.Input input(Store store) {
        Settings s = store.settings;
        PackConfig pack = PackConfig.get();
        Solver.Input in = new Solver.Input();
        in.capacity = capacity(s);
        in.baseFlag = baseFlag(s);
        in.hammer = hammer(s);

        for (Stats.Num n : Stats.NUMS) {
            if (n.hammerOnly() && !in.hammer) continue;
            Settings.Target t = s.targets.get(n.id());
            if (t == null || t.value == null || t.value <= 0) continue;
            in.goals.add(new Solver.NumGoal(n.id(), t.value, base(s, n), weight(s, t.rank), n.jewelCap()));
        }
        in.requiredFlags.addAll(requiredFlags(s, safeSupportsLooter()));
        for (Stats.Flag f : Stats.FLAGS) if (f.selectable() && f.niceToHave() && s.flags.contains(f.id())) in.niceFlags.add(f.id());

        Set<String> enabled = eligibleSourceKeys(store);
        for (Jewel j : store.jewels) {
            if (j == null || !enabled.contains(j.sourceKey)) continue;
            if (s.maxLevel != null && j.level > s.maxLevel) continue;
            in.pool.add(j);
        }

        // Ticked uniques: use a scanned copy when there is one (its real size and location), else a placeholder.
        for (PackConfig.UniqueJewel u : pack.uniques) {
            if (!u.sizeKnown()) continue;
            Settings.UniqueChoice c = s.uniques.get(u.key());
            if (c == null || !c.on) continue;
            in.forced.add(resolveTickedUnique(u, c, s.maxLevel, in.pool, store.jewels, enabled));
        }
        in.crafts.putAll(pack.crafts);
        in.numCrafts.putAll(pack.numCrafts);
        in.craftStatJewels = s.craftStatJewels;
        return in;
    }

    static Set<String> eligibleSourceKeys(Store store) {
        return eligibleSourceKeys(store, Store.activePlayerUuid());
    }

    /** Returns enabled, up-to-date source keys visible to the active player (isolating per-player Ender Chests). */
    public static Set<String> eligibleSourceKeys(Store store, String activePlayerUuid) {
        String wk = store.getWorldKey() != null ? store.getWorldKey() : store.worldId;
        boolean isServer = wk != null && wk.startsWith(SourceKeys.SERVER_PREFIX);
        String myEnderKey = activePlayerUuid != null ? SourceKeys.ENDER_CHEST_PREFIX + activePlayerUuid : null;
        String legacyEnderKey = SourceKeys.CONTAINER_PREFIX + SourceKeys.GLOBAL + SourceKeys.ENDER_CHEST_TAG;
        Set<String> enabled = new HashSet<>();
        for (Source src : store.sources) {
            if (src == null || !src.enabled || src.needsRescan || src.key == null) continue;
            if (src.key.contains(SourceKeys.ENDER_CHEST_TAG)) {
                if (src.key.startsWith(SourceKeys.ENDER_CHEST_PREFIX)) {
                    if (myEnderKey == null || !src.key.equals(myEnderKey)) continue;
                } else if (isServer && legacyEnderKey.equals(src.key)) {
                    continue;
                }
            }
            enabled.add(src.key);
        }
        return enabled;
    }

    static Jewel resolveTickedUnique(PackConfig.UniqueJewel u, Settings.UniqueChoice c, Integer maxLevel,
                                     List<Jewel> pool, List<Jewel> allJewels, Set<String> enabledSources) {
        int wanted = u.size().fixed() ? u.size().min() : u.size().clamp(c.size == null ? u.size().min() : c.size);
        Jewel stored = null;
        for (Jewel j : pool) {
            if (!u.key().equals(j.uniqueKey)) continue;
            if (stored == null || Math.abs(j.size - wanted) < Math.abs(stored.size - wanted)) stored = j;
        }
        if (stored != null) return stored;

        boolean overMax = false;
        if (maxLevel != null) {
            for (Jewel j : allJewels) {
                if (!enabledSources.contains(j.sourceKey)) continue;
                if (u.key().equals(j.uniqueKey) && j.level > maxLevel) {
                    overMax = true;
                    break;
                }
            }
        }
        Jewel p = new Jewel();
        p.id = "unique:" + u.key();
        p.kind = Jewel.Kind.UNIQUE_TICKED;
        p.name = u.name();
        p.size = wanted;
        p.uniqueKey = u.key();
        p.overMaxLevel = overMax;
        p.nums.putAll(u.nums());
        p.flags.addAll(u.flags());
        p.extras.addAll(u.extras());
        return p;
    }

    /** Solves the current settings and scanned jewels. */
    public static Solver.Result plan(Store store) {
        return Solver.solve(input(store));
    }

    /** Highest jewel level in a selection (the built tool's level is at least this). */
    public static int maxLevel(List<Jewel> sel) {
        int m = 0;
        for (Jewel j : sel) m = Math.max(m, j.level);
        return m;
    }

    private Planner() {}
}
