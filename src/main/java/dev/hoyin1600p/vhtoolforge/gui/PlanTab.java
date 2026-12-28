package dev.hoyin1600p.vhtoolforge.gui;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.hoyin1600p.vhtoolforge.collect.Backpacks;
import dev.hoyin1600p.vhtoolforge.data.Store;
import dev.hoyin1600p.vhtoolforge.model.Jewel;
import dev.hoyin1600p.vhtoolforge.model.Source;
import dev.hoyin1600p.vhtoolforge.solve.Solver;
import dev.hoyin1600p.vhtoolforge.util.Text;
import net.minecraft.ChatFormatting;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static dev.hoyin1600p.vhtoolforge.gui.GuiDraw.button;
import static dev.hoyin1600p.vhtoolforge.gui.GuiDraw.outline;
import static dev.hoyin1600p.vhtoolforge.gui.GuiDraw.slot;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.BACKPACK_SELECTED;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.BAD;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.CARD_EDGE;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.DIM;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.DISABLED;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.EDGE;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.GOOD;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.NOTE;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.PART;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.ROW;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.SHADE_COLLECTED;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.TEXT;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.TILE;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.WHITE;
import static net.minecraft.client.gui.GuiComponent.fill;

/** The Plan tab: the chosen jewels grouped by where they are, and the target backpack column. */
final class PlanTab {
    private static final String GROUP_UNIQUE = "unique";
    private static final String GROUP_CRAFT = "craft";
    private static final String GROUP_GONE = "gone";

    private final UiContext ctx;
    private int backpackOffset;
    private long confirmForeignUnlockUntil;

    PlanTab(UiContext ctx) {
        this.ctx = ctx;
    }

    private List<Jewel> planList() {
        if (ctx.store.plan != null) return ctx.store.plan;
        Solver.Result result = ctx.solve.result();
        return result == null ? List.of() : result.selected;
    }

    // ---------------------------------------------------------------- groups

    void render(PoseStack pose) {
        int top = ctx.contentTop - ctx.scrollOf(Tab.PLAN);
        int x = ctx.leftX;
        int y = top;
        if (ctx.store.plan != null && !ctx.store.isPlanOwnedBy(Store.activePlayerUuid())) {
            String key = Text.foreignPlanKey(ctx.store.planOwnerUuid);
            TranslatableComponent notice = new TranslatableComponent(key);
            if ("gui.vhtoolforge.plan.other_account".equals(key)) {
                notice.withStyle(ChatFormatting.YELLOW);
            }
            int maxW = Math.max(40, ctx.leftW - 12);
            for (FormattedCharSequence l : ctx.font.split(notice, maxW)) {
                ctx.font.draw(pose, l, x + 6, y + 4, WHITE);
                y += 10;
            }
            y += 6;
        }
        List<Jewel> plan = planList();
        if (plan.isEmpty()) {
            y += 8;
            Component empty = new TranslatableComponent("gui.vhtoolforge.plan.empty");
            for (FormattedCharSequence l : ctx.font.split(empty, Math.max(40, ctx.leftW - 12))) {
                ctx.font.draw(pose, l, x + 6, y, DIM);
                y += 10;
            }
            ctx.contentHeight = Math.max(30, y - top + 6);
            return;
        }
        for (Map.Entry<String, List<Jewel>> e : groupByOrigin(plan).entrySet()) {
            List<Jewel> js = e.getValue();
            if (js.isEmpty()) continue;
            y += drawGroup(pose, e.getKey(), js, y) + 6;
        }
        ctx.contentHeight = y - top;
    }

    /** Jewels by origin: each scanned storage in order, then unique, craft and gone (storage forgotten). */
    private Map<String, List<Jewel>> groupByOrigin(List<Jewel> plan) {
        Map<String, List<Jewel>> groups = new LinkedHashMap<>();
        for (Source src : ctx.store.sources) groups.put(src.key, new ArrayList<>());
        groups.put(GROUP_UNIQUE, new ArrayList<>());
        groups.put(GROUP_CRAFT, new ArrayList<>());
        groups.put(GROUP_GONE, new ArrayList<>());
        for (Jewel j : plan) {
            String g = j.kind == Jewel.Kind.CRAFT ? GROUP_CRAFT
                    : j.kind == Jewel.Kind.UNIQUE_TICKED ? GROUP_UNIQUE
                    : groups.containsKey(j.sourceKey) ? j.sourceKey : GROUP_GONE;
            groups.get(g).add(j);
        }
        return groups;
    }

