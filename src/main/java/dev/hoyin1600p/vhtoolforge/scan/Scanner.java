package dev.hoyin1600p.vhtoolforge.scan;

import dev.hoyin1600p.vhtoolforge.VHToolForge;
import dev.hoyin1600p.vhtoolforge.data.Store;
import dev.hoyin1600p.vhtoolforge.model.Jewel;
import dev.hoyin1600p.vhtoolforge.model.Source;
import dev.hoyin1600p.vhtoolforge.model.SourceKeys;
import dev.hoyin1600p.vhtoolforge.util.ContainerPull;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AbstractFurnaceMenu;
import net.minecraft.world.inventory.BeaconMenu;
import net.minecraft.world.inventory.BrewingStandMenu;
import net.minecraft.world.inventory.CartographyTableMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.EnchantmentMenu;
import net.minecraft.world.inventory.GrindstoneMenu;
import net.minecraft.world.inventory.HorseInventoryMenu;
import net.minecraft.world.inventory.ItemCombinerMenu;
import net.minecraft.world.inventory.LecternMenu;
import net.minecraft.world.inventory.LoomMenu;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.inventory.StonecutterMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Works out what storage a screen shows, reads its jewels, and pulls jewels out of it. */
public final class Scanner {
    /** Returned by {@link #pullFromContainerSlot} when the slot existed but click dispatch failed. */
    public static final int CLICK_FAILED = -2;

    private static Boolean ae2Loaded;
    private static Boolean rsLoaded;
    private static String lastScanNotice;

    private static boolean hasAe2() {
        if (ae2Loaded == null) ae2Loaded = ModList.get().isLoaded("ae2");
        return ae2Loaded;
    }

    private static boolean hasRs() {
        if (rsLoaded == null) rsLoaded = ModList.get().isLoaded("refinedstorage");
        return rsLoaded;
    }

    // ---- MenuAccess delegates ----

    public static List<Slot> menuSlots(AbstractContainerMenu menu) {
        return MenuAccess.menuSlots(menu);
    }

    public static int menuSlotCount(AbstractContainerMenu menu) {
        return MenuAccess.menuSlotCount(menu);
    }

    public static Slot menuSlotAt(AbstractContainerMenu menu, int index) {
        return MenuAccess.menuSlotAt(menu, index);
    }

    public static boolean clickSlot(AbstractContainerScreen<?> acs, int slotIndex, int mouseButton, ClickType type) {
        return MenuAccess.clickSlot(acs, slotIndex, mouseButton, type);
    }

    public static boolean isStorageSlot(AbstractContainerMenu menu, Slot s) {
        return MenuAccess.isStorageSlot(menu, s);
    }

    public static int findEmptySlot(AbstractContainerScreen<?> acs, ItemStack stack,
                                    int minCapacity, int... excludeSlots) {
        return MenuAccess.findEmptySlot(acs, stack, minCapacity, excludeSlots);
    }

    // ---- SourceIdentifier delegates ----

    public static String buildSourceKey(Source.Kind kind, String dimension, String locationKey) {
        return SourceIdentifier.buildSourceKey(kind, dimension, locationKey);
    }

    public static String canonicalChestKey(String dimension, int x, int y, int z) {
        return SourceIdentifier.canonicalChestKey(dimension, x, y, z);
    }

    public static String otherChestHalfKey(String dimension, int x1, int y1, int z1, int x2, int y2, int z2) {
        return SourceIdentifier.otherChestHalfKey(dimension, x1, y1, z1, x2, y2, z2);
    }

    public static String enderChestKey() {
        return SourceIdentifier.enderChestKey();
    }

    public static String enderChestKey(String playerUuid) {
        return SourceIdentifier.enderChestKey(playerUuid);
    }

    public static String handheldKey(String dimension, String uuid) {
        return SourceIdentifier.handheldKey(dimension, uuid);
    }

    static String sophisticatedIdentityKey(boolean isBackpack, String dimension,
                                           Integer x, Integer y, Integer z, String contentsUuid) {
        return SourceIdentifier.sophisticatedIdentityKey(isBackpack, dimension, x, y, z, contentsUuid);
    }

    public static int compareCoords(int x1, int y1, int z1, int x2, int y2, int z2) {
        return SourceIdentifier.compareCoords(x1, y1, z1, x2, y2, z2);
    }

    static boolean isEnderChestIdentity(int rowCount, String titleText, String translatableKey,
                                        String vanillaName, boolean hasBlockOrContainer) {
        return SourceIdentifier.isEnderChestIdentity(
                rowCount, titleText, translatableKey, vanillaName, hasBlockOrContainer);
    }

    static boolean isPositionContainerKey(String key) {
        return SourceKeys.isPositionContainerKey(key);
    }

    public static void noteBlockClick(BlockPos pos) {
        SourceIdentifier.noteBlockClick(pos);
    }

    public static void clearLastClick() {
        SourceIdentifier.clearLastClick();
    }

    /** The storage this screen belongs to (not yet saved). */
    public static Source sourceFor(Screen screen) {
        return SourceIdentifier.sourceFor(screen, kindOf(screen));
    }

