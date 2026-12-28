package dev.hoyin1600p.vhtoolforge.scan;

import dev.hoyin1600p.vhtoolforge.VHToolForge;
import dev.hoyin1600p.vhtoolforge.collect.Backpacks;
import dev.hoyin1600p.vhtoolforge.data.Store;
import dev.hoyin1600p.vhtoolforge.model.Jewel;
import dev.hoyin1600p.vhtoolforge.model.Source;
import dev.hoyin1600p.vhtoolforge.util.Slots;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AbstractFurnaceMenu;
import net.minecraft.world.inventory.BeaconMenu;
import net.minecraft.world.inventory.BrewingStandMenu;
import net.minecraft.world.inventory.CartographyTableMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.EnchantmentMenu;
import net.minecraft.world.inventory.GrindstoneMenu;
import net.minecraft.world.inventory.HorseInventoryMenu;
import net.minecraft.world.inventory.ItemCombinerMenu;
import net.minecraft.world.inventory.LecternMenu;
import net.minecraft.world.inventory.LoomMenu;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.inventory.PlayerEnderChestContainer;
import net.minecraft.world.inventory.ResultSlot;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.inventory.StonecutterMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.EnderChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraftforge.fml.ModList;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.WeakHashMap;

/** Works out what storage a screen shows, reads its jewels, and pulls jewels out of it. */
public final class Scanner {
    private static Boolean ae2Loaded;
    private static Boolean rsLoaded;

    private static boolean hasAe2() {
        if (ae2Loaded == null) ae2Loaded = ModList.get().isLoaded("ae2");
        return ae2Loaded;
    }

    private static boolean hasRs() {
        if (rsLoaded == null) rsLoaded = ModList.get().isLoaded("refinedstorage");
        return rsLoaded;
    }

    /** How long after a block right-click an opening screen is still tied to that block. */
    private static final long CLICK_BINDING_MS = 4000;

    /** Block the player last right-clicked, so a screen that opens right after can be tied to it. */
    private static BlockPos lastClicked;
    private static long lastClickedAt;

    /** Screens are tied to the block clicked just before they opened; remembered for the screen's life. */
    private static final Map<Screen, Source> BOUND = new WeakHashMap<>();
    /** Legacy/alias keys (e.g. double chest other half, 1.0.0 placed backpack / Ender Chest) retired on scan. */
    private static final Map<Screen, List<String>> LEGACY_ALIASES = new WeakHashMap<>();
    /** Optional notice from the most recent {@link #scan(Screen)} call (e.g. duplicate network or ambiguous handheld). */
    private static String lastScanNotice;

    // Optional reflective adapter for Sophisticated Core (no compile-time dependency).
    private static final Class<?> SC_MENU_CLASS = resolveClass("net.p3pp3rf1y.sophisticatedcore.common.gui.StorageContainerMenuBase");
    private static final Field SC_REAL_SLOTS = resolveField(SC_MENU_CLASS, "realInventorySlots");
    private static final Method SC_STORAGE_SLOT_COUNT = resolveMethod(SC_MENU_CLASS, "getNumberOfStorageInventorySlots");
    private static final Method SC_SLOT_UPGRADE_CONTAINER = resolveMethod(SC_MENU_CLASS, "getSlotUpgradeContainer", Slot.class);
    private static final Method SC_GET_BLOCK_POS = resolveMethod(SC_MENU_CLASS, "getBlockPosition");
    private static final Method SC_IS_FIRST_LEVEL = resolveMethod(SC_MENU_CLASS, "isFirstLevelStorage");
    private static final Method SC_GET_STORAGE_WRAPPER = resolveMethod(SC_MENU_CLASS, "getStorageWrapper");
    private static final Class<?> SC_STORAGE_WRAPPER_CLASS = resolveClass("net.p3pp3rf1y.sophisticatedcore.api.IStorageWrapper");
    private static final Method SC_GET_CONTENTS_UUID = resolveMethod(SC_STORAGE_WRAPPER_CLASS, "getContentsUuid");
    private static final Class<?> SC_SCREEN_CLASS = resolveClass("net.p3pp3rf1y.sophisticatedcore.client.gui.StorageScreenBase");
    private static final Method SC_HANDLE_CLICK = resolveDeclaredMethod(SC_SCREEN_CLASS, "handleInventoryMouseClick", int.class, int.class, ClickType.class);

