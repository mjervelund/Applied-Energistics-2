package appeng.server.testplots;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.transfer.item.ItemResource;
import net.neoforged.neoforge.transfer.transaction.Transaction;

import appeng.api.config.Actionable;
import appeng.api.stacks.AEFluidKey;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import appeng.api.storage.StorageCells;
import appeng.blockentity.storage.DriveBlockEntity;
import appeng.blockentity.storage.IOPortBlockEntity;
import appeng.core.definitions.AEBlocks;
import appeng.core.definitions.AEItems;
import appeng.core.definitions.AEParts;
import appeng.me.helpers.BaseActionSource;
import appeng.server.testworld.PlotBuilder;
import appeng.server.testworld.PlotTestHelper;

@TestPlotClass
public final class DriveSaveTestPlots {
    private static final BlockPos ORIGIN = BlockPos.ZERO;
    private static final BlockPos DRIVE = ORIGIN.west();
    private static final BlockPos IO_PORT = ORIGIN.east();
    private static final BlockPos SUBNET = ORIGIN.south();

    private DriveSaveTestPlots() {
    }

    /**
     * A drive keeps the saved form of cells that did not change. Changes its cells in every way a network and a player
     * can, and checks after each that the drive saves what a fresh serialization of its cells gives.
     */
    @TestPlot("drive_saves_current_cells")
    public static void driveSavesCurrentCells(PlotBuilder plot) {
        plot.creativeEnergyCell(ORIGIN.below());
        plot.cable(ORIGIN).part(Direction.SOUTH, AEParts.INTERFACE);
        plot.blockEntity(DRIVE, AEBlocks.DRIVE, drive -> {
            var inv = drive.getInternalInventory();
            inv.setItemDirect(0, AEItems.ITEM_CELL_1K.stack());
            inv.setItemDirect(1, AEItems.FLUID_CELL_1K.stack());
            var named = AEItems.ITEM_CELL_4K.stack();
            AEItems.ITEM_CELL_4K.get().getConfigInventory(named).addFilter(Items.GOLD_INGOT);
            inv.setItemDirect(2, named);
        });
        plot.block(IO_PORT, AEBlocks.IO_PORT);
        // A second network, which reaches the drive through a storage bus on the interface
        plot.cable(SUBNET).part(Direction.NORTH, AEParts.STORAGE_BUS);
        plot.creativeEnergyCell(SUBNET.south());

        plot.test(helper -> {
            var stick = AEItemKey.of(Items.STICK);
            helper.startSequence()
                    .thenWaitUntil(() -> {
                        helper.assertGridOnline(ORIGIN);
                        helper.assertGridOnline(SUBNET);
                    })
                    .thenExecute(() -> {
                        checkSaved(helper, "at the start");
                        move(helper, ORIGIN, stick, 64);
                        move(helper, ORIGIN, AEItemKey.of(Items.GOLD_INGOT), 10);
                        move(helper, ORIGIN, AEFluidKey.of(Fluids.WATER), 3000);
                        checkSaved(helper, "after inserting");
                        move(helper, ORIGIN, stick, -1);
                        move(helper, ORIGIN, AEFluidKey.of(Fluids.WATER), -1000);
                        checkSaved(helper, "after extracting");
                    })
                    .thenWaitUntil(() -> helper.check(
                            helper.getGrid(SUBNET).getStorageService().getInventory().getAvailableStacks()
                                    .get(stick) == 63,
                            "the storage bus does not see the drive", SUBNET))
                    .thenExecute(() -> {
                        move(helper, SUBNET, stick, -3);
                        checkSaved(helper, "after extracting through a storage bus");
                        move(helper, SUBNET, stick, 5);
                        checkSaved(helper, "after inserting through a storage bus");
                        helper.assertEquals(DRIVE, 65L, savedContent(helper).get(stick));

                        // By hand: take the cell out, put another one in, put both back
                        var inv = drive(helper).getInternalInventory();
                        var cell = inv.extractItem(0, 1, false);
                        checkSaved(helper, "after taking a cell out");
                        helper.assertEquals(DRIVE, 0L, savedContent(helper).get(stick));
                        helper.check(inv.insertItem(0, AEItems.ITEM_CELL_1K.stack(), false).isEmpty(), "no room");
                        checkSaved(helper, "after putting another cell in");
                        helper.assertEquals(DRIVE, 0L, savedContent(helper).get(stick));
                        AEItems.ITEM_CELL_1K.get().getUpgrades(cell).addItems(AEItems.VOID_CARD.stack());
                        helper.check(inv.insertItem(3, cell, false).isEmpty(), "no room");
                        checkSaved(helper, "after putting the first cell back");
                        helper.assertEquals(DRIVE, 65L, savedContent(helper).get(stick));

                        // By pipe, taken back and then for real
                        var handler = drive(helper).getExposedItemHandler(Direction.UP);
                        var resource = ItemResource.of(inv.getStackInSlot(3));
                        try (var tx = Transaction.open(null)) {
                            helper.assertEquals(DRIVE, 1, handler.extract(resource, 1, tx));
                        }
                        checkSaved(helper, "after a cancelled transfer");
                        helper.assertEquals(DRIVE, 65L, savedContent(helper).get(stick));
                        try (var tx = Transaction.open(null)) {
                            helper.assertEquals(DRIVE, 1, handler.extract(resource, 1, tx));
                            tx.commit();
                        }
                        checkSaved(helper, "after a pipe took a cell");
                        helper.assertEquals(DRIVE, 0L, savedContent(helper).get(stick));

                        // The IO port empties the cell into the others
                        var port = helper.getBlockEntity(IO_PORT, IOPortBlockEntity.class);
                        port.getInternalInventory().setItemDirect(0, resource.toStack());
                    })
                    .thenWaitUntil(() -> {
                        checkSaved(helper, "while the IO port works");
                        helper.assertEquals(DRIVE, 65L, savedContent(helper).get(stick));
                    })
                    .thenExecute(() -> {
                        // A drive that loads what this one saved has the same content
                        var saved = drive(helper).saveWithFullMetadata(helper.getLevel().registryAccess());
                        var loaded = (DriveBlockEntity) BlockEntity.loadStatic(
                                drive(helper).getBlockPos(), drive(helper).getBlockState(), saved,
                                helper.getLevel().registryAccess());
                        for (int i = 0; i < 10; i++) {
                            helper.check(ItemStack.matches(drive(helper).getInternalInventory().getStackInSlot(i),
                                    loaded.getInternalInventory().getStackInSlot(i)), "loaded cell " + i, DRIVE);
                        }
                    })
                    .thenSucceed();
        });
    }

