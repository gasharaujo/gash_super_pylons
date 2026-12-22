package net.gasharaujo.superpylons.block;

import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;

public final class PylonUpgradeItem extends Item {
    private final PylonUpgrade upgrade;

    public PylonUpgradeItem(PylonUpgrade upgrade, Properties properties) {
        super(properties);
        this.upgrade = upgrade;
    }

    public PylonUpgrade upgrade() { return upgrade; }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!upgrade.isClicker() || !player.isShiftKeyDown() || player.isSpectator()) {
            return InteractionResultHolder.pass(stack);
        }
        if (!level.isClientSide()) {
            PylonUpgrade next = upgrade == PylonUpgrade.CLICKER ? PylonUpgrade.CLICKER_LEFT : PylonUpgrade.CLICKER;
            ItemStack other = PylonUpgradeData.item("gash_super_pylons:" + next.id());
            ItemStack changed = new ItemStack(other.getItem(), stack.getCount());
            if (stack.hasTag()) changed.setTag(stack.getTag().copy());
            player.setItemInHand(hand, changed);
        }
        return InteractionResultHolder.sidedSuccess(player.getItemInHand(hand), level.isClientSide());
    }

    @Override
    public void appendHoverText(ItemStack stack, Level level, List<Component> lines, TooltipFlag flag) {
        lines.add(Component.translatable("tooltip.gash_super_pylons.category." + upgrade.category())
            .withStyle(ChatFormatting.BLUE));
        if (upgrade.isClicker()) {
            lines.add(Component.translatable("tooltip.gash_super_pylons.clicker_toggle"));
        }
        if (upgrade == PylonUpgrade.ENCHANTING) {
            lines.add(Component.translatable("tooltip.gash_super_pylons.enchanting_quantity_requires_super"));
        }
    }
}
