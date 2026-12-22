package net.gasharaujo.superpylons.block;

import com.mojang.authlib.GameProfile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.List;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.IntBinaryOperator;
import java.util.function.IntUnaryOperator;
import java.util.stream.Collectors;
import net.gasharaujo.superpylons.SuperPylonsMod;
import net.gasharaujo.superpylons.block.PylonUpgradeData.Definition;
import net.gasharaujo.superpylons.block.PylonUpgradeData.Installed;
import net.gasharaujo.superpylons.compat.PylonAgriCraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BonemealableBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

public abstract class PylonBlockEntityBase extends BlockEntity implements PylonExperienceStorage {
    private static final GameProfile AUTOMATION_PROFILE =
        new GameProfile(UUID.fromString("507ad2bf-5600-42ed-9fc4-4b7076fc34b5"), "[Super Pylon]");
    private static final int BASE_FLUID_CAPACITY_MB = 32_000;
    private static final int BASE_XP_CAPACITY = 32_000;
    private static final int CONFIRM_TICKS = 100;
    private static final int MAX_LOOSE_STACKS = 64;
    private static final int SMELT_ENERGY_COST = 1000;
    private static final int FURNACE_TICKS_PER_ITEM = 200;
    private static final long PROCESSING_SLICE_NANOS = 40_000_000L;
    private static final int XP_PER_BOTTLE = 7;
    private static final int EXCAVATION_SCAN_BUDGET = 4096;
    private static final int EXTERNAL_ITEM_ATTEMPTS = 256;
    private static final int EXTERNAL_ITEM_BATCH = 4096;
    static final int FILTER_SIZE = 27;

    private final PylonHub hub = new PylonHub(this);
    protected final PylonContents contents = new PylonContents(this::isCreativeStorage, this::getItemCapacity);
    protected final PylonEnergy energy = new PylonEnergy(this::isCreativeStorage);
    protected final List<ItemStack> outputBuffer = new ArrayList<>();
    protected final PylonContents bulkProcessingOutput = new PylonContents();
    protected final SimpleContainer filter = new SimpleContainer(FILTER_SIZE);
    private final String[] filterTags = new String[FILTER_SIZE];
    protected boolean allowList;
    protected long smeltFuel;
    private IdleProcessingInputs idleProcessingInputs;
    private int nextProcessingSlot;
    private Block paint = Blocks.IRON_BLOCK;
    private Direction workDirection = Direction.DOWN;
    private int forcedRadius;
    private UUID wireId = UUID.randomUUID();
    private final List<PylonWire> wires = new ArrayList<>();
    private final List<PylonWire> wireInputs = new ArrayList<>();
    private ItemStack breakTool = ItemStack.EMPTY;
    private ItemStack furnaceAttachment = ItemStack.EMPTY;
    private int excavationCursor;
    private final List<Auxiliary> auxiliaries = new ArrayList<>(2);
    private Auxiliary workshopOwner;
    private final List<ItemStack> shelves = new ArrayList<>();
    private String workshopStatus = "connections";
    private long workshopCost;
    private final EnumMap<PylonUpgrade.Slot, Installed> upgrades = new EnumMap<>(PylonUpgrade.Slot.class);
    private long experience;
    private int experienceRemainder;
    private String experienceFluid = "";
    private boolean energyUpdatePending;
    private int lastAnalogSignal = -1;
    private int lastRedstoneSignal = -1;
    private UUID warnedPlayer;
    private long warningExpires;
    private boolean contentsDropped;
    private int itemImportSlot;
    private int itemExportSlot;
    private boolean scanningExternalItems;
    private boolean syncAfterItemScan;
    private boolean packedDrop;

