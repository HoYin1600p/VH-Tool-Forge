package dev.hoyin1600p.vhtoolforge.gui;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.hoyin1600p.vhtoolforge.model.Settings;
import dev.hoyin1600p.vhtoolforge.plan.Planner;
import dev.hoyin1600p.vhtoolforge.scan.JewelReader;
import dev.hoyin1600p.vhtoolforge.solve.Solver;
import dev.hoyin1600p.vhtoolforge.stat.BaseType;
import iskallia.vault.item.tool.ToolMaterial;
import iskallia.vault.item.tool.ToolType;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.List;

import static dev.hoyin1600p.vhtoolforge.gui.Format.materialName;
import static dev.hoyin1600p.vhtoolforge.gui.Format.parseInt;
import static dev.hoyin1600p.vhtoolforge.gui.Format.title;
import static dev.hoyin1600p.vhtoolforge.gui.GuiDraw.checkbox;
import static dev.hoyin1600p.vhtoolforge.gui.GuiDraw.slot;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.BAD;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.BLACK;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.CAPACITY_FILL;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.EDGE;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.TITLE;
import static dev.hoyin1600p.vhtoolforge.gui.Palette.WHITE;
import static net.minecraft.client.gui.GuiComponent.fill;

/** The top of the planner: material and base type pickers, the limits row and the capacity bar. */
final class ToolPickerPanel {
    private final UiContext ctx;
    private final EditBox maxLevelBox, extraCapBox;
    private final boolean hideMaxLevel;
    private final int extraCheckboxX;

    ToolPickerPanel(UiContext ctx) {
        this.ctx = ctx;
        Settings s = ctx.s;
        this.hideMaxLevel = JewelReader.isLeanJewelsAvailable();

        int maxLabelW = ctx.font.width(I18n.get("gui.vhtoolforge.picker.max_level"));
        int maxBoxX = 16 + maxLabelW + 6;
        String maxInit = s.maxLevel == null ? "" : String.valueOf(s.maxLevel);
        maxLevelBox = NumberBox.createInt(ctx.font, maxBoxX, 50, 34, maxInit, v -> {
            s.maxLevel = parseInt(v);
            ctx.changed();
        });
        maxLevelBox.visible = !hideMaxLevel;
        maxLevelBox.setEditable(!hideMaxLevel);

        this.extraCheckboxX = hideMaxLevel ? 16 : maxBoxX + 34 + 12;
        String capLabel = I18n.get("gui.vhtoolforge.picker.extra_capacity");
        int capBoxX = extraCheckboxX + 16 + ctx.font.width(capLabel) + 12;
        extraCapBox = NumberBox.createInt(ctx.font, capBoxX, 50, 34, String.valueOf(s.extraCapacityAmount), v -> {
            Integer n = parseInt(v);
            s.extraCapacityAmount = n == null ? 0 : n;
            ctx.changed();
        });
    }

    EditBox maxLevelBox() {
        return maxLevelBox;
    }

    EditBox extraCapBox() {
        return extraCapBox;
    }

    void tick() {
        if (!hideMaxLevel) maxLevelBox.tick();
        extraCapBox.tick();
    }

    void unfocus() {
        maxLevelBox.setFocus(false);
        extraCapBox.setFocus(false);
    }

    void renderBoxes(PoseStack pose, int mx, int my, float pt) {
        if (!hideMaxLevel) maxLevelBox.render(pose, mx, my, pt);
        extraCapBox.render(pose, mx, my, pt);
    }

    void render(PoseStack pose) {
        int x = drawMaterials(pose);
        drawBaseTypes(pose, x);
        drawLimits(pose);
        drawCapacityBar(pose);
    }

