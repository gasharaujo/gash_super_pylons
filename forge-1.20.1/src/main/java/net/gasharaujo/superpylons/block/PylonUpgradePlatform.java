package net.gasharaujo.superpylons.block;

import java.nio.file.Path;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.fml.loading.FMLPaths;

final class PylonUpgradePlatform {
    private PylonUpgradePlatform() {}

    static Path configFile() {
        return FMLPaths.CONFIGDIR.get().resolve("gash-super-pylons-upgrades.json");
    }

    static boolean validId(String id) {
        return id.indexOf(':') > 0 && ResourceLocation.tryParse(id) != null;
    }

    static Fluid fluid(String name) {
        var id = name.isEmpty() ? null : ResourceLocation.tryParse(name);
        return id == null ? Fluids.EMPTY : BuiltInRegistries.FLUID.get(id);
    }

    static ItemStack flowerDye(ServerLevel level, ItemStack input) {
        var grid = new TransientCraftingContainer(new AbstractContainerMenu(null, 0) {
            @Override public boolean stillValid(net.minecraft.world.entity.player.Player player) { return false; }
            @Override public ItemStack quickMoveStack(net.minecraft.world.entity.player.Player player, int slot) { return ItemStack.EMPTY; }
        }, 1, 1);
        grid.setItem(0, input);
        return level.getServer().getRecipeManager().getRecipeFor(RecipeType.CRAFTING, grid, level)
            .map(recipe -> recipe.assemble(grid, level.registryAccess())).orElse(ItemStack.EMPTY);
    }

    static void runFunction(ServerLevel level, BlockPos pos, String name) {
        var server = level.getServer();
        var id = ResourceLocation.tryParse(name);
        if (id == null || server.getFunctions().get(id).isEmpty()) return;
        var source = server.createCommandSourceStack().withLevel(level).withPosition(Vec3.atCenterOf(pos))
            .withPermission(2).withSuppressedOutput();
        server.getCommands().performPrefixedCommand(source, "function " + id);
    }
}
