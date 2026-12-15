package net.gasharaujo.superpylons.block;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;

public final class PylonPulverizing {
    private static final int[] FLINT_CHANCE = {30, 40, 50, 60, 80, 90, 100};
    private static final int[] RAW_DUST = {2, 2, 2, 2, 4, 4, 6};
    private static final int[] ORE_YIELD = {2, 2, 3, 3, 4, 4, 5};
    private static final int[] RICH_ORE_YIELD = {12, 12, 18, 18, 24, 24, 30};
    private static final int[] NETHERITE_SCRAP_YIELD = {2, 2, 3, 3, 4, 4, 6};
    private static final int[] BLAZE_POWDER_YIELD = {4, 4, 5, 5, 6, 6, 8};
    private static final int[] CERTAIN = {100, 100, 100, 100, 100, 100, 100};
    private static final Map<ResourceManager, List<Recipe>> RECIPES = new WeakHashMap<>();
    private static final Map<ResourceManager, Map<Item, Recipe>> BLOCK_RECIPES = new WeakHashMap<>();

    public record Result(ItemStack stack, int chance) {}

    public record Output(String selector, int[] counts, int[] chances) {}
    public record Recipe(String ingredient, List<Output> outputs) {}

    private PylonPulverizing() {}

    static List<Result> find(ServerLevel server, ItemStack input, int tier) {
        var minecraftServer = server.getServer();
        return find(customRecipes(minecraftServer.getResourceManager()), blockRecipes(minecraftServer).get(input.getItem()),
            input, tier);
    }

    public static List<Result> find(List<Recipe> recipes, ItemStack input, int tier) {
        return find(recipes, null, input, tier);
    }

    private static List<Result> find(List<Recipe> recipes, Recipe oreRecipe, ItemStack input, int tier) {
        for (Recipe recipe : recipes) {
            if (PylonItemRules.matches(input, recipe.ingredient())) return results(recipe, tier);
        }
        if (oreRecipe != null) return results(oreRecipe, tier);

        String item = PylonItemRules.itemId(input);
        String path = item.substring(item.indexOf(':') + 1);
        if (input.is(Items.ANCIENT_DEBRIS)) return single("minecraft:netherite_scrap", NETHERITE_SCRAP_YIELD[tier]);
        if (input.is(Items.BLAZE_ROD)) return single("minecraft:blaze_powder", BLAZE_POWDER_YIELD[tier]);
        if (item.equals("minecraft:quartz_block")) return single("minecraft:quartz", 4);
        if (item.equals("minecraft:amethyst_block")) return single("minecraft:amethyst_shard", 4);
        if (item.startsWith("geore:") && path.endsWith("_block")) {
            return single("geore:" + path.substring(0, path.length() - "_block".length()) + "_shard", 4);
        }
        List<String> tags = PylonItemRules.tags(input).sorted().toList();
        if (isOre(input, path, tags)) return List.of();

        if (path.equals("gravel") || inCommonTag(input, "gravel")) {
            return List.of(result("minecraft:sand", 1, 100), result("minecraft:flint", 1, FLINT_CHANCE[tier]));
        }
        if (path.equals("cobblestone") || path.startsWith("cobbled_") ||
            inCommonTag(input, "cobblestones") || inCommonTag(input, "cobbles")) {
            return single("minecraft:gravel", 1);
        }
        if (path.equals("terracotta") || path.endsWith("_terracotta") && !path.endsWith("_glazed_terracotta") ||
            PylonItemRules.matches(input, "#minecraft:terracotta") || inCommonTag(input, "terracotta")) {
            return single("minecraft:red_sand", 1);
        }
        if (path.equals("stone")) return single("minecraft:cobblestone", 1);
        if (path.equals("deepslate")) return single("minecraft:cobbled_deepslate", 1);
        if (inCommonTag(input, "stones") || inCommonTag(input, "stone")) {
            String namespace = item.substring(0, item.indexOf(':') + 1);
            var cobbled = first(1, namespace + "cobbled_" + path, namespace + path + "_cobblestone",
                namespace + "cobblestone_" + path, namespace + path + "_cobble");
            if (!cobbled.isEmpty()) return List.of(new Result(cobbled, 100));
        }

        String raw = material(tags, "raw_materials", "raw_ores");
        if (raw == null && path.startsWith("raw_")) raw = path.substring(4);
        if (raw != null) return dust(raw, item, RAW_DUST[tier]);
        String refined = material(tags, "ingots", "gems");
        if (refined == null && path.endsWith("_ingot")) refined = path.substring(0, path.length() - 6);
        if (refined == null && (inCommonTag(input, "gems") ||
            List.of("diamond", "emerald", "lapis_lazuli", "quartz", "amethyst_shard").contains(path))) refined = path;
        return refined == null ? List.of() : dust(refined, item, 1);
    }

