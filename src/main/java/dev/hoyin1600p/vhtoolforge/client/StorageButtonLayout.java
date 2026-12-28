package dev.hoyin1600p.vhtoolforge.client;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.world.inventory.Slot;

import java.util.ArrayList;
import java.util.List;

/** Computes non-overlapping placement rectangles for the Scan and Collect button column beside storage screens. */
final class StorageButtonLayout {
    static final int WIDTH = 90;
    static final int COMPACT_WIDTH = 22;
    static final int HEIGHT = 20;
    static final int GAP = 2;
    static final int MARGIN = 4;
    /** Widgets and slots this far past the panel's own edge still count as part of it (side tabs, cell columns). */
    private static final int ATTACHED_REACH = 80;

    private record Bounds(int left, int top, int panelLeft, int panelRight, int panelBottom) {}

    /** Computes the button column area using {@code width}, or null if every candidate overlaps an active slot. */
    static Rect2i place(AbstractContainerScreen<?> acs, List<GuiEventListener> listeners, int width) {
        Bounds b = measureBounds(acs, listeners);
        int columnHeight = HEIGHT * 2 + GAP;
        int above = b.top() - columnHeight - GAP;
        List<Rect2i> candidates = new ArrayList<>();

        Rect2i preferred = checkPreferred(acs, listeners, b, width, columnHeight, above, candidates);
        if (preferred != null) return preferred;

        addFallbackCandidates(acs, b, width, columnHeight, above, candidates);
        Rect2i panelRect = new Rect2i(
                b.panelLeft(), b.top(), b.panelRight() - b.panelLeft(), b.panelBottom() - b.top());
        return pickBestCandidate(acs, listeners, b.left(), b.top(), candidates, panelRect);
    }

    private static Bounds measureBounds(AbstractContainerScreen<?> acs, List<GuiEventListener> listeners) {
        int left = acs.getGuiLeft();
        int top = acs.getGuiTop();
        int right = left + acs.getXSize();
        int bottom = top + acs.getYSize();
        int panelLeft = left, panelRight = right, panelBottom = bottom;
        for (Slot slot : acs.getMenu().slots) {
            if (!slot.isActive()) continue;
            int sx = left + slot.x;
            int sy = top + slot.y;
            if (sx + 18 > panelRight && sx < right + ATTACHED_REACH) panelRight = sx + 18;
            if (sx - 1 < panelLeft && sx > left - ATTACHED_REACH) panelLeft = sx - 1;
            if (sy + 18 > panelBottom) panelBottom = sy + 18;
        }
        for (GuiEventListener l : listeners) {
            if (!(l instanceof AbstractWidget w)) continue;
            int wr = w.x + w.getWidth();
            if (wr > panelRight && w.x < right + ATTACHED_REACH) panelRight = wr;
            if (w.x < panelLeft && wr > left - ATTACHED_REACH) panelLeft = w.x;
        }
        return new Bounds(left, top, panelLeft, panelRight, panelBottom);
    }

    private static Rect2i checkPreferred(AbstractContainerScreen<?> acs, List<GuiEventListener> listeners,
                                         Bounds b, int width, int columnHeight, int above, List<Rect2i> candidates) {
        int right = b.left() + acs.getXSize();
        if (isSophisticated(acs) && above >= 2 && right + MARGIN + width <= acs.width - 2) {
            Rect2i soph = new Rect2i(right + MARGIN, above, width, columnHeight);
            if (tryPreferred(acs, listeners, b, soph, candidates)) return soph;
        }
        int y = clampY(b.top(), acs.height, columnHeight);
        if (b.panelRight() + MARGIN + width <= acs.width - 2) {
            Rect2i rightSide = new Rect2i(b.panelRight() + MARGIN, y, width, columnHeight);
            if (tryPreferred(acs, listeners, b, rightSide, candidates)) return rightSide;
        }
        if (b.panelLeft() - MARGIN - width >= 2) {
            Rect2i leftSide = new Rect2i(b.panelLeft() - MARGIN - width, y, width, columnHeight);
            if (tryPreferred(acs, listeners, b, leftSide, candidates)) return leftSide;
        }
        return null;
    }