    /** Computes compact horizontal spacing for Row 1 so materials and base types stay within the frame. */
    private int row1Step() {
        int matCount = ctx.pack.materials.size();
        int btCount = ctx.pack.baseTypes.size();
        String matLbl = I18n.get("gui.vhtoolforge.picker.material");
        String btLbl = I18n.get("gui.vhtoolforge.picker.base_type");
        int needed = ctx.font.width(matLbl) + 6 + matCount * 22 + 12 + ctx.font.width(btLbl) + 6 + btCount * 22;
        if (16 + needed <= ctx.width - 16) return 22;
        int slots = Math.max(1, matCount + btCount);
        int avail = ctx.width - 32 - ctx.font.width(matLbl) - ctx.font.width(btLbl) - 18;
        return Math.max(14, Math.min(22, avail / slots));
    }

    /** Draws the material row and returns the x where the base type label starts. */
    private int drawMaterials(PoseStack pose) {
        Settings s = ctx.s;
        String matLbl = I18n.get("gui.vhtoolforge.picker.material");
        ctx.font.draw(pose, matLbl, 16, 30, TITLE);
        int step = row1Step();
        int slotSize = Math.max(12, Math.min(20, step));
        int itemPad = (slotSize - 16) / 2;
        float itemScale = slotSize < 18 ? slotSize / 18f : 1f;
        int x = 16 + ctx.font.width(matLbl) + 6;
        for (ToolMaterial m : ctx.pack.materials) {
            if (x + slotSize > ctx.width - 14) break;
            boolean sel = m.name().equals(s.material);
            slot(pose, x, 24 + (20 - slotSize) / 2, slotSize, sel);
            if (itemScale < 1f) {
                GuiDraw.bigItem(ctx.items, materialIcon(m), x + Math.round((slotSize - 16 * itemScale) / 2f),
                        24 + Math.round((20 - 16 * itemScale) / 2f), itemScale);
            } else {
                ctx.items.renderAndDecorateFakeItem(materialIcon(m), x + itemPad, 24 + (20 - 16) / 2);
            }
            if (slotSize >= 18) {
                String cap = String.valueOf(m.getCapacity());
                pose.pushPose();
                pose.translate(0, 0, 300);
                pose.scale(0.5f, 0.5f, 1);
                ctx.font.drawShadow(pose, cap, (x + slotSize - 1) * 2 - ctx.font.width(cap), (24 + 14) * 2, WHITE);
                pose.popPose();
            }
            ctx.hit(x, 24 + (20 - slotSize) / 2, slotSize, slotSize, () -> {
                s.material = m.name();
                ctx.changed();
                ctx.relayout.run();
            }, () -> List.of(new TranslatableComponent("tooltip.vhtoolforge.material_name", materialName(m)),
                    new TranslatableComponent("tooltip.vhtoolforge.material_capacity", m.getCapacity())
                            .withStyle(ChatFormatting.GOLD),
                    new TranslatableComponent("tooltip.vhtoolforge.material_level", m.getLevel())
                            .withStyle(ChatFormatting.GRAY)));
            x += step;
        }
        return x + (step < 22 ? 6 : 12);
    }

    private void drawBaseTypes(PoseStack pose, int startX) {
        Settings s = ctx.s;
        int x = startX;
        String label = I18n.get("gui.vhtoolforge.picker.base_type");
        int step = row1Step();
        int slotSize = Math.max(12, Math.min(20, step));
        int itemPad = (slotSize - 16) / 2;
        float itemScale = slotSize < 18 ? slotSize / 18f : 1f;
        ctx.font.draw(pose, label, x, 30, TITLE);
        x += ctx.font.width(label) + 6;
        for (String bt : ctx.pack.baseTypes) {
            if (x + slotSize > ctx.width - 14) break;
            boolean sel = bt.equals(s.baseType);
            slot(pose, x, 24 + (20 - slotSize) / 2, slotSize, sel);
            ToolType type = ToolStacks.baseType(bt);
            ItemStack icon = ctx.stacks.tool(Planner.material(s), type);
            if (itemScale < 1f) {
                GuiDraw.bigItem(ctx.items, icon, x + Math.round((slotSize - 16 * itemScale) / 2f),
                        24 + Math.round((20 - 16 * itemScale) / 2f), itemScale);
            } else {
                ctx.items.renderAndDecorateFakeItem(icon, x + itemPad, 24 + (20 - 16) / 2);
            }
            String tipKey = BaseType.fromId(bt).isHammer()
                    ? "tooltip.vhtoolforge.base_type_hammer"
                    : "tooltip.vhtoolforge.base_type_other";
            ctx.hit(x, 24 + (20 - slotSize) / 2, slotSize, slotSize, () -> {
                s.baseType = bt;
                ctx.changed();
                ctx.relayout.run();
            }, () -> List.of(
                    new TranslatableComponent("tooltip.vhtoolforge.base_type_name",
                            materialName(Planner.material(s)), title(bt)),
                    new TranslatableComponent(tipKey).withStyle(ChatFormatting.GRAY)));
            x += step;
        }
    }

