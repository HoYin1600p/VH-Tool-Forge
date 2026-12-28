package dev.hoyin1600p.vhtoolforge.collect;

import dev.hoyin1600p.vhtoolforge.VHToolForge;
import dev.hoyin1600p.vhtoolforge.data.Store;
import dev.hoyin1600p.vhtoolforge.model.Jewel;
import dev.hoyin1600p.vhtoolforge.model.Source;
import dev.hoyin1600p.vhtoolforge.model.SourceKeys;
import dev.hoyin1600p.vhtoolforge.scan.JewelReader;
import dev.hoyin1600p.vhtoolforge.scan.Scanner;
import dev.hoyin1600p.vhtoolforge.util.ContainerPull;
import dev.hoyin1600p.vhtoolforge.util.ModPaths;
import dev.hoyin1600p.vhtoolforge.util.Slots;
import dev.hoyin1600p.vhtoolforge.util.Text;
import dev.hoyin1600p.vhtoolforge.util.Toast;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Moves the planned jewels of the open storage into the chosen backpack (extracting individual copies
 * from AE2/RS networks, and depositing identical container stacks in batches when matched):
 * jewel onto the cursor, then a right-click on the backpack, which Sophisticated Backpacks turns into
 * "put the cursor item inside". Delegates the tick state machine to {@link CollectEngine}.
 */
public final class Collector {
    private static final CollectEngine ENGINE = new CollectEngine(new MenuHost());

    private static Screen screen;
    private static Store activeStore;
    private static String status = "";

    /** Whether a collection run is in progress. */
    public static boolean running() {
        return screen != null && ENGINE.running();
    }

    /** The storage screen currently being collected from, or null when idle. */
    public static Screen activeScreen() {
        return screen;
    }

    /** The latest collector status message. */
    public static String status() {
        return status;
    }

    /** Clears active collection state on disconnect/logout without touching live inventory. */
    public static void resetOnDisconnect() {
        try {
            if (ENGINE.running()) {
                ENGINE.abortDisconnect();
            } else {
                ENGINE.reset();
            }
        } finally {
            screen = null;
            activeStore = null;
            status = "";
        }
    }

    static void recordUncertainIds(Store target, List<Jewel> batch, Runnable saver) {
        if (target == null || batch == null) return;
        for (Jewel j : batch) {
            if (j != null && j.id != null) {
                target.uncertainCollected.add(j.id);
            }
        }
        if (saver != null) saver.run();
    }

    /** Planned jewels still in the storage this screen shows. */
    public static int pending(Screen s) {
        Source src = Scanner.sourceFor(s);
        return src == null ? 0 : Store.get().toCollect(src.key).size();
    }

    /** Starts collecting the planned jewels of the open storage, or sets a status message saying why it cannot. */
    public static void start(Screen s) {
        Store store = Store.get();
        Source src = Scanner.sourceFor(s);
        if (src == null || !(s instanceof AbstractContainerScreen<?> acs)) {
            status = I18n.get("message.vhtoolforge.not_a_storage");
            return;
        }
        Backpacks.Found bp = Backpacks.chosen(store.settings);
        if (bp == null) {
            status = I18n.get("message.vhtoolforge.no_backpack");
            return;
        }
        if (isOpenBackpackTarget(s, bp)) {
            status = I18n.get("message.vhtoolforge.stopped_same_backpack");
            return;
        }
        if (!acs.getMenu().getCarried().isEmpty()) {
            status = I18n.get("message.vhtoolforge.empty_cursor");
            return;
        }
        List<Jewel> toCollect = store.toCollect(src.key);
        if (toCollect.isEmpty()) {
            status = I18n.get("message.vhtoolforge.nothing_to_collect");
            return;
        }
        screen = s;
        activeStore = store;
        ENGINE.start(toCollect);
        VHToolForge.LOG.info("Collecting {} jewels from {}", toCollect.size(), src.key);
    }

