package dev.hoyin1600p.vhtoolforge.pack;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.hoyin1600p.vhtoolforge.stat.StatIds;
import dev.hoyin1600p.vhtoolforge.stat.Stats;
import dev.hoyin1600p.vhtoolforge.util.JsonUtil;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Parses pack unique jewel definitions from VH 4.0.4+ gear_catalogue or legacy gear_modifiers JSON. */
final class UniqueParser {
    static final String SLOTS = "slots";
    static final String UNIQUE = "unique";
    static final String JEWEL = "jewel";
    static final String PASSTHROUGH = "passthrough";
    static final String AFFIXES = "affixes";
    static final String AFFIX = "affix";
    static final String RAW = "raw";
    static final String STEPS = "steps";
    static final String NUMBERS = "numbers";
    static final String ATTRIBUTE = "attribute";
    static final String IDENTIFIER = "identifier";
    static final String VALUE = "value";
    static final String TIERS = "tiers";
    static final String SUFFIX = "SUFFIX";
    static final String MODIFIER_GROUP = "modifierGroup";
    static final String MIN = "min";
    static final String MAX = "max";

    private static final String REGISTRY = "registry";
    private static final String ITEM = "item";
    private static final String NAME = "name";
    private static final String LORE = "lore";
    private static final String MODIFIER_IDENTIFIERS = "modifierIdentifiers";
    private static final String EFFECTS = "effects";
    private static final String STEP = "step";
    private static final String FLAG = "flag";
    private static final String DISPLAY_NAME = "displayName";
    private static final String ABILITY_ID = "abilityId";

    private static final class UniqueAccumulator {
        PackConfig.SizeRange size = new PackConfig.SizeRange(0, 0, 1);
        boolean sizeKnown;
        final Map<String, Double> nums = new LinkedHashMap<>();
        final Set<String> flags = new LinkedHashSet<>();
        final List<String> extras = new ArrayList<>();
    }

    private UniqueParser() {}

    static void parseUniques(JsonObject gear, JsonObject mods, JsonObject affixes, JsonObject uniqueEffects,
                             List<PackConfig.UniqueJewel> out, List<String> problems) {
        if (gear == null || mods == null || !gear.has(REGISTRY)) return;
        JsonObject registry = JsonUtil.optObj(gear, REGISTRY);
        if (registry == null) {
            problems.add("unique_gear: registry is not an object");
            return;
        }
        Map<String, JsonObject> defs = collectModifierDefs(mods, affixes, problems);
        Map<String, String> effectNames = collectEffectNames(uniqueEffects, problems);
        for (Map.Entry<String, JsonElement> entry : registry.entrySet()) {
            PackConfig.UniqueJewel u = parseUniqueEntry(entry.getKey(), entry.getValue(), defs, effectNames, problems);
            if (u != null) out.add(u);
        }
    }

    private static PackConfig.UniqueJewel parseUniqueEntry(String key, JsonElement value,
                                                           Map<String, JsonObject> defs,
                                                           Map<String, String> effectNames,
                                                           List<String> problems) {
        if (!value.isJsonObject()) {
            problems.add(key + ": unique entry is not an object");
            return null;
        }
        JsonObject u = value.getAsJsonObject();
        String item = JsonUtil.optString(u, ITEM);
        if (item == null) {
            if (u.has(ITEM)) problems.add(key + ": invalid item");
            return null;
        }
        if (!"the_vault:jewel".equals(item)) return null;
        String name = JsonUtil.optString(u, NAME);
        if (name == null) name = key;
        UniqueAccumulator acc = new UniqueAccumulator();
        parseUniqueModifiers(u, name, defs, effectNames, acc, problems);
        if (!acc.sizeKnown) problems.add(name + ": unknown jewel size");
        String lore = JsonUtil.optString(u, LORE);
        return new PackConfig.UniqueJewel(key, name, acc.size, acc.nums, acc.flags, acc.extras, lore, acc.sizeKnown);
    }

