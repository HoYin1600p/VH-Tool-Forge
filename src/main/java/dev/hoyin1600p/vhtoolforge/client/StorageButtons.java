package dev.hoyin1600p.vhtoolforge.client;

import com.google.gson.Gson;
import dev.hoyin1600p.vhtoolforge.VHToolForge;
import dev.hoyin1600p.vhtoolforge.collect.Backpacks;
import dev.hoyin1600p.vhtoolforge.collect.Collector;
import dev.hoyin1600p.vhtoolforge.data.Store;
import dev.hoyin1600p.vhtoolforge.gui.ToolStacks;
import dev.hoyin1600p.vhtoolforge.model.Settings;
import dev.hoyin1600p.vhtoolforge.plan.Planner;
import dev.hoyin1600p.vhtoolforge.scan.Scanner;
import dev.hoyin1600p.vhtoolforge.solve.Solver;
import dev.hoyin1600p.vhtoolforge.util.Text;
import dev.hoyin1600p.vhtoolforge.util.Toast;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.inventory.Slot;
import net.minecraftforge.client.event.ScreenEvent;

/**
 * The Scan and Collect buttons, stacked beside a storage screen (right side, or left when there is no room),
 * and the status line drawn under them.
 */
public final class StorageButtons {
    private static final int WIDTH = 90;
    private static final int COMPACT_WIDTH = 22;
    private static final int HEIGHT = 20;
    private static final int GAP = 2;
    private static final int MARGIN = 4;
    /** Widgets and slots this far past the panel's own edge still count as part of it (side tabs, cell columns). */
    private static final int ATTACHED_REACH = 80;