    protected PylonBlockEntityBase(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    public boolean isHub() { return getBlockState().is(SuperPylonsMod.PYLON_HUB.get()); }

    public int hubRange() {
        Definition range = getUpgradeDefinition(PylonUpgrade.Slot.RANGE);
        return range == null ? 16 : range.parameter("hub_radius", 16 * (1 + range.tier()));
    }

    protected PylonHub hub() { return hub; }

    public Component hubStatus() { return hub.summary(); }

    protected void loadHub(String upgrades, String anchor, String links) {
        loadUpgrades(upgrades);
        loadDecorations("", anchor, "");
        hub.load(links);
    }

    private static boolean hubUpgrade(Definition upgrade) {
        return upgrade.slot() == PylonUpgrade.Slot.RANGE || upgrade.behavior() == PylonUpgrade.SUPER;
    }

    public boolean isCreativeStorage() { return (getUpgrade(PylonUpgrade.Slot.CREATIVE) != null); }
    public boolean hasBulkTransfer() { return storageCapacity(1) == Long.MAX_VALUE; }
    public long getAvailableItemCount() { return contents.available(); }
    public int getAvailableEnergy() { return (int) Math.min(Integer.MAX_VALUE, getAvailableEnergyLong()); }
    public long getAvailableEnergyLong() { return energy.available(getEnergyCapacityLong()); }
    public long getAvailableExperience() {
        return isCreativeStorage() && hasExperience() ? Math.max(experience, getExperienceCapacity()) : experience;
    }
    public long getStoredCount() { return contents.count(); }
    public ItemStack getStoredItem() { return contents.displayItem(); }
    public long getItemCapacity() {
        return itemCapacity(contents.stackLimit());
    }

    protected long getItemCapacity(ItemStack stack) {
        return itemCapacity(stack.isEmpty() ? contents.stackLimit() : stack.getMaxStackSize());
    }

    private long itemCapacity(int stackSize) {
        return isWorkshop() ? 1 : itemCapacity(getUpgradeDefinition(PylonUpgrade.Slot.STORAGE), stackSize);
    }

    public PylonUpgrade getGenerator() { return getUpgrade(PylonUpgrade.Slot.GENERATOR); }
    public PylonUpgrade getSpecialty() { return getUpgrade(PylonUpgrade.Slot.SPECIALTY); }
    public PylonUpgrade getProcessing() { return getUpgrade(PylonUpgrade.Slot.PROCESSING); }
    public boolean canUseProcessingCalculator() {
        return !isHub() && !isVoid() && getProcessing() != null &&
            getSpecialty() != PylonUpgrade.GRINDSTONE && hasItemStorage();
    }

    public int processingQuantityTier() {
        Definition quantity = getUpgradeDefinition(PylonUpgrade.Slot.QUANTITY);
        return quantity == null ? 0 : quantity.tier();
    }
    public double getFuelUses() { return (double) smeltFuel / FURNACE_TICKS_PER_ITEM; }
    public boolean hasSuperUpgrade() { return (getUpgrade(PylonUpgrade.Slot.SUPER) != null); }

    public List<ItemStack> getShelfItems() { return shelves.stream().map(ItemStack::copy).toList(); }
    public String getWorkshopStatus() { return contents.isWorkshopOutput() ? "complete" : workshopStatus; }
    public long getWorkshopCost() {
        return contents.isWorkshopOutput() || workshopStatus.equals("xp") ? workshopCost : 0;
    }
    public int getEnchantmentPower() {
        Definition capacity = getUpgradeDefinition(PylonUpgrade.Slot.STORAGE);
        return capacity == null || capacity.behavior() != null && capacity.behavior().isStorageDowngrade() ? 1 : capacity.tier() == 6 ? 100 : capacity.tier() * 10;
    }
    public int getMinimumEnchantments() {
        if (!hasSuperUpgrade()) return 1;
        Definition quantity = getUpgradeDefinition(PylonUpgrade.Slot.QUANTITY);
        return quantity == null ? 1 : quantity.tier() + 1;
    }

    protected void loadWorkshopStatus(String status, long cost) {
        if (status.equals("complete") && isWorkshop()) {
            contents.markWorkshopOutput();
            status = "input";
        }
        workshopStatus = List.of("connections", "input", "lapis", "second_item", "no_result", "xp", "books", "xp_full").contains(status)
            ? status : "connections";
        workshopCost = Math.max(0, cost);
    }

    protected void loadShelfItems(List<ItemStack> saved) {
        shelves.clear();
        if (getSpecialty() != PylonUpgrade.ENCHANTING) return;
        for (ItemStack shelf : saved) {
            if (shelves.size() == 64) break;
            if (PylonShelfEffects.isShelf(shelf)) shelves.add(shelf.copyWithCount(1));
        }
    }

    public int dropDistance() {
        Definition range = getUpgradeDefinition(PylonUpgrade.Slot.RANGE);
        return range == null ? 1 : Math.max(1, Math.min(64, range.parameter("drop_distance", range.tier() + 1)));
    }

    public Definition getUpgradeDefinition(PylonUpgrade.Slot slot) {
        var installed = upgrades.get(slot);
        return installed == null ? null : installed.active(level);
    }

    public PylonUpgrade getUpgrade(PylonUpgrade.Slot slot) {
        var definition = getUpgradeDefinition(slot);
        return definition == null ? null : definition.behavior();
    }

    public boolean hasUpgradeSlot(PylonUpgrade.Slot slot) { return upgrades.containsKey(slot); }
    public boolean hasAnyUpgrades() { return !upgrades.isEmpty(); }

    public List<Definition> getInstalledUpgradeDefinitions() {
        return upgrades.values().stream().map(upgrade -> upgrade.active(level)).filter(java.util.Objects::nonNull).toList();
    }

    public List<PylonUpgrade> getInstalledUpgrades() {
        return getInstalledUpgradeDefinitions().stream().map(Definition::behavior).filter(java.util.Objects::nonNull).toList();
    }

    public int upgradeValue(PylonUpgrade.Slot slot, int fallback, int min, int max) {
        var definition = getUpgradeDefinition(slot);
        return definition == null ? fallback : definition.scaledValue(min, max);
    }

    public List<BlockPos> debugAuxiliaries() {
        if (isHub()) return hub.positions();
        return auxiliaries.stream().map(Auxiliary::pos).toList();
    }

    public long storageCapacity(int base) {
        return storageCapacity(base, getUpgradeDefinition(PylonUpgrade.Slot.STORAGE));
    }

    public static long storageCapacity(int base, Definition storage) {
        if (storage == null) return base;
        var behavior = storage.behavior();
        if (storage.parameter("unlimited", behavior == PylonUpgrade.STORAGE_6 ? 1 : 0) != 0) return Long.MAX_VALUE;
        if (behavior != null && behavior.isStorageDowngrade()) return base;
        return (long) base * storage.scaledValue(1, Integer.MAX_VALUE);
    }

    private static long itemCapacity(Definition storage, int stackSize) {
        if (storage != null && storage.behavior() == PylonUpgrade.STORAGE_DOWNGRADE_1)
            return storage.scaled(storage.value() == 0 ? stackSize : storage.value(), 1, Integer.MAX_VALUE);
        if (storage != null && storage.behavior() == PylonUpgrade.STORAGE_DOWNGRADE_2)
            return storage.scaled(Math.max(1, storage.value()), 1, Integer.MAX_VALUE);
        return storageCapacity(PylonContents.CAPACITY, storage);
    }

    public ItemStack getBreakTool() { return breakTool.copy(); }
    public ItemStack getFurnaceAttachment() { return furnaceAttachment.copy(); }

    protected void loadFurnaceAttachment(ItemStack attachment) {
        furnaceAttachment = getProcessing() == PylonUpgrade.SMELT && isFurnaceAttachment(attachment) ?
            attachment.copyWithCount(1) : ItemStack.EMPTY;
    }

    protected int excavationCursor() { return excavationCursor; }

    protected void loadExcavationCursor(int cursor) { excavationCursor = Math.max(0, cursor); }

    private static boolean isFurnaceAttachment(ItemStack stack) {
        return stack.is(Items.BLAST_FURNACE) || stack.is(Items.SMOKER);
    }

    protected void loadBreakTool(ItemStack tool) {
        boolean valid = getSpecialty() == PylonUpgrade.BREAK && PylonItemRules.isMiningTool(tool) ||
            getSpecialty() == PylonUpgrade.HARVESTER && PylonItemRules.isWeapon(tool);
        breakTool = valid ? tool.copyWithCount(1) : ItemStack.EMPTY;
    }

    public Block framePaint() { return paint; }
    public List<PylonWire> outgoingWires() { return List.copyOf(wires); }

    public Direction workDirection() { return workDirection; }

    void setWorkDirection(Direction direction) {
        if (direction == workDirection) return;
        workDirection = direction;
        capabilitiesChanged();
        sync();
    }

    protected void loadWorkDirection(String value) {
        workDirection = Direction.DOWN;
        for (Direction direction : Direction.values()) {
            if (direction.getSerializedName().equals(value)) workDirection = direction;
        }
    }

    protected BlockPos workTarget() { return worldPosition.relative(workDirection); }

    protected int forcedRadius() { return forcedRadius; }

    public int chunkLoadingRange() {
        var upgrade = getUpgradeDefinition(PylonUpgrade.Slot.CHUNK_LOADER);
        return upgrade == null ? 0 : upgrade.scaled(upgrade.parameter("radius", range()), 1, 8);
    }

    protected void loadForcedRadius(int radius) { forcedRadius = Math.max(0, Math.min(8, radius)); }

    protected abstract void forceChunk(ServerLevel server, int x, int z, boolean add);

    private void updateChunkLoading() {
        if (level instanceof ServerLevel server) {
            updateChunkLoading(server, automationPaused() ? 0 : chunkLoadingRange());
        }
    }

    private void updateChunkLoading(ServerLevel server, int radius) {
        if (radius == forcedRadius) return;
        int edge = Math.max(radius, forcedRadius);
        int chunkX = worldPosition.getX() >> 4;
        int chunkZ = worldPosition.getZ() >> 4;
        for (int x = -edge; x <= edge; x++) {
            for (int z = -edge; z <= edge; z++) {
                int distance = Math.max(Math.abs(x), Math.abs(z));
                boolean previous = forcedRadius > 0 && distance <= forcedRadius;
                boolean next = radius > 0 && distance <= radius;
                if (previous != next) forceChunk(server, chunkX + x, chunkZ + z, next);
            }
        }
        forcedRadius = radius;
        setChanged();
    }
    UUID wireId() { return wireId; }

    private record Auxiliary(BlockPos pos, UUID id) {}

    public boolean isWorkshop() {
        PylonUpgrade specialty = getSpecialty();
        return specialty != null && specialty.isWorkshop();
    }

    boolean linkAuxiliary(PylonBlockEntityBase target, Player player) {
        if (isHub()) {
            hub.toggle(target, player);
            return false;
        }
        if (!isWorkshop() || target.isHub() || target.isWorkshop() || !validAuxiliaryPosition(target.worldPosition)) {
            warn(player, "workshop_invalid");
            return false;
        }
        Auxiliary link = new Auxiliary(target.worldPosition, target.wireId);
        int maximum = getSpecialty() == PylonUpgrade.ENCHANTING && hasSuperUpgrade() ? 3 : 2;
        if (auxiliaries.contains(link)) return auxiliaries.size() >= maximum;
        int vacant = -1;
        for (int i = 0; i < Math.min(maximum, auxiliaries.size()); i++) {
            Auxiliary old = auxiliaries.get(i);
            if (level.hasChunkAt(old.pos()) && auxiliary(old) == null) { vacant = i; break; }
        }
        if ((auxiliaries.size() >= maximum && vacant < 0) || target.workshop() != null) {
            warn(player, "workshop_full");
            return false;
        }
        if (vacant >= 0) auxiliaries.set(vacant, link);
        else auxiliaries.add(link);
        target.workshopOwner = new Auxiliary(worldPosition, wireId);
        target.sync();
        warn(player, "workshop_linked");
        sync();
        return auxiliaries.size() == maximum;
    }

    private boolean validAuxiliaryPosition(BlockPos pos) {
        double distance = worldPosition.distSqr(pos);
        return distance >= 1 && distance <= 25;
    }

    private PylonBlockEntityBase auxiliary(Auxiliary link) {
        if (level.hasChunkAt(link.pos()) && validAuxiliaryPosition(link.pos()) &&
            level.getBlockEntity(link.pos()) instanceof PylonBlockEntityBase target && link.id().equals(target.wireId) &&
            !target.isWorkshop()) return target;
        return null;
    }

    private PylonBlockEntityBase workshop() {
        if (level == null || isWorkshop() || workshopOwner == null || !level.hasChunkAt(workshopOwner.pos())) return null;
        Auxiliary self = new Auxiliary(worldPosition, wireId);
        if (level.getBlockEntity(workshopOwner.pos()) instanceof PylonBlockEntityBase candidate &&
            candidate.wireId.equals(workshopOwner.id()) && candidate.isWorkshop() &&
            candidate.auxiliaries.contains(self) && candidate.validAuxiliaryPosition(worldPosition)) {
            return candidate;
        }
        return null;
    }

    public PylonUpgrade auxiliaryMode() {
        PylonBlockEntityBase source = workshop();
        if (source != null && source.auxiliaries.indexOf(new Auxiliary(worldPosition, wireId)) == 2) return null;
        return source == null ? null : source.getSpecialty();
    }

    private void refreshWorkshopLinks() {
        for (Auxiliary link : auxiliaries) {
            PylonBlockEntityBase target = auxiliary(link);
            Auxiliary owner = new Auxiliary(worldPosition, wireId);
            if (target != null && !owner.equals(target.workshopOwner)) {
                target.workshopOwner = owner;
                target.sync();
            }
        }
    }

    private void clearWorkshopLinks() {
        for (Auxiliary link : auxiliaries) {
            PylonBlockEntityBase target = auxiliary(link);
            if (target != null && new Auxiliary(worldPosition, wireId).equals(target.workshopOwner)) {
                target.workshopOwner = null;
                target.sync();
            }
        }
        auxiliaries.clear();
    }

    private void trimWorkshopLinks() {
        int maximum = getSpecialty() == PylonUpgrade.ENCHANTING && hasSuperUpgrade() ? 3 : 2;
        while (auxiliaries.size() > maximum) {
            Auxiliary link = auxiliaries.remove(auxiliaries.size() - 1);
            PylonBlockEntityBase target = auxiliary(link);
            if (target != null && new Auxiliary(worldPosition, wireId).equals(target.workshopOwner)) {
                target.workshopOwner = null;
                target.sync();
            }
        }
    }

    protected String saveWorkshopOwner() {
        return workshopOwner == null ? "" : workshopOwner.pos().asLong() + ":" + workshopOwner.id();
    }

    protected void loadWorkshopOwner(String value) {
        workshopOwner = null;
        String[] parts = value.split(":");
        if (parts.length != 2) return;
        try {
            workshopOwner = new Auxiliary(BlockPos.of(Long.parseLong(parts[0])), UUID.fromString(parts[1]));
        } catch (IllegalArgumentException ignored) {
            // Ignore malformed workshop owners.
        }
    }

    private void emitEnchantingParticles(ServerLevel server) {
        if (auxiliaries.size() < 2 || server.getGameTime() % 4 != 0) return;
        PylonBlockEntityBase first = auxiliary(auxiliaries.get(0));
        PylonBlockEntityBase second = auxiliary(auxiliaries.get(1));
        if (first == null || second == null || !(first.suppliesLapis() && second.experience > 0 ||
            second.suppliesLapis() && first.experience > 0)) return;
        for (Auxiliary link : auxiliaries.subList(0, 2)) {
            double x = link.pos().getX() - worldPosition.getX();
            double y = link.pos().getY() - worldPosition.getY() + .1;
            double z = link.pos().getZ() - worldPosition.getZ();
            server.sendParticles(ParticleTypes.ENCHANT, worldPosition.getX() + .5, worldPosition.getY() + .67,
                worldPosition.getZ() + .5, 0, x, y, z, 1);
        }
    }

    private void emitGrindstoneParticles(ServerLevel server) {
        if (auxiliaries.size() < 2 || getStoredCount() == 0 || contents.isWorkshopOutput() ||
            server.getGameTime() % 4 != 0) return;
        for (Auxiliary link : auxiliaries) {
            if (auxiliary(link) == null) continue;
            BlockPos target = link.pos();
            server.sendParticles(ParticleTypes.ENCHANT, target.getX() + .5, target.getY() + .67, target.getZ() + .5,
                0, worldPosition.getX() - target.getX(), worldPosition.getY() - target.getY(),
                worldPosition.getZ() - target.getZ(), 1);
        }
    }

    private boolean suppliesLapis() { return getStoredCount() > 0 && getStoredItem().is(Items.LAPIS_LAZULI); }

    private void workshopStatus(String status, long cost) {
        if (status.equals(workshopStatus) && cost == workshopCost) return;
        workshopStatus = status;
        workshopCost = cost;
        sync();
    }

    private void operateWorkshop(ServerLevel server) {
        if (contents.isWorkshopOutput()) {
            if (exportWorkshopOutput(server) && !isRemoved()) sync();
            return;
        }
        if (auxiliaries.size() < 2) { workshopStatus("connections", 0); return; }
        PylonBlockEntityBase first = auxiliary(auxiliaries.get(0));
        PylonBlockEntityBase second = auxiliary(auxiliaries.get(1));
        if (first == null || second == null || first.isXpTank() == second.isXpTank()) {
            workshopStatus("connections", 0);
            return;
        }
        PylonBlockEntityBase xp = first.isXpTank() ? first : second;
        PylonBlockEntityBase material = first.isXpTank() ? second : first;
        if (getStoredCount() == 0) { workshopStatus("input", 0); return; }
        if (getSpecialty() == PylonUpgrade.GRINDSTONE) {
            operateGrindstone(server, xp, material);
            return;
        }
        boolean enchanting = getSpecialty() == PylonUpgrade.ENCHANTING;
        if (enchanting ? !material.suppliesLapis() : material.getStoredCount() == 0) {
            workshopStatus(enchanting ? "lapis" : "second_item", 0);
            return;
        }
        ItemStack blacklist = ItemStack.EMPTY;
        if (enchanting && hasSuperUpgrade() && auxiliaries.size() >= 3) {
            PylonBlockEntityBase third = auxiliary(auxiliaries.get(2));
            if (third == null) { workshopStatus("connections", 0); return; }
            blacklist = third.getStoredItem();
        }
        PylonWorkshopResult result = enchanting ?
            PylonEnchanting.enchant(server, worldPosition, getStoredItem(), getEnchantmentPower(),
                getMinimumEnchantments(), blacklist, shelves) :
            PylonEnchanting.anvil(getAutomationPlayer(server, AUTOMATION_PROFILE), getStoredItem(), material.getStoredItem(),
                hasSuperUpgrade());
        if (result == null) { workshopStatus("no_result", 0); return; }
        long cost = PylonExperience.pointsAtLevel((int) Math.min(1_000_000, result.levels()));
        if (xp.getAvailableExperience() < cost) { workshopStatus("xp", cost); return; }
        contents.restore(result.item(), 1, getItemCapacity());
        contents.markWorkshopOutput();
        if (!xp.isCreativeStorage()) xp.experience -= cost;
        xp.sync();
        if (enchanting || !hasSuperUpgrade() || !material.getStoredItem().is(Items.ENCHANTED_BOOK)) {
            material.contents.remove(1);
            material.sync();
        }
        workshopStatus = "input";
        workshopCost = cost;
        exportWorkshopOutput(server);
        if (!isRemoved()) sync();
    }

    private void operateGrindstone(ServerLevel server, PylonBlockEntityBase xp, PylonBlockEntityBase material) {
        boolean capture = hasSuperUpgrade();
        var result = PylonEnchanting.grindstone(server, getStoredItem(), capture, getMinimumEnchantments());
        if (result == null) { workshopStatus("no_result", 0); return; }
        boolean consumeBooks = capture && SuperPylonsMod.GRINDSTONE_CONSUMES_BOOKS.get();
        if (consumeBooks && (!material.getStoredItem().is(Items.BOOK) ||
            material.getAvailableItemCount() < result.books().size())) {
            workshopStatus("books", 0);
            return;
        }
        if (!capture && xp.receiveExperience(result.experience(), true) < result.experience()) {
            workshopStatus("xp_full", 0);
            return;
        }
        contents.restore(result.item(), 1, getItemCapacity());
        contents.markWorkshopOutput();
        outputBuffer.addAll(result.books());
        if (consumeBooks) {
            material.contents.remove(result.books().size());
            material.sync();
        }
        if (!capture) xp.receiveExperience(result.experience(), false);
        workshopStatus = "input";
        workshopCost = 0;
        exportWorkshopOutput(server);
        flushGrindstoneBooks(server);
        if (!isRemoved()) sync();
    }

    private void flushGrindstoneBooks(ServerLevel server) {
        if (outputBuffer.isEmpty()) return;
        for (Auxiliary link : auxiliaries) {
            if (link.pos().equals(workTarget())) return;
        }
        var output = workOutput(server);
        if (output != null) flushOutput(output);
    }

    private boolean exportWorkshopOutput(ServerLevel server) {
        BlockPos target = workTarget();
        for (Auxiliary link : auxiliaries) {
            if (link.pos().equals(target) && auxiliary(link) != null) return false;
        }
        var output = workOutput(server);
        if (output == null || !output.apply(contents.peek(1), true).isEmpty() ||
            !contents.isWorkshopOutput() || isRemoved()) return false;
        boolean copied = isCreativeStorage();
        ItemStack remainder = output.apply(contents.extract(1), false);
        if (remainder.isEmpty()) return true;
        if (!copied) {
            if (!isRemoved() && getStoredCount() == 0) {
                contents.restore(remainder, 1, getItemCapacity());
                if (isWorkshop()) contents.markWorkshopOutput();
            } else {
                Block.popResource(server, worldPosition, remainder);
                return true;
            }
        }
        return false;
    }

    protected String saveAuxiliaries() {
        StringJoiner data = new StringJoiner(",");
        for (Auxiliary link : auxiliaries) data.add(link.pos().asLong() + ":" + link.id());
        return data.toString();
    }

    protected void loadAuxiliaries(String saved) {
        auxiliaries.clear();
        if (!isWorkshop()) return;
        for (String entry : saved.split(",")) {
            String[] fields = entry.split(":");
            if (fields.length != 2 || auxiliaries.size() == 3) continue;
            try {
                Auxiliary link = new Auxiliary(BlockPos.of(Long.parseLong(fields[0])), UUID.fromString(fields[1]));
                if (!auxiliaries.contains(link)) auxiliaries.add(link);
            } catch (IllegalArgumentException ignored) {
                // Ignore malformed saved links.
            }
        }
    }

    void paintFrame(Block block) {
        Block next = block == null || block == getBlockState().getBlock() || block.defaultBlockState().isAir() ||
            block.defaultBlockState().getRenderShape() != RenderShape.MODEL ? Blocks.IRON_BLOCK : block;
        if (paint == next) return;
        paint = next;
        updatePaintedState();
        sync();
    }

    private void updatePaintedState() {
        boolean painted = paint != Blocks.IRON_BLOCK;
        BlockState state = getBlockState();
        if (state.getValue(PylonFrame.PAINTED) != painted) {
            level.setBlock(worldPosition, state.setValue(PylonFrame.PAINTED, painted), Block.UPDATE_ALL);
        }
    }

    protected String savePaint() { return paint == Blocks.IRON_BLOCK ? "" : BuiltInRegistries.BLOCK.getKey(paint).toString(); }
    protected String saveWireId() { return wireId.toString(); }

    protected String saveWires() {
        StringJoiner data = new StringJoiner(",");
        for (PylonWire wire : wires) data.add(wire.encode());
        return data.toString();
    }

    protected String saveWireInputs() {
        return wireInputs.stream().map(PylonWire::encode).collect(Collectors.joining(","));
    }

    protected void loadWireInputs(String saved) {
        wireInputs.clear();
        for (String entry : saved.split(",")) {
            PylonWire wire = PylonWire.decode(entry);
            if (wire != null && validWireDistance(wire.target()) && !wireInputs.contains(wire)) wireInputs.add(wire);
        }
    }

    protected void loadDecorations(String block, String anchor, String links) {
        paint = block.isEmpty() ? Blocks.IRON_BLOCK : PylonToolItem.blockById(block);
        try {
            if (!anchor.isEmpty()) wireId = UUID.fromString(anchor);
        } catch (IllegalArgumentException ignored) {
            // Keep the local anchor if the saved one is invalid.
        }
        wires.clear();
        for (String entry : links.split(",")) {
            PylonWire wire = PylonWire.decode(entry);
            if (wire != null && validWireDistance(wire.target()) && !wires.contains(wire)) wires.add(wire);
        }
    }

    private boolean validWireDistance(BlockPos target) {
        return !worldPosition.equals(target) && worldPosition.distSqr(target) <= PylonWire.MAX_LENGTH * PylonWire.MAX_LENGTH;
    }

    boolean connectWire(PylonWire.Type type, PylonBlockEntityBase target, Player player) {
        if (!validWireDistance(target.worldPosition)) {
            warn(player, "wire_distance");
            return false;
        }
        if (!supportsTransfer(type, false) || !target.supportsTransfer(type, true)) {
            warn(player, "wire_incompatible");
            return false;
        }
        wires.add(new PylonWire(type, target.worldPosition, target.wireId));
        target.recordWireInput(type, this);
        warn(player, "wire_connected");
        sync();
        return true;
    }

    boolean disconnectWire(PylonBlockEntityBase target, Player player) {
        boolean removedOutgoing = removeWiresTo(target, player);
        boolean removedIncoming = target.removeWiresTo(this, player);
        if (!removedOutgoing && !removedIncoming) return false;
        warn(player, "wire_removed");
        return true;
    }

    private boolean removeWiresTo(PylonBlockEntityBase target, Player player) {
        boolean removed = false;
        for (Iterator<PylonWire> iterator = wires.iterator(); iterator.hasNext();) {
            PylonWire wire = iterator.next();
            if (wire.target().equals(target.worldPosition) && wire.targetId().equals(target.wireId)) {
                iterator.remove();
                target.wireInputs.remove(new PylonWire(wire.type(), worldPosition, wireId));
                target.sync();
                PylonItemRules.returnToInventory(player, wire.type().itemStack());
                removed = true;
            }
        }
        if (removed) sync();
        return removed;
    }

    private void recordWireInput(PylonWire.Type type, PylonBlockEntityBase source) {
        PylonWire input = new PylonWire(type, source.worldPosition, source.wireId);
        if (!wireInputs.contains(input)) {
            wireInputs.add(input);
            sync();
        }
    }

    private boolean supportsTransfer(PylonWire.Type type, boolean input) {
        if (isVoid()) return input;
        return switch (type) {
            case ENERGY -> isEnergy();
            case FLUID -> isTank();
            case ITEM -> input ? hasItemStorage() : canExtractItems();
            case XP -> getSpecialty() == PylonUpgrade.XP_TANK;
        };
    }

    public boolean hasFilter() { return (getUpgrade(PylonUpgrade.Slot.FILTER) != null); }

    protected NonNullList<ItemStack> filterItems() {
        NonNullList<ItemStack> entries = NonNullList.withSize(FILTER_SIZE, ItemStack.EMPTY);
        for (int i = 0; i < FILTER_SIZE; i++) entries.set(i, filter.getItem(i));
        return entries;
    }

    protected void loadFilter(NonNullList<ItemStack> entries, boolean allowList) {
        clearFilter();
        this.allowList = hasFilter() && allowList;
        if (!hasFilter()) return;
        for (int i = 0; i < FILTER_SIZE; i++) filter.setItem(i, entries.get(i).copyWithCount(1));
    }

    String filterTag(int slot) { return filterTags[slot]; }

    void setFilterTag(int slot, String tag) {
        filterTags[slot] = tag;
        setChanged();
    }

    protected String saveFilterTags() {
        var saved = new StringJoiner(",");
        for (int i = 0; i < FILTER_SIZE; i++) {
            if (filterTags[i] != null) saved.add(i + "=" + filterTags[i]);
        }
        return saved.toString();
    }

    protected void loadFilterTags(String saved) {
        if (!hasFilter()) return;
        for (String entry : saved.split(",")) {
            String[] pair = entry.split("=", 2);
            if (pair.length != 2) continue;
            try {
                int slot = Integer.parseInt(pair[0]);
                if (slot >= 0 && slot < FILTER_SIZE && PylonItemRules.tags(filter.getItem(slot)).anyMatch(pair[1]::equals)) {
                    filterTags[slot] = pair[1];
                }
            } catch (NumberFormatException ignored) {
                // Skip malformed filter slots.
            }
        }
    }

    private void clearFilter() {
        filter.clearContent();
        Arrays.fill(filterTags, null);
    }

    public long getExperience() { return isHub() ? hub.experience(false) : experience; }

    public long getExperienceCapacity() {
        if (isHub()) return hub.experience(true);
        if (isVoid()) return Long.MAX_VALUE;
        return getSpecialty() == PylonUpgrade.XP_TANK ?
            storageCapacity(BASE_XP_CAPACITY) : 0;
    }

    public boolean isXpTank() { return getSpecialty() == PylonUpgrade.XP_TANK; }
    public boolean isVoid() { return getSpecialty() == PylonUpgrade.VOID; }

    private boolean hasExperience() { return experience > 0 || experienceRemainder > 0; }

    private long experienceSpace() { return Math.max(0, getExperienceCapacity() - experience); }

    private long wholeExperienceSpace() {
        return Math.max(0, experienceSpace() - (experienceRemainder > 0 ? 1 : 0));
    }

    protected record XpFluidState(long points, int remainder, String fluidId) {}

    protected XpFluidState xpFluidSnapshot() { return new XpFluidState(experience, experienceRemainder, experienceFluid); }

    protected void restoreXpFluid(XpFluidState state) {
        experience = state.points();
        experienceRemainder = state.remainder();
        experienceFluid = state.fluidId();
    }

    protected void loadXpFluid(int remainder, String fluidId) {
        experienceRemainder = isXpTank() ? Math.max(0, Math.min(PylonXpFluids.MILLIBUCKETS_PER_POINT - 1, remainder)) : 0;
        experienceFluid = isXpTank() ? fluidId : "";
    }

    protected Fluid preferredXpFluid() {
        return PylonXpFluids.preferred(experienceFluid);
    }

    protected long xpFluidCapacity() { return PylonXpFluids.millibuckets(getExperienceCapacity()); }

    protected long xpFluidAmount() {
        long whole = PylonXpFluids.millibuckets(experience);
        return whole > Long.MAX_VALUE - experienceRemainder ? Long.MAX_VALUE : whole + experienceRemainder;
    }

    protected long availableXpFluid() {
        return isCreativeStorage() && hasExperience() ? Math.max(xpFluidAmount(), xpFluidCapacity()) : xpFluidAmount();
    }

    protected int xpFluidLimit(boolean input, Fluid fluid, int requested) {
        return (int) xpFluidLimit(input, fluid, (long) requested);
    }

    protected long xpFluidLimit(boolean input, Fluid fluid, long requested) {
        if (!(level instanceof ServerLevel) || isRemoved() || !isXpTank() || requested <= 0 ||
            !(input ? PylonXpFluids.supports(fluid) : PylonXpFluids.canExport(fluid))) return 0;
        long available = input ? Math.max(0, PylonXpFluids.millibuckets(experienceSpace()) - experienceRemainder) : availableXpFluid();
        return Math.min(requested, available);
    }

    protected void moveXpFluid(boolean input, Fluid fluid, long amount) {
        int ratio = PylonXpFluids.MILLIBUCKETS_PER_POINT;
        if (input) {
            if (!hasExperience() || experienceFluid.isEmpty() ||
                experienceFluid.equals(PylonXpFluids.id(PylonXpFluidRegistration.FALLBACK.get()))) {
                experienceFluid = PylonXpFluids.id(fluid);
            }
            int remainder = experienceRemainder + (int) (amount % ratio);
            experience += amount / ratio + remainder / ratio;
            experienceRemainder = remainder % ratio;
        } else if (!isCreativeStorage()) {
            int remainder = experienceRemainder - (int) (amount % ratio);
            experience -= amount / ratio + (remainder < 0 ? 1 : 0);
            experienceRemainder = Math.floorMod(remainder, ratio);
        }
    }

    @Override
    public long receiveExperience(long points, boolean simulate) {
        if (!(level instanceof ServerLevel) || isRemoved() || points <= 0) return 0;
        if (isHub()) return hub.moveExperience(points, true, simulate);
        if (isVoid()) return points;
        long accepted = Math.min(points, wholeExperienceSpace());
        if (!simulate && accepted > 0) {
            experience += accepted;
            sync();
        }
        return accepted;
    }

    @Override
    public long extractExperience(long points, boolean simulate) {
        if (!(level instanceof ServerLevel) || isRemoved() || points <= 0) return 0;
        if (isHub()) return hub.moveExperience(points, false, simulate);
        long taken = Math.min(points, getAvailableExperience());
        if (!simulate && taken > 0 && !isCreativeStorage()) {
            experience -= taken;
            sync();
        }
        return taken;
    }

    public int comparatorSignal() {
        long amount = getAvailableItemCount();
        long capacity = getItemCapacity();
        if (isEnergy()) {
            amount = getAvailableEnergyLong();
            capacity = getEnergyCapacityLong();
        } else if (isTank()) {
            amount = isCreativeStorage() && getFluidAmount() > 0 ? getFluidCapacity() : getFluidAmount();
            capacity = getFluidCapacity();
        } else if (getSpecialty() == PylonUpgrade.XP_TANK) {
            amount = availableXpFluid();
            capacity = xpFluidCapacity();
        }
        return amount == 0 || capacity == 0 ? 0 : 1 + (int) Math.floor(14 * Math.min(1, (double) amount / capacity));
    }
    public boolean hasRedstoneLevel() { return (getUpgrade(PylonUpgrade.Slot.REDSTONE_LEVEL) != null); }

    public int redstoneSignal(Direction side) {
        if ((getUpgrade(PylonUpgrade.Slot.REDSTONE) != null) && side != workDirection) return 0;
        return Math.max(0, lastRedstoneSignal);
    }

    private boolean automationPaused() {
        if (!(getUpgrade(PylonUpgrade.Slot.REDSTONE) != null) || level == null) return false;
        if (!hasRedstoneLevel()) return level.hasNeighborSignal(worldPosition);
        for (Direction side : Direction.values()) {
            if (side != workDirection && level.getSignal(worldPosition.relative(side), side) > 0) return true;
        }
        return false;
    }

    private void updateRedstone(ServerLevel server) {
        int analog = comparatorSignal();
        if (analog != lastAnalogSignal) {
            lastAnalogSignal = analog;
            server.updateNeighbourForOutputSignal(worldPosition, getBlockState().getBlock());
        }
        BlockState state = getBlockState();
        if (state.getValue(PylonFrame.EMITTING) != hasRedstoneLevel()) {
            server.setBlock(worldPosition, state.setValue(PylonFrame.EMITTING, hasRedstoneLevel()), Block.UPDATE_ALL);
        }
        int signal = hasRedstoneLevel() && !automationPaused() ? analog : 0;
        if (signal != lastRedstoneSignal) {
            int previous = lastRedstoneSignal;
            lastRedstoneSignal = signal;
            if (signal > 0 || previous > 0) notifyRedstoneNeighbors(server);
        }
    }

    protected abstract void notifyRedstoneNeighbors(ServerLevel server);

    public boolean isEnergy() { return getUpgradeDefinition(PylonUpgrade.Slot.ENERGY) != null; }
    public int getEnergy() { return (int) Math.min(Integer.MAX_VALUE, getStoredEnergyLong()); }
    public long getStoredEnergyLong() { return energy.amount(); }

    public int getEnergyCapacity() {
        if (isVoid()) return Integer.MAX_VALUE;
        return (int) Math.min(Integer.MAX_VALUE, energyCapacity(getUpgradeDefinition(PylonUpgrade.Slot.ENERGY)));
    }

    public long getEnergyCapacityLong() {
        return energyCapacity(getUpgradeDefinition(PylonUpgrade.Slot.ENERGY)) == Long.MAX_VALUE ? Long.MAX_VALUE : getEnergyCapacity();
    }

    private static long energyCapacity(Definition upgrade) {
        if (upgrade == null) return 0;
        return upgrade.parameter("unlimited", upgrade.behavior() == PylonUpgrade.ENERGY_6 ? 1 : 0) != 0 ?
            Long.MAX_VALUE : upgrade.scaledValue(0, Integer.MAX_VALUE);
    }

    public int getEnergyTransferRate() {
        Definition upgrade = getUpgradeDefinition(PylonUpgrade.Slot.ENERGY);
        if (upgrade == null) return 0;
        int fallback = upgrade.behavior() == null ? upgrade.value() : upgrade.behavior().energyTransfer();
        return upgrade.scaled(upgrade.parameter("transfer", fallback), 0, Integer.MAX_VALUE);
    }

    protected void loadSpecialtyAmounts(long savedExperience, int savedEnergy) {
        loadSpecialtyAmounts(savedExperience, (long) savedEnergy);
    }

    protected void loadSpecialtyAmounts(long savedExperience, long savedEnergy) {
        experience = Math.max(0, savedExperience);
        energy.restore(new PylonEnergy.State(Math.max(0, savedEnergy),
            Long.MIN_VALUE, 0, 0));
    }

    protected int energyLimit(boolean input, int requested) {
        if (!(level instanceof ServerLevel) || isRemoved() || requested <= 0) return 0;
        if (isVoid()) return input ? requested : 0;
        if (!isEnergy()) return 0;
        int rate = hasBulkTransfer() ? Integer.MAX_VALUE : getEnergyTransferRate();
        return (int) energy.limit(input, requested, getEnergyCapacityLong(),
            rate == Integer.MAX_VALUE ? Long.MAX_VALUE : rate, level.getGameTime());
    }

    private long energyLimitLong(boolean input, long requested) {
        if (requested <= Integer.MAX_VALUE || getEnergyCapacityLong() != Long.MAX_VALUE) {
            return energyLimit(input, (int) Math.min(Integer.MAX_VALUE, requested));
        }
        if (!(level instanceof ServerLevel) || isRemoved()) return 0;
        return energy.limit(input, requested, getEnergyCapacityLong(), Long.MAX_VALUE, level.getGameTime());
    }

    protected void energyChanged() {
        setChanged();
        energyUpdatePending = true;
    }

    public boolean isTank() {
        Definition generator = getUpgradeDefinition(PylonUpgrade.Slot.GENERATOR);
        PylonUpgrade specialty = getSpecialty();
        return specialty != null && specialty.storesFluid() || generator != null && generator.makesFluid();
    }

    public long getFluidCapacity() {
        if (isVoid()) return Long.MAX_VALUE;
        return isTank() ? storageCapacity(BASE_FLUID_CAPACITY_MB) : 0;
    }

    public boolean canFillFluid(Fluid fluid) {
        if (isVoid()) return fluid != Fluids.EMPTY;
        Definition generator = getUpgradeDefinition(PylonUpgrade.Slot.GENERATOR);
        PylonUpgrade specialty = getSpecialty();
        return fluid != Fluids.EMPTY && (specialty != null && specialty.storesFluid() ||
            generator != null && generator.fluid() == fluid);
    }

    public abstract long getFluidAmount();
    public abstract Component getFluidName();
    protected abstract void clearFluid();
    protected abstract void generateFluid(Fluid fluid, int amount);
    protected abstract void placeStoredFluid(ServerLevel server, ServerPlayer player, BlockPos pos);
    protected abstract boolean interactWithTank(Player player, InteractionHand hand);
    protected abstract void capabilitiesChanged();
    protected abstract ServerPlayer getAutomationPlayer(ServerLevel level, GameProfile profile);
    protected abstract ItemStack createPackedDrop();
    protected abstract void notifyPlayer(Player player, Component message);
    protected abstract long orbExperience(ExperienceOrb orb);
    protected abstract void transferEnergy(ServerLevel server);
    protected abstract BiFunction<ItemStack, Boolean, ItemStack> inventoryOutput(ServerLevel server, BlockPos target);
    protected interface ProcessingSource {
        int slots();
        ItemStack extract(int slot, int amount, boolean simulate);
        default ItemStack extractOne(int slot, boolean simulate) { return extract(slot, 1, simulate); }
        ItemStack itemInSlot(int slot);
        long stackSize(int slot);
    }

    protected abstract ProcessingSource processingSource(ServerLevel server, BlockPos pos, Direction side);
    protected abstract ItemStack smeltingRecipe(ServerLevel server, ItemStack input);
    protected abstract boolean applyBonemeal(ServerLevel server, BlockPos pos, BlockState state, RandomSource random,
                                            BonemealableBlock plant, boolean force);
    protected abstract int minimumY(ServerLevel server);
    protected abstract boolean collectFluidSource(ServerLevel server, ServerPlayer player, BlockPos pos, BlockState state);
    protected abstract List<ItemStack> dispense(ServerLevel server, BlockPos origin, Direction direction, ItemStack stack);
    protected abstract void attackEntity(ServerPlayer player, Entity entity, ItemStack weapon);
    protected abstract void interactWithEntity(ServerPlayer player, Entity entity, Vec3 hit);
    protected abstract int takeSmeltingFuel(ServerLevel server, BlockPos pos, Direction side);
    protected abstract long transferFluidTo(PylonBlockEntityBase target, long limit);
    protected abstract long transferAdjacentExternal(ServerLevel server, BlockPos neighbor, PylonWire.Type type,
                                                     boolean importing, long limit);
    protected abstract PylonExperienceStorage experienceAt(ServerLevel server, BlockPos pos);

    protected long scanExternalItemSlots(int slots, boolean importing, long limit, IntBinaryOperator move) {
        if (slots <= 0 || limit <= 0 || scanningExternalItems) return 0;
        int slot = (importing ? itemImportSlot : itemExportSlot) % slots;
        long moved = 0;
        int misses = 0;
        // Foreign inventories may expose huge slot counts or accept only part of each request.
        scanningExternalItems = true;
        try {
            for (int attempts = 0; attempts < EXTERNAL_ITEM_ATTEMPTS && misses < slots && moved < limit; attempts++) {
                int request = (int) Math.min(EXTERNAL_ITEM_BATCH, limit - moved);
                int accepted = move.applyAsInt(slot, request);
                if (accepted > 0) {
                    moved += accepted;
                    misses = 0;
                } else {
                    slot = (slot + 1) % slots;
                    misses++;
                }
            }
        } finally {
            if (importing) itemImportSlot = slot;
            else itemExportSlot = slot;
            scanningExternalItems = false;
            if (syncAfterItemScan) {
                syncAfterItemScan = false;
                sync();
            }
        }
        return moved;
    }

    public int insertFrom(ItemStack input) {
        int inserted = insertItems(input, input.getCount(), false);
        input.shrink(inserted);
        return inserted;
    }

    protected ItemStack insertAutomation(ItemStack stack, boolean simulate) {
        int inserted = insertItems(stack, stack.getCount(), simulate);
        return inserted == 0 ? stack : stack.copyWithCount(stack.getCount() - inserted);
    }

    protected int insertItems(ItemStack stack, int amount, boolean simulate) {
        return (int) insertItemAmount(stack, amount, simulate);
    }

    long insertItemAmount(ItemStack stack, long amount, boolean simulate) {
        if (!(level instanceof ServerLevel) || amount <= 0 || !canStoreItem(stack)) return 0;
        if (isVoid()) return amount;
        long capacity = getItemCapacity(stack);
        long inserted = contents.insertLimit(stack, amount, capacity);
        if (!simulate && inserted > 0) {
            contents.add(stack, inserted, capacity);
            sync();
        }
        return inserted;
    }

    long extractItemAmount(ItemStack stack, long amount, boolean simulate) {
        if (!(level instanceof ServerLevel) || !canExtractItems() ||
            !PylonItemRules.exactlyEqual(getStoredItem(), stack)) return 0;
        long extracted = Math.min(amount, getAvailableItemCount());
        if (!simulate && extracted > 0) {
            contents.remove(extracted);
            sync();
        }
        return extracted;
    }

    protected ItemStack extractAutomation(int amount, boolean simulate) {
        if (!(level instanceof ServerLevel) || !canExtractItems()) return ItemStack.EMPTY;
        if (hasBulkTransfer()) return transferItemBatch(amount, simulate);
        if (simulate) return contents.peek(amount);
        ItemStack extracted = contents.extract(amount);
        if (!extracted.isEmpty()) sync();
        return extracted;
    }

    protected ItemStack transferItemBatch(int maximum, boolean simulate) {
        if (!canExtractItems() || maximum <= 0 || getAvailableItemCount() == 0) return ItemStack.EMPTY;
        ItemStack batch = getStoredItem().copyWithCount((int) Math.min(maximum, getAvailableItemCount()));
        if (!simulate) {
            contents.remove(batch.getCount());
            sync();
        }
        return batch;
    }

    protected void returnTransferItems(ItemStack remainder, boolean copied) {
        if (remainder.isEmpty() || copied) return;
        if (!isRemoved() && !contentsDropped) {
            int restored = contents.add(remainder, remainder.getCount(), getItemCapacity(remainder));
            remainder = remainder.copyWithCount(remainder.getCount() - restored);
            if (restored > 0) sync();
        }
        dropTransferItems(worldPosition, remainder);
    }

    protected long exportStoredItems(BiFunction<ItemStack, Boolean, ItemStack> output, long limit) {
        int maximum = (int) Math.min(limit, getStoredItem().getMaxStackSize());
        ItemStack offered = extractAutomation(maximum, true);
        if (offered.isEmpty()) return 0;
        int accepted = offered.getCount() - output.apply(offered.copy(), true).getCount();
        boolean copied = isCreativeStorage();
        ItemStack extracted = extractAutomation(accepted, false);
        if (extracted.isEmpty()) return 0;
        int count = extracted.getCount();
        ItemStack remainder = output.apply(extracted, false);
        returnTransferItems(remainder, copied);
        return count - remainder.getCount();
    }

    protected void dropTransferItems(BlockPos pos, ItemStack stack) {
        while (!stack.isEmpty()) {
            Block.popResource(level, pos, stack.split(stack.getMaxStackSize()));
        }
    }

    protected boolean hasItemStorage() {
        PylonUpgrade specialty = getSpecialty();
        return !isRemoved() && (specialty == null || !specialty.locksItems());
    }

    protected boolean canExtractItems() {
        return !isRemoved() && !isVoid() && (hasItemStorage() || getStoredCount() > 0);
    }

    protected boolean canStoreItem(ItemStack input) {
        if (isRemoved() || input.isEmpty() || input.is(Items.COMMAND_BLOCK) || input.getItem() instanceof PylonUpgradeItem ||
            PylonUpgradeData.forItem(level, input) != null || PylonItemRules.isModifier(input) ||
            (!hasItemStorage() && !isVoid()) || !allowsItem(input)) return false;
        if (automationPaused()) return true;
        if (getSpecialty() == PylonUpgrade.PLANTER) return PylonFarming.canPlant(input);
        if (getSpecialty() == PylonUpgrade.PLACER) return input.getItem() instanceof BlockItem;
        return true;
    }

    private boolean allowsItem(ItemStack input) {
        if (!hasFilter() || input.isEmpty() || automationPaused()) return true;
        for (int i = 0; i < FILTER_SIZE; i++) {
            String tag = filterTags[i];
            if (tag == null ? PylonItemRules.exactlyEqual(filter.getItem(i), input) : PylonItemRules.matches(input, "#" + tag)) {
                return allowList;
            }
        }
        return !allowList;
    }

    public boolean use(Player player, InteractionHand hand) {
        if (player.isSpectator()) return false;
        ItemStack held = player.getItemInHand(hand);
        var definition = PylonUpgradeData.forItem(level, held);
        if (isHub()) {
            if (held.getItem() instanceof PylonToolItem tool) return tool.applyTo(this, player, hand);
            if (held.getItem() instanceof PylonUpgradeItem || definition != null) {
                if (level instanceof ServerLevel) installFromItem(player, held, definition);
                return true;
            }
            if (hand != InteractionHand.MAIN_HAND || !held.isEmpty()) return false;
            if (player.isShiftKeyDown()) return tryRemoveUpgrade(player);
            if (level instanceof ServerLevel) notifyPlayer(player, hubStatus());
            return true;
        }
        if (held.isEmpty()) {
            if (hand != InteractionHand.MAIN_HAND) return false;
            if (player.isShiftKeyDown()) return tryRemoveUpgrade(player);
            if (!hasFilter() || !player.getOffhandItem().isEmpty()) return false;
            if (player instanceof ServerPlayer serverPlayer) {
                serverPlayer.openMenu(new SimpleMenuProvider(
                    (id, inventory, viewer) -> new PylonFilterMenu(id, inventory, this),
                    Component.translatable("menu.gash_super_pylons.filter")));
            }
            return true;
        }
        if (held.is(Items.COMMAND_BLOCK) || held.getItem() instanceof PylonUpgradeItem ||
            definition != null && definition.addon().isEmpty()) {
            if (level instanceof ServerLevel) installFromItem(player, held, definition);
            return true;
        }
        if (held.getItem() instanceof PylonToolItem tool) return tool.applyTo(this, player, hand);
        if (getSpecialty() == PylonUpgrade.ENCHANTING && PylonShelfEffects.isShelf(held)) {
            if (level instanceof ServerLevel) {
                if (shelves.size() == 64) {
                    warn(player, "shelf_limit");
                } else {
                    shelves.add(held.copyWithCount(1));
                    held.shrink(1);
                    sync();
                }
            }
            return true;
        }
        if (getProcessing() == PylonUpgrade.SMELT && isFurnaceAttachment(held)) {
            if (level instanceof ServerLevel) {
                ItemStack previous = furnaceAttachment;
                furnaceAttachment = held.copyWithCount(1);
                held.shrink(1);
                if (!previous.isEmpty()) PylonItemRules.returnToInventory(player, previous);
                sync();
            }
            return true;
        }
        if (PylonItemRules.isModifier(held)) return false;
        if (level instanceof ServerLevel) {
            if (isXpTank() && (held.is(Items.EXPERIENCE_BOTTLE) || held.is(Items.GLASS_BOTTLE))) {
                interactWithXpBottles(player, held);
            } else if (!isTank() || !interactWithTank(player, hand)) {
                insertFrom(held);
            }
        }
        return true;
    }

    private void interactWithXpBottles(Player player, ItemStack held) {
        Item returned;
        if (held.is(Items.EXPERIENCE_BOTTLE) && wholeExperienceSpace() >= XP_PER_BOTTLE) {
            experience += XP_PER_BOTTLE;
            returned = Items.GLASS_BOTTLE;
        } else if (held.is(Items.GLASS_BOTTLE) && getAvailableExperience() >= XP_PER_BOTTLE) {
            if (!isCreativeStorage()) experience -= XP_PER_BOTTLE;
            returned = Items.EXPERIENCE_BOTTLE;
        } else {
            return;
        }
        held.shrink(1);
        PylonItemRules.returnToInventory(player, new ItemStack(returned));
        sync();
    }

    public boolean tryInstallWorkTool(Player player, InteractionHand hand) {
        if (player.isSpectator() || hand != InteractionHand.MAIN_HAND || !player.isShiftKeyDown()) return false;
        ItemStack held = player.getMainHandItem();
        PylonUpgrade specialty = getSpecialty();
        boolean valid = specialty == PylonUpgrade.BREAK && PylonItemRules.isMiningTool(held) ||
            specialty == PylonUpgrade.HARVESTER && hasSuperUpgrade() && PylonItemRules.isWeapon(held);
        if (!valid) return false;
        if (level instanceof ServerLevel) {
            ItemStack previous = breakTool;
            breakTool = held.copyWithCount(1);
            held.shrink(1);
            if (!previous.isEmpty()) PylonItemRules.returnToInventory(player, previous);
            sync();
        }
        return true;
    }

    private void installFromItem(Player player, ItemStack held, Definition next) {
        if (next == null || !next.addon().isEmpty()) {
            warn(player, "upgrade_disabled");
            return;
        }
        install(player, held, next);
    }

    private void install(Player player, ItemStack held, Definition next) {
        if (isHub() && !hubUpgrade(next)) {
            warn(player, "hub_upgrade");
            return;
        }
        Installed entry = upgrades.get(next.slot());
        Definition previous = entry == null ? null : entry.snapshot();
        PylonUpgrade behavior = next.behavior();
        PylonUpgrade previousBehavior = previous == null ? null : previous.behavior();
        if (previous != null && (previous.tier() >= next.tier() ||
            isStorageDowngrade(previousBehavior) != isStorageDowngrade(behavior))) {
            warn(player, "upgrade_slot_occupied");
            return;
        }
        if (next.slot() == PylonUpgrade.Slot.STORAGE &&
            (getStoredCount() > itemCapacity(next, contents.stackLimit()) ||
                getFluidAmount() > storageCapacity(BASE_FLUID_CAPACITY_MB, next) ||
                xpFluidAmount() > PylonXpFluids.millibuckets(storageCapacity(BASE_XP_CAPACITY, next)))) {
            warn(player, "storage_over_capacity");
            return;
        }
        if (behavior != null && behavior.locksItems() && getStoredCount() > 0) {
            warn(player, "upgrade_needs_empty");
            return;
        }
        if (behavior != null && behavior.isWorkshop() && getStoredCount() > 1) {
            warn(player, "workshop_single_item");
            return;
        }
        if (behavior == PylonUpgrade.VOID && getEnergy() > 0) {
            warn(player, "specialty_needs_empty");
            return;
        }
        if (next.slot() == PylonUpgrade.Slot.ENERGY && getStoredEnergyLong() > energyCapacity(next) ||
            next.slot() == PylonUpgrade.Slot.GENERATOR && getFluidAmount() > 0 ||
            (next.slot() == PylonUpgrade.Slot.PROCESSING || next.slot() == PylonUpgrade.Slot.SPECIALTY) && hasPendingOutput()) {
            warn(player, "specialty_needs_empty");
            return;
        }
        held.shrink(1);
        upgrades.put(next.slot(), new Installed(next));
        if (next.slot() == PylonUpgrade.Slot.RANGE) excavationCursor = 0;
        updateChunkLoading();
        warnedPlayer = null;
        capabilitiesChanged();
        sync();
        if (previous != null) giveUpgrade(player, previous);
    }

    void applyUpgradeSetup(Player player, String saved) {
        if (isHub()) return;
        var next = new EnumMap<PylonUpgrade.Slot, Definition>(PylonUpgrade.Slot.class);
        for (String id : saved.split(",")) {
            var upgrade = PylonUpgradeData.read(id);
            if (upgrade == null) continue;
            var active = upgrade.active(level);
            if (active == null) {
                warn(player, "upgrade_disabled");
                return;
            }
            next.put(active.slot(), active);
        }
        if (upgrades.size() == next.size() && next.values().stream().allMatch(this::hasDefinition)) return;

        var takeSlots = new java.util.LinkedHashMap<Integer, Integer>();
        var missing = Component.empty();
        for (Definition upgrade : next.values()) {
            if (hasDefinition(upgrade)) continue;
            var required = upgrade.stack();
            int found = -1;
            for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
                var stack = player.getInventory().getItem(i);
                if (!required.isEmpty() && stack.is(required.getItem()) && stack.getCount() > takeSlots.getOrDefault(i, 0)) {
                    found = i;
                    break;
                }
            }
            if (found >= 0) {
                takeSlots.merge(found, 1, Integer::sum);
            } else {
                if (!missing.getSiblings().isEmpty()) missing.append(", ");
                missing.append(upgrade.stack().getHoverName());
            }
        }
        if (!missing.getSiblings().isEmpty()) {
            player.sendSystemMessage(Component.translatable("message.gash_super_pylons.setup_missing", missing));
            return;
        }

        PylonUpgrade previousSpecialty = getSpecialty();
        PylonUpgrade specialty = behavior(next.get(PylonUpgrade.Slot.SPECIALTY));
        Definition generator = next.get(PylonUpgrade.Slot.GENERATOR);
        boolean generatorChanged = !java.util.Objects.equals(getUpgradeDefinition(PylonUpgrade.Slot.GENERATOR), generator);
        boolean creativeChanged = isCreativeStorage() != next.containsKey(PylonUpgrade.Slot.CREATIVE);
        PylonUpgrade processor = behavior(next.get(PylonUpgrade.Slot.PROCESSING));
        boolean rangeChanged = !java.util.Objects.equals(getUpgradeDefinition(PylonUpgrade.Slot.RANGE), next.get(PylonUpgrade.Slot.RANGE));
        Definition storage = next.get(PylonUpgrade.Slot.STORAGE);
        Definition energyUpgrade = next.get(PylonUpgrade.Slot.ENERGY);
        boolean energyUpgradeChanged = !java.util.Objects.equals(getUpgradeDefinition(PylonUpgrade.Slot.ENERGY), energyUpgrade);
        boolean nextTank = specialty != null && specialty.storesFluid() || generator != null && generator.makesFluid();
        if ((previousSpecialty != specialty && hasExperience()) ||
            (getFluidAmount() > 0 && (!nextTank || generatorChanged && getUpgradeDefinition(PylonUpgrade.Slot.GENERATOR) != null)) ||
            ((previousSpecialty != specialty || getProcessing() != processor) && hasPendingOutput())) {
            warn(player, "specialty_needs_empty");
            return;
        }
        long energyCapacity = energyCapacity(energyUpgrade);
        if ((specialty == PylonUpgrade.VOID && getEnergy() > 0) || getStoredEnergyLong() > energyCapacity ||
            getStoredCount() > (specialty != null && specialty.isWorkshop() ?
                1 : itemCapacity(storage, contents.stackLimit())) ||
            (!java.util.Objects.equals(storage, getUpgradeDefinition(PylonUpgrade.Slot.STORAGE)) &&
                (getFluidAmount() > storageCapacity(BASE_FLUID_CAPACITY_MB, storage) ||
                 xpFluidAmount() > PylonXpFluids.millibuckets(storageCapacity(BASE_XP_CAPACITY, storage))))) {
            warn(player, "storage_over_capacity");
            return;
        }
        if (specialty != null && getStoredCount() > 0 && specialty != previousSpecialty) {
            if (specialty.locksItems()) {
                warn(player, "upgrade_needs_empty");
                return;
            }
        }

        takeSlots.forEach((slot, count) -> player.getInventory().getItem(slot).shrink(count));
        player.getInventory().setChanged();
        List<Definition> returned = upgrades.values().stream().map(Installed::snapshot)
            .filter(upgrade -> !sameIdentity(upgrade, next.get(upgrade.slot()))).toList();
        upgrades.clear();
        next.forEach((slot, upgrade) -> upgrades.put(slot, new Installed(upgrade)));
        trimWorkshopLinks();
        updateChunkLoading();
        if (previousSpecialty != specialty) giveBackBreakTool(player);
        if (processor != PylonUpgrade.SMELT) giveBackFurnaceAttachment(player);
        if (previousSpecialty != specialty || rangeChanged) excavationCursor = 0;
        if (previousSpecialty != specialty) {
            contents.clearWorkshopOutput();
            clearWorkshopLinks();
            for (ItemStack shelf : shelves) PylonItemRules.returnToInventory(player, shelf);
            shelves.clear();
        }
        if (!hasFilter()) {
            clearFilter();
            allowList = false;
        }
        warnedPlayer = null;
        if (previousSpecialty != specialty || generatorChanged || energyUpgradeChanged || creativeChanged) capabilitiesChanged();
        sync();
        for (Definition upgrade : returned) giveUpgrade(player, upgrade);
    }

