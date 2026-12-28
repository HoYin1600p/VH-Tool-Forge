package dev.hoyin1600p.vhtoolforge.pack;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.hoyin1600p.vhtoolforge.model.Craft;
import dev.hoyin1600p.vhtoolforge.stat.Stats;
import dev.hoyin1600p.vhtoolforge.util.JsonUtil;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Parses Jewel Crafting Station recipes and fixed-value numeric suffix modifiers. */
final class CraftParser {
    private static final String RECIPES = "jewelCraftingRecipes";
    private static final String JEWEL_ATTRIBUTE = "jewelAttribute";
    private static final String SIZE = "size";
    private static final String INPUTS = "inputs";
    private static final String AMOUNT = "AMOUNT";
    private static final String ITEM = "ITEM";

    private CraftParser() {}

    static void parseCrafts(JsonObject root, JsonObject jewelModsOrCatalogue, JsonObject affixes,
                            Function<String, String> itemName, Map<String, Craft> crafts,
                            Map<String, Craft> numCrafts, List<String> problems) {
        if (root == null || !root.has(RECIPES)) return;
        JsonArray recipes = JsonUtil.optArr(root, RECIPES);
        if (recipes == null) {
            problems.add("jewelCraftingRecipes: expected array");
            return;
        }
        Map<String, Double> fixedNums = collectFixedNumericValues(jewelModsOrCatalogue, affixes, problems);
        for (JsonElement e : recipes) {
            if (!e.isJsonObject()) {
                problems.add("jewelCraftingRecipes: expected object");
                continue;
            }
            parseRecipeEntry(e.getAsJsonObject(), fixedNums, itemName, crafts, numCrafts, problems);
        }
    }

    private static void parseRecipeEntry(JsonObject o, Map<String, Double> fixedNums,
                                         Function<String, String> itemName, Map<String, Craft> crafts,
                                         Map<String, Craft> numCrafts, List<String> problems) {
        String rawAttr = JsonUtil.optString(o, JEWEL_ATTRIBUTE);
        if (rawAttr == null) {
            problems.add("jewelCraftingRecipes: missing or invalid jewelAttribute");
            return;
        }
        String attr = UniqueParser.stripNs(rawAttr);
        boolean isFlag = Stats.flag(attr) != null;
        boolean isFixedNum = !isFlag && Stats.num(attr) != null && fixedNums.containsKey(attr);
        if (!isFlag && !isFixedNum) return;
        Integer size = JsonUtil.optInt(o, SIZE);
        if (size == null) {
            problems.add("jewelCraftingRecipes: " + attr + " missing or invalid size");
            return;
        }
        String cost = parseRecipeCost(o, attr, itemName, problems);
        if (cost == null) return;
        if (isFlag) {
            crafts.putIfAbsent(attr, new Craft(size, cost, null));
        } else {
            numCrafts.putIfAbsent(attr, new Craft(size, cost, fixedNums.get(attr)));
        }
    }

    private static String parseRecipeCost(JsonObject o, String attr, Function<String, String> itemName,
                                          List<String> problems) {
        List<String> parts = new ArrayList<>();
        if (!o.has(INPUTS)) return "";
        JsonArray inputs = JsonUtil.optArr(o, INPUTS);
        if (inputs == null) {
            problems.add("jewelCraftingRecipes: " + attr + " inputs is not an array");
            return null;
        }
        for (JsonElement in : inputs) {
            if (!in.isJsonObject()) {
                problems.add("jewelCraftingRecipes: " + attr + " invalid input entry");
                continue;
            }
            JsonObject io = in.getAsJsonObject();
            Integer amount = JsonUtil.optInt(io, AMOUNT);
            String item = JsonUtil.optString(io, ITEM);
            if (amount == null || item == null) {
                problems.add("jewelCraftingRecipes: " + attr + " input missing ITEM or AMOUNT");
                continue;
            }
            parts.add(amount + " " + itemName.apply(item));
        }
        return String.join(", ", parts);
    }

