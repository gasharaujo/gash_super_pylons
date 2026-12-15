package net.gasharaujo.superpylons;

import java.util.EnumMap;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.config.ModConfig;
import java.util.Map;
import java.util.function.Supplier;
import net.gasharaujo.superpylons.block.PylonFilterMenu;
import net.gasharaujo.superpylons.block.PylonToolActions.Kind;
import net.gasharaujo.superpylons.block.PylonToolItem;
import net.gasharaujo.superpylons.block.PylonUpgrade;
import net.gasharaujo.superpylons.block.PylonExperienceStorage;
import net.gasharaujo.superpylons.block.PylonXpFluidRegistration;
import net.gasharaujo.superpylons.block.PylonBreaker;
import net.gasharaujo.superpylons.compat.PylonTreeChop;
import net.gasharaujo.superpylons.block.PylonDispenseAim;
import net.gasharaujo.superpylons.block.PylonUpgradeItem;

import com.mojang.logging.LogUtils;
import net.gasharaujo.superpylons.block.SuperPylonBlock;
import net.gasharaujo.superpylons.block.SuperPylonBlockEntity;
import net.gasharaujo.superpylons.compat.PylonProbeProvider;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.event.lifecycle.InterModEnqueueEvent;
import net.gasharaujo.superpylons.block.SuperPylonBlockItem;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.CapabilityManager;
import net.minecraftforge.common.capabilities.CapabilityToken;
import net.minecraftforge.common.capabilities.RegisterCapabilitiesEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraft.world.InteractionResult;
import net.minecraftforge.eventbus.api.Event.Result;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import org.slf4j.Logger;

@Mod(SuperPylonsMod.MOD_ID)
public final class SuperPylonsMod {
    public static final Capability<PylonExperienceStorage> EXPERIENCE =
        CapabilityManager.get(new CapabilityToken<>() {});
    public static final String MOD_ID = "gash_super_pylons";
    private static final ForgeConfigSpec SERVER_CONFIG;
    public static final ForgeConfigSpec.BooleanValue GRINDSTONE_CONSUMES_BOOKS;

    static {
        var builder = new ForgeConfigSpec.Builder();
        GRINDSTONE_CONSUMES_BOOKS = builder.comment("Require and consume one plain book per enchanted book made by Super Grindstone.")
            .define("grindstoneConsumesBooks", false);
        SERVER_CONFIG = builder.build();
    }
    private static final Logger LOGGER = LogUtils.getLogger();

