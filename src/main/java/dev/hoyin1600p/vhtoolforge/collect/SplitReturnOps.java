package dev.hoyin1600p.vhtoolforge.collect;

import dev.hoyin1600p.vhtoolforge.collect.CollectEngine.Host;
import dev.hoyin1600p.vhtoolforge.collect.CollectEngine.Phase;
import dev.hoyin1600p.vhtoolforge.collect.CollectEngine.StopReason;

/** Split, excess-return, temp-slot parking, and put-back phase logic for {@link CollectEngine}. */
final class SplitReturnOps {
    static String parkedSlotLabel(CollectEngine e) {
        if (e.tempSlot < 0) return null;
        boolean parked = e.tempParkedCount > 0
                || (e.phase == Phase.SPLIT_DROP && e.clickInFlight)
                || e.phase == Phase.SPLIT_RETURN
                || (e.phase == Phase.SPLIT_PICKUP && e.host.isCursorEmpty());
        return parked ? e.tempSlotLabel : null;
    }

    static void clearTemp(CollectEngine e) {
        e.tempSlot = -1;
        e.tempSlotLabel = null;
        e.tempParkedCount = 0;
    }

    static void prepareSplitOrReturn(CollectEngine e, int count, int want) {
        if (count <= want) {
            e.enter(Phase.DEPOSIT, CollectEngine.GAP);
            return;
        }
        if (!e.host.hasSafeSpaceFor(e.current)) {
            abortNoSafeSpaceHoldingJewel(e);
            return;
        }
        int excess = count - want;
        if (excess > want + 2 && e.host.hasTwoEmptyMainSlots()) {
            e.tempSlot = e.host.findTempSlot(want, e.pulledSlot, e.host.backpackSlot());
            if (e.tempSlot >= 0) {
                e.tempSlotLabel = e.host.slotLabel(e.tempSlot);
                e.targetDropCount = excess;
                e.tempParkedCount = 0;
                e.enter(Phase.SPLIT_DROP, CollectEngine.GAP);
                return;
            }
        }
        e.targetDropCount = want;
        e.enter(Phase.RETURN_EXCESS, CollectEngine.GAP);
    }

    static void returnExcess(CollectEngine e) {
        if (!validateDropStepCursor(e)) {
            e.stop(StopReason.CURSOR_TAMPERED);
            return;
        }
        if (e.expectedCount <= e.targetDropCount) {
            e.enter(Phase.DEPOSIT, CollectEngine.GAP);
            return;
        }
        if (e.phaseAttempts >= CollectEngine.MAX_PHASE_ATTEMPTS) {
            e.stop(StopReason.PHASE_STALLED);
            return;
        }
        if (!canPlaceCursorInSlot(e, e.pulledSlot)) {
            e.stop(StopReason.SLOT_REJECTED);
            return;
        }
        e.host.rightClick(e.pulledSlot);
        if (!e.running) return;
        e.clickInFlight = true;
        e.timer = CollectEngine.GAP;
    }

    static void splitDrop(CollectEngine e) {
        int prevCount = e.expectedCount;
        if (!validateDropStepCursor(e)) {
            e.stop(StopReason.CURSOR_TAMPERED);
            return;
        }
        if (e.expectedCount < prevCount) {
            e.tempParkedCount += (prevCount - e.expectedCount);
        }
        if (e.expectedCount <= e.targetDropCount) {
            e.enter(Phase.SPLIT_RETURN, CollectEngine.GAP);
            return;
        }
        if (e.phaseAttempts >= CollectEngine.MAX_PHASE_ATTEMPTS) {
            e.stop(StopReason.PHASE_STALLED);
            return;
        }
        if (!canPlaceCursorInSlot(e, e.tempSlot)) {
            e.stop(StopReason.SLOT_REJECTED);
            return;
        }
        e.host.rightClick(e.tempSlot);
        if (!e.running) return;
        e.clickInFlight = true;
        e.timer = CollectEngine.GAP;
    }

    static void splitReturn(CollectEngine e) {
        Host host = e.host;
        if (host.isCursorEmpty()) {
            if (!e.clickInFlight) {
                e.stop(StopReason.CURSOR_TAMPERED);
                return;
            }
            e.expectedCount = 0;
            e.enter(Phase.SPLIT_PICKUP, CollectEngine.GAP);
            return;
        }
        if (!advanceSplitReturnCursor(e, host)) return;
        if (e.phaseAttempts >= CollectEngine.MAX_PHASE_ATTEMPTS) {
            e.stop(StopReason.PHASE_STALLED);
            return;
        }
        if (!canPlaceCursorInSlot(e, e.pulledSlot)) {
            e.stop(StopReason.SLOT_REJECTED);
            return;
        }
        host.leftClick(e.pulledSlot);
        if (!e.running) return;
        e.clickInFlight = true;
        e.timer = CollectEngine.GAP;
    }