    private record GroupTitle(String title, String sub) {}

    private GroupTitle groupTitle(String key) {
        return switch (key) {
            case GROUP_UNIQUE -> new GroupTitle(
                    I18n.get("gui.vhtoolforge.plan.group_unique"),
                    I18n.get("gui.vhtoolforge.plan.group_unique_sub"));
            case GROUP_CRAFT -> new GroupTitle(
                    I18n.get("gui.vhtoolforge.plan.group_craft"),
                    I18n.get("gui.vhtoolforge.plan.group_craft_sub"));
            case GROUP_GONE -> new GroupTitle(I18n.get("gui.vhtoolforge.plan.group_gone"), "");
            default -> {
                Source src = ctx.store.source(key);
                yield new GroupTitle(src.label,
                        I18n.get("gui.vhtoolforge.plan.group_source_sub", src.kindName(), src.where()));
            }
        };
    }

    private record GroupHeader(GroupTitle title, String cnt, int cntW, int availTitle,
                               boolean inlineSub, boolean twoLineHeader, int headerH, int cntColor) {}

    /** Draws one group's panel at {@code y} and returns the panel height. */
    private int drawGroup(PoseStack pose, String key, List<Jewel> js, int y) {
        int x = ctx.leftX;
        int leftW = ctx.leftW;
        int perRow = Math.max(1, (leftW - 20) / 20);
        GroupHeader header = buildGroupHeader(key, js, leftW);
        int rows = (js.size() + perRow - 1) / perRow;
        int gh = header.headerH() + rows * 20 + 6;
        if (y + gh <= ctx.contentTop || y >= ctx.contentBottom) return gh;

        fill(pose, x, y, x + leftW, y + gh, TILE);
        outline(pose, x, y, leftW, gh, CARD_EDGE);

        if (y + header.headerH() > ctx.contentTop && y < ctx.contentBottom) {
            drawGroupHeader(pose, header, x, y);
        }
        drawGroupSlots(pose, js, x, y + header.headerH(), rows, perRow);
        return gh;
    }

    private GroupHeader buildGroupHeader(String key, List<Jewel> js, int leftW) {
        GroupTitle title = groupTitle(key);
        long done = js.stream().filter(j -> ctx.store.collected.contains(j.id)).count();
        long uncertain = js.stream().filter(j -> ctx.store.uncertainCollected.contains(j.id)).count();
        String cnt = key.equals(GROUP_CRAFT) || key.equals(GROUP_UNIQUE)
                ? js.size() + " " + Text.jewels(js.size())
                : uncertain > 0 ? I18n.get("gui.vhtoolforge.plan.in_backpack_uncertain", done, js.size(), uncertain)
                : I18n.get("gui.vhtoolforge.plan.in_backpack", done, js.size());
        int cntW = ctx.font.width(cnt);
        int availTitle = Math.max(20, leftW - 16 - cntW - 8);
        int fullTitleW = ctx.font.width(title.title());
        int subW = title.sub().isEmpty() ? 0 : ctx.font.width(title.sub());
        boolean inlineSub = !title.sub().isEmpty() && fullTitleW + 6 + subW <= availTitle;
        boolean twoLineHeader = !title.sub().isEmpty() && !inlineSub;
        int headerH = twoLineHeader ? 31 : 22;
        int cntColor = uncertain > 0 ? PART : (done == js.size() && done > 0 ? GOOD : DIM);
        return new GroupHeader(title, cnt, cntW, availTitle, inlineSub, twoLineHeader, headerH, cntColor);
    }

