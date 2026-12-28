package dev.hoyin1600p.vhtoolforge.gui;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.hoyin1600p.vhtoolforge.model.Jewel;
import dev.hoyin1600p.vhtoolforge.model.Source;
import dev.hoyin1600p.vhtoolforge.scan.Scanner;
import dev.hoyin1600p.vhtoolforge.util.Text;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static dev.hoyin1600p.vhtoolforge.gui.Format.ago;
import static dev.hoyin1600p.vhtoolforge.gui.Format.shortDim;
import static dev.hoyin1600p.vhtoolforge.gui.GuiDraw.button;
import static dev.hoyin1600p.vhtoolforge.gui.GuiDraw.checkbox;
import static dev.hoyin1600p.vhtoolforge.gui.GuiDraw.header;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.DIM;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.NOTE;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.PART;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.ROW;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.TEXT;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.WHITE;
import static net.minecraft.client.gui.GuiComponent.fill;

/** The Sources tab: every scanned storage, with a tick to include it in the plan and a button to forget it. */
final class SourcesTab {
    private final UiContext ctx;

    SourcesTab(UiContext ctx) {
        this.ctx = ctx;
    }

    void render(PoseStack pose, int mx, int my) {
        int top = ctx.contentTop - ctx.scrollOf(Tab.SOURCES);
        int x = ctx.leftX;
        int y = top;
        header(ctx.font, pose, I18n.get("gui.vhtoolforge.sources.header_left"),
                I18n.get("gui.vhtoolforge.sources.header_right"), x, y, ctx.leftW);
        y += 14;
        if (ctx.store.sources.isEmpty()) {
            y += 6;
            Component empty = new TranslatableComponent("gui.vhtoolforge.sources.empty");
            for (FormattedCharSequence l : ctx.font.split(empty, Math.max(40, ctx.leftW - 12))) {
                ctx.font.draw(pose, l, x + 6, y, DIM);
                y += 10;
            }
            y += 8;
        }
        List<Source> sources = new ArrayList<>(ctx.store.sources);
        Map<String, Integer> counts = new HashMap<>();
        if (!sources.isEmpty()) {
            for (Jewel j : ctx.store.jewels) {
                if (j != null && j.sourceKey != null) {
                    counts.merge(j.sourceKey, 1, Integer::sum);
                }
            }
        }
        for (Source src : sources) {
            if (y + 24 > ctx.contentTop && y < ctx.contentBottom) {
                drawSourceRow(pose, mx, my, src, y, counts.getOrDefault(src.key, 0));
            }
            y += 26;
        }
        y += 8;
        Component help = new TranslatableComponent("gui.vhtoolforge.sources.help");
        for (FormattedCharSequence l : ctx.font.split(help, Math.max(40, ctx.leftW - 12))) {
            ctx.font.draw(pose, l, x + 6, y, NOTE);
            y += 10;
        }
        ctx.contentHeight = y - top + 6;
    }

    private void drawSourceRow(PoseStack pose, int mx, int my, Source src, int y, int count) {
        int x = ctx.leftX;
        int leftW = ctx.leftW;
        fill(pose, x, y, x + leftW, y + 24, ROW);
        checkbox(pose, x + 6, y + 5, src.enabled);
        ctx.hit(x + 4, y + 2, 18, 20, () -> toggleSource(src), () -> List.of(new TranslatableComponent(src.needsRescan
                ? "tooltip.vhtoolforge.source_needs_rescan"
                : (src.enabled ? "tooltip.vhtoolforge.source_included" : "tooltip.vhtoolforge.source_excluded"))));

        int bx = x + leftW - 60;
        drawSourceMeta(pose, src, x, y, count, bx);
        button(ctx.font, pose, bx, y + 3, 52, 18, I18n.get("gui.vhtoolforge.sources.forget"), mx, my);
        ctx.hit(bx, y + 3, 52, 18, () -> {
            ctx.store.forgetSource(src.key);
            ctx.changed();
        }, () -> List.of(new TranslatableComponent("tooltip.vhtoolforge.source_forget")));
    }

    private void toggleSource(Source src) {
        src.enabled = !src.enabled;
        if (src.kind == Source.Kind.AE2 || src.kind == Source.Kind.RS) {
            if (src.enabled) {
                List<Jewel> srcJewels = new ArrayList<>();
                for (Jewel j : ctx.store.jewels) {
                    if (j != null && src.key.equals(j.sourceKey)) srcJewels.add(j);
                }
                src.allowDuplicateNetwork = !Scanner.findMatchingNetworkKeys(src, srcJewels, ctx.store).isEmpty();
            } else {
                src.allowDuplicateNetwork = false;
            }
        }
        ctx.changed();
    }

    private void drawSourceMeta(PoseStack pose, Source src, int x, int y, int count, int bx) {
        int leftW = ctx.leftW;
        String countTxt = count + " " + Text.jewels(count);
        String scannedTxt = I18n.get("gui.vhtoolforge.sources.scanned", ago(src.scannedAt));
        int scannedW = ctx.font.width(scannedTxt);
        int countW = ctx.font.width(countTxt);
        int scannedX = bx - 10 - scannedW;
        int countX = scannedX - 10 - countW;
        int whereX = x + Math.min(200, Math.max(120, leftW / 3));
        int labelMax = Math.max(40, whereX - (x + 28) - 8);
        String rawLabel = src.label != null ? src.label : src.kindName();
        String shownLabel = GuiDraw.ellipsize(ctx.font, rawLabel, labelMax);
        ctx.font.draw(pose, shownLabel, x + 28, y + 4, src.needsRescan ? PART : WHITE);
        String sub = src.needsRescan
                ? src.kindName() + " · " + I18n.get("gui.vhtoolforge.sources.needs_rescan")
                : src.kindName();
        ctx.font.draw(pose, GuiDraw.ellipsize(ctx.font, sub, labelMax), x + 28, y + 14, src.needsRescan ? PART : NOTE);

        int whereMax = countX - whereX - 8;
        if (whereMax >= 30) {
            String where = src.where() + "  " + shortDim(src.dimension);
            ctx.font.draw(pose, GuiDraw.ellipsize(ctx.font, where, whereMax), whereX, y + 8, DIM);
        } else {
            countX = bx - 10 - countW;
            scannedX = -1;
        }
        if (countX > x + 28 + labelMax) {
            ctx.font.draw(pose, countTxt, countX, y + 8, TEXT);
        }
        if (scannedX > countX + countW) {
            ctx.font.draw(pose, scannedTxt, scannedX, y + 8, DIM);
        }
    }
}