    private static boolean advanceSplitReturnCursor(CollectEngine e, Host host) {
        if (!e.matchesExpectedCursor()) {
            e.stop(StopReason.CURSOR_TAMPERED);
            return false;
        }
        int count = host.cursorCount();
        if (!e.clickInFlight) {
            if (count != e.expectedCount) {
                e.stop(StopReason.CURSOR_TAMPERED);
                return false;
            }
            return true;
        }
        e.clickInFlight = false;
        if (count < e.expectedCount) {
            e.expectedCount = count;
            e.phaseAttempts = 0;
            return true;
        }
        if (count == e.expectedCount) {
            e.phaseAttempts++;
            return true;
        }
        e.stop(StopReason.CURSOR_TAMPERED);
        return false;
    }

    static void splitPickup(CollectEngine e) {
        Host host = e.host;
        if (!host.isCursorEmpty()) {
            if (!e.clickInFlight || !e.matchesExpectedCursor() || host.cursorCount() != e.depositing.size()) {
                e.stop(StopReason.CURSOR_TAMPERED);
                return;
            }
            e.expectedCount = host.cursorCount();
            clearTemp(e);
            e.enter(Phase.DEPOSIT, CollectEngine.GAP);
            return;
        }
        if (e.clickInFlight) {
            e.phaseAttempts++;
            e.clickInFlight = false;
        }
        if (e.phaseAttempts >= CollectEngine.MAX_PHASE_ATTEMPTS) {
            e.stop(StopReason.PHASE_STALLED);
            return;
        }
        if (!host.isValidSlot(e.tempSlot)
                || host.isSlotEmpty(e.tempSlot)
                || !e.slotMatchesExpected(e.tempSlot)
                || host.slotCount(e.tempSlot) != e.depositing.size()) {
            e.stop(StopReason.SLOT_REJECTED);
            return;
        }
        host.leftClick(e.tempSlot);
        if (!e.running) return;
        e.clickInFlight = true;
        e.timer = CollectEngine.GAP;
    }

    static void putBack(CollectEngine e) {
        if (e.host.isCursorEmpty()) {
            if (e.stopNoSpaceAfterPutBack) {
                e.stop(StopReason.NO_SAFE_SPACE);
                return;
            }
            e.returned++;
            e.skipMissing();
        } else if (--e.timer <= 0) {
            if (e.stopNoSpaceAfterPutBack) {
                e.host.onWarn("Timed out returning " + e.host.cursorCount()
                        + " jewel(s) to storage after running out of safe inventory space");
                e.stop(StopReason.NO_SAFE_SPACE);
                return;
            }
            e.stop(StopReason.PUT_BACK_FAILED);
        }
    }

    static void abortNoSafeSpaceHoldingJewel(CollectEngine e) {
        Host host = e.host;
        if (!host.isCursorEmpty() && host.isCursorJewel()) {
            if (e.pulledSlot < 0) {
                if (host.putBackToNetwork()) {
                    e.stopNoSpaceAfterPutBack = true;
                    e.enter(Phase.PUT_BACK, CollectEngine.TIMEOUT);
                    return;
                }
            } else if (canPlaceCursorInSlot(e, e.pulledSlot) && host.canReturnCursorFully(e.pulledSlot)) {
                host.leftClick(e.pulledSlot);
                if (!e.running) return;
                e.stopNoSpaceAfterPutBack = true;
                e.enter(Phase.PUT_BACK, CollectEngine.TIMEOUT);
                return;
            }
            host.onWarn("Stopped for no safe inventory space with " + host.cursorCount()
                    + " jewel(s) still on cursor (return not confirmed)");
        }
        e.stop(StopReason.NO_SAFE_SPACE);
    }

    private static boolean validateDropStepCursor(CollectEngine e) {
        Host host = e.host;
        if (host.isCursorEmpty() || !e.matchesExpectedCursor()) return false;
        int count = host.cursorCount();
        if (!e.clickInFlight) {
            return count == e.expectedCount;
        }
        e.clickInFlight = false;
        if (count == e.expectedCount - 1) {
            e.expectedCount = count;
            e.phaseAttempts = 0;
            return true;
        }
        if (count == e.expectedCount) {
            e.phaseAttempts++;
            return true;
        }
        return false;
    }

    private static boolean canPlaceCursorInSlot(CollectEngine e, int slot) {
        Host host = e.host;
        if (!host.isValidSlot(slot) || !host.canSlotPlaceCursor(slot)) return false;
        if (host.isSlotEmpty(slot)) return host.slotMaxStackForCursor(slot) >= 1;
        return e.slotMatchesExpected(slot) && host.slotCount(slot) < host.slotMaxStackForCursor(slot);
    }

    private SplitReturnOps() {}
}
