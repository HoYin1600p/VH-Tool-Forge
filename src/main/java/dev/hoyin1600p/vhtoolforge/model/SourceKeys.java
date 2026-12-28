package dev.hoyin1600p.vhtoolforge.model;

/** Shared storage-source and world-key constants and pure key predicates. */
public final class SourceKeys {
    public static final String CONTAINER_PREFIX = "CONTAINER@";
    public static final String GLOBAL = "global";
    public static final String ENDER_CHEST_TAG = "@ender_chest";
    public static final String ENDER_CHEST_PREFIX = CONTAINER_PREFIX + GLOBAL + ENDER_CHEST_TAG + ":";
    public static final String SERVER_PREFIX = "server_";
    public static final String LOCAL_PREFIX = "local_";
    public static final String HANDHELD_SUFFIX = "@handheld";
    public static final String WIRELESS_SUFFIX = "@wireless";

    private SourceKeys() {}

    /** True if {@code key} is a position-keyed container source ({@code CONTAINER@<dim>@<x>,<y>,<z>}). */
    public static boolean isPositionContainerKey(String key) {
        if (key == null || !key.startsWith(CONTAINER_PREFIX)) return false;
        int lastAt = key.lastIndexOf('@');
        if (lastAt < 0 || lastAt + 1 >= key.length()) return false;
        return key.substring(lastAt + 1).matches("-?\\d+,-?\\d+,-?\\d+");
    }

    /** True if {@code key} uses a legacy ambiguous {@code @handheld} or {@code @wireless} suffix. */
    public static boolean isLegacyAmbiguousKey(String key) {
        return key != null && (key.endsWith(HANDHELD_SUFFIX) || key.endsWith(WIRELESS_SUFFIX));
    }

    /** True if {@code key} is a per-player Ender Chest belonging to someone other than {@code activeUuid}. */
    public static boolean isForeignEnderChestKey(String key, String activeUuid) {
        return key != null
                && key.startsWith(ENDER_CHEST_PREFIX)
                && (activeUuid == null || !key.equals(ENDER_CHEST_PREFIX + activeUuid));
    }
}