    private static boolean tryPreferred(AbstractContainerScreen<?> acs, List<GuiEventListener> listeners,
                                        Bounds b, Rect2i candidate, List<Rect2i> candidates) {
        if (countOverlappingSlots(acs, b.left(), b.top(), candidate) != 0) return false;
        if (widgetOverlapArea(listeners, candidate) == 0) return true;
        candidates.add(candidate);
        return false;
    }

    private static void addFallbackCandidates(AbstractContainerScreen<?> acs, Bounds b, int width,
                                              int columnHeight, int above, List<Rect2i> candidates) {
        int y = clampY(b.top(), acs.height, columnHeight);
        int clampedLeft = clampX(b.left(), acs.width, width);
        int rightEdge = clampX(acs.width - 2 - width, acs.width, width);
        int leftEdge = 2;
        int bottomEdge = clampY(acs.height - 2 - columnHeight, acs.height, columnHeight);
        if (above >= 2) candidates.add(new Rect2i(clampedLeft, above, width, columnHeight));
        if (b.panelBottom() + GAP + columnHeight <= acs.height - 2) {
            candidates.add(new Rect2i(clampedLeft, b.panelBottom() + GAP, width, columnHeight));
        }
        candidates.add(new Rect2i(rightEdge, y, width, columnHeight));
        candidates.add(new Rect2i(leftEdge, y, width, columnHeight));
        candidates.add(new Rect2i(rightEdge, bottomEdge, width, columnHeight));
        candidates.add(new Rect2i(leftEdge, bottomEdge, width, columnHeight));
    }

    private static Rect2i pickBestCandidate(AbstractContainerScreen<?> acs, List<GuiEventListener> listeners,
                                            int left, int top, List<Rect2i> candidates, Rect2i panelRect) {
        Rect2i best = null;
        int bestWidgetArea = Integer.MAX_VALUE;
        int bestPanelArea = Integer.MAX_VALUE;
        for (Rect2i c : candidates) {
            if (countOverlappingSlots(acs, left, top, c) > 0) continue;
            int wArea = widgetOverlapArea(listeners, c);
            int pArea = overlapArea(c, panelRect);
            if (wArea < bestWidgetArea || (wArea == bestWidgetArea && pArea < bestPanelArea)) {
                best = c;
                bestWidgetArea = wArea;
                bestPanelArea = pArea;
                if (wArea == 0 && pArea == 0) break;
            }
        }
        return best;
    }

    static int widgetOverlapArea(List<GuiEventListener> listeners, Rect2i area) {
        int total = 0;
        for (GuiEventListener l : listeners) {
            if (!(l instanceof AbstractWidget w) || !w.visible) continue;
            if (w.getWidth() <= 0 || w.getHeight() <= 0) continue;
            total += overlapArea(area, new Rect2i(w.x, w.y, w.getWidth(), w.getHeight()));
        }
        return total;
    }

    static int clampX(int x, int screenW, int width) {
        return Math.max(2, Math.min(x, Math.max(2, screenW - 2 - width)));
    }

    static int clampY(int y, int screenH, int columnH) {
        return Math.max(2, Math.min(y, Math.max(2, screenH - 2 - columnH)));
    }

    static int countOverlappingSlots(AbstractContainerScreen<?> acs, int left, int top, Rect2i area) {
        int hits = 0;
        for (Slot slot : acs.getMenu().slots) {
            if (!slot.isActive()) continue;
            Rect2i sr = new Rect2i(left + slot.x - 1, top + slot.y - 1, 18, 18);
            if (overlapArea(area, sr) > 0) hits++;
        }
        return hits;
    }

    static int overlapArea(Rect2i a, Rect2i b) {
        int ox = Math.min(a.getX() + a.getWidth(), b.getX() + b.getWidth()) - Math.max(a.getX(), b.getX());
        int oy = Math.min(a.getY() + a.getHeight(), b.getY() + b.getHeight()) - Math.max(a.getY(), b.getY());
        return ox > 0 && oy > 0 ? ox * oy : 0;
    }

    /** Sophisticated Backpacks / Storage screens (all built on Sophisticated Core's storage screen). */
    static boolean isSophisticated(Screen screen) {
        for (Class<?> c = screen.getClass(); c != null; c = c.getSuperclass()) {
            if (c.getName().startsWith("net.p3pp3rf1y.sophisticatedcore.")) return true;
        }
        return false;
    }

    private StorageButtonLayout() {}
}
