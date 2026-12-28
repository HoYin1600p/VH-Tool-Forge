package dev.hoyin1600p.vhtoolforge.gui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.TextComponent;

import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/** Builds the small numeric text boxes of the planner. */
final class NumberBox {
    static final int MAX_LENGTH = 8;

    static EditBox create(Font font, int x, int y, int w, String value, Consumer<String> onChange) {
        return create(font, x, y, w, value, "[0-9]*\\.?[0-9]*", onChange, null);
    }

    static EditBox createInt(Font font, int x, int y, int w, String value, Consumer<String> onChange) {
        return create(font, x, y, w, value, "[0-9]*", onChange, NumberBox::normalizeInt);
    }

    private static EditBox create(Font font, int x, int y, int w, String value, String regex,
                                  Consumer<String> onChange, UnaryOperator<String> onBlur) {
        EditBox box = new EditBox(font, x, y, w, 14, TextComponent.EMPTY) {
            @Override
            public void setFocus(boolean focused) {
                boolean wasFocused = isFocused();
                super.setFocus(focused);
                if (wasFocused && !focused && onBlur != null) normalize(this, onBlur);
            }

            @Override
            protected void onFocusedChanged(boolean focused) {
                super.onFocusedChanged(focused);
                if (!focused && onBlur != null) normalize(this, onBlur);
            }
        };
        box.setMaxLength(MAX_LENGTH);
        box.setValue(value);
        box.setFilter(str -> str.matches(regex));
        box.setResponder(onChange);
        return box;
    }

    private static void normalize(EditBox box, UnaryOperator<String> onBlur) {
        String cur = box.getValue();
        String norm = onBlur.apply(cur);
        if (norm != null && !norm.equals(cur)) box.setValue(norm);
    }

    private static String normalizeInt(String cur) {
        if (cur == null || cur.isBlank()) return "";
        try {
            long parsed = Long.parseLong(cur);
            long clamped = Math.max(0L, Math.min(Integer.MAX_VALUE, parsed));
            return String.valueOf(clamped);
        } catch (NumberFormatException e) {
            return "";
        }
    }

    private NumberBox() {}
}
