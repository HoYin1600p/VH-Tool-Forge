package dev.hoyin1600p.vhtoolforge.gui;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.hoyin1600p.vhtoolforge.model.Craft;
import dev.hoyin1600p.vhtoolforge.model.Jewel;
import dev.hoyin1600p.vhtoolforge.model.Settings;
import dev.hoyin1600p.vhtoolforge.pack.PackConfig;
import dev.hoyin1600p.vhtoolforge.plan.Planner;
import dev.hoyin1600p.vhtoolforge.solve.Solver;
import dev.hoyin1600p.vhtoolforge.stat.StatIds;
import dev.hoyin1600p.vhtoolforge.stat.Stats;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static dev.hoyin1600p.vhtoolforge.gui.Format.parseDouble;
import static dev.hoyin1600p.vhtoolforge.gui.Format.parseInt;
import static dev.hoyin1600p.vhtoolforge.gui.Format.trim;
import static dev.hoyin1600p.vhtoolforge.gui.GuiDraw.bigItem;
import static dev.hoyin1600p.vhtoolforge.gui.GuiDraw.checkbox;
import static dev.hoyin1600p.vhtoolforge.gui.GuiDraw.header;
import static dev.hoyin1600p.vhtoolforge.gui.GuiDraw.outline;
import static dev.hoyin1600p.vhtoolforge.gui.GuiDraw.slot;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.BAD;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.BLACK;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.CARD_EDGE;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.CRAFT;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.DIM;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.DISABLED;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.FLAG_OFF;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.FOOTNOTE;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.GOLD;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.GOOD;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.HOVER_HINT;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.NOTE;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.PART;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.RANK_EDGE_SET;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.RESULT_IDLE;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.ROW;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.ROW_HOVER;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.SHADE_HEAVY;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.SIZE_FIXED;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.TILE;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.TILE_ON;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.TRACK;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.UNIQUE;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.UNIQUE_OFF;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.WHITE;
import static net.minecraft.client.gui.GuiComponent.fill;

/**
 * The Targets tab: number targets with priorities and results, yes/no stat tiles, unique jewels,
 * and on the right the two tool previews with the plain-language summary.
 */
final class TargetsTab {
    private final UiContext ctx;
    private final PriorityDropdown dropdown;

    TargetsTab(UiContext ctx, PriorityDropdown dropdown) {
        this.ctx = ctx;
        this.dropdown = dropdown;
    }

    private record NumCols(int inputX, int inputW, int rankX, int rankW, int resultX, int resultTextW) {}

    private NumCols numCols() {
        int x = ctx.leftX;
        if (ctx.leftW >= 340) {
            int inputX = x + 158;
            int rankX = inputX + 52;
            return new NumCols(inputX, 46, rankX, 30, rankX + 38, 50);
        }
        if (ctx.leftW < 220) {
            int inputW = 30;
            int rankW = 26;
            int resultW = 34;
            int resultX = x + ctx.leftW - 4 - resultW;
            int rankX = resultX - 2 - rankW;
            int inputX = rankX - 2 - inputW;
            return new NumCols(inputX, inputW, rankX, rankW, resultX, resultW);
        }
        int inputW = ctx.leftW >= 270 ? 40 : 36;
        int resultW = ctx.leftW >= 290 ? 78 : ctx.leftW >= 250 ? 58 : 44;
        int resultX = x + ctx.leftW - 6 - resultW;
        int rankX = resultX - 4 - 30;
        int inputX = rankX - 4 - inputW;
        int resultTextW = Math.min(44, resultW);
        return new NumCols(inputX, inputW, rankX, 30, resultX, resultTextW);
    }

    private boolean showCraftRow() {
        return !ctx.pack.numCrafts.isEmpty() || ctx.pack.crafts.containsKey(StatIds.SOULBOUND);
    }

    private static boolean showFlag(Stats.Flag f, Settings s) {
        if (f.baseOnly() && !Planner.hammer(s)) return false;
        if (StatIds.LOOTER_AFFINITY.equals(f.id()) && !ToolStacks.supportsLooterAffinity()) return false;
        return true;
    }

    // ---------------------------------------------------------------- widgets

