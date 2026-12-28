package dev.hoyin1600p.vhtoolforge.scan;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.hoyin1600p.vhtoolforge.VHToolForge;
import dev.hoyin1600p.vhtoolforge.model.Jewel;
import dev.hoyin1600p.vhtoolforge.stat.Stats;
import iskallia.vault.gear.VaultGearState;
import iskallia.vault.gear.attribute.VaultGearModifier;
import iskallia.vault.gear.attribute.type.VaultGearAttributeTypeMerger;
import iskallia.vault.gear.data.VaultGearData;
import iskallia.vault.init.ModGearAttributes;
import iskallia.vault.init.ModItems;
import iskallia.vault.item.tool.JewelItem;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Turns a jewel ItemStack into the planner's {@link Jewel}, using VH's own gear data reader. */
public final class JewelReader {
    /** Most copies of one stack or grid entry that a scan counts, so a huge stack cannot flood the list. */
    static final int MAX_COPIES_PER_ENTRY = 64;

    private static final Method LEAN_COPY = resolveLeanCopy();

    private static Method resolveLeanCopy() {
        try {
            Class<?> cls = Class.forName("iskallia.vault.item.tool.LeanJewels");
            return cls.getMethod("leanCopy", ItemStack.class);
        } catch (ClassNotFoundException | NoSuchMethodException | LinkageError e) {
            return null;
        }
    }

    private static ItemStack normalizeForPlanning(ItemStack stack) {
        if (LEAN_COPY == null) return stack;
        try {
            Object res = LEAN_COPY.invoke(null, stack);
            return res instanceof ItemStack normalized ? normalized : stack;
        } catch (Exception | LinkageError e) {
            return stack;
        }
    }

    /** Whether {@code LeanJewels.leanCopy(ItemStack)} is present in this Vault Hunters jar. */
    public static boolean isLeanJewelsAvailable() {
        return LEAN_COPY != null;
    }

    /** Whether the item type is a jewel item. */
    public static boolean isJewel(Item item) {
        return item instanceof JewelItem;
    }

    /** Whether the stack is a jewel item (identified or not). */
    public static boolean isJewel(ItemStack stack) {
        return !stack.isEmpty() && isJewel(stack.getItem());
    }

    /**
     * Reads one jewel. Returns null for anything that is not an identified jewel with a size
     * (unidentified jewels have no size or stats yet).
     */
    public static Jewel read(ItemStack stack, String sourceKey, Map<String, Integer> seen) {
        if (!isJewel(stack) || stack.getTag() == null) return null;
        Jewel j = new Jewel();
        if (!populateNormalizedAttributes(j, stack)) return null;

        j.sourceKey = sourceKey;
        j.name = stack.getHoverName().getString();
        j.snbt = stack.getTag().toString();
        String hash = sha1(j.snbt);
        if (seen == null) seen = new HashMap<>();
        int n = seen.merge(hash, 1, Integer::sum);
        j.id = sourceKey + "|" + hash + "|" + n;
        return j;
    }

    /**
     * Rebuilds normalized planning attributes ({@code size}, {@code level}, {@code nums},
     * {@code flags}, {@code extras}, {@code uniqueKey}) from {@code j.snbt}.
     * Returns false safely if {@code j.snbt} is missing/invalid or Minecraft/VH registries are not ready.
     */
    public static boolean reparseFromSnbt(Jewel j) {
        if (j == null || j.snbt == null || j.snbt.isBlank()) return false;
        if (ModItems.JEWEL == null || ModGearAttributes.JEWEL_SIZE == null
                || ModGearAttributes.UNIQUE_ITEM_KEY == null) {
            return false;
        }
        try {
            CompoundTag tag = TagParser.parseTag(j.snbt);
            ItemStack stack = new ItemStack(ModItems.JEWEL);
            stack.setTag(tag);
            Jewel parsed = new Jewel();
            if (!populateNormalizedAttributes(parsed, stack)) return false;
            j.size = parsed.size;
            j.level = parsed.level;
            j.nums = parsed.nums;
            j.flags = parsed.flags;
            j.extras = parsed.extras;
            j.uniqueKey = parsed.uniqueKey;
            return true;
        } catch (Exception | LinkageError e) {
            return false;
        }
    }

