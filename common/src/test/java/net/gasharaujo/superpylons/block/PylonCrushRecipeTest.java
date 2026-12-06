package net.gasharaujo.superpylons.block;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.testframework.junit.EphemeralTestServerProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

@ExtendWith(EphemeralTestServerProvider.class)
final class PylonCrushRecipeTest {
    @Test
    void reversesQuartzAndAmethystCompactionAcrossQuantityTiers(MinecraftServer server) {
        for (int tier = 0; tier <= 6; tier++) {
            assertCrushResult(Items.QUARTZ_BLOCK, Items.QUARTZ, tier);
            assertCrushResult(Items.AMETHYST_BLOCK, Items.AMETHYST_SHARD, tier);
        }
        assertTrue(PylonPulverizing.find(List.of(), new ItemStack(Items.BUDDING_AMETHYST), 0).isEmpty());
    }

    @Test
    void usesSeparateQuantityYieldsForAncientDebrisAndBlazeRods(MinecraftServer server) {
        int[] scraps = {2, 2, 3, 3, 4, 4, 6};
        int[] powder = {4, 4, 5, 5, 6, 6, 8};
        for (int tier = 0; tier <= 6; tier++) {
            assertCrushResult(Items.ANCIENT_DEBRIS, Items.NETHERITE_SCRAP, tier, scraps[tier]);
            assertCrushResult(Items.BLAZE_ROD, Items.BLAZE_POWDER, tier, powder[tier]);
        }
    }

    private static void assertCrushResult(Item input, Item output, int tier) {
        assertCrushResult(input, output, tier, 4);
    }

    private static void assertCrushResult(Item input, Item output, int tier, int count) {
        assertResult(PylonPulverizing.find(List.of(), new ItemStack(input), tier), output, count);
    }

    private static void assertResult(List<PylonPulverizing.Result> results, Item output, int count) {
        assertEquals(1, results.size());
        assertEquals(output, results.get(0).stack().getItem());
        assertEquals(count, results.get(0).stack().getCount());
        assertEquals(100, results.get(0).chance());
    }
}