    private static void parseUniqueModifiers(JsonObject u, String name, Map<String, JsonObject> defs,
                                             Map<String, String> effectNames, UniqueAccumulator acc,
                                             List<String> problems) {
        if (!u.has(MODIFIER_IDENTIFIERS)) return;
        JsonObject ids = JsonUtil.optObj(u, MODIFIER_IDENTIFIERS);
        if (ids == null) {
            problems.add(name + ": modifierIdentifiers is not an object");
            return;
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
                applyModifier(name, idStr, defs, effectNames, acc, problems);
            }
        }
    }

    private static void applyModifier(String name, String idStr, Map<String, JsonObject> defs,
                                      Map<String, String> effectNames, UniqueAccumulator acc,
                                      List<String> problems) {
        JsonObject def = defs.get(idStr);
        if (def == null) {
            problems.add(name + ": no modifier " + idStr);
            return;
        }
        String rawAttr = JsonUtil.optString(def, ATTRIBUTE);
        if (rawAttr == null) {
            problems.add(name + ": modifier " + idStr + " missing attribute");
            return;
        }
        String attr = stripNs(rawAttr);
        JsonObject value = firstTierValue(def, name + ": modifier " + idStr, problems);
        if (value == null) return;
        if (StatIds.JEWEL_SIZE.equals(attr)) {
            applySizeModifier(name, idStr, value, effectNames, acc, problems);
            return;
        }
        if (value.has(FLAG)) {
            Boolean flag = JsonUtil.optBool(value, FLAG);
            if (flag == null) problems.add(name + ": invalid flag for " + idStr);
            else if (flag) acc.flags.add(attr);
            return;
        }
        if (value.has(MIN) && value.has(MAX) && Stats.num(attr) != null) {
            Double min = JsonUtil.optDouble(value, MIN);
            Double max = JsonUtil.optDouble(value, MAX);
            if (min == null || max == null) problems.add(name + ": invalid numeric range for " + idStr);
            else acc.nums.put(attr, min);
            return;
        }
        acc.extras.add(effectNames.getOrDefault(idStr, describe(attr, value)));
    }

    private static void applySizeModifier(String name, String idStr, JsonObject value,
                                          Map<String, String> effectNames, UniqueAccumulator acc,
                                          List<String> problems) {
        Integer min = JsonUtil.optInt(value, MIN);
        Integer max = JsonUtil.optInt(value, MAX);
        if (min == null || max == null) {
            problems.add(name + ": invalid jewel size range for " + idStr);
            return;
        }
        Integer stepVal = JsonUtil.optInt(value, STEP);
        if (value.has(STEP) && stepVal == null) {
            problems.add(name + ": invalid step for " + idStr);
        }
        int step = stepVal != null ? stepVal : 1;
        acc.size = new PackConfig.SizeRange(min, max, step);
        acc.sizeKnown = true;
        if (effectNames.containsKey(idStr)) {
            acc.extras.add(effectNames.get(idStr));
        } else if (acc.size.addsCapacity()) {
            String range = acc.size.fixed()
                    ? String.valueOf(-acc.size.max())
                    : (-acc.size.max()) + "-" + (-acc.size.min());
            acc.extras.add("+" + range + " extra capacity");
        }
    }

    static Map<String, JsonObject> collectModifierDefs(JsonObject mods, JsonObject affixes, List<String> problems) {
        if (mods.has(SLOTS)) {
            return collectCatalogueDefs(mods, affixes, problems);
        }
        return collectLegacyDefs(mods, problems);
    }

    private static Map<String, JsonObject> collectCatalogueDefs(JsonObject mods, JsonObject affixes,
                                                                List<String> problems) {
        Map<String, JsonObject> defs = new HashMap<>();
        JsonObject slots = JsonUtil.optObj(mods, SLOTS);
        if (slots == null) {
            problems.add("gear_slots: slots is not an object");
            return defs;
        }
        if (!slots.has(UNIQUE)) return defs;
        JsonObject unique = JsonUtil.optObj(slots, UNIQUE);
        if (unique == null) {
            problems.add("gear_slots: slots.unique is not an object");
            return defs;
        }
        JsonObject affixMap = readAffixMap(affixes, problems);
        Map<String, JsonArray> sections = collectUniqueSections(unique, problems);
        for (Map.Entry<String, JsonArray> sec : sections.entrySet()) {
            collectSectionDefs(sec.getKey(), sec.getValue(), affixMap, defs, problems);
        }
        return defs;
    }

    static JsonObject readAffixMap(JsonObject affixes, List<String> problems) {
        if (affixes == null || !affixes.has(AFFIXES)) return null;
        JsonObject affixMap = JsonUtil.optObj(affixes, AFFIXES);
        if (affixMap == null) problems.add("affixes: affixes is not an object");
        return affixMap;
    }

    private static Map<String, JsonArray> collectUniqueSections(JsonObject unique, List<String> problems) {
        Map<String, JsonArray> sections = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> sec : unique.entrySet()) {
            if (PASSTHROUGH.equals(sec.getKey())) {
                collectPassthroughSections(sec.getValue(), sections, problems);
                continue;
            }
            if (!sec.getValue().isJsonArray()) {
                problems.add("gear_slots: " + sec.getKey() + " is not an array");
                continue;
            }
            sections.put(sec.getKey(), sec.getValue().getAsJsonArray());
        }
        return sections;
    }

    private static void collectPassthroughSections(JsonElement ptEl, Map<String, JsonArray> sections,
                                                   List<String> problems) {
        if (!ptEl.isJsonObject()) {
            problems.add("gear_slots: passthrough is not an object");
            return;
        }
        for (Map.Entry<String, JsonElement> pt : ptEl.getAsJsonObject().entrySet()) {
            if (!pt.getValue().isJsonArray()) {
                problems.add("gear_slots: passthrough." + pt.getKey() + " is not an array");
                continue;
            }
            sections.put(pt.getKey(), pt.getValue().getAsJsonArray());
        }
    }

    private static void collectSectionDefs(String secKey, JsonArray arr, JsonObject affixMap,
                                           Map<String, JsonObject> defs, List<String> problems) {
        for (JsonElement e : arr) {
            if (!e.isJsonObject()) {
                problems.add("gear_slots: invalid entry in " + secKey);
                continue;
            }
            JsonObject line = e.getAsJsonObject();
            if (hasUnsupportedShape(line)) {
                problems.add("gear_slots: unsupported steps/numbers line in " + secKey);
                continue;
            }
            JsonObject resolved = resolveSectionLine(secKey, line, affixMap, problems);
            if (resolved == null) continue;
            String id = JsonUtil.optString(resolved, IDENTIFIER);
            if (id != null) defs.put(id, resolved);
        }
    }

    private static JsonObject resolveSectionLine(String secKey, JsonObject line, JsonObject affixMap,
                                                   List<String> problems) {
        if (line.has(RAW)) {
            JsonObject raw = JsonUtil.optObj(line, RAW);
            if (raw == null) {
                problems.add("gear_slots: raw is not an object");
                return null;
            }
            if (hasUnsupportedShape(raw)) {
                problems.add("gear_slots: unsupported steps/numbers raw entry in " + secKey);
                return null;
            }
            return raw;
        }
        if (line.has(AFFIX)) {
            return resolveAffixLine(line, affixMap, problems);
        }
        return line;
    }

    private static Map<String, JsonObject> collectLegacyDefs(JsonObject mods, List<String> problems) {
        Map<String, JsonObject> defs = new HashMap<>();
        JsonObject groups = mods.has(MODIFIER_GROUP) ? JsonUtil.optObj(mods, MODIFIER_GROUP) : mods;
        if (groups == null) {
            problems.add("unique modifiers: modifierGroup is not an object");
            return defs;
        }
        for (Map.Entry<String, JsonElement> g : groups.entrySet()) {
            if (!g.getValue().isJsonArray()) continue;
            for (JsonElement e : g.getValue().getAsJsonArray()) {
                if (!e.isJsonObject()) continue;
                JsonObject o = e.getAsJsonObject();
                String id = JsonUtil.optString(o, IDENTIFIER);
                if (id != null) defs.put(id, o);
            }
        }
        return defs;
    }

    private static Map<String, String> collectEffectNames(JsonObject uniqueEffects, List<String> problems) {
        Map<String, String> names = new HashMap<>();
        if (uniqueEffects == null || !uniqueEffects.has(EFFECTS)) return names;
        JsonObject effects = JsonUtil.optObj(uniqueEffects, EFFECTS);
        if (effects == null) {
            problems.add("unique_effects: effects is not an object");
            return names;
        }
        for (Map.Entry<String, JsonElement> e : effects.entrySet()) {
            if (!e.getValue().isJsonObject()) {
                problems.add("unique_effects: invalid entry " + e.getKey());
                continue;
            }
            String name = JsonUtil.optString(e.getValue().getAsJsonObject(), NAME);
            if (name != null) names.put(e.getKey(), name);
        }
        return names;
    }

    private static JsonObject firstTierValue(JsonObject def, String context, List<String> problems) {
        if (!def.has(TIERS)) {
            problems.add(context + " missing tiers");
            return null;
        }
        JsonArray tiers = JsonUtil.optArr(def, TIERS);
        if (tiers == null || tiers.isEmpty() || !tiers.get(0).isJsonObject()) {
            problems.add(context + " invalid tiers");
            return null;
        }
        JsonObject v = JsonUtil.optObj(tiers.get(0).getAsJsonObject(), VALUE);
        if (v == null) {
            problems.add(context + " missing value");
            return null;
        }
        return v;
    }

    private static String describe(String attr, JsonObject value) {
        String where = JsonUtil.optString(value, DISPLAY_NAME);
        String base = Stats.name(attr);
        String abilityId = JsonUtil.optString(value, ABILITY_ID);
        if (abilityId != null) base = "Cast " + abilityId.replace('_', ' ') + " on loot";
        return where == null ? base : base + " (" + where + ")";
    }

    static JsonObject resolveAffixLine(JsonObject line, JsonObject affixMap, List<String> problems) {
        String affixName = JsonUtil.optString(line, AFFIX);
        if (affixName == null) {
            problems.add("gear_slots: invalid affix name");
            return null;
        }
        if (hasUnsupportedShape(line)) {
            problems.add("gear_slots: unsupported steps/numbers affix line " + affixName);
            return null;
        }
        if (affixMap == null) return null;
        JsonObject affixDef = JsonUtil.optObj(affixMap, affixName);
        if (affixDef == null) {
            problems.add("affixes: missing or invalid affix " + affixName);
            return null;
        }
        if (hasUnsupportedShape(affixDef)) {
            problems.add("affixes: unsupported steps/numbers affix " + affixName);
            return null;
        }
        String attr = JsonUtil.optString(affixDef, ATTRIBUTE);
        if (attr == null) {
            problems.add("affixes: " + affixName + " missing attribute");
            return null;
        }
        String id = JsonUtil.optString(line, IDENTIFIER);
        if (id == null) {
            if (line.has(IDENTIFIER)) {
                problems.add("gear_slots: invalid identifier for affix " + affixName);
                return null;
            }
            id = "the_vault:" + affixName;
        }
        return buildSyntheticAffix(attr, id, affixDef, line, problems);
    }

    private static JsonObject buildSyntheticAffix(String attr, String id, JsonObject affixDef,
                                                    JsonObject line, List<String> problems) {
        JsonObject baseVal = JsonUtil.optObj(affixDef, VALUE);
        JsonObject value = baseVal != null ? baseVal.deepCopy() : new JsonObject();
        if (line.has(VALUE)) {
            JsonObject ovObj = JsonUtil.optObj(line, VALUE);
            if (ovObj == null) {
                problems.add("gear_slots: invalid value override for " + id);
            } else {
                for (Map.Entry<String, JsonElement> ov : ovObj.entrySet()) {
                    value.add(ov.getKey(), ov.getValue().deepCopy());
                }
            }
        }
        JsonObject synthetic = new JsonObject();
        synthetic.addProperty(ATTRIBUTE, attr);
        synthetic.addProperty(IDENTIFIER, id);
        JsonObject tier = new JsonObject();
        tier.add(VALUE, value);
        JsonArray tiers = new JsonArray();
        tiers.add(tier);
        synthetic.add(TIERS, tiers);
        return synthetic;
    }

    static boolean hasUnsupportedShape(JsonObject obj) {
        return obj.has(STEPS) || obj.has(NUMBERS);
    }

    static boolean hasUniqueSlot(JsonObject catalogue) {
        JsonObject slots = JsonUtil.optObj(catalogue, SLOTS);
        return slots != null && JsonUtil.optObj(slots, UNIQUE) != null;
    }

    static boolean hasJewelSlot(JsonObject catalogue) {
        JsonObject slots = JsonUtil.optObj(catalogue, SLOTS);
        return slots != null && JsonUtil.optObj(slots, JEWEL) != null;
    }

    static String stripNs(String id) {
        int i = id.indexOf(':');
        return i < 0 ? id : id.substring(i + 1);
    }
}