    private static boolean populateNormalizedAttributes(Jewel target, ItemStack stack) {
        ItemStack norm = normalizeForPlanning(stack);
        VaultGearData data;
        try {
            data = VaultGearData.read(norm);
        } catch (RuntimeException | LinkageError e) {
            VHToolForge.LOG.warn("Skipping jewel with unreadable gear data", e);
            return false;
        }
        if (data.getState() != VaultGearState.IDENTIFIED) return false;
        Optional<Integer> sizeOpt = data.getFirstValue(ModGearAttributes.JEWEL_SIZE);
        if (sizeOpt.isEmpty()) return false;

        Map<String, Double> nums = new LinkedHashMap<>();
        Set<String> flags = new LinkedHashSet<>();
        Set<String> extras = new LinkedHashSet<>();
        for (VaultGearModifier.AffixType affix : VaultGearModifier.AffixType.explicits()) {
            for (VaultGearModifier<?> mod : data.getModifiers(affix)) {
                ResourceLocation id = mod.getAttribute().getRegistryName();
                if (id == null) continue;
                String stat = id.getPath();
                Object v = mod.getValue();
                if (v instanceof Boolean b) {
                    if (b) flags.add(stat);
                } else if (v instanceof Number n && Stats.num(stat) != null) {
                    nums.merge(stat, n.doubleValue(), Double::sum);
                } else {
                    extras.add(Stats.name(stat));
                }
            }
        }
        List<ResourceLocation> uniques = data.get(ModGearAttributes.UNIQUE_ITEM_KEY, VaultGearAttributeTypeMerger.asList());

        target.size = sizeOpt.get();
        // LeanJewels.makeLean() does not copy itemLevel, and ToolItem.applyJewel() sets
        // Math.max(toolData.getItemLevel(), leanData.getItemLevel()), so normalized itemLevel
        // matches actual applyJewel behavior across both pre-4.0 and 4.0.4+/3.22.4+ jars.
        target.level = data.getItemLevel();
        target.nums = nums;
        target.flags = flags;
        target.extras = extras;
        target.uniqueKey = uniques.isEmpty() ? null : uniques.get(0).toString();
        return true;
    }

    /** Rebuilds the jewel's ItemStack from its stored NBT, for icons and tooltips; returns EMPTY if SNBT fails to parse. */
    public static ItemStack stackOf(Jewel j) {
        if (j == null || j.snbt == null) return ItemStack.EMPTY;
        try {
            CompoundTag tag = TagParser.parseTag(j.snbt);
            ItemStack stack = new ItemStack(ModItems.JEWEL);
            stack.setTag(tag);
            return stack;
        } catch (CommandSyntaxException e) {
            return ItemStack.EMPTY;
        }
    }

    /** Parses {@code j.snbt} into a {@link CompoundTag}, or returns null if missing or invalid. */
    public static CompoundTag parseTag(Jewel j) {
        if (j == null || j.snbt == null) return null;
        try {
            return TagParser.parseTag(j.snbt);
        } catch (CommandSyntaxException e) {
            return null;
        }
    }

    /** True if a stack in storage is this exact jewel (same NBT). */
    public static boolean matches(ItemStack stack, Jewel j) {
        return isJewel(stack) && matchesTag(stack.getTag(), j);
    }

    /** True if a stack in storage matches a pre-parsed target tag or raw SNBT. */
    public static boolean matches(ItemStack stack, CompoundTag parsedTarget, String rawSnbt) {
        return isJewel(stack) && matchesTag(stack.getTag(), parsedTarget, rawSnbt);
    }

    /** True if this item NBT is the jewel's stored NBT. */
    public static boolean matchesTag(CompoundTag tag, Jewel j) {
        if (tag == null || j == null || j.snbt == null) return false;
        if (j.snbt.equals(tag.toString())) return true;
        CompoundTag parsed = parseTag(j);
        return parsed != null && parsed.equals(tag);
    }

    /** True if {@code tag} equals {@code parsedTarget}, falling back to {@code rawSnbt} string comparison only when unparsed. */
    public static boolean matchesTag(CompoundTag tag, CompoundTag parsedTarget, String rawSnbt) {
        if (tag == null) return false;
        if (parsedTarget != null) return parsedTarget.equals(tag);
        return rawSnbt != null && rawSnbt.equals(tag.toString());
    }