    private static final Gson GSON = new Gson();
    private static final ExecutorService COLLECT_SOLVER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "VH Tool Forge collect planner");
        t.setDaemon(true);
        return t;
    });

    /** Where the buttons went on each open screen, for the status line and for JEI's exclusion areas. */
    private static final Map<Screen, Rect2i> PLACED = new WeakHashMap<>();
    private static final Set<Class<?>> LOGGED_SKIPPED = Collections.synchronizedSet(new HashSet<>());

    private record SwallowedPress(WeakReference<Screen> screen, int button) {}

    private static WeakReference<Screen> lastScreen = new WeakReference<>(null);
    private static WeakReference<Button> activeScanButton = new WeakReference<>(null);
    private static WeakReference<Button> activeCollectButton = new WeakReference<>(null);
    private static final List<SwallowedPress> SWALLOWED = new ArrayList<>();

    private static CompletableFuture<Solver.Result> pendingSolve;
    private static WeakReference<Screen> pendingScreen = new WeakReference<>(null);
    private static Store pendingStore;
    private static Settings pendingSettings;
    private static long pendingRevision;

    /** Adds the Scan and Collect buttons beside a storage screen, if the player has them switched on. */
    static void add(ScreenEvent.InitScreenEvent.Post e, AbstractContainerScreen<?> acs) {
        Screen screen = e.getScreen();
        if (lastScreen.get() != screen) {
            clearSwallowed();
            clearPendingSolve();
            lastScreen = new WeakReference<>(screen);
        }
        boolean compact = false;
        Rect2i area = place(acs, e.getListenersList(), WIDTH);
        if (area == null) {
            area = place(acs, e.getListenersList(), COMPACT_WIDTH);
            compact = area != null;
        }
        if (area == null) {
            PLACED.remove(screen);
            activeScanButton = new WeakReference<>(null);
            activeCollectButton = new WeakReference<>(null);
            if (LOGGED_SKIPPED.add(screen.getClass())) {
                VHToolForge.LOG.debug("Skipping storage buttons on {} because all candidate positions overlap active slots",
                        screen.getClass().getName());
            }
            return;
        }
        PLACED.put(screen, area);
        Button scan = scanButton(screen, area.getX(), area.getY(), area.getWidth(), compact);
        Button collect = collectButton(screen, area.getX(), area.getY() + HEIGHT + GAP, area.getWidth(), compact);
        scan.active = !Collector.running() && pendingSolve == null;
        activeScanButton = new WeakReference<>(scan);
        activeCollectButton = new WeakReference<>(collect);
        e.addListener(scan);
        e.addListener(collect);
    }

    /** Clears transient button/planning state on screen change or player disconnect. */
    public static void reset() {
        clearSwallowed();
        lastScreen = new WeakReference<>(null);
        activeScanButton = new WeakReference<>(null);
        activeCollectButton = new WeakReference<>(null);
        clearPendingSolve();
    }

    static void markSwallowed(Screen screen, int button) {
        SWALLOWED.removeIf(p -> p.screen().get() == null);
        for (SwallowedPress p : SWALLOWED) {
            if (p.screen().get() == screen && p.button() == button) return;
        }
        SWALLOWED.add(new SwallowedPress(new WeakReference<>(screen), button));
    }

    private static void clearSwallowed() {
        SWALLOWED.clear();
    }

    /** Returns true once when a Scan/Collect button consumed the matching mouse-down, so container release doesn't drop carried items. */
    public static boolean consumeSwallowedRelease(Screen screen, int button) {
        for (int i = SWALLOWED.size() - 1; i >= 0; i--) {
            SwallowedPress p = SWALLOWED.get(i);
            Screen s = p.screen().get();
            if (s == null) {
                SWALLOWED.remove(i);
                continue;
            }
            if (s == screen && p.button() == button) {
                SWALLOWED.remove(i);
                return true;
            }
        }
        return false;
    }

    /** True when the mouse position is over the active Collect button on {@code screen}. */
    public static boolean isCollectButtonClick(Screen screen, double mx, double my) {
        if (screen == null || lastScreen.get() != screen) return false;
        Button btn = activeCollectButton.get();
        return btn != null && btn.visible && btn.isMouseOver(mx, my);
    }

    /** Advances any pending async plan started from Collect and updates button state. */
    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        Screen current = mc.screen;
        if (lastScreen.get() != null && lastScreen.get() != current) {
            clearSwallowed();
            lastScreen = new WeakReference<>(current);
            activeScanButton = new WeakReference<>(null);
            activeCollectButton = new WeakReference<>(null);
            clearPendingSolve();
        }
        Button scan = activeScanButton.get();
        if (scan != null) scan.active = !Collector.running() && pendingSolve == null;

        if (pendingSolve == null) return;
        Screen targetScreen = pendingScreen.get();
        if (current != targetScreen || !(targetScreen instanceof AbstractContainerScreen<?> acs)
                || Store.get() != pendingStore || Collector.running()) {
            clearPendingSolve();
            if (scan != null) scan.active = !Collector.running();
            return;
        }
        if (!pendingSolve.isDone()) return;

        Solver.Result r;
        Store expectedStore = pendingStore;
        Settings snap = pendingSettings;
        long rev = pendingRevision;
        try {
            r = pendingSolve.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            clearPendingSolve();
            if (scan != null) scan.active = !Collector.running();
            return;
        } catch (ExecutionException | LinkageError | RuntimeException e) {
            VHToolForge.LOG.error("Collect planner failed", e);
            clearPendingSolve();
            if (scan != null) scan.active = !Collector.running();
            Toast.show(e.getCause() != null && e.getCause().getMessage() != null
                    ? e.getCause().getMessage() : e.getClass().getSimpleName());
            return;
        }
        clearPendingSolve();
        if (scan != null) scan.active = !Collector.running();

        Store store = Store.get();
        if (store != expectedStore || Collector.running() || store.revision() != rev) {
            return;
        }
        if (store.plan != null) {
            if (!store.isPlanOwnedBy(Store.activePlayerUuid())) {
                Toast.show(I18n.get(foreignPlanKey(store)));
                return;
            }
            startCollector(targetScreen);
            return;
        }
        Backpacks.Found bp = Backpacks.chosen(store.settings);
        if (bp == null) {
            Toast.show(I18n.get("message.vhtoolforge.no_backpack"));
            return;
        }
        if (Collector.isOpenBackpackTarget(targetScreen, bp)) {
            Toast.show(I18n.get("message.vhtoolforge.stopped_same_backpack"));
            return;
        }
        if (!acs.getMenu().getCarried().isEmpty()) {
            Toast.show(I18n.get("message.vhtoolforge.empty_cursor"));
            return;
        }
        if (r == null || r.selected.isEmpty()) {
            Toast.show(I18n.get("message.vhtoolforge.plan_empty"));
            return;
        }
        if (r.over) {
            Toast.show(I18n.get("message.vhtoolforge.plan_over_capacity"));
            return;
        }
        if (!r.missing.isEmpty()) {
            Toast.show(I18n.get("tooltip.vhtoolforge.lock_missing_flags"));
            return;
        }
        try {
            ToolStacks.BuildResult built = ToolStacks.builtChecked(snap, r.selected, true);
            if (built.refused() > 0) {
                Toast.show(I18n.get("message.vhtoolforge.plan_refused", built.refused()));
                return;
            }
        } catch (Exception | LinkageError e) {
            VHToolForge.LOG.error("Collect preview validation failed", e);
            Toast.show(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            return;
        }
        store.lockPlan(r.selected);
        startCollector(targetScreen);
    }

    private static void clearPendingSolve() {
        // Solver.solve does not poll interruption, so cancel(false) avoids interrupting the worker thread mid-solve.
        if (pendingSolve != null) pendingSolve.cancel(false);
        pendingSolve = null;
        pendingScreen = new WeakReference<>(null);
        pendingStore = null;
        pendingSettings = null;
        pendingRevision = 0L;
    }

    private static String foreignPlanKey(Store store) {
        return store.planOwnerUuid == null
                ? "gui.vhtoolforge.plan.legacy_unowned"
                : "gui.vhtoolforge.plan.other_account";
    }

    private static void startCollector(Screen screen) {
        Collector.start(screen);
        String st = Collector.status();
        if (!st.isEmpty()) Toast.show(st);
    }

    /** The column the two buttons occupy: right of the panel and anything attached to it, else left, else clear of slots, or null. */
    private static Rect2i place(AbstractContainerScreen<?> acs, List<GuiEventListener> listeners, int width) {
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
        int columnHeight = HEIGHT * 2 + GAP;
        int above = top - columnHeight - GAP;
        List<Rect2i> candidates = new ArrayList<>();
        if (isSophisticated(acs) && above >= 2 && right + MARGIN + width <= acs.width - 2) {
            Rect2i soph = new Rect2i(right + MARGIN, above, width, columnHeight);
            if (countOverlappingSlots(acs, left, top, soph) == 0) {
                if (widgetOverlapArea(listeners, soph) == 0) return soph;
                candidates.add(soph);
            }
        }
        int y = clampY(top, acs.height, columnHeight);
        if (panelRight + MARGIN + width <= acs.width - 2) {
            Rect2i rightSide = new Rect2i(panelRight + MARGIN, y, width, columnHeight);
            if (countOverlappingSlots(acs, left, top, rightSide) == 0) {
                if (widgetOverlapArea(listeners, rightSide) == 0) return rightSide;
                candidates.add(rightSide);
            }
        }
        if (panelLeft - MARGIN - width >= 2) {
            Rect2i leftSide = new Rect2i(panelLeft - MARGIN - width, y, width, columnHeight);
            if (countOverlappingSlots(acs, left, top, leftSide) == 0) {
                if (widgetOverlapArea(listeners, leftSide) == 0) return leftSide;
                candidates.add(leftSide);
            }
        }

        int clampedLeft = clampX(left, acs.width, width);
        int rightEdge = clampX(acs.width - 2 - width, acs.width, width);
        int leftEdge = 2;
        int bottomEdge = clampY(acs.height - 2 - columnHeight, acs.height, columnHeight);
        if (above >= 2) candidates.add(new Rect2i(clampedLeft, above, width, columnHeight));
        if (panelBottom + GAP + columnHeight <= acs.height - 2) {
            candidates.add(new Rect2i(clampedLeft, panelBottom + GAP, width, columnHeight));
        }
        candidates.add(new Rect2i(rightEdge, y, width, columnHeight));
        candidates.add(new Rect2i(leftEdge, y, width, columnHeight));
        candidates.add(new Rect2i(rightEdge, bottomEdge, width, columnHeight));
        candidates.add(new Rect2i(leftEdge, bottomEdge, width, columnHeight));

        Rect2i best = null;
        int bestWidgetArea = Integer.MAX_VALUE;
        int bestPanelArea = Integer.MAX_VALUE;
        Rect2i panelRect = new Rect2i(panelLeft, top, panelRight - panelLeft, panelBottom - top);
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

    private static int widgetOverlapArea(List<GuiEventListener> listeners, Rect2i area) {
        int total = 0;
        for (GuiEventListener l : listeners) {
            if (!(l instanceof AbstractWidget w) || !w.visible) continue;
            if (w.getWidth() <= 0 || w.getHeight() <= 0) continue;
            total += overlapArea(area, new Rect2i(w.x, w.y, w.getWidth(), w.getHeight()));
        }
        return total;
    }

    private static int clampX(int x, int screenW, int width) {
        return Math.max(2, Math.min(x, Math.max(2, screenW - 2 - width)));
    }

    private static int clampY(int y, int screenH, int columnH) {
        return Math.max(2, Math.min(y, Math.max(2, screenH - 2 - columnH)));
    }

    private static int countOverlappingSlots(AbstractContainerScreen<?> acs, int left, int top, Rect2i area) {
        int hits = 0;
        for (Slot slot : acs.getMenu().slots) {
            if (!slot.isActive()) continue;
            Rect2i sr = new Rect2i(left + slot.x - 1, top + slot.y - 1, 18, 18);
            if (overlapArea(area, sr) > 0) hits++;
        }
        return hits;
    }

    private static int overlapArea(Rect2i a, Rect2i b) {
        int ox = Math.min(a.getX() + a.getWidth(), b.getX() + b.getWidth()) - Math.max(a.getX(), b.getX());
        int oy = Math.min(a.getY() + a.getHeight(), b.getY() + b.getHeight()) - Math.max(a.getY(), b.getY());
        return ox > 0 && oy > 0 ? ox * oy : 0;
    }

    /** Sophisticated Backpacks / Storage screens (all built on Sophisticated Core's storage screen). */
    private static boolean isSophisticated(Screen screen) {
        for (Class<?> c = screen.getClass(); c != null; c = c.getSuperclass()) {
            if (c.getName().startsWith("net.p3pp3rf1y.sophisticatedcore.")) return true;
        }
        return false;
    }

    /** Screen areas the buttons cover on the given screen, so item-list overlays can keep clear of them. */
    public static List<Rect2i> areas(Screen screen) {
        Rect2i r = PLACED.get(screen);
        if (r == null || !Store.get().settings.showStorageButtons) return List.of();
        return List.of(r);
    }

    private static Button scanButton(Screen screen, int x, int y, int width, boolean compact) {
        String label = compact ? "S" : I18n.get("gui.vhtoolforge.storage.scan");
        return new Button(x, y, width, HEIGHT, new TextComponent(label), b -> {
            if (Collector.running()) {
                if (!Collector.status().isEmpty()) Toast.show(Collector.status());
                return;
            }
            if (pendingSolve != null) {
                Toast.show(I18n.get("message.vhtoolforge.planning"));
                return;
            }
            int n = Scanner.scan(screen);
            String msg = n < 0 ? I18n.get("message.vhtoolforge.nothing_to_scan")
                    : I18n.get("message.vhtoolforge.scanned", n, Text.jewels(n));
            String notice = Scanner.consumeScanNotice();
            if (notice != null && !notice.isBlank()) msg = msg + " " + notice;
            Toast.show(msg);
        }, (b, pose, mx, my) -> screen.renderTooltip(pose, new TranslatableComponent("tooltip.vhtoolforge.scan"), mx, my)) {
            @Override
            public boolean mouseClicked(double mx, double my, int btn) {
                if (!this.visible || mx < this.x || mx >= this.x + this.getWidth()
                        || my < this.y || my >= this.y + this.getHeight()) {
                    return false;
                }
                markSwallowed(screen, btn);
                if (this.active && btn == 0) return super.mouseClicked(mx, my, btn);
                return true;
            }
        };
    }

    private static Button collectButton(Screen screen, int x, int y, int width, boolean compact) {
        String label = compact ? "C" : I18n.get("gui.vhtoolforge.storage.collect");
        return new Button(x, y, width, HEIGHT, new TextComponent(label), b -> {
            if (Collector.running()) {
                if (!Collector.status().isEmpty()) Toast.show(Collector.status());
                return;
            }
            if (pendingSolve != null) {
                Toast.show(I18n.get("message.vhtoolforge.planning"));
                return;
            }
            Store store = Store.get();
            if (store.plan == null) {
                if (Scanner.sourceFor(screen) == null || !(screen instanceof AbstractContainerScreen<?> acs)) {
                    Toast.show(I18n.get("message.vhtoolforge.not_a_storage"));
                    return;
                }
                Backpacks.Found bp = Backpacks.chosen(store.settings);
                if (bp == null) {
                    Toast.show(I18n.get("message.vhtoolforge.no_backpack"));
                    return;
                }
                if (Collector.isOpenBackpackTarget(screen, bp)) {
                    Toast.show(I18n.get("message.vhtoolforge.stopped_same_backpack"));
                    return;
                }
                if (!acs.getMenu().getCarried().isEmpty()) {
                    Toast.show(I18n.get("message.vhtoolforge.empty_cursor"));
                    return;
                }
                try {
                    Settings snap = GSON.fromJson(GSON.toJsonTree(store.settings), Settings.class);
                    Solver.Input in = Planner.input(store);
                    pendingScreen = new WeakReference<>(screen);
                    pendingStore = store;
                    pendingSettings = snap;
                    pendingRevision = store.revision();
                    pendingSolve = CompletableFuture.supplyAsync(() -> Solver.solve(in), COLLECT_SOLVER);
                    Button scan = activeScanButton.get();
                    if (scan != null) scan.active = false;
                    Toast.show(I18n.get("message.vhtoolforge.planning"));
                } catch (Exception | LinkageError ex) {
                    VHToolForge.LOG.error("Collect planner failed to start", ex);
                    clearPendingSolve();
                    Toast.show(ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
                }
                return;
            }
            if (store.plan != null && !store.isPlanOwnedBy(Store.activePlayerUuid())) {
                Toast.show(I18n.get(foreignPlanKey(store)));
                return;
            }
            startCollector(screen);
        }, (b, pose, mx, my) -> screen.renderTooltip(pose, new TextComponent(collectHint()), mx, my)) {
            @Override
            public boolean mouseClicked(double mx, double my, int btn) {
                if (!this.visible || mx < this.x || mx >= this.x + this.getWidth()
                        || my < this.y || my >= this.y + this.getHeight()) {
                    return false;
                }
                markSwallowed(screen, btn);
                if (this.active && btn == 0) return super.mouseClicked(mx, my, btn);
                return true;
            }

            @Override
            public Component getMessage() {
                boolean busy = (pendingSolve != null && pendingScreen.get() == screen) || Collector.running();
                if (compact) {
                    return new TextComponent(busy ? "…" : "C");
                }
                if (pendingSolve != null && pendingScreen.get() == screen) {
                    return new TextComponent(I18n.get("gui.vhtoolforge.storage.collecting"));
                }
                int n = Collector.pending(screen);
                return new TextComponent(Collector.running() ? I18n.get("gui.vhtoolforge.storage.collecting")
                        : I18n.get("gui.vhtoolforge.storage.collect_count", n));
            }
        };
    }

    private static String collectHint() {
        Store store = Store.get();
        Backpacks.Found bp = Backpacks.chosen(store.settings);
        if (bp == null) return I18n.get("tooltip.vhtoolforge.collect_no_backpack");
        return I18n.get("tooltip.vhtoolforge.collect", bp.stack().getHoverName().getString(), Backpacks.slotName(bp.slot()));
    }

    /** Draws the collector status, or the latest toast, beside the buttons, wrapped to the available space. */
    static void drawStatus(ScreenEvent.DrawScreenEvent.Post e, AbstractContainerScreen<?> acs) {
        String msg = Collector.running() ? Collector.status() : Toast.message();
        if (msg.isEmpty()) return;
        Rect2i area = PLACED.get(e.getScreen());
        if (area == null) return;
        Minecraft mc = Minecraft.getInstance();
        int x = area.getX();
        int maxWidth;
        if (acs.width - x - 2 >= WIDTH) {
            maxWidth = Math.max(WIDTH, acs.width - x - 2);
        } else {
            maxWidth = Math.max(COMPACT_WIDTH, Math.min(WIDTH, acs.width - 4));
            x = Math.min(x, Math.max(2, acs.width - 2 - maxWidth));
        }
        List<FormattedCharSequence> lines = mc.font.split(new TextComponent(msg), maxWidth);
        int lineH = mc.font.lineHeight + 1;
        int totalH = lines.size() * lineH;
        int y = area.getY() + area.getHeight() + MARGIN;
        if (y + totalH > acs.height - 2 && area.getY() - MARGIN - totalH >= 2) {
            y = area.getY() - MARGIN - totalH;
        }
        for (FormattedCharSequence line : lines) {
            mc.font.drawShadow(e.getPoseStack(), line, x, y, ChatFormatting.YELLOW.getColor());
            y += lineH;
        }
    }

    private StorageButtons() {}
}
