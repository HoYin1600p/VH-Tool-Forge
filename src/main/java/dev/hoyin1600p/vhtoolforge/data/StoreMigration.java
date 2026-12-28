package dev.hoyin1600p.vhtoolforge.data;

import dev.hoyin1600p.vhtoolforge.VHToolForge;
import dev.hoyin1600p.vhtoolforge.model.Jewel;
import dev.hoyin1600p.vhtoolforge.model.Settings;
import dev.hoyin1600p.vhtoolforge.model.Source;
import dev.hoyin1600p.vhtoolforge.model.SourceKeys;
import dev.hoyin1600p.vhtoolforge.stat.StatIds;
import net.minecraft.world.level.block.Blocks;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/** Schema validation, sanitization, legacy Ender Chest detection, and v1/v2->v3 store migrations. */
final class StoreMigration {
    private static final Set<String> LEGACY_ENDER_NAMES = loadLegacyEnderNames();

    private StoreMigration() {}

    static void ensureCollections(Store s) {
        if (s.settings == null) s.settings = new Settings();
        if (s.sources == null) s.sources = new ArrayList<>();
        if (s.jewels == null) s.jewels = new ArrayList<>();
        if (s.collected == null) s.collected = new LinkedHashSet<>();
        if (s.uncertainCollected == null) s.uncertainCollected = new LinkedHashSet<>();
    }

    static void validateAndSanitize(Store s) {
        ensureCollections(s);
        sanitizeSettings(s);
        s.sources.removeIf(src -> src == null || src.key == null || src.kind == null);
        for (Source src : s.sources) {
            if (src.label == null || src.label.isBlank()) {
                src.label = switch (src.kind) {
                    case AE2 -> "ME Network";
                    case RS -> "RS Grid";
                    case CONTAINER -> "Container";
                };
            }
        }
        Set<String> invalidSources = new LinkedHashSet<>();
        s.jewels.removeIf(j -> {
            boolean bad = isInvalidJewel(j, invalidSources, false);
            if (bad && j != null && !isBlank(j.sourceKey)) invalidSources.add(j.sourceKey);
            return bad;
        });
        sanitizePlan(s, invalidSources);
        for (Source src : s.sources) {
            if (invalidSources.contains(src.key) || (!src.legacyEnderChecked && isLegacyServerEnderChest(s, src))) {
                src.needsRescan = true;
            }
        }
        s.collected.removeIf(Objects::isNull);
        s.uncertainCollected.removeIf(Objects::isNull);
    }

    private static void sanitizeSettings(Store s) {
        if (s.settings.targets == null) s.settings.targets = new LinkedHashMap<>();
        else s.settings.targets.values().removeIf(t -> t == null || (t.value != null && !Double.isFinite(t.value)));
        if (s.settings.flags == null) s.settings.flags = new LinkedHashSet<>();
        else sanitizeSettingFlags(s.settings.flags);
        if (s.settings.uniques == null) s.settings.uniques = new LinkedHashMap<>();
        else s.settings.uniques.values().removeIf(Objects::isNull);
    }

    private static void sanitizeSettingFlags(Set<String> flags) {
        flags.removeIf(Objects::isNull);
        boolean hadChestAffinity = flags.removeAll(StatIds.CHEST_AFFINITIES);
        flags.remove(StatIds.COIN_AFFINITY);
        if (hadChestAffinity) {
            flags.add(StatIds.LOOTER_AFFINITY);
        }
    }

    private static void sanitizePlan(Store s, Set<String> invalidSources) {
        if (s.plan == null) return;
        boolean badPlan = false;
        for (Jewel pj : s.plan) {
            if (isInvalidJewel(pj, invalidSources, true)) {
                if (pj != null && !isBlank(pj.sourceKey)) invalidSources.add(pj.sourceKey);
                badPlan = true;
            }
        }
        if (badPlan) {
            s.plan = null;
            s.planOwnerUuid = null;
            s.collected.clear();
            s.uncertainCollected.clear();
        }
    }

    static boolean isInvalidJewel(Jewel j, Set<String> invalidSources, boolean strictNums) {
        if (j == null) return true;
        boolean removedNonFinite = false;
        if (j.nums == null) {
            j.nums = new LinkedHashMap<>();
        } else {
            removedNonFinite = j.nums.values().removeIf(v -> v == null || !Double.isFinite(v));
            if (removedNonFinite && !isBlank(j.sourceKey)) invalidSources.add(j.sourceKey);
        }
        if (j.flags == null) j.flags = new LinkedHashSet<>();
        else j.flags.removeIf(Objects::isNull);
        if (j.extras == null) j.extras = new LinkedHashSet<>();
        else j.extras.removeIf(Objects::isNull);
        if (j.kind == null) j.kind = Jewel.Kind.STORED;
        if (strictNums && removedNonFinite) return true;
        if (j.kind == Jewel.Kind.STORED) {
            return isBlank(j.id) || isBlank(j.sourceKey) || isBlank(j.snbt);
        }
        return false;
    }

