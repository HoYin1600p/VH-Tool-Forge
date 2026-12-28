package dev.hoyin1600p.vhtoolforge.gui;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.hoyin1600p.vhtoolforge.model.Jewel;
import dev.hoyin1600p.vhtoolforge.plan.Planner;
import dev.hoyin1600p.vhtoolforge.solve.Solver;
import dev.hoyin1600p.vhtoolforge.stat.Stats;
import net.minecraft.ChatFormatting;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static dev.hoyin1600p.vhtoolforge.gui.GuiDraw.bigItem;
import static dev.hoyin1600p.vhtoolforge.gui.GuiDraw.outline;
import static dev.hoyin1600p.vhtoolforge.gui.GuiDraw.slot;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.CARD_EDGE;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.DIM;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.HOVER_HINT;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.TILE;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.WHITE;
import static net.minecraft.client.gui.GuiComponent.fill;

/** Right-hand column of the Targets tab: tool previews, summary counters, and plain-language notes. */
final class TargetsPreviewPanel {
    private final UiContext ctx;

    TargetsPreviewPanel(UiContext ctx) {
        this.ctx = ctx;
    }

    void render(PoseStack pose) {
        Solver.Result result = ctx.solve.result();
        int x = ctx.rightX;
        int y = ctx.contentTop;
        int half = (ctx.rightW - 8) / 2;
        boolean compactHeight = ctx.height <= 260;
        int cardH = compactHeight ? 72 : 90;
        toolCard(pose, x, y, half, cardH,
                I18n.get("gui.vhtoolforge.preview.as_entered"), ctx.solve.enteredTool());
        toolCard(pose, x + half + 8, y, half, cardH,
                I18n.get("gui.vhtoolforge.preview.as_built"), ctx.solve.builtTool());
        y += cardH + (compactHeight ? 4 : 6);

        int bw = (ctx.rightW - 16) / 3;
        int statH = compactHeight ? 28 : 30;
        String pct = result == null ? "…" : result.maxScore <= 0 ? "-" : Math.round(result.percent() * 100) + "%";
        statBox(pose, x, y, bw, statH, pct, I18n.get("gui.vhtoolforge.preview.of_targets"));
        String usedText = result == null ? "…" : String.valueOf(result.selected.size());
        statBox(pose, x + bw + 8, y, bw, statH, usedText, I18n.get("gui.vhtoolforge.preview.jewels_used"));
        String leftText = result == null ? "…" : String.valueOf(result.effectiveCapacity() - result.positiveUsed());
        statBox(pose, x + 2 * (bw + 8), y, bw, statH, leftText, I18n.get("gui.vhtoolforge.preview.capacity_left"));
        y += statH + (compactHeight ? 4 : 6);
        drawWhyBox(pose, x, y);
    }

    /** The plain-language summary of the current result, one line per fact. */
    private List<Component> whyLines() {
        List<Component> why = new ArrayList<>();
        addStatusWarnings(why);
        String err = ctx.solve.errorMessage();
        if (err != null) {
            why.add(new TranslatableComponent("gui.vhtoolforge.why.error", err).withStyle(ChatFormatting.RED));
            return why;
        }
        Solver.Result result = ctx.solve.result();
        Solver.Input in = ctx.solve.solvedInput();
        if (ctx.solve.isPending() || result == null || in == null) {
            why.add(new TranslatableComponent("gui.vhtoolforge.why.working"));
            return why;
        }
        boolean hasUniqueApprox = addResultIssues(why, result);
        if (ctx.store.jewels.isEmpty()) {
            why.add(new TranslatableComponent("gui.vhtoolforge.why.none_scanned")
                    .withStyle(ChatFormatting.YELLOW));
        }
        addGoalSummary(why, in, result);
        addCraftSummary(why, result);
        if (hasUniqueApprox) why.add(new TranslatableComponent("gui.vhtoolforge.why.unique_approx"));
        int baseLvl = Planner.material(ctx.s).getLevel();
        int lvl = Math.max(baseLvl, Planner.maxLevel(result.selected));
        String lvlKey = lvl > baseLvl ? "gui.vhtoolforge.why.level_rises" : "gui.vhtoolforge.why.level_stays";
        why.add(new TranslatableComponent(lvlKey, lvl));
        return why;
    }