    private static Map<String, Double> collectFixedNumericValues(JsonObject jewelModsOrCatalogue, JsonObject affixes,
                                                                 List<String> problems) {
        Map<String, Double> out = new HashMap<>();
        Set<String> seenAttrs = new HashSet<>();
        if (jewelModsOrCatalogue == null) return out;
        if (UniqueParser.hasJewelSlot(jewelModsOrCatalogue)) {
            collectCatalogueFixedNums(jewelModsOrCatalogue, affixes, seenAttrs, out, problems);
            return out;
        }
        JsonArray suffix = findLegacySuffix(jewelModsOrCatalogue, problems);
        if (suffix == null) return out;
        for (JsonElement e : suffix) {
            if (e.isJsonObject()) recordFixedNumeric(e.getAsJsonObject(), seenAttrs, out);
        }
        return out;
    }

    private static void collectCatalogueFixedNums(JsonObject catalogue, JsonObject affixes,
                                                  Set<String> seenAttrs, Map<String, Double> out,
                                                  List<String> problems) {
        JsonObject jewelSlot = JsonUtil.optObj(JsonUtil.optObj(catalogue, UniqueParser.SLOTS), UniqueParser.JEWEL);
        JsonArray effectiveSuffix = findEffectiveSuffix(jewelSlot);
        if (effectiveSuffix == null) {
            problems.add("gear_slots: slots.jewel.SUFFIX is missing or not an array");
            return;
        }
        JsonObject affixMap = UniqueParser.readAffixMap(affixes, problems);
        collectCatalogueSuffixNums(effectiveSuffix, affixMap, seenAttrs, out, problems);
    }

    private static JsonArray findEffectiveSuffix(JsonObject jewelSlot) {
        JsonArray effectiveSuffix = null;
        // Match GearCatalogueConfig.expandSlot(): iterate entries in source order, last SUFFIX wins.
        for (Map.Entry<String, JsonElement> entry : jewelSlot.entrySet()) {
            if (UniqueParser.PASSTHROUGH.equals(entry.getKey())) {
                JsonObject pt = entry.getValue().isJsonObject() ? entry.getValue().getAsJsonObject() : null;
                JsonArray ptSuffix = JsonUtil.optArr(pt, UniqueParser.SUFFIX);
                if (ptSuffix != null) effectiveSuffix = ptSuffix;
            } else if (UniqueParser.SUFFIX.equals(entry.getKey()) && entry.getValue().isJsonArray()) {
                effectiveSuffix = entry.getValue().getAsJsonArray();
            }
        }
        return effectiveSuffix;
    }

    private static JsonArray findLegacySuffix(JsonObject jewelMods, List<String> problems) {
        if (jewelMods.has(UniqueParser.MODIFIER_GROUP)) {
            JsonObject groups = JsonUtil.optObj(jewelMods, UniqueParser.MODIFIER_GROUP);
            if (groups == null) {
                problems.add("jewel modifiers: modifierGroup is not an object");
                return null;
            }
            JsonArray suffix = JsonUtil.optArr(groups, UniqueParser.SUFFIX);
            if (suffix == null) problems.add("jewel modifiers: modifierGroup.SUFFIX is missing or not an array");
            return suffix;
        }
        if (jewelMods.has(UniqueParser.SUFFIX)) {
            JsonArray suffix = JsonUtil.optArr(jewelMods, UniqueParser.SUFFIX);
            if (suffix == null) problems.add("jewel modifiers: SUFFIX is not an array");
            return suffix;
        }
        problems.add("jewel modifiers: SUFFIX section is missing");
        return null;
    }

    private static void collectCatalogueSuffixNums(JsonArray suffix, JsonObject affixMap, Set<String> seenAttrs,
                                                   Map<String, Double> out, List<String> problems) {
        for (JsonElement e : suffix) {
            if (!e.isJsonObject()) continue;
            JsonObject def = resolveCatalogueSuffixLine(e.getAsJsonObject(), affixMap, seenAttrs, problems);
            if (def != null) recordFixedNumeric(def, seenAttrs, out);
        }
    }