    /** The text boxes inside the scrolling list, in list order. */
    List<Placed> buildWidgets() {
        Settings s = ctx.s;
        List<Placed> out = new ArrayList<>();
        int y = 14;
        NumCols cols = numCols();
        for (Stats.Num n : Stats.NUMS) {
            boolean off = n.hammerOnly() && !Planner.hammer(s);
            Settings.Target t = s.targets.get(n.id());
            String val = t == null || t.value == null ? ""
                    : Format.exactDecimal(n.toTyped(t.value), NumberBox.MAX_LENGTH);
            Consumer<String> onChange = v -> {
                Double d = parseDouble(v);
                s.target(n.id()).value = d == null || d <= 0 ? null : n.fromTyped(d);
                ctx.changed();
            };
            EditBox box = n.format() == Stats.Format.INT
                    ? NumberBox.createInt(ctx.font, cols.inputX(), 0, cols.inputW(), val, onChange)
                    : NumberBox.create(ctx.font, cols.inputX(), 0, cols.inputW(), val, onChange);
            box.setEditable(!off);
            out.add(new Placed(box, y + 2));
            y += 20;
        }
        if (showCraftRow()) y += 18;
        y += 18;
        y += flagGridHeight();
        y += 18;
        for (PackConfig.UniqueJewel u : ctx.pack.uniques) {
            if (u.sizeKnown() && !u.size().fixed()) {
                Settings.UniqueChoice c = s.uniques.get(u.key());
                int rawSize = c != null && c.size != null ? u.size().clamp(c.size) : u.size().min();
                out.add(new Placed(uniqueSizeBox(u, s, rawSize), y + 3));
            }
            y += 22;
        }
        return out;
    }

    private EditBox uniqueSizeBox(PackConfig.UniqueJewel u, Settings s, int rawSize) {
        PackConfig.SizeRange sr = u.size();
        boolean addsCap = sr.addsCapacity();
        String initial = String.valueOf(addsCap ? -rawSize : rawSize);
        String regex = addsCap || sr.min() >= 0 ? "[0-9]*" : "-?[0-9]*";
        return NumberBox.create(ctx.font, sizeBoxX(u), 0, 30, initial, regex, v -> {
            Integer n = parseInt(v);
            s.unique(u.key()).size = n == null ? null : (addsCap ? -n : n);
            ctx.changed();
        }, cur -> {
            Integer parsed = parseInt(cur);
            int raw = parsed == null ? sr.min() : (addsCap ? -parsed : parsed);
            int snapped = sr.clamp(raw);
            String shown = String.valueOf(addsCap ? -snapped : snapped);
            if (shown.equals(cur)) {
                Settings.UniqueChoice choice = s.unique(u.key());
                if (!Integer.valueOf(snapped).equals(choice.size)) {
                    choice.size = snapped;
                    ctx.changed();
                }
            }
            return shown;
        });
    }

    /** Unique row, right side: [Size/+Cap][box][range]. */
    private int sizeBoxX(PackConfig.UniqueJewel u) {
        return ctx.leftX + ctx.leftW - 8 - ctx.font.width(uniqueRangeText(u.size())) - 6 - 30;
    }

    private static String uniqueRangeText(PackConfig.SizeRange sr) {
        if (sr.addsCapacity()) {
            return sr.fixed() ? I18n.get("gui.vhtoolforge.targets.cap_fixed", -sr.min())
                    : (-sr.max()) + "-" + (-sr.min());
        }
        if (sr.fixed()) return I18n.get("gui.vhtoolforge.targets.size_fixed", sr.min());
        if (sr.min() < 0) return sr.min() + " to " + sr.max();
        return sr.min() + "-" + sr.max();
    }

    private int flagCols() {
        return Math.max(1, (ctx.leftW - 16) / 124);
    }

    private int flagGridHeight() {
        int n = 0;
        for (Stats.Flag f : Stats.FLAGS) if (showFlag(f, ctx.s)) n++;
        return ((n + flagCols() - 1) / flagCols()) * 22;
    }

    // ---------------------------------------------------------------- list

