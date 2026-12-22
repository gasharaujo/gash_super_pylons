package net.gasharaujo.superpylons.block;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import org.slf4j.Logger;

/** Datapack definitions and the server extension points used by addons. */
public final class PylonUpgradeData {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String DIRECTORY = "pylon_upgrades";
    private static final String NAMESPACE = "gash_super_pylons:";
    private static final Map<ResourceManager, Catalog> CATALOGS = new WeakHashMap<>();
    private static final Map<String, Consumer<Context>> ACTIONS = new ConcurrentHashMap<>();
    private static final Gson GSON = new Gson();
    private static final Catalog DEFAULTS = defaults();
    private static volatile Cached lastServer;
    private static volatile Catalog client;

    private PylonUpgradeData() {}

    public record Definition(String id, String item, PylonUpgrade.Slot slot, PylonUpgrade behavior,
                             int tier, int value, double multiplier, Map<String, Integer> parameters,
                             String generatedItem, String generatedFluid, String action, String function,
                             String addon, int interval) {
        public ItemStack stack() { return PylonItemRules.resolve(item, 1); }
        public int parameter(String name, int fallback) { return parameters.getOrDefault(name, fallback); }
        public int scaled(int base, int min, int max) {
            return (int) Math.max(min, Math.min(max, Math.round(base * multiplier)));
        }
        public int scaledValue(int min, int max) { return scaled(value, min, max); }
        Fluid fluid() { return PylonUpgradePlatform.fluid(generatedFluid); }
        boolean makesFluid() { return fluid() != Fluids.EMPTY; }
    }

    public record Context(PylonBlockEntityBase pylon, ServerLevel level, Definition upgrade) {}

    public static void registerAction(String id, Consumer<Context> action) {
        if (!PylonUpgradePlatform.validId(id) || ACTIONS.putIfAbsent(id, action) != null) {
            throw new IllegalArgumentException("Invalid or duplicate pylon upgrade action " + id);
        }
    }

    public static void run(Context context) {
        var definition = context.upgrade();
        var action = ACTIONS.get(definition.action());
        if (action != null) action.accept(context);
        if (!definition.function().isEmpty()) {
            PylonUpgradePlatform.runFunction(context.level(), context.pylon().getBlockPos(), definition.function());
        }
    }

    private record Catalog(Map<String, Definition> definitions, Map<String, Definition> items) {}
    private record Cached(ResourceManager resources, Catalog catalog) {}

    public static Definition definition(Level level, String id) {
        return catalog(level).definitions().get(id.indexOf(':') < 0 ? NAMESPACE + id : id);
    }

    public static ItemStack item(String identifier) { return PylonItemRules.resolve(identifier, 1); }

    public static Definition forItem(Level level, ItemStack stack) {
        return stack.isEmpty() ? null : catalog(level).items().get(PylonItemRules.itemId(stack));
    }

    private static Catalog catalog(Level level) {
        if (!(level instanceof ServerLevel server)) {
            Catalog snapshot = client;
            return level == null || snapshot == null ? DEFAULTS : snapshot;
        }
        return catalog(server.getServer().getResourceManager());
    }

    private static Catalog catalog(ResourceManager resources) {
        Cached cached = lastServer;
        if (cached != null && cached.resources() == resources) return cached.catalog();
        synchronized (CATALOGS) {
            Catalog catalog = CATALOGS.computeIfAbsent(resources, PylonUpgradeData::load);
            lastServer = new Cached(resources, catalog);
            return catalog;
        }
    }

    public static JsonArray exportDefinitions(MinecraftServer server) {
        // Older Gson versions discard the anonymous collection returned by Map.values().
        var definitions = List.copyOf(catalog(server.getResourceManager()).definitions().values());
        return GSON.toJsonTree(definitions).getAsJsonArray();
    }

    public static void receiveDefinitions(JsonArray data) {
        Map<String, Definition> definitions = new LinkedHashMap<>();
        for (var json : data) {
            Definition definition = GSON.fromJson(json, Definition.class);
            definitions.put(definition.id(), definition);
        }
        client = index(definitions);
    }