    private static Class<?> resolveClass(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static Field resolveField(Class<?> cls, String name) {
        if (cls == null) return null;
        try {
            Field f = cls.getField(name);
            f.setAccessible(true);
            return f;
        } catch (NoSuchFieldException | SecurityException | LinkageError e) {
            return null;
        }
    }

    private static Method resolveMethod(Class<?> cls, String name, Class<?>... params) {
        if (cls == null) return null;
        try {
            Method m = cls.getMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException | SecurityException | LinkageError e) {
            return null;
        }
    }

    private static Method resolveDeclaredMethod(Class<?> cls, String name, Class<?>... params) {
        if (cls == null) return null;
        try {
            Method m = cls.getDeclaredMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException | SecurityException | LinkageError e) {
            return null;
        }
    }

    private static boolean isSophisticatedMenu(AbstractContainerMenu menu) {
        return SC_MENU_CLASS != null && SC_MENU_CLASS.isInstance(menu);
    }

    /**
     * Real inventory slots for a menu. For Sophisticated Core menus this returns {@code realInventorySlots}
     * (excluding separate upgrade slots); for all other menus this returns {@code menu.slots}.
     */
    @SuppressWarnings("unchecked")
    public static List<Slot> menuSlots(AbstractContainerMenu menu) {
        if (menu == null) return List.of();
        if (isSophisticatedMenu(menu) && SC_REAL_SLOTS != null) {
            try {
                Object val = SC_REAL_SLOTS.get(menu);
                if (val instanceof List<?> list) return (List<Slot>) list;
            } catch (IllegalAccessException | RuntimeException ignored) {
            }
        }
        return menu.slots;
    }

    /** Number of real inventory slots in {@code menu} (excludes Sophisticated upgrade slots). */
    public static int menuSlotCount(AbstractContainerMenu menu) {
        return menuSlots(menu).size();
    }

    /** Returns the real slot at {@code index}, or null if out of bounds. */
    public static Slot menuSlotAt(AbstractContainerMenu menu, int index) {
        List<Slot> slots = menuSlots(menu);
        return index >= 0 && index < slots.size() ? slots.get(index) : null;
    }

    /**
     * Dispatches a container click. Routes Sophisticated Core screens through
     * {@code StorageScreenBase#handleInventoryMouseClick(int, int, ClickType)} so remote
     * change diffs are built against {@code realInventorySlots} rather than compacted {@code menu.slots}.
     * Returns false if dispatch failed (never replays via vanilla on {@link InvocationTargetException}
     * or when a Sophisticated menu's {@code realInventorySlots} size differs from {@code menu.slots}).
     */
    public static boolean clickSlot(AbstractContainerScreen<?> acs, int slotIndex, int mouseButton, ClickType type) {
        if (acs == null) return false;
        AbstractContainerMenu menu = acs.getMenu();
        boolean isScScreen = SC_SCREEN_CLASS != null && SC_SCREEN_CLASS.isInstance(acs);
        if (isScScreen) {
            if (SC_HANDLE_CLICK != null) {
                try {
                    SC_HANDLE_CLICK.invoke(acs, slotIndex, mouseButton, type);
                    return true;
                } catch (InvocationTargetException e) {
                    VHToolForge.LOG.warn("Sophisticated native click failed at slot {}; not replaying via vanilla", slotIndex, e.getCause());
                    return false;
                } catch (IllegalAccessException | IllegalArgumentException | LinkageError e) {
                    VHToolForge.LOG.debug("Sophisticated native click inaccessible", e);
                }
            }
            if (menuSlots(menu).size() != menu.slots.size()) {
                return false;
            }
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.gameMode == null || mc.player == null) return false;
        mc.gameMode.handleInventoryMouseClick(menu.containerId, slotIndex, mouseButton, type, mc.player);
        return true;
    }

    public static boolean isStorageSlot(AbstractContainerMenu menu, Slot s) {
        if (Slots.isPlayerInventory(s) || s instanceof ResultSlot) return false;
        if (isSophisticatedMenu(menu)) {
            if (SC_STORAGE_SLOT_COUNT != null) {
                try {
                    Object res = SC_STORAGE_SLOT_COUNT.invoke(menu);
                    if (res instanceof Integer count && s.index >= count) return false;
                } catch (Exception | LinkageError ignored) {
                }
            }
            if (SC_SLOT_UPGRADE_CONTAINER != null) {
                try {
                    Object res = SC_SLOT_UPGRADE_CONTAINER.invoke(menu, s);
                    if (res instanceof Optional<?> opt && opt.isPresent()) return false;
                } catch (Exception | LinkageError ignored) {
                }
            }
        }
        return true;
    }

    private static BlockPos sophisticatedBlockPos(AbstractContainerMenu menu) {
        if (!isSophisticatedMenu(menu) || SC_GET_BLOCK_POS == null) return null;
        try {
            Object res = SC_GET_BLOCK_POS.invoke(menu);
            if (res instanceof Optional<?> opt && opt.isPresent() && opt.get() instanceof BlockPos pos) {
                return pos;
            }
        } catch (Exception | LinkageError ignored) {
        }
        return null;
    }

    private static boolean sophisticatedIsFirstLevel(AbstractContainerMenu menu) {
        if (!isSophisticatedMenu(menu) || SC_IS_FIRST_LEVEL == null) return false;
        try {
            Object res = SC_IS_FIRST_LEVEL.invoke(menu);
            return Boolean.TRUE.equals(res);
        } catch (Exception | LinkageError ignored) {
            return false;
        }
    }

    private static void addLegacyAlias(Screen screen, String key) {
        if (screen == null || key == null || key.isBlank()) return;
        LEGACY_ALIASES.computeIfAbsent(screen, k -> new ArrayList<>()).add(key);
    }

    private static String sophisticatedContentsUuid(AbstractContainerMenu menu) {
        if (!isSophisticatedMenu(menu) || SC_GET_STORAGE_WRAPPER == null || SC_GET_CONTENTS_UUID == null) return null;
        try {
            Object wrapper = SC_GET_STORAGE_WRAPPER.invoke(menu);
            if (wrapper == null) return null;
            Object res = SC_GET_CONTENTS_UUID.invoke(wrapper);
            if (res instanceof Optional<?> opt && opt.isPresent() && opt.get() instanceof UUID uuid) {
                return uuid.toString();
            }
        } catch (Exception | LinkageError ignored) {
        }
        return null;
    }

    // ---- Pure-Java source key helpers (unit-testable) ----

    public static String buildSourceKey(Source.Kind kind, String dimension, String locationKey) {
        return kind + "@" + dimension + "@" + locationKey;
    }

    public static String canonicalChestKey(String dimension, int x, int y, int z) {
        return buildSourceKey(Source.Kind.CONTAINER, dimension, x + "," + y + "," + z);
    }

    public static String otherChestHalfKey(String dimension, int x1, int y1, int z1, int x2, int y2, int z2) {
        if (compareCoords(x1, y1, z1, x2, y2, z2) <= 0) {
            return canonicalChestKey(dimension, x2, y2, z2);
        }
        return canonicalChestKey(dimension, x1, y1, z1);
    }

    /** Player-scoped, position- and dimension-independent key for vanilla Ender Chests. */
    public static String enderChestKey() {
        return buildSourceKey(Source.Kind.CONTAINER, "global", "ender_chest");
    }

    /** Per-player Ender Chest key so multiple accounts never collide; falls back to legacy key if UUID is absent. */
    public static String enderChestKey(String playerUuid) {
        if (playerUuid != null && !playerUuid.isBlank()) {
            return buildSourceKey(Source.Kind.CONTAINER, "global", "ender_chest:" + playerUuid);
        }
        return enderChestKey();
    }

    /** Handheld backpack key drops dimension once UUID is known so cross-dimension access stays one source. */
    public static String handheldKey(String dimension, String uuid) {
        if (uuid != null && !uuid.isBlank()) {
            return buildSourceKey(Source.Kind.CONTAINER, "global", "handheld:" + uuid);
        }
        return buildSourceKey(Source.Kind.CONTAINER, dimension, "handheld");
    }

    /**
     * Resolves a Sophisticated menu's identity key. Prefers {@code contentsUuid} over block coordinates
     * ONLY for Sophisticated Backpacks (so nested backpacks stay distinct); non-backpack Sophisticated
     * Storage chests/barrels use block coordinates when available.
     */
    static String sophisticatedIdentityKey(boolean isBackpack, String dimension, Integer x, Integer y, Integer z, String contentsUuid) {
        if (isBackpack && contentsUuid != null && !contentsUuid.isBlank()) {
            return handheldKey(dimension, contentsUuid);
        }
        if (x != null && y != null && z != null) {
            return canonicalChestKey(dimension, x, y, z);
        }
        return handheldKey(dimension, contentsUuid);
    }

    public static int compareCoords(int x1, int y1, int z1, int x2, int y2, int z2) {
        int cmp = Integer.compare(x1, x2);
        if (cmp != 0) return cmp;
        cmp = Integer.compare(y1, y2);
        if (cmp != 0) return cmp;
        return Integer.compare(z1, z2);
    }

    /** Returns and clears any optional notice produced by the last {@link #scan(Screen)} call. */
    public static String consumeScanNotice() {
        String n = lastScanNotice;
        lastScanNotice = null;
        return n;
    }

    /** Remembers the block the player just right-clicked. */
    public static void noteBlockClick(BlockPos pos) {
        lastClicked = pos.immutable();
        lastClickedAt = System.currentTimeMillis();
    }

    /** Clears remembered block-click context (e.g. on logout/world switch). */
    public static void clearLastClick() {
        lastClicked = null;
        lastClickedAt = 0;
    }

    /** Pure-Java corroboration check for vanilla Ender Chest menus. */
    static boolean isEnderChestIdentity(int rowCount, String titleText, String translatableKey,
                                        String vanillaName, boolean hasBlockOrContainer) {
        if (rowCount != 3) return false;
        // TranslatableComponent("container.enderchest") identifies a vanilla Ender Chest regardless of click-binding timeout.
        if ("container.enderchest".equals(translatableKey)) return true;
        return hasBlockOrContainer && vanillaName != null && vanillaName.equals(titleText);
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
        for (Slot s : menuSlots(menu)) {
            if (isStorageSlot(menu, s)) return true;
        }
        return false;
    }

    /** The storage this screen belongs to (not yet saved). */
    public static Source sourceFor(Screen screen) {
        Source cached = BOUND.get(screen);
        if (cached != null) return cached;
        Source s = identify(screen);
        if (s != null) {
            BOUND.put(screen, s);
            lastClicked = null;
        }
        return s;
    }

    private static Source identify(Screen screen) {
        Source.Kind kind = kindOf(screen);
        if (kind == null) return null;
        Minecraft mc = Minecraft.getInstance();
        Source s = new Source();
        s.kind = kind;
        s.dimension = mc.level == null ? "unknown" : mc.level.dimension().location().toString();

        AbstractContainerMenu menu = screen instanceof AbstractContainerScreen<?> acs ? acs.getMenu() : null;
        boolean sbScreen = isSophisticatedBackpackScreen(screen);
        boolean scMenu = menu != null && isSophisticatedMenu(menu);
        boolean clickFresh = lastClicked != null && System.currentTimeMillis() - lastClickedAt < CLICK_BINDING_MS;

        // Bound AE2/RS wireless terminals carry a stable binding key checked BEFORE the recent block-click heuristic.
        if (kind == Source.Kind.AE2 || kind == Source.Kind.RS) {
            String binding = kind == Source.Kind.AE2 ? Ae2Bridge.wirelessBindingKey(screen) : RsBridge.wirelessBindingKey(screen);
            if (binding != null) {
                s.label = screen.getTitle().getString();
                if (s.label == null || s.label.isBlank()) s.label = s.kindName();
                s.key = buildSourceKey(kind, "global", binding);
                return s;
            }
        }

        // Vanilla Ender Chest: single per-player source across all positions and dimensions.
        BlockPos freshPos = clickFresh ? lastClicked : null;
        if (kind == Source.Kind.CONTAINER && !scMenu && !sbScreen
                && isEnderChest(screen, menu, mc.level, freshPos)) {
            if (freshPos != null && mc.level != null && mc.getSingleplayerServer() != null
                    && mc.level.getBlockState(freshPos).getBlock() instanceof EnderChestBlock) {
                addLegacyAlias(screen, canonicalChestKey(s.dimension, freshPos.getX(), freshPos.getY(), freshPos.getZ()));
            }
            s.label = screen.getTitle().getString();
            if (s.label == null || s.label.isBlank()) s.label = s.kindName();
            s.x = null;
            s.y = null;
            s.z = null;
            String playerUuid = mc.player != null && mc.player.getUUID() != null ? mc.player.getUUID().toString() : null;
            s.key = enderChestKey(playerUuid);
            return s;
        }

        // Sophisticated menus: prefer contentsUuid BEFORE blockPosition ONLY for Sophisticated Backpacks
        // (so nested backpacks stay distinct); non-backpack Sophisticated Storage blocks use coordinates
        // without calling getContentsUuid() (which can allocate a random UUID on client StorageBlockEntity).
        if (scMenu) {
            BlockPos scPos = sophisticatedBlockPos(menu);
            String scUuid = (sbScreen || scPos == null) ? sophisticatedContentsUuid(menu) : null;
            if (scUuid == null && scPos == null && sbScreen) scUuid = handheldBackpackUuid(mc);
            if (scPos != null) {
                s.x = scPos.getX();
                s.y = scPos.getY();
                s.z = scPos.getZ();
                s.label = mc.level == null ? s.kindName() : mc.level.getBlockState(scPos).getBlock().getName().getString();
                if (sbScreen && sophisticatedIsFirstLevel(menu)) {
                    addLegacyAlias(screen, canonicalChestKey(s.dimension, s.x, s.y, s.z));
                }
            } else {
                s.label = screen.getTitle().getString();
            }
            if (s.label == null || s.label.isBlank()) s.label = s.kindName();
            s.key = sophisticatedIdentityKey(sbScreen, s.dimension, s.x, s.y, s.z, scUuid);
            return s;
        }

        // Check SB screens before the 4s block-click heuristic so opening a handheld backpack
        // right after clicking a chest never binds the backpack to that chest's coordinates.
        boolean recent = sbScreen
                ? (clickFresh && mc.level != null && isSophisticatedBackpackBlock(mc.level.getBlockState(lastClicked)))
                : clickFresh;
        if (recent) {
            bindBlockSource(mc.level, lastClicked, s, screen);
            return s;
        }

        s.label = screen.getTitle().getString();
        if (s.label == null || s.label.isBlank()) s.label = s.kindName();
        if (kind == Source.Kind.CONTAINER) {
            String heldUuid = sbScreen ? handheldBackpackUuid(mc) : null;
            s.key = handheldKey(s.dimension, heldUuid);
        } else {
            s.key = buildSourceKey(kind, s.dimension, "wireless");
        }
        return s;
    }

    private static boolean isEnderChest(Screen screen, AbstractContainerMenu menu, Level level, BlockPos pos) {
        if (!(menu instanceof ChestMenu cm)) return false;
        Component title = screen.getTitle();
        String titleText = title.getString();
        String transKey = title instanceof TranslatableComponent tc ? tc.getKey() : null;
        String vanillaName = Blocks.ENDER_CHEST.getName().getString();
        boolean hasBlockOrContainer = (level != null && pos != null && level.getBlockState(pos).getBlock() instanceof EnderChestBlock);
        if (!hasBlockOrContainer) {
            for (Slot s : menuSlots(menu)) {
                if (s.container instanceof PlayerEnderChestContainer) {
                    hasBlockOrContainer = true;
                    break;
                }
            }
        }
        return isEnderChestIdentity(cm.getRowCount(), titleText, transKey, vanillaName, hasBlockOrContainer);
    }

    private static void bindBlockSource(Level level, BlockPos pos, Source s, Screen screen) {
        BlockPos canonical = s.kind == Source.Kind.CONTAINER ? canonicalBlockPos(level, pos) : pos;
        if (s.kind == Source.Kind.CONTAINER) {
            BlockPos other = otherDoubleChestHalf(level, pos);
            if (other != null) {
                String alias = otherChestHalfKey(s.dimension,
                        pos.getX(), pos.getY(), pos.getZ(),
                        other.getX(), other.getY(), other.getZ());
                addLegacyAlias(screen, alias);
            }
        }
        s.x = canonical.getX();
        s.y = canonical.getY();
        s.z = canonical.getZ();
        s.label = level == null ? s.kindName() : level.getBlockState(canonical).getBlock().getName().getString();
        if (s.label == null || s.label.isBlank()) s.label = s.kindName();
        s.key = buildSourceKey(s.kind, s.dimension, s.x + "," + s.y + "," + s.z);
    }

    private static boolean isSophisticatedBackpackScreen(Screen screen) {
        for (Class<?> c = screen.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            if (c.getPackageName().startsWith("net.p3pp3rf1y.sophisticatedbackpacks.")) return true;
        }
        return false;
    }

    private static boolean isSophisticatedBackpackBlock(BlockState state) {
        ResourceLocation id = state.getBlock().getRegistryName();
        return id != null && "sophisticatedbackpacks".equals(id.getNamespace());
    }

    private static BlockPos otherDoubleChestHalf(Level level, BlockPos pos) {
        if (level == null || pos == null) return null;
        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof ChestBlock && state.hasProperty(ChestBlock.TYPE)) {
            ChestType type = state.getValue(ChestBlock.TYPE);
            if (type != ChestType.SINGLE) {
                return pos.relative(ChestBlock.getConnectedDirection(state));
            }
        }
        return null;
    }

