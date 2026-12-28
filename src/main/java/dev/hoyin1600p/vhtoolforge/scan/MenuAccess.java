package dev.hoyin1600p.vhtoolforge.scan;

import dev.hoyin1600p.vhtoolforge.VHToolForge;
import dev.hoyin1600p.vhtoolforge.util.Slots;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.ResultSlot;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Menu slot access, safe click dispatch, and optional Sophisticated Core reflection helpers. */
final class MenuAccess {
    private static final Class<?> SC_MENU_CLASS =
            resolveClass("net.p3pp3rf1y.sophisticatedcore.common.gui.StorageContainerMenuBase");
    private static final Field SC_REAL_SLOTS = resolveField(SC_MENU_CLASS, "realInventorySlots");
    private static final Method SC_STORAGE_SLOT_COUNT =
            resolveMethod(SC_MENU_CLASS, "getNumberOfStorageInventorySlots");
    private static final Method SC_SLOT_UPGRADE_CONTAINER =
            resolveMethod(SC_MENU_CLASS, "getSlotUpgradeContainer", Slot.class);
    private static final Method SC_GET_BLOCK_POS = resolveMethod(SC_MENU_CLASS, "getBlockPosition");
    private static final Method SC_IS_FIRST_LEVEL = resolveMethod(SC_MENU_CLASS, "isFirstLevelStorage");
    private static final Method SC_GET_STORAGE_WRAPPER = resolveMethod(SC_MENU_CLASS, "getStorageWrapper");
    private static final Class<?> SC_STORAGE_WRAPPER_CLASS =
            resolveClass("net.p3pp3rf1y.sophisticatedcore.api.IStorageWrapper");
    private static final Method SC_GET_CONTENTS_UUID = resolveMethod(SC_STORAGE_WRAPPER_CLASS, "getContentsUuid");
    private static final Class<?> SC_SCREEN_CLASS =
            resolveClass("net.p3pp3rf1y.sophisticatedcore.client.gui.StorageScreenBase");
    private static final Method SC_HANDLE_CLICK = resolveDeclaredMethod(
            SC_SCREEN_CLASS, "handleInventoryMouseClick", int.class, int.class, ClickType.class);

    static boolean isSophisticatedMenu(AbstractContainerMenu menu) {
        return SC_MENU_CLASS != null && SC_MENU_CLASS.isInstance(menu);
    }

    /**
     * Real inventory slots for a menu. For Sophisticated Core menus this returns {@code realInventorySlots}
     * (excluding separate upgrade slots); for all other menus this returns {@code menu.slots}.
     */
    @SuppressWarnings("unchecked")
    static List<Slot> menuSlots(AbstractContainerMenu menu) {
        if (menu == null) return List.of();
        if (isSophisticatedMenu(menu) && SC_REAL_SLOTS != null) {
            try {
                Object val = SC_REAL_SLOTS.get(menu);
                if (val instanceof List<?> list) return (List<Slot>) list;
            } catch (IllegalAccessException | RuntimeException ignored) {
                VHToolForge.LOG.debug("Failed to read Sophisticated realInventorySlots", ignored);
            }
        }
        return menu.slots;
    }

    static int menuSlotCount(AbstractContainerMenu menu) {
        return menuSlots(menu).size();
    }

    static Slot menuSlotAt(AbstractContainerMenu menu, int index) {
        List<Slot> slots = menuSlots(menu);
        return index >= 0 && index < slots.size() ? slots.get(index) : null;
    }

    /**
     * Dispatches a container click. Routes Sophisticated Core screens through
     * {@code StorageScreenBase#handleInventoryMouseClick(int, int, ClickType)} so remote
     * change diffs are built against {@code realInventorySlots} rather than compacted {@code menu.slots}.
     */
    static boolean clickSlot(AbstractContainerScreen<?> acs, int slotIndex, int mouseButton, ClickType type) {
        if (acs == null) return false;
        AbstractContainerMenu menu = acs.getMenu();
        if (SC_SCREEN_CLASS != null && SC_SCREEN_CLASS.isInstance(acs)) {
            if (SC_HANDLE_CLICK != null) {
                try {
                    SC_HANDLE_CLICK.invoke(acs, slotIndex, mouseButton, type);
                    return true;
                } catch (InvocationTargetException e) {
                    VHToolForge.LOG.warn("Sophisticated native click failed at slot {}; not replaying via vanilla",
                            slotIndex, e.getCause());
                    return false;
                } catch (IllegalAccessException | IllegalArgumentException | LinkageError e) {
                    VHToolForge.LOG.debug("Sophisticated native click inaccessible", e);
                }
            }
            if (menuSlots(menu).size() != menu.slots.size()) return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.gameMode == null || mc.player == null) return false;
        mc.gameMode.handleInventoryMouseClick(menu.containerId, slotIndex, mouseButton, type, mc.player);
        return true;
    }