    private static Catalog defaults() {
        Map<String, Definition> definitions = new LinkedHashMap<>();
        for (PylonUpgrade upgrade : PylonUpgrade.values()) {
            String id = NAMESPACE + upgrade.id();
            // Client and legacy NBT fallback. A server always resolves the live datapack.
            String item = upgrade == PylonUpgrade.CREATIVE_STORAGE ? "minecraft:command_block" : id;
            String output = upgrade.isGenerator() ?
                "minecraft:" + upgrade.id().substring(0, upgrade.id().length() - "_generator_upgrade".length()) : "";
            definitions.put(id, new Definition(id, item, upgrade.slot(), upgrade, upgrade.tier(), upgrade.value(),
                upgrade == PylonUpgrade.MAGNET ? 4 : 1, Map.of(), upgrade.generatesFluid() ? "" : output,
                upgrade.generatesFluid() ? output : "", "", "", "", 0));
        }
        return index(definitions);
    }

    private static Catalog index(Map<String, Definition> definitions) {
        Map<String, Definition> items = new LinkedHashMap<>();
        for (Definition definition : definitions.values()) {
            Definition previous = items.putIfAbsent(definition.item(), definition);
            if (previous != null) {
                LOGGER.warn("Pylon upgrade {} also uses {}; use disabled=true on {} to replace its item binding",
                    definition.id(), definition.item(), previous.id());
            }
        }
        return new Catalog(Map.copyOf(definitions), Map.copyOf(items));
    }

    private static Catalog load(ResourceManager resources) {
        JsonObject config = loadConfig();
        Map<String, Definition> definitions = new LinkedHashMap<>();
        resources.listResources(DIRECTORY, id -> id.getPath().endsWith(".json")).entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .forEach(entry -> {
                var file = entry.getKey();
                String id = file.getNamespace() + ":" +
                    file.getPath().substring(DIRECTORY.length() + 1, file.getPath().length() - 5);
                try (var reader = entry.getValue().openAsReader()) {
                    var json = JsonParser.parseReader(reader).getAsJsonObject();
                    if (json.has("disabled") && json.get("disabled").getAsBoolean()) return;
                    JsonObject overrides = config.has(id) ? config.getAsJsonObject(id) : new JsonObject();
                    var definition = parse(id, json, overrides);
                    definitions.put(id, definition);
                } catch (IOException | RuntimeException ex) {
                    LOGGER.warn("Skipping invalid pylon upgrade definition {}", id, ex);
                }
            });
        return index(definitions);
    }

    private static JsonObject loadConfig() {
        var file = PylonUpgradePlatform.configFile();
        try {
            Files.createDirectories(file.getParent());
            if (Files.notExists(file)) Files.writeString(file, "{}\n");
            try (var reader = Files.newBufferedReader(file)) {
                return JsonParser.parseReader(reader).getAsJsonObject();
            }
        } catch (IOException | RuntimeException ex) {
            LOGGER.warn("Could not read pylon upgrade overrides from {}", file, ex);
            return new JsonObject();
        }
    }

    private static Definition parse(String id, JsonObject json, JsonObject overrides) {
        String item = identifier(json, "item", false);
        String behaviorId = identifier(json, "behavior", true);
        var behavior = nativeBehavior(behaviorId);
        if (!behaviorId.isEmpty() && behavior == null) throw new IllegalArgumentException("Unknown behavior " + behaviorId);
        var slot = PylonUpgrade.Slot.valueOf(json.get("slot").getAsString().toUpperCase(java.util.Locale.ROOT));
        if (behavior != null && behavior.slot() != slot) throw new IllegalArgumentException("Behavior requires slot " + behavior.slot());
        int tier = number(json, "tier", behavior == null ? 1 : behavior.tier(), 1, 6);
        int value = number(json, "value", behavior == null ? 0 : behavior.value(), 0, Integer.MAX_VALUE);
        value = number(overrides, "value", value, 0, Integer.MAX_VALUE);
        double multiplier = decimal(overrides, "multiplier", decimal(json, "multiplier", 1));
        var parameters = new LinkedHashMap<String, Integer>();
        for (JsonObject source : new JsonObject[] {json, overrides}) {
            if (source.has("parameters")) {
                var values = source.getAsJsonObject("parameters");
                for (String name : values.keySet()) {
                    if (!name.matches("[a-z0-9_]+")) throw new IllegalArgumentException("Invalid parameter name " + name);
                    parameters.put(name, number(values, name, 0, 0, Integer.MAX_VALUE));
                }
            }
        }
        return new Definition(id, item, slot, behavior, tier, value, multiplier, Map.copyOf(parameters),
            identifier(json, "generated_item", true), identifier(json, "generated_fluid", true),
            identifier(json, "action", true), identifier(json, "function", true), identifier(json, "addon", true),
            number(overrides, "interval", number(json, "interval", 0, 0, 72_000), 0, 72_000));
    }

