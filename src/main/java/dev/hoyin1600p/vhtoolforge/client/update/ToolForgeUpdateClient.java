package dev.hoyin1600p.vhtoolforge.client.update;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dev.hoyin1600p.vhtoolforge.VHToolForge;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

/** Physical-client bootstrap and client command registration for update notifications. */
public final class ToolForgeUpdateClient {
    private static final String MANIFEST_URL =
            "https://raw.githubusercontent.com/HoYin1600p/VH-Tool-Forge/main/update.json";
    private static final String CURSEFORGE_URL =
            "https://www.curseforge.com/minecraft/mc-mods/vh-tool-forge";

    private ToolForgeUpdateClient() {
    }

    /** Registers client setup and command listeners for update notifications. */
    public static void init() {
        FMLJavaModLoadingContext.get().getModEventBus().addListener(ToolForgeUpdateClient::onClientSetup);
        MinecraftForge.EVENT_BUS.addListener(ToolForgeUpdateClient::onRegisterClientCommands);
    }

    private static void onClientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> UpdateNoticeService.initialize(
                VHToolForge.MOD_ID,
                "VH Tool Forge",
                MANIFEST_URL,
                CURSEFORGE_URL,
                ToolForgeUpdateConfig.updateChecksEnabled(),
                ToolForgeUpdateConfig.updateNoticeFilter()
        ));
    }

    private static void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        LiteralArgumentBuilder<CommandSourceStack> updates = Commands.literal("updates")
                .executes(context -> reportStatus(context.getSource()))
                .then(Commands.literal("status").executes(context -> reportStatus(context.getSource())))
                .then(Commands.literal("on").executes(context -> setEnabled(context.getSource(), true)))
                .then(Commands.literal("off").executes(context -> setEnabled(context.getSource(), false)))
                .then(Commands.literal("critical")
                        .executes(context -> setFilter(context.getSource(), UpdateNoticeFilter.CRITICAL)))
                .then(Commands.literal("all")
                        .executes(context -> setFilter(context.getSource(), UpdateNoticeFilter.ALL)));

        event.getDispatcher().register(Commands.literal(VHToolForge.MOD_ID).then(updates));
    }

    private static int setEnabled(CommandSourceStack source, boolean enabled) {
        ToolForgeUpdateConfig.setUpdateChecksEnabled(enabled);
        source.sendSuccess(new TranslatableComponent(
                "message.vhtoolforge.updates.set_enabled",
                new TranslatableComponent(stateKey(enabled))
        ), false);
        return 1;
    }

    private static int setFilter(CommandSourceStack source, UpdateNoticeFilter filter) {
        ToolForgeUpdateConfig.setUpdateNoticeFilter(filter);
        source.sendSuccess(new TranslatableComponent(
                "message.vhtoolforge.updates.set_filter",
                new TranslatableComponent(filterKey(filter))
        ), false);
        return 1;
    }

    private static int reportStatus(CommandSourceStack source) {
        boolean enabled = ToolForgeUpdateConfig.updateChecksEnabled();
        UpdateNoticeFilter filter = ToolForgeUpdateConfig.updateNoticeFilter();
        source.sendSuccess(new TranslatableComponent(
                "message.vhtoolforge.updates.status",
                new TranslatableComponent(stateKey(enabled)),
                new TranslatableComponent(filterKey(filter))
        ), false);
        return enabled ? 1 : 0;
    }

    private static String stateKey(boolean enabled) {
        return enabled ? "message.vhtoolforge.updates.state_on" : "message.vhtoolforge.updates.state_off";
    }

    private static String filterKey(UpdateNoticeFilter filter) {
        return filter == UpdateNoticeFilter.ALL
                ? "message.vhtoolforge.updates.filter_all"
                : "message.vhtoolforge.updates.filter_critical";
    }
}
