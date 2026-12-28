package dev.hoyin1600p.vhtoolforge.pack;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.hoyin1600p.vhtoolforge.VHToolForge;
import dev.hoyin1600p.vhtoolforge.model.Craft;
import dev.hoyin1600p.vhtoolforge.stat.BaseType;
import dev.hoyin1600p.vhtoolforge.util.JsonUtil;
import dev.hoyin1600p.vhtoolforge.util.ModPaths;
import iskallia.vault.item.tool.ToolMaterial;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraftforge.registries.ForgeRegistries;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Reads the active pack's Vault Hunters config files, so another pack's tools, unique jewels
 * and crafting recipes show up without code changes:
 * <ul>
 *   <li>{@code recipes/tool_recipes.json}: which tool materials and base types are craftable</li>
 *   <li>{@code unique_gear.json} + {@code gear_catalogue/gear_slots.json} (or legacy
 *       {@code gear_modifiers/unique.json}) + optional {@code gear_catalogue/affixes.json} &amp;
 *       {@code gear/unique_effects.json}: unique jewels, sizes and effects</li>
 *   <li>{@code recipes/jewel_crafting_recipes.json} + optional {@code gear_modifiers/jewel.json}:
 *       craftable flag jewels and fixed-value numeric jewels, their sizes and ingredients</li>
 * </ul>
 */
public final class PackConfig {
    /** The sizes a jewel can have: from min to max in steps. */
    public record SizeRange(int min, int max, int step) {
        /** True if only one size is possible. */
        public boolean fixed() {
            return min == max;
        }

        /** True if every possible size is negative (grants extra tool capacity, e.g. Geode). */
        public boolean addsCapacity() {
            return max < 0;
        }

        /** Snaps a size to the nearest allowed step and into the range. */
        public int clamp(int v) {
            int stepped = step <= 0 ? v : Math.round((float) (v - min) / step) * step + min;
            return Math.max(min, Math.min(max, stepped));
        }
    }

    /** A unique jewel defined by the pack: its size range, stats, other effects and lore. */
    public record UniqueJewel(String key, String name, SizeRange size, Map<String, Double> nums, Set<String> flags,
                              List<String> extras, String lore, boolean sizeKnown) {
        /** Convenience constructor for callers/tests with known size. */
        public UniqueJewel(String key, String name, SizeRange size, Map<String, Double> nums, Set<String> flags,
                           List<String> extras, String lore) {
            this(key, name, size, nums, flags, extras, lore, true);
        }
    }

    public final List<ToolMaterial> materials = new ArrayList<>();
    public final List<String> baseTypes = new ArrayList<>();
    public final List<UniqueJewel> uniques = new ArrayList<>();
    public final Map<String, Craft> crafts = new LinkedHashMap<>();
    public final Map<String, Craft> numCrafts = new LinkedHashMap<>();
    public final List<String> problems = new ArrayList<>();

    private static PackConfig cached;

    /** The pack configuration, read from the config/the_vault files the first time it is needed. */
    public static PackConfig get() {
        if (cached == null) cached = load();
        return cached;
    }

    /** Clears the cached pack configuration so the next {@link #get()} reloads from disk. */
    public static void invalidate() {
        cached = null;
    }

    private static PackConfig load() {
        PackConfig pc = new PackConfig();
        Path dir = ModPaths.vaultConfigDir();
        pc.loadTools(dir.resolve("recipes/tool_recipes.json"));
        pc.loadUniques(dir);
        pc.loadCrafts(dir);
        if (!pc.problems.isEmpty()) VHToolForge.LOG.warn("Pack config problems: {}", pc.problems);
        return pc;
    }

    private JsonObject readOptional(Path p) {
        if (!Files.isRegularFile(p)) return null;
        return read(p);
    }

    private JsonObject read(Path p) {
        try (Reader r = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
            JsonElement parsed = JsonParser.parseReader(r);
            if (!parsed.isJsonObject()) {
                problems.add(p.getFileName() + ": expected JSON object");
                return null;
            }
            return parsed.getAsJsonObject();
        } catch (IOException | JsonParseException | IllegalStateException e) {
            problems.add(p.getFileName() + ": " + e.getMessage());
            return null;
        }
    }

    private void loadTools(Path file) {
        JsonObject root = read(file);
        Set<String> mats = new LinkedHashSet<>();
        Set<String> types = new LinkedHashSet<>();
        collectToolEntries(root, mats, types);
        for (String m : mats) {
            try {
                materials.add(ToolMaterial.valueOf(m));
            } catch (IllegalArgumentException ex) {
                problems.add("unknown tool material " + m);
            }
        }
        if (materials.isEmpty()) {
            for (ToolMaterial m : ToolMaterial.values()) if (m.getCapacity() > 0) materials.add(m);
        }
        materials.sort(Comparator.comparingInt(ToolMaterial::getCapacity).thenComparingInt(ToolMaterial::getLevel));
        baseTypes.addAll(types.isEmpty() ? Arrays.stream(BaseType.values()).map(BaseType::name).toList() : types);
    }

