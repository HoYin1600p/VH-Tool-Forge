package dev.hoyin1600p.vhtoolforge.collect;

import dev.hoyin1600p.vhtoolforge.model.Jewel;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Pure-Java collection state machine shared by {@link Collector} and unit tests.
 * Enforces cursor exact-tag/fingerprint identity &amp; count revalidation, slot bounds/content
 * validation, verified swap-on-full recovery, latency-scaled confirmation with late bounce-back
 * rollback, and bounded per-phase retry budgets.
 */
public final class CollectEngine {
    public enum Phase {
        PULL, WAIT_CURSOR, RETURN_EXCESS, SPLIT_DROP, SPLIT_RETURN, SPLIT_PICKUP,
        DEPOSIT, WAIT_EMPTY, RESTORE_VERIFY, PUT_BACK, SETTLE_BEFORE_PULL, FINAL_SETTLE
    }

    public enum StopReason {
        DONE,
        SCREEN_CLOSED,
        DEPOSIT_UNCERTAIN,
        CURSOR_BUSY,
        UNPLANNED,
        PUT_BACK_FAILED,
        NO_BACKPACK,
        SAME_BACKPACK,
        NO_SAFE_SPACE,
        CLICK_FAILED,
        BACKPACK_FULL,
        BACKPACK_SWAP,
        BACKPACK_SWAP_UNVERIFIED,
        CURSOR_TAMPERED,
        PHASE_STALLED,
        SLOT_REJECTED
    }

    /** Bridge to the active container screen/menu or a simulated test harness. */
    public interface Host {
        boolean isCursorEmpty();
        int cursorCount();
        boolean isCursorJewel();
        boolean isCursorBackpack();
        String cursorFingerprint();
        boolean cursorMatchesExact(Jewel j);

        /** Exact item tag identity (e.g. raw SNBT) for preventing same-fingerprint variant swaps. */
        default String cursorExactKey() {
            return cursorFingerprint();
        }

        /** Result of pulling a jewel from a container slot, carrying its slot index and optional exact SNBT key. */
        record ContainerPull(int slot, String exactKey) {}

        boolean isContainerSource();
        int pullFromContainer(Jewel j);

        /**
         * Pulls a jewel from a container slot and returns its slot index and exact SNBT key
         * (empty string if dispatched without NBT), or {@code null} if not found/failed.
         */
        default ContainerPull pullFromContainerKey(Jewel j) {
            int slot = pullFromContainer(j);
            return slot >= 0 ? new ContainerPull(slot, null) : null;
        }
        boolean pullFromNetwork(Jewel j);
        /**
         * Pulls a jewel from an AE2/RS network and returns the exact SNBT key of the entry actually
         * dispatched (empty string if dispatched without NBT), or {@code null} if not found/failed.
         */
        default String pullFromNetworkKey(Jewel j) {
            return pullFromNetwork(j) ? exactKeyOf(j) : null;
        }
        boolean putBackToNetwork();

        int findTempSlot(int minCapacity, int pulledSlot, int backpackSlot);
        String slotLabel(int slot);
        int backpackSlot();
        boolean isSlotBackpack(int slot);
        default boolean isSameBackpack() {
            return false;
        }

        boolean isValidSlot(int slot);
        boolean isSlotEmpty(int slot);
        int slotCount(int slot);
        int slotMaxStackForCursor(int slot);
        boolean canSlotPlaceCursor(int slot);
        boolean slotMatchesJewel(int slot, String expectedFingerprint);

        /** True when {@code slot} has enough remaining capacity to accept the entire cursor stack back. */
        default boolean canReturnCursorFully(int slot) {
            return isValidSlot(slot) && canSlotPlaceCursor(slot)
                    && (isSlotEmpty(slot)
                            ? slotMaxStackForCursor(slot) >= cursorCount()
                            : (slotMaxStackForCursor(slot) - slotCount(slot)) >= cursorCount());
        }

        /** Optional warning hook when aborting with an unreturned jewel still on the cursor. */
        default void onWarn(String message) {}

        /** Exact item tag check for an occupied slot, preventing same-fingerprint variant mixing. */
        default boolean slotMatchesExactKey(int slot, String expectedExactKey) {
            return slotMatchesJewel(slot, expectedExactKey);
        }

        void rightClick(int slot);
        void leftClick(int slot);

        default String exactKeyOf(Jewel j) {
            return j == null ? null : (j.snbt != null ? j.snbt : fingerprintOf(j));
        }

        default boolean hasSafeSpaceFor(Jewel j) {
            return true;
        }

