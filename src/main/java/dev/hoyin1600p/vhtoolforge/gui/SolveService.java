package dev.hoyin1600p.vhtoolforge.gui;

import com.google.gson.Gson;
import dev.hoyin1600p.vhtoolforge.VHToolForge;
import dev.hoyin1600p.vhtoolforge.data.Store;
import dev.hoyin1600p.vhtoolforge.model.Settings;
import dev.hoyin1600p.vhtoolforge.plan.Planner;
import dev.hoyin1600p.vhtoolforge.solve.Solver;
import net.minecraft.world.item.ItemStack;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Runs the solver off the render thread. Edits mark the plan dirty; each tick picks up a finished solve and,
 * if still dirty, starts the next one. Also keeps the two tool previews that depend on the latest result.
 */
final class SolveService {
    private static final Gson GSON = new Gson();
    private static final ExecutorService SOLVER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "VH Tool Forge solver");
        t.setDaemon(true);
        return t;
    });

    private final Store store;
    private Solver.Result result;
    private CompletableFuture<Solver.Result> pending;
    private boolean dirty = true;
    private long revision;
    private long pendingRevision;
    private long resultRevision = -1;
    private String errorMessage;
    private int refusedCount;
    private boolean previewValid;
    private String previewError;
    private Solver.Input pendingInput, solvedInput;
    private Settings pendingSettings, solvedSettings;
    private ItemStack enteredTool = ItemStack.EMPTY, builtTool = ItemStack.EMPTY;

    SolveService(Store store) {
        this.store = store;
    }

    void markDirty() {
        revision++;
        dirty = true;
    }

    /** True while a solve is running. */
    boolean isPending() {
        return pending != null;
    }

    /** True when the latest revision has finished solving without error. */
    public boolean isUpToDate() {
        return !dirty && pending == null && result != null && resultRevision == revision;
    }

    /** The last solver error message, or null when the last solve succeeded. */
    public String errorMessage() {
        return errorMessage;
    }

    /** How many planned jewels {@link ToolStacks#builtChecked} could not apply to the preview tool. */
    public int refusedCount() {
        return refusedCount;
    }

    /** True when the latest tool preview built cleanly without throwing. */
    public boolean isPreviewValid() {
        return previewValid;
    }

    /** Error message from the latest failed tool preview build, or null. */
    public String previewError() {
        return previewError;
    }

    Solver.Result result() {
        return result;
    }

    /** The input the current result was solved from, or null before the first result. */
    Solver.Input solvedInput() {
        return solvedInput;
    }

    ItemStack enteredTool() {
        return enteredTool;
    }

    ItemStack builtTool() {
        return builtTool;
    }

    void tick() {
        if (pending != null && pending.isDone()) {
            Solver.Result nextResult = null;
            Throwable err = null;
            try {
                nextResult = pending.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                err = e;
            } catch (ExecutionException | LinkageError | RuntimeException e) {
                err = e;
            }
            pending = null;
            if (pendingRevision == revision) {
                if (err != null) {
                    VHToolForge.LOG.error("Solver failed", err);
                    result = null;
                    solvedInput = null;
                    solvedSettings = null;
                    resultRevision = -1;
                    refusedCount = 0;
                    previewValid = false;
                    previewError = null;
                    errorMessage = messageOf(err);
                    enteredTool = ItemStack.EMPTY;
                    builtTool = ItemStack.EMPTY;
                } else {
                    result = nextResult;
                    solvedInput = pendingInput;
                    solvedSettings = pendingSettings;
                    resultRevision = pendingRevision;
                    errorMessage = null;
                    rebuildPreviews();
                }
            } else {
                if (err != null) VHToolForge.LOG.error("Solver failed", err);
                dirty = true;
            }
        }
        if (dirty && pending == null) {
            dirty = false;
            long rev = revision;
            try {
                Settings snap = snapshot(store.settings);
                Solver.Input in = Planner.input(store);
                pendingRevision = rev;
                pendingInput = in;
                pendingSettings = snap;
                errorMessage = null;
                pending = CompletableFuture.supplyAsync(() -> Solver.solve(in), SOLVER);
            } catch (Exception | LinkageError e) {
                VHToolForge.LOG.error("Solver failed", e);
                result = null;
                solvedInput = null;
                solvedSettings = null;
                resultRevision = -1;
                refusedCount = 0;
                previewValid = false;
                previewError = null;
                errorMessage = messageOf(e);
                enteredTool = ItemStack.EMPTY;
                builtTool = ItemStack.EMPTY;
            }
        }
    }

    private void rebuildPreviews() {
        Settings snap = solvedSettings != null ? solvedSettings : store.settings;
        refusedCount = 0;
        previewValid = false;
        previewError = null;
        try {
            enteredTool = ToolStacks.entered(snap);
            if (result == null) {
                builtTool = ItemStack.EMPTY;
            } else {
                ToolStacks.BuildResult built = ToolStacks.builtChecked(snap, result.selected, !result.over);
                builtTool = built.stack();
                refusedCount = built.refused();
            }
            previewValid = true;
        } catch (Exception | LinkageError e) {
            VHToolForge.LOG.error("Tool preview failed", e);
            previewValid = false;
            previewError = messageOf(e);
            enteredTool = ItemStack.EMPTY;
            builtTool = ItemStack.EMPTY;
        }
    }

    private static Settings snapshot(Settings s) {
        return GSON.fromJson(GSON.toJsonTree(s), Settings.class);
    }

    private static String messageOf(Throwable t) {
        Throwable cause = t instanceof ExecutionException && t.getCause() != null ? t.getCause() : t;
        String msg = cause.getMessage();
        return msg != null && !msg.isBlank() ? msg : cause.getClass().getSimpleName();
    }
}
