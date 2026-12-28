package dev.hoyin1600p.vhtoolforge.collect;

import dev.hoyin1600p.vhtoolforge.model.Jewel;

import java.util.ArrayList;
import java.util.List;

/** Tracks recently committed and pending-swap batches for late bounce-back and swap recovery. */
final class CommitState {
    private final List<Jewel> lastCommittedBatch = new ArrayList<>();
    private String lastCommittedFingerprint;
    private String lastCommittedExactKey;
    private int lastDepositBpSlot = -1;

    private final List<Jewel> pendingSwapBatch = new ArrayList<>();
    private String pendingSwapFingerprint;
    private String pendingSwapExactKey;
    private int pendingSwapBpSlot = -1;

    void clearAll() {
        clearLastCommitted();
        clearPendingSwap();
    }

    void clearLastCommitted() {
        lastCommittedBatch.clear();
        lastCommittedFingerprint = null;
        lastCommittedExactKey = null;
        lastDepositBpSlot = -1;
    }

    void clearPendingSwap() {
        pendingSwapBatch.clear();
        pendingSwapFingerprint = null;
        pendingSwapExactKey = null;
        pendingSwapBpSlot = -1;
    }

    boolean hasLastCommitted() {
        return !lastCommittedBatch.isEmpty();
    }

    boolean hasPendingSwap() {
        return !pendingSwapBatch.isEmpty();
    }

    int lastCommittedSize() {
        return lastCommittedBatch.size();
    }

    String lastCommittedFingerprint() {
        return lastCommittedFingerprint;
    }

    String lastCommittedExactKey() {
        return lastCommittedExactKey;
    }

    int lastDepositBpSlot() {
        return lastDepositBpSlot;
    }

    int pendingSwapSize() {
        return pendingSwapBatch.size();
    }

    String pendingSwapFingerprint() {
        return pendingSwapFingerprint;
    }

    String pendingSwapExactKey() {
        return pendingSwapExactKey;
    }

    int pendingSwapBpSlot() {
        return pendingSwapBpSlot;
    }

    void recordCommitted(List<Jewel> batch, String fingerprint, String exactKey, int bpSlot) {
        lastCommittedBatch.clear();
        lastCommittedBatch.addAll(batch);
        lastCommittedFingerprint = fingerprint;
        lastCommittedExactKey = exactKey;
        lastDepositBpSlot = bpSlot;
    }

    /** Moves lastCommitted into pendingSwap if the next pull shares the same fingerprint. */
    void promoteToPendingIfMatches(Jewel current, CollectEngine.Host host) {
        if (lastCommittedBatch.isEmpty()
                || lastCommittedFingerprint == null
                || current == null
                || !lastCommittedFingerprint.equals(host.fingerprintOf(current))) {
            return;
        }
        pendingSwapBatch.clear();
        pendingSwapBatch.addAll(lastCommittedBatch);
        pendingSwapFingerprint = lastCommittedFingerprint;
        pendingSwapExactKey = lastCommittedExactKey;
        pendingSwapBpSlot = lastDepositBpSlot;
        clearLastCommitted();
    }

    boolean matchesLastFingerprint(Jewel current, CollectEngine.Host host) {
        return !lastCommittedBatch.isEmpty()
                && lastCommittedFingerprint != null
                && lastCommittedFingerprint.equals(host.fingerprintOf(current));
    }

    boolean isLateSwapOnBackpack(CollectEngine.Host host) {
        return isSwapOnBackpack(lastCommittedBatch, lastCommittedFingerprint, lastCommittedExactKey,
                lastDepositBpSlot, host);
    }

    boolean isPendingSwapOnBackpack(CollectEngine.Host host) {
        return isSwapOnBackpack(pendingSwapBatch, pendingSwapFingerprint, pendingSwapExactKey,
                pendingSwapBpSlot, host);
    }

    private static boolean isSwapOnBackpack(List<Jewel> batch, String fp, String exactKey,
                                            int bpSlot, CollectEngine.Host host) {
        if (batch.isEmpty()
                || fp == null
                || !host.isCursorBackpack()
                || host.cursorCount() != 1
                || !host.isValidSlot(bpSlot)
                || host.slotCount(bpSlot) != batch.size()) {
            return false;
        }
        return exactKey != null
                ? host.slotMatchesExactKey(bpSlot, exactKey)
                : host.slotMatchesJewel(bpSlot, fp);
    }

    boolean matchesLastCommittedExact(CollectEngine.Host host) {
        if (lastCommittedBatch.isEmpty()
                || lastCommittedFingerprint == null
                || !host.isCursorJewel()
                || !lastCommittedFingerprint.equals(host.cursorFingerprint())) {
            return false;
        }
        return lastCommittedExactKey == null || lastCommittedExactKey.equals(host.cursorExactKey());
    }

    boolean isPendingBounceBack(Jewel current, String dispatchedExactKey, CollectEngine.Host host) {
        String expectedArrivedKey = dispatchedExactKey != null ? dispatchedExactKey : host.exactKeyOf(current);
        return !pendingSwapBatch.isEmpty()
                && pendingSwapFingerprint != null
                && pendingSwapExactKey != null
                && host.isCursorJewel()
                && pendingSwapFingerprint.equals(host.cursorFingerprint())
                && pendingSwapExactKey.equals(host.cursorExactKey())
                && current != null
                && !pendingSwapExactKey.equals(expectedArrivedKey);
    }

    List<Jewel> takeLastCommittedRollback(int maxCount) {
        return takeRollback(lastCommittedBatch, maxCount, this::clearLastCommitted);
    }

    List<Jewel> takePendingSwapRollback(int maxCount) {
        return takeRollback(pendingSwapBatch, maxCount, this::clearPendingSwap);
    }

    private static List<Jewel> takeRollback(List<Jewel> batch, int maxCount, Runnable clearer) {
        if (batch.isEmpty()) return List.of();
        int rollbackCount = Math.max(0, Math.min(batch.size(), maxCount));
        if (rollbackCount <= 0) return List.of();
        int start = batch.size() - rollbackCount;
        List<Jewel> toRollback = new ArrayList<>(batch.subList(start, batch.size()));
        clearer.run();
        return toRollback;
    }
}
