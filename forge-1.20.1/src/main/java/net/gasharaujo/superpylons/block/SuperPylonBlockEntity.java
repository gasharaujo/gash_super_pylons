package net.gasharaujo.superpylons.block;

import com.mojang.authlib.GameProfile;
import java.util.List;
import java.util.function.BiFunction;
import net.gasharaujo.superpylons.SuperPylonsMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.block.BucketPickup;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.BonemealableBlock;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraftforge.common.world.ForgeChunkManager;
import net.minecraftforge.common.ForgeHooks;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.energy.IEnergyStorage;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.FluidUtil;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemHandlerHelper;

public final class SuperPylonBlockEntity extends PylonBlockEntityBase {
    private final PylonHubPorts hubPorts = new PylonHubPorts(hub());
    private final ItemPort itemPort = new ItemPort();
    private final PylonTank<FluidStack> tank = new PylonTank<>(this::isCreativeStorage, this::getFluidCapacity);
    private final TankHandler fluidHandler = new TankHandler();
    private final XpFluidPort xpFluidPort = new XpFluidPort();
    private final IFluidHandler combinedFluids = new CombinedFluids();
    private final EnergyPort energyInput = new EnergyPort(Direction.UP);
    private final EnergyPort energyInternal = new EnergyPort(null);
    private LazyOptional<IEnergyStorage> inputCapability = LazyOptional.of(() -> energyInput);
    private LazyOptional<IEnergyStorage> internalCapability = LazyOptional.of(() -> isHub() ? hubPorts.energy() : energyInternal);
    private LazyOptional<IFluidHandler> tankCapability = LazyOptional.of(this::getFluidHandler);
    private LazyOptional<IFluidHandler> xpFluidCapability = LazyOptional.of(() -> xpFluidPort);
    private LazyOptional<IItemHandler> itemCapability = LazyOptional.of(() -> isHub() ? hubPorts.items() : itemPort);
    private LazyOptional<PylonExperienceStorage> experienceCapability = LazyOptional.of(() -> this);

    public IItemHandler getItemHandler() { return isRemoved() ? null : isHub() ? hubPorts.items() : itemPort; }

    public IEnergyStorage getEnergyHandler(Direction side) {
        if (isRemoved()) return null;
        if (isHub()) return hubPorts.energy();
        if (!isEnergy() && !isVoid()) return null;
        return side == null || side == workDirection() ? energyInternal : energyInput;
    }

    public IFluidHandler getFluidHandler() {
        if (isHub()) return hubPorts.fluids();
        if (isTank() && isXpTank()) return combinedFluids;
        return isTank() || isVoid() ? fluidHandler : isXpTank() ? xpFluidPort : null;
    }

    public SuperPylonBlockEntity(BlockPos pos, BlockState state) {
        super(SuperPylonsMod.SUPER_PYLON_ENTITY.get(), pos, state);
    }

    @Override
    protected void saveAdditional(CompoundTag tag) {
        super.saveAdditional(tag);
        tag.putString("upgrades", saveUpgrades());
        if (isHub()) {
            tag.putString("wire_id", saveWireId());
            tag.putString("hub_links", hub().save());
            return;
        }
        if (!getBreakTool().isEmpty()) tag.put("break_tool", getBreakTool().save(new CompoundTag()));
        if (!getFurnaceAttachment().isEmpty()) tag.put("furnace_attachment", getFurnaceAttachment().save(new CompoundTag()));
        if (excavationCursor() != 0) tag.putInt("excavation_cursor", excavationCursor());
        tag.putString("paint", savePaint());
        tag.putString("wire_id", saveWireId());
        tag.putString("wires", saveWires());
        tag.putString("wire_inputs", saveWireInputs());
        tag.putString("auxiliaries", saveAuxiliaries());
        tag.putString("workshop_owner", saveWorkshopOwner());
        tag.putString("workshop_status", getWorkshopStatus());
        tag.putLong("workshop_cost", getWorkshopCost());
        ListTag shelfData = new ListTag();
        for (ItemStack shelf : getShelfItems()) shelfData.add(shelf.save(new CompoundTag()));
        tag.put("enchanting_shelves", shelfData);
        tag.putString("work_direction", workDirection().getSerializedName());
        if (forcedRadius() > 0) tag.putInt("forced_radius", forcedRadius());
        if (hasFilter()) {
            CompoundTag filterData = new CompoundTag();
            filterData.putBoolean("allow_list", allowList);
            filterData.putString("tags", saveFilterTags());
            ContainerHelper.saveAllItems(filterData, filterItems());
            tag.put("filter", filterData);
        }
        if (smeltFuel > 0) tag.putLong("smelt_fuel", smeltFuel);
        if (getExperience() > 0) tag.putLong("experience", getExperience());
        if (isXpTank()) {
            var xp = xpFluidSnapshot();
            tag.putInt("xp_fluid_remainder", xp.remainder());
            tag.putString("xp_fluid_id", xp.fluidId());
        }
        if (getStoredEnergyLong() > 0) tag.putLong("energy", getStoredEnergyLong());
        if (!outputBuffer.isEmpty()) {
            ListTag harvest = new ListTag();
            for (ItemStack stack : outputBuffer) harvest.add(stack.save(new CompoundTag()));
            tag.put("harvest", harvest);
        }
        if (bulkProcessingOutput.count() > 0) {
            tag.put("processing_output_item", bulkProcessingOutput.displayItem().save(new CompoundTag()));
            tag.putLong("processing_output_count", bulkProcessingOutput.count());
        }
        tag.putLong("stored_count", getStoredCount());
        tag.putLong("fluid_amount", tank.amount());
        if (getStoredCount() > 0) tag.put("stored_item", getStoredItem().save(new CompoundTag()));
        if (tank.amount() > 0) tag.put("fluid_template", tank.resource().writeToNBT(new CompoundTag()));
    }

