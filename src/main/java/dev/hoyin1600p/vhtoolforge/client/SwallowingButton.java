package dev.hoyin1600p.vhtoolforge.client;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextComponent;

import java.util.function.Supplier;

/**
 * A {@link Button} that consumes every mouse click within its visible rectangle (even when disabled
 * or non-left-clicked) so the underlying container screen cannot react to the press or its release.
 */
final class SwallowingButton extends Button {
    private final Screen screen;
    private final Supplier<Component> dynamicMessage;

    SwallowingButton(Screen screen, int x, int y, int width, int height, String label,
                     OnPress onPress, OnTooltip onTooltip, Supplier<Component> dynamicMessage) {
        super(x, y, width, height, new TextComponent(label), onPress, onTooltip);
        this.screen = screen;
        this.dynamicMessage = dynamicMessage;
    }

    @Override
    public boolean mouseClicked(double mx, double my, int btn) {
        if (!this.visible || mx < this.x || mx >= this.x + this.getWidth()
                || my < this.y || my >= this.y + this.getHeight()) {
            return false;
        }
        StorageButtons.markSwallowed(screen, btn);
        if (this.active && btn == 0) return super.mouseClicked(mx, my, btn);
        return true;
    }

    @Override
    public Component getMessage() {
        return dynamicMessage != null ? dynamicMessage.get() : super.getMessage();
    }
}