    void render(PoseStack pose, int mx, int my) {
        int top = ctx.contentTop - ctx.scrollOf(Tab.TARGETS);
        int x = ctx.leftX;
        int y = top;
        header(ctx.font, pose, I18n.get("gui.vhtoolforge.targets.header_stats_left"),
                I18n.get("gui.vhtoolforge.targets.header_stats_right"), x, y, ctx.leftW);
        y += 14;
        Solver.Result result = ctx.solve.result();
        Solver.Input solvedInput = ctx.solve.solvedInput();
        Solver.Totals totals = result == null || solvedInput == null
                ? null : Solver.totals(solvedInput, result.selected);
        NumCols cols = numCols();
        for (Stats.Num n : Stats.NUMS) {
            drawNumRow(pose, mx, my, n, y, totals, cols);
            y += 20;
        }
        if (showCraftRow()) {
            drawCraftStatsRow(pose, y);
            y += 18;
        }

        y += 4;
        header(ctx.font, pose, I18n.get("gui.vhtoolforge.targets.header_flags_left"),
                I18n.get("gui.vhtoolforge.targets.header_flags_right"), x, y, ctx.leftW);
        y += 14;
        drawFlagGrid(pose, y, totals);
        y += flagGridHeight();

        y += 4;
        header(ctx.font, pose, I18n.get("gui.vhtoolforge.targets.header_unique_left"),
                I18n.get("gui.vhtoolforge.targets.header_unique_right"), x, y, ctx.leftW);
        y += 14;
        for (PackConfig.UniqueJewel u : ctx.pack.uniques) {
            drawUniqueRow(pose, u, y);
            y += 22;
        }
        y += 6;
        Component footnote = new TranslatableComponent("gui.vhtoolforge.targets.footnote");
        for (FormattedCharSequence l : ctx.font.split(footnote, Math.max(40, ctx.leftW - 8))) {
            ctx.font.draw(pose, l, x + 4, y, FOOTNOTE);
            y += 10;
        }
        y += 4;
        ctx.contentHeight = y - top;
    }

    private void drawCraftStatsRow(PoseStack pose, int y) {
        Settings s = ctx.s;
        int x = ctx.leftX;
        String label = I18n.get("gui.vhtoolforge.targets.craft_stats");
        fill(pose, x, y, x + ctx.leftW, y + 17, ROW);
        checkbox(pose, x + 6, y + 2, s.craftStatJewels);
        String shownCraft = ctx.font.plainSubstrByWidth(label, Math.max(20, ctx.leftW - 28));
        ctx.font.draw(pose, shownCraft, x + 22, y + 5, s.craftStatJewels ? WHITE : DIM);
        ctx.hit(x, y, ctx.leftW, 17, () -> {
            s.craftStatJewels = !s.craftStatJewels;
            ctx.changed();
        }, () -> List.of(new TranslatableComponent("tooltip.vhtoolforge.craft_stats"),
                new TranslatableComponent("tooltip.vhtoolforge.craft_stats_note").withStyle(ChatFormatting.GRAY)));
    }

    private static boolean targetMet(Stats.Num n, double have, double want) {
        if (n != null && n.format() == Stats.Format.INT) {
            return have >= want;
        }
        if (want > 0 && have <= 0) return false;
        return have + Math.max(1e-9, Math.abs(want) * 1e-6) >= want;
    }