        /** True when at least two empty main inventory slots exist so SPLIT_DROP preserves a recovery slot. */
        default boolean hasTwoEmptyMainSlots() {
            return true;
        }

        default int confirmTicks() {
            return CONFIRM_TICKS;
        }

        String fingerprintOf(Jewel j);
        void onCollected(List<Jewel> collected);
        /** Called when screen close/disconnect interrupts an unconfirmed WAIT_EMPTY deposit. */
        default void onDepositUncertain(List<Jewel> batch) {}
        void rollbackLastBatch(List<Jewel> batch);
        void onMismatch(Jewel expected);
        default void onNextJewel(int indexOneBased) {}
        void onStop(StopReason reason, String parkedSlotLabel, int moved, int missing, int returned);
    }

    public static final int TIMEOUT = 60;
    public static final int GAP = 3;
    public static final int MAX_PHASE_ATTEMPTS = 10;
    public static final int CONFIRM_TICKS = 4;

    private final Host host;
    private final Deque<Jewel> queue = new ArrayDeque<>();
    private final List<Jewel> depositing = new ArrayList<>();
    private final List<Jewel> lastCommittedBatch = new ArrayList<>();
    private final List<Jewel> pendingSwapBatch = new ArrayList<>();

    private boolean running;
    private Jewel current;
    private Phase phase;
    private int timer;
    private int phaseAttempts;
    private boolean clickInFlight;
    private int emptyConfirmTicks;

    private int pulledSlot = -1;
    private int tempSlot = -1;
    private String tempSlotLabel;
    private int tempParkedCount;

    private String expectedFingerprint;
    private String expectedExactKey;
    private String dispatchedExactKey;
    private int expectedCount;
    private int targetDropCount;
    private int depositBpSlot = -1;
    private int depositStartCount;
    private boolean swapRestoreAttempted;
    private boolean stopNoSpaceAfterPutBack;

    private String lastCommittedFingerprint;
    private String lastCommittedExactKey;
    private int lastDepositBpSlot = -1;

    private String pendingSwapFingerprint;
    private String pendingSwapExactKey;
    private int pendingSwapBpSlot = -1;

    private int restoreBpSlot = -1;
    private int restoreExpectedCount;
    private String restoreExpectedFingerprint;
    private String restoreExpectedExactKey;

    private int moved;
    private int missing;
    private int returned;
    private int uncertainDepositCount;
    private int lastUncertainDepositCount;

    public CollectEngine(Host host) {
        this.host = host;
    }

    public boolean running() {
        return running;
    }

    public Phase phase() {
        return phase;
    }

    public int moved() {
        return moved;
    }

    public int missing() {
        return missing;
    }

    public int returned() {
        return returned;
    }

    /** Number of jewels whose deposit was in flight when the screen closed unexpectedly. */
    public int lastUncertainDepositCount() {
        return lastUncertainDepositCount;
    }

    /** Human-readable label of the inventory slot holding parked jewels, or null if none are parked. */
    public String parkedSlotLabel() {
        if (tempSlot < 0) return null;
        boolean parked = tempParkedCount > 0
                || (phase == Phase.SPLIT_DROP && clickInFlight)
                || phase == Phase.SPLIT_RETURN
                || (phase == Phase.SPLIT_PICKUP && host.isCursorEmpty());
        return parked ? tempSlotLabel : null;
    }

    public void start(List<Jewel> items) {
        reset();
        lastUncertainDepositCount = 0;
        queue.addAll(items);
        running = true;
        next();
    }

    public void reset() {
        running = false;
        queue.clear();
        depositing.clear();
        clearLastCommitted();
        clearPendingSwap();
        current = null;
        phase = null;
        timer = 0;
        phaseAttempts = 0;
        clickInFlight = false;
        emptyConfirmTicks = 0;
        pulledSlot = -1;
        tempSlot = -1;
        tempSlotLabel = null;
        tempParkedCount = 0;
        expectedFingerprint = null;
        expectedExactKey = null;
        dispatchedExactKey = null;
        expectedCount = 0;
        targetDropCount = 0;
        depositBpSlot = -1;
        depositStartCount = 0;
        swapRestoreAttempted = false;
        stopNoSpaceAfterPutBack = false;
        restoreBpSlot = -1;
        restoreExpectedCount = 0;
        restoreExpectedFingerprint = null;
        restoreExpectedExactKey = null;
        moved = 0;
        missing = 0;
        returned = 0;
        uncertainDepositCount = 0;
    }