    private void drawGroupHeader(PoseStack pose, GroupHeader header, int x, int y) {
        int leftW = ctx.leftW;
        int titleX = x + 8;
        GroupTitle title = header.title();
        String shownTitle = GuiDraw.ellipsize(ctx.font, title.title(), header.availTitle());
        ctx.font.draw(pose, shownTitle, titleX, y + 7, WHITE);
        ctx.font.draw(pose, header.cnt(), x + leftW - 8 - header.cntW(), y + 7, header.cntColor());

        boolean truncated = !shownTitle.equals(title.title());
        if (header.inlineSub()) {
            ctx.font.draw(pose, title.sub(), titleX + ctx.font.width(shownTitle) + 6, y + 7, NOTE);
        } else if (header.twoLineHeader()) {
            String shownSub = GuiDraw.ellipsize(ctx.font, title.sub(), Math.max(20, leftW - 16));
            if (!shownSub.equals(title.sub())) truncated = true;
            ctx.font.draw(pose, shownSub, titleX, y + 17, NOTE);
        }
        if (truncated) {
            List<Component> tip = new ArrayList<>();
            tip.add(new TextComponent(title.title()).withStyle(ChatFormatting.WHITE));
            if (!title.sub().isEmpty()) tip.add(new TextComponent(title.sub()).withStyle(ChatFormatting.GRAY));
            ctx.hit(x, y, leftW, header.headerH(), null, () -> tip);
        }
    }

    private void drawGroupSlots(PoseStack pose, List<Jewel> js, int x, int gy, int rows, int perRow) {
        int firstRow = Math.max(0, (ctx.contentTop - gy) / 20);
        int lastRow = Math.min(rows - 1, (ctx.contentBottom - 1 - gy) / 20);
        for (int r = firstRow; r <= lastRow; r++) {
            int ry = gy + r * 20;
            if (ry + 18 <= ctx.contentTop || ry >= ctx.contentBottom) continue;
            int start = r * perRow;
            int end = Math.min(js.size(), start + perRow);
            for (int k = start; k < end; k++) {
                drawJewelSlot(pose, js.get(k), x + 8 + (k - start) * 20, ry);
            }
        }
    }

    private void drawJewelSlot(PoseStack pose, Jewel j, int jx, int jy) {
        slot(pose, jx, jy, 18, false);
        ItemStack st = ctx.stacks.jewel(j);
        ctx.items.renderAndDecorateFakeItem(st, jx + 1, jy + 1);
        pose.pushPose();
        pose.translate(0, 0, 300);
        pose.scale(0.5f, 0.5f, 1);
        String sizeLabel = j.size < 0 ? "+" + (-j.size) : String.valueOf(j.size);
        ctx.font.drawShadow(pose, sizeLabel, (jx + 2) * 2, (jy + 1) * 2, j.size < 0 ? GOOD : WHITE);
        pose.popPose();
        if (ctx.store.collected.contains(j.id)) {
            fill(pose, jx + 1, jy + 1, jx + 17, jy + 17, SHADE_COLLECTED);
            pose.pushPose();
            pose.translate(0, 0, 300);
            ctx.font.drawShadow(pose, "✔", jx + 10, jy + 9, GOOD);
            pose.popPose();
        } else if (ctx.store.uncertainCollected.contains(j.id)) {
            fill(pose, jx + 1, jy + 1, jx + 17, jy + 17, SHADE_COLLECTED);
            pose.pushPose();
            pose.translate(0, 0, 300);
            ctx.font.drawShadow(pose, "?", jx + 11, jy + 9, PART);
            pose.popPose();
        }
        ctx.hit(jx, jy, 18, 18, null, () -> jewelTooltip(j, st));
    }

    private List<Component> jewelTooltip(Jewel j, ItemStack st) {
        List<Component> tip = new ArrayList<>(st.getTooltipLines(ctx.minecraft.player, TooltipFlag.Default.NORMAL));
        if (j.kind == Jewel.Kind.CRAFT) {
            tip.add(new TranslatableComponent("tooltip.vhtoolforge.jewel_craft").withStyle(ChatFormatting.GRAY));
            tip.add(new TextComponent(j.craftCost == null ? "?" : j.craftCost).withStyle(ChatFormatting.YELLOW));
        } else if (j.kind == Jewel.Kind.UNIQUE_TICKED) {
            for (String extra : j.extras) tip.add(new TextComponent(extra).withStyle(ChatFormatting.GRAY));
            tip.add(new TranslatableComponent("tooltip.vhtoolforge.jewel_unique").withStyle(ChatFormatting.GRAY));
            if (j.overMaxLevel) {
                tip.add(new TranslatableComponent("tooltip.vhtoolforge.jewel_unique_over_level")
                        .withStyle(ChatFormatting.YELLOW));
            }
        } else {
            Source src = ctx.store.source(j.sourceKey);
            if (src != null) {
                tip.add(new TranslatableComponent("tooltip.vhtoolforge.jewel_in", src.label, src.where())
                        .withStyle(ChatFormatting.GRAY));
            }
            if (ctx.store.collected.contains(j.id)) {
                tip.add(new TranslatableComponent("tooltip.vhtoolforge.jewel_in_backpack")
                        .withStyle(ChatFormatting.GREEN));
            } else if (ctx.store.uncertainCollected.contains(j.id)) {
                tip.add(new TranslatableComponent("tooltip.vhtoolforge.jewel_uncertain")
                        .withStyle(ChatFormatting.GOLD));
            }
        }
        return tip;
    }