    private void addStatusWarnings(List<Component> why) {
        if (ctx.store.loadFailed) {
            why.add(new TranslatableComponent("gui.vhtoolforge.why.load_failed")
                    .withStyle(ChatFormatting.RED));
        }
        if (ctx.store.needsRescan || ctx.store.hasSourcesNeedingRescan()) {
            why.add(new TranslatableComponent("gui.vhtoolforge.why.needs_rescan")
                    .withStyle(ChatFormatting.YELLOW));
        }
    }

    /** Appends preview/solver warnings and returns true if any selected unique has text-only extras. */
    private boolean addResultIssues(List<Component> why, Solver.Result result) {
        if (!ctx.solve.isPreviewValid() && ctx.solve.previewError() != null) {
            why.add(new TranslatableComponent("gui.vhtoolforge.why.preview_error", ctx.solve.previewError())
                    .withStyle(ChatFormatting.RED));
        }
        if (result.over) {
            why.add(new TranslatableComponent("gui.vhtoolforge.why.over").withStyle(ChatFormatting.RED));
        }
        if (!result.missing.isEmpty()) {
            List<String> names = new ArrayList<>();
            for (String f : result.missing) names.add(Stats.name(f));
            why.add(new TranslatableComponent("gui.vhtoolforge.why.no_recipe", String.join(", ", names))
                    .withStyle(ChatFormatting.RED));
        }
        if (ctx.solve.refusedCount() > 0) {
            why.add(new TranslatableComponent("gui.vhtoolforge.why.refused", ctx.solve.refusedCount())
                    .withStyle(ChatFormatting.YELLOW));
        }
        boolean hasUniqueApprox = false;
        boolean hasUniqueOverLevel = false;
        for (Jewel j : result.selected) {
            if (j.kind == Jewel.Kind.UNIQUE_TICKED) {
                if (!j.extras.isEmpty()) hasUniqueApprox = true;
                if (j.overMaxLevel) hasUniqueOverLevel = true;
            }
        }
        if (hasUniqueOverLevel) {
            why.add(new TranslatableComponent("gui.vhtoolforge.why.unique_over_level")
                    .withStyle(ChatFormatting.YELLOW));
        }
        return hasUniqueApprox;
    }

    private static void addGoalSummary(List<Component> why, Solver.Input in, Solver.Result result) {
        if (in.goals.isEmpty()) {
            why.add(new TranslatableComponent("gui.vhtoolforge.why.enter_target"));
            return;
        }
        Solver.Totals t = Solver.totals(in, result.selected);
        List<String> short_ = new ArrayList<>();
        for (Solver.NumGoal g : in.goals) {
            double have = g.base() + t.nums.getOrDefault(g.stat(), 0.0);
            if (!TargetsTab.targetMet(Stats.num(g.stat()), have, g.target())) {
                short_.add(Stats.name(g.stat()));
            }
        }
        if (short_.isEmpty()) {
            why.add(new TranslatableComponent("gui.vhtoolforge.why.all_met"));
        } else {
            why.add(new TranslatableComponent("gui.vhtoolforge.why.short_on", String.join(", ", short_)));
        }
    }

