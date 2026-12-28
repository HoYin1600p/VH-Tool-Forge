package dev.hoyin1600p.vhtoolforge.util;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/** Shared Sophisticated Backpacks ItemStack helpers without pulling in collect/scan packages. */
public final class BackpackItems {
    /** Whether the stack is a Sophisticated Backpacks backpack. */
    public static boolean isBackpack(ItemStack stack) {
        if (stack.isEmpty()) return false;
        ResourceLocation id = stack.getItem().getRegistryName();
        return id != null && "sophisticatedbackpacks".equals(id.getNamespace()) && id.getPath().contains("backpack");
    }

    /** The backpack's contents UUID, or null if it has none. */
    public static String uuidOf(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        if (tag != null && tag.hasUUID("contentsUuid")) return tag.getUUID("contentsUuid").toString();
        return null;
    }

    private BackpackItems() {}
}