    private void clearLastCommitted() {
        lastCommittedBatch.clear();
        lastCommittedFingerprint = null;
        lastCommittedExactKey = null;
        lastDepositBpSlot = -1;
    }

    private void clearPendingSwap() {
        pendingSwapBatch.clear();
        pendingSwapFingerprint = null;
        pendingSwapExactKey = null;
        pendingSwapBpSlot = -1;
    }

    private boolean recordUncertainDeposit() {
        if (phase == Phase.WAIT_EMPTY && !depositing.isEmpty()) {
            List<Jewel> batch = new ArrayList<>(depositing);
            uncertainDepositCount = batch.size();
            lastUncertainDepositCount = uncertainDepositCount;
            depositing.clear();
            host.onDepositUncertain(batch);
            return true;
        }
        return false;
    }

    public void abortScreenClosed() {
        if (!running) return;
        if (recordUncertainDeposit()) {
            stop(StopReason.DEPOSIT_UNCERTAIN);
            return;
        }
        stop(StopReason.SCREEN_CLOSED);
    }

    public void abortDisconnect() {
        if (!running) return;
        if (recordUncertainDeposit()) {
            stop(StopReason.DEPOSIT_UNCERTAIN);
            return;
        }
        reset();
    }

    public void abortClickFailed() {
        if (!running) return;
        stop(StopReason.CLICK_FAILED);
    }

    public void tick() {
        if (!running) return;
        if (phase == Phase.PULL && !host.isCursorEmpty()) {
            handleUnexpectedCursorAfterCommit();
            return;
        }
        if (timer > 0 && (phase == Phase.PULL || phase == Phase.DEPOSIT || phase == Phase.RETURN_EXCESS
                || phase == Phase.SPLIT_DROP || phase == Phase.SPLIT_RETURN || phase == Phase.SPLIT_PICKUP)) {
            timer--;
            return;
        }
        switch (phase) {
            case PULL -> pull();
            case WAIT_CURSOR -> waitCursor();
            case RETURN_EXCESS -> returnExcess();
            case SPLIT_DROP -> splitDrop();
            case SPLIT_RETURN -> splitReturn();
            case SPLIT_PICKUP -> splitPickup();
            case PUT_BACK -> putBack();
            case DEPOSIT -> deposit();
            case WAIT_EMPTY -> waitEmpty();
            case RESTORE_VERIFY -> restoreVerify();
            case SETTLE_BEFORE_PULL -> settleBeforePull();
            case FINAL_SETTLE -> finalSettle();
        }
    }

    private void enter(Phase next, int ticks) {
        phase = next;
        timer = ticks;
        phaseAttempts = 0;
        clickInFlight = false;
        emptyConfirmTicks = 0;
    }

    private void next() {
        current = queue.poll();
        if (current == null) {
            if (!lastCommittedBatch.isEmpty()) {
                enter(Phase.FINAL_SETTLE, GAP);
            } else {
                stop(StopReason.DONE);
            }
            return;
        }
        if (!lastCommittedBatch.isEmpty()
                && lastCommittedFingerprint != null
                && lastCommittedFingerprint.equals(host.fingerprintOf(current))) {
            enter(Phase.SETTLE_BEFORE_PULL, Math.max(CONFIRM_TICKS, host.confirmTicks()));
            return;
        }
        enter(Phase.PULL, GAP);
        host.onNextJewel(moved + 1);
    }

    private void settleBeforePull() {
        if (!host.isCursorEmpty()) {
            handleUnexpectedCursorAfterCommit();
            return;
        }
        if (--timer <= 0) {
            // Keep lastCommittedBatch alive until pull() actually dispatches and succeeds,
            // so a late bounce/swap right before dispatch is still caught.
            host.onNextJewel(moved + 1);
            pull();
        }
    }

    private void skipMissing() {
        missing++;
        next();
    }

    private void stop(StopReason reason) {
        String parked = parkedSlotLabel();
        int totalMoved = moved;
        int totalMissing = missing;
        int totalReturned = returned;
        reset();
        host.onStop(reason, parked, totalMoved, totalMissing, totalReturned);
    }

