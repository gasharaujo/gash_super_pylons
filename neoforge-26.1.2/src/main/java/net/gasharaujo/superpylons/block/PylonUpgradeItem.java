package net.gasharaujo.superpylons.block;

import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.minecraft.world.item.component.TooltipDisplay;

public final class PylonUpgradeItem extends Item {
    private final PylonUpgrade upgrade;

    public PylonUpgradeItem(PylonUpgrade upgrade, Properties properties) {
        super(properties);
        this.upgrade = upgrade;
    }

    public PylonUpgrade upgrade() { return upgrade; }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!upgrade.isClicker() || !player.isShiftKeyDown() || player.isSpectator()) {
            return InteractionResult.PASS;
        }
        if (!level.isClientSide()) {
            PylonUpgrade next = upgrade == PylonUpgrade.CLICKER ? PylonUpgrade.CLICKER_LEFT : PylonUpgrade.CLICKER;
            ItemStack other = PylonUpgradeData.item("gash_super_pylons:" + next.id());
            ItemStack changed = stack.transmuteCopy(other.getItem());
            player.setItemInHand(hand, changed);
        }
        return InteractionResult.SUCCESS;
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay display, Consumer<Component> lines, TooltipFlag flag) {
        lines.accept(Component.translatable("tooltip.gash_super_pylons.category." + upgrade.category())
            .withStyle(ChatFormatting.BLUE));
        if (upgrade.isClicker()) {
            lines.accept(Component.translatable("tooltip.gash_super_pylons.clicker_toggle"));
        }
        if (upgrade == PylonUpgrade.ENCHANTING) {
            lines.accept(Component.translatable("tooltip.gash_super_pylons.enchanting_quantity_requires_super"));
        }
    }
}
