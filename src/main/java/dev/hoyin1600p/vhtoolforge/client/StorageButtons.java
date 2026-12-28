package dev.hoyin1600p.vhtoolforge.client;

import dev.hoyin1600p.vhtoolforge.VHToolForge;
import dev.hoyin1600p.vhtoolforge.collect.Backpacks;
import dev.hoyin1600p.vhtoolforge.collect.Collector;
import dev.hoyin1600p.vhtoolforge.data.Store;
import dev.hoyin1600p.vhtoolforge.gui.ToolStacks;
import dev.hoyin1600p.vhtoolforge.model.Settings;
import dev.hoyin1600p.vhtoolforge.plan.Planner;
import dev.hoyin1600p.vhtoolforge.plan.SolveRunner;
import dev.hoyin1600p.vhtoolforge.scan.Scanner;
import dev.hoyin1600p.vhtoolforge.solve.Solver;
import dev.hoyin1600p.vhtoolforge.util.Text;
import dev.hoyin1600p.vhtoolforge.util.Toast;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraft.util.FormattedCharSequence;
import net.minecraftforge.client.event.ScreenEvent;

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

import static dev.hoyin1600p.vhtoolforge.client.StorageButtonLayout.COMPACT_WIDTH;
import static dev.hoyin1600p.vhtoolforge.client.StorageButtonLayout.GAP;
import static dev.hoyin1600p.vhtoolforge.client.StorageButtonLayout.HEIGHT;
import static dev.hoyin1600p.vhtoolforge.client.StorageButtonLayout.MARGIN;
import static dev.hoyin1600p.vhtoolforge.client.StorageButtonLayout.WIDTH;

/**
 * The Scan and Collect buttons, stacked beside a storage screen (right side, or left when there is no room),
 * and the status line drawn under them.
 */
public final class StorageButtons {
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
        Rect2i area = StorageButtonLayout.place(acs, e.getListenersList(), WIDTH);
        if (area == null) {
            area = StorageButtonLayout.place(acs, e.getListenersList(), COMPACT_WIDTH);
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
        Screen current = Minecraft.getInstance().screen;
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
        if (pendingSolve.isDone()) handleFinishedSolve(targetScreen, acs, scan);
    }