    private boolean hasDefinition(Definition definition) {
        var installed = upgrades.get(definition.slot());
        return installed != null && sameIdentity(installed.snapshot(), definition);
    }

    private static boolean sameIdentity(Definition first, Definition second) {
        return second != null && first.id().equals(second.id()) && first.item().equals(second.item());
    }

    private static PylonUpgrade behavior(Definition definition) {
        return definition == null ? null : definition.behavior();
    }

    private static boolean isStorageDowngrade(PylonUpgrade upgrade) {
        return upgrade != null && upgrade.isStorageDowngrade();
    }

    private boolean tryRemoveUpgrade(Player player) {
        if (!hasSuperUpgrade() && !breakTool.isEmpty()) {
            if (level instanceof ServerLevel) {
                giveBackBreakTool(player);
                sync();
            }
            return true;
        }
        if (!(level instanceof ServerLevel)) return !upgrades.isEmpty();

        String firstBlockedReason = null;
        for (Installed entry : upgrades.values()) {
            Definition active = entry.active(level);
            Definition definition = active == null ? entry.snapshot() : active;
            PylonUpgrade upgrade = definition.behavior();
            if (upgrade == PylonUpgrade.SMELT && !furnaceAttachment.isEmpty()) {
                giveBackFurnaceAttachment(player);
                sync();
                return true;
            }
            if (upgrade == PylonUpgrade.ENCHANTING && !shelves.isEmpty()) {
                PylonItemRules.returnToInventory(player, shelves.remove(0));
                sync();
                return true;
            }
            String reason = upgradeRemovalBlocker(definition);
            if (reason == null) return removeUpgradeOrConfirm(player, definition);
            if (firstBlockedReason == null) firstBlockedReason = reason;
        }
        if (firstBlockedReason == null) return false;
        warn(player, firstBlockedReason);
        return true;
    }

