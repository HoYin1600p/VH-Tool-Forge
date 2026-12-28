package dev.hoyin1600p.vhtoolforge.gui;

import dev.hoyin1600p.vhtoolforge.data.Store;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Covers pure geometry, stacking, and scroll-clipping rules of {@link HitArea}. */
class HitAreaTest {
    private static UiContext context(int contentTop, int contentBottom) {
        UiContext ctx = new UiContext(new Store(), null, null);
        ctx.contentTop = contentTop;
        ctx.contentBottom = contentBottom;
        return ctx;
    }

    @Test
    void inUsesHalfOpenBounds() {
        HitArea area = new HitArea(10, 20, 30, 40, null, null, null);
        assertTrue(area.in(10, 20));
        assertTrue(area.in(39.99, 59.99));
        assertFalse(area.in(9.99, 20));
        assertFalse(area.in(40, 20));
        assertFalse(area.in(10, 19.99));
        assertFalse(area.in(10, 60));
    }

    @Test
    void clickableReturnsTopmostMatchingActionAndRespectsScrollClip() {
        UiContext ctx = context(50, 150);
        HitArea bottom = new HitArea(10, 60, 100, 40, () -> {}, null, null, true);
        HitArea top = new HitArea(20, 70, 50, 20, () -> {}, null, null, true);
        HitArea tooltipOnly = new HitArea(20, 70, 50, 20, null, List::of, null, true);
        ctx.hits.addAll(List.of(bottom, top, tooltipOnly));

        assertSame(top, HitArea.clickable(ctx, 30, 75));
        assertSame(bottom, HitArea.clickable(ctx, 15, 65));

        // Scrolled control whose bounds extend above contentTop must be ignored outside the viewport.
        HitArea clippedAbove = new HitArea(10, 30, 100, 30, () -> {}, null, null, true);
        HitArea fixedHeader = new HitArea(10, 30, 100, 30, () -> {}, null, null, false);
        ctx.hits.clear();
        ctx.hits.add(clippedAbove);
        assertNull(HitArea.clickable(ctx, 20, 40));
        assertSame(clippedAbove, HitArea.clickable(ctx, 20, 55));

        ctx.hits.add(fixedHeader);
        assertSame(fixedHeader, HitArea.clickable(ctx, 20, 40));
    }

    @Test
    void tooltippedSkipsAreasWithoutTooltipAndClipsScrollableHits() {
        UiContext ctx = context(50, 150);
        HitArea actionOnly = new HitArea(10, 60, 50, 20, () -> {}, null, null, true);
        HitArea withTip = new HitArea(10, 60, 50, 20, null, List::of, null, true);
        ctx.hits.addAll(List.of(withTip, actionOnly));

        assertSame(withTip, HitArea.tooltipped(ctx, 20, 65));

        HitArea hiddenScrollTip = new HitArea(10, 145, 50, 20, null, List::of, null, true);
        ctx.hits.clear();
        ctx.hits.add(hiddenScrollTip);
        assertSame(hiddenScrollTip, HitArea.tooltipped(ctx, 20, 149));
        assertNull(HitArea.tooltipped(ctx, 20, 150));
    }
}