    private static String identifier(JsonObject json, String field, boolean optional) {
        if (optional && !json.has(field)) return "";
        String id = json.get(field).getAsString();
        if (!PylonUpgradePlatform.validId(id)) throw new IllegalArgumentException("Expected namespaced identifier for " + field);
        return id;
    }

    private static PylonUpgrade nativeBehavior(String id) {
        return id.startsWith(NAMESPACE) ? PylonUpgrade.byId(id.substring(NAMESPACE.length())) : null;
    }

    private static int number(JsonObject json, String field, int fallback, int min, int max) {
        if (!json.has(field)) return fallback;
        int value = json.get(field).getAsBigDecimal().intValueExact();
        if (value < min || value > max) throw new IllegalArgumentException(field + " outside [" + min + ", " + max + "]");
        return value;
    }

    private static double decimal(JsonObject json, String field, double fallback) {
        double value = json.has(field) ? json.get(field).getAsDouble() : fallback;
        if (!Double.isFinite(value) || value < 0 || value > 1_000_000) throw new IllegalArgumentException("Invalid " + field);
        return value;
    }

    // Saved identity and a snapshot for older saves, client updates and returning a disabled upgrade's item.
    record Installed(Definition snapshot, boolean enabledInSnapshot) {
        Installed(Definition definition) { this(definition, true); }

        Definition active(Level level) {
            // NBT can load before the block entity is attached to a level.
            if (level == null || !(level instanceof ServerLevel) && client == null) {
                return enabledInSnapshot ? snapshot : null;
            }
            Definition definition = definition(level, snapshot.id());
            return definition != null && definition.slot() == snapshot.slot() && definition.addon().isEmpty() &&
                definition.item().equals(snapshot.item()) ? definition : null;
        }

        String save(Level level) {
            Definition live = active(level);
            Definition saved = live == null ? snapshot : live;
            String behavior = (live == null ? "!" : "") + (saved.behavior() == null ? "" : saved.behavior().id());
            StringBuilder params = new StringBuilder();
            saved.parameters().forEach((name, value) -> params.append(';').append(name).append('=').append(value));
            return String.join("|", "gspu", saved.id(), saved.item(), saved.slot().name(), behavior,
                Integer.toString(saved.tier()), Integer.toString(saved.value()), Double.toString(saved.multiplier()),
                saved.generatedItem(), saved.generatedFluid(), params.toString());
        }
    }

    public static Definition setupDefinition(Level level, String token) {
        Installed installed = read(token);
        return installed == null ? null : installed.active(level);
    }

    static Installed read(String saved) {
        if (!saved.startsWith("gspu|")) {
            var fallback = definition(null, saved);
            return fallback == null ? null : new Installed(fallback);
        }
        String[] fields = saved.split("\\|", -1);
        if (fields.length != 11 || !PylonUpgradePlatform.validId(fields[1]) || !PylonUpgradePlatform.validId(fields[2])) return null;
        try {
            var parameters = new LinkedHashMap<String, Integer>();
            for (String part : fields[10].split(";")) {
                if (part.isEmpty()) continue;
                String[] pair = part.split("=", 2);
                if (pair.length == 2) parameters.put(pair[0], Integer.parseInt(pair[1]));
            }
            boolean enabled = !fields[4].startsWith("!");
            return new Installed(new Definition(fields[1], fields[2], PylonUpgrade.Slot.valueOf(fields[3]),
                PylonUpgrade.byId(enabled ? fields[4] : fields[4].substring(1)), Integer.parseInt(fields[5]), Integer.parseInt(fields[6]),
                Double.parseDouble(fields[7]), Map.copyOf(parameters), fields[8], fields[9], "", "", "", 0), enabled);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