    private static void handleFinishedSolve(Screen targetScreen, AbstractContainerScreen<?> acs, Button scan) {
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
            Toast.show(SolveRunner.describeError(e));
            return;
        }
        clearPendingSolve();
        if (scan != null) scan.active = !Collector.running();
        applyFinishedPlan(targetScreen, acs, expectedStore, snap, rev, r);
    }

    private static void applyFinishedPlan(Screen targetScreen, AbstractContainerScreen<?> acs,
                                          Store expectedStore, Settings snap, long rev, Solver.Result r) {
        Store store = Store.get();
        if (store != expectedStore || Collector.running() || store.revision() != rev) return;
        if (store.plan != null) {
            if (!store.isPlanOwnedBy(Store.activePlayerUuid())) {
                Toast.show(I18n.get(foreignPlanKey(store)));
                return;
            }
            startCollector(targetScreen);
            return;
        }
        if (!validateCollectPreconditions(targetScreen, acs, store)) return;
        if (!validateSolvedPlan(snap, r)) return;
        store.lockPlan(r.selected);
        startCollector(targetScreen);
    }

    private static boolean validateCollectPreconditions(Screen screen, AbstractContainerScreen<?> acs, Store store) {
        Backpacks.Found bp = Backpacks.chosen(store.settings);
        if (bp == null) {
            Toast.show(I18n.get("message.vhtoolforge.no_backpack"));
            return false;
        }
        if (Collector.isOpenBackpackTarget(screen, bp)) {
            Toast.show(I18n.get("message.vhtoolforge.stopped_same_backpack"));
            return false;
        }
        if (!acs.getMenu().getCarried().isEmpty()) {
            Toast.show(I18n.get("message.vhtoolforge.empty_cursor"));
            return false;
        }
        return true;
    }

    private static boolean validateSolvedPlan(Settings snap, Solver.Result r) {
        if (r == null || r.selected.isEmpty()) {
            Toast.show(I18n.get("message.vhtoolforge.plan_empty"));
            return false;
        }
        if (r.over) {
            Toast.show(I18n.get("message.vhtoolforge.plan_over_capacity"));
            return false;
        }
        if (!r.missing.isEmpty()) {
            Toast.show(I18n.get("tooltip.vhtoolforge.lock_missing_flags"));
            return false;
        }
        try {
            ToolStacks.BuildResult built = ToolStacks.builtChecked(snap, r.selected, true);
            if (built.refused() > 0) {
                Toast.show(I18n.get("message.vhtoolforge.plan_refused", built.refused()));
                return false;
            }
        } catch (Exception | LinkageError e) {
            VHToolForge.LOG.error("Collect preview validation failed", e);
            Toast.show(SolveRunner.describeError(e));
            return false;
        }
        return true;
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

    /** Screen areas the buttons cover on the given screen, so item-list overlays can keep clear of them. */
    public static List<Rect2i> areas(Screen screen) {
        Rect2i r = PLACED.get(screen);
        if (r == null || !Store.get().settings.showStorageButtons) return List.of();
        return List.of(r);
    }

    private static Button scanButton(Screen screen, int x, int y, int width, boolean compact) {
        String label = compact ? "S" : I18n.get("gui.vhtoolforge.storage.scan");
        return new SwallowingButton(screen, x, y, width, HEIGHT, label, b -> onScanPressed(screen),
                (b, pose, mx, my) -> screen.renderTooltip(pose, new TranslatableComponent("tooltip.vhtoolforge.scan"), mx, my),
                null);
    }

    private static void onScanPressed(Screen screen) {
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
    }

    private static Button collectButton(Screen screen, int x, int y, int width, boolean compact) {
        String label = compact ? "C" : I18n.get("gui.vhtoolforge.storage.collect");
        return new SwallowingButton(screen, x, y, width, HEIGHT, label, b -> onCollectPressed(screen),
                (b, pose, mx, my) -> screen.renderTooltip(pose, new TextComponent(collectHint()), mx, my),
                () -> collectMessage(screen, compact));
    }

    private static void onCollectPressed(Screen screen) {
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
            launchAsyncCollectPlan(screen, store);
            return;
        }
        if (!store.isPlanOwnedBy(Store.activePlayerUuid())) {
            Toast.show(I18n.get(foreignPlanKey(store)));
            return;
        }
        startCollector(screen);
    }

    private static void launchAsyncCollectPlan(Screen screen, Store store) {
        if (Scanner.sourceFor(screen) == null || !(screen instanceof AbstractContainerScreen<?> acs)) {
            Toast.show(I18n.get("message.vhtoolforge.not_a_storage"));
            return;
        }
        if (!validateCollectPreconditions(screen, acs, store)) return;
        try {
            Settings snap = SolveRunner.snapshot(store.settings);
            Solver.Input in = Planner.input(store);
            pendingScreen = new WeakReference<>(screen);
            pendingStore = store;
            pendingSettings = snap;
            pendingRevision = store.revision();
            pendingSolve = SolveRunner.runAsync(in);
            Button scan = activeScanButton.get();
            if (scan != null) scan.active = false;
            Toast.show(I18n.get("message.vhtoolforge.planning"));
        } catch (Exception | LinkageError ex) {
            VHToolForge.LOG.error("Collect planner failed to start", ex);
            clearPendingSolve();
            Toast.show(SolveRunner.describeError(ex));
        }
    }

    private static Component collectMessage(Screen screen, boolean compact) {
        boolean busy = (pendingSolve != null && pendingScreen.get() == screen) || Collector.running();
        if (compact) return new TextComponent(busy ? "…" : "C");
        if (pendingSolve != null && pendingScreen.get() == screen) {
            return new TextComponent(I18n.get("gui.vhtoolforge.storage.collecting"));
        }
        int n = Collector.pending(screen);
        return new TextComponent(Collector.running() ? I18n.get("gui.vhtoolforge.storage.collecting")
                : I18n.get("gui.vhtoolforge.storage.collect_count", n));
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
