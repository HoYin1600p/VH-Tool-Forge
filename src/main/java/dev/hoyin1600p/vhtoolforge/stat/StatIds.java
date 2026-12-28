package dev.hoyin1600p.vhtoolforge.stat;

import java.util.List;
import java.util.Set;

/** The Vault Hunters gear attribute ids (registry paths) the planner knows about. */
public final class StatIds {
    // Number stats
    public static final String MINING_SPEED = "mining_speed";
    public static final String ITEM_QUANTITY = "item_quantity";
    public static final String ITEM_RARITY = "item_rarity";
    public static final String TRAP_DISARMING = "trap_disarming";
    public static final String COPIOUSLY = "copiously";
    public static final String IMMORTALITY = "immortality";
    public static final String DURABILITY = "durability";
    public static final String REACH = "reach";
    public static final String HAMMER_SIZE = "hammer_size";

    // Yes/no stats
    public static final String SOULBOUND = "soulbound";
    public static final String PICKING = "picking";
    public static final String AXING = "axing";
    public static final String SHOVELLING = "shovelling";
    public static final String REAPING = "reaping";
    public static final String HAMMERING = "hammering";
    public static final String LOOTER_AFFINITY = "looter_affinity";
    public static final String WOODEN_AFFINITY = "wooden_affinity";
    public static final String ORNATE_AFFINITY = "ornate_affinity";
    public static final String GILDED_AFFINITY = "gilded_affinity";
    public static final String LIVING_AFFINITY = "living_affinity";
    public static final String COIN_AFFINITY = "coin_affinity";
    public static final String SMELTING = "smelting";
    public static final String PULVERIZING = "pulverizing";
    public static final String HYDROVOID = "hydrovoid";

    /** The four individual chest affinities covered by {@link #LOOTER_AFFINITY}. */
    public static final List<String> CHEST_AFFINITY_LIST = List.of(
            WOODEN_AFFINITY, ORNATE_AFFINITY, GILDED_AFFINITY, LIVING_AFFINITY);

    /** Unmodifiable set view of {@link #CHEST_AFFINITY_LIST}. */
    public static final Set<String> CHEST_AFFINITIES = Set.copyOf(CHEST_AFFINITY_LIST);

    /** Jewel size attribute, read from the pack's unique jewel definitions. */
    public static final String JEWEL_SIZE = "jewel_size";

    private StatIds() {}
}