    /** True when {@code s} is the same backpack instance currently selected as the collect destination. */
    public static boolean isOpenBackpackTarget(Screen s, Backpacks.Found bp) {
        if (s == null || bp == null || !(s instanceof AbstractContainerScreen<?> acs)) return false;
        if (bp.uuid() != null) {
            Source src = Scanner.sourceFor(s);
            if (src != null && src.key != null && src.key.equals(Scanner.handheldKey(SourceKeys.GLOBAL, bp.uuid()))) {
                return true;
            }
        }
        int bpMenuSlot = Backpacks.menuSlot(acs.getMenu(), bp.slot());
        if (bpMenuSlot >= 0) {
            Slot sl = Scanner.menuSlotAt(acs.getMenu(), bpMenuSlot);
            Minecraft mc = Minecraft.getInstance();
            if (sl != null && mc.player != null && !sl.mayPickup(mc.player)) {
                return true;
            }
        }
        return false;
    }

    /** Ends the run and shows the reason as the status and as a toast. */
    static void stop(String why) {
        Store st = activeStore;
        screen = null;
        ENGINE.reset();
        status = why;
        if (st != null) {
            if (!st.flushBeforeUnload()) Store.retainIfUnsaved(st);
        } else {
            Store.flushCurrent();
        }
        activeStore = null;
        Toast.show(why);
    }

    /** Advances the run by one client tick. */
    public static void tick() {
        if (screen == null || !ENGINE.running()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != screen || mc.player == null) {
            ENGINE.abortScreenClosed();
            return;
        }
        ENGINE.tick();
    }

    private static final class MenuHost implements CollectEngine.Host {
        private AbstractContainerScreen<?> acs() {
            return (AbstractContainerScreen<?>) screen;
        }

        private ItemStack carried() {
            return acs().getMenu().getCarried();
        }

        @Override
        public boolean isCursorEmpty() {
            return carried().isEmpty();
        }

        @Override
        public int cursorCount() {
            return carried().getCount();
        }

        @Override
        public boolean isCursorJewel() {
            return JewelReader.isJewel(carried());
        }

        @Override
        public boolean isCursorBackpack() {
            return Backpacks.isBackpack(carried());
        }

        @Override
        public String cursorFingerprint() {
            return JewelReader.fingerprint(carried());
        }

        @Override
        public String cursorExactKey() {
            ItemStack st = carried();
            return JewelReader.isJewel(st) && st.getTag() != null ? st.getTag().toString() : null;
        }

        @Override
        public boolean cursorMatchesExact(Jewel j) {
            return JewelReader.matches(carried(), j);
        }

        @Override
        public boolean isContainerSource() {
            return Scanner.kindOf(screen) == Source.Kind.CONTAINER;
        }

        @Override
        public int pullFromContainer(Jewel j) {
            int slot = Scanner.pullFromContainerSlot(acs(), j);
            if (slot == Scanner.CLICK_FAILED) {
                ENGINE.abortClickFailed();
                return -1;
            }
            return slot;
        }

        @Override
        public ContainerPull pullFromContainerKey(Jewel j) {
            ContainerPull res = Scanner.pullFromContainerResult(acs(), j);
            if (res == null) return null;
            if (res.slot() == Scanner.CLICK_FAILED) {
                ENGINE.abortClickFailed();
                return null;
            }
            return res;
        }

        @Override
        public boolean pullFromNetwork(Jewel j) {
            return Scanner.pull(screen, j);
        }

        @Override
        public String pullFromNetworkKey(Jewel j) {
            return Scanner.pullNetworkKey(screen, j);
        }

        private Store store() {
            return activeStore != null ? activeStore : Store.get();
        }

        @Override
        public boolean isSameBackpack() {
            return isOpenBackpackTarget(screen, Backpacks.chosen(store().settings));
        }

        @Override
        public boolean putBackToNetwork() {
            return Scanner.putBack(screen);
        }

        @Override
        public int findTempSlot(int minCapacity, int pulledSlot, int backpackSlot) {
            return Scanner.findEmptySlot(acs(), carried(), minCapacity, pulledSlot, backpackSlot);
        }