    /**
     * What makes two jewels interchangeable for the plan: size, level, exact stats, flags, extras,
     * unique key, and canonical explicit modifier parameters (so differing {@code ability_cast_on_loot}
     * or unscored modifier parameters never collide).
     */
    public static String fingerprint(Jewel j) {
        StringBuilder sb = new StringBuilder();
        sb.append(j.size).append('|').append(j.level).append('|').append(j.uniqueKey).append('|');
        new TreeMap<>(j.nums).forEach((k, v) -> sb.append(k).append('=').append(formatNum(v)).append(','));
        sb.append('|');
        new TreeSet<>(j.flags).forEach(f -> sb.append(f).append(','));
        sb.append('|');
        new TreeSet<>(j.extras).forEach(e -> sb.append(e).append(','));
        if (j.snbt != null) {
            CompoundTag tag = parseTag(j);
            if (tag != null) {
                tag = tryNormalizeTag(tag);
                String modSig = canonicalModifiersSignature(tag);
                if (!modSig.isEmpty()) {
                    sb.append('|').append(modSig);
                }
            }
        }
        return sb.toString();
    }

    private static CompoundTag tryNormalizeTag(CompoundTag tag) {
        try {
            if (ModItems.JEWEL != null) {
                ItemStack stack = new ItemStack(ModItems.JEWEL);
                stack.setTag(tag);
                ItemStack norm = normalizeForPlanning(stack);
                if (norm.getTag() != null) return norm.getTag();
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Plain JUnit tests do not bootstrap Minecraft/Vault Hunters registries.
        }
        return tag;
    }

    private static final Set<String> MODIFIER_ROOT_KEYS = Set.of(
            "prefixes", "suffixes", "implicits", "attributes", "modifiers", "affixes", "vaultGearData");
    private static final Set<String> VOLATILE_MODIFIER_KEYS = Set.of(
            "clientCache", "ignoreJewelSize", "the_vault:gear_converted_up_to",
            "display", "itemLevel", "level", "rolledTier", "categories");

    /**
     * Builds a deterministic signature over modifier NBT sections (including VH 4.0.4's packed
     * {@code vaultGearData} {@link LongArrayTag} {@code [L;...]} / {@link ByteArrayTag} {@code [B;...]}
     * representations when {@code LeanJewels} is available to stabilize item identity), sorting
     * compound keys and list entries while ignoring volatile lean-conversion fields. Skips raw
     * {@code vaultGearData} arrays on pre-4.0 jars without {@code LeanJewels} so per-item random
     * UUIDs do not break fallback fingerprint matching.
     */
    public static String canonicalModifiersSignature(CompoundTag tag) {
        if (tag == null || tag.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String key : new TreeSet<>(tag.getAllKeys())) {
            if (!MODIFIER_ROOT_KEYS.contains(key)) continue;
            Tag val = tag.get(key);
            if (val == null) continue;
            if ("vaultGearData".equals(key)
                    && (val instanceof LongArrayTag || val instanceof ByteArrayTag)
                    && !isLeanJewelsAvailable()) {
                continue;
            }
            if (sb.length() > 0) sb.append(';');
            sb.append(key).append('=');
            appendCanonicalTag(sb, val);
        }
        return sb.toString();
    }

    private static void appendCanonicalTag(StringBuilder sb, Tag tag) {
        if (tag instanceof CompoundTag ct) {
            sb.append('{');
            boolean first = true;
            for (String key : new TreeSet<>(ct.getAllKeys())) {
                if (VOLATILE_MODIFIER_KEYS.contains(key)) continue;
                Tag val = ct.get(key);
                if (val == null) continue;
                if (!first) sb.append(',');
                first = false;
                sb.append(key).append(':');
                appendCanonicalTag(sb, val);
            }
            sb.append('}');
        } else if (tag instanceof ListTag lt) {
            List<String> items = new ArrayList<>(lt.size());
            for (Tag element : lt) {
                StringBuilder eb = new StringBuilder();
                appendCanonicalTag(eb, element);
                items.add(eb.toString());
            }
            items.sort(String::compareTo);
            sb.append('[');
            for (int i = 0; i < items.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(items.get(i));
            }
            sb.append(']');
        } else if (tag instanceof ByteArrayTag bat) {
            sb.append(HexFormat.of().formatHex(bat.getAsByteArray()));
        } else {
            sb.append(tag.getAsString());
        }
    }

    /** Formats a numeric stat value losslessly without fixed-decimal truncation. */
    public static String formatNum(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return Double.toString(v);
        BigDecimal bd = BigDecimal.valueOf(v).stripTrailingZeros();
        return bd.signum() == 0 ? "0" : bd.toPlainString();
    }

    /** Fingerprint of a stack, or null if it is not an identified jewel. */
    public static String fingerprint(ItemStack stack) {
        Jewel j = read(stack, "", null);
        return j == null ? null : fingerprint(j);
    }

    private static String sha1(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            return HexFormat.of().formatHex(md.digest(s.getBytes(StandardCharsets.UTF_8))).substring(0, 16);
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    private JewelReader() {}
}