    private String upgradeRemovalBlocker(Definition definition) {
        var upgrade = definition.behavior();
        if ((upgrade != null && upgrade.storesFluid()) && getFluidAmount() > 0) {
            return "tank_needs_empty";
        }
        if ((upgrade == PylonUpgrade.XP_TANK && hasExperience()) ||
            (definition.slot() == PylonUpgrade.Slot.ENERGY && getEnergy() > 0) ||
            ((upgrade == PylonUpgrade.HARVESTER || upgrade == PylonUpgrade.BREAK || upgrade == PylonUpgrade.GRINDSTONE ||
                definition.slot() == PylonUpgrade.Slot.PROCESSING) &&
                hasPendingOutput())) {
            return "specialty_needs_empty";
        }
        if (definition.slot() == PylonUpgrade.Slot.STORAGE &&
            (getStoredCount() > PylonContents.CAPACITY || getFluidAmount() > BASE_FLUID_CAPACITY_MB ||
             xpFluidAmount() > PylonXpFluids.millibuckets(BASE_XP_CAPACITY))) {
            return "storage_over_capacity";
        }
        return null;
    }

    private boolean removeUpgradeOrConfirm(Player player, Definition definition) {
        PylonUpgrade upgrade = definition.behavior();
        if (definition.slot() == PylonUpgrade.Slot.GENERATOR && getFluidAmount() > 0 &&
            (definition.makesFluid() || upgrade != null && upgrade.generatesFluid())) {
            long now = level.getGameTime();
            if (!player.getUUID().equals(warnedPlayer) || now >= warningExpires) {
                warnedPlayer = player.getUUID();
                warningExpires = now + CONFIRM_TICKS;
                warn(player, "confirm_fluid_void");
                return true;
            }
            clearFluid();
        }
        upgrades.remove(definition.slot());
        if (upgrade == PylonUpgrade.BREAK || upgrade == PylonUpgrade.FLUID_STORAGE ||
            definition.slot() == PylonUpgrade.Slot.RANGE) excavationCursor = 0;
        trimWorkshopLinks();
        updateChunkLoading();
        if (upgrade != null && upgrade.isWorkshop()) {
            contents.clearWorkshopOutput();
            clearWorkshopLinks();
        }
        if (upgrade == PylonUpgrade.FILTER) {
            clearFilter();
            allowList = false;
        }
        warnedPlayer = null;
        capabilitiesChanged();
        sync();
        giveUpgrade(player, definition);
        return true;
    }