    public static final DeferredRegister<Block> BLOCKS = DeferredRegister.create(ForgeRegistries.BLOCKS, MOD_ID);
    public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, MOD_ID);
    public static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES =
        DeferredRegister.create(ForgeRegistries.BLOCK_ENTITY_TYPES, MOD_ID);
    public static final RegistryObject<SuperPylonBlock> SUPER_PYLON = BLOCKS.register("super_pylon", () ->
        new SuperPylonBlock(BlockBehaviour.Properties.copy(Blocks.IRON_BLOCK).noOcclusion().explosionResistance(3600000.0F)));
    public static final RegistryObject<BlockItem> SUPER_PYLON_ITEM = ITEMS.register("super_pylon", () ->
        new SuperPylonBlockItem(SUPER_PYLON.get(), new Item.Properties()));
    public static final RegistryObject<SuperPylonBlock> PYLON_HUB = BLOCKS.register("pylon_hub", () ->
        new SuperPylonBlock(BlockBehaviour.Properties.copy(Blocks.REINFORCED_DEEPSLATE).noOcclusion()));
    public static final RegistryObject<BlockItem> PYLON_HUB_ITEM = ITEMS.register("pylon_hub", () ->
        new BlockItem(PYLON_HUB.get(), new Item.Properties()));
    public static final RegistryObject<BlockEntityType<SuperPylonBlockEntity>> SUPER_PYLON_ENTITY =
        BLOCK_ENTITIES.register("super_pylon", () ->
            BlockEntityType.Builder.of(SuperPylonBlockEntity::new, SUPER_PYLON.get(), PYLON_HUB.get()).build(null));

    private static final DeferredRegister<MenuType<?>> MENUS = DeferredRegister.create(ForgeRegistries.MENU_TYPES, MOD_ID);
    public static final RegistryObject<MenuType<PylonFilterMenu>> FILTER_MENU = MENUS.register("pylon_filter",
        () -> new MenuType<>(PylonFilterMenu::new, FeatureFlags.DEFAULT_FLAGS));

    public static final Supplier<? extends Item> WRENCH =
        ITEMS.register("wrench", () -> new PylonToolItem(Kind.WRENCH, new Item.Properties()));
    public static final Supplier<? extends Item> PAINT_TOOL =
        ITEMS.register("paint_tool", () -> new PylonToolItem(Kind.PAINT, new Item.Properties()));
    public static final Supplier<? extends Item> COPY_PASTE_TOOL =
        ITEMS.register("copy_paste_tool", () -> new PylonToolItem(Kind.COPY, new Item.Properties()));
    public static final Supplier<? extends Item> ENERGY_WIRE =
        ITEMS.register("energy_wire", () -> new PylonToolItem(Kind.ENERGY, new Item.Properties()));
    public static final Supplier<? extends Item> ITEM_WIRE =
        ITEMS.register("item_wire", () -> new PylonToolItem(Kind.ITEM, new Item.Properties()));
    public static final Supplier<? extends Item> FLUID_WIRE =
        ITEMS.register("fluid_wire", () -> new PylonToolItem(Kind.FLUID, new Item.Properties()));
    public static final Supplier<? extends Item> XP_WIRE =
        ITEMS.register("xp_wire", () -> new PylonToolItem(Kind.XP, new Item.Properties()));
    public static final Supplier<? extends Item> UPGRADE_BASE =
        ITEMS.register("upgrade_base", () -> new Item(new Item.Properties()));
    public static final Map<PylonUpgrade, Supplier<? extends Item>> UPGRADES = registerUpgrades();

    private static final DeferredRegister<CreativeModeTab> CREATIVE_TABS =
        DeferredRegister.create(Registries.CREATIVE_MODE_TAB, MOD_ID);
    public static final Supplier<CreativeModeTab> CREATIVE_TAB = CREATIVE_TABS.register("main", () -> CreativeModeTab.builder()
        .title(Component.translatable("item_group.gash_super_pylons.main"))
        .icon(() -> new ItemStack(SUPER_PYLON_ITEM.get()))
        .displayItems((parameters, output) -> {
            ITEMS.getEntries().forEach(item -> output.accept(item.get()));
            if (parameters.hasPermissions()) output.accept(net.minecraft.world.item.Items.COMMAND_BLOCK);
        })
        .build());

    private static Map<PylonUpgrade, Supplier<? extends Item>> registerUpgrades() {
        Map<PylonUpgrade, Supplier<? extends Item>> items = new EnumMap<>(PylonUpgrade.class);
        for (PylonUpgrade upgrade : PylonUpgrade.registrationOrder()) {
            if (upgrade == PylonUpgrade.CREATIVE_STORAGE) {
                items.put(upgrade, () -> net.minecraft.world.item.Items.COMMAND_BLOCK);
                continue;
            }
            items.put(upgrade, ITEMS.register(upgrade.id(), () -> new PylonUpgradeItem(upgrade, new Item.Properties())));
        }
        return items;
    }

    public SuperPylonsMod() {
        IEventBus bus = FMLJavaModLoadingContext.get().getModEventBus();
        ModLoadingContext.get().registerConfig(ModConfig.Type.SERVER, SERVER_CONFIG);
        BLOCKS.register(bus);
        ITEMS.register(bus);
        BLOCK_ENTITIES.register(bus);
        MENUS.register(bus);
        CREATIVE_TABS.register(bus);
        PylonXpFluidRegistration.register(bus);
        PylonControls.register();
        MinecraftForge.EVENT_BUS.addListener(PylonControls::syncCrush);
        MinecraftForge.EVENT_BUS.addListener(PylonControls::tagsUpdated);
        bus.addListener((RegisterCapabilitiesEvent event) -> event.register(PylonExperienceStorage.class));
        MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST,
            (EntityJoinLevelEvent event) -> {
                PylonBreaker.trackDrop(event.getLevel(), event.getEntity());
                PylonDispenseAim.onSpawn(event.getLevel(), event.getEntity());
            });
        MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, this::installWorkTool);
        bus.addListener(this::enqueueIntegrations);
        LOGGER.info("Gash's Super Pylons loaded ({})", MOD_ID);
    }

    private void installWorkTool(PlayerInteractEvent.RightClickBlock event) {
        if (event.getUseBlock() == Result.DENY || event.getUseItem() == Result.DENY) return;
        var level = event.getLevel();
        if (level.getBlockEntity(event.getPos()) instanceof SuperPylonBlockEntity pylon &&
            pylon.tryInstallWorkTool(event.getEntity(), event.getHand())) {
            event.setCancellationResult(InteractionResult.sidedSuccess(level.isClientSide()));
            event.setCanceled(true);
        }
    }

    private void enqueueIntegrations(InterModEnqueueEvent event) {
        if (ModList.get().isLoaded("bibliomania") && ModList.get().isLoaded("mowlib")) {
            net.gasharaujo.superpylons.compat.PylonReadingGlasses.register();
        }
        if (ModList.get().isLoaded("treechop")) {
            PylonTreeChop.register((eventType, isHarvester) -> MinecraftForge.EVENT_BUS.addListener(
                EventPriority.HIGHEST, false, eventType.asSubclass(Event.class), chop -> {
                    if (isHarvester.test(chop)) chop.setCanceled(true);
                }));
        }
        if (ModList.get().isLoaded("theoneprobe")) {
            PylonProbeProvider.enqueueRegistration();
        }
    }
}