    private static boolean isFlower(ItemStack input) {
        return PylonItemRules.matches(input, "#minecraft:flowers") ||
            PylonItemRules.matches(input, "#minecraft:small_flowers") ||
            PylonItemRules.matches(input, "#minecraft:tall_flowers") ||
            inCommonTag(input, "flowers");
    }

    private static boolean isOre(ItemStack input, String path, List<String> tags) {
        return input.getItem() instanceof BlockItem && (path.endsWith("_ore") ||
            tags.contains("c:ores") || tags.contains("forge:ores") || material(tags, "ores") != null);
    }

    private static synchronized Map<Item, Recipe> blockRecipes(MinecraftServer server) {
        ServerLevel overworld = server.overworld();
        if (overworld == null) return Map.of();
        // A new resource manager after a datapack reload invalidates the simulated drops.
        return BLOCK_RECIPES.computeIfAbsent(server.getResourceManager(), ignored -> simulateBlockRecipes(overworld));
    }

    private static Map<Item, Recipe> simulateBlockRecipes(ServerLevel level) {
        Map<Item, Recipe> recipes = new LinkedHashMap<>();
        for (Item item : BuiltInRegistries.ITEM) {
            if (!(item instanceof BlockItem blockItem) || item == Items.ANCIENT_DEBRIS) continue;
            ItemStack input = new ItemStack(item);
            var id = BuiltInRegistries.ITEM.getKey(item);
            if (isFlower(input)) {
                var dye = PylonUpgradePlatform.flowerDye(level, input);
                if (!dye.isEmpty() && dye.getItem() instanceof net.minecraft.world.item.DyeItem) {
                    int[] counts = java.util.Arrays.stream(ORE_YIELD).map(count -> count * dye.getCount()).toArray();
                    recipes.put(item, new Recipe(id.toString(),
                        List.of(new Output(PylonItemRules.itemId(dye), counts, CERTAIN))));
                    continue;
                }
            }
            if (!isOre(input, id.getPath(), PylonItemRules.tags(input).toList())) continue;

            try {
                var drops = Block.getDrops(blockItem.getBlock().defaultBlockState(), level, BlockPos.ZERO,
                    null, null, new ItemStack(Items.NETHERITE_PICKAXE));
                Item blockItemType = blockItem.getBlock().asItem();
                if (drops.stream().anyMatch(drop -> drop.is(item) || drop.is(blockItemType))) continue;
                var drop = drops.stream().filter(stack -> !stack.isEmpty()).findFirst();
                if (drop.isEmpty()) continue;

                Item output = drop.get().getItem();
                int[] counts = output == Items.REDSTONE || output == Items.LAPIS_LAZULI ? RICH_ORE_YIELD : ORE_YIELD;
                recipes.put(item, new Recipe(id.toString(),
                    List.of(new Output(BuiltInRegistries.ITEM.getKey(output).toString(), counts, CERTAIN))));
            } catch (RuntimeException ex) {
                LogUtils.getLogger().warn("Skipping simulated Crush recipe for {}", id, ex);
            }
        }
        return recipes;
    }

    private static List<Result> dust(String material, String item, int amount) {
        String namespace = item.substring(0, item.indexOf(':') + 1);
        ItemStack dust = first(amount, "#c:dust/" + material, "#c:dusts/" + material, "#forge:dusts/" + material);
        if (!dust.isEmpty()) return results(dust);
        dust = first(amount, namespace + material + "_dust", namespace + "dust_" + material);
        if (!dust.isEmpty() && (inCommonTag(dust, "dust") || inCommonTag(dust, "dusts"))) return results(dust);
        for (String tag : List.of("#c:dust", "#c:dusts", "#forge:dusts")) {
            for (ItemStack candidate : PylonItemRules.tagItems(tag)) {
                String id = PylonItemRules.itemId(candidate);
                if (id.endsWith(":" + material + "_dust") || id.endsWith(":dust_" + material)) {
                    return results(candidate.copyWithCount(amount));
                }
            }
        }
        return List.of();
    }

    private static String material(List<String> tags, String... families) {
        for (String family : families) {
            for (String tag : tags) {
                if (tag.startsWith("c:" + family + "/") || tag.startsWith("forge:" + family + "/")) {
                    return tag.substring(tag.indexOf('/') + 1);
                }
            }
        }
        return null;
    }

