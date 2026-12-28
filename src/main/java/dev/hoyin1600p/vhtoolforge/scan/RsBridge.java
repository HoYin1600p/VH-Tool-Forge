package dev.hoyin1600p.vhtoolforge.scan;

import com.refinedmods.refinedstorage.RS;
import com.refinedmods.refinedstorage.api.network.grid.handler.IItemGridHandler;
import com.refinedmods.refinedstorage.blockentity.grid.WirelessGrid;
import com.refinedmods.refinedstorage.item.NetworkItem;
import com.refinedmods.refinedstorage.network.grid.GridItemInsertHeldMessage;
import com.refinedmods.refinedstorage.network.grid.GridItemPullMessage;
import com.refinedmods.refinedstorage.screen.grid.GridScreen;
import com.refinedmods.refinedstorage.screen.grid.stack.IGridStack;
import com.refinedmods.refinedstorage.screen.grid.stack.ItemGridStack;
import dev.hoyin1600p.vhtoolforge.model.Jewel;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.List;

/** Refined Storage grid access. Only touched when Refined Storage is loaded. */
final class RsBridge {
    static boolean is(Screen screen) {
        return screen instanceof GridScreen;
    }

    /** Returns a stable binding key for a bound RS wireless grid, or null otherwise. */
    static String wirelessBindingKey(Screen screen) {
        if (!(screen instanceof GridScreen gs)) return null;
        if (gs.getGrid() instanceof WirelessGrid wg) {
            ItemStack stack = wg.getStack();
            if (NetworkItem.isValid(stack)) {
                ResourceKey<Level> dim = NetworkItem.getDimension(stack);
                if (dim != null) {
                    return "node:" + dim.location() + ":"
                            + NetworkItem.getX(stack) + "," + NetworkItem.getY(stack) + "," + NetworkItem.getZ(stack);
                }
            }
        }
        return null;
    }

    static List<ItemStack> jewels(Screen screen) {
        List<ItemStack> out = new ArrayList<>();
        for (IGridStack gs : ((GridScreen) screen).getView().getAllStacks()) {
            if (!(gs instanceof ItemGridStack igs) || igs.getQuantity() <= 0) continue;
            ItemStack stack = igs.getStack();
            if (!JewelReader.isJewel(stack)) continue;
            int n = Math.min(igs.getQuantity(), JewelReader.MAX_COPIES_PER_ENTRY);
            for (int i = 0; i < n; i++) {
                ItemStack one = stack.copy();
                one.setCount(1);
                out.add(one);
            }
        }
        return out;
    }

    /** Asks the grid to put this jewel on the cursor (EXTRACT_SINGLE = exactly one copy onto cursor). */
    static boolean pull(Screen screen, Jewel j) {
        return pullKey(screen, j) != null;
    }

    /**
     * Asks the grid to put this jewel on the cursor and returns the exact SNBT of the picked
     * entry (empty string if picked without NBT), or {@code null} if not found / not dispatched.
     */
    static String pullKey(Screen screen, Jewel j) {
        String want = JewelReader.fingerprint(j);
        CompoundTag targetTag = JewelReader.parseTag(j);
        IGridStack pick = JewelMatch.pick(((GridScreen) screen).getView().getAllStacks(),
                gs -> gs instanceof ItemGridStack igs && igs.getQuantity() > 0
                        && JewelReader.matches(igs.getStack(), targetTag, j.snbt),
                gs -> gs instanceof ItemGridStack igs && igs.getQuantity() > 0
                        && JewelReader.isJewel(igs.getStack())
                        && want != null && want.equals(JewelReader.fingerprint(igs.getStack())));
        if (pick == null) return null;
        // Lean jewels stack to 64 in VH 4.0.4+: pull exactly one so we never take unplanned copies.
        RS.NETWORK_HANDLER.sendToServer(new GridItemPullMessage(pick.getId(), IItemGridHandler.EXTRACT_SINGLE));
        return pick instanceof ItemGridStack igs && igs.getStack().getTag() != null
                ? igs.getStack().getTag().toString()
                : "";
    }

    /** Puts the cursor stack back into the network. */
    static void putBack() {
        RS.NETWORK_HANDLER.sendToServer(new GridItemInsertHeldMessage(false));
    }

    private RsBridge() {}
}