    // ---------------------------------------------------------------- backpack column

    void renderBackpackColumn(PoseStack pose, int mx, int my) {
        int x = ctx.rightX;
        int y = ctx.contentTop;
        int h = Math.max(72, Math.min(ctx.contentBottom - ctx.contentTop, ctx.height - ctx.contentTop - 8));
        fill(pose, x, y, x + ctx.rightW, y + h, TILE);
        outline(pose, x, y, ctx.rightW, h, CARD_EDGE);

        int lockY = y + h - 24;
        int listTop = y + 20;
        List<FormattedCharSequence> stepLines = collectStepLines();
        int stepsH = stepLines.size() * 10;
        int avail = lockY - 4 - listTop;
        int stepsY;
        int listBottom;
        if (avail >= 22 + 6 + stepsH) {
            stepsY = lockY - 6 - stepsH;
            listBottom = stepsY - 6;
        } else {
            listBottom = listTop + Math.max(20, avail);
            stepsY = listBottom + 4;
        }

        int maxStepsY = lockY - 4;
        boolean stepsHidden = stepsY + 9 > maxStepsY || (stepsY + stepLines.size() * 10 - 1 > maxStepsY);
        int helpReserve = stepsHidden ? 14 : 0;
        drawBackpackChoices(pose, mx, my, x, y, listTop, listBottom, helpReserve);
        for (FormattedCharSequence l : stepLines) {
            if (stepsY + 9 > maxStepsY) break;
            ctx.font.draw(pose, l, x + 8, stepsY, DIM);
            stepsY += 10;
        }
        if (stepsHidden) {
            int hx = x + ctx.rightW - 17;
            int hy = y + 6;
            List<Backpacks.Found> all = Backpacks.all();
            int maxVisible = Math.max(1, (listBottom - listTop) / 22);
            if (all.size() > maxVisible) {
                int downX = x + ctx.rightW - 20;
                int upX = downX - 16;
                String range = (backpackOffset + 1) + "-"
                        + Math.min(all.size(), backpackOffset + maxVisible) + "/" + all.size();
                hx = upX - 4 - ctx.font.width(range) - 14;
            }
            fill(pose, hx, hy, hx + 11, hy + 11, ROW);
            outline(pose, hx, hy, 11, 11, CARD_EDGE);
            ctx.font.draw(pose, "?", hx + 3, hy + 2, DIM);
            ctx.hit(hx, hy, 11, 11, null, () -> List.of(
                    new TranslatableComponent("gui.vhtoolforge.plan.step_1"),
                    new TranslatableComponent("gui.vhtoolforge.plan.step_2"),
                    new TranslatableComponent("gui.vhtoolforge.plan.step_3"),
                    new TranslatableComponent("gui.vhtoolforge.plan.step_4")));
        }
        drawLockButton(pose, mx, my, x, lockY);
    }

    private List<FormattedCharSequence> collectStepLines() {
        List<FormattedCharSequence> lines = new ArrayList<>();
        String[] steps = {
                "gui.vhtoolforge.plan.step_1",
                "gui.vhtoolforge.plan.step_2",
                "gui.vhtoolforge.plan.step_3",
                "gui.vhtoolforge.plan.step_4"};
        for (String st : steps) {
            lines.addAll(ctx.font.split(new TranslatableComponent(st), Math.max(40, ctx.rightW - 16)));
        }
        return lines;
    }