        @Override
        public String slotLabel(int slot) {
            Slot sl = Scanner.menuSlotAt(acs().getMenu(), slot);
            if (sl == null) return "inventory";
            if (Slots.isPlayerInventory(sl) && sl.getContainerSlot() >= 0 && sl.getContainerSlot() < 36) {
                return Backpacks.slotName(sl.getContainerSlot());
            }
            return "slot " + slot;
        }

        @Override
        public int backpackSlot() {
            Backpacks.Found bp = Backpacks.chosen(store().settings);
            return bp == null ? -1 : Backpacks.menuSlot(acs().getMenu(), bp.slot());
        }

        @Override
        public boolean isSlotBackpack(int slot) {
            Slot sl = Scanner.menuSlotAt(acs().getMenu(), slot);
            if (sl == null) return false;
            ItemStack st = sl.getItem();
            return Backpacks.isBackpack(st) && st.getCount() == 1;
        }

        @Override
        public boolean isValidSlot(int slot) {
            return slot >= 0 && slot < Scanner.menuSlotCount(acs().getMenu());
        }

        @Override
        public boolean isSlotEmpty(int slot) {
            Slot sl = Scanner.menuSlotAt(acs().getMenu(), slot);
            return sl != null && sl.getItem().isEmpty();
        }

        @Override
        public int slotCount(int slot) {
            Slot sl = Scanner.menuSlotAt(acs().getMenu(), slot);
            return sl != null ? sl.getItem().getCount() : 0;
        }

        @Override
        public int slotMaxStackForCursor(int slot) {
            Slot sl = Scanner.menuSlotAt(acs().getMenu(), slot);
            return sl != null ? sl.getMaxStackSize(carried()) : 0;
        }

        @Override
        public boolean canSlotPlaceCursor(int slot) {
            Slot sl = Scanner.menuSlotAt(acs().getMenu(), slot);
            return sl != null && sl.mayPlace(carried());
        }

        @Override
        public boolean canReturnCursorFully(int slot) {
            Slot sl = Scanner.menuSlotAt(acs().getMenu(), slot);
            ItemStack cursor = carried();
            if (sl == null || cursor.isEmpty() || !sl.mayPlace(cursor)) return false;
            int max = sl.getMaxStackSize(cursor);
            if (sl.getItem().isEmpty()) return max >= cursor.getCount();
            return (max - sl.getItem().getCount()) >= cursor.getCount();
        }

        @Override
        public void onWarn(String message) {
            VHToolForge.LOG.warn("Collector warning: {}", message);
        }

        @Override
        public boolean slotMatchesJewel(int slot, String expectedFingerprint) {
            Slot sl = Scanner.menuSlotAt(acs().getMenu(), slot);
            if (sl == null || expectedFingerprint == null) return false;
            ItemStack st = sl.getItem();
            return JewelReader.isJewel(st) && expectedFingerprint.equals(JewelReader.fingerprint(st));
        }

        @Override
        public boolean slotMatchesExactKey(int slot, String expectedExactKey) {
            Slot sl = Scanner.menuSlotAt(acs().getMenu(), slot);
            if (sl == null || expectedExactKey == null) return false;
            ItemStack st = sl.getItem();
            return JewelReader.isJewel(st) && st.getTag() != null && expectedExactKey.equals(st.getTag().toString());
        }

        @Override
        public void rightClick(int slot) {
            click(slot, 1);
        }

        @Override
        public void leftClick(int slot) {
            click(slot, 0);
        }

        @Override
        public String exactKeyOf(Jewel j) {
            return j == null ? null : j.snbt;
        }

