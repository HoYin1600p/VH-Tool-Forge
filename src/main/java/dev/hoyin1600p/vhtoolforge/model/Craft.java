package dev.hoyin1600p.vhtoolforge.model;

/**
 * A jewel the pack lets the player craft: its size, the ingredient cost text, and (for fixed-value
 * numeric stat jewels) the value it rolls. Null {@code value} means a yes/no flag jewel.
 */
public record Craft(int size, String cost, Double value) {
    /** Convenience constructor for yes/no flag jewel crafts. */
    public Craft(int size, String cost) {
        this(size, cost, null);
    }
}