    private void startRestoreVerify(int bpSlot, String expectedFp, String expectedExact, int expectedCnt,
                                    boolean isLateSwap, boolean fromPendingSwap) {
        swapRestoreAttempted = true;
        restoreBpSlot = bpSlot;
        restoreExpectedFingerprint = expectedFp;
        restoreExpectedExactKey = expectedExact;
        restoreExpectedCount = expectedCnt;
        if (isLateSwap) {
            if (fromPendingSwap && !pendingSwapBatch.isEmpty()) {
                List<Jewel> toRollback = new ArrayList<>(pendingSwapBatch);
                moved = Math.max(0, moved - toRollback.size());
                clearPendingSwap();
                host.rollbackLastBatch(toRollback);
            } else if (!lastCommittedBatch.isEmpty()) {
                // Roll back immediately upon detecting a confirmed late swap so screen close or
                // disconnect mid-RESTORE_VERIFY can never lose the rollback (and never double-rolls back).
                rollbackLastCommitted(lastCommittedBatch.size());
            }
        }
        host.leftClick(bpSlot);
        if (!running) return;
        enter(Phase.RESTORE_VERIFY, TIMEOUT);
    }

    private boolean isLateSwapOnBackpack() {
        if (lastCommittedBatch.isEmpty()
                || lastCommittedFingerprint == null
                || !host.isCursorBackpack()
                || host.cursorCount() != 1
                || !host.isValidSlot(lastDepositBpSlot)
                || host.slotCount(lastDepositBpSlot) != lastCommittedBatch.size()) {
            return false;
        }
        return lastCommittedExactKey != null
                ? host.slotMatchesExactKey(lastDepositBpSlot, lastCommittedExactKey)
                : host.slotMatchesJewel(lastDepositBpSlot, lastCommittedFingerprint);
    }

    private boolean isPendingSwapOnBackpack() {
        if (pendingSwapBatch.isEmpty()
                || pendingSwapFingerprint == null
                || !host.isCursorBackpack()
                || host.cursorCount() != 1
                || !host.isValidSlot(pendingSwapBpSlot)
                || host.slotCount(pendingSwapBpSlot) != pendingSwapBatch.size()) {
            return false;
        }
        return pendingSwapExactKey != null
                ? host.slotMatchesExactKey(pendingSwapBpSlot, pendingSwapExactKey)
                : host.slotMatchesJewel(pendingSwapBpSlot, pendingSwapFingerprint);
    }

    private boolean matchesLastCommittedExact() {
        if (lastCommittedBatch.isEmpty()
                || lastCommittedFingerprint == null
                || !host.isCursorJewel()
                || !lastCommittedFingerprint.equals(host.cursorFingerprint())) {
            return false;
        }
        return lastCommittedExactKey == null || lastCommittedExactKey.equals(host.cursorExactKey());
    }

    private void rollbackLastCommitted(int maxCount) {
        if (lastCommittedBatch.isEmpty()) return;
        int rollbackCount = Math.max(0, Math.min(lastCommittedBatch.size(), maxCount));
        if (rollbackCount <= 0) return;
        int start = lastCommittedBatch.size() - rollbackCount;
        List<Jewel> toRollback = new ArrayList<>(lastCommittedBatch.subList(start, lastCommittedBatch.size()));
        moved = Math.max(0, moved - toRollback.size());
        clearLastCommitted();
        host.rollbackLastBatch(toRollback);
    }

    private void rollbackPendingSwap(int maxCount) {
        if (pendingSwapBatch.isEmpty()) return;
        int rollbackCount = Math.max(0, Math.min(pendingSwapBatch.size(), maxCount));
        if (rollbackCount <= 0) return;
        int start = pendingSwapBatch.size() - rollbackCount;
        List<Jewel> toRollback = new ArrayList<>(pendingSwapBatch.subList(start, pendingSwapBatch.size()));
        moved = Math.max(0, moved - toRollback.size());
        clearPendingSwap();
        host.rollbackLastBatch(toRollback);
    }

    private void handleUnexpectedCursorAfterCommit() {
        if (isLateSwapOnBackpack()) {
            startRestoreVerify(lastDepositBpSlot, lastCommittedFingerprint, lastCommittedExactKey,
                    lastCommittedBatch.size(), true, false);
            return;
        }
        if (matchesLastCommittedExact()
                && host.cursorCount() > 0
                && host.cursorCount() <= lastCommittedBatch.size()) {
            rollbackLastCommitted(host.cursorCount());
            stop(StopReason.BACKPACK_FULL);
            return;
        }
        clearLastCommitted();
        stop(StopReason.CURSOR_BUSY);
    }