    static boolean isStorageSlot(AbstractContainerMenu menu, Slot s) {
        if (Slots.isPlayerInventory(s) || s instanceof ResultSlot) return false;
        if (!isSophisticatedMenu(menu)) return true;
        if (SC_STORAGE_SLOT_COUNT != null) {
            try {
                Object res = SC_STORAGE_SLOT_COUNT.invoke(menu);
                if (res instanceof Integer count && s.index >= count) return false;
            } catch (Exception | LinkageError e) {
                VHToolForge.LOG.debug("Sophisticated storage slot count query failed", e);
            }
        }
        if (SC_SLOT_UPGRADE_CONTAINER != null) {
            try {
                Object res = SC_SLOT_UPGRADE_CONTAINER.invoke(menu, s);
                if (res instanceof Optional<?> opt && opt.isPresent()) return false;
            } catch (Exception | LinkageError e) {
                VHToolForge.LOG.debug("Sophisticated upgrade slot check failed", e);
            }
        }
        return true;
    }

    static int findEmptySlot(AbstractContainerScreen<?> acs, ItemStack stack, int minCapacity, int... excludeSlots) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return -1;
        for (Slot s : menuSlots(acs.getMenu())) {
            if (!Slots.isMainPlayerInventory(s)
                    || !s.isActive()
                    || !s.getItem().isEmpty()
                    || !s.mayPlace(stack)
                    || !s.mayPickup(mc.player)
                    || s.getMaxStackSize(stack) < minCapacity) {
                continue;
            }
            if (!isExcluded(s.index, excludeSlots)) return s.index;
        }
        return -1;
    }

    private static boolean isExcluded(int slotIndex, int... excludeSlots) {
        for (int ex : excludeSlots) {
            if (slotIndex == ex) return true;
        }
        return false;
    }

    static BlockPos sophisticatedBlockPos(AbstractContainerMenu menu) {
        if (!isSophisticatedMenu(menu) || SC_GET_BLOCK_POS == null) return null;
        try {
            Object res = SC_GET_BLOCK_POS.invoke(menu);
            if (res instanceof Optional<?> opt && opt.isPresent() && opt.get() instanceof BlockPos pos) {
                return pos;
            }
        } catch (Exception | LinkageError e) {
            VHToolForge.LOG.debug("Sophisticated block position lookup failed", e);
        }
        return null;
    }

    static boolean sophisticatedIsFirstLevel(AbstractContainerMenu menu) {
        if (!isSophisticatedMenu(menu) || SC_IS_FIRST_LEVEL == null) return false;
        try {
            return Boolean.TRUE.equals(SC_IS_FIRST_LEVEL.invoke(menu));
        } catch (Exception | LinkageError e) {
            VHToolForge.LOG.debug("Sophisticated first-level storage check failed", e);
            return false;
        }
    }

    static String sophisticatedContentsUuid(AbstractContainerMenu menu) {
        if (!isSophisticatedMenu(menu) || SC_GET_STORAGE_WRAPPER == null || SC_GET_CONTENTS_UUID == null) return null;
        try {
            Object wrapper = SC_GET_STORAGE_WRAPPER.invoke(menu);
            if (wrapper == null) return null;
            Object res = SC_GET_CONTENTS_UUID.invoke(wrapper);
            if (res instanceof Optional<?> opt && opt.isPresent() && opt.get() instanceof UUID uuid) {
                return uuid.toString();
            }
        } catch (Exception | LinkageError e) {
            VHToolForge.LOG.debug("Sophisticated contents UUID lookup failed", e);
        }
        return null;
    }

    private static Class<?> resolveClass(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static Field resolveField(Class<?> cls, String name) {
        if (cls == null) return null;
        try {
            Field f = cls.getField(name);
            f.setAccessible(true);
            return f;
        } catch (NoSuchFieldException | SecurityException | LinkageError e) {
            return null;
        }
    }

    private static Method resolveMethod(Class<?> cls, String name, Class<?>... params) {
        if (cls == null) return null;
        try {
            Method m = cls.getMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException | SecurityException | LinkageError e) {
            return null;
        }
    }

    private static Method resolveDeclaredMethod(Class<?> cls, String name, Class<?>... params) {
        if (cls == null) return null;
        try {
            Method m = cls.getDeclaredMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException | SecurityException | LinkageError e) {
            return null;
        }
    }

    private MenuAccess() {}
}
