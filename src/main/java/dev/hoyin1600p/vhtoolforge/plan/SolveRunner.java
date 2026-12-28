package dev.hoyin1600p.vhtoolforge.plan;

import dev.hoyin1600p.vhtoolforge.model.Settings;
import dev.hoyin1600p.vhtoolforge.solve.Solver;
import dev.hoyin1600p.vhtoolforge.util.JsonUtil;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Shared background solver executor, settings snapshotter, and error formatter. */
public final class SolveRunner {
    private static final ExecutorService SOLVER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "VH Tool Forge solver");
        t.setDaemon(true);
        return t;
    });

    /** Returns an isolated deep copy of {@code s} via JSON round-trip. */
    public static Settings snapshot(Settings s) {
        return JsonUtil.GSON.fromJson(JsonUtil.GSON.toJsonTree(s), Settings.class);
    }

    /** Runs {@link Solver#solve(Solver.Input)} on the shared single-threaded daemon executor. */
    public static CompletableFuture<Solver.Result> runAsync(Solver.Input input) {
        return CompletableFuture.supplyAsync(() -> Solver.solve(input), SOLVER);
    }

    /** Returns a concise user-facing error message, unwrapping {@link ExecutionException}. */
    public static String describeError(Throwable e) {
        if (e == null) return "";
        Throwable cause = e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e;
        String msg = cause.getMessage();
        return msg != null && !msg.isBlank() ? msg : cause.getClass().getSimpleName();
    }

    /**
     * Restores the interrupt flag when {@code e} is an {@link InterruptedException} and returns a
     * concise user-facing error message, unwrapping {@link ExecutionException}.
     */
    public static String unwrapFailure(Throwable e) {
        if (e instanceof InterruptedException) Thread.currentThread().interrupt();
        return describeError(e);
    }

    private SolveRunner() {}
}
