package dev.hoyin1600p.vhtoolforge.scan;

import java.util.function.Predicate;

/** The shared "exact NBT first, else same fingerprint" choice used when pulling a jewel out of storage. */
public final class JewelMatch {
    /**
     * Two-pass match: returns the first item matching {@code exact}; only if none exists,
     * falls back to the first item matching {@code similar}; else null.
     */
    public static <T> T pick(Iterable<T> items, Predicate<T> exact, Predicate<T> similar) {
        for (T item : items) {
            if (exact.test(item)) return item;
        }
        for (T item : items) {
            if (similar.test(item)) return item;
        }
        return null;
    }

    private JewelMatch() {}
}