    @Override
    public void load(CompoundTag tag) {
        super.load(tag);
        if (isHub()) {
            loadHub(tag.getString("upgrades"), tag.getString("wire_id"), tag.getString("hub_links"));
            return;
        }
        loadUpgrades(tag.getString("upgrades"));
        loadBreakTool(ItemStack.of(tag.getCompound("break_tool")));
        loadFurnaceAttachment(ItemStack.of(tag.getCompound("furnace_attachment")));
        loadExcavationCursor(tag.getInt("excavation_cursor"));
        loadAuxiliaries(tag.getString("auxiliaries"));
        loadWorkshopOwner(tag.getString("workshop_owner"));
        var shelfItems = new java.util.ArrayList<ItemStack>();
        ListTag shelfData = tag.getList("enchanting_shelves", Tag.TAG_COMPOUND);
        for (int i = 0; i < shelfData.size(); i++) {
            shelfItems.add(ItemStack.of(shelfData.getCompound(i)));
        }
        loadShelfItems(shelfItems);
        loadWorkDirection(tag.getString("work_direction"));
        loadForcedRadius(tag.getInt("forced_radius"));
        loadDecorations(tag.getString("paint"), tag.getString("wire_id"), tag.getString("wires"));
        loadWireInputs(tag.getString("wire_inputs"));
        CompoundTag filterData = tag.getCompound("filter");
        NonNullList<ItemStack> filterEntries = NonNullList.withSize(FILTER_SIZE, ItemStack.EMPTY);
        ContainerHelper.loadAllItems(filterData, filterEntries);
        loadFilter(filterEntries, filterData.getBoolean("allow_list"));
        loadFilterTags(filterData.getString("tags"));
        smeltFuel = Math.max(0, tag.getLong("smelt_fuel"));
        loadSpecialtyAmounts(tag.getLong("experience"), tag.getLong("energy"));
        loadXpFluid(tag.getInt("xp_fluid_remainder"), tag.getString("xp_fluid_id"));
        outputBuffer.clear();
        ListTag harvest = tag.getList("harvest", Tag.TAG_COMPOUND);
        for (int i = 0; i < harvest.size(); i++) {
            ItemStack stack = ItemStack.of(harvest.getCompound(i));
            if (!stack.isEmpty()) outputBuffer.add(stack);
        }
        ItemStack stored = ItemStack.of(tag.getCompound("stored_item"));
        contents.restore(stored, tag.getLong("stored_count"), Long.MAX_VALUE);
        bulkProcessingOutput.restore(ItemStack.of(tag.getCompound("processing_output_item")),
            tag.getLong("processing_output_count"), Long.MAX_VALUE);
        loadWorkshopStatus(tag.getString("workshop_status"), tag.getLong("workshop_cost"));
        FluidStack resource = FluidStack.loadFluidStackFromNBT(tag.getCompound("fluid_template"));
        tank.restore(new PylonTank.State<>(resource.isEmpty() ? null : resource,
            tag.getLong("fluid_amount")));
    }

    @Override
    public CompoundTag getUpdateTag() {
        return saveWithoutMetadata();
    }