    private void pull() {
        if (!host.isCursorEmpty()) {
            handleUnexpectedCursorAfterCommit();
            return;
        }
        if (!host.hasSafeSpaceFor(current)) {
            stop(StopReason.NO_SAFE_SPACE);
            return;
        }
        if (host.isSameBackpack()) {
            stop(StopReason.SAME_BACKPACK);
            return;
        }
        pulledSlot = -1;
        tempSlot = -1;
        tempSlotLabel = null;
        tempParkedCount = 0;
        expectedFingerprint = null;
        expectedExactKey = null;
        dispatchedExactKey = null;
        expectedCount = 0;
        depositBpSlot = -1;
        swapRestoreAttempted = false;
        depositing.clear();

        boolean ok;
        if (host.isContainerSource()) {
            Host.ContainerPull cp = host.pullFromContainerKey(current);
            if (cp != null && cp.slot() >= 0) {
                pulledSlot = cp.slot();
                ok = true;
                dispatchedExactKey = (cp.exactKey() != null && !cp.exactKey().isEmpty()) ? cp.exactKey() : null;
            } else {
                pulledSlot = -1;
                ok = false;
            }
        } else {
            String key = host.pullFromNetworkKey(current);
            ok = key != null;
            dispatchedExactKey = (ok && !key.isEmpty()) ? key : null;
        }
        if (!running) return;
        if (!ok) {
            skipMissing();
            return;
        }
        // If current shares lastCommittedFingerprint, SETTLE_BEFORE_PULL already waited out
        // confirmTicks with cursor empty, so clear lastCommittedBatch once the pull succeeded.
        // Retain a separate pendingSwapCheck through WAIT_CURSOR for both container and network
        // sources so a delayed exact backpack swap arriving after dispatch is caught and restored.
        if (!lastCommittedBatch.isEmpty()
                && lastCommittedFingerprint != null
                && current != null
                && lastCommittedFingerprint.equals(host.fingerprintOf(current))) {
            pendingSwapBatch.clear();
            pendingSwapBatch.addAll(lastCommittedBatch);
            pendingSwapFingerprint = lastCommittedFingerprint;
            pendingSwapExactKey = lastCommittedExactKey;
            pendingSwapBpSlot = lastDepositBpSlot;
            clearLastCommitted();
        }
        enter(Phase.WAIT_CURSOR, TIMEOUT);
    }

    private void waitCursor() {
        if (host.isCursorEmpty()) {
            if (--timer <= 0) skipMissing();
            return;
        }
        if (isLateSwapOnBackpack()) {
            startRestoreVerify(lastDepositBpSlot, lastCommittedFingerprint, lastCommittedExactKey,
                    lastCommittedBatch.size(), true, false);
            return;
        }
        if (isPendingSwapOnBackpack()) {
            startRestoreVerify(pendingSwapBpSlot, pendingSwapFingerprint, pendingSwapExactKey,
                    pendingSwapBatch.size(), true, true);
            return;
        }
        // On same-fingerprint network pulls, compare pendingSwapExactKey against the entry
        // actually dispatched (dispatchedExactKey), so legitimate fingerprint-fallback pulls
        // (e.g. X1/X2 both pulling lean variant Y) are accepted without false rollbacks.
        String expectedArrivedKey = dispatchedExactKey != null ? dispatchedExactKey : host.exactKeyOf(current);
        if (!pendingSwapBatch.isEmpty()
                && pendingSwapFingerprint != null
                && pendingSwapExactKey != null
                && host.isCursorJewel()
                && pendingSwapFingerprint.equals(host.cursorFingerprint())
                && pendingSwapExactKey.equals(host.cursorExactKey())
                && current != null
                && !pendingSwapExactKey.equals(expectedArrivedKey)) {
            rollbackPendingSwap(Math.min(pendingSwapBatch.size(), Math.max(1, host.cursorCount())));
            stop(StopReason.BACKPACK_FULL);
            return;
        }
        // Different-fingerprint pulls keep lastCommittedBatch through WAIT_CURSOR, so any arrival
        // matching lastCommittedFingerprint AND lastCommittedExactKey is a late bounce-back.
        if (matchesLastCommittedExact()) {
            rollbackLastCommitted(Math.min(lastCommittedBatch.size(), Math.max(1, host.cursorCount())));
            stop(StopReason.BACKPACK_FULL);
            return;
        }

        clearLastCommitted();
        clearPendingSwap();

        List<Jewel> matched = plannedMatches();
        if (matched.isEmpty()) {
            host.onMismatch(current);
            if (host.isCursorJewel() && host.putBackToNetwork()) {
                enter(Phase.PUT_BACK, TIMEOUT);
            } else {
                stop(StopReason.UNPLANNED);
            }
            return;
        }

        String fp = host.cursorFingerprint();
        String exact = host.cursorExactKey();
        int count = host.cursorCount();
        if (fp == null || count <= 0) {
            stop(StopReason.CURSOR_TAMPERED);
            return;
        }
        if (count > matched.size() && pulledSlot < 0) {
            host.onMismatch(current);
            if (host.isCursorJewel() && host.putBackToNetwork()) {
                enter(Phase.PUT_BACK, TIMEOUT);
            } else {
                stop(StopReason.UNPLANNED);
            }
            return;
        }

        boolean matchedCurrent = matched.contains(current);
        for (Jewel m : matched) {
            if (m != current) queue.remove(m);
        }
        if (!matchedCurrent) queue.addLast(current);
        depositing.clear();
        depositing.addAll(matched);
        current = matched.get(0);

        expectedFingerprint = fp;
        expectedExactKey = exact;
        expectedCount = count;

        int have = expectedCount;
        int want = depositing.size();
        if (have <= want) {
            enter(Phase.DEPOSIT, GAP);
        } else {
            if (!host.hasSafeSpaceFor(current)) {
                abortNoSafeSpaceHoldingJewel();
                return;
            }
            int bpSlot = host.backpackSlot();
            int excess = have - want;
            if (excess > want + 2 && host.hasTwoEmptyMainSlots()) {
                tempSlot = host.findTempSlot(want, pulledSlot, bpSlot);
                if (tempSlot >= 0) {
                    tempSlotLabel = host.slotLabel(tempSlot);
                    targetDropCount = have - want;
                    tempParkedCount = 0;
                    enter(Phase.SPLIT_DROP, GAP);
                    return;
                }
            }
            targetDropCount = want;
            enter(Phase.RETURN_EXCESS, GAP);
        }
    }