    private static void addCraftSummary(List<Component> why, Solver.Result result) {
        if (result.crafts.isEmpty()) return;
        int c = result.crafts.stream().mapToInt(j -> Math.max(0, j.size)).sum();
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Jewel j : result.crafts) {
            String label;
            if (!j.flags.isEmpty()) label = Stats.name(j.flags.iterator().next());
            else if (!j.nums.isEmpty()) label = Stats.name(j.nums.keySet().iterator().next());
            else label = j.name != null ? j.name : "Jewel";
            counts.merge(label, 1, Integer::sum);
        }
        List<String> names = new ArrayList<>();
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            names.add(e.getValue() > 1 ? e.getValue() + "× " + e.getKey() : e.getKey());
        }
        String joined = String.join(", ", names);
        why.add(c > 0
                ? new TranslatableComponent("gui.vhtoolforge.why.reserved", c, joined)
                : new TranslatableComponent("gui.vhtoolforge.why.craft_free", joined));
    }

    private void drawWhyBox(PoseStack pose, int x, int y) {
        int rightW = ctx.rightW;
        int maxH = Math.max(20, ctx.contentBottom - y);
        List<Component> rawLines = whyLines();
        List<FormattedCharSequence> lines = new ArrayList<>();
        for (Component w : rawLines) lines.addAll(ctx.font.split(w, Math.max(40, rightW - 16)));
        int fullH = 10 + lines.size() * 10;
        boolean clipped = fullH > maxH;
        int boxH = Math.min(maxH, fullH);
        fill(pose, x, y, x + rightW, y + boxH, TILE);
        outline(pose, x, y, rightW, boxH, CARD_EDGE);
        int maxRows = Math.max(1, (boxH - 8) / 10);
        int ly = y + 6;
        for (int i = 0; i < lines.size() && i < maxRows; i++) {
            if (clipped && i == maxRows - 1) {
                ctx.font.draw(pose, "…", x + 8, ly, DIM);
                break;
            }
            ctx.font.draw(pose, lines.get(i), x + 8, ly, DIM);
            ly += 10;
        }
        if (clipped) {
            ctx.hit(x, y, rightW, boxH, null, () -> rawLines);
        }
    }

    private void toolCard(PoseStack pose, int x, int y, int w, int h, String label, ItemStack stack) {
        fill(pose, x, y, x + w, y + h, TILE);
        outline(pose, x, y, w, h, CARD_EDGE);
        boolean shortCard = h < 90;
        String shownLabel = ctx.font.plainSubstrByWidth(label, Math.max(8, w - 4));
        ctx.font.draw(pose, shownLabel, x + w / 2f - ctx.font.width(shownLabel) / 2f, y + (shortCard ? 4 : 6), DIM);
        int maxSlot = shortCard ? 32 : 44;
        int slotSize = w < maxSlot + 8 ? Math.max(22, w - 8) : maxSlot;
        float scale = slotSize < 44 ? Math.max(1f, (slotSize - 4) / 16f) : 2f;
        int itemPx = Math.round(16 * scale);
        int itemPad = (slotSize - itemPx) / 2;
        int sx = x + (w - slotSize) / 2;
        int sy = y + (shortCard ? 15 + (32 - slotSize) / 2 : 18 + (44 - slotSize) / 2);
        slot(pose, sx, sy, slotSize, false);
        if (!stack.isEmpty()) {
            bigItem(ctx.items, stack, sx + itemPad, sy + itemPad, scale);
            String name = stack.getHoverName().getString();
            String shown = ctx.font.plainSubstrByWidth(name, Math.max(8, w - 8));
            ctx.font.draw(pose, shown, x + w / 2f - ctx.font.width(shown) / 2f, y + (shortCard ? 51 : 68), WHITE);
            ctx.hits.add(new HitArea(sx, sy, slotSize, slotSize, null, null, stack));
        }
        String hover = ctx.font.plainSubstrByWidth(I18n.get("gui.vhtoolforge.preview.hover"), Math.max(8, w - 4));
        ctx.font.draw(pose, hover, x + w / 2f - ctx.font.width(hover) / 2f, y + (shortCard ? 61 : 79), HOVER_HINT);
    }

    private void statBox(PoseStack pose, int x, int y, int w, int h, String big, String small) {
        fill(pose, x, y, x + w, y + h, TILE);
        outline(pose, x, y, w, h, CARD_EDGE);
        float scale = 1.5f;
        int bw = ctx.font.width(big);
        if (bw > 0 && bw * scale > w - 8) {
            scale = Math.max(0.5f, (w - 8) / (float) bw);
        }
        pose.pushPose();
        pose.translate(x + 4, y + 4, 0);
        pose.scale(scale, scale, 1);
        ctx.font.draw(pose, big, 0, 0, WHITE);
        pose.popPose();
        ctx.font.draw(pose, ctx.font.plainSubstrByWidth(small, Math.max(8, w - 8)), x + 4, y + h - 11, DIM);
    }
}
