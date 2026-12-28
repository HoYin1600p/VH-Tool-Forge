package dev.hoyin1600p.vhtoolforge.util;

import dev.hoyin1600p.vhtoolforge.VHToolForge;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.SlotItemHandler;
import net.minecraftforge.items.wrapper.InvWrapper;
import net.minecraftforge.items.wrapper.PlayerArmorInvWrapper;
import net.minecraftforge.items.wrapper.PlayerMainInvWrapper;
import net.minecraftforge.items.wrapper.PlayerOffhandInvWrapper;
import net.minecraftforge.items.wrapper.RangedWrapper;

import java.lang.reflect.Field;

/** Menu slot helpers. */
public final class Slots {
    private static final int MAIN_INVENTORY_SIZE = 36;
    private static final Field RANGED_COMPOSE = resolveComposeField();
    private static boolean loggedOffhandComposeMissing;

    private static Field resolveComposeField() {
        try {
            Field f = RangedWrapper.class.getDeclaredField("compose");
            f.setAccessible(true);
            return f;
        } catch (NoSuchFieldException | SecurityException | LinkageError e) {
            return null;
        }
    }

    /**
     * True if the slot belongs to the player's own inventory (hotbar, main, armor, or offhand),
     * including Forge {@link SlotItemHandler} wrappers around it, not the opened storage.
     */
    public static boolean isPlayerInventory(Slot slot) {
        Minecraft mc = Minecraft.getInstance();
        if (slot == null || mc.player == null) return false;
        Inventory playerInv = mc.player.getInventory();
        if (slot.container == playerInv) return true;
        if (slot instanceof SlotItemHandler sih) {
            return isPlayerItemHandler(sih.getItemHandler(), playerInv);
        }
        return false;
    }

    /**
     * True if the slot belongs strictly to the player's main inventory or hotbar (indices 0-35),
     * excluding armor and offhand slots/wrappers so slot index 0 cannot collide with hotbar slot 0.
     */
    public static boolean isMainPlayerInventory(Slot slot) {
        Minecraft mc = Minecraft.getInstance();
        if (slot == null || mc.player == null) return false;
        Inventory playerInv = mc.player.getInventory();
        int idx = slot.getContainerSlot();
        if (idx < 0 || idx >= MAIN_INVENTORY_SIZE) return false;
        if (slot.container == playerInv) return true;
        if (slot instanceof SlotItemHandler sih) {
            IItemHandler handler = sih.getItemHandler();
            if (handler instanceof PlayerMainInvWrapper main) {
                return main.getInventoryPlayer() == playerInv;
            }
            if (handler instanceof PlayerArmorInvWrapper || handler instanceof PlayerOffhandInvWrapper) {
                return false;
            }
            if (handler instanceof InvWrapper inv) {
                return inv.getInv() == playerInv;
            }
        }
        return false;
    }

    private static boolean isPlayerItemHandler(IItemHandler handler, Inventory playerInv) {
        if (handler == null) return false;
        if (handler instanceof PlayerMainInvWrapper main) {
            return main.getInventoryPlayer() == playerInv;
        }
        if (handler instanceof PlayerArmorInvWrapper armor) {
            return armor.getInventoryPlayer() == playerInv;
        }
        if (handler instanceof PlayerOffhandInvWrapper offhand) {
            return isOffhandForPlayer(offhand, playerInv);
        }
        if (handler instanceof InvWrapper inv) {
            return inv.getInv() == playerInv;
        }
        return false;
    }

    private static boolean isOffhandForPlayer(PlayerOffhandInvWrapper offhand, Inventory playerInv) {
        if (RANGED_COMPOSE == null) {
            if (!loggedOffhandComposeMissing) {
                loggedOffhandComposeMissing = true;
                VHToolForge.LOG.warn("Missing RangedWrapper.compose field; treating offhand slot as non-player");
            }
            return false;
        }
        try {
            Object compose = RANGED_COMPOSE.get(offhand);
            if (compose instanceof InvWrapper inv) {
                return inv.getInv() == playerInv;
            }
        } catch (IllegalAccessException | RuntimeException e) {
            if (!loggedOffhandComposeMissing) {
                loggedOffhandComposeMissing = true;
                VHToolForge.LOG.warn(
                        "Could not inspect PlayerOffhandInvWrapper.compose; treating offhand slot as non-player", e);
            }
            return false;
        }
        return false;
    }

    private Slots() {}
}
