package dev.hoyin1600p.vhtoolforge.stat;

import iskallia.vault.gear.attribute.VaultGearAttribute;
import iskallia.vault.gear.attribute.VaultGearAttributeRegistry;
import net.minecraft.resources.ResourceLocation;

/** Optional Vault Hunters gear attribute lookups guarded against older VH builds. */
public final class VhAttributes {
    private static volatile boolean looterResolved;
    private static VaultGearAttribute<Boolean> looterAttr;

    /**
     * Resolves {@code the_vault:looter_affinity} through the attribute registry instead of
     * referencing {@code ModGearAttributes.LOOTER_AFFINITY} directly, which throws
     * {@link NoSuchFieldError} on older Vault Hunters builds (e.g. 3.21.6, 20.0.3, Wolds).
     */
    @SuppressWarnings("unchecked")
    public static VaultGearAttribute<Boolean> looterAttr() {
        if (looterResolved) return looterAttr;
        synchronized (VhAttributes.class) {
            if (looterResolved) return looterAttr;
            try {
                if (VaultGearAttributeRegistry.getRegistry() == null) return null;
                ResourceLocation id = ResourceLocation.tryParse("the_vault:" + StatIds.LOOTER_AFFINITY);
                VaultGearAttribute<?> attr = id == null ? null : VaultGearAttributeRegistry.getAttribute(id);
                if (attr != null) looterAttr = (VaultGearAttribute<Boolean>) attr;
                looterResolved = true;
            } catch (LinkageError | RuntimeException ignored) {
                return null;
            }
            return looterAttr;
        }
    }

    /** True if the active Vault Hunters jar registers {@code the_vault:looter_affinity}. */
    public static boolean supportsLooterAffinity() {
        return looterAttr() != null;
    }

    private VhAttributes() {}
}
