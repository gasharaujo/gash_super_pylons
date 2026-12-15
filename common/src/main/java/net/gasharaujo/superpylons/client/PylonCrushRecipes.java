package net.gasharaujo.superpylons.client;

import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.stream.Collectors;
import net.gasharaujo.superpylons.block.PylonPulverizing;
import net.gasharaujo.superpylons.block.PylonUpgradeData;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;

public final class PylonCrushRecipes {
    public record Recipe(ItemStack input, List<PylonPulverizing.Result> outputs, List<Integer> tiers) {
        public String quantityLabel() {
            if (tiers.size() == 7) return "0\u2013VI";
            String[] labels = {"0", "I", "II", "III", "IV", "V", "VI"};
            return tiers.stream().map(tier -> labels[tier]).collect(Collectors.joining("/"));
        }
    }

    private static List<PylonPulverizing.Recipe> custom = List.of();
    private static String stamp = "";
    private static final List<Runnable> refreshListeners = new ArrayList<>();
    private static ByteArrayOutputStream pending;
    private static int nextPart;
    private static int expectedParts;
    private static Runnable refresh;

    private PylonCrushRecipes() {}

    public static void receive(int part, int total, byte[] bytes) {
        if (part == 0) {
            pending = new ByteArrayOutputStream();
            nextPart = 0;
            expectedParts = total;
        }
        if (pending == null || total < 1 || total != expectedParts || part != nextPart || part >= total) {
            pending = null;
            return;
        }
        pending.writeBytes(bytes);
        nextPart++;
        if (nextPart == total) {
            String data = pending.toString(StandardCharsets.UTF_8);
            var snapshot = JsonParser.parseString(data).getAsJsonObject();
            custom = PylonPulverizing.importRecipes(snapshot.get("crush").toString());
            PylonUpgradeData.receiveDefinitions(snapshot.getAsJsonArray("upgrades"));
            stamp = Integer.toHexString(data.hashCode());
            pending = null;
            tagsUpdated();
        }
    }

    public static void onRefresh(Runnable listener) { refresh = listener; }
    public static void addRefreshListener(Runnable listener) { refreshListeners.add(listener); }
    public static String stamp() { return stamp; }

    public static void tagsUpdated() {
        if (refresh != null) refresh.run();
        refreshListeners.forEach(Runnable::run);
    }

    public static List<Recipe> recipes() {
        return recipes(custom);
    }

    public static List<Recipe> recipes(List<PylonPulverizing.Recipe> customRecipes) {
        List<Recipe> recipes = new ArrayList<>();
        for (var item : BuiltInRegistries.ITEM) {
            ItemStack input = new ItemStack(item);
            if (input.isEmpty()) continue;
            var variants = new LinkedHashMap<String, Recipe>();
            for (int tier = 0; tier <= 6; tier++) {
                var outputs = PylonPulverizing.find(customRecipes, input, tier);
                if (outputs.isEmpty()) continue;
                String key = outputs.stream().map(result -> BuiltInRegistries.ITEM.getKey(result.stack().getItem()) +
                    ":" + result.stack().getCount() + ":" + result.chance()).collect(Collectors.joining(","));
                var recipe = variants.computeIfAbsent(key, ignored -> new Recipe(input, outputs, new ArrayList<>()));
                recipe.tiers().add(tier);
            }
            for (var recipe : variants.values()) {
                recipes.add(new Recipe(recipe.input(), recipe.outputs(), List.copyOf(recipe.tiers())));
            }
        }
        return List.copyOf(recipes);
    }
}
