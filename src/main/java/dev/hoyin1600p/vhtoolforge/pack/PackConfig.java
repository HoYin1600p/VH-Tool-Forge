package dev.hoyin1600p.vhtoolforge.pack;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import dev.hoyin1600p.vhtoolforge.VHToolForge;
import dev.hoyin1600p.vhtoolforge.model.Craft;
import dev.hoyin1600p.vhtoolforge.stat.BaseType;
import dev.hoyin1600p.vhtoolforge.stat.StatIds;
import dev.hoyin1600p.vhtoolforge.stat.Stats;
import dev.hoyin1600p.vhtoolforge.util.ModPaths;
import iskallia.vault.item.tool.ToolMaterial;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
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
 *   <li>{@code unique_gear.json} + {@code gear_catalogue/gear_slots.json} (or legacy {@code gear_modifiers/unique.json})
 *       + optional {@code gear_catalogue/affixes.json} &amp; {@code gear/unique_effects.json}: unique jewels, sizes and effects</li>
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
        if (root != null && root.has("toolRecipes")) {
            JsonArray toolRecipes = optArr(root, "toolRecipes");
            if (toolRecipes == null) {
                problems.add("toolRecipes: expected array");
            } else {
                for (JsonElement e : toolRecipes) {
                    if (!e.isJsonObject()) {
                        problems.add("toolRecipes: expected object");
                        continue;
                    }
                    JsonObject o = e.getAsJsonObject();
                    if (o.has("toolMaterial")) {
                        String m = optString(o, "toolMaterial");
                        if (m != null) mats.add(m);
                        else problems.add("toolRecipes: invalid toolMaterial");
                    }
                    if (o.has("toolType")) {
                        String t = optString(o, "toolType");
                        if (t != null) types.add(t);
                        else problems.add("toolRecipes: invalid toolType");
                    }
                }
            }
        }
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

    void loadUniques(Path dir) {
        JsonObject gear = read(dir.resolve("unique_gear.json"));
        Path slotsPath = dir.resolve("gear_catalogue/gear_slots.json");
        JsonObject mods = null;
        JsonObject affixes = null;
        if (Files.isRegularFile(slotsPath)) {
            JsonObject catalogue = read(slotsPath);
            if (hasUniqueSlot(catalogue)) {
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

    /** Builds the unique jewel list from legacy unique_gear.json and gear_modifiers/unique.json (either may be null). */
    void parseUniques(JsonObject gear, JsonObject mods) {
        parseUniques(gear, mods, null, null);
    }

    /**
     * Builds the unique jewel list from unique_gear.json and either the VH 4.0.4+ gear_catalogue/gear_slots.json
     * (with optional affixes.json) or legacy gear_modifiers/unique.json, plus optional gear/unique_effects.json.
     */
    void parseUniques(JsonObject gear, JsonObject mods, JsonObject affixes, JsonObject uniqueEffects) {
        if (gear == null || mods == null || !gear.has("registry")) return;
        JsonObject registry = optObj(gear, "registry");
        if (registry == null) {
            problems.add("unique_gear: registry is not an object");
            return;
        }

        Map<String, JsonObject> defs = collectModifierDefs(mods, affixes);
        Map<String, String> effectNames = collectEffectNames(uniqueEffects);

        for (Map.Entry<String, JsonElement> entry : registry.entrySet()) {
            if (!entry.getValue().isJsonObject()) {
                problems.add(entry.getKey() + ": unique entry is not an object");
                continue;
            }
            JsonObject u = entry.getValue().getAsJsonObject();
            String item = optString(u, "item");
            if (item == null) {
                if (u.has("item")) problems.add(entry.getKey() + ": invalid item");
                continue;
            }
            if (!"the_vault:jewel".equals(item)) continue;
            String name = optString(u, "name");
            if (name == null) name = entry.getKey();
            SizeRange size = new SizeRange(0, 0, 1);
            boolean sizeKnown = false;
            Map<String, Double> nums = new LinkedHashMap<>();
            Set<String> flags = new LinkedHashSet<>();
            List<String> extras = new ArrayList<>();
            JsonObject ids;
            if (!u.has("modifierIdentifiers")) {
                ids = new JsonObject();
            } else {
                ids = optObj(u, "modifierIdentifiers");
                if (ids == null) {
                    problems.add(name + ": modifierIdentifiers is not an object");
                    ids = new JsonObject();
                }
            }
            for (Map.Entry<String, JsonElement> affix : ids.entrySet()) {
                if (!affix.getValue().isJsonArray()) {
                    problems.add(name + ": modifierIdentifiers." + affix.getKey() + " is not an array");
                    continue;
                }
                for (JsonElement idEl : affix.getValue().getAsJsonArray()) {
                    String idStr = idEl.isJsonPrimitive() && idEl.getAsJsonPrimitive().isString()
                            ? idEl.getAsString() : null;
                    if (idStr == null) {
                        problems.add(name + ": non-string modifier id");
                        continue;
                    }
                    JsonObject def = defs.get(idStr);
                    if (def == null) {
                        problems.add(name + ": no modifier " + idStr);
                        continue;
                    }
                    String rawAttr = optString(def, "attribute");
                    if (rawAttr == null) {
                        problems.add(name + ": modifier " + idStr + " missing attribute");
                        continue;
                    }
                    String attr = stripNs(rawAttr);
                    JsonObject value = firstTierValue(def, name + ": modifier " + idStr);
                    if (value == null) continue;
                    if (StatIds.JEWEL_SIZE.equals(attr)) {
                        Integer min = optInt(value, "min");
                        Integer max = optInt(value, "max");
                        if (min == null || max == null) {
                            problems.add(name + ": invalid jewel size range for " + idStr);
                            continue;
                        }
                        Integer stepVal = optInt(value, "step");
                        if (value.has("step") && stepVal == null) {
                            problems.add(name + ": invalid step for " + idStr);
                        }
                        int step = stepVal != null ? stepVal : 1;
                        size = new SizeRange(min, max, step);
                        sizeKnown = true;
                        if (effectNames.containsKey(idStr)) {
                            extras.add(effectNames.get(idStr));
                        } else if (size.addsCapacity()) {
                            String range = size.fixed() ? String.valueOf(-size.max()) : (-size.max()) + "-" + (-size.min());
                            extras.add("+" + range + " extra capacity");
                        }
                    } else if (value.has("flag")) {
                        Boolean flag = optBool(value, "flag");
                        if (flag == null) problems.add(name + ": invalid flag for " + idStr);
                        else if (flag) flags.add(attr);
                    } else if (value.has("min") && value.has("max") && Stats.num(attr) != null) {
                        Double min = optDouble(value, "min");
                        Double max = optDouble(value, "max");
                        if (min == null || max == null) {
                            problems.add(name + ": invalid numeric range for " + idStr);
                        } else {
                            nums.put(attr, min);
                        }
                    } else {
                        extras.add(effectNames.getOrDefault(idStr, describe(attr, value)));
                    }
                }
            }
            if (!sizeKnown) problems.add(name + ": unknown jewel size");
            String lore = optString(u, "lore");
            uniques.add(new UniqueJewel(entry.getKey(), name, size, nums, flags, extras, lore, sizeKnown));
        }
    }

    private Map<String, JsonObject> collectModifierDefs(JsonObject mods, JsonObject affixes) {
        Map<String, JsonObject> defs = new HashMap<>();
        if (mods.has("slots")) {
            JsonObject slots = optObj(mods, "slots");
            if (slots == null) {
                problems.add("gear_slots: slots is not an object");
                return defs;
            }
            if (!slots.has("unique")) return defs;
            JsonObject unique = optObj(slots, "unique");
            if (unique == null) {
                problems.add("gear_slots: slots.unique is not an object");
                return defs;
            }
            JsonObject affixMap = null;
            if (affixes != null && affixes.has("affixes")) {
                affixMap = optObj(affixes, "affixes");
                if (affixMap == null) problems.add("affixes: affixes is not an object");
            }
            Map<String, JsonArray> effectiveSections = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> sec : unique.entrySet()) {
                if ("passthrough".equals(sec.getKey())) {
                    if (!sec.getValue().isJsonObject()) {
                        problems.add("gear_slots: passthrough is not an object");
                        continue;
                    }
                    for (Map.Entry<String, JsonElement> pt : sec.getValue().getAsJsonObject().entrySet()) {
                        if (!pt.getValue().isJsonArray()) {
                            problems.add("gear_slots: passthrough." + pt.getKey() + " is not an array");
                            continue;
                        }
                        effectiveSections.put(pt.getKey(), pt.getValue().getAsJsonArray());
                    }
                    continue;
                }
                if (!sec.getValue().isJsonArray()) {
                    problems.add("gear_slots: " + sec.getKey() + " is not an array");
                    continue;
                }
                effectiveSections.put(sec.getKey(), sec.getValue().getAsJsonArray());
            }
            for (Map.Entry<String, JsonArray> sec : effectiveSections.entrySet()) {
                for (JsonElement e : sec.getValue()) {
                    if (!e.isJsonObject()) {
                        problems.add("gear_slots: invalid entry in " + sec.getKey());
                        continue;
                    }
                    JsonObject line = e.getAsJsonObject();
                    if (line.has("steps") || line.has("numbers")) {
                        problems.add("gear_slots: unsupported steps/numbers line in " + sec.getKey());
                        continue;
                    }
                    if (line.has("raw")) {
                        JsonObject raw = optObj(line, "raw");
                        if (raw == null) {
                            problems.add("gear_slots: raw is not an object");
                            continue;
                        }
                        if (raw.has("steps") || raw.has("numbers")) {
                            problems.add("gear_slots: unsupported steps/numbers raw entry in " + sec.getKey());
                            continue;
                        }
                        String id = optString(raw, "identifier");
                        if (id != null) defs.put(id, raw);
                    } else if (line.has("affix")) {
                        JsonObject synthetic = resolveAffixLine(line, affixMap);
                        if (synthetic != null) {
                            String id = optString(synthetic, "identifier");
                            if (id != null) defs.put(id, synthetic);
                        }
                    } else {
                        String id = optString(line, "identifier");
                        if (id != null) defs.put(id, line);
                    }
                }
            }
            return defs;
        }

        // Legacy gear_modifiers/unique.json layout
        JsonObject groups = mods.has("modifierGroup") ? optObj(mods, "modifierGroup") : mods;
        if (groups == null) {
            problems.add("unique modifiers: modifierGroup is not an object");
            return defs;
        }
        for (Map.Entry<String, JsonElement> g : groups.entrySet()) {
            if (!g.getValue().isJsonArray()) continue;
            for (JsonElement e : g.getValue().getAsJsonArray()) {
                if (!e.isJsonObject()) continue;
                JsonObject o = e.getAsJsonObject();
                String id = optString(o, "identifier");
                if (id != null) defs.put(id, o);
            }
        }
        return defs;
    }

    private Map<String, String> collectEffectNames(JsonObject uniqueEffects) {
        Map<String, String> names = new HashMap<>();
        if (uniqueEffects == null || !uniqueEffects.has("effects")) return names;
        JsonObject effects = optObj(uniqueEffects, "effects");
        if (effects == null) {
            problems.add("unique_effects: effects is not an object");
            return names;
        }
        for (Map.Entry<String, JsonElement> e : effects.entrySet()) {
            if (!e.getValue().isJsonObject()) {
                problems.add("unique_effects: invalid entry " + e.getKey());
                continue;
            }
            String name = optString(e.getValue().getAsJsonObject(), "name");
            if (name != null) names.put(e.getKey(), name);
        }
        return names;
    }

    private JsonObject firstTierValue(JsonObject def, String context) {
        if (!def.has("tiers")) {
            problems.add(context + " missing tiers");
            return null;
        }
        JsonArray tiers = optArr(def, "tiers");
        if (tiers == null || tiers.isEmpty() || !tiers.get(0).isJsonObject()) {
            problems.add(context + " invalid tiers");
            return null;
        }
        JsonObject v = optObj(tiers.get(0).getAsJsonObject(), "value");
        if (v == null) {
            problems.add(context + " missing value");
            return null;
        }
        return v;
    }

    private static String describe(String attr, JsonObject value) {
        String where = optString(value, "displayName");
        String base = Stats.name(attr);
        String abilityId = optString(value, "abilityId");
        if (abilityId != null) base = "Cast " + abilityId.replace('_', ' ') + " on loot";
        return where == null ? base : base + " (" + where + ")";
    }

    private JsonObject resolveAffixLine(JsonObject line, JsonObject affixMap) {
        String affixName = optString(line, "affix");
        if (affixName == null) {
            problems.add("gear_slots: invalid affix name");
            return null;
        }
        if (line.has("steps") || line.has("numbers")) {
            problems.add("gear_slots: unsupported steps/numbers affix line " + affixName);
            return null;
        }
        if (affixMap == null) return null;
        JsonObject affixDef = optObj(affixMap, affixName);
        if (affixDef == null) {
            problems.add("affixes: missing or invalid affix " + affixName);
            return null;
        }
        if (affixDef.has("steps") || affixDef.has("numbers")) {
            problems.add("affixes: unsupported steps/numbers affix " + affixName);
            return null;
        }
        String attr = optString(affixDef, "attribute");
        if (attr == null) {
            problems.add("affixes: " + affixName + " missing attribute");
            return null;
        }
        String id = optString(line, "identifier");
        if (id == null) {
            if (line.has("identifier")) {
                problems.add("gear_slots: invalid identifier for affix " + affixName);
                return null;
            }
            id = "the_vault:" + affixName;
        }
        JsonObject baseVal = optObj(affixDef, "value");
        JsonObject value = baseVal != null ? baseVal.deepCopy() : new JsonObject();
        if (line.has("value")) {
            JsonObject ovObj = optObj(line, "value");
            if (ovObj == null) {
                problems.add("gear_slots: invalid value override for " + id);
            } else {
                for (Map.Entry<String, JsonElement> ov : ovObj.entrySet()) {
                    value.add(ov.getKey(), ov.getValue().deepCopy());
                }
            }
        }
        JsonObject synthetic = new JsonObject();
        synthetic.addProperty("attribute", attr);
        synthetic.addProperty("identifier", id);
        JsonObject tier = new JsonObject();
        tier.add("value", value);
        JsonArray tiers = new JsonArray();
        tiers.add(tier);
        synthetic.add("tiers", tiers);
        return synthetic;
    }

    private static boolean hasUniqueSlot(JsonObject catalogue) {
        JsonObject slots = optObj(catalogue, "slots");
        return slots != null && optObj(slots, "unique") != null;
    }

    private static boolean hasJewelSlot(JsonObject catalogue) {
        JsonObject slots = optObj(catalogue, "slots");
        return slots != null && optObj(slots, "jewel") != null;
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
            if (hasJewelSlot(catalogue)) {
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
        if (root == null || !root.has("jewelCraftingRecipes")) return;
        JsonArray recipes = optArr(root, "jewelCraftingRecipes");
        if (recipes == null) {
            problems.add("jewelCraftingRecipes: expected array");
            return;
        }
        Map<String, Double> fixedNums = collectFixedNumericValues(jewelModsOrCatalogue, affixes);
        for (JsonElement e : recipes) {
            if (!e.isJsonObject()) {
                problems.add("jewelCraftingRecipes: expected object");
                continue;
            }
            JsonObject o = e.getAsJsonObject();
            String rawAttr = optString(o, "jewelAttribute");
            if (rawAttr == null) {
                problems.add("jewelCraftingRecipes: missing or invalid jewelAttribute");
                continue;
            }
            String attr = stripNs(rawAttr);
            boolean isFlag = Stats.flag(attr) != null;
            boolean isFixedNum = !isFlag && Stats.num(attr) != null && fixedNums.containsKey(attr);
            if (!isFlag && !isFixedNum) continue;
            Integer size = optInt(o, "size");
            if (size == null) {
                problems.add("jewelCraftingRecipes: " + attr + " missing or invalid size");
                continue;
            }
            List<String> parts = new ArrayList<>();
            if (o.has("inputs")) {
                JsonArray inputs = optArr(o, "inputs");
                if (inputs == null) {
                    problems.add("jewelCraftingRecipes: " + attr + " inputs is not an array");
                    continue;
                }
                for (JsonElement in : inputs) {
                    if (!in.isJsonObject()) {
                        problems.add("jewelCraftingRecipes: " + attr + " invalid input entry");
                        continue;
                    }
                    JsonObject io = in.getAsJsonObject();
                    Integer amount = optInt(io, "AMOUNT");
                    String item = optString(io, "ITEM");
                    if (amount == null || item == null) {
                        problems.add("jewelCraftingRecipes: " + attr + " input missing ITEM or AMOUNT");
                        continue;
                    }
                    parts.add(amount + " " + itemName.apply(item));
                }
            }
            String cost = String.join(", ", parts);
            if (isFlag) {
                crafts.putIfAbsent(attr, new Craft(size, cost, null));
            } else {
                numCrafts.putIfAbsent(attr, new Craft(size, cost, fixedNums.get(attr)));
            }
        }
    }

    private Map<String, Double> collectFixedNumericValues(JsonObject jewelModsOrCatalogue, JsonObject affixes) {
        Map<String, Double> out = new HashMap<>();
        Set<String> seenAttrs = new HashSet<>();
        if (jewelModsOrCatalogue == null) return out;
        if (hasJewelSlot(jewelModsOrCatalogue)) {
            JsonObject jewelSlot = optObj(optObj(jewelModsOrCatalogue, "slots"), "jewel");
            JsonArray effectiveSuffix = null;
            // Match GearCatalogueConfig.expandSlot(): iterate entries in source order, last SUFFIX wins.
            for (Map.Entry<String, JsonElement> entry : jewelSlot.entrySet()) {
                if ("passthrough".equals(entry.getKey())) {
                    JsonObject pt = entry.getValue().isJsonObject() ? entry.getValue().getAsJsonObject() : null;
                    JsonArray ptSuffix = optArr(pt, "SUFFIX");
                    if (ptSuffix != null) effectiveSuffix = ptSuffix;
                } else if ("SUFFIX".equals(entry.getKey()) && entry.getValue().isJsonArray()) {
                    effectiveSuffix = entry.getValue().getAsJsonArray();
                }
            }
            if (effectiveSuffix == null) {
                problems.add("gear_slots: slots.jewel.SUFFIX is missing or not an array");
                return out;
            }
            JsonObject affixMap = null;
            if (affixes != null && affixes.has("affixes")) {
                affixMap = optObj(affixes, "affixes");
                if (affixMap == null) problems.add("affixes: affixes is not an object");
            }
            collectCatalogueSuffixNums(effectiveSuffix, affixMap, seenAttrs, out);
            return out;
        }

        List<JsonArray> groupArrays = new ArrayList<>();
        if (jewelModsOrCatalogue.has("modifierGroup")) {
            JsonObject groups = optObj(jewelModsOrCatalogue, "modifierGroup");
            if (groups == null) {
                problems.add("jewel modifiers: modifierGroup is not an object");
                return out;
            }
            JsonArray suffix = optArr(groups, "SUFFIX");
            if (suffix == null) {
                problems.add("jewel modifiers: modifierGroup.SUFFIX is missing or not an array");
                return out;
            }
            groupArrays.add(suffix);
        } else if (jewelModsOrCatalogue.has("SUFFIX")) {
            JsonArray suffix = optArr(jewelModsOrCatalogue, "SUFFIX");
            if (suffix == null) {
                problems.add("jewel modifiers: SUFFIX is not an array");
                return out;
            }
            groupArrays.add(suffix);
        } else {
            problems.add("jewel modifiers: SUFFIX section is missing");
            return out;
        }
        for (JsonArray arr : groupArrays) {
            for (JsonElement e : arr) {
                if (!e.isJsonObject()) continue;
                recordFixedNumeric(e.getAsJsonObject(), seenAttrs, out);
            }
        }
        return out;
    }

    private void collectCatalogueSuffixNums(JsonArray suffix, JsonObject affixMap,
                                            Set<String> seenAttrs, Map<String, Double> out) {
        for (JsonElement e : suffix) {
            if (!e.isJsonObject()) continue;
            JsonObject line = e.getAsJsonObject();
            if (line.has("steps") || line.has("numbers")) {
                String rejectedAttr = rejectedStepsNumbersAttribute(line, affixMap);
                if (rejectedAttr != null && Stats.num(rejectedAttr) != null) {
                    seenAttrs.add(rejectedAttr);
                }
                problems.add("gear_slots: unsupported steps/numbers suffix line");
                continue;
            }
            JsonObject def = null;
            if (line.has("raw")) {
                def = optObj(line, "raw");
                if (def != null && (def.has("steps") || def.has("numbers"))) {
                    String rawAttr = optString(def, "attribute");
                    if (rawAttr != null) {
                        String attr = stripNs(rawAttr);
                        if (Stats.num(attr) != null) seenAttrs.add(attr);
                    }
                    problems.add("gear_slots: unsupported steps/numbers raw suffix entry");
                    continue;
                }
            } else if (line.has("affix")) {
                def = resolveAffixLine(line, affixMap);
                if (def == null) {
                    String rejectedAttr = rejectedStepsNumbersAttribute(line, affixMap);
                    if (rejectedAttr != null && Stats.num(rejectedAttr) != null) {
                        seenAttrs.add(rejectedAttr);
                    }
                }
            } else {
                def = line;
            }
            if (def != null) recordFixedNumeric(def, seenAttrs, out);
        }
    }

    private static String rejectedStepsNumbersAttribute(JsonObject line, JsonObject affixMap) {
        boolean lineUnsupported = line.has("steps") || line.has("numbers");
        String affixName = optString(line, "affix");
        JsonObject affixDef = affixMap != null && affixName != null ? optObj(affixMap, affixName) : null;
        boolean defUnsupported = affixDef != null && (affixDef.has("steps") || affixDef.has("numbers"));
        if (!lineUnsupported && !defUnsupported) return null;
        String rawAttr = optString(line, "attribute");
        if (rawAttr == null) {
            JsonObject raw = optObj(line, "raw");
            if (raw != null) rawAttr = optString(raw, "attribute");
        }
        if (rawAttr == null && affixDef != null) rawAttr = optString(affixDef, "attribute");
        return rawAttr != null ? stripNs(rawAttr) : null;
    }

    private static void recordFixedNumeric(JsonObject def, Set<String> seenAttrs, Map<String, Double> out) {
        String rawAttr = optString(def, "attribute");
        if (rawAttr == null) return;
        String attr = stripNs(rawAttr);
        if (Stats.num(attr) == null) return;
        if (!seenAttrs.add(attr)) return;
        if (def.has("steps") || def.has("numbers")) return;
        JsonArray tiers = optArr(def, "tiers");
        if (tiers == null || tiers.isEmpty() || !tiers.get(0).isJsonObject()) return;
        JsonObject tier0 = tiers.get(0).getAsJsonObject();
        JsonObject val = optObj(tier0, "value");
        if (val == null) return;
        Double min = optDouble(val, "min");
        Double max = optDouble(val, "max");
        if (min != null && max != null && min > 0 && Math.abs(min - max) < 1e-9) {
            out.put(attr, min);
        }
    }

    private static JsonObject optObj(JsonObject o, String key) {
        if (o == null || !o.has(key)) return null;
        JsonElement e = o.get(key);
        return e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    private static JsonArray optArr(JsonObject o, String key) {
        if (o == null || !o.has(key)) return null;
        JsonElement e = o.get(key);
        return e.isJsonArray() ? e.getAsJsonArray() : null;
    }

    private static String optString(JsonObject o, String key) {
        if (o == null || !o.has(key)) return null;
        JsonElement e = o.get(key);
        if (!e.isJsonPrimitive()) return null;
        JsonPrimitive p = e.getAsJsonPrimitive();
        return p.isString() ? p.getAsString() : null;
    }

    private static Integer optInt(JsonObject o, String key) {
        if (o == null || !o.has(key)) return null;
        JsonElement e = o.get(key);
        if (!e.isJsonPrimitive()) return null;
        JsonPrimitive p = e.getAsJsonPrimitive();
        if (!p.isNumber()) return null;
        try {
            return p.getAsInt();
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static Double optDouble(JsonObject o, String key) {
        if (o == null || !o.has(key)) return null;
        JsonElement e = o.get(key);
        if (!e.isJsonPrimitive()) return null;
        JsonPrimitive p = e.getAsJsonPrimitive();
        if (!p.isNumber()) return null;
        try {
            return p.getAsDouble();
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static Boolean optBool(JsonObject o, String key) {
        if (o == null || !o.has(key)) return null;
        JsonElement e = o.get(key);
        if (!e.isJsonPrimitive()) return null;
        JsonPrimitive p = e.getAsJsonPrimitive();
        return p.isBoolean() ? p.getAsBoolean() : null;
    }

    private static String itemName(String id) {
        ResourceLocation rl = id == null ? null : ResourceLocation.tryParse(id);
        if (rl == null) return id == null ? "" : id;
        Item item = Registry.ITEM.get(rl);
        return item.getDescription().getString();
    }

    private static String stripNs(String id) {
        int i = id.indexOf(':');
        return i < 0 ? id : id.substring(i + 1);
    }
}