    /** The backpacks the player can pick, paged cleanly inside [listTop, listBottom]. */
    private void drawBackpackChoices(PoseStack pose, int mx, int my, int x, int panelY,
                                     int listTop, int listBottom, int helpReserve) {
        int rightW = ctx.rightW;
        int by = listTop;
        String heading = I18n.get("gui.vhtoolforge.plan.backpack_title");
        List<Backpacks.Found> all = Backpacks.all();
        Backpacks.Found chosen = Backpacks.chosen(ctx.s);
        if (all.isEmpty()) {
            String shownHeading = GuiDraw.ellipsize(ctx.font, heading, Math.max(16, rightW - 16 - helpReserve));
            ctx.font.draw(pose, shownHeading, x + 8, panelY + 7, DIM);
            Component none = new TranslatableComponent("gui.vhtoolforge.plan.no_backpack");
            for (FormattedCharSequence l : ctx.font.split(none, Math.max(40, rightW - 16))) {
                if (by + 9 > listBottom) break;
                ctx.font.draw(pose, l, x + 8, by, BAD);
                by += 10;
            }
            return;
        }
        int maxVisible = Math.max(1, (listBottom - listTop) / 22);
        int maxOffset = Math.max(0, all.size() - maxVisible);
        backpackOffset = Math.max(0, Math.min(backpackOffset, maxOffset));
        int pagerW = 0;
        if (maxOffset > 0) {
            pagerW = drawPager(pose, mx, my, x, panelY, all.size(), maxVisible, maxOffset);
        }
        int headingMax = Math.max(16, rightW - 16 - (pagerW > 0 ? pagerW + 4 : 0) - helpReserve);
        ctx.font.draw(pose, GuiDraw.ellipsize(ctx.font, heading, headingMax), x + 8, panelY + 7, DIM);
        int end = Math.min(all.size(), backpackOffset + maxVisible);
        for (int i = backpackOffset; i < end; i++) {
            Backpacks.Found f = all.get(i);
            boolean sel = chosen != null && chosen.slot() == f.slot();
            fill(pose, x + 6, by, x + rightW - 6, by + 20, sel ? BACKPACK_SELECTED : ROW);
            outline(pose, x + 6, by, rightW - 12, 20, sel ? GOOD : CARD_EDGE);
            ctx.items.renderAndDecorateFakeItem(f.stack(), x + 9, by + 2);
            String label = I18n.get("gui.vhtoolforge.plan.backpack_label",
                    f.stack().getHoverName().getString(), Backpacks.slotName(f.slot()));
            String shown = ctx.font.plainSubstrByWidth(label, Math.max(20, rightW - 40));
            ctx.font.draw(pose, shown, x + 28, by + 6, sel ? WHITE : TEXT);
            ctx.hit(x + 6, by, rightW - 12, 20, () -> {
                Backpacks.choose(ctx.s, f);
                ctx.changed();
            }, () -> List.of(
                    new TextComponent(label).withStyle(ChatFormatting.WHITE),
                    new TranslatableComponent("tooltip.vhtoolforge.choose_backpack").withStyle(ChatFormatting.GRAY)));
            by += 22;
        }
    }

    private int drawPager(PoseStack pose, int mx, int my, int x, int panelY, int total, int maxVisible, int maxOffset) {
        int downX = x + ctx.rightW - 20;
        int upX = downX - 16;
        int py = panelY + 6;
        String range = (backpackOffset + 1) + "-" + Math.min(total, backpackOffset + maxVisible) + "/" + total;
        int rangeW = ctx.font.width(range);
        ctx.font.draw(pose, range, upX - 4 - rangeW, panelY + 8, NOTE);
        if (backpackOffset > 0) {
            button(ctx.font, pose, upX, py, 14, 12, "▲", mx, my);
            ctx.hit(upX, py, 14, 12, () -> backpackOffset = Math.max(0, backpackOffset - 1), null);
        } else {
            fill(pose, upX, py, upX + 14, py + 12, TILE);
            ctx.font.draw(pose, "▲", upX + 4, py + 2, DISABLED);
        }
        if (backpackOffset < maxOffset) {
            button(ctx.font, pose, downX, py, 14, 12, "▼", mx, my);
            ctx.hit(downX, py, 14, 12, () -> backpackOffset = Math.min(maxOffset, backpackOffset + 1), null);
        } else {
            fill(pose, downX, py, downX + 14, py + 12, TILE);
            ctx.font.draw(pose, "▼", downX + 4, py + 2, DISABLED);
        }
        return (x + ctx.rightW - 6) - (upX - 4 - rangeW);
    }