    /** Returns and clears any optional notice produced by the last {@link #scan(Screen)} call. */
    public static String consumeScanNotice() {
        String n = lastScanNotice;
        lastScanNotice = null;
        return n;
    }

    /** The kind of storage this screen shows, or null if it is not a scannable storage. */
    public static Source.Kind kindOf(Screen screen) {
        if (hasAe2() && Ae2Bridge.is(screen)) return Source.Kind.AE2;
        if (hasRs() && RsBridge.is(screen)) return Source.Kind.RS;
        if (screen instanceof AbstractContainerScreen<?> acs
                && !(screen instanceof InventoryScreen)
                && !(screen instanceof CreativeModeInventoryScreen)
                && !isWorkstationMenu(acs.getMenu())
                && hasStorageSlots(acs)) {
            return Source.Kind.CONTAINER;
        }
        return null;
    }

    private static boolean isWorkstationMenu(AbstractContainerMenu menu) {
        return menu instanceof ItemCombinerMenu
                || menu instanceof AbstractFurnaceMenu
                || menu instanceof CraftingMenu
                || menu instanceof EnchantmentMenu
                || menu instanceof GrindstoneMenu
                || menu instanceof StonecutterMenu
                || menu instanceof LoomMenu
                || menu instanceof CartographyTableMenu
                || menu instanceof BrewingStandMenu
                || menu instanceof MerchantMenu
                || menu instanceof BeaconMenu
                || menu instanceof LecternMenu
                || menu instanceof HorseInventoryMenu;
    }

    private static boolean hasStorageSlots(AbstractContainerScreen<?> acs) {
        AbstractContainerMenu menu = acs.getMenu();
        for (Slot s : MenuAccess.menuSlots(menu)) {
            if (MenuAccess.isStorageSlot(menu, s)) return true;
        }
        return false;
    }

    /** Reads every identified jewel the screen shows and saves them as this storage's contents. */
    public static int scan(Screen screen) {
        lastScanNotice = null;
        Source src = sourceFor(screen);
        if (src == null) return -1;
        List<Jewel> found = readJewels(src, collectStacks(screen, src));
        src.scannedAt = System.currentTimeMillis();

        Store store = Store.get();
        List<String> aliases = SourceIdentifier.aliasesFor(screen, src, store);
        boolean forceDisabled = applyDuplicatePolicy(src, found, store);
        store.replaceSourceKeys(src, found, aliases, forceDisabled);
        return found.size();
    }

    private static List<ItemStack> collectStacks(Screen screen, Source src) {
        return switch (src.kind) {
            case AE2 -> Ae2Bridge.jewels(screen);
            case RS -> RsBridge.jewels(screen);
            case CONTAINER -> containerJewels((AbstractContainerScreen<?>) screen);
        };
    }

    private static List<Jewel> readJewels(Source src, List<ItemStack> stacks) {
        List<Jewel> found = new ArrayList<>();
        Map<String, Integer> seen = new HashMap<>();
        for (ItemStack st : stacks) {
            Jewel j = JewelReader.read(st, src.key, seen);
            if (j != null) found.add(j);
        }
        return found;
    }

    private static boolean applyDuplicatePolicy(Source src, List<Jewel> found, Store store) {
        List<String> duplicateNetworks = findMatchingNetworkKeys(src, found, store);
        boolean duplicateDetected = !duplicateNetworks.isEmpty();
        List<Source> matchedEnabled = new ArrayList<>(duplicateNetworks.size());
        for (String key : duplicateNetworks) {
            Source m = store.source(key);
            if (m != null) matchedEnabled.add(m);
        }
        Source old = store.source(src.key);
        boolean forceDisabled = shouldForceDisableDuplicate(duplicateDetected, old, matchedEnabled);
        boolean counted = isDuplicateCounted(forceDisabled, old, src.key);
        src.allowDuplicateNetwork = duplicateDetected && counted;
        if (duplicateDetected) {
            lastScanNotice = I18n.get(counted
                    ? "message.vhtoolforge.scan_duplicate_network_kept"
                    : "message.vhtoolforge.scan_duplicate_network");
            VHToolForge.LOG.info("{} ({})", lastScanNotice, duplicateNetworks);
        } else if (src.key.endsWith(SourceKeys.HANDHELD_SUFFIX)) {
            lastScanNotice = I18n.get("message.vhtoolforge.scan_ambiguous_handheld");
            VHToolForge.LOG.warn("Scan notice for {}: {}", src.key, lastScanNotice);
        }
        return forceDisabled;
    }

    public static List<String> findMatchingNetworkKeys(Source src, List<Jewel> found, Store store) {
        if (store == null) return List.of();
        return findMatchingNetworkKeys(src, found, store.sources, store.jewels);
    }