    @Override
    public ClientboundBlockEntityDataPacket getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    @Override public long getFluidAmount() { return tank.amount(); }

    @Override
    public Component getFluidName() {
        return tank.amount() == 0 ? Component.empty() : tank.resource().getDisplayName();
    }

    @Override protected void clearFluid() { tank.clear(); }

    @Override
    protected void generateFluid(Fluid fluid, int amount) {
        fluidHandler.fill(new FluidStack(fluid, amount), IFluidHandler.FluidAction.EXECUTE);
    }

    @Override
    protected boolean interactWithTank(Player player, InteractionHand hand) {
        return FluidUtil.interactWithFluidHandler(player, hand, getFluidHandler());
    }

    @Override
    protected void forceChunk(ServerLevel server, int x, int z, boolean add) {
        ForgeChunkManager.forceChunk(server, SuperPylonsMod.MOD_ID, worldPosition, x, z, add, true);
    }

    @Override
    protected void notifyRedstoneNeighbors(ServerLevel server) {
        server.updateNeighborsAt(worldPosition, getBlockState().getBlock());
    }

    @Override
    protected void capabilitiesChanged() {
        invalidatePylonCapabilities();
        createPylonCapabilities();
    }

    @Override
    protected ServerPlayer getAutomationPlayer(ServerLevel server, GameProfile profile) {
        return FakePlayerFactory.get(server, profile);
    }

    @Override
    protected ItemStack createPackedDrop() {
        ItemStack stack = new ItemStack(SuperPylonsMod.SUPER_PYLON_ITEM.get());
        stack.addTagElement("BlockEntityTag", getUpdateTag());
        return stack;
    }

    @Override
    protected void notifyPlayer(Player player, Component message) {
        player.displayClientMessage(message, true);
    }

    @Override
    public <T> LazyOptional<T> getCapability(Capability<T> cap, Direction side) {
        if (cap == SuperPylonsMod.EXPERIENCE && !isRemoved()) return experienceCapability.cast();
        if (cap == ForgeCapabilities.ITEM_HANDLER && !isRemoved()) return itemCapability.cast();
        if (cap == ForgeCapabilities.FLUID_HANDLER && (isHub() || isTank() || isVoid()) && !isRemoved()) return tankCapability.cast();
        if (cap == ForgeCapabilities.FLUID_HANDLER && isXpTank() && !isRemoved()) return xpFluidCapability.cast();
        if (cap == ForgeCapabilities.ENERGY && isHub() && !isRemoved()) return internalCapability.cast();
        if (cap == ForgeCapabilities.ENERGY && (isEnergy() || isVoid()) && !isRemoved()) {
            return (side == null || side == workDirection() ? internalCapability : inputCapability).cast();
        }
        return super.getCapability(cap, side);
    }

    @Override
    public void invalidateCaps() {
        super.invalidateCaps();
        invalidatePylonCapabilities();
    }

    @Override
    public void reviveCaps() {
        super.reviveCaps();
        createPylonCapabilities();
    }

    private void invalidatePylonCapabilities() {
        experienceCapability.invalidate();
        itemCapability.invalidate();
        tankCapability.invalidate();
        xpFluidCapability.invalidate();
        inputCapability.invalidate();
        internalCapability.invalidate();
    }

    private void createPylonCapabilities() {
        experienceCapability = LazyOptional.of(() -> this);
        itemCapability = LazyOptional.of(() -> isHub() ? hubPorts.items() : itemPort);
        tankCapability = LazyOptional.of(this::getFluidHandler);
        xpFluidCapability = LazyOptional.of(() -> xpFluidPort);
        inputCapability = LazyOptional.of(() -> energyInput);
        internalCapability = LazyOptional.of(() -> isHub() ? hubPorts.energy() : energyInternal);
    }

    @Override
    protected long orbExperience(ExperienceOrb orb) {
        return (long) orb.getValue() * Math.max(1, orb.saveWithoutId(new CompoundTag()).getInt("Count"));
    }

    @Override
    protected BiFunction<ItemStack, Boolean, ItemStack> inventoryOutput(ServerLevel server, BlockPos target) {
        IItemHandler handler = itemHandlerAt(server, target, workDirection().getOpposite());
        return handler == null ? null : (stack, simulate) -> ItemHandlerHelper.insertItemStacked(handler, stack, simulate);
    }