    private void returnExcess() {
        if (!validateDropStepCursor()) {
            stop(StopReason.CURSOR_TAMPERED);
            return;
        }
        if (expectedCount <= targetDropCount) {
            enter(Phase.DEPOSIT, GAP);
            return;
        }
        if (phaseAttempts >= MAX_PHASE_ATTEMPTS) {
            stop(StopReason.PHASE_STALLED);
            return;
        }
        if (!canPlaceCursorInSlot(pulledSlot)) {
            stop(StopReason.SLOT_REJECTED);
            return;
        }
        host.rightClick(pulledSlot);
        if (!running) return;
        clickInFlight = true;
        timer = GAP;
    }

    private void splitDrop() {
        int prevCount = expectedCount;
        if (!validateDropStepCursor()) {
            stop(StopReason.CURSOR_TAMPERED);
            return;
        }
        if (expectedCount < prevCount) {
            tempParkedCount += (prevCount - expectedCount);
        }
        if (expectedCount <= targetDropCount) {
            enter(Phase.SPLIT_RETURN, GAP);
            return;
        }
        if (phaseAttempts >= MAX_PHASE_ATTEMPTS) {
            stop(StopReason.PHASE_STALLED);
            return;
        }
        if (!canPlaceCursorInSlot(tempSlot)) {
            stop(StopReason.SLOT_REJECTED);
            return;
        }
        host.rightClick(tempSlot);
        if (!running) return;
        clickInFlight = true;
        timer = GAP;
    }

    private void splitReturn() {
        if (host.isCursorEmpty()) {
            if (!clickInFlight) {
                stop(StopReason.CURSOR_TAMPERED);
                return;
            }
            expectedCount = 0;
            enter(Phase.SPLIT_PICKUP, GAP);
            return;
        }
        if (!matchesExpectedCursor()) {
            stop(StopReason.CURSOR_TAMPERED);
            return;
        }
        int count = host.cursorCount();
        if (!clickInFlight) {
            if (count != expectedCount) {
                stop(StopReason.CURSOR_TAMPERED);
                return;
            }
        } else if (count < expectedCount) {
            expectedCount = count;
            phaseAttempts = 0;
            clickInFlight = false;
        } else if (count == expectedCount) {
            phaseAttempts++;
            clickInFlight = false;
        } else {
            stop(StopReason.CURSOR_TAMPERED);
            return;
        }

        if (phaseAttempts >= MAX_PHASE_ATTEMPTS) {
            stop(StopReason.PHASE_STALLED);
            return;
        }
        if (!canPlaceCursorInSlot(pulledSlot)) {
            stop(StopReason.SLOT_REJECTED);
            return;
        }
        host.leftClick(pulledSlot);
        if (!running) return;
        clickInFlight = true;
        timer = GAP;
    }