    private void drawNumRow(PoseStack pose, int mx, int my, Stats.Num n, int y, Solver.Totals totals, NumCols cols) {
        Settings s = ctx.s;
        int x = ctx.leftX;
        boolean off = n.hammerOnly() && !Planner.hammer(s);
        boolean hover = mx >= x && mx < x + ctx.leftW && my >= y && my < y + 19
                && my >= ctx.contentTop && my < ctx.contentBottom;
        fill(pose, x, y, x + ctx.leftW, y + 19, hover ? ROW_HOVER : ROW);
        Icons.draw(pose, n.id(), x + 4, y + 2);
        int color = off ? DISABLED : BLACK | n.color();
        boolean isPercent = n.format() == Stats.Format.PERCENT;
        String name = isPercent ? n.name() + " %" : n.name();
        int nameX = x + 24;
        int maxNameEnd = cols.inputX() - 3;
        int availNameW = Math.max(10, maxNameEnd - nameX);
        boolean truncated = ctx.font.width(name) > availNameW;
        String shownName;
        if (isPercent && truncated) {
            int pctW = ctx.font.width("%") + 2;
            shownName = ctx.font.plainSubstrByWidth(n.name(), Math.max(8, availNameW - pctW));
            ctx.font.drawShadow(pose, shownName, nameX, y + 6, color);
            ctx.font.draw(pose, "%", maxNameEnd - ctx.font.width("%"), y + 6, color);
        } else {
            shownName = ctx.font.plainSubstrByWidth(name, availNameW);
            ctx.font.drawShadow(pose, shownName, nameX, y + 6, color);
        }
        String note = off ? I18n.get("gui.vhtoolforge.targets.hammer_only")
                : n.base() > 0 ? I18n.get("gui.vhtoolforge.targets.base_value", trim(Planner.base(s, n))) : "";
        int noteX = nameX + ctx.font.width(shownName) + 4;
        boolean noteShown = !note.isEmpty() && !truncated && noteX + 12 < maxNameEnd;
        if (noteShown) {
            ctx.font.draw(pose, ctx.font.plainSubstrByWidth(note, maxNameEnd - noteX), noteX, y + 6, NOTE);
        }
        if (truncated || (!note.isEmpty() && (!noteShown || noteX + ctx.font.width(note) > maxNameEnd))) {
            List<Component> tip = new ArrayList<>();
            tip.add(new TextComponent(name).withStyle(st -> st.withColor(TextColor.fromRgb(n.color()))));
            if (!note.isEmpty()) tip.add(new TextComponent(note).withStyle(ChatFormatting.GRAY));
            ctx.hit(x + 2, y, Math.max(20, maxNameEnd - x - 2), 19, null, () -> tip);
        }

        int px = cols.rankX();
        Settings.Target t = s.targets.get(n.id());
        drawRankButton(pose, n, t, px, cols.rankW(), y, off);
        if (totals != null && !off) drawNumResult(pose, n, t, cols.resultX(), cols.resultTextW(), y, totals);
    }

    /** The priority button: opens the dropdown unless the stat is switched off. */
    private void drawRankButton(PoseStack pose, Stats.Num n, Settings.Target t, int px, int rankW, int y, boolean off) {
        Integer rank = t == null ? null : t.rank;
        fill(pose, px, y + 2, px + rankW, y + 17, off ? TILE_ON : TILE);
        outline(pose, px, y + 2, rankW, 15, rank != null ? RANK_EDGE_SET : DISABLED);
        String rl = rank == null ? "-" : String.valueOf(rank);
        String text = rankW < 30 ? rl : rl + " v";
        ctx.font.draw(pose, text, px + rankW / 2f - ctx.font.width(text) / 2f, y + 6, rank != null ? GOLD : DIM);
        if (!off) {
            final int ry = y;
            ctx.hit(px, y + 2, rankW, 15, () -> dropdown.open(n.id(), px, ry + 17),
                    () -> List.of(new TranslatableComponent("tooltip.vhtoolforge.priority"),
                            new TranslatableComponent("tooltip.vhtoolforge.priority_note")
                                    .withStyle(ChatFormatting.GRAY)));
        }
    }

    /** The tool's total for this stat, with a progress bar toward the target when there is one. */
    private void drawNumResult(PoseStack pose, Stats.Num n, Settings.Target t, int rx,
                               int textW, int y, Solver.Totals totals) {
        int x = ctx.leftX;
        int rw = x + ctx.leftW - 6 - rx;
        double total = Planner.base(ctx.s, n) + totals.nums.getOrDefault(n.id(), 0.0);
        Double target = t == null ? null : t.value;
        String txt = n.format(total, false);
        int barX = rx + textW + 4;
        int barW = rw - (textW + 4);
        if (barW >= 10) fill(pose, barX, y + 7, barX + barW, y + 12, TRACK);
        if (target != null && target > 0) {
            boolean met = targetMet(n, total, target);
            double f = met ? 1.0 : Math.min(1.0, total / target);
            ctx.font.draw(pose, txt, rx + textW - ctx.font.width(txt), y + 6, met ? GOOD : PART);
            if (barW >= 10) fill(pose, barX, y + 7, barX + (int) (barW * f), y + 12, met ? GOOD : PART);
        } else {
            ctx.font.draw(pose, txt, rx + textW - ctx.font.width(txt), y + 6, RESULT_IDLE);
        }
    }

    private void drawFlagGrid(PoseStack pose, int y, Solver.Totals totals) {
        int cols = flagCols();
        int tileW = (ctx.leftW - (cols - 1) * 4) / cols;
        int i = 0;
        String base = Planner.baseFlag(ctx.s);
        for (Stats.Flag f : Stats.FLAGS) {
            if (!showFlag(f, ctx.s)) continue;
            int tx = ctx.leftX + (i % cols) * (tileW + 4);
            int ty = y + (i / cols) * 22;
            i++;
            drawFlagTile(pose, f, tx, ty, tileW, f.id().equals(base) || f.baseOnly(), totals);
        }
    }