    @Override
    protected ProcessingSource processingSource(ServerLevel server, BlockPos pos, Direction side) {
        IItemHandler handler = itemHandlerAt(server, pos, side);
        if (handler == null) return null;
        return new ProcessingSource() {
            @Override public int slots() { return handler.getSlots(); }
            @Override public ItemStack itemInSlot(int slot) { return handler.getStackInSlot(slot); }
            @Override public long stackSize(int slot) { return handler.getStackInSlot(slot).getCount(); }
            @Override public ItemStack extract(int slot, int amount, boolean simulate) {
                return handler.extractItem(slot, amount, simulate);
            }
        };
    }

    private RecipeType<? extends AbstractCookingRecipe> smeltingType() {
        ItemStack attachment = getFurnaceAttachment();
        if (attachment.is(Items.BLAST_FURNACE)) return RecipeType.BLASTING;
        if (attachment.is(Items.SMOKER)) return RecipeType.SMOKING;
        return RecipeType.SMELTING;
    }

    @Override
    protected int minimumY(ServerLevel server) { return server.getMinBuildHeight(); }

    @Override
    protected void placeStoredFluid(ServerLevel server, ServerPlayer player, BlockPos pos) {
        if (placeFluidSource(server, player, pos, tank.resource().getFluid())) {
            tank.extract(1000, false);
            sync();
        }
    }

    @Override
    protected boolean collectFluidSource(ServerLevel server, ServerPlayer player, BlockPos pos, BlockState state) {
        if (!(state.getBlock() instanceof BucketPickup pickup)) return false;
        Fluid fluid = state.getFluidState().getType();
        FluidStack resource = new FluidStack(fluid, 1000);
        if (fluidHandler.fill(resource, IFluidHandler.FluidAction.SIMULATE) != 1000 ||
            pickup.pickupBlock(server, pos, state).isEmpty()) return false;
        fluidHandler.fill(resource, IFluidHandler.FluidAction.EXECUTE);
        return true;
    }

    @Override
    protected List<ItemStack> dispense(ServerLevel server, BlockPos origin, Direction direction, ItemStack stack) {
        return PylonDispenser.dispense(server, origin, direction, stack);
    }

    @Override
    protected void interactWithEntity(ServerPlayer player, Entity entity, Vec3 hit) {
        player.interactOn(entity, InteractionHand.MAIN_HAND);
    }

    @Override
    protected void attackEntity(ServerPlayer player, Entity entity, ItemStack weapon) {
        ItemStack previous = player.getMainHandItem();
        int cooldown = player.attackStrengthTicker;
        player.setItemInHand(InteractionHand.MAIN_HAND, weapon);
        player.detectEquipmentUpdates();
        try {
            player.attackStrengthTicker = Integer.MAX_VALUE;
            player.attack(entity);
        } finally {
            player.attackStrengthTicker = cooldown;
            player.setItemInHand(InteractionHand.MAIN_HAND, previous);
            player.detectEquipmentUpdates();
        }
    }

    @Override
    protected boolean applyBonemeal(ServerLevel server, BlockPos pos, BlockState state, RandomSource random,
                                   BonemealableBlock plant, boolean force) {
        if (!force && (!plant.isValidBonemealTarget(server, pos, state, false) ||
            !plant.isBonemealSuccess(server, random, pos, state))) return false;
        plant.performBonemeal(server, random, pos, state);
        return true;
    }

    @Override
    protected ItemStack smeltingRecipe(ServerLevel server, ItemStack input) {
        var recipeInput = new SimpleContainer(input);
        return server.getRecipeManager().getRecipeFor(smeltingType(), recipeInput, server)
            .map(found -> found.assemble(recipeInput, server.registryAccess()))
            .orElse(ItemStack.EMPTY);
    }