    static boolean migrate(Store s, Predicate<Jewel> reparsed) {
        if (s == null || s.schemaVersion >= Store.CURRENT_SCHEMA) return false;
        ensureCollections(s);
        if (s.schemaVersion < 2) {
            migrateV1ToV2(s, reparsed);
        }
        if (s.schemaVersion < 3) {
            markLegacySourcesForV3(s);
        }
        s.needsRescan = s.hasSourcesNeedingRescan();
        s.schemaVersion = Store.CURRENT_SCHEMA;
        return true;
    }

    private static void migrateV1ToV2(Store s, Predicate<Jewel> reparsed) {
        if (s.settings.extraCapacityAmount == 100) {
            s.settings.extraCapacityAmount = 10;
            s.settings.extraCapacity = false;
        }
        s.plan = null;
        s.planOwnerUuid = null;
        s.collected.clear();
        s.uncertainCollected.clear();
        Set<String> failedSources = reparseJewelsForV2(s, reparsed);
        for (Source src : s.sources) {
            if (src == null) continue;
            if (reparsed == null || failedSources.contains(src.key)) {
                src.needsRescan = true;
            }
        }
    }

    private static Set<String> reparseJewelsForV2(Store s, Predicate<Jewel> reparsed) {
        Set<String> failedSources = new LinkedHashSet<>();
        if (reparsed == null || s.jewels.isEmpty()) return failedSources;
        for (Jewel j : s.jewels) {
            if (j == null) continue;
            boolean ok;
            try {
                ok = reparsed.test(j);
            } catch (Exception e) {
                ok = false;
            }
            if (!ok && j.sourceKey != null) {
                failedSources.add(j.sourceKey);
            }
        }
        return failedSources;
    }

    private static void markLegacySourcesForV3(Store s) {
        for (Source src : s.sources) {
            if (src == null) continue;
            if (SourceKeys.isLegacyAmbiguousKey(src.key)) {
                src.enabled = false;
                src.needsRescan = true;
            } else if (!src.legacyEnderChecked && isLegacyServerEnderChest(s, src)) {
                src.needsRescan = true;
            }
        }
    }

    private static Set<String> loadLegacyEnderNames() {
        Set<String> names = new LinkedHashSet<>();
        names.add("ender chest");
        try (InputStream in = Store.class.getResourceAsStream("/assets/vhtoolforge/ender_chest_names.txt")) {
            if (in != null) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        String trimmed = line.trim().toLowerCase(Locale.ROOT);
                        if (!trimmed.isEmpty()) names.add(trimmed);
                    }
                }
            } else {
                VHToolForge.LOG.warn("Missing /assets/vhtoolforge/ender_chest_names.txt; falling back to English name");
            }
        } catch (IOException e) {
            VHToolForge.LOG.warn("Could not read ender_chest_names.txt; falling back to English name", e);
        }
        return Set.copyOf(names);
    }

    static boolean isLegacyEnderChestLabel(String label) {
        if (label == null || label.isBlank()) return false;
        String lower = label.toLowerCase(Locale.ROOT);
        if (LEGACY_ENDER_NAMES.contains(lower)) return true;
        String localized = localizedEnderChestName();
        return localized != null && localized.equalsIgnoreCase(label);
    }

    static boolean isLegacyServerEnderChest(Store s, Source src) {
        String wk = s.getWorldKey() != null ? s.getWorldKey() : s.worldId;
        if (wk == null || !wk.startsWith(SourceKeys.SERVER_PREFIX)) return false;
        if (src.key == null || src.key.contains(SourceKeys.ENDER_CHEST_TAG)) return false;
        if (SourceKeys.isLegacyAmbiguousKey(src.key)) return false;
        if (!SourceKeys.isPositionContainerKey(src.key)) return false;
        return isLegacyEnderChestLabel(src.label);
    }

    private static String localizedEnderChestName() {
        try {
            return Blocks.ENDER_CHEST.getName().getString();
        } catch (RuntimeException | LinkageError ignored) {
            // Minecraft block registry may be absent in headless JUnit tests.
            return null;
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
