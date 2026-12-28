package dev.hoyin1600p.vhtoolforge.client;

import dev.hoyin1600p.vhtoolforge.collect.Collector;
import dev.hoyin1600p.vhtoolforge.data.Store;
import dev.hoyin1600p.vhtoolforge.gui.ForgeScreen;
import dev.hoyin1600p.vhtoolforge.input.Keys;
import dev.hoyin1600p.vhtoolforge.scan.JewelReader;
import dev.hoyin1600p.vhtoolforge.scan.Scanner;
import dev.hoyin1600p.vhtoolforge.util.Toast;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraftforge.client.ClientRegistry;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.lwjgl.glfw.GLFW;

/**
 * Client-side wiring: the hotkey that opens the planner, the per-tick collector update, and a Scan / Collect
 * button column (plus a short status message) added beside storage screens. The target backpack is chosen in the planner.
 */
public final class ClientEvents {
    private boolean wasInWorld;

    /** Registers the setup listener and the Forge event handlers of this class. */
    public static void init() {
        Store.configureReparser(JewelReader::reparseFromSnbt);
        FMLJavaModLoadingContext.get().getModEventBus().addListener(ClientEvents::setup);
        MinecraftForge.EVENT_BUS.register(new ClientEvents());
    }

    private static void setup(FMLClientSetupEvent e) {
        e.enqueueWork(() -> ClientRegistry.registerKeyBinding(Keys.OPEN));
    }

