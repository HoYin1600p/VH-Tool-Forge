package dev.hoyin1600p.vhtoolforge.scan;

import dev.hoyin1600p.vhtoolforge.data.Store;
import dev.hoyin1600p.vhtoolforge.model.Source;
import dev.hoyin1600p.vhtoolforge.model.SourceKeys;
import dev.hoyin1600p.vhtoolforge.util.BackpackItems;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.PlayerEnderChestContainer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.EnderChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/** Identifies storage screens, tracks recent block clicks, and manages legacy source aliases. */
final class SourceIdentifier {
    private static final long CLICK_BINDING_MS = 4000;

    private static BlockPos lastClicked;
    private static long lastClickedAt;

    private static final Map<Screen, Source> BOUND = new WeakHashMap<>();
    private static final Map<Screen, List<String>> LEGACY_ALIASES = new WeakHashMap<>();

    static void noteBlockClick(BlockPos pos) {
        lastClicked = pos.immutable();
        lastClickedAt = System.currentTimeMillis();
    }

    static void clearLastClick() {
        lastClicked = null;
        lastClickedAt = 0;
    }

    static Source sourceFor(Screen screen, Source.Kind kind) {
        Source cached = BOUND.get(screen);
        if (cached != null) return cached;
        Source s = identify(screen, kind);
        if (s != null) {
            BOUND.put(screen, s);
            lastClicked = null;
        }
        return s;
    }

    static List<String> aliasesFor(Screen screen, Source src, Store store) {
        List<String> aliases = new ArrayList<>();
        List<String> screenAliases = LEGACY_ALIASES.get(screen);
        if (screenAliases != null) {
            for (String alias : screenAliases) {
                if (alias != null && !alias.equals(src.key) && !aliases.contains(alias)) aliases.add(alias);
            }
        }
        if (src.key.contains(SourceKeys.ENDER_CHEST_TAG)) {
            appendLegacyEnderAliases(src, store, aliases);
        }
        return aliases;
    }