    private void giveBackFurnaceAttachment(Player player) {
        if (furnaceAttachment.isEmpty()) return;
        ItemStack removed = furnaceAttachment;
        furnaceAttachment = ItemStack.EMPTY;
        PylonItemRules.returnToInventory(player, removed);
    }

    private void giveBackBreakTool(Player player) {
        if (breakTool.isEmpty()) return;
        ItemStack removed = breakTool;
        breakTool = ItemStack.EMPTY;
        PylonItemRules.returnToInventory(player, removed);
    }

    private void warn(Player player, String key) {
        notifyPlayer(player, Component.translatable("message.gash_super_pylons." + key));
    }

    private static void giveUpgrade(Player player, Definition upgrade) {
        PylonItemRules.returnToInventory(player, upgrade.stack());
    }

    public void withdraw(Player player) {
        if (!(level instanceof ServerLevel) || player.isSpectator()) return;
        ItemStack removed = contents.extract(player.isShiftKeyDown() ? Integer.MAX_VALUE : 1);
        if (removed.isEmpty() && getSpecialty() == PylonUpgrade.GRINDSTONE && !outputBuffer.isEmpty()) {
            removed = outputBuffer.remove(0);
        }
        if (removed.isEmpty()) return;
        sync();
        PylonItemRules.returnToInventory(player, removed);
    }

    public void tick(ServerLevel server) {
        if (isHub()) {
            if (!automationPaused()) tickUpgradeActions(server, 60);
            return;
        }
        updatePaintedState();
        updateRedstone(server);
        boolean paused = automationPaused();
        updateChunkLoading(server, paused ? 0 : chunkLoadingRange());
        if (paused) {
            if (energyUpdatePending) {
                energyUpdatePending = false;
                sync();
            }
            return;
        }
        if (isWorkshop()) refreshWorkshopLinks();
        tickTransfers(server);
        PylonUpgrade specialty = getSpecialty();
        PylonUpgrade processor = getProcessing();
        if (isEnergy() && !isVoid()) {
            transferEnergy(server);
            if (energyUpdatePending && Math.floorMod(server.getGameTime(), 10) == Math.floorMod(worldPosition.hashCode(), 10)) {
                energyUpdatePending = false;
                sync();
            }
        }
        Definition generator = getUpgradeDefinition(PylonUpgrade.Slot.GENERATOR);
        int interval = upgradeValue(PylonUpgrade.Slot.SPEED, 60, 1, 72_000);
        tickUpgradeActions(server, interval);
        if (isRemoved()) return;
        if (specialty == null && processor == null && generator == null) return;
        if (specialty == PylonUpgrade.ENCHANTING) emitEnchantingParticles(server);
        if (specialty == PylonUpgrade.GRINDSTONE) emitGrindstoneParticles(server);
        Definition speed = getUpgradeDefinition(PylonUpgrade.Slot.SPEED);
        int speedTier = speed == null ? 0 : speed.tier();
        if (specialty == PylonUpgrade.XP_TANK) transferExperience(server, 1 << speedTier);
        if (Math.floorMod(server.getGameTime(), interval) != Math.floorMod(worldPosition.hashCode(), interval)) return;
        Definition quantity = getUpgradeDefinition(PylonUpgrade.Slot.QUANTITY);
        int amount = upgradeValue(PylonUpgrade.Slot.QUANTITY, 1, 1, 4096);
        if (generator != null && !isVoid()) {
            if (generator.makesFluid()) {
                int volume = generator.scaled(generator.parameter("output", 100), 0, Integer.MAX_VALUE / amount);
                generateFluid(generator.fluid(), amount * volume);
            } else if (!generator.generatedItem().isEmpty()) {
                ItemStack generated = PylonItemRules.resolve(generator.generatedItem(), 1);
                int count = generator.scaled(generator.parameter("output", 1), 0, Integer.MAX_VALUE / amount);
                if (!generated.isEmpty() && contents.add(generated, amount * count, getItemCapacity(generated)) > 0) sync();
            }
        }
        if (specialty == PylonUpgrade.GRINDSTONE && !outputBuffer.isEmpty()) {
            flushGrindstoneBooks(server);
            if (contents.isWorkshopOutput()) exportWorkshopOutput(server);
            if (!outputBuffer.isEmpty()) return;
            sync();
        }
        int specialtyAmount = scaledOperation(PylonUpgrade.Slot.SPECIALTY, amount);
        if (isWorkshop()) operateWorkshop(server);
        else if (specialty != null) {
            switch (specialty) {
                case FERTILIZER -> fertilize(server, Math.max(1, speedTier), specialtyAmount);
                case HARVESTER -> {
                    if (hasSuperUpgrade()) attackMobs(server, quantity == null ? 1 : quantity.tier() + 1);
                    else harvest(server);
                }
                case CLICKER, CLICKER_LEFT -> clickTarget(server, specialty == PylonUpgrade.CLICKER_LEFT);
                case BREAK -> {
                    if (hasSuperUpgrade()) excavate(server, specialtyAmount, false);
                    else breakTarget(server);
                }
                case FLUID_STORAGE -> {
                    if (hasSuperUpgrade()) pumpFluids(server, specialtyAmount);
                }
                case FLUID_PLACER, FLUID_COLLECTOR -> workWithFluid(server, specialty);
                case MAGNET -> collectItems(server, specialtyAmount);
                case PLANTER -> plant(server, specialtyAmount);
                case PLACER -> {
                    if (hasSuperUpgrade()) fillPlane(server, specialtyAmount);
                    else place(server, workTarget(), workDirection.getOpposite());
                }
                case DROPPER -> {
                    if (hasSuperUpgrade()) dispenseItems(server, specialtyAmount);
                    else dropItems(server, specialtyAmount);
                }
                default -> { }
            }
        }
        if (processor != null && specialty != PylonUpgrade.GRINDSTONE)
            process(server, processor, scaledOperation(PylonUpgrade.Slot.PROCESSING, amount), processingQuantityTier());
    }


    private int scaledOperation(PylonUpgrade.Slot slot, int amount) {
        var definition = getUpgradeDefinition(slot);
        if (definition == null) return amount;
        int base = Math.max(1, Math.min(4096, definition.parameter("operation_quantity",
            definition.value() > 0 ? definition.value() : amount)));
        return definition.behavior() == PylonUpgrade.MAGNET ? base : definition.scaled(base, 1, 4096);
    }

    private void tickUpgradeActions(ServerLevel server, int defaultInterval) {
        if (upgrades.isEmpty()) return;
        for (var entry : List.copyOf(upgrades.values())) {
            var definition = entry.active(level);
            if (definition == null || definition.action().isEmpty() && definition.function().isEmpty()) continue;
            int interval = definition.interval() == 0 ? defaultInterval : definition.interval();
            if (Math.floorMod(server.getGameTime(), interval) == Math.floorMod(worldPosition.hashCode(), interval)) {
                PylonUpgradeData.run(new PylonUpgradeData.Context(this, server, definition));
                if (isRemoved()) return;
            }
        }
    }

    private void dispenseItems(ServerLevel server, int amount) {
        BlockPos mouth = worldPosition.relative(workDirection, dropDistance() - 1);
        BlockPos target = mouth.relative(workDirection);
        if (!server.hasChunkAt(mouth) || !server.hasChunkAt(target)) return;
        ServerPlayer automation = getAutomationPlayer(server, AUTOMATION_PROFILE);
        if (!mayWorkAt(server, automation, target)) return;
        for (BlockPos pos = workTarget(); !pos.equals(target); pos = pos.relative(workDirection)) {
            if (!server.hasChunkAt(pos) || !server.getBlockState(pos).getCollisionShape(server, pos).isEmpty()) return;
        }
        boolean changed = false;
        boolean creative = isCreativeStorage();
        for (int i = 0; i < amount && !isRemoved(); i++) {
            ItemStack stack = contents.extract(1);
            if (stack.isEmpty()) break;
            ItemStack original = stack.copy();
            var returned = dispense(server, mouth, workDirection, stack);
            boolean used = returned.size() != 1 || returned.get(0).getCount() != 1 ||
                !PylonItemRules.exactlyEqual(original, returned.get(0));
            for (ItemStack remainder : returned) {
                if (creative && PylonItemRules.exactlyEqual(original, remainder)) continue;
                int kept = isRemoved() ? 0 : contents.add(remainder, remainder.getCount(), getItemCapacity(remainder));
                remainder.shrink(kept);
                if (!remainder.isEmpty()) Block.popResource(server, worldPosition, remainder);
            }
            if (!used) break;
            changed = true;
        }
        if (changed && !isRemoved()) sync();
    }

    private void dropItems(ServerLevel server, int amount) {
        if (contents.count() == 0) return;
        BlockPos target = worldPosition.relative(workDirection, dropDistance());
        if (!server.hasChunkAt(target) || !server.getWorldBorder().isWithinBounds(target)) return;
        Vec3 center = Vec3.atCenterOf(target);
        int remaining = amount;
        while (remaining > 0) {
            ItemStack stack = contents.peek(remaining);
            if (stack.isEmpty()) break;
            int count = stack.getCount();
            ItemEntity drop = new ItemEntity(server, center.x, center.y, center.z, stack);
            drop.setDeltaMovement(Vec3.ZERO);
            drop.setDefaultPickUpDelay();
            if (!server.noCollision(drop) || !server.addFreshEntity(drop)) break;
            contents.remove(count);
            remaining -= count;
        }
        if (remaining != amount) sync();
    }