        @Override
        public boolean hasSafeSpaceFor(Jewel j) {
            if (j == null) return false;
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null) return false;
            ItemStack targetStack = JewelReader.stackOf(j);
            if (targetStack.isEmpty()) return false;
            int bpSlot = backpackSlot();
            Slot bpMenuSlot = bpSlot >= 0 ? Scanner.menuSlotAt(acs().getMenu(), bpSlot) : null;
            ItemStack bpStack = bpMenuSlot != null ? bpMenuSlot.getItem() : ItemStack.EMPTY;
            // Require at least one genuinely empty main inventory slot (0..35) so Escape or a
            // backpack swap always has safe space without dropping items onto the ground.
            for (Slot s : Scanner.menuSlots(acs().getMenu())) {
                if (Slots.isMainPlayerInventory(s) && s.isActive() && s.getItem().isEmpty()
                        && s.mayPickup(mc.player)
                        && s.mayPlace(targetStack) && s.getMaxStackSize(targetStack) >= 1
                        && (bpStack.isEmpty() || (s.mayPlace(bpStack) && s.getMaxStackSize(bpStack) >= 1))) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean hasTwoEmptyMainSlots() {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null) return false;
            ItemStack targetStack = carried();
            int bpSlot = backpackSlot();
            Slot bpMenuSlot = bpSlot >= 0 ? Scanner.menuSlotAt(acs().getMenu(), bpSlot) : null;
            ItemStack bpStack = bpMenuSlot != null ? bpMenuSlot.getItem() : ItemStack.EMPTY;
            int empty = 0;
            for (Slot s : Scanner.menuSlots(acs().getMenu())) {
                if (Slots.isMainPlayerInventory(s) && s.isActive() && s.getItem().isEmpty()
                        && s.mayPickup(mc.player)
                        && (targetStack.isEmpty()
                                ? s.getMaxStackSize() >= 1
                                : (s.mayPlace(targetStack) && s.getMaxStackSize(targetStack) >= 1))
                        && (bpStack.isEmpty() || (s.mayPlace(bpStack) && s.getMaxStackSize(bpStack) >= 1))) {
                    if (++empty >= 2) return true;
                }
            }
            return false;
        }

        private void click(int slot, int button) {
            if (!Scanner.clickSlot(acs(), slot, button, ClickType.PICKUP)) {
                ENGINE.abortClickFailed();
            }
        }

        @Override
        public int confirmTicks() {
            Minecraft mc = Minecraft.getInstance();
            if (mc.getConnection() != null && mc.player != null) {
                PlayerInfo info = mc.getConnection().getPlayerInfo(mc.player.getUUID());
                if (info != null) {
                    int latencyMs = Math.max(0, info.getLatency());
                    return Math.max(4, Math.min(20, latencyMs / 50 + 3));
                }
            }
            return CollectEngine.CONFIRM_TICKS;
        }

        @Override
        public String fingerprintOf(Jewel j) {
            return JewelReader.fingerprint(j);
        }

        @Override
        public void onCollected(List<Jewel> collected) {
            Store st = store();
            for (Jewel j : collected) {
                st.collected.add(j.id);
                st.removeMatchingJewel(j, JewelReader::fingerprint);
            }
            st.save();
        }

        @Override
        public void onDepositUncertain(List<Jewel> batch) {
            Store st = store();
            recordUncertainIds(st, batch, st::save);
        }

        @Override
        public void rollbackLastBatch(List<Jewel> batch) {
            Store st = store();
            st.restoreBatch(batch);
            st.save();
        }

        @Override
        public void onMismatch(Jewel expected) {
            dumpMismatch(expected, carried());
        }

        @Override
        public void onNextJewel(int indexOneBased) {
            status = I18n.get("message.vhtoolforge.collecting", indexOneBased);
        }

        @Override
        public void onStop(CollectEngine.StopReason reason, String parkedSlotLabel,
                           int moved, int missing, int returned) {
            String msg = formatStop(reason, parkedSlotLabel, moved, missing, returned);
            Store st = activeStore;
            screen = null;
            status = msg;
            if (st != null) {
                if (!st.flushBeforeUnload()) Store.retainIfUnsaved(st);
            } else {
                Store.flushCurrent();
            }
            activeStore = null;
            Toast.show(msg);
            if ((reason == CollectEngine.StopReason.SCREEN_CLOSED
                    || reason == CollectEngine.StopReason.DEPOSIT_UNCERTAIN
                    || (parkedSlotLabel != null && !parkedSlotLabel.isBlank()))
                    && Minecraft.getInstance().player != null) {
                Minecraft.getInstance().player.displayClientMessage(new TextComponent(msg), false);
            }
        }
    }

