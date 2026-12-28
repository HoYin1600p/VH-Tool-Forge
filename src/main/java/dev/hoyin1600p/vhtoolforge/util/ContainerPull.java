package dev.hoyin1600p.vhtoolforge.util;

/** Result of picking and clicking a container storage slot, carrying its slot index and exact SNBT key. */
public record ContainerPull(int slot, String exactKey) {}