    private void tickTransfers(ServerLevel server) {
        if (wires.isEmpty() && !hasUpgradeSlot(PylonUpgrade.Slot.ITEM_TRANSFER) &&
            !hasUpgradeSlot(PylonUpgrade.Slot.FLUID_TRANSFER) && !hasUpgradeSlot(PylonUpgrade.Slot.XP_TRANSFER) &&
            !hasUpgradeSlot(PylonUpgrade.Slot.ENERGY_TRANSFER)) return;
        Definition capacity = getUpgradeDefinition(PylonUpgrade.Slot.STORAGE);
        int tier = capacity == null || capacity.behavior() != null && capacity.behavior().isStorageDowngrade() ? 0 : capacity.tier();
        long[] budget = {
            getEnergyCapacityLong(),
            PylonUpgrade.itemTransfer(tier, server.getGameTime(), worldPosition.hashCode()),
            PylonUpgrade.fluidTransfer(tier),
            getExperienceCapacity() / 10
        };
        if (hasBulkTransfer()) {
            Arrays.fill(budget, Long.MAX_VALUE);
        }
        boolean removed = false;
        List<ItemStack> detached = new ArrayList<>();
        for (Iterator<PylonWire> it = wires.iterator(); it.hasNext();) {
            PylonWire wire = it.next();
            if (!server.hasChunkAt(wire.target())) continue;
            if (!(server.getBlockEntity(wire.target()) instanceof PylonBlockEntityBase target) ||
                !wire.targetId().equals(target.wireId)) {
                it.remove();
                detached.add(wire.type().itemStack());
                removed = true;
                continue;
            }
            int slot = wire.type().ordinal();
            target.recordWireInput(wire.type(), this);
            boolean bulk = hasBulkTransfer() || target.hasBulkTransfer();
            if ((!bulk && budget[slot] <= 0) || !supportsTransfer(wire.type(), false) ||
                !target.supportsTransfer(wire.type(), true)) continue;
            long moved = moveToPylon(server, wire.type(), target, bulk ? Long.MAX_VALUE : budget[slot]);
            if (!bulk && budget[slot] != Long.MAX_VALUE) budget[slot] -= moved;
        }
        if (removed) sync();
        for (ItemStack wire : detached) Block.popResource(server, worldPosition, wire);
        BlockPos adjacent = workTarget();
        if (!server.hasChunkAt(adjacent)) return;
        var neighbor = server.getBlockEntity(adjacent);
        for (Definition definition : getInstalledUpgradeDefinitions()) {
            PylonUpgrade upgrade = definition.behavior();
            if (upgrade == null) continue;
            PylonWire.Type type = upgrade.transferType();
            boolean importing = upgrade.importsResource();
            if (type == null || !supportsTransfer(type, importing)) continue;
            boolean bulk = hasBulkTransfer() || neighbor instanceof PylonBlockEntityBase pylon && pylon.hasBulkTransfer();
            if (!bulk && budget[type.ordinal()] == 0) continue;
            boolean unboundedVoid = isVoid() && importing && (type == PylonWire.Type.ENERGY || type == PylonWire.Type.XP);
            long limit = bulk || unboundedVoid ? Long.MAX_VALUE :
                Math.min(Long.MAX_VALUE, Math.round(budget[type.ordinal()] * definition.multiplier()));
            if (limit == 0) continue;
            if (neighbor instanceof PylonBlockEntityBase pylon && pylon.supportsTransfer(type, !importing)) {
                if (importing) pylon.moveToPylon(server, type, this, limit);
                else moveToPylon(server, type, pylon, limit);
            } else if (type == PylonWire.Type.XP) {
                var storage = experienceAt(server, adjacent);
                if (storage != null && storage.getExperienceCapacity() > 0) {
                    if (importing) moveExperience(storage, this, limit);
                    else moveExperience(this, storage, limit);
                } else {
                    transferAdjacentExternal(server, adjacent, type, importing, limit);
                }
            } else {
                transferAdjacentExternal(server, adjacent, type, importing, limit);
            }
        }
    }

    private long moveToPylon(ServerLevel server, PylonWire.Type type, PylonBlockEntityBase target, long limit) {
        long moved = switch (type) {
            case ENERGY -> moveWireEnergy(server, target, limit);
            case ITEM -> moveItemsTo(target, limit);
            case FLUID -> transferFluidTo(target, limit);
            case XP -> {
                long points = Math.min(limit, Math.min(getAvailableExperience(), target.wholeExperienceSpace()));
                if (!isCreativeStorage()) experience -= points;
                if (!target.isVoid()) target.experience += points;
                yield points;
            }
        };
        if (moved > 0 && type != PylonWire.Type.ENERGY) {
            sync();
            if (!target.isVoid()) target.sync();
        }
        return moved;
    }

    private long moveItemsTo(PylonBlockEntityBase target, long limit) {
        if (!target.canStoreItem(getStoredItem())) return 0;
        if (!target.isVoid()) return contents.moveTo(target.contents, limit, target.itemCapacity(contents.stackLimit()));
        long removed = Math.min(limit, getAvailableItemCount());
        contents.remove(removed);
        return removed;
    }

    private static long moveExperience(PylonExperienceStorage source, PylonExperienceStorage target, long limit) {
        long offered = source.extractExperience(limit, true);
        long accepted = target.receiveExperience(offered, true);
        long extracted = source.extractExperience(accepted, false);
        long inserted = target.receiveExperience(extracted, false);
        if (inserted < extracted) {
            long remainder = extracted - inserted;
            if (source instanceof PylonBlockEntityBase pylon && !pylon.isHub()) {
                if (!pylon.isCreativeStorage()) {
                    pylon.experience += remainder;
                    pylon.sync();
                }
            } else {
                source.receiveExperience(remainder, false);
            }
        }
        return inserted;
    }

    protected boolean allowsAutomaticEnergyOutput() {
        return !(getUpgrade(PylonUpgrade.Slot.ENERGY_TRANSFER) != null);
    }

    protected boolean allowsAutomaticEnergyInput(ServerLevel server, BlockPos above) {
        return !server.hasChunkAt(above) || !(server.getBlockEntity(above) instanceof PylonBlockEntityBase source) ||
            source.allowsAutomaticEnergyOutput();
    }

    private long moveWireEnergy(ServerLevel server, PylonBlockEntityBase target, long limit) {
        boolean bulk = hasBulkTransfer() || target.hasBulkTransfer();
        long amount = bulk ? Math.max(0, Math.min(limit, Math.min(getAvailableEnergyLong(),
            target.getEnergyCapacityLong() - target.getStoredEnergyLong()))) :
            target.energyLimitLong(true, energyLimitLong(false, limit));
        if (amount <= 0) return 0;
        long now = server.getGameTime();
        energy.transfer(false, amount, now);
        if (!target.isVoid()) {
            target.energy.transfer(true, amount, now);
            target.energyChanged();
        }
        energyChanged();
        return amount;
    }

    private void collectItems(ServerLevel server, int maximum) {
        boolean direct = hasSuperUpgrade();
        var output = direct ? workOutput(server) : null;
        if (direct ? output == null : getStoredCount() >= getItemCapacity()) return;
        AABB area = new AABB(worldPosition).inflate(magnetRange());
        for (ItemEntity entity : server.getEntitiesOfClass(ItemEntity.class, area,
                item -> item.isAlive() && area.contains(item.position()))) {
            ItemStack stack = entity.getItem();
            ItemStack sample = stack.copyWithCount(Math.min(maximum, stack.getCount()));
            int inserted;
            if (direct) {
                if (PylonItemRules.isModifier(sample) || !allowsItem(sample)) continue;
                int offered = sample.getCount();
                inserted = offered - output.apply(sample, false).getCount();
            } else {
                inserted = insertFrom(sample);
            }
            if (inserted == 0) continue;
            if (inserted == stack.getCount()) entity.discard();
            else entity.setItem(stack.copyWithCount(stack.getCount() - inserted));
            maximum -= inserted;
            if (maximum == 0 || !direct && getStoredCount() >= getItemCapacity()) return;
        }
    }

    protected boolean exposesProcessingOutput() { return false; }

    private boolean hasPendingOutput() {
        return !outputBuffer.isEmpty() || bulkProcessingOutput.count() > 0;
    }

    protected int processingOutputSlots() {
        return outputBuffer.size() + (bulkProcessingOutput.count() > 0 ? 1 : 0);
    }

    protected ItemStack bufferedOutput(int index) {
        if (index == outputBuffer.size() && bulkProcessingOutput.count() > 0) {
            return bulkProcessingOutput.displayItem().copyWithCount((int) Math.min(Integer.MAX_VALUE, bulkProcessingOutput.count()));
        }
        return index >= 0 && index < outputBuffer.size() ? outputBuffer.get(index) : ItemStack.EMPTY;
    }

    protected void removeBufferedOutput(int index, int amount) {
        if (index == outputBuffer.size()) {
            bulkProcessingOutput.remove(amount);
            return;
        }
        ItemStack stack = outputBuffer.get(index);
        if (amount == stack.getCount()) outputBuffer.remove(index);
        else outputBuffer.set(index, stack.copyWithCount(stack.getCount() - amount));
    }

    private record ProcessingInput(ItemStack item, long count) {
        boolean matches(ItemStack other, long size) {
            return count == size && PylonItemRules.exactlyEqual(item, other);
        }
    }

    private record IdleProcessingInputs(ResourceManager resources, ProcessingInput stored, List<ProcessingInput> source) {
        boolean matches(ResourceManager currentResources, ItemStack storedItem, long storedCount, ProcessingSource currentSource) {
            if (resources != currentResources || !stored.matches(storedItem, storedCount) ||
                source.size() != (currentSource == null ? 0 : currentSource.slots())) return false;
            for (int slot = 0; slot < source.size(); slot++) {
                if (!source.get(slot).matches(currentSource.itemInSlot(slot), currentSource.stackSize(slot))) return false;
            }
            return true;
        }
    }

    private static final class ProcessingRun {
        final boolean instant;
        final boolean creativePower;
        long remaining;
        boolean foundWork;
        private long deadline;
        private boolean started;

        ProcessingRun(boolean instant, boolean creativePower, int amount) {
            this.instant = instant;
            this.creativePower = creativePower;
            this.deadline = instant ? System.nanoTime() + PROCESSING_SLICE_NANOS : 0;
            this.remaining = instant ? Long.MAX_VALUE : amount;
        }

        boolean hasTime() {
            return !instant || System.nanoTime() - deadline < 0;
        }

        void startWork() {
            foundWork = true;
            if (instant && !started) deadline = System.nanoTime() + PROCESSING_SLICE_NANOS;
            started = true;
        }
    }

    private void process(ServerLevel server, PylonUpgrade processor, int amount, int tier) {
        boolean hasSuper = hasSuperUpgrade();
        boolean instant = hasSuper && getUpgrade(PylonUpgrade.Slot.SPEED) == PylonUpgrade.SPEED_6 &&
            getUpgrade(PylonUpgrade.Slot.QUANTITY) == PylonUpgrade.QUANTITY_6;
        BlockPos sourcePos = worldPosition.relative(workDirection.getOpposite());
        ProcessingSource source = hasSuper && server.hasChunkAt(sourcePos)
            ? processingSource(server, sourcePos, workDirection) : null;
        var resources = server.getServer().getResourceManager();
        if (instant && idleProcessingInputs != null &&
            idleProcessingInputs.matches(resources, getStoredItem(), getStoredCount(), source)) return;
        idleProcessingInputs = null;

        boolean directOutput = exposesProcessingOutput();
        var output = directOutput ? null : workOutput(server);
        if (!directOutput && output == null) return;
        if (output != null) {
            flushOutput(output);
            flushBulkProcessingOutput(output);
        }
        if (hasPendingOutput()) return;

        long previousFuel = smeltFuel;
        long previousCount = getStoredCount();
        var run = new ProcessingRun(instant, instant && hasCreativeProcessingPower(server), amount);
        if (source != null && source.slots() > 0) {
            var auxiliary = instant && server.getBlockEntity(sourcePos) instanceof PylonBlockEntityBase pylon ? pylon : null;
            int slots = source.slots();
            int slot = instant ? nextProcessingSlot % slots : 0;
            int visited = 0;
            while (visited < slots && canContinueProcessing(directOutput, run)) {
                if (slot < source.slots()) processSlot(server, processor, tier, output, source, slot, sourcePos, auxiliary, run);
                slot = (slot + 1) % slots;
                visited++;
            }
            nextProcessingSlot = instant && visited < slots ? slot : 0;
        } else {
            nextProcessingSlot = 0;
        }

        ItemStack input = getStoredItem();
        if (!input.isEmpty() && !contents.isWorkshopOutput() && canContinueProcessing(directOutput, run)) {
            var recipe = processingRecipe(server, processor, input, tier);
            if (!recipe.isEmpty()) {
                run.startWork();
                long available = instant && !isCreativeStorage() ? getStoredCount() : amount;
                processStack(server, output, recipe, hasSuper ? sourcePos : null, run, input, available, requested -> {
                    if (!PylonItemRules.exactlyEqual(input, getStoredItem())) return 0;
                    int extracted = (int) Math.min(requested, getAvailableItemCount());
                    contents.remove(extracted);
                    return extracted;
                });
            }
        }
        if (!isRemoved() && (previousFuel != smeltFuel || previousCount != getStoredCount() ||
            hasPendingOutput())) sync();
        if (instant && !run.foundWork && run.hasTime() && !isRemoved()) {
            // Item capabilities have no portable change event. Compare the idle snapshot on the next tick.
            List<ProcessingInput> slots = new ArrayList<>();
            if (source != null) {
                for (int slot = 0; slot < source.slots(); slot++) {
                    if (!run.hasTime()) return;
                    slots.add(new ProcessingInput(source.itemInSlot(slot).copyWithCount(1), source.stackSize(slot)));
                }
            }
            idleProcessingInputs = new IdleProcessingInputs(resources,
                new ProcessingInput(getStoredItem().copyWithCount(1), getStoredCount()), slots);
        }
    }

    private boolean canContinueProcessing(boolean directOutput, ProcessingRun run) {
        return run.remaining > 0 && !isRemoved() && (directOutput || !hasPendingOutput()) && run.hasTime();
    }

    private void processSlot(ServerLevel server, PylonUpgrade processor, int tier,
                             BiFunction<ItemStack, Boolean, ItemStack> output, ProcessingSource source,
                             int slot, BlockPos sourcePos, PylonBlockEntityBase auxiliary, ProcessingRun run) {
        ItemStack input = source.extractOne(slot, true);
        if (input.isEmpty()) {
            // An unchanged inventory can become extractable when its own rules change.
            if (run.instant && source.stackSize(slot) > 0) run.foundWork = true;
            return;
        }
        if (!allowsItem(input)) return;
        var recipe = processingRecipe(server, processor, input, tier);
        if (recipe.isEmpty()) return;
        run.startWork();

        long available = source.stackSize(slot);
        if (auxiliary != null && slot == 0 && !auxiliary.isCreativeStorage()) available = auxiliary.getStoredCount();
        if (!run.instant || auxiliary != null && auxiliary.isCreativeStorage()) {
            available = Math.min(available, input.getMaxStackSize());
        }
        processStack(server, output, recipe, sourcePos, run, input, available, requested -> {
            if (run.instant && auxiliary != null && slot == 0) {
                if (!PylonItemRules.exactlyEqual(input, source.extractOne(slot, true))) return 0;
                return (int) auxiliary.extractItemAmount(input, requested, false);
            }
            ItemStack offered = source.extract(slot, requested, true);
            if (!PylonItemRules.exactlyEqual(input, offered)) return 0;
            return source.extract(slot, offered.getCount(), false).getCount();
        });
    }

    private void processStack(ServerLevel server, BiFunction<ItemStack, Boolean, ItemStack> output,
                              List<PylonPulverizing.Result> recipe, BlockPos inputInventory, ProcessingRun run,
                              ItemStack input, long available, IntUnaryOperator takeInput) {
        ItemStack product = recipe.get(0).stack();
        boolean batch = run.instant && recipe.size() == 1 && recipe.get(0).chance() == 100 &&
            product.getCount() <= product.getMaxStackSize();
        while (available > 0 && canContinueProcessing(output == null, run)) {
            int processed = 0;
            if (batch && available > 1) {
                // The direct SCC job buffer speaks in normal stacks. Other destinations can accept bulk amounts.
                long requested = output == null ? Math.min(available, input.getMaxStackSize()) : available;
                processed = processBatch(server, output, product, inputInventory, run, requested, takeInput);
            }
            if (processed == 0) {
                if (!processOne(server, output, recipe, inputInventory, run, () -> takeInput.applyAsInt(1) == 1)) break;
                processed = 1;
            }
            available -= processed;
            run.remaining -= processed;
        }
    }

    private int processBatch(ServerLevel server, BiFunction<ItemStack, Boolean, ItemStack> output,
                             ItemStack product, BlockPos inputInventory, ProcessingRun run, long available,
                             IntUnaryOperator takeInput) {
        int yield = product.getCount();
        var power = run.creativePower ? null : processingPower(server);
        if (!run.creativePower) {
            if (power == null) refillProcessingFuel(server, inputInventory);
            long fuelUses = power == null ? smeltFuel / FURNACE_TICKS_PER_ITEM :
                power.getAvailableEnergyLong() / SMELT_ENERGY_COST;
            available = Math.min(available, fuelUses);
        }
        int requested = (int) Math.min(available, Integer.MAX_VALUE / yield);
        if (requested == 0) return 0;
        if (output != null) {
            int offered = requested * yield;
            int accepted = offered - insertProcessingOutput(output, product, offered, true).getCount();
            requested = accepted / yield;
            if (requested == 0) return 0;
        }

        int processed = takeInput.applyAsInt(requested);
        if (processed == 0) return 0;
        if (!run.creativePower) {
            if (power == null) {
                smeltFuel -= (long) processed * FURNACE_TICKS_PER_ITEM;
            } else {
                power.energy.transfer(false, (long) processed * SMELT_ENERGY_COST, server.getGameTime());
                power.energyChanged();
            }
        }
        if (output == null) {
            bufferProcessingOutput(product.copyWithCount(processed * yield));
        } else {
            ItemStack remainder = insertProcessingOutput(output, product, processed * yield, false);
            if (!remainder.isEmpty()) bulkProcessingOutput.add(remainder, remainder.getCount(), Long.MAX_VALUE);
        }
        setChanged();
        return processed;
    }