    private static boolean inCommonTag(ItemStack stack, String tag) {
        return PylonItemRules.matches(stack, "#c:" + tag) || PylonItemRules.matches(stack, "#forge:" + tag);
    }

    private static ItemStack first(int amount, String... selectors) {
        for (String selector : selectors) {
            ItemStack stack = PylonItemRules.resolve(selector, amount);
            if (!stack.isEmpty()) return stack;
        }
        return ItemStack.EMPTY;
    }

    private static Result result(String item, int amount, int chance) {
        return new Result(PylonItemRules.resolve(item, amount), chance);
    }

    private static List<Result> single(String item, int amount) {
        return results(PylonItemRules.resolve(item, amount));
    }

    private static List<Result> results(ItemStack stack) {
        return stack.isEmpty() ? List.of() : List.of(new Result(stack, 100));
    }

    private static List<Result> results(Recipe recipe, int tier) {
        List<Result> results = new ArrayList<>();
        for (Output output : recipe.outputs()) {
            ItemStack stack = PylonItemRules.resolve(output.selector(), output.counts()[tier]);
            int chance = output.chances()[tier];
            if (!stack.isEmpty() && chance > 0) results.add(new Result(stack, chance));
        }
        return results;
    }

    private static synchronized List<Recipe> customRecipes(ResourceManager resources) {
        return RECIPES.computeIfAbsent(resources, PylonPulverizing::load);
    }

    private static List<Recipe> load(ResourceManager resources) {
        List<Recipe> recipes = new ArrayList<>();
        var files = resources.listResources("pulverizing", id -> id.getPath().endsWith(".json"));
        files.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(file -> {
            try (var reader = file.getValue().openAsReader()) {
                recipes.add(parseRecipe(JsonParser.parseReader(reader).getAsJsonObject()));
            } catch (IOException | RuntimeException ex) {
                LogUtils.getLogger().warn("Skipping Crush recipe {}", file.getKey(), ex);
            }
        });
        return List.copyOf(recipes);
    }

    public static List<Recipe> recipes(MinecraftServer server) {
        List<Recipe> recipes = new ArrayList<>(customRecipes(server.getResourceManager()));
        recipes.addAll(blockRecipes(server).values());
        return recipes;
    }

    public static String exportRecipes(MinecraftServer server) {
        JsonArray recipes = new JsonArray();
        for (Recipe recipe : recipes(server)) {
            JsonObject json = new JsonObject();
            json.addProperty("ingredient", recipe.ingredient());
            JsonArray results = new JsonArray();
            for (Output output : recipe.outputs()) {
                JsonObject result = new JsonObject();
                result.addProperty("item", output.selector());
                JsonArray counts = new JsonArray();
                JsonArray chances = new JsonArray();
                for (int tier = 0; tier <= 6; tier++) {
                    counts.add(output.counts()[tier]);
                    chances.add(output.chances()[tier]);
                }
                result.add("count", counts);
                result.add("chance", chances);
                results.add(result);
            }
            json.add("results", results);
            recipes.add(json);
        }
        return recipes.toString();
    }

    public static List<Recipe> importRecipes(String data) {
        List<Recipe> recipes = new ArrayList<>();
        for (JsonElement element : JsonParser.parseString(data).getAsJsonArray()) {
            recipes.add(parseRecipe(element.getAsJsonObject()));
        }
        return List.copyOf(recipes);
    }

    private static Recipe parseRecipe(JsonObject json) {
        List<Output> outputs = new ArrayList<>();
        for (JsonElement entry : json.getAsJsonArray("results")) {
            JsonObject output = entry.getAsJsonObject();
            if (outputs.size() == 8) throw new IllegalArgumentException("At most 8 results are allowed");
            outputs.add(new Output(output.get("item").getAsString(),
                tiers(output.get("count"), 1, 64), tiers(output.get("chance"), 100, 100)));
        }
        return new Recipe(json.get("ingredient").getAsString(), List.copyOf(outputs));
    }

    private static int[] tiers(JsonElement value, int fallback, int max) {
        if (value != null && value.isJsonArray() && value.getAsJsonArray().size() != 7) {
            throw new IllegalArgumentException("Tier arrays must have exactly seven entries");
        }
        int[] result = new int[7];
        for (int i = 0; i < result.length; i++) {
            int entry = value == null ? fallback : (value.isJsonArray() ? value.getAsJsonArray().get(i) : value).getAsInt();
            if (entry < 0 || entry > max) throw new IllegalArgumentException("Count or chance outside allowed bounds");
            result[i] = entry;
        }
        return result;
    }
}
