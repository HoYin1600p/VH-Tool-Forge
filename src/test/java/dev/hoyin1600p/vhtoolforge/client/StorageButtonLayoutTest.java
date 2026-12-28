package dev.hoyin1600p.vhtoolforge.client;

import net.minecraft.client.renderer.Rect2i;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StorageButtonLayoutTest {
    @Test
    void clampXStaysWithinMarginsAndHandlesNarrowScreens() {
        assertEquals(2, StorageButtonLayout.clampX(-10, 400, 90));
        assertEquals(120, StorageButtonLayout.clampX(120, 400, 90));
        assertEquals(308, StorageButtonLayout.clampX(390, 400, 90));
        assertEquals(2, StorageButtonLayout.clampX(50, 80, 90));
    }

    @Test
    void clampYStaysWithinMarginsAndHandlesShortScreens() {
        assertEquals(2, StorageButtonLayout.clampY(-5, 300, 42));
        assertEquals(80, StorageButtonLayout.clampY(80, 300, 42));
        assertEquals(256, StorageButtonLayout.clampY(290, 300, 42));
        assertEquals(2, StorageButtonLayout.clampY(40, 30, 42));
    }

    @Test
    void overlapAreaComputesDisjointTouchingPartialAndContainedRects() {
        Rect2i base = new Rect2i(10, 20, 30, 40);
        // Disjoint
        assertEquals(0, StorageButtonLayout.overlapArea(base, new Rect2i(50, 20, 10, 10)));
        // Touching edge only
        assertEquals(0, StorageButtonLayout.overlapArea(base, new Rect2i(40, 20, 10, 40)));
        assertEquals(0, StorageButtonLayout.overlapArea(base, new Rect2i(10, 60, 30, 10)));
        // Partial overlap: 10 wide x 15 tall
        assertEquals(150, StorageButtonLayout.overlapArea(base, new Rect2i(30, 45, 25, 25)));
        // Contained rect
        assertEquals(200, StorageButtonLayout.overlapArea(base, new Rect2i(15, 25, 10, 20)));
        // Zero-sized rect
        assertEquals(0, StorageButtonLayout.overlapArea(base, new Rect2i(15, 25, 0, 20)));
    }
}