    private void splitPickup() {
        if (!host.isCursorEmpty()) {
            if (!clickInFlight || !matchesExpectedCursor() || host.cursorCount() != depositing.size()) {
                stop(StopReason.CURSOR_TAMPERED);
                return;
            }
            expectedCount = host.cursorCount();
            tempSlot = -1;
            tempSlotLabel = null;
            tempParkedCount = 0;
            enter(Phase.DEPOSIT, GAP);
            return;
        }
        if (clickInFlight) {
            phaseAttempts++;
            clickInFlight = false;
        }
        if (phaseAttempts >= MAX_PHASE_ATTEMPTS) {
            stop(StopReason.PHASE_STALLED);
            return;
        }
        if (!host.isValidSlot(tempSlot)
                || host.isSlotEmpty(tempSlot)
                || !slotMatchesExpected(tempSlot)
                || host.slotCount(tempSlot) != depositing.size()) {
            stop(StopReason.SLOT_REJECTED);
            return;
        }
        host.leftClick(tempSlot);
        if (!running) return;
        clickInFlight = true;
        timer = GAP;
    }

    private void putBack() {
        if (host.isCursorEmpty()) {
            if (stopNoSpaceAfterPutBack) {
                stop(StopReason.NO_SAFE_SPACE);
                return;
            }
            returned++;
            skipMissing();
        } else if (--timer <= 0) {
            if (stopNoSpaceAfterPutBack) {
                host.onWarn("Timed out returning " + host.cursorCount()
                        + " jewel(s) to storage after running out of safe inventory space");
                stop(StopReason.NO_SAFE_SPACE);
                return;
            }
            stop(StopReason.PUT_BACK_FAILED);
        }
    }

    private void abortNoSafeSpaceHoldingJewel() {
        if (!host.isCursorEmpty() && host.isCursorJewel()) {
            if (pulledSlot < 0) {
                if (host.putBackToNetwork()) {
                    stopNoSpaceAfterPutBack = true;
                    enter(Phase.PUT_BACK, TIMEOUT);
                    return;
                }
            } else if (canPlaceCursorInSlot(pulledSlot) && host.canReturnCursorFully(pulledSlot)) {
                host.leftClick(pulledSlot);
                if (!running) return;
                stopNoSpaceAfterPutBack = true;
                enter(Phase.PUT_BACK, TIMEOUT);
                return;
            }
            host.onWarn("Stopped for no safe inventory space with " + host.cursorCount()
                    + " jewel(s) still on cursor (return not confirmed)");
        }
        stop(StopReason.NO_SAFE_SPACE);
    }

    private void deposit() {
        if (host.isCursorEmpty() || !matchesExpectedCursor() || host.cursorCount() != expectedCount) {
            stop(StopReason.CURSOR_TAMPERED);
            return;
        }
        if (!host.hasSafeSpaceFor(current)) {
            abortNoSafeSpaceHoldingJewel();
            return;
        }
        if (host.isSameBackpack()) {
            stop(StopReason.SAME_BACKPACK);
            return;
        }
        int bpSlot = host.backpackSlot();
        if (bpSlot < 0 || !host.isSlotBackpack(bpSlot)) {
            stop(StopReason.NO_BACKPACK);
            return;
        }
        depositBpSlot = bpSlot;
        depositStartCount = expectedCount;
        swapRestoreAttempted = false;
        host.rightClick(bpSlot);
        if (!running) return;
        enter(Phase.WAIT_EMPTY, TIMEOUT);
    }

    private void waitEmpty() {
        int requiredConfirm = Math.max(CONFIRM_TICKS, host.confirmTicks());
        if (host.isCursorEmpty()) {
            if (++emptyConfirmTicks >= requiredConfirm) {
                commitDeposited(depositing.size(), true);
                next();
            }
            return;
        }
        emptyConfirmTicks = 0;
        if (!matchesExpectedCursor()) {
            if (isExactSwapOnBackpack()) {
                depositing.clear();
                startRestoreVerify(depositBpSlot, expectedFingerprint, expectedExactKey, depositStartCount, false, false);
                return;
            }
            depositing.clear();
            stop(StopReason.CURSOR_TAMPERED);
            return;
        }
        if (host.cursorCount() > depositStartCount) {
            depositing.clear();
            stop(StopReason.CURSOR_TAMPERED);
            return;
        }
        if (--timer <= 0) {
            int taken = Math.max(0, Math.min(depositing.size(), depositStartCount - host.cursorCount()));
            if (taken > 0) {
                commitDeposited(taken, false);
            } else {
                depositing.clear();
            }
            stop(StopReason.BACKPACK_FULL);
        }
    }