    private static BlockPos canonicalBlockPos(Level level, BlockPos pos) {
        BlockPos other = otherDoubleChestHalf(level, pos);
        if (other != null && compareCoords(other.getX(), other.getY(), other.getZ(),
                pos.getX(), pos.getY(), pos.getZ()) < 0) {
            return other;
        }
        return pos;
    }

    private static String handheldBackpackUuid(Minecraft mc) {
        if (mc.player == null) return null;
        for (InteractionHand hand : InteractionHand.values()) {
            ItemStack held = mc.player.getItemInHand(hand);
            if (Backpacks.isBackpack(held)) {
                String uuid = Backpacks.uuidOf(held);
                if (uuid != null) return uuid;
            }
        }
        return null;
    }

    /**
     * Returns keys of other saved AE2/RS sources of the same {@code kind} whose non-empty jewel
     * multiset exactly matches {@code found}. Pure lookup: never mutates or deletes any source.
     */
    public static List<String> findMatchingNetworkKeys(Source src, List<Jewel> found, Store store) {
        if (store == null) return List.of();
        return findMatchingNetworkKeys(src, found, store.sources, store.jewels);
    }

    static List<String> findMatchingNetworkKeys(Source src, List<Jewel> found, List<Source> sources, List<Jewel> jewels) {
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

    /**
     * Pure-Java decision for whether a duplicate AE2/RS scan should be force-disabled.
     * Respects explicit opt-in either on this source or on every matched enabled duplicate source.
     */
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
        return old.needsRescan && srcKey != null
                && (srcKey.endsWith("@handheld") || srcKey.endsWith("@wireless"));
    }

