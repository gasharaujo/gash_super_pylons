package net.gasharaujo.superpylons.block;

import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.IItemHandlerModifiable;

final class PylonBulkStorage {
    private static final String SOPHISTICATED = "net.p3pp3rf1y.sophisticatedcore.";
    private static final String MEKANISM_BIN = "mekanism.common.tile.TileEntityBin";

    private PylonBulkStorage() {}

    static ItemStack extract(BlockEntity storage, IItemHandler port, int slot, int count, boolean simulate) {
        if (storage == null || count <= 1) return null;
        ItemStack visible = port.getStackInSlot(slot);
        if (visible.isEmpty() || Math.min(visible.getCount(), count) <= visible.getMaxStackSize()) return null;

        String mod = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(storage.getType()).getNamespace();
        try {
            return switch (mod) {
                case "sophisticatedbackpacks", "sophisticatedstorage" ->
                    extractSophisticated(storage, port, slot, visible, count, simulate);
                case "mekanism" -> storage.getClass().getName().equals(MEKANISM_BIN) ?
                    extractBin(storage, port, slot, visible, count, simulate) : null;
                case "scc" -> extractScc(storage, port, slot, visible, count, simulate);
                default -> null;
            };
        } catch (ClassNotFoundException | NoSuchMethodException | IllegalAccessException | LinkageError unavailable) {
            return null;
        } catch (ReflectiveOperationException failed) {
            // A mod callback may already have changed its inventory. Do not retry the same extraction.
            throw new IllegalStateException("Bulk extraction failed at " + storage.getBlockPos(), failed);
        }
    }

    private static ItemStack extractSophisticated(BlockEntity storage, IItemHandler port, int slot, ItemStack visible,
                                                  int count, boolean simulate) throws ReflectiveOperationException {
        var loader = storage.getClass().getClassLoader();
        Class<?> wrapperType = Class.forName(SOPHISTICATED + "api.IStorageWrapper", false, loader);
        Class<?> inventoryType = Class.forName(SOPHISTICATED + "inventory.InventoryHandler", false, loader);
        Object wrapper = storage.getClass().getMethod("getStorageWrapper").invoke(storage);
        if (!wrapperType.isInstance(wrapper)) return null;
        Object handler = wrapperType.getMethod("getInventoryHandler").invoke(wrapper);
        if (!(handler instanceof IItemHandlerModifiable inventory) || slot >= inventory.getSlots()) return null;
        ItemStack actual = inventory.getStackInSlot(slot);
        if (!sameStock(visible, actual) || !Boolean.TRUE.equals(inventoryType.getMethod("isSlotAccessible", int.class)
            .invoke(handler, slot))) return null;
        Object partitioner = inventoryType.getMethod("getInventoryPartitioner").invoke(handler);
        Object part = partitioner.getClass().getMethod("getPartBySlot", int.class).invoke(partitioner, slot);
        if (!part.getClass().getName().equals(SOPHISTICATED + "inventory.IInventoryPartHandler$Default")) return null;
        Object upgrades = wrapperType.getMethod("getUpgradeHandler").invoke(wrapper);
        Class<?> extractHook = Class.forName(SOPHISTICATED + "upgrades.IExtractResponseUpgrade", false, loader);
        Object hooks = upgrades.getClass().getMethod("getWrappersThatImplementFromMainStorage", Class.class)
            .invoke(upgrades, extractHook);
        if (!(hooks instanceof List<?> list) || !list.isEmpty()) return null;

        // The exposed port still decides whether this slot and side allow extraction.
        if (!PylonItemRules.exactlyEqual(actual, port.extractItem(slot, 1, true))) return ItemStack.EMPTY;
        int extracted = Math.min(count, actual.getCount());
        if (!simulate) inventory.setStackInSlot(slot, actual.copyWithCount(actual.getCount() - extracted));
        return actual.copyWithCount(extracted);
    }

    private static ItemStack extractBin(BlockEntity storage, IItemHandler port, int slot, ItemStack visible,
                                        int count, boolean simulate) throws ReflectiveOperationException {
        Object tier = storage.getClass().getMethod("getTier").invoke(storage);
        if (tier instanceof Enum<?> value && value.name().equals("CREATIVE")) return null;
        Object bin = storage.getClass().getMethod("getBinSlot").invoke(storage);
        ItemStack actual = (ItemStack) bin.getClass().getMethod("getStack").invoke(bin);
        if (!sameStock(visible, actual) || !PylonItemRules.exactlyEqual(actual, port.extractItem(slot, 1, true))) {
            return null;
        }
        int extracted = Math.min(count, actual.getCount());
        if (!simulate) {
            Class<?> action = Class.forName("mekanism.api.Action", false, storage.getClass().getClassLoader());
            Object execute = action.getField("EXECUTE").get(null);
            int before = actual.getCount();
            int remaining = (int) bin.getClass().getMethod("setStackSize", int.class, action)
                .invoke(bin, before - extracted, execute);
            extracted = before - remaining;
        }
        return visible.copyWithCount(extracted);
    }

    private static ItemStack extractScc(BlockEntity storage, IItemHandler port, int slot, ItemStack visible,
                                        int count, boolean simulate) throws ReflectiveOperationException {
        Class<?> bulk = Class.forName("de.scc.calculator.network.BulkItemStore", false,
            storage.getClass().getClassLoader());
        if (!bulk.isInstance(port)) return null;
        if (!PylonItemRules.exactlyEqual(visible, port.extractItem(slot, 1, true))) return ItemStack.EMPTY;
        Predicate<ItemStack> sameItem = item -> PylonItemRules.exactlyEqual(visible, item);
        return (ItemStack) bulk.getMethod("takeMatching", Predicate.class, int.class, boolean.class)
            .invoke(port, sameItem, Math.min(count, visible.getCount()), simulate);
    }

    private static boolean sameStock(ItemStack exposed, ItemStack actual) {
        return exposed.getCount() == actual.getCount() && PylonItemRules.exactlyEqual(exposed, actual);
    }
}