    private record FlagStatus(String text, int color) {}

    private FlagStatus flagStatus(Stats.Flag f, boolean locked, boolean on, Solver.Totals totals) {
        Solver.Result result = ctx.solve.result();
        Solver.Input solvedInput = ctx.solve.solvedInput();
        if (locked) return new FlagStatus(I18n.get("gui.vhtoolforge.targets.flag_base"), DIM);
        if (!on || result == null) return new FlagStatus("", DIM);
        boolean have = totals != null && totals.hasFlag(f.id());
        if (have) {
            if (solvedInput != null && !result.crafts.isEmpty()) {
                List<Jewel> nonCrafted = new ArrayList<>(result.selected.size());
                for (Jewel j : result.selected) {
                    if (j.kind != Jewel.Kind.CRAFT) nonCrafted.add(j);
                }
                Solver.Totals nonCraftedTotals = Solver.totals(solvedInput, nonCrafted);
                if (!nonCraftedTotals.hasFlag(f.id())) {
                    return new FlagStatus(I18n.get("gui.vhtoolforge.targets.flag_craft"), CRAFT);
                }
            }
            return new FlagStatus("✔", GOOD);
        }
        if (f.niceToHave()) return new FlagStatus(I18n.get("gui.vhtoolforge.targets.flag_skipped"), DIM);
        return new FlagStatus("✘", BAD);
    }

    private void drawFlagTile(PoseStack pose, Stats.Flag f, int tx, int ty, int tileW,
                              boolean locked, Solver.Totals totals) {
        Settings s = ctx.s;
        boolean on = locked || s.flags.contains(f.id());
        int fc = BLACK | f.color();
        fill(pose, tx, ty, tx + tileW, ty + 20, on ? TILE_ON : TILE);
        outline(pose, tx, ty, tileW, 20, on ? fc : CARD_EDGE);
        Icons.draw(pose, f.id(), tx + 3, ty + 2);
        if (!on) fill(pose, tx + 3, ty + 2, tx + 19, ty + 18, SHADE_HEAVY);
        ctx.font.drawShadow(pose, f.name(), tx + 22, ty + 6, on ? fc : FLAG_OFF);
        FlagStatus st = flagStatus(f, locked, on, totals);
        if (!st.text().isEmpty()) {
            ctx.font.draw(pose, st.text(), tx + tileW - 4 - ctx.font.width(st.text()), ty + 6, st.color());
        }
        if (!locked) {
            List<Component> tip = new ArrayList<>();
            tip.add(new TextComponent(f.name()).withStyle(st2 -> st2.withColor(TextColor.fromRgb(f.color()))));
            String modeKey = f.niceToHave() ? "tooltip.vhtoolforge.flag_nice" : "tooltip.vhtoolforge.flag_must";
            tip.add(new TranslatableComponent(modeKey).withStyle(ChatFormatting.GRAY));
            Craft c = ctx.pack.crafts.get(f.id());
            if (c != null) {
                tip.add(new TranslatableComponent("tooltip.vhtoolforge.flag_craft", c.size())
                        .withStyle(ChatFormatting.DARK_GRAY));
            }
            ctx.hit(tx, ty, tileW, 20, () -> {
                if (!s.flags.remove(f.id())) s.flags.add(f.id());
                ctx.changed();
            }, () -> tip);
        }
    }