    private static JsonObject resolveCatalogueSuffixLine(JsonObject line, JsonObject affixMap,
                                                         Set<String> seenAttrs, List<String> problems) {
        if (UniqueParser.hasUnsupportedShape(line)) {
            markRejectedAttribute(line, affixMap, seenAttrs);
            problems.add("gear_slots: unsupported steps/numbers suffix line");
            return null;
        }
        if (line.has(UniqueParser.RAW)) {
            JsonObject raw = JsonUtil.optObj(line, UniqueParser.RAW);
            if (raw != null && UniqueParser.hasUnsupportedShape(raw)) {
                markAttributeSeen(JsonUtil.optString(raw, UniqueParser.ATTRIBUTE), seenAttrs);
                problems.add("gear_slots: unsupported steps/numbers raw suffix entry");
                return null;
            }
            return raw;
        }
        if (line.has(UniqueParser.AFFIX)) {
            JsonObject def = UniqueParser.resolveAffixLine(line, affixMap, problems);
            if (def == null) markRejectedAttribute(line, affixMap, seenAttrs);
            return def;
        }
        return line;
    }

    private static void markRejectedAttribute(JsonObject line, JsonObject affixMap, Set<String> seenAttrs) {
        markAttributeSeen(rejectedStepsNumbersAttribute(line, affixMap), seenAttrs);
    }

    private static void markAttributeSeen(String rawAttr, Set<String> seenAttrs) {
        if (rawAttr == null) return;
        String attr = UniqueParser.stripNs(rawAttr);
        if (Stats.num(attr) != null) seenAttrs.add(attr);
    }

    private static String rejectedStepsNumbersAttribute(JsonObject line, JsonObject affixMap) {
        boolean lineUnsupported = UniqueParser.hasUnsupportedShape(line);
        String affixName = JsonUtil.optString(line, UniqueParser.AFFIX);
        JsonObject affixDef = affixMap != null && affixName != null ? JsonUtil.optObj(affixMap, affixName) : null;
        boolean defUnsupported = affixDef != null && UniqueParser.hasUnsupportedShape(affixDef);
        if (!lineUnsupported && !defUnsupported) return null;
        String rawAttr = JsonUtil.optString(line, UniqueParser.ATTRIBUTE);
        if (rawAttr == null) {
            JsonObject raw = JsonUtil.optObj(line, UniqueParser.RAW);
            if (raw != null) rawAttr = JsonUtil.optString(raw, UniqueParser.ATTRIBUTE);
        }
        if (rawAttr == null && affixDef != null) rawAttr = JsonUtil.optString(affixDef, UniqueParser.ATTRIBUTE);
        return rawAttr != null ? UniqueParser.stripNs(rawAttr) : null;
    }

    private static void recordFixedNumeric(JsonObject def, Set<String> seenAttrs, Map<String, Double> out) {
        String rawAttr = JsonUtil.optString(def, UniqueParser.ATTRIBUTE);
        if (rawAttr == null) return;
        String attr = UniqueParser.stripNs(rawAttr);
        if (Stats.num(attr) == null) return;
        if (!seenAttrs.add(attr)) return;
        if (UniqueParser.hasUnsupportedShape(def)) return;
        JsonArray tiers = JsonUtil.optArr(def, UniqueParser.TIERS);
        if (tiers == null || tiers.isEmpty() || !tiers.get(0).isJsonObject()) return;
        JsonObject val = JsonUtil.optObj(tiers.get(0).getAsJsonObject(), UniqueParser.VALUE);
        if (val == null) return;
        Double min = JsonUtil.optDouble(val, UniqueParser.MIN);
        Double max = JsonUtil.optDouble(val, UniqueParser.MAX);
        if (min != null && max != null && min > 0 && Math.abs(min - max) < 1e-9) {
            out.put(attr, min);
        }
    }
}