    private static DriveBlockEntity drive(PlotTestHelper helper) {
        return helper.getBlockEntity(DRIVE, DriveBlockEntity.class);
    }

    private static void move(PlotTestHelper helper, BlockPos grid, AEKey what, long amount) {
        var storage = helper.getGrid(grid).getStorageService().getInventory();
        var source = new BaseActionSource();
        var moved = amount > 0 ? storage.insert(what, amount, Actionable.MODULATE, source)
                : storage.extract(what, -amount, Actionable.MODULATE, source);
        helper.assertEquals(grid, Math.abs(amount), moved);
    }

    private static void checkSaved(PlotTestHelper helper, String when) {
        var drive = drive(helper);
        var registries = helper.getLevel().registryAccess();
        var ops = registries.createSerializationContext(NbtOps.INSTANCE);
        // The second time from what the first one kept
        for (int round = 1; round <= 2; round++) {
            var saved = drive.saveWithFullMetadata(registries).getCompoundOrEmpty("inv");
            for (int i = 0; i < drive.getCellCount(); i++) {
                var stack = drive.getInternalInventory().getStackInSlot(i);
                var expected = stack.isEmpty() ? null
                        : ItemStack.OPTIONAL_CODEC.encodeStart(ops, stack).getOrThrow();
                helper.assertEquals(DRIVE, "cell " + i + " " + when + ": " + expected,
                        "cell " + i + " " + when + ": " + saved.get("item" + i));
            }
        }
    }

    /**
     * What the cells hold that the drive saves.
     */
    private static KeyCounter savedContent(PlotTestHelper helper) {
        var registries = helper.getLevel().registryAccess();
        var ops = registries.createSerializationContext(NbtOps.INSTANCE);
        var saved = drive(helper).saveWithFullMetadata(registries).getCompoundOrEmpty("inv");
        var result = new KeyCounter();
        for (var name : saved.keySet()) {
            var stack = ItemStack.OPTIONAL_CODEC.parse(ops, saved.get(name)).getOrThrow();
            var cell = StorageCells.getCellInventory(stack, null);
            helper.check(cell != null, name + " is no cell", DRIVE);
            cell.getAvailableStacks(result);
        }
        return result;
    }
}