    private void drawLimits(PoseStack pose) {
        Settings s = ctx.s;
        if (!hideMaxLevel) {
            ctx.font.draw(pose, I18n.get("gui.vhtoolforge.picker.max_level"), 16, 53, TITLE);
            maxLevelBox.setSuggestion(maxLevelBox.getValue().isEmpty()
                    ? I18n.get("gui.vhtoolforge.picker.none") : null);
        }
        String capLabel = I18n.get("gui.vhtoolforge.picker.extra_capacity");
        checkbox(pose, extraCheckboxX, 50, s.extraCapacity);
        ctx.font.draw(pose, capLabel, extraCheckboxX + 16, 53, TITLE);
        ctx.hit(extraCheckboxX, 50, 16 + ctx.font.width(capLabel), 14, () -> {
            s.extraCapacity = !s.extraCapacity;
            ctx.changed();
        }, () -> List.of(new TranslatableComponent("tooltip.vhtoolforge.extra_capacity"),
                new TranslatableComponent("tooltip.vhtoolforge.extra_capacity_note").withStyle(ChatFormatting.GRAY)));
        ctx.font.draw(pose, "+", extraCapBox.x - 9, 53, TITLE);
    }

    private void drawCapacityBar(PoseStack pose) {
        Solver.Result result = ctx.solve.result();
        int barX = extraCapBox.x + extraCapBox.getWidth() + 10;
        int cap = result == null ? Planner.capacity(ctx.s) : result.effectiveCapacity();
        int used = result == null ? 0 : result.positiveUsed();
        String countText = used + " / " + cap;
        int countW = ctx.font.width(countText);
        String label = I18n.get("gui.vhtoolforge.picker.capacity");
        int labelW = ctx.font.width(label);
        int rightEdge = ctx.width - 16;

        boolean showLabel = barX + labelW + 6 + 24 + 6 + countW <= rightEdge;
        int tx = barX;
        if (showLabel) {
            ctx.font.draw(pose, label, barX, 53, TITLE);
            tx = barX + labelW + 6;
        }
        int barW = Math.max(16, rightEdge - tx - countW - 6);
        if (tx + barW + 6 + countW > rightEdge) {
            ctx.font.draw(pose, countText, Math.max(barX, rightEdge - countW), 53, TITLE);
            return;
        }
        fill(pose, tx, 50, tx + barW, 62, EDGE);
        fill(pose, tx + 1, 51, tx + barW - 1, 61, BLACK);
        double ratio = Math.max(0.0, Math.min(1.0, (double) used / Math.max(1, cap)));
        int fw = (int) ((barW - 2) * ratio);
        fill(pose, tx + 1, 51, tx + 1 + fw, 61, result != null && result.over ? BAD : CAPACITY_FILL);
        ctx.font.draw(pose, countText, tx + barW + 6, 53, TITLE);
    }

    private static ItemStack materialIcon(ToolMaterial m) {
        ResourceLocation rl = ResourceLocation.tryParse("the_vault:" + m.getId());
        var item = rl == null ? Items.AIR : ForgeRegistries.ITEMS.getValue(rl);
        return new ItemStack(item == null || item == Items.AIR ? Items.IRON_INGOT : item);
    }
}