    /** True if {@code key} is a position-keyed container source ({@code CONTAINER@<dim>@<x>,<y>,<z>}). */
    static boolean isPositionContainerKey(String key) {
        if (key == null || !key.startsWith("CONTAINER@") || key.contains("@ender_chest")) return false;
        int lastAt = key.lastIndexOf('@');
        if (lastAt < 0 || lastAt + 1 >= key.length()) return false;
        return key.substring(lastAt + 1).matches("-?\\d+,-?\\d+,-?\\d+");
    }

    /** Reads every identified jewel the screen shows and saves them as this storage's contents. */
    public static int scan(Screen screen) {
        lastScanNotice = null;
        Source src = sourceFor(screen);
        if (src == null) return -1;
        List<ItemStack> stacks = switch (src.kind) {
            case AE2 -> Ae2Bridge.jewels(screen);
            case RS -> RsBridge.jewels(screen);
            case CONTAINER -> containerJewels((AbstractContainerScreen<?>) screen);
        };
        List<Jewel> found = new ArrayList<>();
        Map<String, Integer> seen = new HashMap<>();
        for (ItemStack st : stacks) {
            Jewel j = JewelReader.read(st, src.key, seen);
            if (j != null) found.add(j);
        }
        src.scannedAt = System.currentTimeMillis();

        Store store = Store.get();
        List<String> aliases = new ArrayList<>();
        List<String> screenAliases = LEGACY_ALIASES.get(screen);
        if (screenAliases != null) {
            for (String alias : screenAliases) {
                if (alias != null && !alias.equals(src.key) && !aliases.contains(alias)) aliases.add(alias);
            }
        }
        // Alias 1.0.0 position-keyed Ender Chest sources (and global legacy key) in single-player only.
        if (src.key.contains("@ender_chest")) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.getSingleplayerServer() != null) {
                String enderName = Blocks.ENDER_CHEST.getName().getString();
                for (Source existing : store.sources) {
                    if (existing == null || existing.key == null || existing.key.equals(src.key)) continue;
                    if (existing.kind == Source.Kind.CONTAINER && existing.x != null
                            && !existing.legacyEnderChecked
                            && isPositionContainerKey(existing.key)
                            && (enderName.equals(existing.label) || Store.isLegacyEnderChestLabel(existing.label))
                            && !aliases.contains(existing.key)) {
                        aliases.add(existing.key);
                    }
                }
                String globalLegacy = enderChestKey();
                if (!src.key.equals(globalLegacy) && !aliases.contains(globalLegacy)) {
                    aliases.add(globalLegacy);
                }
            }
        }

        // Warn about possible duplicate AE2/RS scans without silently deleting/merging independent networks.
        // Force-disable unless explicitly accepted on this source or on every matched enabled source.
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
        } else if (src.key.endsWith("@handheld")) {
            lastScanNotice = I18n.get("message.vhtoolforge.scan_ambiguous_handheld");
            VHToolForge.LOG.warn("Scan notice for {}: {}", src.key, lastScanNotice);
        }

        store.replaceSourceKeys(src, found, aliases, forceDisabled);
        return found.size();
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
        for (Slot s : menuSlots(menu)) {
            if (!isStorageSlot(menu, s)) continue;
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

    /**
     * Starts moving one jewel onto the cursor. Returns false if this screen no longer has it.
     * The cursor fills in when the server answers, so callers wait for it.
     */
    public static boolean pull(Screen screen, Jewel j) {
        Source.Kind kind = kindOf(screen);
        if (kind == null) return false;
        return switch (kind) {
            case AE2 -> Ae2Bridge.pull(screen, j);
            case RS -> RsBridge.pull(screen, j);
            case CONTAINER -> pullFromContainerSlot((AbstractContainerScreen<?>) screen, j) >= 0;
        };
    }

    /**
     * Starts pulling one jewel from an AE2/RS network and returns the exact SNBT key of the
     * entry actually selected (empty string if selected without NBT), or {@code null} if not found.
     */
    public static String pullNetworkKey(Screen screen, Jewel j) {
        Source.Kind kind = kindOf(screen);
        if (kind == Source.Kind.AE2) return Ae2Bridge.pullKey(screen, j);
        if (kind == Source.Kind.RS) return RsBridge.pullKey(screen, j);
        return null;
    }

    /** Returns the cursor item to an AE2/RS network. False for plain containers (nowhere safe to put it). */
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

    /** Returned by {@link #pullFromContainerSlot} when the slot existed but click dispatch failed. */
    public static final int CLICK_FAILED = -2;

    /** Result of picking and left-clicking a container storage slot for a jewel. */
    public record ContainerPull(int slot, String exactKey) {}

    /** Left-clicks the first storage slot matching {@code j} and returns its menu slot index, -1 if absent, or {@link #CLICK_FAILED}. */
    public static int pullFromContainerSlot(AbstractContainerScreen<?> acs, Jewel j) {
        ContainerPull res = pullFromContainerResult(acs, j);
        return res == null ? -1 : res.slot();
    }

    /** Left-clicks the first storage slot matching {@code j} and returns its menu slot index and exact SNBT key, or {@code null} if absent. */
    public static ContainerPull pullFromContainerResult(AbstractContainerScreen<?> acs, Jewel j) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.gameMode == null || mc.player == null) return null;
        AbstractContainerMenu menu = acs.getMenu();
        String want = JewelReader.fingerprint(j);
        CompoundTag targetTag = JewelReader.parseTag(j);
        Slot pick = JewelMatch.pick(menuSlots(menu),
                s -> isStorageSlot(menu, s) && s.mayPickup(mc.player)
                        && JewelReader.matches(s.getItem(), targetTag, j.snbt),
                s -> isStorageSlot(menu, s) && s.mayPickup(mc.player)
                        && JewelReader.isJewel(s.getItem())
                        && want != null && want.equals(JewelReader.fingerprint(s.getItem())));
        if (pick == null) return null;
        ItemStack st = pick.getItem();
        String exactKey = JewelReader.isJewel(st) && st.getTag() != null ? st.getTag().toString() : "";
        return clickSlot(acs, pick.index, 0, ClickType.PICKUP)
                ? new ContainerPull(pick.index, exactKey)
                : new ContainerPull(CLICK_FAILED, null);
    }

    /**
     * Finds a safe empty main player inventory slot (0-35, never armor/offhand or storage slots)
     * that can hold at least {@code minCapacity} items of {@code stack}, skipping excluded menu slot indices.
     */
    public static int findEmptySlot(AbstractContainerScreen<?> acs, ItemStack stack, int minCapacity, int... excludeSlots) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return -1;
        for (Slot s : menuSlots(acs.getMenu())) {
            if (!Slots.isMainPlayerInventory(s)
                    || !s.isActive()
                    || !s.getItem().isEmpty()
                    || !s.mayPlace(stack)
                    || !s.mayPickup(mc.player)
                    || s.getMaxStackSize(stack) < minCapacity) {
                continue;
            }
            boolean excluded = false;
            for (int ex : excludeSlots) if (s.index == ex) { excluded = true; break; }
            if (!excluded) return s.index;
        }
        return -1;
    }

    private Scanner() {}
}