    private void restoreVerify() {
        boolean restored = host.isSlotBackpack(restoreBpSlot)
                && host.isCursorJewel()
                && restoreExpectedFingerprint != null
                && restoreExpectedFingerprint.equals(host.cursorFingerprint())
                && (restoreExpectedExactKey == null || restoreExpectedExactKey.equals(host.cursorExactKey()))
                && host.cursorCount() == restoreExpectedCount;
        if (restored) {
            if (++emptyConfirmTicks >= Math.max(CONFIRM_TICKS, host.confirmTicks())) {
                stop(StopReason.BACKPACK_SWAP);
            }
            return;
        }
        emptyConfirmTicks = 0;
        if (--timer <= 0) {
            stop(StopReason.BACKPACK_SWAP_UNVERIFIED);
        }
    }

    private void finalSettle() {
        if (!host.isCursorEmpty()) {
            handleUnexpectedCursorAfterCommit();
            return;
        }
        if (--timer <= 0) {
            clearLastCommitted();
            stop(StopReason.DONE);
        }
    }

    private boolean isExactSwapOnBackpack() {
        return !swapRestoreAttempted
                && host.isCursorBackpack()
                && host.cursorCount() == 1
                && host.isValidSlot(depositBpSlot)
                && slotMatchesExpected(depositBpSlot)
                && host.slotCount(depositBpSlot) == depositStartCount;
    }

    private boolean validateDropStepCursor() {
        if (host.isCursorEmpty() || !matchesExpectedCursor()) return false;
        int count = host.cursorCount();
        if (!clickInFlight) {
            return count == expectedCount;
        }
        clickInFlight = false;
        if (count == expectedCount - 1) {
            expectedCount = count;
            phaseAttempts = 0;
            return true;
        }
        if (count == expectedCount) {
            phaseAttempts++;
            return true;
        }
        return false;
    }

    private boolean matchesExpectedCursor() {
        if (expectedFingerprint == null || !host.isCursorJewel()) return false;
        if (!expectedFingerprint.equals(host.cursorFingerprint())) return false;
        return expectedExactKey == null || expectedExactKey.equals(host.cursorExactKey());
    }

    private boolean slotMatchesExpected(int slot) {
        if (expectedFingerprint == null || !host.slotMatchesJewel(slot, expectedFingerprint)) return false;
        return expectedExactKey == null || host.slotMatchesExactKey(slot, expectedExactKey);
    }

    private boolean canPlaceCursorInSlot(int slot) {
        if (!host.isValidSlot(slot) || !host.canSlotPlaceCursor(slot)) return false;
        if (host.isSlotEmpty(slot)) return host.slotMaxStackForCursor(slot) >= 1;
        return slotMatchesExpected(slot)
                && host.slotCount(slot) < host.slotMaxStackForCursor(slot);
    }

    private void commitDeposited(int count, boolean trackForLateBounce) {
        if (count <= 0) return;
        int n = Math.min(count, depositing.size());
        List<Jewel> batch = new ArrayList<>(depositing.subList(0, n));
        moved += n;
        depositing.clear();
        if (trackForLateBounce) {
            lastCommittedBatch.clear();
            lastCommittedBatch.addAll(batch);
            lastCommittedFingerprint = expectedFingerprint;
            lastCommittedExactKey = expectedExactKey;
            lastDepositBpSlot = depositBpSlot;
        } else {
            clearLastCommitted();
        }
        host.onCollected(batch);
    }

    private List<Jewel> plannedMatches() {
        List<Jewel> out = new ArrayList<>();
        if (!host.isCursorJewel()) return out;
        int max = Math.max(1, host.cursorCount());
        List<Jewel> candidates = new ArrayList<>(queue.size() + 1);
        candidates.add(current);
        candidates.addAll(queue);
        // Pass 1: reserve exact SNBT matches only.
        for (Jewel j : candidates) {
            if (out.size() >= max) break;
            if (host.cursorMatchesExact(j)) out.add(j);
        }
        // Pass 2: allow fingerprint fallback only when zero exact matches exist (and for one copy),
        // so surplus copies of variant A never claim variant B's planned queue entry.
        if (out.isEmpty()) {
            String fp = host.cursorFingerprint();
            if (fp != null) {
                for (Jewel j : candidates) {
                    if (fp.equals(host.fingerprintOf(j))) {
                        out.add(j);
                        break;
                    }
                }
            }
        }
        return out;
    }
}