    /** Opens the planner on its hotkey and advances the collector, async collect-plan polling, and debounced saves once per tick. */
    @SubscribeEvent
    public void onTick(TickEvent.ClientTickEvent e) {
        if (e.phase != TickEvent.Phase.END) return;
        Store.retryPendingUnsaved();
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            if (wasInWorld) {
                wasInWorld = false;
                Collector.resetOnDisconnect();
                Store.unloadCurrent();
                Scanner.clearLastClick();
            } else {
                Collector.resetOnDisconnect();
            }
            StorageButtons.reset();
            return;
        }
        wasInWorld = true;
        Store.get().flushIfDue();
        while (Keys.OPEN.consumeClick()) {
            if (mc.screen == null) mc.setScreen(new ForgeScreen());
        }
        StorageButtons.tick();
        Collector.tick();
    }

    /** Flushes pending saves and clears transient client collection/button state when logging out of a world or server. */
    @SubscribeEvent
    public void onLoggedOut(ClientPlayerNetworkEvent.LoggedOutEvent e) {
        Collector.resetOnDisconnect();
        Store.unloadCurrent();
        wasInWorld = false;
        Scanner.clearLastClick();
        StorageButtons.reset();
    }

    /** Remembers the block the player clicked, so the storage screen that opens next can be tied to it. */
    @SubscribeEvent
    public void onRightClickBlock(PlayerInteractEvent.RightClickBlock e) {
        if (e.getWorld().isClientSide()) Scanner.noteBlockClick(e.getPos());
    }

    /** Clears stale block-click tracking when right-clicking an item unless aimed at a block entity. */
    @SubscribeEvent
    public void onRightClickItem(PlayerInteractEvent.RightClickItem e) {
        if (!e.getWorld().isClientSide()) return;
        Minecraft mc = Minecraft.getInstance();
        if (!(mc.hitResult instanceof BlockHitResult bhr)
                || mc.level == null
                || mc.level.getBlockEntity(bhr.getBlockPos()) == null) {
            Scanner.clearLastClick();
        }
    }

    /** Clears stale block-click tracking when right-clicking empty air. */
    @SubscribeEvent
    public void onRightClickEmpty(PlayerInteractEvent.RightClickEmpty e) {
        if (e.getWorld().isClientSide()) Scanner.clearLastClick();
    }

    /** Clears stale block-click tracking when interacting with an entity instead of a block. */
    @SubscribeEvent
    public void onEntityInteract(PlayerInteractEvent.EntityInteract e) {
        if (e.getWorld().isClientSide()) Scanner.clearLastClick();
    }

    /** Clears stale block-click tracking on specific entity interactions (e.g. minecart chests, mules). */
    @SubscribeEvent
    public void onEntityInteractSpecific(PlayerInteractEvent.EntityInteractSpecific e) {
        if (e.getWorld().isClientSide()) Scanner.clearLastClick();
    }

    /** Adds the Scan and Collect buttons to a storage screen, if the player has them switched on. */
    @SubscribeEvent
    public void onScreenInit(ScreenEvent.InitScreenEvent.Post e) {
        Screen screen = e.getScreen();
        if (!(screen instanceof AbstractContainerScreen<?> acs) || screen instanceof ForgeScreen) return;
        if (Minecraft.getInstance().player == null || Scanner.kindOf(screen) == null) return;
        Scanner.sourceFor(screen); // bind the screen to the block just clicked
        if (!Store.get().settings.showStorageButtons) return;
        StorageButtons.add(e, acs);
    }

    /** Blocks manual slot/inventory clicks while Collector is running, showing status if the Collect button is pressed. */
    @SubscribeEvent
    public void onMouseClicked(ScreenEvent.MouseClickedEvent.Pre e) {
        if (Collector.running() && e.getScreen() == Collector.activeScreen()) {
            if (e.getButton() == 0 && StorageButtons.isCollectButtonClick(e.getScreen(), e.getMouseX(), e.getMouseY())) {
                String msg = Collector.status();
                if (!msg.isEmpty()) Toast.show(msg);
            }
            StorageButtons.markSwallowed(e.getScreen(), e.getButton());
            e.setCanceled(true);
        }
    }

    /** Blocks manual drags while Collector is running on the active storage screen. */
    @SubscribeEvent
    public void onMouseDrag(ScreenEvent.MouseDragEvent.Pre e) {
        if (Collector.running() && e.getScreen() == Collector.activeScreen()) {
            e.setCanceled(true);
        }
    }

    /** Swallows the matching mouse-release after a Scan/Collect button press (and all releases while Collector runs). */
    @SubscribeEvent
    public void onMouseReleased(ScreenEvent.MouseReleasedEvent.Pre e) {
        boolean swallowed = StorageButtons.consumeSwallowedRelease(e.getScreen(), e.getButton());
        if (swallowed || (Collector.running() && e.getScreen() == Collector.activeScreen())) {
            e.setCanceled(true);
        }
    }

    /** Blocks mouse-wheel scrolling (e.g. AE2 shift-scroll) while Collector is running on the active storage screen. */
    @SubscribeEvent
    public void onMouseScroll(ScreenEvent.MouseScrollEvent.Pre e) {
        if (Collector.running() && e.getScreen() == Collector.activeScreen()) {
            e.setCanceled(true);
        }
    }

    /** Blocks inventory item-moving and confirm hotkeys while Collector is running, while keeping Escape usable. */
    @SubscribeEvent
    public void onKeyPressed(ScreenEvent.KeyboardKeyPressedEvent.Pre e) {
        if (!Collector.running() || e.getScreen() != Collector.activeScreen()) return;
        int key = e.getKeyCode();
        if (key == GLFW.GLFW_KEY_ESCAPE) return;
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER || key == GLFW.GLFW_KEY_SPACE) {
            e.setCanceled(true);
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.options == null) return;
        int scan = e.getScanCode();
        if (mc.options.keySwapOffhand.matches(key, scan)
                || mc.options.keyDrop.matches(key, scan)
                || mc.options.keyPickItem.matches(key, scan)) {
            e.setCanceled(true);
            return;
        }
        for (KeyMapping hotbar : mc.options.keyHotbarSlots) {
            if (hotbar.matches(key, scan)) {
                e.setCanceled(true);
                return;
            }
        }
    }

    /** Draws the collector status or the latest toast beside a storage screen. */
    @SubscribeEvent
    public void onScreenDraw(ScreenEvent.DrawScreenEvent.Post e) {
        if (Toast.expired() && !Collector.running()) return;
        if (!(e.getScreen() instanceof AbstractContainerScreen<?> acs) || e.getScreen() instanceof ForgeScreen) return;
        if (!Store.get().settings.showStorageButtons && !Collector.running()) return;
        StorageButtons.drawStatus(e, acs);
    }
}
