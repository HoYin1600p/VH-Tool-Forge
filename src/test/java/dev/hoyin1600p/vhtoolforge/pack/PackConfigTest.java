package dev.hoyin1600p.vhtoolforge.pack;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.hoyin1600p.vhtoolforge.stat.StatIds;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PackConfigTest {
    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    private static final String MODIFIERS = """
            {"modifierGroup": {
              "size": [
                {"identifier": "size_fixed", "attribute": "the_vault:jewel_size", "tiers": [{"value": {"min": 5, "max": 5}}]},
                {"identifier": "size_range", "attribute": "the_vault:jewel_size", "tiers": [{"value": {"min": 10, "max": 20, "step": 5}}]}
              ],
              "effects": [
                {"identifier": "mining", "attribute": "the_vault:mining_speed", "tiers": [{"value": {"min": 0.5, "max": 2.0}}]},
                {"identifier": "smelt", "attribute": "the_vault:smelting", "tiers": [{"value": {"flag": true}}]},
                {"identifier": "odd", "attribute": "the_vault:mystery", "tiers": [{"value": {"displayName": "Where"}}]}
              ]
            }}
            """;

    private static final String GEAR = """
            {"registry": {
              "fixed_one": {"item": "the_vault:jewel", "name": "Fixed One",
                "modifierIdentifiers": {"a": ["size_fixed"], "b": ["mining", "smelt"]}, "lore": "Old lore"},
              "ranged_one": {"item": "the_vault:jewel", "modifierIdentifiers": {"a": ["size_range", "odd", "gone"]}},
              "a_sword": {"item": "the_vault:sword", "name": "Not A Jewel"}
            }}
            """;

    @Test
    void parsesUniqueJewelsWithFixedAndRangedSizes() {
        PackConfig pc = new PackConfig();
        pc.parseUniques(json(GEAR), json(MODIFIERS));

        assertEquals(2, pc.uniques.size());
        PackConfig.UniqueJewel fixed = pc.uniques.get(0);
        assertEquals("fixed_one", fixed.key());
        assertEquals("Fixed One", fixed.name());
        assertTrue(fixed.size().fixed());
        assertEquals(5, fixed.size().min());
        assertEquals(0.5, fixed.nums().get(StatIds.MINING_SPEED));
        assertTrue(fixed.flags().contains(StatIds.SMELTING));
        assertEquals("Old lore", fixed.lore());

        PackConfig.UniqueJewel ranged = pc.uniques.get(1);
        assertEquals("ranged_one", ranged.name()); // no name: falls back to the registry key
        assertFalse(ranged.size().fixed());
        assertEquals(10, ranged.size().min());
        assertEquals(20, ranged.size().max());
        assertEquals(5, ranged.size().step());
        assertEquals(15, ranged.size().clamp(14));
        assertEquals(20, ranged.size().clamp(99));
        assertNull(ranged.lore());
        assertEquals(List.of("Mystery (Where)"), ranged.extras());
        assertEquals(List.of("ranged_one: no modifier gone"), pc.problems);
    }

    @Test
    void missingUniqueFilesLeaveTheListEmpty() {
        PackConfig pc = new PackConfig();
        pc.parseUniques(null, json(MODIFIERS));
        pc.parseUniques(json(GEAR), null);
        pc.parseUniques(json("{}"), json(MODIFIERS));
        assertTrue(pc.uniques.isEmpty());
    }

    @Test
    void parsesFlagRecipesAndIgnoresOthers() {
        PackConfig pc = new PackConfig();
        JsonObject recipes = json("""
                {"jewelCraftingRecipes": [
                  {"jewelAttribute": "the_vault:smelting", "size": 7,
                   "inputs": [{"ITEM": "the_vault:gem", "AMOUNT": 2}, {"ITEM": "the_vault:ingot", "AMOUNT": 1}]},
                  {"jewelAttribute": "the_vault:mining_speed", "size": 4, "inputs": []},
                  {"jewelAttribute": "the_vault:smelting", "size": 99, "inputs": []}
                ]}
                """);
        pc.parseCrafts(recipes, id -> id.substring(id.indexOf(':') + 1).toUpperCase());

        assertEquals(1, pc.crafts.size()); // the non-flag recipe is ignored, the first flag recipe wins
        assertEquals(7, pc.crafts.get(StatIds.SMELTING).size());
        assertEquals("2 GEM, 1 INGOT", pc.crafts.get(StatIds.SMELTING).cost());
    }

    @Test
    void parsesVh404GearCatalogueUniqueJewels() {
        JsonObject gear = json("""
                {"registry": {
                  "the_vault:kaleidoscope": {"item": "the_vault:jewel", "name": "Kaleidoscope",
                    "modifierIdentifiers": {"IMPLICIT": ["the_vault:u_jewel_size"],
                      "PREFIX": ["the_vault:u_wooden_affinity", "the_vault:u_coin_affinity",
                                 "the_vault:u_gilded_affinity", "the_vault:u_ornate_affinity",
                                 "the_vault:u_living_affinity"]}},
                  "the_vault:manabloom": {"item": "the_vault:jewel", "name": "Manabloom",
                    "modifierIdentifiers": {"IMPLICIT": ["the_vault:u_jewel_size_manabloom"],
                      "PREFIX": ["the_vault:u_mana_looting"]}},
                  "the_vault:pax": {"item": "the_vault:jewel", "name": "Pax",
                    "modifierIdentifiers": {"IMPLICIT": ["the_vault:u_jewel_size_pax"],
                      "PREFIX": ["the_vault:u_picking", "the_vault:u_axing", "the_vault:u_shovelling"]}},
                  "the_vault:frozen_heart": {"item": "the_vault:jewel", "name": "Frozen Heart",
                    "modifierIdentifiers": {"IMPLICIT": ["the_vault:u_jewel_size"],
                      "SUFFIX": ["the_vault:u_ability_cast_on_loot"]}},
                  "the_vault:geode": {"item": "the_vault:jewel", "name": "Geode",
                    "modifierIdentifiers": {"IMPLICIT": ["the_vault:u_jewel_size_geode"]}},
                  "the_vault:seekers_eye": {"item": "the_vault:jewel", "name": "Seeker's Eye",
                    "modifierIdentifiers": {"IMPLICIT": ["the_vault:u_jewel_size_seekers_eye"],
                      "SUFFIX": ["the_vault:u_seekers_eye_hunter"]}}
                }}
                """);
        JsonObject gearSlots = json("""
                {"slots": {"unique": {
                  "IMPLICIT": [
                    {"raw": {"identifier": "the_vault:u_jewel_size", "attribute": "the_vault:jewel_size",
                      "tiers": [{"value": {"min": 0, "max": 2, "step": 1}}]}},
                    {"raw": {"identifier": "the_vault:u_jewel_size_manabloom", "attribute": "the_vault:jewel_size",
                      "tiers": [{"value": {"min": 0, "max": 0, "step": 1}}]}},
                    {"raw": {"identifier": "the_vault:u_jewel_size_pax", "attribute": "the_vault:jewel_size",
                      "tiers": [{"value": {"min": 0, "max": 1, "step": 1}}]}},
                    {"raw": {"identifier": "the_vault:u_jewel_size_geode", "attribute": "the_vault:jewel_size",
                      "tiers": [{"value": {"min": -4, "max": -2, "step": 1}}]}},
                    {"raw": {"identifier": "the_vault:u_jewel_size_seekers_eye", "attribute": "the_vault:jewel_size",
                      "tiers": [{"value": {"min": 3, "max": 5, "step": 1}}]}}
                  ],
                  "PREFIX": [
                    {"affix": "wooden_affinity", "identifier": "the_vault:u_wooden_affinity"},
                    {"raw": {"identifier": "the_vault:u_coin_affinity", "attribute": "the_vault:coin_affinity", "tiers": [{"value": {"flag": true}}]}},
                    {"raw": {"identifier": "the_vault:u_gilded_affinity", "attribute": "the_vault:gilded_affinity", "tiers": [{"value": {"flag": true}}]}},
                    {"raw": {"identifier": "the_vault:u_ornate_affinity", "attribute": "the_vault:ornate_affinity", "tiers": [{"value": {"flag": true}}]}},
                    {"raw": {"identifier": "the_vault:u_living_affinity", "attribute": "the_vault:living_affinity", "tiers": [{"value": {"flag": true}}]}},
                    {"raw": {"identifier": "the_vault:u_mana_looting", "attribute": "the_vault:mana_per_looted_tile",
                      "tiers": [{"value": {"displayName": "Chest"}}]}},
                    {"raw": {"identifier": "the_vault:u_picking", "attribute": "the_vault:picking", "tiers": [{"value": {"flag": true}}]}},
                    {"raw": {"identifier": "the_vault:u_axing", "attribute": "the_vault:axing", "tiers": [{"value": {"flag": true}}]}},
                    {"raw": {"identifier": "the_vault:u_shovelling", "attribute": "the_vault:shovelling", "tiers": [{"value": {"flag": true}}]}}
                  ],
                  "SUFFIX": [
                    {"raw": {"identifier": "the_vault:u_ability_cast_on_loot", "attribute": "the_vault:ability_cast_on_loot",
                      "tiers": [{"value": {"abilityId": "Nova_Slow", "displayName": "Omega Chest"}}]}},
                    {"raw": {"identifier": "the_vault:u_seekers_eye_hunter", "attribute": "the_vault:ability_cast_on_loot",
                      "tiers": [{"value": {"abilityId": "Hunter_Base", "displayName": "Omega Chest"}}]}}
                  ]
                }}}
                """);
        JsonObject affixes = json("""
                {"affixes": {
                  "wooden_affinity": {"attribute": "the_vault:wooden_affinity", "value": {"flag": true}}
                }}
                """);
        JsonObject effects = json("""
                {"effects": {
                  "the_vault:u_mana_looting": {"name": "Mana Bloom"},
                  "the_vault:u_ability_cast_on_loot": {"name": "Frozen Hoard"},
                  "the_vault:u_seekers_eye_hunter": {"name": "Seeker's Sight"},
                  "the_vault:u_jewel_size_geode": {"name": "Hollow Core"}
                }}
                """);

        PackConfig pc = new PackConfig();
        pc.parseUniques(gear, gearSlots, affixes, effects);

        assertEquals(6, pc.uniques.size());
        assertTrue(pc.problems.isEmpty(), () -> "Unexpected problems: " + pc.problems);

        PackConfig.UniqueJewel kaleidoscope = pc.uniques.get(0);
        assertEquals(0, kaleidoscope.size().min());
        assertEquals(2, kaleidoscope.size().max());
        assertTrue(kaleidoscope.flags().contains(StatIds.WOODEN_AFFINITY));
        assertTrue(kaleidoscope.flags().contains(StatIds.COIN_AFFINITY));
        assertEquals(5, kaleidoscope.flags().size());

        PackConfig.UniqueJewel manabloom = pc.uniques.get(1);
        assertTrue(manabloom.size().fixed());
        assertEquals(0, manabloom.size().min());
        assertEquals(List.of("Mana Bloom"), manabloom.extras());

        PackConfig.UniqueJewel pax = pc.uniques.get(2);
        assertEquals(0, pax.size().min());
        assertEquals(1, pax.size().max());
        assertEquals(3, pax.flags().size());

        PackConfig.UniqueJewel frozen = pc.uniques.get(3);
        assertEquals(0, frozen.size().min());
        assertEquals(2, frozen.size().max());
        assertEquals(List.of("Frozen Hoard"), frozen.extras());

        PackConfig.UniqueJewel geode = pc.uniques.get(4);
        assertTrue(geode.size().addsCapacity());
        assertEquals(-4, geode.size().min());
        assertEquals(-2, geode.size().max());
        assertEquals(-3, geode.size().clamp(-3));
        assertEquals(List.of("Hollow Core"), geode.extras());

        PackConfig.UniqueJewel seekers = pc.uniques.get(5);
        assertEquals(3, seekers.size().min());
        assertEquals(5, seekers.size().max());
        assertEquals(List.of("Seeker's Sight"), seekers.extras());
    }

    @Test
    void parsesFlagAndFixedNumericRecipesAndSkipsRangedNumeric() {
        PackConfig pc = new PackConfig();
        JsonObject recipes = json("""
                {"jewelCraftingRecipes": [
                  {"jewelAttribute": "the_vault:picking", "size": 0, "inputs": [{"ITEM": "the_vault:gemstone", "AMOUNT": 1}]},
                  {"jewelAttribute": "the_vault:looter_affinity", "size": 0, "inputs": [{"ITEM": "the_vault:gemstone", "AMOUNT": 1}]},
                  {"jewelAttribute": "the_vault:smelting", "size": 2, "inputs": [{"ITEM": "the_vault:gemstone", "AMOUNT": 1}]},
                  {"jewelAttribute": "the_vault:pulverizing", "size": 1, "inputs": []},
                  {"jewelAttribute": "the_vault:hydrovoid", "size": 2, "inputs": []},
                  {"jewelAttribute": "the_vault:soulbound", "size": 1, "inputs": []},
                  {"jewelAttribute": "the_vault:mining_speed", "size": 1, "inputs": [{"ITEM": "the_vault:gemstone", "AMOUNT": 1}]},
                  {"jewelAttribute": "the_vault:item_quantity", "size": 1, "inputs": []}
                ]}
                """);
        JsonObject jewelMods = json("""
                {"modifierGroup": {
                  "SUFFIX": [
                    {"attribute": "the_vault:mining_speed", "tiers": [
                      {"minLevel": 0, "maxLevel": -1, "value": {"min": 8.0, "max": 8.0, "step": 0.1}},
                      {"minLevel": 101, "maxLevel": -1, "value": {"min": 10.1, "max": 16.0, "step": 0.1}}
                    ]},
                    {"attribute": "the_vault:item_quantity", "tiers": [
                      {"minLevel": 0, "maxLevel": -1, "value": {"min": 0.02, "max": 0.05, "step": 0.01}}
                    ]}
                  ]
                }}
                """);
        pc.parseCrafts(recipes, jewelMods, id -> id.substring(id.indexOf(':') + 1).toUpperCase());

        assertEquals(6, pc.crafts.size());
        assertEquals(0, pc.crafts.get(StatIds.PICKING).size());
        assertEquals(0, pc.crafts.get(StatIds.LOOTER_AFFINITY).size());
        assertEquals(2, pc.crafts.get(StatIds.SMELTING).size());
        assertEquals(1, pc.crafts.get(StatIds.PULVERIZING).size());
        assertEquals(2, pc.crafts.get(StatIds.HYDROVOID).size());
        assertEquals(1, pc.crafts.get(StatIds.SOULBOUND).size());
        assertNull(pc.crafts.get(StatIds.PICKING).value());

        assertEquals(1, pc.numCrafts.size());
        assertEquals(1, pc.numCrafts.get(StatIds.MINING_SPEED).size());
        assertEquals(8.0, pc.numCrafts.get(StatIds.MINING_SPEED).value());
        assertFalse(pc.numCrafts.containsKey(StatIds.ITEM_QUANTITY));
    }

    @Test
    void missingRecipeFileAddsNothing() {
        PackConfig pc = new PackConfig();
        pc.parseCrafts(null, id -> id);
        pc.parseCrafts(json("{}"), id -> id);
        assertTrue(pc.crafts.isEmpty());
        assertTrue(pc.numCrafts.isEmpty());
    }

    @Test
    void handlesMalformedEntriesWithoutThrowing() {
        PackConfig pc = new PackConfig();
        JsonObject gear = json("""
                {"registry": {
                  "bad_entry": "not_an_object",
                  "bad_item_type": {"item": 123, "name": "Bad Item"},
                  "bad_ids": {"item": "the_vault:jewel", "name": "Bad Ids", "modifierIdentifiers": "nope"},
                  "bad_affix_arr": {"item": "the_vault:jewel", "name": "Bad Affix",
                    "modifierIdentifiers": {"IMPLICIT": "not_an_array"}},
                  "good_one": {"item": "the_vault:jewel", "name": "Good One",
                    "modifierIdentifiers": {"IMPLICIT": ["size_ok", "no_attr", "bad_tiers", "bad_val", "bad_minmax", 42]}}
                }}
                """);
        JsonObject slots = json("""
                {"slots": {"unique": {
                  "IMPLICIT": [
                    {"raw": {"identifier": "size_ok", "attribute": "the_vault:jewel_size",
                      "tiers": [{"value": {"min": 2, "max": 4, "step": "bad"}}]}},
                    {"raw": {"identifier": "no_attr", "tiers": [{"value": {"min": 1, "max": 1}}]}},
                    {"raw": {"identifier": "bad_tiers", "attribute": "the_vault:mining_speed", "tiers": "not_array"}},
                    {"raw": {"identifier": "bad_val", "attribute": "the_vault:mining_speed", "tiers": [{"value": 7}]}},
                    {"raw": {"identifier": "bad_minmax", "attribute": "the_vault:mining_speed",
                      "tiers": [{"value": {"min": "abc", "max": {}}}]}}
                  ],
                  "BAD_SEC": "not_an_array"
                }}}
                """);
        pc.parseUniques(gear, slots, json("{\"affixes\": \"not_obj\"}"), json("{\"effects\": \"not_obj\"}"));

        assertEquals(3, pc.uniques.size());
        assertFalse(pc.uniques.get(0).sizeKnown());
        assertFalse(pc.uniques.get(1).sizeKnown());
        PackConfig.UniqueJewel good = pc.uniques.get(2);
        assertEquals("Good One", good.name());
        assertTrue(good.sizeKnown());
        assertEquals(2, good.size().min());
        assertEquals(4, good.size().max());
        assertEquals(1, good.size().step());
        assertFalse(pc.problems.isEmpty());

        JsonObject badRecipes = json("""
                {"jewelCraftingRecipes": [
                  "not_an_object",
                  {"size": 2, "inputs": []},
                  {"jewelAttribute": "the_vault:smelting", "size": "bad", "inputs": []},
                  {"jewelAttribute": "the_vault:smelting", "size": 3, "inputs": "not_array"},
                  {"jewelAttribute": "the_vault:smelting", "size": 4,
                    "inputs": [{"ITEM": "the_vault:gem"}, {"AMOUNT": 2}, {"ITEM": "the_vault:pog", "AMOUNT": 1}]}
                ]}
                """);
        int prevProblems = pc.problems.size();
        pc.parseCrafts(badRecipes, null, id -> id.substring(id.indexOf(':') + 1));
        assertTrue(pc.problems.size() > prevProblems);
        assertEquals(4, pc.crafts.get(StatIds.SMELTING).size());
        assertEquals("1 pog", pc.crafts.get(StatIds.SMELTING).cost());
    }

    @Test
    void unresolvedUniqueSizeSetsSizeKnownFalse() {
        PackConfig pc = new PackConfig();
        JsonObject gear = json("""
                {"registry": {
                  "no_size_jewel": {"item": "the_vault:jewel", "name": "No Size Jewel",
                    "modifierIdentifiers": {"PREFIX": ["smelt"]}}
                }}
                """);
        pc.parseUniques(gear, json(MODIFIERS));

        assertEquals(1, pc.uniques.size());
        PackConfig.UniqueJewel u = pc.uniques.get(0);
        assertFalse(u.sizeKnown());
        assertEquals(0, u.size().min());
        assertEquals(0, u.size().max());
        assertTrue(u.flags().contains(StatIds.SMELTING));
        assertTrue(pc.problems.contains("No Size Jewel: unknown jewel size"));
    }

    @Test
    void parsesPassthroughSectionAndAffixValueOverride() {
        PackConfig pc = new PackConfig();
        JsonObject gear = json("""
                {"registry": {
                  "the_vault:test_unique": {"item": "the_vault:jewel", "name": "Test Unique",
                    "modifierIdentifiers": {"IMPLICIT": ["the_vault:pt_size"],
                      "PREFIX": ["the_vault:custom_mining", "the_vault:wooden_affinity"]}}
                }}
                """);
        JsonObject slots = json("""
                {"slots": {"unique": {
                  "passthrough": {
                    "IMPLICIT": [
                      {"identifier": "the_vault:pt_size", "attribute": "the_vault:jewel_size",
                        "tiers": [{"value": {"min": 1, "max": 3, "step": 1}}]}
                    ]
                  },
                  "PREFIX": [
                    {"affix": "mining_base", "identifier": "the_vault:custom_mining", "value": {"min": 4.5, "max": 4.5}},
                    {"affix": "wooden_affinity"}
                  ]
                }}}
                """);
        JsonObject affixes = json("""
                {"affixes": {
                  "mining_base": {"attribute": "the_vault:mining_speed", "value": {"min": 1.0, "max": 2.0, "step": 0.5}},
                  "wooden_affinity": {"attribute": "the_vault:wooden_affinity", "value": {"flag": true}}
                }}
                """);

        pc.parseUniques(gear, slots, affixes, null);

        assertEquals(1, pc.uniques.size());
        assertTrue(pc.problems.isEmpty(), () -> "Unexpected problems: " + pc.problems);
        PackConfig.UniqueJewel u = pc.uniques.get(0);
        assertTrue(u.sizeKnown());
        assertEquals(1, u.size().min());
        assertEquals(3, u.size().max());
        assertEquals(4.5, u.nums().get(StatIds.MINING_SPEED));
        assertTrue(u.flags().contains(StatIds.WOODEN_AFFINITY));
    }

    @Test
    void fixedNumericCraftsUseOnlySuffixTierZero() {
        PackConfig pc = new PackConfig();
        JsonObject recipes = json("""
                {"jewelCraftingRecipes": [
                  {"jewelAttribute": "the_vault:mining_speed", "size": 1, "inputs": []},
                  {"jewelAttribute": "the_vault:trap_disarming", "size": 1, "inputs": []},
                  {"jewelAttribute": "the_vault:copiously", "size": 1, "inputs": []}
                ]}
                """);
        JsonObject jewelMods = json("""
                {"modifierGroup": {
                  "PREFIX": [
                    {"attribute": "the_vault:copiously", "tiers": [
                      {"minLevel": 0, "value": {"min": 0.05, "max": 0.05}}
                    ]}
                  ],
                  "SUFFIX": [
                    {"attribute": "the_vault:mining_speed", "tiers": [
                      {"minLevel": 0, "value": {"min": 6.0, "max": 6.0}},
                      {"minLevel": 50, "value": {"min": 10.0, "max": 12.0}}
                    ]},
                    {"attribute": "the_vault:trap_disarming", "tiers": [
                      {"minLevel": 10, "value": {"min": 0.1, "max": 0.1}},
                      {"minLevel": 0, "value": {"min": 0.05, "max": 0.05}}
                    ]}
                  ]
                }}
                """);

        pc.parseCrafts(recipes, jewelMods, id -> id);

        // Matches VH LeanJewels: SUFFIX tier index 0 is read directly regardless of minLevel
        assertEquals(2, pc.numCrafts.size());
        assertEquals(6.0, pc.numCrafts.get(StatIds.MINING_SPEED).value());
        assertEquals(0.1, pc.numCrafts.get(StatIds.TRAP_DISARMING).value());
        assertFalse(pc.numCrafts.containsKey(StatIds.COPIOUSLY));
    }

    @Test
    void modifierGroupWithoutValidSuffixYieldsEmptyNumCraftsAndProblem() {
        JsonObject recipes = json("""
                {"jewelCraftingRecipes": [
                  {"jewelAttribute": "the_vault:mining_speed", "size": 1, "inputs": []}
                ]}
                """);

        PackConfig prefixOnly = new PackConfig();
        prefixOnly.parseCrafts(recipes, json("""
                {"modifierGroup": {
                  "PREFIX": [
                    {"attribute": "the_vault:mining_speed", "tiers": [{"minLevel": 0, "value": {"min": 6.0, "max": 6.0}}]}
                  ]
                }}
                """), id -> id);
        assertTrue(prefixOnly.numCrafts.isEmpty());
        assertFalse(prefixOnly.problems.isEmpty());

        PackConfig badSuffix = new PackConfig();
        badSuffix.parseCrafts(recipes, json("""
                {"modifierGroup": {
                  "PREFIX": [
                    {"attribute": "the_vault:mining_speed", "tiers": [{"minLevel": 0, "value": {"min": 6.0, "max": 6.0}}]}
                  ],
                  "SUFFIX": "not_an_array"
                }}
                """), id -> id);
        assertTrue(badSuffix.numCrafts.isEmpty());
        assertFalse(badSuffix.problems.isEmpty());
    }

    @Test
    void parsesCatalogueOnlyNumericCraftsFromSlotsJewelAndAffixes() {
        JsonObject recipes = json("""
                {"jewelCraftingRecipes": [
                  {"jewelAttribute": "the_vault:mining_speed", "size": 1, "inputs": []},
                  {"jewelAttribute": "the_vault:durability", "size": 2, "inputs": []},
                  {"jewelAttribute": "the_vault:copiously", "size": 1, "inputs": []}
                ]}
                """);
        JsonObject catalogue = json("""
                {"slots": {"jewel": {
                  "PREFIX": [
                    {"raw": {"attribute": "the_vault:copiously", "tiers": [{"minLevel": 0, "value": {"min": 0.05, "max": 0.05}}]}}
                  ],
                  "SUFFIX": [
                    {"raw": {"attribute": "the_vault:mining_speed", "tiers": [{"minLevel": 0, "value": {"min": 7.5, "max": 7.5}}]}},
                    {"affix": "durability_fixed", "value": {"min": 120, "max": 120}}
                  ]
                }}}
                """);
        JsonObject affixes = json("""
                {"affixes": {
                  "durability_fixed": {"attribute": "the_vault:durability", "value": {"min": 50, "max": 100}}
                }}
                """);

        PackConfig pc = new PackConfig();
        pc.parseCrafts(recipes, catalogue, affixes, id -> id);

        assertEquals(2, pc.numCrafts.size());
        assertEquals(7.5, pc.numCrafts.get(StatIds.MINING_SPEED).value());
        assertEquals(120.0, pc.numCrafts.get(StatIds.DURABILITY).value());
        assertFalse(pc.numCrafts.containsKey(StatIds.COPIOUSLY));
    }

    @Test
    void loadCraftsPrefersGearCatalogueOverLegacyAndFallsBackWhenAbsent(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("recipes"));
        Files.createDirectories(dir.resolve("gear_catalogue"));
        Files.createDirectories(dir.resolve("gear_modifiers"));
        Files.writeString(dir.resolve("recipes/jewel_crafting_recipes.json"), """
                {"jewelCraftingRecipes": [
                  {"jewelAttribute": "the_vault:mining_speed", "size": 1, "inputs": []}
                ]}
                """, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("gear_modifiers/jewel.json"), """
                {"modifierGroup": {"SUFFIX": [
                  {"attribute": "the_vault:mining_speed", "tiers": [{"minLevel": 0, "value": {"min": 4.0, "max": 4.0}}]}
                ]}}
                """, StandardCharsets.UTF_8);

        // gear_slots.json without slots.jewel falls back to legacy gear_modifiers/jewel.json
        Files.writeString(dir.resolve("gear_catalogue/gear_slots.json"), """
                {"slots": {"unique": {}}}
                """, StandardCharsets.UTF_8);
        PackConfig fallback = new PackConfig();
        fallback.loadCrafts(dir, id -> id);
        assertEquals(4.0, fallback.numCrafts.get(StatIds.MINING_SPEED).value());

        // When slots.jewel is present, catalogue takes precedence over legacy
        Files.writeString(dir.resolve("gear_catalogue/gear_slots.json"), """
                {"slots": {"jewel": {"SUFFIX": [
                  {"raw": {"attribute": "the_vault:mining_speed", "tiers": [{"minLevel": 0, "value": {"min": 9.0, "max": 9.0}}]}}
                ]}}}
                """, StandardCharsets.UTF_8);
        PackConfig fromCatalogue = new PackConfig();
        fromCatalogue.loadCrafts(dir, id -> id);
        assertEquals(9.0, fromCatalogue.numCrafts.get(StatIds.MINING_SPEED).value());
    }

    @Test
    void parsesCataloguePassthroughSuffixForNumericCrafts() {
        JsonObject recipes = json("""
                {"jewelCraftingRecipes": [
                  {"jewelAttribute": "the_vault:mining_speed", "size": 1, "inputs": []},
                  {"jewelAttribute": "the_vault:durability", "size": 2, "inputs": []}
                ]}
                """);
        JsonObject catalogue = json("""
                {"slots": {"jewel": {
                  "passthrough": {
                    "SUFFIX": [
                      {"raw": {"attribute": "the_vault:mining_speed", "tiers": [{"minLevel": 0, "value": {"min": 8.5, "max": 8.5}}]}},
                      {"affix": "durability_pt"}
                    ]
                  }
                }}}
                """);
        JsonObject affixes = json("""
                {"affixes": {
                  "durability_pt": {"attribute": "the_vault:durability", "value": {"min": 200, "max": 200}}
                }}
                """);

        PackConfig pc = new PackConfig();
        pc.parseCrafts(recipes, catalogue, affixes, id -> id);
        assertTrue(pc.problems.isEmpty(), () -> "Unexpected problems: " + pc.problems);
        assertEquals(8.5, pc.numCrafts.get(StatIds.MINING_SPEED).value());
        assertEquals(200.0, pc.numCrafts.get(StatIds.DURABILITY).value());
    }

    @Test
    void loadUniquesFallsBackToLegacyWhenGearSlotsLacksUniqueSection(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("gear_catalogue"));
        Files.createDirectories(dir.resolve("gear_modifiers"));
        Files.writeString(dir.resolve("unique_gear.json"), GEAR, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("gear_modifiers/unique.json"), MODIFIERS, StandardCharsets.UTF_8);
        // gear_slots.json defines only slots.jewel (no slots.unique)
        Files.writeString(dir.resolve("gear_catalogue/gear_slots.json"), """
                {"slots": {"jewel": {"SUFFIX": []}}}
                """, StandardCharsets.UTF_8);

        PackConfig pc = new PackConfig();
        pc.loadUniques(dir);
        assertEquals(2, pc.uniques.size());
        assertEquals("Fixed One", pc.uniques.get(0).name());
        assertTrue(pc.uniques.get(0).sizeKnown());
    }

    @Test
    void rangedFirstModifierDoesNotAdvertiseLaterFixedValueAndPassthroughSuffixOverridesDirect() {
        JsonObject recipes = json("""
                {"jewelCraftingRecipes": [
                  {"jewelAttribute": "the_vault:mining_speed", "size": 1, "inputs": []},
                  {"jewelAttribute": "the_vault:durability", "size": 2, "inputs": []}
                ]}
                """);
        // First mining_speed definition is ranged (2..6), second is fixed (8..8) -> must NOT advertise fixed craft
        JsonObject rangedFirst = json("""
                {"modifierGroup": {"SUFFIX": [
                  {"attribute": "the_vault:mining_speed", "tiers": [{"minLevel": 0, "value": {"min": 2.0, "max": 6.0}}]},
                  {"attribute": "the_vault:mining_speed", "tiers": [{"minLevel": 0, "value": {"min": 8.0, "max": 8.0}}]}
                ]}}
                """);
        PackConfig pc1 = new PackConfig();
        pc1.parseCrafts(recipes, rangedFirst, null, id -> id);
        assertFalse(pc1.numCrafts.containsKey(StatIds.MINING_SPEED));

        // passthrough.SUFFIX replaces direct SUFFIX completely (no merging)
        JsonObject overrideCatalogue = json("""
                {"slots": {"jewel": {
                  "SUFFIX": [
                    {"raw": {"attribute": "the_vault:mining_speed", "tiers": [{"minLevel": 0, "value": {"min": 5.0, "max": 5.0}}]}},
                    {"raw": {"attribute": "the_vault:durability", "tiers": [{"minLevel": 0, "value": {"min": 100, "max": 100}}]}}
                  ],
                  "passthrough": {
                    "SUFFIX": [
                      {"raw": {"attribute": "the_vault:mining_speed", "tiers": [{"minLevel": 0, "value": {"min": 11.0, "max": 11.0}}]}}
                    ]
                  }
                }}}
                """);
        PackConfig pc2 = new PackConfig();
        pc2.parseCrafts(recipes, overrideCatalogue, null, id -> id);
        assertEquals(11.0, pc2.numCrafts.get(StatIds.MINING_SPEED).value());
        assertFalse(pc2.numCrafts.containsKey(StatIds.DURABILITY));

        // Reverse order: passthrough BEFORE direct SUFFIX -> direct SUFFIX wins (matches expandSlot order)
        JsonObject reverseOrderCatalogue = json("""
                {"slots": {"jewel": {
                  "passthrough": {
                    "SUFFIX": [
                      {"raw": {"attribute": "the_vault:mining_speed", "tiers": [{"minLevel": 0, "value": {"min": 11.0, "max": 11.0}}]}}
                    ]
                  },
                  "SUFFIX": [
                    {"raw": {"attribute": "the_vault:mining_speed", "tiers": [{"minLevel": 0, "value": {"min": 5.0, "max": 5.0}}]}},
                    {"raw": {"attribute": "the_vault:durability", "tiers": [{"minLevel": 0, "value": {"min": 100, "max": 100}}]}}
                  ]
                }}}
                """);
        PackConfig pc3 = new PackConfig();
        pc3.parseCrafts(recipes, reverseOrderCatalogue, null, id -> id);
        assertEquals(5.0, pc3.numCrafts.get(StatIds.MINING_SPEED).value());
        assertEquals(100.0, pc3.numCrafts.get(StatIds.DURABILITY).value());

        // Tier index 0 is used directly even when minLevel > 0 (matches VH LeanJewels)
        JsonObject gatedTier0 = json("""
                {"modifierGroup": {"SUFFIX": [
                  {"attribute": "the_vault:mining_speed", "tiers": [
                    {"minLevel": 50, "value": {"min": 6.0, "max": 6.0}},
                    {"minLevel": 0, "value": {"min": 4.0, "max": 4.0}}
                  ]}
                ]}}
                """);
        PackConfig pc4 = new PackConfig();
        pc4.parseCrafts(recipes, gatedTier0, null, id -> id);
        assertEquals(6.0, pc4.numCrafts.get(StatIds.MINING_SPEED).value());

        // Affix lines or definitions with "steps" / "numbers" are skipped conservatively
        JsonObject stepsCatalogue = json("""
                {"slots": {"jewel": {
                  "SUFFIX": [
                    {"affix": "mining_steps"},
                    {"affix": "durability_nums", "numbers": [10, 20]}
                  ]
                }}}
                """);
        JsonObject stepsAffixes = json("""
                {"affixes": {
                  "mining_steps": {"attribute": "the_vault:mining_speed", "steps": [1, 2, 3], "value": {"min": 5.0, "max": 5.0}},
                  "durability_nums": {"attribute": "the_vault:durability", "value": {"min": 100, "max": 100}}
                }}
                """);
        PackConfig pc5 = new PackConfig();
        pc5.parseCrafts(recipes, stepsCatalogue, stepsAffixes, id -> id);
        assertTrue(pc5.numCrafts.isEmpty());
        assertFalse(pc5.problems.isEmpty());

        // Rejected steps/numbers entry still marks attribute seen so a later fixed entry cannot slip through
        JsonObject stepsThenFixedCatalogue = json("""
                {"slots": {"jewel": {
                  "SUFFIX": [
                    {"affix": "mining_steps"},
                    {"raw": {"attribute": "the_vault:mining_speed", "tiers": [{"minLevel": 0, "value": {"min": 8.0, "max": 8.0}}]}},
                    {"affix": "durability_nums", "numbers": [10, 20]},
                    {"raw": {"attribute": "the_vault:durability", "tiers": [{"minLevel": 0, "value": {"min": 250, "max": 250}}]}}
                  ]
                }}}
                """);
        PackConfig pc6 = new PackConfig();
        pc6.parseCrafts(recipes, stepsThenFixedCatalogue, stepsAffixes, id -> id);
        assertTrue(pc6.numCrafts.isEmpty());

        // Realistic direct-object passthrough.SUFFIX (no raw/affix wrapper) in both section orders
        JsonObject directThenPassthrough = json("""
                {"slots": {"jewel": {
                  "SUFFIX": [
                    {"raw": {"attribute": "the_vault:mining_speed", "tiers": [{"minLevel": 0, "value": {"min": 5.0, "max": 5.0}}]}}
                  ],
                  "passthrough": {
                    "SUFFIX": [
                      {"attribute": "the_vault:mining_speed", "tiers": [{"minLevel": 0, "value": {"min": 12.0, "max": 12.0}}]}
                    ]
                  }
                }}}
                """);
        PackConfig pc7 = new PackConfig();
        pc7.parseCrafts(recipes, directThenPassthrough, null, id -> id);
        assertEquals(12.0, pc7.numCrafts.get(StatIds.MINING_SPEED).value());

        JsonObject passthroughThenDirect = json("""
                {"slots": {"jewel": {
                  "passthrough": {
                    "SUFFIX": [
                      {"attribute": "the_vault:mining_speed", "tiers": [{"minLevel": 0, "value": {"min": 12.0, "max": 12.0}}]}
                    ]
                  },
                  "SUFFIX": [
                    {"raw": {"attribute": "the_vault:mining_speed", "tiers": [{"minLevel": 0, "value": {"min": 5.0, "max": 5.0}}]}}
                  ]
                }}}
                """);
        PackConfig pc8 = new PackConfig();
        pc8.parseCrafts(recipes, passthroughThenDirect, null, id -> id);
        assertEquals(5.0, pc8.numCrafts.get(StatIds.MINING_SPEED).value());

        // Realistic VH GearCatalogueConfig progression line (group + steps object with bands) suppresses later fixed craft
        JsonObject vhProgressionCatalogue = json("""
                {"slots": {"jewel": {
                  "SUFFIX": [
                    {
                      "affix": "mining_speed",
                      "group": "SUFFIX",
                      "steps": {
                        "key": "mining_speed",
                        "greaterBonus": 1.0,
                        "legendaryBonus": 2.0,
                        "bands": [{"minLevel": 0, "maxLevel": 100, "min": 2.0, "max": 8.0}]
                      }
                    },
                    {"raw": {"attribute": "the_vault:mining_speed", "tiers": [{"minLevel": 0, "value": {"min": 8.0, "max": 8.0}}]}}
                  ]
                }}}
                """);
        JsonObject vhAffixes = json("""
                {"affixes": {
                  "mining_speed": {"attribute": "the_vault:mining_speed", "value": {"min": 2.0, "max": 8.0}}
                }}
                """);
        PackConfig pc9 = new PackConfig();
        pc9.parseCrafts(recipes, vhProgressionCatalogue, vhAffixes, id -> id);
        assertFalse(pc9.numCrafts.containsKey(StatIds.MINING_SPEED));
        assertFalse(pc9.problems.isEmpty());

        // Valid VH GearCatalogueConfig progression shape: group on slot entry, steps under affix def, fromLevel bands
        JsonObject realProgressionCatalogue = json("""
                {"slots": {"jewel": {
                  "SUFFIX": [
                    {"affix": "mining_prog", "group": "SUFFIX"},
                    {"raw": {"attribute": "the_vault:mining_speed", "tiers": [{"minLevel": 0, "value": {"min": 8.0, "max": 8.0}}]}}
                  ]
                }}}
                """);
        JsonObject realProgressionAffixes = json("""
                {"affixes": {
                  "mining_prog": {
                    "attribute": "the_vault:mining_speed",
                    "steps": {
                      "key": "mining_speed",
                      "bands": [{"fromLevel": 0, "min": 2.0, "max": 8.0}]
                    }
                  }
                }}
                """);
        PackConfig pc10 = new PackConfig();
        pc10.parseCrafts(recipes, realProgressionCatalogue, realProgressionAffixes, id -> id);
        assertFalse(pc10.numCrafts.containsKey(StatIds.MINING_SPEED));
        assertFalse(pc10.problems.isEmpty());

        // steps/numbers on the outer wrapper of a raw line is rejected before unwrapping and locks the attribute
        JsonObject outerStepsRaw = json("""
                {"slots": {"jewel": {
                  "SUFFIX": [
                    {
                      "steps": {"bands": [{"fromLevel": 0, "min": 2.0, "max": 8.0}]},
                      "raw": {"attribute": "the_vault:mining_speed", "tiers": [{"minLevel": 0, "value": {"min": 8.0, "max": 8.0}}]}
                    },
                    {"raw": {"attribute": "the_vault:mining_speed", "tiers": [{"minLevel": 0, "value": {"min": 8.0, "max": 8.0}}]}}
                  ]
                }}}
                """);
        PackConfig pcOuter = new PackConfig();
        pcOuter.parseCrafts(recipes, outerStepsRaw, null, id -> id);
        assertFalse(pcOuter.numCrafts.containsKey(StatIds.MINING_SPEED));
        assertFalse(pcOuter.problems.isEmpty());

        // Top-level PREFIX-only legacy JSON without SUFFIX yields zero numeric crafts and records a problem
        JsonObject prefixOnlyFlat = json("""
                {"PREFIX": [
                  {"attribute": "the_vault:mining_speed", "tiers": [{"minLevel": 0, "value": {"min": 6.0, "max": 6.0}}]}
                ]}
                """);
        PackConfig pc11 = new PackConfig();
        pc11.parseCrafts(recipes, prefixOnlyFlat, null, id -> id);
        assertTrue(pc11.numCrafts.isEmpty());
        assertFalse(pc11.problems.isEmpty());

        // Inner raw.steps in slots.unique is rejected and recorded in problems
        JsonObject uniqueGear = json("""
                {"registry": {
                  "the_vault:u_steps": {"item": "the_vault:jewel", "name": "Steps Jewel",
                    "modifierIdentifiers": {"PREFIX": ["the_vault:steps_mod"]}}
                }}
                """);
        JsonObject uniqueSlots = json("""
                {"slots": {"unique": {
                  "PREFIX": [
                    {"raw": {"identifier": "the_vault:steps_mod", "attribute": "the_vault:mining_speed",
                      "steps": {"bands": [{"fromLevel": 0, "min": 2.0, "max": 8.0}]}}}
                  ]
                }}}
                """);
        PackConfig pcUniqueSteps = new PackConfig();
        pcUniqueSteps.parseUniques(uniqueGear, uniqueSlots, null, null);
        assertTrue(pcUniqueSteps.uniques.get(0).nums().isEmpty());
        assertTrue(pcUniqueSteps.problems.stream().anyMatch(p -> p.contains("steps/numbers")));

        // Inner raw.numbers in slots.unique is rejected and recorded in problems
        JsonObject uniqueNumSlots = json("""
                {"slots": {"unique": {
                  "PREFIX": [
                    {"raw": {"identifier": "the_vault:steps_mod", "attribute": "the_vault:mining_speed",
                      "numbers": [1, 2]}}
                  ]
                }}}
                """);
        PackConfig pcUniqueNums = new PackConfig();
        pcUniqueNums.parseUniques(uniqueGear, uniqueNumSlots, null, null);
        assertTrue(pcUniqueNums.uniques.get(0).nums().isEmpty());
        assertTrue(pcUniqueNums.problems.stream().anyMatch(p -> p.contains("steps/numbers")));

        // Inner raw.steps and raw.numbers in SUFFIX record problem, lock attr, and ignore subsequent valid line
        JsonObject innerRawSuffix = json("""
                {"slots": {"jewel": {
                  "SUFFIX": [
                    {"raw": {"attribute": "the_vault:mining_speed", "steps": {"bands": []},
                      "tiers": [{"minLevel": 0, "value": {"min": 8.0, "max": 8.0}}]}},
                    {"raw": {"attribute": "the_vault:mining_speed",
                      "tiers": [{"minLevel": 0, "value": {"min": 8.0, "max": 8.0}}]}},
                    {"raw": {"attribute": "the_vault:durability", "numbers": [10, 20],
                      "tiers": [{"minLevel": 0, "value": {"min": 100, "max": 100}}]}},
                    {"raw": {"attribute": "the_vault:durability",
                      "tiers": [{"minLevel": 0, "value": {"min": 100, "max": 100}}]}}
                  ]
                }}}
                """);
        PackConfig pcInnerSuffix = new PackConfig();
        pcInnerSuffix.parseCrafts(recipes, innerRawSuffix, null, id -> id);
        assertTrue(pcInnerSuffix.numCrafts.isEmpty());
        assertTrue(pcInnerSuffix.problems.stream().anyMatch(p -> p.contains("steps/numbers")));
    }
}