    @Override
    protected int takeSmeltingFuel(ServerLevel server, BlockPos pos, Direction side) {
        IItemHandler handler = itemHandlerAt(server, pos, side);
        if (handler == null) return 0;
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            ItemStack fuel = handler.extractItem(slot, 1, true);
            int burnTime = ForgeHooks.getBurnTime(fuel, RecipeType.SMELTING);
            if (burnTime <= 0) continue;
            fuel = handler.extractItem(slot, 1, false);
            if (fuel.isEmpty()) continue;
            ItemStack remainder = fuel.getCraftingRemainingItem();
            if (!remainder.isEmpty()) {
                ItemStack leftover = ItemHandlerHelper.insertItemStacked(handler, remainder, false);
                if (!leftover.isEmpty()) Block.popResource(server, pos, leftover);
            }
            return burnTime;
        }
        return 0;
    }

    private static IItemHandler itemHandlerAt(ServerLevel server, BlockPos pos, Direction side) {
        var entity = server.getBlockEntity(pos);
        return entity == null ? null : entity.getCapability(ForgeCapabilities.ITEM_HANDLER, side).orElse(null);
    }

    @Override
    protected long transferFluidTo(PylonBlockEntityBase target, long limit) {
        var resource = tank.resource();
        if (resource == null || !(target instanceof SuperPylonBlockEntity other) || !other.canFillFluid(resource.getFluid())) return 0;
        if (other.isVoid()) return tank.discard(limit);
        return tank.moveTo(other.tank, limit, other.getFluidCapacity(), FluidStack::isFluidEqual);
    }

    @Override
    protected PylonExperienceStorage experienceAt(ServerLevel server, BlockPos pos) {
        var entity = server.getBlockEntity(pos);
        return entity == null ? null : entity.getCapability(SuperPylonsMod.EXPERIENCE, workDirection().getOpposite()).orElse(null);
    }

    @Override
    protected long transferAdjacentExternal(ServerLevel server, BlockPos neighbor, PylonWire.Type type,
                                            boolean importing, long limit) {
        if (!importing && hasBulkTransfer()) {
            long accepted = insertIntoCondenser(server.getBlockEntity(neighbor), type, limit);
            if (accepted >= 0) return accepted;
        }
        return switch (type) {
            case ITEM -> moveItems(server, neighbor, importing, limit);
            case FLUID -> {
                var entity = server.getBlockEntity(neighbor);
                var other = entity == null ? null : entity.getCapability(ForgeCapabilities.FLUID_HANDLER, workDirection().getOpposite()).orElse(null);
                yield moveFluid(importing ? other : fluidHandler, importing ? fluidHandler : other, limit);
            }
            case ENERGY -> {
                var other = energyAt(server, neighbor, workDirection().getOpposite());
                yield moveEnergy(importing ? other : energyInternal, importing ? energyInternal : other, limit);
            }
            case XP -> moveLiquidXp(server, neighbor, importing,
                PylonXpFluids.millibuckets(limit));
        };
    }

    private long insertIntoCondenser(BlockEntity target, PylonWire.Type type, long limit) {
        Object template;
        long available;
        Fluid fluid = preferredXpFluid();
        switch (type) {
            case ITEM -> { template = getStoredItem(); available = getAvailableItemCount(); }
            case FLUID -> { template = tank.resource(); available = tank.available(); }
            case XP -> {
                template = new FluidStack(fluid, 1);
                available = availableXpFluid();
                limit = PylonXpFluids.millibuckets(limit);
            }
            default -> { return -1; }
        }
        var port = PylonCondenserCompat.port(target, type != PylonWire.Type.ITEM, template);
        if (port == null) return -1;
        long moved = port.insert(Math.min(limit, available));
        if (moved > 0) {
            switch (type) {
                case ITEM -> contents.remove(moved);
                case FLUID -> tank.discard(moved);
                case XP -> moveXpFluid(false, fluid, moved);
                default -> { }
            }
            sync();
        }
        return moved;
    }

    private long moveLiquidXp(ServerLevel server, BlockPos neighbor, boolean importing, long limit) {
        var entity = server.getBlockEntity(neighbor);
        var other = entity == null ? null : entity.getCapability(ForgeCapabilities.FLUID_HANDLER, workDirection().getOpposite()).orElse(null);
        if (other == null) return 0;
        if (importing) return moveFluid(other, xpFluidPort, limit);
        Fluid preferred = preferredXpFluid();
        long moved = moveFluidKind(xpFluidPort, other, new FluidStack(preferred, 1), limit);
        if (moved > 0) return moved;
        for (Fluid fluid : PylonXpFluids.externalSources()) {
            if (fluid == preferred) continue;
            moved = moveFluidKind(xpFluidPort, other, new FluidStack(fluid, 1), limit);
            if (moved > 0) return moved;
        }
        return 0;
    }

    private long moveItems(ServerLevel server, BlockPos neighbor, boolean importing, long limit) {
        var handler = itemHandlerAt(server, neighbor, workDirection().getOpposite());
        if (handler == null) return 0;
        return scanExternalItemSlots(handler.getSlots(), importing, limit, (slot, request) -> {
            if (slot >= handler.getSlots()) return 0;
            ItemStack offered = importing ? handler.extractItem(slot, request, true) : transferItemBatch(request, true);
            if (offered.isEmpty()) return 0;
            ItemStack rejected = importing ? insertAutomation(offered, true) : handler.insertItem(slot, offered, true);
            int wanted = offered.getCount() - rejected.getCount();
            if (wanted <= 0) return 0;

            boolean copied = !importing && isCreativeStorage();
            boolean workshopOutput = !importing && contents.isWorkshopOutput();
            ItemStack extracted = importing ? handler.extractItem(slot, wanted, false) : transferItemBatch(wanted, false);
            if (extracted.isEmpty()) return 0;
            int reserved = extracted.getCount();
            ItemStack remaining = importing ? insertAutomation(extracted, false) : handler.insertItem(slot, extracted, false);
            int accepted = Math.max(0, reserved - remaining.getCount());
            if (importing) {
                if (!remaining.isEmpty()) {
                    dropTransferItems(neighbor, handler.insertItem(slot, remaining, false));
                }
            } else {
                returnTransferItems(remaining, copied);
                if (workshopOutput && !copied && !isRemoved()) contents.markWorkshopOutput();
            }
            return accepted;
        });
    }

    private long moveFluid(IFluidHandler source, IFluidHandler target, long limit) {
        if (source == null || target == null) return 0;
        long moved = 0;
        for (int slot = 0; slot < source.getTanks() && moved < limit; slot++) {
            FluidStack template = source.getFluidInTank(slot).copy();
            moved += moveFluidKind(source, target, template, limit - moved);
        }
        return moved;
    }

    private long fluidSourceAmount(IFluidHandler source) {
        if (source == fluidHandler) return getFluidAmount();
        if (source == xpFluidPort) return xpFluidAmount();
        long total = 0;
        for (int slot = 0; slot < source.getTanks(); slot++) total += source.getFluidInTank(slot).getAmount();
        return total;
    }

    private long moveFluidKind(IFluidHandler source, IFluidHandler target, FluidStack template, long limit) {
        if (source == null || target == null || template.isEmpty()) return 0;
        long moved = 0;
        while (moved < limit) {
            long before = fluidSourceAmount(source);
            long targetBefore = fluidSourceAmount(target);
            FluidStack request = template.copy();
            request.setAmount((int) Math.min(Integer.MAX_VALUE, limit - moved));
            int step = moveFluid(source, target, request);
            if (step <= 0) break;
            moved += step;
            boolean targetProgress = fluidSourceAmount(target) > targetBefore &&
                (target != fluidHandler && target != xpFluidPort || !hasBulkTransfer());
            if (limit == Long.MAX_VALUE && fluidSourceAmount(source) >= before && !targetProgress) break;
        }
        return moved;
    }

    private static int moveFluid(IFluidHandler source, IFluidHandler target, FluidStack request) {
        if (request.isEmpty()) return 0;
        FluidStack offered = source.drain(request, IFluidHandler.FluidAction.SIMULATE);
        int accepted = target.fill(offered, IFluidHandler.FluidAction.SIMULATE);
        if (accepted <= 0) return 0;
        offered.setAmount(Math.min(accepted, offered.getAmount()));
        FluidStack extracted = source.drain(offered, IFluidHandler.FluidAction.EXECUTE);
        int moved = target.fill(extracted, IFluidHandler.FluidAction.EXECUTE);
        if (moved < extracted.getAmount()) {
            extracted.shrink(moved);
            source.fill(extracted, IFluidHandler.FluidAction.EXECUTE);
        }
        return moved;
    }

    private static long moveEnergy(IEnergyStorage source, IEnergyStorage target, long limit) {
        if (source == null || target == null) return 0;
        long moved = 0;
        while (moved < limit) {
            int before = source.getEnergyStored();
            int targetBefore = target.getEnergyStored();
            int step = moveEnergyBatch(source, target, (int) Math.min(Integer.MAX_VALUE, limit - moved));
            if (step <= 0) break;
            moved += step;
            if (limit == Long.MAX_VALUE && source.getEnergyStored() >= before && target.getEnergyStored() <= targetBefore) break;
        }
        return moved;
    }

    private static int moveEnergyBatch(IEnergyStorage source, IEnergyStorage target, int limit) {
        if (source == null || target == null) return 0;
        int offered = source.extractEnergy(limit, true);
        int accepted = target.receiveEnergy(offered, true);
        if (accepted == 0) return 0;
        int extracted = source.extractEnergy(accepted, false);
        int moved = target.receiveEnergy(extracted, false);
        if (moved < extracted) source.receiveEnergy(extracted - moved, false);
        return moved;
    }

    @Override
    protected void transferEnergy(ServerLevel server) {
        int inputLimit = energyLimit(true, Integer.MAX_VALUE);
        if (inputLimit > 0 && allowsAutomaticEnergyInput(server, worldPosition.relative(workDirection().getOpposite()))) {
            IEnergyStorage source = energyAt(server, worldPosition.relative(workDirection().getOpposite()), workDirection());
            if (source != null) exchangeEnergy(true, source.extractEnergy(inputLimit, false), false);
        }
        int outputLimit = energyLimit(false, Integer.MAX_VALUE);
        if (outputLimit > 0 && getStoredCount() == 1) {
            ItemStack stack = getStoredItem();
            IEnergyStorage item = stack.getCapability(ForgeCapabilities.ENERGY).orElse(null);
            if (item != null) {
                int accepted = item.receiveEnergy(outputLimit, false);
                if (accepted > 0) {
                    exchangeEnergy(false, accepted, false);
                    contents.updateChargedItem(stack);
                }
            }
        }
        outputLimit = energyLimit(false, Integer.MAX_VALUE);
        if (outputLimit > 0 && allowsAutomaticEnergyOutput()) {
            IEnergyStorage target = energyAt(server, workTarget(), workDirection().getOpposite());
            if (target != null) exchangeEnergy(false, target.receiveEnergy(outputLimit, false), false);
        }
    }

    private static IEnergyStorage energyAt(ServerLevel server, BlockPos pos, Direction side) {
        var entity = server.hasChunkAt(pos) ? server.getBlockEntity(pos) : null;
        return entity == null ? null : entity.getCapability(ForgeCapabilities.ENERGY, side).orElse(null);
    }

    private final class ItemPort implements IItemHandler {
        @Override public int getSlots() { return 1; }
        @Override public ItemStack getStackInSlot(int slot) {
            return slot == 0 && canExtractItems() ?
                getStoredItem().copyWithCount((int) Math.min(Integer.MAX_VALUE, getAvailableItemCount())) : ItemStack.EMPTY;
        }
        @Override public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
            return slot == 0 ? insertAutomation(stack, simulate) : stack;
        }
        @Override public ItemStack extractItem(int slot, int amount, boolean simulate) {
            return slot == 0 ? extractAutomation(amount, simulate) : ItemStack.EMPTY;
        }
        @Override public int getSlotLimit(int slot) {
            return slot == 0 && hasItemStorage() ? (int) Math.min(Integer.MAX_VALUE, getItemCapacity()) : 0;
        }
        @Override public boolean isItemValid(int slot, ItemStack stack) { return slot == 0 && canStoreItem(stack); }
    }

    private final class EnergyPort implements IEnergyStorage {
        private final Direction side;

        private EnergyPort(Direction side) { this.side = side; }

        @Override public boolean canReceive() { return (isEnergy() || isVoid()) && side != Direction.DOWN; }
        @Override public boolean canExtract() { return isEnergy() && !isVoid() && side != Direction.UP; }
        @Override public int getEnergyStored() { return isEnergy() ? getAvailableEnergy() : 0; }
        @Override public int getMaxEnergyStored() { return getEnergyCapacity(); }

        @Override
        public int receiveEnergy(int amount, boolean simulate) {
            return canReceive() ? exchangeEnergy(true, amount, simulate) : 0;
        }

        @Override
        public int extractEnergy(int amount, boolean simulate) {
            return canExtract() ? exchangeEnergy(false, amount, simulate) : 0;
        }
    }

    private int exchangeEnergy(boolean input, int requested, boolean simulate) {
        int moved = energyLimit(input, requested);
        if (moved > 0 && !simulate && !isVoid()) {
            energy.transfer(input, moved, level.getGameTime());
            energyChanged();
        }
        return moved;
    }

    private final class XpFluidPort implements IFluidHandler {
        @Override public int getTanks() { return 1; }
        @Override public FluidStack getFluidInTank(int tank) {
            return tank == 0 && isXpTank() && availableXpFluid() > 0 ?
                new FluidStack(preferredXpFluid(), (int) Math.min(Integer.MAX_VALUE, availableXpFluid())) : FluidStack.EMPTY;
        }
        @Override public int getTankCapacity(int tank) {
            return tank == 0 ? (int) Math.min(Integer.MAX_VALUE, xpFluidCapacity()) : 0;
        }
        @Override public boolean isFluidValid(int tank, FluidStack stack) {
            return tank == 0 && isXpTank() && !stack.isEmpty() && PylonXpFluids.supports(stack.getFluid());
        }
        @Override public int fill(FluidStack stack, FluidAction action) {
            return isFluidValid(0, stack) ? exchange(true, stack.getFluid(), stack.getAmount(), action) : 0;
        }
        @Override public FluidStack drain(FluidStack stack, FluidAction action) {
            return isFluidValid(0, stack) ? drain(stack.getFluid(), stack.getAmount(), action) : FluidStack.EMPTY;
        }
        @Override public FluidStack drain(int amount, FluidAction action) {
            return drain(preferredXpFluid(), amount, action);
        }
        private FluidStack drain(Fluid fluid, int requested, FluidAction action) {
            int moved = exchange(false, fluid, requested, action);
            return moved == 0 ? FluidStack.EMPTY : new FluidStack(fluid, moved);
        }
        private int exchange(boolean input, Fluid fluid, int amount, FluidAction action) {
            int moved = xpFluidLimit(input, fluid, amount);
            if (moved > 0 && action.execute()) {
                moveXpFluid(input, fluid, moved);
                sync();
            }
            return moved;
        }
    }

    private final class CombinedFluids implements IFluidHandler {
        @Override public int getTanks() { return 2; }
        @Override public FluidStack getFluidInTank(int index) {
            return index == 0 ? fluidHandler.getFluidInTank(0) : index == 1 ? xpFluidPort.getFluidInTank(0) : FluidStack.EMPTY;
        }
        @Override public int getTankCapacity(int index) {
            return index == 0 ? fluidHandler.getTankCapacity(0) : index == 1 ? xpFluidPort.getTankCapacity(0) : 0;
        }
        @Override public boolean isFluidValid(int index, FluidStack resource) {
            return index == 0 ? fluidHandler.isFluidValid(0, resource) : index == 1 && xpFluidPort.isFluidValid(0, resource);
        }
        @Override public int fill(FluidStack resource, FluidAction action) {
            return xpFluidPort.isFluidValid(0, resource) ? xpFluidPort.fill(resource, action) : fluidHandler.fill(resource, action);
        }
        @Override public FluidStack drain(FluidStack resource, FluidAction action) {
            return xpFluidPort.isFluidValid(0, resource) ? xpFluidPort.drain(resource, action) : fluidHandler.drain(resource, action);
        }
        @Override public FluidStack drain(int maximum, FluidAction action) {
            FluidStack result = fluidHandler.drain(maximum, action);
            return result.isEmpty() ? xpFluidPort.drain(maximum, action) : result;
        }
    }

    private final class TankHandler implements IFluidHandler {
        @Override public int getTanks() { return 1; }

        @Override
        public FluidStack getFluidInTank(int index) {
            if (index != 0 || !isTank() || tank.amount() == 0) return FluidStack.EMPTY;
            FluidStack stack = tank.resource().copy();
            stack.setAmount((int) Math.min(Integer.MAX_VALUE, tank.available()));
            return stack;
        }

        @Override public int getTankCapacity(int index) {
            return index == 0 ? (int) Math.min(Integer.MAX_VALUE, getFluidCapacity()) : 0;
        }

        @Override
        public boolean isFluidValid(int index, FluidStack resource) {
            return index == 0 && !resource.isEmpty() && canFillFluid(resource.getFluid());
        }

        @Override
        public int fill(FluidStack resource, FluidAction action) {
            if (!isFluidValid(0, resource) || isRemoved()) return 0;
            if (isVoid()) return resource.getAmount();
            FluidStack template = resource.copy();
            template.setAmount(1);
            int filled = tank.insert(template, resource.getAmount(), getFluidCapacity(), FluidStack::isFluidEqual, action.simulate());
            if (filled > 0 && action.execute()) sync();
            return filled;
        }

        @Override
        public FluidStack drain(FluidStack resource, FluidAction action) {
            if (resource.isEmpty() || tank.amount() == 0 ||
                !tank.resource().isFluidEqual(resource)) return FluidStack.EMPTY;
            return drain(resource.getAmount(), action);
        }

        @Override
        public FluidStack drain(int maximum, FluidAction action) {
            if (!isTank() || isRemoved() || tank.amount() == 0 || maximum <= 0) return FluidStack.EMPTY;
            FluidStack result = tank.resource().copy();
            result.setAmount(tank.extract(maximum, action.simulate()));
            if (action.execute()) sync();
            return result;
        }
    }

}