    private void drawUniqueRow(PoseStack pose, PackConfig.UniqueJewel u, int y) {
        Settings s = ctx.s;
        int x = ctx.leftX;
        int leftW = ctx.leftW;
        Settings.UniqueChoice c = s.uniques.get(u.key());
        boolean known = u.sizeKnown();
        boolean on = known && c != null && c.on;
        fill(pose, x, y, x + leftW, y + 21, ROW);
        checkbox(pose, x + 4, y + 4, on);
        if (!known) fill(pose, x + 4, y + 4, x + 16, y + 16, SHADE_HEAVY);
        Jewel stand = uniqueStandIn(u, c);
        ctx.items.renderAndDecorateFakeItem(ctx.stacks.jewel(stand), x + 20, y + 2);

        if (!known) {
            String unknownTxt = I18n.get("gui.vhtoolforge.targets.unknown_size");
            int unknownW = ctx.font.width(unknownTxt);
            int nameMax = Math.max(40, leftW - 48 - unknownW - 10);
            ctx.font.drawShadow(pose, ctx.font.plainSubstrByWidth(u.name(), nameMax), x + 40, y + 7, DISABLED);
            ctx.font.draw(pose, unknownTxt, x + leftW - 8 - unknownW, y + 7, DIM);
            ctx.hit(x, y, leftW, 21, null, () -> uniqueTooltip(u, stand));
            return;
        }

        String sizeWord = I18n.get(u.size().addsCapacity()
                ? "gui.vhtoolforge.targets.cap_label"
                : "gui.vhtoolforge.targets.size_label");
        String sizeTxt = uniqueRangeText(u.size());
        int sizeLeft = u.size().fixed()
                ? x + leftW - 8 - ctx.font.width(sizeTxt)
                : sizeBoxX(u) - 6 - ctx.font.width(sizeWord);
        int nameMax = Math.max(30, sizeLeft - (x + 40) - 6);
        String shownName = ctx.font.plainSubstrByWidth(u.name(), nameMax);
        ctx.font.drawShadow(pose, shownName, x + 40, y + 7, on ? UNIQUE : UNIQUE_OFF);

        int effX = Math.max(x + 40 + ctx.font.width(shownName) + 8, leftW >= 300 ? x + 140 : x + 110);
        int effW = sizeLeft - 10 - effX;
        if (effW >= 20) {
            String effText = String.join(", ", effectNames(u));
            ctx.font.draw(pose, GuiDraw.ellipsize(ctx.font, effText, effW), effX, y + 7, DIM);
        }
        int sizeColor = u.size().addsCapacity() ? GOOD : u.size().fixed() ? SIZE_FIXED : DIM;
        ctx.font.draw(pose, sizeTxt, x + leftW - 8 - ctx.font.width(sizeTxt), y + 7, sizeColor);
        if (!u.size().fixed()) ctx.font.draw(pose, sizeWord, sizeLeft, y + 7, DIM);
        int hitW = Math.max(40, sizeLeft - x - 4);
        ctx.hit(x, y, hitW, 21, () -> {
            s.unique(u.key()).on = !on;
            ctx.changed();
        }, () -> uniqueTooltip(u, stand));
    }

    private List<Component> uniqueTooltip(PackConfig.UniqueJewel u, Jewel stand) {
        ItemStack stack = ToolStacks.jewelStack(stand);
        List<Component> tip = new ArrayList<>(
                stack.getTooltipLines(ctx.minecraft.player, TooltipFlag.Default.NORMAL));
        for (String extra : u.extras()) tip.add(new TextComponent(extra).withStyle(ChatFormatting.GRAY));
        if (u.lore() != null) {
            tip.add(new TextComponent(u.lore()).withStyle(ChatFormatting.DARK_GRAY, ChatFormatting.ITALIC));
        }
        if (!u.sizeKnown()) {
            tip.add(new TranslatableComponent("tooltip.vhtoolforge.unique_unknown_size")
                    .withStyle(ChatFormatting.YELLOW));
        }
        return tip;
    }

    private static List<String> effectNames(PackConfig.UniqueJewel u) {
        List<String> eff = new ArrayList<>();
        for (String f : u.flags()) eff.add(Stats.name(f));
        for (Map.Entry<String, Double> e : u.nums().entrySet()) eff.add(Stats.name(e.getKey()));
        eff.addAll(u.extras());
        return eff;
    }

    private Jewel uniqueStandIn(PackConfig.UniqueJewel u, Settings.UniqueChoice c) {
        Jewel j = new Jewel();
        j.kind = Jewel.Kind.UNIQUE_TICKED;
        j.name = u.name();
        int desired = c != null && c.size != null ? c.size : u.size().min();
        j.size = u.size().fixed() ? u.size().min() : u.size().clamp(desired);
        j.nums.putAll(u.nums());
        j.flags.addAll(u.flags());
        j.uniqueKey = u.key();
        return j;
    }

    // ---------------------------------------------------------------- preview column

    void renderPreviewColumn(PoseStack pose) {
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
            if (!targetMet(Stats.num(g.stat()), g.base() + t.nums.getOrDefault(g.stat(), 0.0), g.target())) {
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