    private static String formatStop(CollectEngine.StopReason reason, String parkedSlotLabel,
                                     int moved, int missing, int returned) {
        String base = switch (reason) {
            case DONE -> {
                String missingNote = missing > 0
                        ? I18n.get("message.vhtoolforge.collect_done_missing", missing) : "";
                String returnedNote = returned > 0
                        ? I18n.get("message.vhtoolforge.collect_done_returned", returned, Text.jewels(returned)) : "";
                yield I18n.get("message.vhtoolforge.collect_done",
                        moved, Text.jewels(moved), missingNote, returnedNote);
            }
            case SCREEN_CLOSED -> I18n.get("message.vhtoolforge.stopped_screen_closed");
            case DEPOSIT_UNCERTAIN -> I18n.get("message.vhtoolforge.stopped_deposit_uncertain",
                    Math.max(1, ENGINE.lastUncertainDepositCount()));
            case CURSOR_BUSY -> I18n.get("message.vhtoolforge.stopped_cursor_busy");
            case UNPLANNED -> I18n.get("message.vhtoolforge.stopped_unplanned");
            case PUT_BACK_FAILED -> I18n.get("message.vhtoolforge.stopped_put_back_failed");
            case NO_BACKPACK -> I18n.get("message.vhtoolforge.stopped_no_backpack");
            case SAME_BACKPACK -> I18n.get("message.vhtoolforge.stopped_same_backpack");
            case NO_SAFE_SPACE -> I18n.get("message.vhtoolforge.stopped_no_safe_space");
            case CLICK_FAILED -> I18n.get("message.vhtoolforge.stopped_click_failed");
            case BACKPACK_FULL -> I18n.get("message.vhtoolforge.stopped_backpack_full");
            case BACKPACK_SWAP -> I18n.get("message.vhtoolforge.stopped_backpack_swap");
            case BACKPACK_SWAP_UNVERIFIED -> I18n.get("message.vhtoolforge.stopped_backpack_swap_unverified");
            case CURSOR_TAMPERED -> I18n.get("message.vhtoolforge.stopped_cursor_tampered");
            case PHASE_STALLED -> I18n.get("message.vhtoolforge.stopped_phase_stalled");
            case SLOT_REJECTED -> I18n.get("message.vhtoolforge.stopped_slot_rejected");
        };
        if (parkedSlotLabel != null && !parkedSlotLabel.isBlank()) {
            return base + " " + I18n.get("message.vhtoolforge.parked_slot_hint", parkedSlotLabel);
        }
        return base;
    }

    /** Writes what was expected and what arrived to config/vhtoolforge/debug, to diagnose storage mismatches. */
    private static void dumpMismatch(Jewel expected, ItemStack carried) {
        try {
            Path dir = ModPaths.debugDir();
            Files.createDirectories(dir);
            Source src = Scanner.sourceFor(screen);
            StringBuilder sb = new StringBuilder();
            sb.append("storage: ").append(src == null ? "?" : src.key).append('\n');
            sb.append("expected id: ").append(expected.id).append('\n');
            sb.append("expected fingerprint: ").append(JewelReader.fingerprint(expected)).append('\n');
            sb.append("expected nbt: ").append(expected.snbt).append('\n');
            sb.append("received fingerprint: ").append(JewelReader.fingerprint(carried)).append('\n');
            sb.append("received nbt: ").append(carried.getTag()).append('\n');
            Files.writeString(dir.resolve("mismatch-" + System.currentTimeMillis() + ".txt"), sb.toString());
            VHToolForge.LOG.warn("Collect mismatch at {}: expected {} got {}", src == null ? "?" : src.key,
                    JewelReader.fingerprint(expected), JewelReader.fingerprint(carried));
        } catch (Exception e) {
            VHToolForge.LOG.error("Could not write mismatch report", e);
        }
    }

    private Collector() {}
}
