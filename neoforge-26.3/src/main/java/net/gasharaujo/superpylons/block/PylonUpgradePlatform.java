package net.gasharaujo.superpylons.block;

import java.nio.file.Path;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.loading.FMLPaths;

final class PylonUpgradePlatform {
    private PylonUpgradePlatform() {}

    static Path configFile() {
        return FMLPaths.CONFIGDIR.get().resolve("gash-super-pylons-upgrades.json");
    }

    static boolean validId(String id) {
        return id.indexOf(':') > 0 && Identifier.tryParse(id) != null;
    }

    static Fluid fluid(String name) {
        var id = name.isEmpty() ? null : Identifier.tryParse(name);
        return id == null ? Fluids.EMPTY : BuiltInRegistries.FLUID.getValue(id);
    }

    static ItemStack flowerDye(ServerLevel level, ItemStack input) {
        var grid = CraftingInput.of(1, 1, java.util.List.of(input));
        return level.getServer().getRecipeManager().getRecipeFor(RecipeType.CRAFTING, grid, level)
            .map(recipe -> recipe.value().assemble(grid)).orElse(ItemStack.EMPTY);
    }

    static void runFunction(ServerLevel level, BlockPos pos, String name) {
        var server = level.getServer();
        var id = Identifier.tryParse(name);
        if (id == null || server.getFunctions().get(id).isEmpty()) return;
        var source = server.createCommandSourceStack().withLevel(level).withPosition(Vec3.atCenterOf(pos))
            .withPermission(LevelBasedPermissionSet.GAMEMASTER).withSuppressedOutput();
        server.getCommands().performPrefixedCommand(source, "function " + id);
    }
}