    private static ItemStack insertProcessingOutput(BiFunction<ItemStack, Boolean, ItemStack> output,
                                                    ItemStack product, int count, boolean simulate) {
        ItemStack offered = product.copyWithCount(count);
        ItemStack remainder = output.apply(offered, simulate);
        if (remainder.getCount() != count || count <= product.getMaxStackSize()) return remainder;
        // Some item capabilities only accept a normal stack even when they have space.
        int regular = product.getMaxStackSize();
        int accepted = regular - output.apply(product.copyWithCount(regular), simulate).getCount();
        return product.copyWithCount(count - accepted);
    }

    private void flushBulkProcessingOutput(BiFunction<ItemStack, Boolean, ItemStack> output) {
        long pending = bulkProcessingOutput.count();
        if (pending == 0) return;
        ItemStack item = bulkProcessingOutput.displayItem();
        int offered = (int) Math.min(Integer.MAX_VALUE, pending);
        int accepted = offered - insertProcessingOutput(output, item, offered, false).getCount();
        if (accepted > 0) {
            bulkProcessingOutput.remove(accepted);
            setChanged();
        }
    }

    private List<PylonPulverizing.Result> processingRecipe(ServerLevel server, PylonUpgrade processor,
                                                          ItemStack input, int tier) {
        if (processor == PylonUpgrade.PULVERIZE) return PylonPulverizing.find(server, input, tier);
        ItemStack result = smeltingRecipe(server, input);
        return result.isEmpty() ? List.of() : List.of(new PylonPulverizing.Result(result, 100));
    }

    private boolean processOne(ServerLevel server, BiFunction<ItemStack, Boolean, ItemStack> output,
                               List<PylonPulverizing.Result> recipe, BlockPos inputInventory, ProcessingRun run,
                               BooleanSupplier takeInput) {
        ItemStack first = recipe.get(0).stack();
        if ((output != null && !output.apply(first.copyWithCount(Math.min(first.getCount(), first.getMaxStackSize())), true).isEmpty()) ||
            !(run.creativePower ? takeInput.getAsBoolean() : consumeProcessingFuel(server, inputInventory, takeInput))) {
            return false;
        }
        for (PylonPulverizing.Result result : recipe) {
            if (result.chance() < 100 && server.getRandom().nextInt(100) >= result.chance()) continue;
            bufferProcessingOutput(result.stack());
        }
        if (output != null) flushOutput(output);
        setChanged();
        return true;
    }

    private void bufferProcessingOutput(ItemStack stack) {
        if (stack.isEmpty()) return;
        int max = stack.getMaxStackSize();
        for (int count = stack.getCount(); count > 0; count -= max) {
            outputBuffer.add(stack.copyWithCount(Math.min(count, max)));
        }
    }

    private boolean consumeProcessingFuel(ServerLevel server, BlockPos inputInventory, BooleanSupplier takeInput) {
        PylonBlockEntityBase power = processingPower(server);
        if (power != null) {
            if (!takeInput.getAsBoolean()) return false;
            power.energy.transfer(false, SMELT_ENERGY_COST, server.getGameTime());
            power.energyChanged();
            return true;
        }
        refillProcessingFuel(server, inputInventory);
        if (smeltFuel < FURNACE_TICKS_PER_ITEM || !takeInput.getAsBoolean()) return false;
        smeltFuel -= FURNACE_TICKS_PER_ITEM;
        return true;
    }