    private void collectToolEntries(JsonObject root, Set<String> mats, Set<String> types) {
        if (root == null || !root.has("toolRecipes")) return;
        JsonArray toolRecipes = JsonUtil.optArr(root, "toolRecipes");
        if (toolRecipes == null) {
            problems.add("toolRecipes: expected array");
            return;
        }
        for (JsonElement e : toolRecipes) {
            if (!e.isJsonObject()) {
                problems.add("toolRecipes: expected object");
                continue;
            }
            JsonObject o = e.getAsJsonObject();
            if (o.has("toolMaterial")) {
                String m = JsonUtil.optString(o, "toolMaterial");
                if (m != null) mats.add(m);
                else problems.add("toolRecipes: invalid toolMaterial");
            }
            if (o.has("toolType")) {
                String t = JsonUtil.optString(o, "toolType");
                if (t != null) types.add(t);
                else problems.add("toolRecipes: invalid toolType");
            }
        }
    }

    void loadUniques(Path dir) {
        JsonObject gear = read(dir.resolve("unique_gear.json"));
        Path slotsPath = dir.resolve("gear_catalogue/gear_slots.json");
        JsonObject mods = null;
        JsonObject affixes = null;
        if (Files.isRegularFile(slotsPath)) {
            JsonObject catalogue = read(slotsPath);
            if (UniqueParser.hasUniqueSlot(catalogue)) {
                mods = catalogue;
                affixes = readOptional(dir.resolve("gear_catalogue/affixes.json"));
            }
        }
        if (mods == null) {
            mods = read(dir.resolve("gear_modifiers/unique.json"));
        }
        JsonObject uniqueEffects = readOptional(dir.resolve("gear/unique_effects.json"));
        parseUniques(gear, mods, affixes, uniqueEffects);
    }

    /**
     * Builds the unique jewel list from legacy unique_gear.json and gear_modifiers/unique.json
     * (either may be null).
     */
    void parseUniques(JsonObject gear, JsonObject mods) {
        parseUniques(gear, mods, null, null);
    }

    /**
     * Builds the unique jewel list from unique_gear.json and either the VH 4.0.4+ gear_catalogue/gear_slots.json
     * (with optional affixes.json) or legacy gear_modifiers/unique.json, plus optional gear/unique_effects.json.
     */
    void parseUniques(JsonObject gear, JsonObject mods, JsonObject affixes, JsonObject uniqueEffects) {
        UniqueParser.parseUniques(gear, mods, affixes, uniqueEffects, uniques, problems);
    }

    private void loadCrafts(Path dir) {
        loadCrafts(dir, PackConfig::itemName);
    }

    void loadCrafts(Path dir, Function<String, String> itemName) {
        JsonObject recipes = read(dir.resolve("recipes/jewel_crafting_recipes.json"));
        Path slotsPath = dir.resolve("gear_catalogue/gear_slots.json");
        JsonObject jewelMods = null;
        JsonObject affixes = null;
        if (Files.isRegularFile(slotsPath)) {
            JsonObject catalogue = read(slotsPath);
            if (UniqueParser.hasJewelSlot(catalogue)) {
                jewelMods = catalogue;
                affixes = readOptional(dir.resolve("gear_catalogue/affixes.json"));
            }
        }
        if (jewelMods == null) {
            jewelMods = readOptional(dir.resolve("gear_modifiers/jewel.json"));
        }
        parseCrafts(recipes, jewelMods, affixes, itemName);
    }

    /** Collects flag-jewel recipes from the parsed jewel_crafting_recipes.json. */
    void parseCrafts(JsonObject root, Function<String, String> itemName) {
        parseCrafts(root, null, null, itemName);
    }

    /**
     * Collects flag-jewel recipes and (when {@code jewelMods} gives fixed non-range tier-0 values)
     * fixed-value numeric jewel recipes from the parsed jewel_crafting_recipes.json.
     */
    void parseCrafts(JsonObject root, JsonObject jewelMods, Function<String, String> itemName) {
        parseCrafts(root, jewelMods, null, itemName);
    }

    /**
     * Collects flag-jewel recipes and fixed-value numeric jewel recipes from {@code jewel_crafting_recipes.json},
     * reading tier-0 fixed values from VH 4.0.4+ {@code gear_catalogue/gear_slots.json} ({@code slots.jewel}, with
     * optional {@code affixes.json}) or legacy {@code gear_modifiers/jewel.json}.
     */
    void parseCrafts(JsonObject root, JsonObject jewelModsOrCatalogue, JsonObject affixes,
                     Function<String, String> itemName) {
        CraftParser.parseCrafts(root, jewelModsOrCatalogue, affixes, itemName, crafts, numCrafts, problems);
    }

    private static String itemName(String id) {
        ResourceLocation rl = id == null ? null : ResourceLocation.tryParse(id);
        if (rl == null) return id == null ? "" : id;
        Item item = ForgeRegistries.ITEMS.getValue(rl);
        return (item != null ? item : Items.AIR).getDescription().getString();
    }
}