    private static void appendLegacyEnderAliases(Source src, Store store, List<String> aliases) {
        if (Minecraft.getInstance().getSingleplayerServer() == null) return;
        String enderName = Blocks.ENDER_CHEST.getName().getString();
        for (Source existing : store.sources) {
            if (existing == null || existing.key == null || existing.key.equals(src.key)) continue;
            if (existing.kind == Source.Kind.CONTAINER && existing.x != null
                    && !existing.legacyEnderChecked
                    && SourceKeys.isPositionContainerKey(existing.key)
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

    private static Source identify(Screen screen, Source.Kind kind) {
        if (kind == null) return null;
        Minecraft mc = Minecraft.getInstance();
        Source s = new Source();
        s.kind = kind;
        s.dimension = mc.level == null ? "unknown" : mc.level.dimension().location().toString();

        AbstractContainerMenu menu = screen instanceof AbstractContainerScreen<?> acs ? acs.getMenu() : null;
        boolean sbScreen = isSophisticatedBackpackScreen(screen);
        boolean scMenu = menu != null && MenuAccess.isSophisticatedMenu(menu);
        boolean clickFresh = lastClicked != null && System.currentTimeMillis() - lastClickedAt < CLICK_BINDING_MS;

        if (identifyWireless(screen, s)) return s;
        BlockPos freshPos = clickFresh ? lastClicked : null;
        if (kind == Source.Kind.CONTAINER && !scMenu && !sbScreen
                && identifyEnderChest(screen, menu, mc, freshPos, s)) {
            return s;
        }
        if (scMenu) {
            return identifySophisticated(screen, menu, mc, sbScreen, s);
        }
        boolean recent = sbScreen
                ? (clickFresh && mc.level != null && isSophisticatedBackpackBlock(mc.level.getBlockState(lastClicked)))
                : clickFresh;
        if (recent) {
            bindBlockSource(mc.level, lastClicked, s, screen);
            return s;
        }
        return identifyFallback(screen, mc, sbScreen, s);
    }

    private static boolean identifyWireless(Screen screen, Source s) {
        if (s.kind != Source.Kind.AE2 && s.kind != Source.Kind.RS) return false;
        String binding = s.kind == Source.Kind.AE2
                ? Ae2Bridge.wirelessBindingKey(screen)
                : RsBridge.wirelessBindingKey(screen);
        if (binding == null) return false;
        s.label = screenLabel(screen, s);
        s.key = buildSourceKey(s.kind, SourceKeys.GLOBAL, binding);
        return true;
    }

    private static boolean identifyEnderChest(Screen screen, AbstractContainerMenu menu,
                                              Minecraft mc, BlockPos freshPos, Source s) {
        if (!isEnderChest(screen, menu, mc.level, freshPos)) return false;
        if (freshPos != null && mc.level != null && mc.getSingleplayerServer() != null
                && mc.level.getBlockState(freshPos).getBlock() instanceof EnderChestBlock) {
            addLegacyAlias(screen, canonicalChestKey(s.dimension, freshPos.getX(), freshPos.getY(), freshPos.getZ()));
        }
        s.label = screenLabel(screen, s);
        s.x = null;
        s.y = null;
        s.z = null;
        String playerUuid = mc.player != null && mc.player.getUUID() != null ? mc.player.getUUID().toString() : null;
        s.key = enderChestKey(playerUuid);
        return true;
    }

    private static Source identifySophisticated(Screen screen, AbstractContainerMenu menu,
                                                Minecraft mc, boolean sbScreen, Source s) {
        BlockPos scPos = MenuAccess.sophisticatedBlockPos(menu);
        String scUuid = (sbScreen || scPos == null) ? MenuAccess.sophisticatedContentsUuid(menu) : null;
        if (scUuid == null && scPos == null && sbScreen) scUuid = handheldBackpackUuid(mc);
        if (scPos != null) {
            s.x = scPos.getX();
            s.y = scPos.getY();
            s.z = scPos.getZ();
            s.label = mc.level == null ? s.kindName() : mc.level.getBlockState(scPos).getBlock().getName().getString();
            if (sbScreen && MenuAccess.sophisticatedIsFirstLevel(menu)) {
                addLegacyAlias(screen, canonicalChestKey(s.dimension, s.x, s.y, s.z));
            }
        } else {
            s.label = screen.getTitle().getString();
        }
        if (s.label == null || s.label.isBlank()) s.label = s.kindName();
        s.key = sophisticatedIdentityKey(sbScreen, s.dimension, s.x, s.y, s.z, scUuid);
        return s;
    }

    private static Source identifyFallback(Screen screen, Minecraft mc, boolean sbScreen, Source s) {
        s.label = screenLabel(screen, s);
        if (s.kind == Source.Kind.CONTAINER) {
            String heldUuid = sbScreen ? handheldBackpackUuid(mc) : null;
            s.key = handheldKey(s.dimension, heldUuid);
        } else {
            s.key = buildSourceKey(s.kind, s.dimension, "wireless");
        }
        return s;
    }

    private static String screenLabel(Screen screen, Source s) {
        String title = screen.getTitle().getString();
        return title == null || title.isBlank() ? s.kindName() : title;
    }

    private static void addLegacyAlias(Screen screen, String key) {
        if (screen == null || key == null || key.isBlank()) return;
        LEGACY_ALIASES.computeIfAbsent(screen, k -> new ArrayList<>()).add(key);
    }

    private static boolean isEnderChest(Screen screen, AbstractContainerMenu menu, Level level, BlockPos pos) {
        if (!(menu instanceof ChestMenu cm)) return false;
        Component title = screen.getTitle();
        String titleText = title.getString();
        String transKey = title instanceof TranslatableComponent tc ? tc.getKey() : null;
        String vanillaName = Blocks.ENDER_CHEST.getName().getString();
        boolean hasBlockOrContainer = level != null && pos != null
                && level.getBlockState(pos).getBlock() instanceof EnderChestBlock;
        if (!hasBlockOrContainer) {
            for (Slot s : MenuAccess.menuSlots(menu)) {
                if (s.container instanceof PlayerEnderChestContainer) {
                    hasBlockOrContainer = true;
                    break;
                }
            }
        }
        return isEnderChestIdentity(cm.getRowCount(), titleText, transKey, vanillaName, hasBlockOrContainer);
    }

    static boolean isEnderChestIdentity(int rowCount, String titleText, String translatableKey,
                                        String vanillaName, boolean hasBlockOrContainer) {
        if (rowCount != 3) return false;
        if ("container.enderchest".equals(translatableKey)) return true;
        return hasBlockOrContainer && vanillaName != null && vanillaName.equals(titleText);
    }

    private static void bindBlockSource(Level level, BlockPos pos, Source s, Screen screen) {
        BlockPos canonical = s.kind == Source.Kind.CONTAINER ? canonicalBlockPos(level, pos) : pos;
        if (s.kind == Source.Kind.CONTAINER) {
            BlockPos other = otherDoubleChestHalf(level, pos);
            if (other != null) {
                addLegacyAlias(screen, otherChestHalfKey(s.dimension,
                        pos.getX(), pos.getY(), pos.getZ(),
                        other.getX(), other.getY(), other.getZ()));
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
        if (state.getBlock() instanceof ChestBlock && state.hasProperty(ChestBlock.TYPE)
                && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
            return pos.relative(ChestBlock.getConnectedDirection(state));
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
            if (BackpackItems.isBackpack(held)) {
                String uuid = BackpackItems.uuidOf(held);
                if (uuid != null) return uuid;
            }
        }
        return null;
    }

    static String buildSourceKey(Source.Kind kind, String dimension, String locationKey) {
        return kind + "@" + dimension + "@" + locationKey;
    }

    static String canonicalChestKey(String dimension, int x, int y, int z) {
        return buildSourceKey(Source.Kind.CONTAINER, dimension, x + "," + y + "," + z);
    }

    static String otherChestHalfKey(String dimension, int x1, int y1, int z1, int x2, int y2, int z2) {
        return compareCoords(x1, y1, z1, x2, y2, z2) <= 0
                ? canonicalChestKey(dimension, x2, y2, z2)
                : canonicalChestKey(dimension, x1, y1, z1);
    }

    static String enderChestKey() {
        return buildSourceKey(Source.Kind.CONTAINER, SourceKeys.GLOBAL, "ender_chest");
    }

    static String enderChestKey(String playerUuid) {
        if (playerUuid != null && !playerUuid.isBlank()) {
            return buildSourceKey(Source.Kind.CONTAINER, SourceKeys.GLOBAL, "ender_chest:" + playerUuid);
        }
        return enderChestKey();
    }

    static String handheldKey(String dimension, String uuid) {
        if (uuid != null && !uuid.isBlank()) {
            return buildSourceKey(Source.Kind.CONTAINER, SourceKeys.GLOBAL, "handheld:" + uuid);
        }
        return buildSourceKey(Source.Kind.CONTAINER, dimension, "handheld");
    }

    static String sophisticatedIdentityKey(boolean isBackpack, String dimension,
                                           Integer x, Integer y, Integer z, String contentsUuid) {
        if (isBackpack && contentsUuid != null && !contentsUuid.isBlank()) {
            return handheldKey(dimension, contentsUuid);
        }
        if (x != null && y != null && z != null) {
            return canonicalChestKey(dimension, x, y, z);
        }
        return handheldKey(dimension, contentsUuid);
    }

    static int compareCoords(int x1, int y1, int z1, int x2, int y2, int z2) {
        int cmp = Integer.compare(x1, x2);
        if (cmp != 0) return cmp;
        cmp = Integer.compare(y1, y2);
        if (cmp != 0) return cmp;
        return Integer.compare(z1, z2);
    }

    private SourceIdentifier() {}
}