    private void refillProcessingFuel(ServerLevel server, BlockPos inputInventory) {
        if (smeltFuel >= FURNACE_TICKS_PER_ITEM) return;
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            BlockPos source = worldPosition.relative(direction);
            if (source.equals(inputInventory) || !server.hasChunkAt(source)) continue;
            int taken = takeSmeltingFuel(server, source, direction.getOpposite());
            if (taken <= 0) continue;
            smeltFuel += taken;
            setChanged();
            if (smeltFuel >= FURNACE_TICKS_PER_ITEM) return;
        }
    }

    private PylonBlockEntityBase processingPower(ServerLevel server) {
        if (getAvailableEnergy() >= SMELT_ENERGY_COST) return this;
        for (Direction direction : Direction.values()) {
            BlockPos source = worldPosition.relative(direction);
            if (server.hasChunkAt(source) && server.getBlockEntity(source) instanceof PylonBlockEntityBase pylon &&
                pylon.getAvailableEnergy() >= SMELT_ENERGY_COST) return pylon;
        }
        return null;
    }

    private boolean hasCreativeProcessingPower(ServerLevel server) {
        if (suppliesCreativeProcessingPower()) return true;
        for (Direction direction : Direction.values()) {
            BlockPos position = worldPosition.relative(direction);
            if (server.hasChunkAt(position) && server.getBlockEntity(position) instanceof PylonBlockEntityBase source &&
                source.suppliesCreativeProcessingPower()) return true;
        }

        if (getEnergyCapacityLong() != Long.MAX_VALUE) return false;
        var outgoing = new PylonWire(PylonWire.Type.ENERGY, worldPosition, wireId);
        for (PylonWire input : wireInputs) {
            if (input.type() == PylonWire.Type.ENERGY && validWireDistance(input.target()) &&
                server.hasChunkAt(input.target()) && server.getBlockEntity(input.target()) instanceof PylonBlockEntityBase source &&
                input.targetId().equals(source.wireId) && source.wires.contains(outgoing) &&
                source.getEnergyCapacityLong() == Long.MAX_VALUE &&
                source.suppliesCreativeProcessingPower()) return true;
        }
        return false;
    }

    private boolean suppliesCreativeProcessingPower() {
        return isEnergy() && isCreativeStorage() && getAvailableEnergy() >= SMELT_ENERGY_COST && !automationPaused();
    }

    private void transferExperience(ServerLevel server, int levels) {
        long before = experience;
        AABB block = new AABB(worldPosition);
        int reach = Math.max(2, range());
        for (ExperienceOrb orb : server.getEntitiesOfClass(ExperienceOrb.class, block.inflate(reach),
                orb -> orb.isAlive() && block.distanceToSqr(orb.position()) <= reach * reach)) {
            long points = orbExperience(orb);
            if (points > 0 && points <= wholeExperienceSpace()) {
                experience += points;
                orb.discard();
            }
        }
        for (ServerPlayer player : playersInArea(server, new AABB(worldPosition.relative(workDirection.getOpposite())))) {
            experience += PylonExperience.collect(player, levels, wholeExperienceSpace());
        }
        if (getAvailableExperience() > 0) {
            AABB outputArea = new AABB(workTarget()).minmax(new AABB(worldPosition.relative(workDirection, 2)));
            for (ServerPlayer player : playersInArea(server, outputArea)) {
                long dispensed = PylonExperience.dispense(player, levels, getAvailableExperience());
                if (!isCreativeStorage()) experience -= dispensed;
            }
        }
        if (experience != before) sync();
    }

    private static List<ServerPlayer> playersInArea(ServerLevel server, AABB area) {
        return server.getEntitiesOfClass(ServerPlayer.class, area,
            player -> player.isAlive() && !player.isSpectator() && area.contains(player.position()));
    }

    public int range() {
        return upgradeValue(PylonUpgrade.Slot.RANGE, 1, 1, 64);
    }

    public int magnetRange() {
        var magnet = getUpgradeDefinition(PylonUpgrade.Slot.SPECIALTY);
        return magnet == null ? range() * 4 : magnet.scaled(magnet.parameter("radius", range()), 1, 128);
    }

    private Iterable<BlockPos> farmArea() {
        int radius = range();
        return BlockPos.betweenClosed(worldPosition.offset(-radius, -radius, -radius),
            worldPosition.offset(radius, radius, radius));
    }

    private void fertilize(ServerLevel server, int ticks, int count) {
        List<BlockPos> plants = new ArrayList<>();
        for (BlockPos pos : farmArea()) {
            if (server.hasChunkAt(pos) && PylonFarming.canGrow(server, pos)) plants.add(pos.immutable());
        }
        ServerPlayer automation = getAutomationPlayer(server, AUTOMATION_PROFILE);
        RandomSource random = server.getRandom();
        for (int i = plants.size() - 1; i >= 0 && count > 0; i--) {
            int index = random.nextInt(i + 1);
            BlockPos pos = plants.set(index, plants.get(i));
            if (!mayWorkAt(server, automation, pos)) continue;
            boolean advanced = false;
            for (int j = 0; j < ticks; j++) {
                if (!PylonFarming.grow(server, pos, hasSuperUpgrade(), random, this::applyBonemeal)) break;
                advanced = true;
            }
            if (advanced) count--;
        }
    }

    private void attackMobs(ServerLevel server, int targets) {
        AABB area = new AABB(worldPosition).inflate(range());
        Vec3 center = Vec3.atCenterOf(worldPosition);
        var mobs = server.getEntitiesOfClass(Mob.class, area,
            mob -> mob.isAlive() && mob.isAttackable() && area.contains(mob.position()));
        mobs.sort(Comparator.comparingDouble(mob -> mob.distanceToSqr(center)));
        ServerPlayer automation = getAutomationPlayer(server, AUTOMATION_PROFILE);
        Vec3 previousPosition = automation.position();
        float previousYaw = automation.getYRot();
        ItemStack installed = breakTool;
        ItemStack weapon = installed.isEmpty() ? new ItemStack(Items.DIAMOND_AXE) : installed.copy();
        automation.setPos(center.x, center.y, center.z);
        try {
            for (Mob mob : mobs) {
                if (targets == 0 || isRemoved() || weapon.isEmpty()) break;
                if (!mob.isAlive() || !mayWorkAt(server, automation, mob.blockPosition())) continue;
                automation.setYRot((float) Math.toDegrees(Math.atan2(center.x - mob.getX(), mob.getZ() - center.z)));
                attackEntity(automation, mob, weapon);
                targets--;
            }
            if (!isRemoved() && !installed.isEmpty() && breakTool == installed &&
                !PylonItemRules.exactlyEqual(installed, weapon)) {
                breakTool = weapon.copy();
                sync();
            }
        } finally {
            automation.setPos(previousPosition.x, previousPosition.y, previousPosition.z);
            automation.setYRot(previousYaw);
        }
    }

    private void harvest(ServerLevel server) {
        BiFunction<ItemStack, Boolean, ItemStack> output = workOutput(server);
        if (output != null) {
            flushOutput(output);
            if (!outputBuffer.isEmpty()) return;
        }
        boolean harvestCrops = outputBuffer.isEmpty();
        ServerPlayer automation = getAutomationPlayer(server, AUTOMATION_PROFILE);
        for (BlockPos pos : farmArea()) {
            if (!server.hasChunkAt(pos)) continue;
            BlockState state = server.getBlockState(pos);
            if (PylonFarming.isTreePart(server, pos, state) && harvestTree(server, automation, pos, output)) return;
            if (!harvestCrops) continue;
            BlockEntity crop = state.hasBlockEntity() ? server.getBlockEntity(pos) : null;
            List<ItemStack> drops;
            if (crop != null && PylonAgriCraft.isCrop(crop)) {
                if (!mayWorkAt(server, automation, pos)) continue;
                drops = PylonAgriCraft.harvest(crop);
                if (drops.isEmpty()) continue;
            } else {
                PylonFarming.Harvest harvest = PylonFarming.harvest(server, pos, state);
                if (harvest == null || !mayWorkAt(server, automation, pos)) continue;
                if (output != null && harvest.drops().stream()
                    .noneMatch(drop -> output.apply(drop.copy(), true).getCount() < drop.getCount())) continue;
                if (harvest.drops().isEmpty() || !server.setBlockAndUpdate(pos, harvest.remainder())) continue;
                drops = harvest.drops();
            }
            if (output == null) {
                for (ItemStack drop : drops) {
                    if (allowsItem(drop)) contents.insert(drop, getItemCapacity(drop));
                    if (!drop.isEmpty()) Block.popResource(server, pos, drop);
                }
                sync();
            } else {
                outputBuffer.addAll(drops);
                setChanged();
                flushOutput(output);
            }
            return;
        }
    }

    private boolean harvestTree(ServerLevel server, ServerPlayer automation, BlockPos root,
                                BiFunction<ItemStack, Boolean, ItemStack> output) {
        var tree = PylonFarming.tree(server, root);
        if (tree.isEmpty() || tree.stream().anyMatch(pos -> !mayWorkAt(server, automation, pos))) return false;
        boolean harvested = false;
        for (var pos : tree) {
            var drops = PylonBreaker.breakTreeBlock(server, pos, automation, new ItemStack(Items.DIAMOND_AXE)).drops();
            if (isRemoved()) return true;
            for (ItemEntity drop : drops) {
                ItemStack stack = drop.getItem().copy();
                if (output != null) {
                    outputBuffer.add(stack);
                    drop.discard();
                } else if (allowsItem(stack) && contents.insert(stack, getItemCapacity(stack)) > 0) {
                    harvested = true;
                    if (stack.isEmpty()) drop.discard();
                    else drop.setItem(stack);
                }
            }
        }
        if (output != null && !outputBuffer.isEmpty()) {
            setChanged();
            flushOutput(output);
        }
        if (harvested) sync();
        return true;
    }

    private void plant(ServerLevel server, int maximum) {
        if (!PylonFarming.canPlant(getStoredItem())) return;
        for (BlockPos pos : farmArea()) {
            if (getStoredCount() == 0 || maximum == 0) return;
            if (place(server, pos, Direction.UP)) maximum--;
        }
    }

    private void fillPlane(ServerLevel server, int maximum) {
        if (getStoredItem().isEmpty() || !(getStoredItem().getItem() instanceof BlockItem)) return;
        int radius = range();
        BlockPos plane = worldPosition.below(3);
        for (BlockPos pos : BlockPos.betweenClosed(plane.offset(-radius, 0, -radius), plane.offset(radius, 0, radius))) {
            if (getStoredCount() == 0 || maximum == 0) return;
            if (place(server, pos, Direction.UP)) maximum--;
        }
    }

    private boolean place(ServerLevel server, BlockPos pos, Direction face) {
        ItemStack stack = contents.peek(1);
        if (!(stack.getItem() instanceof BlockItem block) || !server.hasChunkAt(pos) ||
            !server.getBlockState(pos).isAir() || !block.getBlock().defaultBlockState().canSurvive(server, pos)) return false;
        ServerPlayer automation = getAutomationPlayer(server, AUTOMATION_PROFILE);
        if (!mayWorkAt(server, automation, pos)) return false;
        Vec3 previousPosition = automation.position();
        ItemStack previousItem = automation.getMainHandItem();
        Vec3 hit = Vec3.atCenterOf(pos);
        automation.setPos(hit.x, hit.y, hit.z);
        automation.setItemInHand(InteractionHand.MAIN_HAND, stack);
        try {
            stack.useOn(new UseOnContext(automation, InteractionHand.MAIN_HAND, new BlockHitResult(hit, face, pos, false)));
            if (stack.isEmpty() && !isRemoved()) {
                contents.remove(1);
                sync();
                return true;
            }
            return false;
        } finally {
            automation.setItemInHand(InteractionHand.MAIN_HAND, previousItem);
            automation.setPos(previousPosition.x, previousPosition.y, previousPosition.z);
        }
    }

    private BiFunction<ItemStack, Boolean, ItemStack> workOutput(ServerLevel server) {
        BlockPos target = workTarget();
        return server.hasChunkAt(target) ? inventoryOutput(server, target) : null;
    }

    private void flushOutput(BiFunction<ItemStack, Boolean, ItemStack> output) {
        for (Iterator<ItemStack> it = outputBuffer.iterator(); it.hasNext();) {
            ItemStack stack = it.next();
            ItemStack remaining = output.apply(stack.copy(), false);
            if (remaining.getCount() == stack.getCount()) continue;
            stack.setCount(remaining.getCount());
            if (stack.isEmpty()) it.remove();
            setChanged();
        }
    }

    private static boolean mayWorkAt(ServerLevel server, ServerPlayer automation, BlockPos pos) {
        return server.getWorldBorder().isWithinBounds(pos) && server.mayInteract(automation, pos) &&
            !server.getServer().isUnderSpawnProtection(server, pos, automation);
    }

    private void breakTarget(ServerLevel server) {
        if (!outputBuffer.isEmpty()) {
            var output = workOutput(server);
            if (output != null) flushOutput(output);
            if (!outputBuffer.isEmpty()) return;
        }
        if (contents.count() >= getItemCapacity()) return;
        BlockPos target = workTarget();
        if (!server.hasChunkAt(target)) return;
        var result = breakAt(server, getAutomationPlayer(server, AUTOMATION_PROFILE), target);
        if (result != null && !isRemoved() && collectBreakDrops(result.drops())) sync();
    }

    private PylonBreaker.Result breakAt(ServerLevel server, ServerPlayer automation, BlockPos target) {
        BlockState state = server.getBlockState(target);
        if (state.isAir() || state.getBlock() instanceof LiquidBlock || state.getDestroySpeed(server, target) < 0 ||
            !mayWorkAt(server, automation, target)) return null;
        ItemStack installed = breakTool;
        ItemStack used = installed.isEmpty() ? new ItemStack(Items.DIAMOND_PICKAXE) : installed.copy();
        var result = PylonBreaker.breakBlock(server, target, automation, used);
        if (!isRemoved() && !installed.isEmpty() && breakTool == installed &&
            !PylonItemRules.exactlyEqual(installed, result.tool())) {
            if (!result.tool().isEmpty() && !PylonItemRules.isMiningTool(result.tool())) {
                Block.popResource(server, worldPosition, result.tool());
                breakTool = ItemStack.EMPTY;
            } else {
                breakTool = result.tool().copy();
            }
            sync();
        }
        return result;
    }

    private void workWithFluid(ServerLevel server, PylonUpgrade specialty) {
        boolean placing = specialty == PylonUpgrade.FLUID_PLACER;
        if (placing ? getFluidAmount() < 1000 : getFluidCapacity() - getFluidAmount() < 1000) return;
        BlockPos target = workTarget();
        if (server.isOutsideBuildHeight(target) || !server.hasChunkAt(target)) return;
        BlockState state = server.getBlockState(target);
        boolean hasSource = state.getFluidState().isSource();
        if (placing ? hasSource : !hasSource) return;
        ServerPlayer automation = getAutomationPlayer(server, AUTOMATION_PROFILE);
        if (!mayWorkAt(server, automation, target)) return;
        if (placing) placeStoredFluid(server, automation, target);
        else collectFluidSource(server, automation, target, state);
    }

    protected static boolean placeFluidSource(ServerLevel server, ServerPlayer player, BlockPos pos, Fluid fluid) {
        if (!(fluid.getBucket() instanceof BucketItem bucket)) return false;
        return bucket.emptyContents(player, server, pos, null, new ItemStack(bucket));
    }

    private void pumpFluids(ServerLevel server, int amount) {
        excavate(server, amount, true);
        if (getFluidAmount() == 0 || !server.hasChunkAt(workTarget())) return;
        long limit = hasBulkTransfer() ? Long.MAX_VALUE : (long) amount * 1000;
        if (server.getBlockEntity(workTarget()) instanceof PylonBlockEntityBase target) {
            moveToPylon(server, PylonWire.Type.FLUID, target, target.hasBulkTransfer() ? Long.MAX_VALUE : limit);
        } else {
            transferAdjacentExternal(server, workTarget(), PylonWire.Type.FLUID, false, limit);
        }
    }

    private void excavate(ServerLevel server, int amount, boolean fluid) {
        var output = fluid ? null : workOutput(server);
        if (!fluid) {
            if (output == null) return;
            flushOutput(output);
            if (!outputBuffer.isEmpty()) return;
        } else if (getFluidCapacity() - getFluidAmount() < 1000) {
            return;
        }

        int top = worldPosition.getY() - 3;
        int height = top - minimumY(server) + 1;
        if (height <= 0) return;
        Definition rangeUpgrade = getUpgradeDefinition(PylonUpgrade.Slot.RANGE);
        int chunkRadius = rangeUpgrade == null ? 0 : rangeUpgrade.tier();
        int diameter = chunkRadius * 2 + 1;
        int layerSize = diameter * diameter * 256;
        int volume = layerSize * height;
        int centerChunk = chunkRadius * (diameter + 1);
        int originX = (worldPosition.getX() >> 4) - chunkRadius;
        int originZ = (worldPosition.getZ() >> 4) - chunkRadius;
        ServerPlayer automation = getAutomationPlayer(server, AUTOMATION_PROFILE);
        int cursor = excavationCursor % volume;
        int layerEnd = (cursor / layerSize + 1) * layerSize;
        int scan = Math.min(EXCAVATION_SCAN_BUDGET, layerEnd - cursor);
        for (int i = 0; i < scan && amount > 0 && !isRemoved(); i++) {
            int index = cursor++;
            int chunk = index / 256 % (diameter * diameter);
            if (chunk == 0) chunk = centerChunk;
            else if (chunk == centerChunk) chunk = 0;
            BlockPos pos = new BlockPos(((originX + chunk % diameter) << 4) + (index & 15),
                top - index / layerSize, ((originZ + chunk / diameter) << 4) + ((index >> 4) & 15));
            if (!server.hasChunkAt(pos)) continue;
            BlockState state = server.getBlockState(pos);
            if (fluid) {
                if (!state.getFluidState().isSource() || !mayWorkAt(server, automation, pos)) continue;
                if (collectFluidSource(server, automation, pos, state)) {
                    amount--;
                    if (getFluidCapacity() - getFluidAmount() < 1000) break;
                }
            } else {
                if (state.isAir() || state.is(SuperPylonsMod.SUPER_PYLON.get())) continue;
                var result = breakAt(server, automation, pos);
                if (result == null || isRemoved() || server.getBlockState(pos) == state) continue;
                amount--;
                for (ItemEntity drop : result.drops()) {
                    if (!allowsItem(drop.getItem())) continue;
                    outputBuffer.add(drop.getItem().copy());
                    drop.discard();
                }
                flushOutput(output);
                if (!outputBuffer.isEmpty()) break;
            }
        }
        if (!isRemoved()) {
            excavationCursor = cursor % volume;
            setChanged();
        }
    }

    private boolean collectBreakDrops(List<ItemEntity> drops) {
        if (drops.isEmpty()) return false;
        ItemStack first = drops.get(0).getItem().copyWithCount(1);
        if (!canStoreItem(first)) return false;
        long capacity = getItemCapacity(first);
        long previousCount = contents.count();
        for (ItemEntity drop : drops) {
            ItemStack stack = drop.getItem().copy();
            if (!PylonItemRules.exactlyEqual(first, stack)) continue;
            if (contents.insert(stack, capacity) == 0) break;
            if (stack.isEmpty()) drop.discard();
            else drop.setItem(stack);
        }
        return contents.count() != previousCount;
    }

    private void clickTarget(ServerLevel server, boolean leftClick) {
        BlockPos target = workTarget();
        if (!server.hasChunkAt(target)) return;
        ServerPlayer clicker = getAutomationPlayer(server, AUTOMATION_PROFILE);
        if (!mayWorkAt(server, clicker, target)) return;

        Direction face = workDirection.getOpposite();
        Vec3 hit = Vec3.atCenterOf(target).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
        Vec3 end = Vec3.atCenterOf(target).add(workDirection.getStepX() * 0.5,
            workDirection.getStepY() * 0.5, workDirection.getStepZ() * 0.5);
        BlockState state = server.getBlockState(target);
        BlockHitResult blockHit = state.getShape(server, target).clip(hit, end, target);
        Vec3 entityHit = null;
        Entity entity = null;
        double distance = blockHit == null ? hit.distanceToSqr(end) : hit.distanceToSqr(blockHit.getLocation());
        for (Entity candidate : server.getEntitiesOfClass(Entity.class, new AABB(target),
            e -> e != clicker && e.isAlive() && e.isPickable() && !e.isSpectator())) {
            AABB box = candidate.getBoundingBox();
            Vec3 intersection = box.contains(hit) ? hit : box.clip(hit, end).orElse(null);
            if (intersection == null || hit.distanceToSqr(intersection) > distance) continue;
            distance = hit.distanceToSqr(intersection);
            entity = candidate;
            entityHit = intersection;
        }
        if (entity != null && !mayWorkAt(server, clicker, entity.blockPosition())) return;
        if (entity == null && state.isAir()) return;

        Vec3 previousPosition = clicker.position();
        float previousYaw = clicker.getYRot();
        float previousPitch = clicker.getXRot();
        clicker.setPos(hit.x, hit.y - clicker.getEyeHeight(), hit.z);
        clicker.setXRot(face.getStepY() * 90);
        clicker.setYRot(face.getAxis().isHorizontal() ? workDirection.toYRot() : 0);
        ItemStack original = contents.displayItem();
        clicker.setItemInHand(InteractionHand.MAIN_HAND, contents.extract(1));
        try {
            if (entity != null) {
                if (leftClick) attackEntity(clicker, entity, clicker.getMainHandItem());
                else interactWithEntity(clicker, entity, entityHit);
            } else if (leftClick) {
                clicker.gameMode.handleBlockBreakAction(target, ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
                    face, target.getY() + 1, 0);
                if (!server.getBlockState(target).isAir()) {
                    clicker.gameMode.handleBlockBreakAction(target, ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK,
                        face, target.getY() + 1, 0);
                }
            } else {
                clicker.gameMode.useItemOn(clicker, server, clicker.getMainHandItem(), InteractionHand.MAIN_HAND,
                    new BlockHitResult(hit, face, target, false));
            }
        } finally {
            ItemStack remaining = clicker.getMainHandItem();
            boolean changed = remaining.getCount() != original.getCount() || !PylonItemRules.exactlyEqual(original, remaining);
            clicker.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            if (isCreativeStorage() && !isRemoved() && PylonItemRules.exactlyEqual(original, remaining)) remaining = ItemStack.EMPTY;
            int kept = isRemoved() ? 0 : contents.add(remaining, remaining.getCount(), getItemCapacity(remaining));
            remaining.shrink(kept);
            if (!remaining.isEmpty()) Block.popResource(server, worldPosition, remaining);
            for (int slot = 0; slot < clicker.getInventory().getContainerSize(); slot++) {
                ItemStack extra = clicker.getInventory().removeItemNoUpdate(slot);
                if (!extra.isEmpty()) Block.popResource(server, worldPosition, extra);
            }
            clicker.setPos(previousPosition.x, previousPosition.y, previousPosition.z);
            clicker.setYRot(previousYaw);
            clicker.setXRot(previousPitch);
            if (changed && !isRemoved()) sync();
        }
    }

    protected String saveUpgrades() {
        return upgrades.values().stream().map(entry -> entry.save(level)).collect(Collectors.joining(","));
    }

    protected void loadUpgrades(String saved) {
        upgrades.clear();
        for (String token : saved.split(",")) {
            var upgrade = PylonUpgradeData.read(token);
            if (upgrade == null) continue;
            var snapshot = upgrade.snapshot();
            if (!isHub() || hubUpgrade(snapshot)) upgrades.put(snapshot.slot(), upgrade);
        }
    }

    public boolean hasPackedDrop() {
        return isCreativeStorage() || packedDrop || hasExperience() || energy.amount() > 0 || smeltFuel > 0 ||
            bulkProcessingOutput.count() > 0 || (getStoredCount() > 0 &&
            getStoredCount() > (long) MAX_LOOSE_STACKS * getStoredItem().getMaxStackSize());
    }

    public void dropContents() {
        if (!(level instanceof ServerLevel server) || contentsDropped) return;
        contentsDropped = true;
        if (isHub()) {
            for (Installed upgrade : upgrades.values()) Block.popResource(level, worldPosition, upgrade.snapshot().stack());
            upgrades.clear();
            return;
        }
        updateChunkLoading(server, 0);
        clearFluid();
        dropConnectedWires(server);
        clearWorkshopLinks();
        for (ItemStack output : outputBuffer) Block.popResource(level, worldPosition, output);
        outputBuffer.clear();
        packedDrop = hasPackedDrop();
        if (packedDrop) {
            Block.popResource(level, worldPosition, createPackedDrop());
            contents.restore(ItemStack.EMPTY, 0);
        } else {
            Block.popResource(level, worldPosition, breakTool);
            Block.popResource(level, worldPosition, furnaceAttachment);
            while (contents.count() > 0) {
                Block.popResource(level, worldPosition, contents.extract(Integer.MAX_VALUE));
            }
            for (Installed upgrade : upgrades.values()) {
                Block.popResource(level, worldPosition, upgrade.snapshot().stack());
            }
            for (ItemStack shelf : shelves) Block.popResource(level, worldPosition, shelf);
        }
        breakTool = ItemStack.EMPTY;
        furnaceAttachment = ItemStack.EMPTY;
        shelves.clear();
        upgrades.clear();
    }

    private void dropConnectedWires(ServerLevel server) {
        List<ItemStack> drops = new ArrayList<>();
        for (PylonWire wire : wires) {
            drops.add(wire.type().itemStack());
            if (server.hasChunkAt(wire.target()) && server.getBlockEntity(wire.target()) instanceof PylonBlockEntityBase target &&
                target.wireId.equals(wire.targetId())) {
                target.wireInputs.remove(new PylonWire(wire.type(), worldPosition, wireId));
                target.sync();
            }
        }
        wires.clear();
        for (PylonWire input : new ArrayList<>(wireInputs)) {
            server.getChunk(input.target());
            if (server.getBlockEntity(input.target()) instanceof PylonBlockEntityBase source && source.wireId.equals(input.targetId())) {
                detachWireSource(source, drops);
            }
        }
        wireInputs.clear();
        int reach = PylonWire.MAX_LENGTH;
        for (int x = (worldPosition.getX() - reach) >> 4; x <= (worldPosition.getX() + reach) >> 4; x++) {
            for (int z = (worldPosition.getZ() - reach) >> 4; z <= (worldPosition.getZ() + reach) >> 4; z++) {
                var chunk = server.getChunkSource().getChunkNow(x, z);
                if (chunk == null) continue;
                for (BlockEntity entity : new ArrayList<>(chunk.getBlockEntities().values())) {
                    if (!(entity instanceof PylonBlockEntityBase source) || source == this) continue;
                    detachWireSource(source, drops);
                }
            }
        }
        for (ItemStack wire : drops) Block.popResource(server, worldPosition, wire);
    }

    private void detachWireSource(PylonBlockEntityBase source, List<ItemStack> drops) {
        boolean detached = source.wires.removeIf(wire -> {
            if (!wire.target().equals(worldPosition) || !wire.targetId().equals(wireId)) return false;
            drops.add(wire.type().itemStack());
            return true;
        });
        if (detached) source.sync();
    }

    @Override
    public void setChanged() {
        idleProcessingInputs = null;
        super.setChanged();
    }

    protected void sync() {
        if (scanningExternalItems) {
            syncAfterItemScan = true;
            return;
        }
        setChanged();
        if (level != null) level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_CLIENTS);
    }
}