    private void drawLockButton(PoseStack pose, int mx, int my, int x, int by) {
        if (ctx.store.plan != null) {
            drawLockedUnlockButton(pose, mx, my, x, by);
            return;
        }
        confirmForeignUnlockUntil = 0L;
        drawUnlockedLockButton(pose, mx, my, x, by);
    }

    private void drawLockedUnlockButton(PoseStack pose, int mx, int my, int x, int by) {
        String unlockLabel = I18n.get("gui.vhtoolforge.plan.unlock");
        if (ctx.store.planOwnerUuid != null && !ctx.store.isPlanOwnedBy(Store.activePlayerUuid())) {
            boolean armed = System.currentTimeMillis() < confirmForeignUnlockUntil;
            String shown = armed
                    ? GuiDraw.ellipsize(ctx.font,
                            I18n.get("gui.vhtoolforge.plan.confirm_foreign_unlock"),
                            Math.max(20, ctx.rightW - 22))
                    : unlockLabel;
            button(ctx.font, pose, x + 8, by, ctx.rightW - 16, 20, shown, mx, my);
            ctx.hit(x + 8, by, ctx.rightW - 16, 20, () -> {
                if (System.currentTimeMillis() < confirmForeignUnlockUntil) {
                    confirmForeignUnlockUntil = 0L;
                    ctx.store.unlockPlan();
                    ctx.changed();
                } else {
                    confirmForeignUnlockUntil = System.currentTimeMillis() + 5000L;
                }
            }, () -> List.of(
                    new TranslatableComponent("gui.vhtoolforge.plan.other_account")
                            .withStyle(ChatFormatting.YELLOW),
                    new TranslatableComponent(System.currentTimeMillis() < confirmForeignUnlockUntil
                            ? "gui.vhtoolforge.plan.confirm_foreign_unlock"
                            : "gui.vhtoolforge.plan.foreign_unlock_hint").withStyle(ChatFormatting.YELLOW)));
            return;
        }
        confirmForeignUnlockUntil = 0L;
        button(ctx.font, pose, x + 8, by, ctx.rightW - 16, 20, unlockLabel, mx, my);
        ctx.hit(x + 8, by, ctx.rightW - 16, 20, () -> {
            ctx.store.unlockPlan();
            ctx.changed();
        }, () -> List.of(new TranslatableComponent("tooltip.vhtoolforge.unlock_plan")));
    }

    private void drawUnlockedLockButton(PoseStack pose, int mx, int my, int x, int by) {
        String lockLabel = I18n.get("gui.vhtoolforge.plan.lock");
        Solver.Result result = ctx.solve.result();
        boolean canLock = ctx.solve.isUpToDate()
                && ctx.solve.isPreviewValid()
                && result != null
                && !result.selected.isEmpty()
                && !result.over
                && result.missing.isEmpty()
                && ctx.solve.refusedCount() == 0;
        if (!canLock) {
            fill(pose, x + 8, by, x + ctx.rightW - 8, by + 20, EDGE);
            fill(pose, x + 9, by + 1, x + ctx.rightW - 9, by + 19, TILE);
            ctx.font.draw(pose, lockLabel, x + ctx.rightW / 2f - ctx.font.width(lockLabel) / 2f, by + 6, DISABLED);
            String tipKey = lockDisabledTipKey(result);
            ctx.hit(x + 8, by, ctx.rightW - 16, 20, null,
                    () -> List.of(new TranslatableComponent(tipKey).withStyle(ChatFormatting.YELLOW)));
            return;
        }
        button(ctx.font, pose, x + 8, by, ctx.rightW - 16, 20, lockLabel, mx, my);
        ctx.hit(x + 8, by, ctx.rightW - 16, 20, () -> ctx.store.lockPlan(result.selected),
                () -> List.of(new TranslatableComponent("tooltip.vhtoolforge.lock_plan")));
    }

    private String lockDisabledTipKey(Solver.Result result) {
        if (!ctx.solve.isUpToDate() || result == null) return "tooltip.vhtoolforge.lock_not_ready";
        if (!ctx.solve.isPreviewValid()) return "tooltip.vhtoolforge.lock_preview_failed";
        if (result.over) return "tooltip.vhtoolforge.lock_over_capacity";
        if (!result.missing.isEmpty()) return "tooltip.vhtoolforge.lock_missing_flags";
        if (result.selected.isEmpty()) return "tooltip.vhtoolforge.lock_empty";
        return "tooltip.vhtoolforge.lock_refused";
    }
}