    static List<String> findMatchingNetworkKeys(Source src, List<Jewel> found,
                                                List<Source> sources, List<Jewel> jewels) {
        List<String> matches = new ArrayList<>();
        if (src == null || found == null || found.isEmpty() || sources == null || jewels == null) return matches;
        if (src.kind != Source.Kind.AE2 && src.kind != Source.Kind.RS) return matches;
        Map<String, Integer> foundSig = multisetSignature(found);
        if (foundSig.isEmpty()) return matches;
        for (Source existing : sources) {
            if (existing == null || !existing.enabled || existing.needsRescan
                    || existing.kind != src.kind || src.key.equals(existing.key)) {
                continue;
            }
            List<Jewel> otherJewels = new ArrayList<>();
            for (Jewel j : jewels) {
                if (j != null && existing.key.equals(j.sourceKey)) otherJewels.add(j);
            }
            if (!otherJewels.isEmpty() && foundSig.equals(multisetSignature(otherJewels))) {
                matches.add(existing.key);
            }
        }
        return matches;
    }

    public static boolean shouldForceDisableDuplicate(boolean duplicateDetected, Source old,
                                                      Collection<Source> matchedEnabled) {
        if (!duplicateDetected) return false;
        if (old == null || old.needsRescan) return true;
        boolean accepted = old.allowDuplicateNetwork
                || (matchedEnabled != null && !matchedEnabled.isEmpty()
                && matchedEnabled.stream().allMatch(s -> s != null && s.allowDuplicateNetwork));
        return !accepted;
    }

    static boolean isDuplicateCounted(boolean forceDisabled, Source old, String srcKey) {
        if (forceDisabled) return false;
        if (old == null || old.enabled) return true;
        return old.needsRescan && SourceKeys.isLegacyAmbiguousKey(srcKey);
    }

    private static Map<String, Integer> multisetSignature(List<Jewel> list) {
        Map<String, Integer> sig = new HashMap<>();
        for (Jewel j : list) {
            String key = j.snbt != null ? j.snbt : JewelReader.fingerprint(j);
            if (key != null) sig.merge(key, 1, Integer::sum);
        }
        return sig;
    }

    private static List<ItemStack> containerJewels(AbstractContainerScreen<?> acs) {
        List<ItemStack> out = new ArrayList<>();
        AbstractContainerMenu menu = acs.getMenu();
        for (Slot s : MenuAccess.menuSlots(menu)) {
            if (!MenuAccess.isStorageSlot(menu, s)) continue;
            ItemStack st = s.getItem();
            if (!JewelReader.isJewel(st)) continue;
            int n = Math.min(Math.max(1, st.getCount()), JewelReader.MAX_COPIES_PER_ENTRY);
            for (int i = 0; i < n; i++) {
                ItemStack one = st.copy();
                one.setCount(1);
                out.add(one);
            }
        }
        return out;
    }

    public static boolean pull(Screen screen, Jewel j) {
        Source.Kind kind = kindOf(screen);
        if (kind == null) return false;
        return switch (kind) {
            case AE2 -> Ae2Bridge.pull(screen, j);
            case RS -> RsBridge.pull(screen, j);
            case CONTAINER -> pullFromContainerSlot((AbstractContainerScreen<?>) screen, j) >= 0;
        };
    }

    public static String pullNetworkKey(Screen screen, Jewel j) {
        Source.Kind kind = kindOf(screen);
        if (kind == Source.Kind.AE2) return Ae2Bridge.pullKey(screen, j);
        if (kind == Source.Kind.RS) return RsBridge.pullKey(screen, j);
        return null;
    }

    public static boolean putBack(Screen screen) {
        Source.Kind kind = kindOf(screen);
        if (kind == Source.Kind.AE2) {
            Ae2Bridge.putBack(screen);
            return true;
        }
        if (kind == Source.Kind.RS) {
            RsBridge.putBack();
            return true;
        }
        return false;
    }

    public static int pullFromContainerSlot(AbstractContainerScreen<?> acs, Jewel j) {
        ContainerPull res = pullFromContainerResult(acs, j);
        return res == null ? -1 : res.slot();
    }

    public static ContainerPull pullFromContainerResult(AbstractContainerScreen<?> acs, Jewel j) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.gameMode == null || mc.player == null) return null;
        AbstractContainerMenu menu = acs.getMenu();
        String want = JewelReader.fingerprint(j);
        CompoundTag targetTag = JewelReader.parseTag(j);
        Slot pick = JewelMatch.pick(MenuAccess.menuSlots(menu),
                s -> MenuAccess.isStorageSlot(menu, s) && s.mayPickup(mc.player)
                        && JewelReader.matches(s.getItem(), targetTag, j.snbt),
                s -> MenuAccess.isStorageSlot(menu, s) && s.mayPickup(mc.player)
                        && JewelReader.isJewel(s.getItem())
                        && want != null && want.equals(JewelReader.fingerprint(s.getItem())));
        if (pick == null) return null;
        ItemStack st = pick.getItem();
        String exactKey = JewelReader.isJewel(st) && st.getTag() != null ? st.getTag().toString() : "";
        return MenuAccess.clickSlot(acs, pick.index, 0, ClickType.PICKUP)
                ? new ContainerPull(pick.index, exactKey)
                : new ContainerPull(CLICK_FAILED, null);
    }

    private Scanner() {}
}
