package dev.hoyin1600p.vhtoolforge.collect;

import dev.hoyin1600p.vhtoolforge.data.Store;
import dev.hoyin1600p.vhtoolforge.model.Jewel;
import dev.hoyin1600p.vhtoolforge.model.Settings;
import dev.hoyin1600p.vhtoolforge.scan.JewelReader;
import dev.hoyin1600p.vhtoolforge.util.ContainerPull;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CollectorTest {
    private static final int SOURCE_SLOT = 0;
    private static final int SOURCE_SLOT_2 = 1;
    private static final int TEMP_SLOT = 30;
    private static final int BACKPACK_SLOT = 35;

    private static Jewel jewel(String id, String fp) {
        Jewel j = new Jewel();
        j.id = id;
        j.sourceKey = "CONTAINER@test@0,0,0";
        j.size = 10;
        j.snbt = "{fp:\"" + fp + "\"}";
        j.nums.put("mining_speed", 10.0);
        return j;
    }

    private static Jewel jewelSnbt(String id, String fp, String snbt) {
        Jewel j = jewel(id, fp);
        j.snbt = snbt;
        return j;
    }

    private enum ItemKind { JEWEL, BACKPACK, OTHER }

    private static final class Stack {
        String fp;
        int count;
        ItemKind kind;
        String exactSnbt;

        Stack(String fp, int count, ItemKind kind, String exactSnbt) {
            this.fp = fp;
            this.count = count;
            this.kind = kind;
            this.exactSnbt = exactSnbt;
        }
    }

    private static class SimHost implements CollectEngine.Host {
        final Map<Integer, Stack> slots = new HashMap<>();
        final Map<Integer, Integer> slotMaxCap = new HashMap<>();
        final List<Jewel> collected = new ArrayList<>();
        final List<Jewel> rolledBack = new ArrayList<>();

        Stack cursor;
        boolean containerSource = true;
        final Deque<Stack> networkQueue = new ArrayDeque<>();
        int putBackCalls = 0;
        boolean acceptPutBack = true;

        int backpackRoom = 64;
        int backpackStored = 0;
        boolean swapOnFull = false;
        boolean rejectBackpackClicks = false;
        boolean hasTempSlot = true;
        boolean rejectSourceClicks = false;
        boolean rejectTempClicks = false;
        int confirmTicks = CollectEngine.CONFIRM_TICKS;

        int bounceBackOnEmptyTick = -1;
        int emptyTicksSinceDeposit = 0;
        int depositRemainingAfterBounce = 0;
        boolean depositActive = false;

        CollectEngine.StopReason stopReason;
        String stoppedParkedLabel;
        int stoppedMoved;
        int stoppedMissing;
        int stoppedReturned;
        int clickCount;

        SimHost() {
            slots.put(BACKPACK_SLOT, new Stack("bp", 1, ItemKind.BACKPACK, null));
        }

        void putSource(String fp, int count) {
            slots.put(SOURCE_SLOT, new Stack(fp, count, ItemKind.JEWEL, "{fp:\"" + fp + "\"}"));
        }

        void simulateLateSwap(String fp, int count) {
            Stack bp = slots.get(BACKPACK_SLOT);
            slots.put(BACKPACK_SLOT, new Stack(fp, count, ItemKind.JEWEL, "{fp:\"" + fp + "\"}"));
            cursor = bp;
        }

        void runUntilStopped(CollectEngine engine, int maxTicks) {
            for (int i = 0; i < maxTicks && engine.running(); i++) {
                if (depositActive && cursor == null && bounceBackOnEmptyTick > 0) {
                    emptyTicksSinceDeposit++;
                    if (emptyTicksSinceDeposit == bounceBackOnEmptyTick) {
                        cursor = new Stack("fpA", depositRemainingAfterBounce, ItemKind.JEWEL, "{fp:\"fpA\"}");
                        depositActive = false;
                    }
                }
                engine.tick();
            }
            assertFalse(engine.running(), "Engine should have terminated within " + maxTicks + " ticks");
        }

        @Override
        public boolean isCursorEmpty() {
            return cursor == null || cursor.count <= 0;
        }

        @Override
        public int cursorCount() {
            return cursor == null ? 0 : cursor.count;
        }

        @Override
        public boolean isCursorJewel() {
            return cursor != null && cursor.kind == ItemKind.JEWEL;
        }

        @Override
        public boolean isCursorBackpack() {
            return cursor != null && cursor.kind == ItemKind.BACKPACK;
        }

        @Override
        public String cursorFingerprint() {
            return cursor == null || cursor.kind != ItemKind.JEWEL ? null : cursor.fp;
        }

        @Override
        public String cursorExactKey() {
            return cursor == null || cursor.kind != ItemKind.JEWEL ? null : cursor.exactSnbt;
        }

        @Override
        public boolean cursorMatchesExact(Jewel j) {
            return cursor != null && cursor.kind == ItemKind.JEWEL && j.snbt != null && j.snbt.equals(cursor.exactSnbt);
        }

        @Override
        public boolean isContainerSource() {
            return containerSource;
        }

        @Override
        public int pullFromContainer(Jewel j) {
            for (int slot : new int[]{SOURCE_SLOT, SOURCE_SLOT_2}) {
                Stack st = slots.get(slot);
                if (st != null && st.kind == ItemKind.JEWEL && st.count > 0 && j.snbt != null && j.snbt.equals(st.exactSnbt)) {
                    cursor = st;
                    slots.remove(slot);
                    return slot;
                }
            }
            for (int slot : new int[]{SOURCE_SLOT, SOURCE_SLOT_2}) {
                Stack st = slots.get(slot);
                if (st != null && st.kind == ItemKind.JEWEL && st.count > 0 && st.fp.equals(fingerprintOf(j))) {
                    cursor = st;
                    slots.remove(slot);
                    return slot;
                }
            }
            return -1;
        }

        @Override
        public boolean pullFromNetwork(Jewel j) {
            if (networkQueue.isEmpty()) return false;
            cursor = networkQueue.poll();
            return true;
        }

        @Override
        public boolean putBackToNetwork() {
            putBackCalls++;
            if (!acceptPutBack) return false;
            cursor = null;
            return true;
        }

        @Override
        public int findTempSlot(int minCapacity, int pulledSlot, int backpackSlot) {
            if (!hasTempSlot) return -1;
            Stack existing = slots.get(TEMP_SLOT);
            if (existing != null && existing.count > 0) return -1;
            int cap = slotMaxCap.getOrDefault(TEMP_SLOT, 64);
            return cap >= minCapacity ? TEMP_SLOT : -1;
        }

        @Override
        public String slotLabel(int slot) {
            return slot == TEMP_SLOT ? "inventory row 3, slot 4" : "slot " + slot;
        }

        @Override
        public int backpackSlot() {
            return BACKPACK_SLOT;
        }

        @Override
        public boolean isSlotBackpack(int slot) {
            Stack st = slots.get(slot);
            return st != null && st.kind == ItemKind.BACKPACK && st.count == 1;
        }

        @Override
        public boolean isValidSlot(int slot) {
            return slot == SOURCE_SLOT || slot == SOURCE_SLOT_2 || slot == TEMP_SLOT || slot == BACKPACK_SLOT;
        }

        @Override
        public boolean isSlotEmpty(int slot) {
            Stack st = slots.get(slot);
            return st == null || st.count <= 0;
        }

        @Override
        public int slotCount(int slot) {
            Stack st = slots.get(slot);
            return st == null ? 0 : st.count;
        }

        @Override
        public int slotMaxStackForCursor(int slot) {
            return slotMaxCap.getOrDefault(slot, 64);
        }

        @Override
        public boolean canSlotPlaceCursor(int slot) {
            return isValidSlot(slot) && slot != BACKPACK_SLOT;
        }

        @Override
        public boolean slotMatchesJewel(int slot, String expectedFingerprint) {
            Stack st = slots.get(slot);
            return st != null && st.kind == ItemKind.JEWEL && expectedFingerprint != null && expectedFingerprint.equals(st.fp);
        }

        @Override
        public boolean slotMatchesExactKey(int slot, String expectedExactKey) {
            Stack st = slots.get(slot);
            return st != null && st.kind == ItemKind.JEWEL && expectedExactKey != null && expectedExactKey.equals(st.exactSnbt);
        }

        @Override
        public int confirmTicks() {
            return confirmTicks;
        }

        @Override
        public void rightClick(int slot) {
            clickCount++;
            if (cursor == null || cursor.count <= 0) return;
            if (slot == BACKPACK_SLOT) {
                if (swapOnFull) {
                    Stack bp = slots.get(BACKPACK_SLOT);
                    slots.put(BACKPACK_SLOT, cursor);
                    cursor = bp;
                    return;
                }
                int accept = Math.min(cursor.count, backpackRoom);
                backpackRoom -= accept;
                backpackStored += accept;
                if (bounceBackOnEmptyTick > 0) {
                    depositRemainingAfterBounce = cursor.count;
                    backpackRoom += accept;
                    backpackStored -= accept;
                    cursor = null;
                    emptyTicksSinceDeposit = 0;
                    depositActive = true;
                } else {
                    int left = cursor.count - accept;
                    cursor = left > 0 ? new Stack(cursor.fp, left, cursor.kind, cursor.exactSnbt) : null;
                }
                return;
            }
            if (((slot == SOURCE_SLOT || slot == SOURCE_SLOT_2) && rejectSourceClicks)
                    || (slot == TEMP_SLOT && rejectTempClicks)) {
                return;
            }
            int cap = slotMaxStackForCursor(slot);
            Stack dst = slots.get(slot);
            if (dst == null || dst.count <= 0) {
                if (cap < 1) return;
                slots.put(slot, new Stack(cursor.fp, 1, cursor.kind, cursor.exactSnbt));
                cursor.count--;
                if (cursor.count <= 0) cursor = null;
            } else if (dst.fp.equals(cursor.fp) && dst.count < cap
                    && (dst.exactSnbt == null ? cursor.exactSnbt == null : dst.exactSnbt.equals(cursor.exactSnbt))) {
                dst.count++;
                cursor.count--;
                if (cursor.count <= 0) cursor = null;
            }
        }

        @Override
        public void leftClick(int slot) {
            clickCount++;
            if (((slot == SOURCE_SLOT || slot == SOURCE_SLOT_2) && rejectSourceClicks)
                    || (slot == TEMP_SLOT && rejectTempClicks)
                    || (slot == BACKPACK_SLOT && rejectBackpackClicks)) {
                return;
            }
            Stack dst = slots.get(slot);
            if (cursor == null) {
                if (dst != null && dst.count > 0) {
                    cursor = dst;
                    slots.remove(slot);
                }
                return;
            }
            if (dst != null && dst.count > 0 && (dst.kind != cursor.kind || !dst.fp.equals(cursor.fp))) {
                slots.put(slot, cursor);
                cursor = dst;
                return;
            }
            int cap = slotMaxStackForCursor(slot);
            if (dst == null || dst.count <= 0) {
                int move = Math.min(cursor.count, cap);
                slots.put(slot, new Stack(cursor.fp, move, cursor.kind, cursor.exactSnbt));
                cursor.count -= move;
                if (cursor.count <= 0) cursor = null;
            } else {
                int move = Math.min(cursor.count, Math.max(0, cap - dst.count));
                dst.count += move;
                cursor.count -= move;
                if (cursor.count <= 0) cursor = null;
            }
        }

        @Override
        public String fingerprintOf(Jewel j) {
            if (j.snbt == null) return null;
            int idx = j.snbt.indexOf('"');
            int end = j.snbt.indexOf('"', idx + 1);
            return idx >= 0 && end > idx ? j.snbt.substring(idx + 1, end) : j.snbt;
        }

        @Override
        public void onCollected(List<Jewel> batch) {
            collected.addAll(batch);
        }

        @Override
        public void rollbackLastBatch(List<Jewel> batch) {
            collected.removeAll(batch);
            rolledBack.addAll(batch);
        }

        @Override
        public void onMismatch(Jewel expected) {
        }

        @Override
        public void onStop(CollectEngine.StopReason reason, String parkedSlotLabel, int moved, int missing, int returned) {
            this.stopReason = reason;
            this.stoppedParkedLabel = parkedSlotLabel;
            this.stoppedMoved = moved;
            this.stoppedMissing = missing;
            this.stoppedReturned = returned;
        }
    }

    private void assertStackSplitForWant(int want, boolean allowTempSlot) {
        SimHost host = new SimHost();
        host.hasTempSlot = allowTempSlot;
        host.putSource("fpA", 64);
        List<Jewel> plan = new ArrayList<>();
        for (int i = 0; i < want; i++) plan.add(jewel("j" + i, "fpA"));

        CollectEngine engine = new CollectEngine(host);
        engine.start(plan);
        host.runUntilStopped(engine, 1000);

        assertEquals(CollectEngine.StopReason.DONE, host.stopReason, "want=" + want);
        assertEquals(want, host.stoppedMoved, "want=" + want);
        assertEquals(want, host.collected.size(), "want=" + want);
        assertEquals(want, host.backpackStored, "want=" + want);
        assertEquals(64 - want, host.slotCount(SOURCE_SLOT), "remaining in source for want=" + want);
        assertTrue(host.isSlotEmpty(TEMP_SLOT), "temp slot should be empty after want=" + want);
        assertTrue(host.isCursorEmpty(), "cursor should be empty after want=" + want);
    }

    @Test
    void stackSplittingHandles64StackForAllTargetCounts() {
        for (int want = 1; want <= 64; want++) {
            assertStackSplitForWant(want, true);
        }
    }

    @Test
    void fallsBackToReturnExcessWhenNoEmptyTempSlot() {
        assertStackSplitForWant(1, false);
        assertStackSplitForWant(3, false);
        assertStackSplitForWant(31, false);
    }

    @Test
    void tempSlotCappedAtOneStopsBoundedlyWithParkedHint() {
        SimHost host = new SimHost() {
            @Override
            public int findTempSlot(int minCapacity, int pulledSlot, int backpackSlot) {
                return TEMP_SLOT;
            }
        };
        host.slotMaxCap.put(TEMP_SLOT, 1);
        host.putSource("fpA", 64);
        List<Jewel> plan = List.of(jewel("j1", "fpA"), jewel("j2", "fpA"), jewel("j3", "fpA"));

        CollectEngine engine = new CollectEngine(host);
        engine.start(plan);
        host.runUntilStopped(engine, 200);

        assertEquals(CollectEngine.StopReason.SLOT_REJECTED, host.stopReason);
        assertEquals("inventory row 3, slot 4", host.stoppedParkedLabel);
        assertEquals(0, host.collected.size());

        SimHost silentHost = new SimHost() {
            @Override
            public int findTempSlot(int minCapacity, int pulledSlot, int backpackSlot) {
                return TEMP_SLOT;
            }
        };
        silentHost.rejectTempClicks = true;
        silentHost.putSource("fpA", 64);

        CollectEngine engine2 = new CollectEngine(silentHost);
        engine2.start(plan);
        silentHost.runUntilStopped(engine2, 200);

        assertEquals(CollectEngine.StopReason.PHASE_STALLED, silentHost.stopReason);
        assertEquals(0, silentHost.collected.size());
        assertEquals(CollectEngine.MAX_PHASE_ATTEMPTS, silentHost.clickCount);
    }

    @Test
    void occupiedOrRejectedSourceSlotStopsBoundedly() {
        SimHost host = new SimHost();
        host.hasTempSlot = false;
        host.putSource("fpA", 10);
        List<Jewel> plan = List.of(jewel("j1", "fpA"), jewel("j2", "fpA"));
        CollectEngine engine = new CollectEngine(host);
        engine.start(plan);

        for (int i = 0; i < 20 && engine.phase() != CollectEngine.Phase.RETURN_EXCESS; i++) {
            engine.tick();
        }
        assertEquals(CollectEngine.Phase.RETURN_EXCESS, engine.phase());
        host.slots.put(SOURCE_SLOT, new Stack("other", 1, ItemKind.OTHER, null));

        host.runUntilStopped(engine, 50);
        assertEquals(CollectEngine.StopReason.SLOT_REJECTED, host.stopReason);
        assertEquals(0, host.collected.size());

        SimHost silentHost = new SimHost();
        silentHost.hasTempSlot = false;
        silentHost.rejectSourceClicks = true;
        silentHost.putSource("fpA", 10);
        CollectEngine engine2 = new CollectEngine(silentHost);
        engine2.start(plan);
        silentHost.runUntilStopped(engine2, 200);

        assertEquals(CollectEngine.StopReason.PHASE_STALLED, silentHost.stopReason);
        assertEquals(0, silentHost.collected.size());
        assertEquals(CollectEngine.MAX_PHASE_ATTEMPTS, silentHost.clickCount);
    }

    @Test
    void cursorTamperedMidTransferAbortsWithZeroCollected() {
        SimHost host = new SimHost();
        host.putSource("fpA", 64);
        List<Jewel> plan = List.of(jewel("j1", "fpA"), jewel("j2", "fpA"), jewel("j3", "fpA"));

        CollectEngine engine = new CollectEngine(host);
        engine.start(plan);
        for (int i = 0; i < 30 && engine.phase() != CollectEngine.Phase.SPLIT_DROP; i++) {
            engine.tick();
        }
        assertEquals(CollectEngine.Phase.SPLIT_DROP, engine.phase());
        for (int i = 0; i < CollectEngine.GAP + 2; i++) engine.tick();
        host.cursor = new Stack("fpB", 63, ItemKind.JEWEL, "{fp:\"fpB\"}");

        host.runUntilStopped(engine, 50);
        assertEquals(CollectEngine.StopReason.CURSOR_TAMPERED, host.stopReason);
        assertEquals(0, host.collected.size());
        assertEquals("inventory row 3, slot 4", host.stoppedParkedLabel);
    }

    @Test
    void partialDepositCommitsExactTakenAndStopsBackpackFull() {
        SimHost host = new SimHost();
        host.putSource("fpA", 3);
        host.backpackRoom = 2;
        List<Jewel> plan = List.of(jewel("j1", "fpA"), jewel("j2", "fpA"), jewel("j3", "fpA"));

        CollectEngine engine = new CollectEngine(host);
        engine.start(plan);
        host.runUntilStopped(engine, 200);

        assertEquals(CollectEngine.StopReason.BACKPACK_FULL, host.stopReason);
        assertEquals(2, host.stoppedMoved);
        assertEquals(2, host.collected.size());
        assertEquals(List.of("j1", "j2"), host.collected.stream().map(j -> j.id).toList());
        assertEquals(1, host.cursorCount());
    }

    @Test
    void serverBounceBackDuringConfirmTicksIsNotFalselyCollected() {
        SimHost host = new SimHost();
        host.confirmTicks = 8;
        host.putSource("fpA", 3);
        host.bounceBackOnEmptyTick = 7;
        List<Jewel> plan = List.of(jewel("j1", "fpA"), jewel("j2", "fpA"), jewel("j3", "fpA"));

        CollectEngine engine = new CollectEngine(host);
        engine.start(plan);
        host.runUntilStopped(engine, 200);

        assertEquals(CollectEngine.StopReason.BACKPACK_FULL, host.stopReason);
        assertEquals(0, host.stoppedMoved);
        assertEquals(0, host.collected.size());
        assertEquals(3, host.cursorCount());
    }

    @Test
    void swapOnFullBackpackVerifiesRestoreAndReportsUnverifiedWhenRejected() {
        // Verified restore
        SimHost host = new SimHost();
        host.swapOnFull = true;
        host.putSource("fpA", 3);
        List<Jewel> plan = List.of(jewel("j1", "fpA"), jewel("j2", "fpA"), jewel("j3", "fpA"));

        CollectEngine engine = new CollectEngine(host);
        engine.start(plan);
        host.runUntilStopped(engine, 200);

        assertEquals(CollectEngine.StopReason.BACKPACK_SWAP, host.stopReason);
        assertEquals(0, host.collected.size());
        assertTrue(host.isSlotBackpack(BACKPACK_SLOT), "backpack must be restored to its slot");
        assertTrue(host.isCursorJewel(), "jewels must be back on the cursor");
        assertEquals(3, host.cursorCount());

        // Unverified restore (server ignores restore left-click)
        SimHost rejected = new SimHost();
        rejected.swapOnFull = true;
        rejected.rejectBackpackClicks = true;
        rejected.putSource("fpA", 3);

        CollectEngine engine2 = new CollectEngine(rejected);
        engine2.start(plan);
        rejected.runUntilStopped(engine2, 200);

        assertEquals(CollectEngine.StopReason.BACKPACK_SWAP_UNVERIFIED, rejected.stopReason);
        assertEquals(0, rejected.collected.size());
    }

    @Test
    void lateBackpackSwapInGapWaitCursorAndFinalSettleRestoresAndRollsBack() {
        // Case A: late swap in PULL gap
        SimHost gapHost = new SimHost();
        gapHost.containerSource = false;
        gapHost.networkQueue.add(new Stack("fpA", 1, ItemKind.JEWEL, "{fp:\"fpA\"}"));
        gapHost.networkQueue.add(new Stack("fpB", 1, ItemKind.JEWEL, "{fp:\"fpB\"}"));
        CollectEngine gapEngine = new CollectEngine(gapHost);
        gapEngine.start(List.of(jewel("j1", "fpA"), jewel("j2", "fpB")));

        for (int i = 0; i < 40 && gapHost.collected.isEmpty(); i++) gapEngine.tick();
        assertEquals(CollectEngine.Phase.PULL, gapEngine.phase());
        gapHost.simulateLateSwap("fpA", 1);
        gapHost.runUntilStopped(gapEngine, 100);

        assertEquals(CollectEngine.StopReason.BACKPACK_SWAP, gapHost.stopReason);
        assertEquals(0, gapHost.stoppedMoved);
        assertEquals(0, gapHost.collected.size());
        assertEquals(List.of("j1"), gapHost.rolledBack.stream().map(j -> j.id).toList());
        assertTrue(gapHost.isSlotBackpack(BACKPACK_SLOT));

        // Case B: late swap in WAIT_CURSOR after async pullFromNetwork returned true
        SimHost wcHost = new SimHost() {
            @Override
            public boolean pullFromNetwork(Jewel j) {
                return true; // request in flight, cursor still empty
            }
        };
        wcHost.containerSource = false;
        wcHost.acceptPutBack = false;
        CollectEngine wcEngine = new CollectEngine(wcHost);
        wcEngine.start(List.of(jewel("j1", "fpA"), jewel("j2", "fpB")));

        // Inject first jewel arrival directly when WAIT_CURSOR starts
        for (int i = 0; i < 20 && wcEngine.phase() != CollectEngine.Phase.WAIT_CURSOR; i++) wcEngine.tick();
        wcHost.cursor = new Stack("fpA", 1, ItemKind.JEWEL, "{fp:\"fpA\"}");
        for (int i = 0; i < 40 && wcHost.collected.isEmpty(); i++) wcEngine.tick();
        for (int i = 0; i < 10 && wcEngine.phase() != CollectEngine.Phase.WAIT_CURSOR; i++) wcEngine.tick();
        assertEquals(CollectEngine.Phase.WAIT_CURSOR, wcEngine.phase());

        wcHost.simulateLateSwap("fpA", 1);
        wcHost.runUntilStopped(wcEngine, 100);

        assertEquals(CollectEngine.StopReason.BACKPACK_SWAP, wcHost.stopReason);
        assertEquals(0, wcHost.stoppedMoved);
        assertEquals(0, wcHost.collected.size());
        assertEquals(List.of("j1"), wcHost.rolledBack.stream().map(j -> j.id).toList());
        assertTrue(wcHost.isSlotBackpack(BACKPACK_SLOT));

        // Case C: late swap in FINAL_SETTLE (unverified when server rejects restore)
        SimHost finalHost = new SimHost();
        finalHost.containerSource = false;
        finalHost.rejectBackpackClicks = true;
        finalHost.networkQueue.add(new Stack("fpA", 1, ItemKind.JEWEL, "{fp:\"fpA\"}"));
        CollectEngine finalEngine = new CollectEngine(finalHost);
        finalEngine.start(List.of(jewel("j1", "fpA")));

        for (int i = 0; i < 40 && finalEngine.phase() != CollectEngine.Phase.FINAL_SETTLE; i++) finalEngine.tick();
        assertEquals(CollectEngine.Phase.FINAL_SETTLE, finalEngine.phase());
        finalHost.simulateLateSwap("fpA", 1);
        finalHost.runUntilStopped(finalEngine, 100);

        assertEquals(CollectEngine.StopReason.BACKPACK_SWAP_UNVERIFIED, finalHost.stopReason);
        assertEquals(0, finalHost.stoppedMoved);
        assertEquals(0, finalHost.collected.size());
        assertEquals(List.of("j1"), finalHost.rolledBack.stream().map(j -> j.id).toList());
    }

    @Test
    void lateBounceBackInWaitCursorPreservesLastCommittedBatchUntilArrival() {
        SimHost host = new SimHost() {
            int pulls = 0;

            @Override
            public boolean pullFromNetwork(Jewel j) {
                pulls++;
                return true; // simulate async pull
            }
        };
        host.containerSource = false;
        CollectEngine engine = new CollectEngine(host);
        engine.start(List.of(jewel("j1", "fpA"), jewel("j2", "fpB")));

        // Deliver j1 on first WAIT_CURSOR
        for (int i = 0; i < 20 && engine.phase() != CollectEngine.Phase.WAIT_CURSOR; i++) engine.tick();
        host.cursor = new Stack("fpA", 1, ItemKind.JEWEL, "{fp:\"fpA\"}");
        for (int i = 0; i < 40 && host.collected.isEmpty(); i++) engine.tick();
        // Wait until pullFromNetwork(j2) returned true and engine is in WAIT_CURSOR for j2
        for (int i = 0; i < 10 && engine.phase() != CollectEngine.Phase.WAIT_CURSOR; i++) engine.tick();
        assertEquals(CollectEngine.Phase.WAIT_CURSOR, engine.phase());

        // Late bounce-back of fpA arrives in WAIT_CURSOR while waiting for fpB
        host.cursor = new Stack("fpA", 1, ItemKind.JEWEL, "{fp:\"fpA\"}");
        host.runUntilStopped(engine, 50);

        assertEquals(CollectEngine.StopReason.BACKPACK_FULL, host.stopReason);
        assertEquals(0, host.stoppedMoved);
        assertEquals(0, host.collected.size());
        assertEquals(List.of("j1"), host.rolledBack.stream().map(j -> j.id).toList());
    }

    @Test
    void surplusCopiesOfVariantADoNotClaimVariantBByFingerprint() {
        SimHost host = new SimHost();
        host.hasTempSlot = false;
        String snbtA = "{fp:\"fp1\",v:\"A\"}";
        String snbtB = "{fp:\"fp1\",v:\"B\"}";
        host.slots.put(SOURCE_SLOT, new Stack("fp1", 2, ItemKind.JEWEL, snbtA));
        host.slots.put(SOURCE_SLOT_2, new Stack("fp1", 1, ItemKind.JEWEL, snbtB));

        Jewel jA = jewelSnbt("jA", "fp1", snbtA);
        Jewel jB = jewelSnbt("jB", "fp1", snbtB);
        CollectEngine engine = new CollectEngine(host);
        engine.start(List.of(jA, jB));
        host.runUntilStopped(engine, 200);

        assertEquals(CollectEngine.StopReason.DONE, host.stopReason);
        assertEquals(2, host.stoppedMoved);
        assertEquals(List.of("jA", "jB"), host.collected.stream().map(j -> j.id).toList());
        // 1 surplus copy of variant A must remain in SOURCE_SLOT, and variant B must have been removed from SOURCE_SLOT_2
        assertEquals(1, host.slotCount(SOURCE_SLOT));
        assertEquals(snbtA, host.slots.get(SOURCE_SLOT).exactSnbt);
        assertTrue(host.isSlotEmpty(SOURCE_SLOT_2));
    }

    @Test
    void lateBounceBackAfterConfirmTicksRollsBackBeforeNextPullAndBeforeFinalExit() {
        SimHost host = new SimHost();
        host.containerSource = false;
        host.networkQueue.add(new Stack("fpA", 1, ItemKind.JEWEL, "{fp:\"fpA\"}"));
        host.networkQueue.add(new Stack("fpB", 1, ItemKind.JEWEL, "{fp:\"fpB\"}"));
        List<Jewel> plan = List.of(jewel("j1", "fpA"), jewel("j2", "fpB"));

        CollectEngine engine = new CollectEngine(host);
        engine.start(plan);
        for (int i = 0; i < 40 && host.collected.isEmpty(); i++) engine.tick();
        assertEquals(1, host.collected.size());
        assertEquals(CollectEngine.Phase.PULL, engine.phase());

        host.cursor = new Stack("fpA", 1, ItemKind.JEWEL, "{fp:\"fpA\"}");
        host.runUntilStopped(engine, 50);

        assertEquals(CollectEngine.StopReason.BACKPACK_FULL, host.stopReason);
        assertEquals(0, host.stoppedMoved);
        assertEquals(0, host.collected.size());
        assertEquals(List.of("j1"), host.rolledBack.stream().map(j -> j.id).toList());

        SimHost finalHost = new SimHost();
        finalHost.containerSource = false;
        finalHost.networkQueue.add(new Stack("fpA", 1, ItemKind.JEWEL, "{fp:\"fpA\"}"));
        CollectEngine finalEngine = new CollectEngine(finalHost);
        finalEngine.start(List.of(jewel("j1", "fpA")));

        for (int i = 0; i < 40 && finalEngine.phase() != CollectEngine.Phase.FINAL_SETTLE; i++) {
            finalEngine.tick();
        }
        assertEquals(CollectEngine.Phase.FINAL_SETTLE, finalEngine.phase());
        assertEquals(1, finalHost.collected.size());

        finalHost.cursor = new Stack("fpA", 1, ItemKind.JEWEL, "{fp:\"fpA\"}");
        finalHost.runUntilStopped(finalEngine, 50);

        assertEquals(CollectEngine.StopReason.BACKPACK_FULL, finalHost.stopReason);
        assertEquals(0, finalHost.stoppedMoved);
        assertEquals(0, finalHost.collected.size());
        assertEquals(List.of("j1"), finalHost.rolledBack.stream().map(j -> j.id).toList());
    }

    @Test
    void networkPathHandlesValidUnexpectedJewelAndNonJewelSafety() {
        SimHost host = new SimHost();
        host.containerSource = false;
        host.networkQueue.add(new Stack("fpWrong", 1, ItemKind.JEWEL, "{fp:\"fpWrong\"}"));
        host.networkQueue.add(new Stack("fpA", 1, ItemKind.JEWEL, "{fp:\"fpA\"}"));
        List<Jewel> plan = List.of(jewel("j1", "fpA"), jewel("j2", "fpA"));

        CollectEngine engine = new CollectEngine(host);
        engine.start(plan);
        host.runUntilStopped(engine, 200);

        assertEquals(CollectEngine.StopReason.DONE, host.stopReason);
        assertEquals(1, host.putBackCalls);
        assertEquals(1, host.stoppedReturned);
        assertEquals(1, host.stoppedMissing);
        assertEquals(1, host.stoppedMoved);

        SimHost nonJewelHost = new SimHost();
        nonJewelHost.containerSource = false;
        nonJewelHost.networkQueue.add(new Stack("diamond", 1, ItemKind.OTHER, null));
        CollectEngine engine2 = new CollectEngine(nonJewelHost);
        engine2.start(List.of(jewel("j1", "fpA")));
        nonJewelHost.runUntilStopped(engine2, 100);

        assertEquals(CollectEngine.StopReason.UNPLANNED, nonJewelHost.stopReason);
        assertEquals(0, nonJewelHost.putBackCalls);
        assertEquals(0, nonJewelHost.collected.size());

        SimHost overHost = new SimHost();
        overHost.containerSource = false;
        overHost.networkQueue.add(new Stack("fpA", 5, ItemKind.JEWEL, "{fp:\"fpA\"}"));
        overHost.networkQueue.add(new Stack("fpA", 1, ItemKind.JEWEL, "{fp:\"fpA\"}"));
        overHost.networkQueue.add(new Stack("fpB", 1, ItemKind.JEWEL, "{fp:\"fpB\"}"));
        CollectEngine engine3 = new CollectEngine(overHost);
        engine3.start(List.of(jewel("j1", "fpA"), jewel("j2", "fpA"), jewel("j3", "fpB")));
        overHost.runUntilStopped(engine3, 300);

        assertEquals(CollectEngine.StopReason.DONE, overHost.stopReason);
        assertEquals(1, overHost.putBackCalls);
        assertEquals(1, overHost.stoppedMissing);
        assertEquals(List.of("j2", "j3"), overHost.collected.stream().map(j -> j.id).toList());
    }

    @Test
    void unboundBackpackDoesNotBindDuringActiveCollectionAndMarksDirtyWhenBound() {
        Settings s = new Settings();
        s.backpackSlot = 5;
        s.backpackUuid = null;
        AtomicInteger dirtyCount = new AtomicInteger();

        int idx1 = Backpacks.chooseIndex(s, List.of(new Backpacks.Entry(5, "temp-uuid-1")), true, dirtyCount::incrementAndGet);
        int idx2 = Backpacks.chooseIndex(s, List.of(new Backpacks.Entry(5, "temp-uuid-2")), true, dirtyCount::incrementAndGet);
        assertEquals(0, idx1);
        assertEquals(0, idx2);
        assertNull(s.backpackUuid);
        assertEquals(0, dirtyCount.get());

        int idx3 = Backpacks.chooseIndex(s, List.of(new Backpacks.Entry(5, "real-uuid")), false, dirtyCount::incrementAndGet);
        assertEquals(0, idx3);
        assertEquals("real-uuid", s.backpackUuid);
        assertEquals(1, dirtyCount.get());

        int idx4 = Backpacks.chooseIndex(s, List.of(new Backpacks.Entry(5, null)), false, dirtyCount::incrementAndGet);
        assertEquals(-1, idx4);
    }

    @Test
    void sequentialSameFingerprintNetworkPullsSucceedViaSettleBeforePull() {
        SimHost host = new SimHost();
        host.containerSource = false;
        host.networkQueue.add(new Stack("fpA", 1, ItemKind.JEWEL, "{fp:\"fpA\"}"));
        host.networkQueue.add(new Stack("fpA", 1, ItemKind.JEWEL, "{fp:\"fpA\"}"));

        CollectEngine engine = new CollectEngine(host);
        engine.start(List.of(jewel("j1", "fpA"), jewel("j2", "fpA")));
        host.runUntilStopped(engine, 200);

        assertEquals(CollectEngine.StopReason.DONE, host.stopReason);
        assertEquals(2, host.stoppedMoved);
        assertEquals(List.of("j1", "j2"), host.collected.stream().map(j -> j.id).toList());
        assertTrue(host.rolledBack.isEmpty());
    }

    @Test
    void delayedRestoreVerifyCompletesWithinTimeoutAsBackpackSwap() {
        SimHost host = new SimHost() {
            int delayedTicks = 6;
            boolean pendingRestore = false;

            @Override
            public void leftClick(int slot) {
                clickCount++;
                if (slot == BACKPACK_SLOT) {
                    // Simulate server taking 6 ticks (> CONFIRM_TICKS=4) to answer the restore click
                    pendingRestore = true;
                    return;
                }
                super.leftClick(slot);
            }

            @Override
            public void runUntilStopped(CollectEngine engine, int maxTicks) {
                for (int i = 0; i < maxTicks && engine.running(); i++) {
                    if (pendingRestore && --delayedTicks == 0) {
                        Stack bp = cursor;
                        cursor = slots.get(BACKPACK_SLOT);
                        slots.put(BACKPACK_SLOT, bp);
                        pendingRestore = false;
                    }
                    engine.tick();
                }
                assertFalse(engine.running(), "Engine should have terminated within " + maxTicks + " ticks");
            }
        };
        host.swapOnFull = true;
        host.putSource("fpA", 3);

        CollectEngine engine = new CollectEngine(host);
        engine.start(List.of(jewel("j1", "fpA"), jewel("j2", "fpA"), jewel("j3", "fpA")));
        host.runUntilStopped(engine, 200);

        assertEquals(CollectEngine.StopReason.BACKPACK_SWAP, host.stopReason);
        assertEquals(0, host.collected.size());
        assertTrue(host.isSlotBackpack(BACKPACK_SLOT));
        assertTrue(host.isCursorJewel());
        assertEquals(3, host.cursorCount());
    }

    @Test
    void lateBounceDuringPreDispatchAfterSettleBeforePullRollsBackBatch() {
        SimHost host = new SimHost() {
            int pulls = 0;

            @Override
            public boolean pullFromNetwork(Jewel j) {
                pulls++;
                return true;
            }
        };
        host.containerSource = false;
        CollectEngine engine = new CollectEngine(host);
        engine.start(List.of(jewel("j1", "fpA"), jewel("j2", "fpA")));

        // Pull and commit j1
        for (int i = 0; i < 20 && engine.phase() != CollectEngine.Phase.WAIT_CURSOR; i++) engine.tick();
        host.cursor = new Stack("fpA", 1, ItemKind.JEWEL, "{fp:\"fpA\"}");
        for (int i = 0; i < 40 && host.collected.isEmpty(); i++) engine.tick();
        assertEquals(CollectEngine.Phase.SETTLE_BEFORE_PULL, engine.phase());

        // Bounce j1 back right on the final tick of SETTLE_BEFORE_PULL before j2 is dispatched
        for (int i = 0; i < CollectEngine.CONFIRM_TICKS - 1; i++) engine.tick();
        assertEquals(CollectEngine.Phase.SETTLE_BEFORE_PULL, engine.phase());
        host.cursor = new Stack("fpA", 1, ItemKind.JEWEL, "{fp:\"fpA\"}");
        host.runUntilStopped(engine, 50);

        assertEquals(CollectEngine.StopReason.BACKPACK_FULL, host.stopReason);
        assertEquals(0, host.stoppedMoved);
        assertEquals(0, host.collected.size());
        assertEquals(List.of("j1"), host.rolledBack.stream().map(j -> j.id).toList());
    }

    @Test
    void screenCloseMidRestoreVerifyAfterLateSwapStillRollsBackOnce() {
        SimHost host = new SimHost();
        host.containerSource = false;
        host.rejectBackpackClicks = true;
        host.networkQueue.add(new Stack("fpA", 1, ItemKind.JEWEL, "{fp:\"fpA\"}"));
        CollectEngine engine = new CollectEngine(host);
        engine.start(List.of(jewel("j1", "fpA")));

        for (int i = 0; i < 40 && engine.phase() != CollectEngine.Phase.FINAL_SETTLE; i++) engine.tick();
        assertEquals(CollectEngine.Phase.FINAL_SETTLE, engine.phase());
        host.simulateLateSwap("fpA", 1);
        engine.tick();
        assertEquals(CollectEngine.Phase.RESTORE_VERIFY, engine.phase());
        // Already rolled back immediately upon late-swap detection!
        assertEquals(List.of("j1"), host.rolledBack.stream().map(j -> j.id).toList());
        assertEquals(0, engine.moved());

        engine.abortScreenClosed();
        assertFalse(engine.running());
        assertEquals(CollectEngine.StopReason.SCREEN_CLOSED, host.stopReason);
        // Must not double-roll back
        assertEquals(1, host.rolledBack.size());
    }

    @Test
    void splitSequenceRejectsSameFingerprintDifferentSnbtVariantInSlot() {
        SimHost host = new SimHost();
        host.hasTempSlot = false;
        String snbtA = "{fp:\"fp1\",v:\"A\"}";
        String snbtB = "{fp:\"fp1\",v:\"B\"}";
        host.slots.put(SOURCE_SLOT, new Stack("fp1", 10, ItemKind.JEWEL, snbtA));
        CollectEngine engine = new CollectEngine(host);
        engine.start(List.of(jewelSnbt("jA", "fp1", snbtA)));

        for (int i = 0; i < 20 && engine.phase() != CollectEngine.Phase.RETURN_EXCESS; i++) engine.tick();
        assertEquals(CollectEngine.Phase.RETURN_EXCESS, engine.phase());

        // Swap variant B (same fingerprint "fp1", different exact SNBT) into SOURCE_SLOT
        host.slots.put(SOURCE_SLOT, new Stack("fp1", 1, ItemKind.JEWEL, snbtB));
        host.runUntilStopped(engine, 50);

        assertEquals(CollectEngine.StopReason.SLOT_REJECTED, host.stopReason);
        assertEquals(0, host.collected.size());
    }

    @Test
    void noSafeSpaceStopsCleanlyBeforePulling() {
        SimHost host = new SimHost() {
            int pulls = 0;

            @Override
            public boolean hasSafeSpaceFor(Jewel j) {
                return false;
            }

            @Override
            public int pullFromContainer(Jewel j) {
                pulls++;
                return super.pullFromContainer(j);
            }
        };
        host.putSource("fpA", 3);
        CollectEngine engine = new CollectEngine(host);
        engine.start(List.of(jewel("j1", "fpA")));
        host.runUntilStopped(engine, 50);

        assertEquals(CollectEngine.StopReason.NO_SAFE_SPACE, host.stopReason);
        assertEquals(0, host.collected.size());
        assertEquals(3, host.slotCount(SOURCE_SLOT));
    }

    @Test
    void sameFingerprintNetworkPullStillDetectsLateBackpackSwapInWaitCursor() {
        SimHost host = new SimHost() {
            int pulls = 0;

            @Override
            public boolean pullFromNetwork(Jewel j) {
                pulls++;
                return true;
            }
        };
        host.containerSource = false;
        CollectEngine engine = new CollectEngine(host);
        engine.start(List.of(jewel("j1", "fpA"), jewel("j2", "fpA")));

        // Pull and commit j1
        for (int i = 0; i < 20 && engine.phase() != CollectEngine.Phase.WAIT_CURSOR; i++) engine.tick();
        host.cursor = new Stack("fpA", 1, ItemKind.JEWEL, "{fp:\"fpA\"}");
        for (int i = 0; i < 40 && host.collected.isEmpty(); i++) engine.tick();
        assertEquals(CollectEngine.Phase.SETTLE_BEFORE_PULL, engine.phase());

        // Let SETTLE_BEFORE_PULL dispatch pullFromNetwork(j2) and enter WAIT_CURSOR
        for (int i = 0; i < 10 && engine.phase() != CollectEngine.Phase.WAIT_CURSOR; i++) engine.tick();
        assertEquals(CollectEngine.Phase.WAIT_CURSOR, engine.phase());

        // Late exact backpack swap arrives in WAIT_CURSOR for same-fp pull
        host.simulateLateSwap("fpA", 1);
        host.runUntilStopped(engine, 100);

        assertEquals(CollectEngine.StopReason.BACKPACK_SWAP, host.stopReason);
        assertEquals(0, host.stoppedMoved);
        assertEquals(0, host.collected.size());
        assertEquals(List.of("j1"), host.rolledBack.stream().map(j -> j.id).toList());
        assertTrue(host.isSlotBackpack(BACKPACK_SLOT));
    }

    @Test
    void differentSnbtSameFingerprintDoesNotRollBackValidCommittedBatch() {
        String snbtA = "{fp:\"fpA\",v:\"A\"}";
        String snbtB = "{fp:\"fpA\",v:\"B\"}";
        // Case A: in PULL gap
        SimHost gapHost = new SimHost();
        gapHost.containerSource = false;
        gapHost.networkQueue.add(new Stack("fpA", 1, ItemKind.JEWEL, snbtA));
        gapHost.networkQueue.add(new Stack("fpB", 1, ItemKind.JEWEL, "{fp:\"fpB\"}"));
        CollectEngine gapEngine = new CollectEngine(gapHost);
        gapEngine.start(List.of(jewelSnbt("j1", "fpA", snbtA), jewel("j2", "fpB")));

        for (int i = 0; i < 40 && gapHost.collected.isEmpty(); i++) gapEngine.tick();
        assertEquals(CollectEngine.Phase.PULL, gapEngine.phase());
        gapHost.cursor = new Stack("fpA", 1, ItemKind.JEWEL, snbtB);
        gapHost.runUntilStopped(gapEngine, 50);

        assertEquals(CollectEngine.StopReason.CURSOR_BUSY, gapHost.stopReason);
        assertEquals(1, gapHost.stoppedMoved);
        assertEquals(List.of("j1"), gapHost.collected.stream().map(j -> j.id).toList());
        assertTrue(gapHost.rolledBack.isEmpty());

        // Case B: in FINAL_SETTLE
        SimHost finalHost = new SimHost();
        finalHost.containerSource = false;
        finalHost.networkQueue.add(new Stack("fpA", 1, ItemKind.JEWEL, snbtA));
        CollectEngine finalEngine = new CollectEngine(finalHost);
        finalEngine.start(List.of(jewelSnbt("j1", "fpA", snbtA)));

        for (int i = 0; i < 40 && finalEngine.phase() != CollectEngine.Phase.FINAL_SETTLE; i++) finalEngine.tick();
        finalHost.cursor = new Stack("fpA", 1, ItemKind.JEWEL, snbtB);
        finalHost.runUntilStopped(finalEngine, 50);

        assertEquals(CollectEngine.StopReason.CURSOR_BUSY, finalHost.stopReason);
        assertEquals(1, finalHost.stoppedMoved);
        assertTrue(finalHost.rolledBack.isEmpty());

        // Case C: in WAIT_CURSOR (different-fp next pull)
        SimHost wcHost = new SimHost() {
            @Override
            public boolean pullFromNetwork(Jewel j) {
                return true;
            }
        };
        wcHost.containerSource = false;
        wcHost.acceptPutBack = false;
        CollectEngine wcEngine = new CollectEngine(wcHost);
        wcEngine.start(List.of(jewelSnbt("j1", "fpA", snbtA), jewel("j2", "fpB")));

        for (int i = 0; i < 20 && wcEngine.phase() != CollectEngine.Phase.WAIT_CURSOR; i++) wcEngine.tick();
        wcHost.cursor = new Stack("fpA", 1, ItemKind.JEWEL, snbtA);
        for (int i = 0; i < 40 && wcHost.collected.isEmpty(); i++) wcEngine.tick();
        for (int i = 0; i < 10 && wcEngine.phase() != CollectEngine.Phase.WAIT_CURSOR; i++) wcEngine.tick();
        wcHost.cursor = new Stack("fpA", 1, ItemKind.JEWEL, snbtB);
        wcHost.runUntilStopped(wcEngine, 50);

        assertEquals(CollectEngine.StopReason.UNPLANNED, wcHost.stopReason);
        assertEquals(1, wcHost.stoppedMoved);
        assertTrue(wcHost.rolledBack.isEmpty());
    }

    @Test
    void delayedExactJewelAReturningForSameFpVariantBOnNetworkRollsBackA() {
        String snbtA = "{fp:\"fpA\",v:\"A\"}";
        String snbtB = "{fp:\"fpA\",v:\"B\"}";
        SimHost host = new SimHost() {
            @Override
            public boolean pullFromNetwork(Jewel j) {
                return true; // simulate async pull
            }
        };
        host.containerSource = false;
        CollectEngine engine = new CollectEngine(host);
        engine.start(List.of(jewelSnbt("j1", "fpA", snbtA), jewelSnbt("j2", "fpA", snbtB)));

        for (int i = 0; i < 20 && engine.phase() != CollectEngine.Phase.WAIT_CURSOR; i++) engine.tick();
        host.cursor = new Stack("fpA", 1, ItemKind.JEWEL, snbtA);
        for (int i = 0; i < 40 && host.collected.isEmpty(); i++) engine.tick();
        assertEquals(CollectEngine.Phase.SETTLE_BEFORE_PULL, engine.phase());

        for (int i = 0; i < 10 && engine.phase() != CollectEngine.Phase.WAIT_CURSOR; i++) engine.tick();
        assertEquals(CollectEngine.Phase.WAIT_CURSOR, engine.phase());

        // Delayed return of exact variant A while waiting for same-fingerprint variant B
        host.cursor = new Stack("fpA", 1, ItemKind.JEWEL, snbtA);
        host.runUntilStopped(engine, 50);

        assertEquals(CollectEngine.StopReason.BACKPACK_FULL, host.stopReason);
        assertEquals(0, host.stoppedMoved);
        assertEquals(0, host.collected.size());
        assertEquals(List.of("j1"), host.rolledBack.stream().map(j -> j.id).toList());
    }

    @Test
    void depositChecksHasSafeSpaceBeforeRightClickingBackpack() {
        SimHost host = new SimHost() {
            int calls = 0;

            @Override
            public boolean hasSafeSpaceFor(Jewel j) {
                return ++calls == 1; // true on pull(), false on deposit()
            }
        };
        host.putSource("fpA", 1);
        CollectEngine engine = new CollectEngine(host);
        engine.start(List.of(jewel("j1", "fpA")));
        host.runUntilStopped(engine, 50);

        assertEquals(CollectEngine.StopReason.NO_SAFE_SPACE, host.stopReason);
        assertEquals(1, host.clickCount); // returned jewel to SOURCE_SLOT
        assertTrue(host.isCursorEmpty());
        assertEquals(1, host.slotCount(SOURCE_SLOT));
        assertEquals(0, host.backpackStored);
        assertEquals(0, host.collected.size());
    }

    @Test
    void noSafeSpaceOnNetworkPutsBackBeforeStopping() {
        SimHost host = new SimHost() {
            int calls = 0;

            @Override
            public boolean hasSafeSpaceFor(Jewel j) {
                return ++calls == 1; // true on pull(), false on deposit()
            }
        };
        host.containerSource = false;
        host.networkQueue.add(new Stack("fpA", 1, ItemKind.JEWEL, "{fp:\"fpA\"}"));
        CollectEngine engine = new CollectEngine(host);
        engine.start(List.of(jewel("j1", "fpA")));
        host.runUntilStopped(engine, 50);

        assertEquals(CollectEngine.StopReason.NO_SAFE_SPACE, host.stopReason);
        assertEquals(1, host.putBackCalls);
        assertTrue(host.isCursorEmpty());
        assertEquals(0, host.backpackStored);
        assertEquals(0, host.collected.size());
    }

    @Test
    void noSafeSpaceOnContainerWaitCursorReturnsExcessStackToSourceSlot() {
        SimHost host = new SimHost() {
            int calls = 0;

            @Override
            public boolean hasSafeSpaceFor(Jewel j) {
                return ++calls == 1; // true on pull(), false on waitCursor() excess branch
            }
        };
        host.putSource("fpA", 3);
        CollectEngine engine = new CollectEngine(host);
        engine.start(List.of(jewel("j1", "fpA")));
        host.runUntilStopped(engine, 50);

        assertEquals(CollectEngine.StopReason.NO_SAFE_SPACE, host.stopReason);
        assertEquals(1, host.clickCount); // returned stack to SOURCE_SLOT
        assertTrue(host.isCursorEmpty());
        assertEquals(3, host.slotCount(SOURCE_SLOT));
        assertEquals(0, host.backpackStored);
        assertEquals(0, host.collected.size());
    }

    @Test
    void containerSourcePopulatesPendingSwapBatchForLateSwapAfterSameFpPull() {
        SimHost host = new SimHost() {
            int pulls = 0;

            @Override
            public int pullFromContainer(Jewel j) {
                pulls++;
                if (pulls == 1) {
                    return super.pullFromContainer(j);
                }
                // Simulate delayed container pickup so WAIT_CURSOR observes a late swap.
                return SOURCE_SLOT;
            }
        };
        host.putSource("fpA", 1);
        host.slots.put(SOURCE_SLOT_2, new Stack("fpA", 1, ItemKind.JEWEL, "{fp:\"fpA\"}"));
        CollectEngine engine = new CollectEngine(host);
        engine.start(List.of(jewel("j1", "fpA"), jewel("j2", "fpA")));

        for (int i = 0; i < 40 && host.collected.isEmpty(); i++) engine.tick();
        assertEquals(1, host.collected.size());
        assertEquals(CollectEngine.Phase.SETTLE_BEFORE_PULL, engine.phase());

        for (int i = 0; i < 20 && engine.phase() != CollectEngine.Phase.WAIT_CURSOR; i++) engine.tick();
        assertEquals(CollectEngine.Phase.WAIT_CURSOR, engine.phase());

        host.simulateLateSwap("fpA", 1);
        host.runUntilStopped(engine, 100);

        assertEquals(CollectEngine.StopReason.BACKPACK_SWAP, host.stopReason);
        assertEquals(0, host.stoppedMoved);
        assertEquals(List.of("j1"), host.rolledBack.stream().map(j -> j.id).toList());
        assertTrue(host.isSlotBackpack(BACKPACK_SLOT));
    }

    @Test
    void legitimateFingerprintFallbackContainerPullsAcceptBothCopiesWithoutRollback() {
        String snbtX1 = "{fp:\"fpA\",raw:\"X1\"}";
        String snbtX2 = "{fp:\"fpA\",raw:\"X2\"}";
        String snbtLeanY = "{fp:\"fpA\",lean:\"Y\"}";
        SimHost host = new SimHost() {
            @Override
            public ContainerPull pullFromContainerKey(Jewel j) {
                cursor = new Stack("fpA", 1, ItemKind.JEWEL, snbtLeanY);
                slots.remove(SOURCE_SLOT);
                return new ContainerPull(SOURCE_SLOT, snbtLeanY);
            }
        };
        host.slots.put(SOURCE_SLOT, new Stack("fpA", 1, ItemKind.JEWEL, snbtLeanY));
        CollectEngine engine = new CollectEngine(host);
        engine.start(List.of(jewelSnbt("j1", "fpA", snbtX1), jewelSnbt("j2", "fpA", snbtX2)));
        host.runUntilStopped(engine, 200);

        assertEquals(CollectEngine.StopReason.DONE, host.stopReason);
        assertEquals(2, host.stoppedMoved);
        assertEquals(List.of("j1", "j2"), host.collected.stream().map(j -> j.id).toList());
        assertTrue(host.rolledBack.isEmpty());
    }

    @Test
    void noSafeSpaceOnContainerEntersPutBackAndWaitsForCursorClear() {
        SimHost host = new SimHost() {
            int calls = 0;

            @Override
            public boolean hasSafeSpaceFor(Jewel j) {
                return ++calls == 1; // true on pull(), false on deposit()
            }

            @Override
            public void leftClick(int slot) {
                clickCount++;
                // Simulate async server echo: keep jewel on cursor until test clears it.
            }
        };
        host.putSource("fpA", 1);
        CollectEngine engine = new CollectEngine(host);
        engine.start(List.of(jewel("j1", "fpA")));

        for (int i = 0; i < 30 && engine.phase() != CollectEngine.Phase.PUT_BACK; i++) {
            engine.tick();
        }
        assertEquals(CollectEngine.Phase.PUT_BACK, engine.phase());
        assertEquals(1, host.clickCount);
        assertTrue(engine.running());

        // Still waiting while server has not cleared the cursor yet
        engine.tick();
        engine.tick();
        assertTrue(engine.running());
        assertEquals(CollectEngine.Phase.PUT_BACK, engine.phase());

        // Server confirms the return to SOURCE_SLOT
        host.slots.put(SOURCE_SLOT, host.cursor);
        host.cursor = null;
        host.runUntilStopped(engine, 20);

        assertEquals(CollectEngine.StopReason.NO_SAFE_SPACE, host.stopReason);
        assertEquals(0, host.backpackStored);
        assertEquals(0, host.collected.size());
    }

    @Test
    void noSafeSpacePutBackTimeoutStopsWithNoSafeSpaceAndWarns() {
        List<String> warnings = new ArrayList<>();
        SimHost host = new SimHost() {
            int calls = 0;

            @Override
            public boolean hasSafeSpaceFor(Jewel j) {
                return ++calls == 1; // true on pull(), false on deposit()
            }

            @Override
            public void leftClick(int slot) {
                clickCount++;
                // Server never clears cursor so PUT_BACK times out.
            }

            @Override
            public void onWarn(String message) {
                warnings.add(message);
            }
        };
        host.putSource("fpA", 1);
        CollectEngine engine = new CollectEngine(host);
        engine.start(List.of(jewel("j1", "fpA")));
        host.runUntilStopped(engine, CollectEngine.TIMEOUT + 40);

        assertEquals(CollectEngine.StopReason.NO_SAFE_SPACE, host.stopReason);
        assertEquals(1, host.clickCount);
        assertEquals(1, warnings.size());
        assertFalse(host.isCursorEmpty());
        assertEquals(0, host.collected.size());
    }

    @Test
    void legitimateFingerprintFallbackNetworkPullsAcceptBothCopiesWithoutRollback() {
        String snbtX1 = "{fp:\"fpA\",raw:\"X1\"}";
        String snbtX2 = "{fp:\"fpA\",raw:\"X2\"}";
        String snbtLeanY = "{fp:\"fpA\",lean:\"Y\"}";
        SimHost host = new SimHost() {
            @Override
            public boolean pullFromNetwork(Jewel j) {
                cursor = new Stack("fpA", 1, ItemKind.JEWEL, snbtLeanY);
                return true;
            }

            @Override
            public String pullFromNetworkKey(Jewel j) {
                cursor = new Stack("fpA", 1, ItemKind.JEWEL, snbtLeanY);
                return snbtLeanY;
            }
        };
        host.containerSource = false;
        CollectEngine engine = new CollectEngine(host);
        engine.start(List.of(jewelSnbt("j1", "fpA", snbtX1), jewelSnbt("j2", "fpA", snbtX2)));
        host.runUntilStopped(engine, 200);

        assertEquals(CollectEngine.StopReason.DONE, host.stopReason);
        assertEquals(2, host.stoppedMoved);
        assertEquals(List.of("j1", "j2"), host.collected.stream().map(j -> j.id).toList());
        assertTrue(host.rolledBack.isEmpty());
    }

    @Test
    void sameSourceAndDestinationBackpackStopsCleanly() {
        SimHost host = new SimHost() {
            @Override
            public boolean isSameBackpack() {
                return true;
            }
        };
        host.putSource("fpA", 1);
        CollectEngine engine = new CollectEngine(host);
        engine.start(List.of(jewel("j1", "fpA")));
        host.runUntilStopped(engine, 50);

        assertEquals(CollectEngine.StopReason.SAME_BACKPACK, host.stopReason);
        assertEquals(0, host.clickCount);
        assertEquals(0, host.collected.size());
    }

    @Test
    void abortClickFailedStopsCleanlyWithClickFailedReason() {
        SimHost host = new SimHost();
        host.putSource("fpA", 3);
        CollectEngine engine = new CollectEngine(host);
        engine.start(List.of(jewel("j1", "fpA")));
        assertTrue(engine.running());

        engine.abortClickFailed();
        assertFalse(engine.running());
        assertEquals(CollectEngine.StopReason.CLICK_FAILED, host.stopReason);
        assertEquals(0, host.collected.size());
    }

    @Test
    void splitDropFallsBackToReturnExcessWithOnlyOneEmptyMainSlot() {
        AtomicInteger tempLookups = new AtomicInteger();
        SimHost host = new SimHost() {
            @Override
            public boolean hasTwoEmptyMainSlots() {
                return false;
            }

            @Override
            public int findTempSlot(int minCapacity, int pulledSlot, int backpackSlot) {
                tempLookups.incrementAndGet();
                return super.findTempSlot(minCapacity, pulledSlot, backpackSlot);
            }
        };
        host.hasTempSlot = true;
        host.putSource("fpA", 64);

        CollectEngine engine = new CollectEngine(host);
        engine.start(List.of(jewel("j1", "fpA")));
        host.runUntilStopped(engine, 1000);

        assertEquals(CollectEngine.StopReason.DONE, host.stopReason);
        assertEquals(0, tempLookups.get());
        assertEquals(1, host.stoppedMoved);
        assertEquals(63, host.slotCount(SOURCE_SLOT));
        assertTrue(host.isSlotEmpty(TEMP_SLOT));
    }

    @Test
    void fingerprintPreservesFullNumericPrecisionAndExtras() {
        Jewel a = jewel("a", "fp");
        a.nums.clear();
        a.nums.put("item_quantity", 0.10001);

        Jewel b = jewel("b", "fp");
        b.nums.clear();
        b.nums.put("item_quantity", 0.10004);

        assertNotEquals(JewelReader.fingerprint(a), JewelReader.fingerprint(b));
        assertEquals("0", JewelReader.formatNum(-0.0));
        assertEquals("0.10001", JewelReader.formatNum(0.10001));

        Jewel c = jewel("c", "fp");
        c.nums.clear();
        c.nums.put("item_quantity", 0.10001);
        c.extras.add("Mana on Loot");

        assertNotEquals(JewelReader.fingerprint(a), JewelReader.fingerprint(c));
    }

    @Test
    void abortScreenClosedDuringWaitEmptyReportsDepositUncertainWithoutMarkingCollected() {
        List<String> uncertainIds = new ArrayList<>();
        SimHost host = new SimHost() {
            @Override
            public void onDepositUncertain(List<Jewel> batch) {
                for (Jewel j : batch) uncertainIds.add(j.id);
            }
        };
        host.putSource("fpA", 2);
        List<Jewel> plan = List.of(jewel("j1", "fpA"), jewel("j2", "fpA"));

        CollectEngine engine = new CollectEngine(host);
        engine.start(plan);
        for (int i = 0; i < 30 && engine.phase() != CollectEngine.Phase.WAIT_EMPTY; i++) {
            engine.tick();
        }
        assertEquals(CollectEngine.Phase.WAIT_EMPTY, engine.phase());

        engine.abortScreenClosed();
        assertFalse(engine.running());
        assertEquals(CollectEngine.StopReason.DEPOSIT_UNCERTAIN, host.stopReason);
        assertEquals(2, engine.lastUncertainDepositCount());
        assertEquals(List.of("j1", "j2"), uncertainIds);
        assertEquals(0, host.collected.size());

        // Same behavior on disconnect mid-WAIT_EMPTY
        List<String> disconnectUncertain = new ArrayList<>();
        SimHost host2 = new SimHost() {
            @Override
            public void onDepositUncertain(List<Jewel> batch) {
                for (Jewel j : batch) disconnectUncertain.add(j.id);
            }
        };
        host2.putSource("fpA", 2);
        CollectEngine engine2 = new CollectEngine(host2);
        engine2.start(plan);
        for (int i = 0; i < 30 && engine2.phase() != CollectEngine.Phase.WAIT_EMPTY; i++) {
            engine2.tick();
        }
        assertEquals(CollectEngine.Phase.WAIT_EMPTY, engine2.phase());

        engine2.abortDisconnect();
        assertFalse(engine2.running());
        assertEquals(CollectEngine.StopReason.DEPOSIT_UNCERTAIN, host2.stopReason);
        assertEquals(List.of("j1", "j2"), disconnectUncertain);
        assertEquals(0, host2.collected.size());
    }

    @Test
    void recordUncertainIdsWritesToCapturedStoreEvenAfterUnloadCurrent() {
        Store captured = new Store();
        Jewel j1 = jewel("j1", "fpA");
        Jewel j2 = jewel("j2", "fpA");
        AtomicInteger saved = new AtomicInteger();
        Store.unloadCurrent();

        Collector.recordUncertainIds(captured, List.of(j1, j2), saved::incrementAndGet);
        assertTrue(captured.uncertainCollected.contains("j1"));
        assertTrue(captured.uncertainCollected.contains("j2"));
        assertEquals(1, saved.get());
    }

    @Test
    void canonicalModifiersSignatureHandlesRawVaultGearDataLongAndByteArrays() throws Exception {
        CompoundTag rawL1 = TagParser.parseTag("{vaultGearData:[L;1L,2L,3L]}");
        CompoundTag rawL2 = TagParser.parseTag("{vaultGearData:[L;4L,5L,6L]}");
        String sigL1 = JewelReader.canonicalModifiersSignature(rawL1);
        String sigL2 = JewelReader.canonicalModifiersSignature(rawL2);

        CompoundTag rawB1 = TagParser.parseTag("{vaultGearData:[B;1b,2b,3b]}");
        CompoundTag rawB2 = TagParser.parseTag("{vaultGearData:[B;4b,5b,6b]}");
        String sigB1 = JewelReader.canonicalModifiersSignature(rawB1);
        String sigB2 = JewelReader.canonicalModifiersSignature(rawB2);

        if (JewelReader.isLeanJewelsAvailable()) {
            assertNotEquals(sigL1, sigL2);
            assertNotEquals(sigB1, sigB2);
        } else {
            assertEquals("", sigL1);
            assertEquals("", sigL2);
            assertEquals("", sigB1);
            assertEquals("", sigB2);
        }
    }

    @Test
    void canonicalModifiersSignatureDistinguishesAbilityCastParameters() throws Exception {
        CompoundTag nova = TagParser.parseTag(
                "{suffixes:[{attribute:\"the_vault:ability_cast_on_loot\",value:\"Nova\",rolledTier:0}]}");
        CompoundTag heal = TagParser.parseTag(
                "{suffixes:[{attribute:\"the_vault:ability_cast_on_loot\",value:\"Heal\",rolledTier:0}]}");
        CompoundTag novaVolatile = TagParser.parseTag(
                "{suffixes:[{attribute:\"the_vault:ability_cast_on_loot\",value:\"Nova\",rolledTier:2}],clientCache:{x:1}}");

        assertNotEquals(
                JewelReader.canonicalModifiersSignature(nova),
                JewelReader.canonicalModifiersSignature(heal)
        );
        assertEquals(
                JewelReader.canonicalModifiersSignature(nova),
                JewelReader.canonicalModifiersSignature(novaVolatile)
        );
    }

    @Test
    void screenCloseMidSplitStopsSafelyWithParkedSlotHint() {
        SimHost host = new SimHost();
        host.putSource("fpA", 64);
        List<Jewel> plan = List.of(jewel("j1", "fpA"), jewel("j2", "fpA"), jewel("j3", "fpA"));

        CollectEngine engine = new CollectEngine(host);
        engine.start(plan);
        for (int i = 0; i < 40 && engine.phase() != CollectEngine.Phase.SPLIT_RETURN; i++) {
            engine.tick();
        }
        assertEquals(CollectEngine.Phase.SPLIT_RETURN, engine.phase());

        engine.abortScreenClosed();
        assertFalse(engine.running());
        assertEquals(CollectEngine.StopReason.SCREEN_CLOSED, host.stopReason);
        assertEquals("inventory row 3, slot 4", host.stoppedParkedLabel);
        assertEquals(0, host.collected.size());
    }
}
