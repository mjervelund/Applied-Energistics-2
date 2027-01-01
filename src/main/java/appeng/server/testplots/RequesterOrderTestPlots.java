package appeng.server.testplots;

import java.util.UUID;
import java.util.function.Consumer;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.TagValueInput;

import appeng.api.config.Actionable;
import appeng.api.networking.IGrid;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.blockentity.AEBaseBlockEntity;
import appeng.blockentity.grid.AENetworkedBlockEntity;
import appeng.blockentity.misc.InterfaceBlockEntity;
import appeng.core.definitions.AEBlocks;
import appeng.core.definitions.AEItems;
import appeng.core.definitions.AEParts;
import appeng.crafting.CraftingLink;
import appeng.helpers.InterfaceLogic;
import appeng.items.tools.MemoryCardItem;
import appeng.me.helpers.BaseActionSource;
import appeng.parts.misc.InterfacePart;
import appeng.server.testworld.PlotBuilder;
import appeng.server.testworld.PlotTestHelper;
import appeng.util.Platform;

/**
 * Things that happen to a machine with a crafting card while the job it requested is running. The crafting result must
 * end up in the machine or in the network, and the machine must be able to request again afterwards.
 */
@TestPlotClass
public final class RequesterOrderTestPlots {
    private static final int STOCK = 8;
    private static final int BEFORE = 3;

    private static final BlockPos ENERGY = BlockPos.ZERO;
    private static final BlockPos MACHINE = ENERGY.above();
    private static final BlockPos COPY = ENERGY.south();

    private RequesterOrderTestPlots() {
    }

    // Not a constant: this class is loaded before items have their components
    private static AEItemKey planks() {
        return AEItemKey.of(Items.OAK_PLANKS);
    }

    /**
     * What /data modify and /setblock do to a block that is already there.
     */
    @TestPlot(value = "interface_order_read_again", maxTicks = 1200)
    public static void readAgain(PlotBuilder plot) {
        interfaceOrder(plot, false, helper -> read(helper, save(helper)));
    }

    @TestPlot(value = "interface_part_order_read_again", maxTicks = 1200)
    public static void readAgainPart(PlotBuilder plot) {
        interfaceOrder(plot, true, helper -> read(helper, save(helper)));
    }

    /**
     * The data that is read names another job than the running one.
     */
    @TestPlot(value = "interface_order_read_other_job", maxTicks = 1200)
    public static void readOtherJob(PlotBuilder plot) {
        interfaceOrder(plot, false, helper -> {
            var data = save(helper);
            changeJob(data);
            read(helper, data);
        });
    }

    @TestPlot(value = "interface_part_order_read_other_job", maxTicks = 1200)
    public static void readOtherJobPart(PlotBuilder plot) {
        interfaceOrder(plot, true, helper -> {
            var data = save(helper);
            changeJob(data.getCompoundOrEmpty("up"));
            read(helper, data);
        });
    }

    @TestPlot(value = "interface_order_card_out_and_in", maxTicks = 1200)
    public static void cardOutAndIn(PlotBuilder plot) {
        interfaceOrder(plot, false, RequesterOrderTestPlots::cardOutAndIn);
    }

    @TestPlot(value = "interface_part_order_card_out_and_in", maxTicks = 1200)
    public static void cardOutAndInPart(PlotBuilder plot) {
        interfaceOrder(plot, true, RequesterOrderTestPlots::cardOutAndIn);
    }

    @TestPlot(value = "interface_order_memory_card", maxTicks = 1200)
    public static void memoryCard(PlotBuilder plot) {
        interfaceOrder(plot, false, RequesterOrderTestPlots::memoryCard);
    }

    @TestPlot(value = "interface_part_order_memory_card", maxTicks = 1200)
    public static void memoryCardPart(PlotBuilder plot) {
        interfaceOrder(plot, true, RequesterOrderTestPlots::memoryCard);
    }

    /**
     * Also what a chunk unload does, and machines that carry blocks: the block entity is saved and made anew.
     */
    @TestPlot(value = "interface_order_reload", maxTicks = 1200)
    public static void reload(PlotBuilder plot) {
        interfaceOrder(plot, false, RequesterOrderTestPlots::reload);
    }

    @TestPlot(value = "interface_part_order_reload", maxTicks = 1200)
    public static void reloadPart(PlotBuilder plot) {
        interfaceOrder(plot, true, RequesterOrderTestPlots::reload);
    }

    @TestPlot(value = "interface_order_config_changed", maxTicks = 1200)
    public static void configChanged(PlotBuilder plot) {
        interfaceOrder(plot, false, helper -> {
            var config = logic(helper).getConfig();
            config.setStack(0, new GenericStack(AEItemKey.of(Items.STICK), 1));
            deliver(helper, 1);
            config.setStack(0, new GenericStack(planks(), STOCK));
        }, STOCK - BEFORE - 1);
    }

    @TestPlot(value = "interface_order_canceled_in_cpu", maxTicks = 1200)
    public static void canceledInCpu(PlotBuilder plot) {
        interfaceOrder(plot, false, helper -> {
            for (var cpu : grid(helper).getCraftingService().getCpus()) {
                cpu.cancelJob();
            }
        });
    }

    /**
     * A job that isn't ours must not touch the inventory.
     */
    @TestPlot(value = "interface_unknown_order", maxTicks = 1200)
    public static void unknownOrder(PlotBuilder plot) {
        interfaceOrder(plot, false, helper -> {
            var logic = logic(helper);
            var link = new CraftingLink(UUID.randomUUID(), false, logic);
            for (var mode : Actionable.values()) {
                helper.assertEquals(MACHINE, 0L, logic.insertCraftedItems(link, planks(), 1, mode));
            }
        });
    }

    /**
     * A blueprint can place a copy of the interface that carries the same job. The copy gets the items, and the
     * original must not wait for them forever.
     */
    @TestPlot(value = "interface_order_copied", maxTicks = 1200)
    public static void copied(PlotBuilder plot) {
        setup(plot, false);
        plot.test(helper -> helper.startSequence()
                .thenWaitUntil(() -> checkRequesting(helper))
                .thenExecute(() -> {
                    var level = helper.getLevel();
                    var pos = helper.absolutePos(COPY);
                    var state = helper.getBlockState(MACHINE);
                    level.setBlockAndUpdate(pos, state);
                    level.setBlockEntity(BlockEntity.loadStatic(pos, state, save(helper), level.registryAccess()));
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    deliver(helper, STOCK);
                    var copy = helper.getBlockEntity(COPY, InterfaceBlockEntity.class);
                    helper.assertEquals(COPY, (long) STOCK, copy.getStorage().getAmount(0));
                    helper.assertEquals(MACHINE, 0L, logic(helper).getStorage().getAmount(0));
                })
                .thenIdle(5)
                .thenWaitUntil(() -> checkRequesting(helper))
                .thenExecute(() -> {
                    deliver(helper, STOCK);
                    helper.assertEquals(MACHINE, (long) STOCK, logic(helper).getStorage().getAmount(0));
                })
                .thenSucceed());
    }

    @TestPlot(value = "interface_order_broken", maxTicks = 1200)
    public static void broken(PlotBuilder plot) {
        setup(plot, false);
        plot.test(helper -> helper.startSequence()
                .thenWaitUntil(() -> checkRequesting(helper))
                .thenExecute(() -> {
                    deliver(helper, BEFORE);
                    helper.destroyBlock(MACHINE);
                    deliver(helper, STOCK - BEFORE);
                    helper.assertItemEntityCountIs(Items.OAK_PLANKS, MACHINE, 3, BEFORE);
                    helper.assertEquals(ENERGY, (long) (STOCK - BEFORE), inNetwork(helper));
                })
                .thenSucceed());
    }

    /**
     * The export bus doesn't need the slot of the job, but it also has to notice that the job is done.
     */
    @TestPlot(value = "export_bus_order_read_again", maxTicks = 1200)
    public static void exportBusReadAgain(PlotBuilder plot) {
        network(plot);
        var chest = MACHINE.above();
        plot.cable(MACHINE).part(Direction.UP, AEParts.EXPORT_BUS, bus -> {
            bus.getUpgrades().addItems(AEItems.CRAFTING_CARD.stack());
            bus.getConfig().setStack(0, new GenericStack(planks(), 1));
        });
        plot.chest(chest);
        plot.test(helper -> helper.startSequence()
                .thenWaitUntil(() -> checkRequesting(helper))
                .thenExecute(() -> {
                    read(helper, save(helper));
                    deliver(helper, 1);
                    helper.assertEquals(chest, 1L, helper.countContainerContentAt(chest).get(planks()));
                })
                .thenIdle(5)
                .thenWaitUntil(() -> checkRequesting(helper))
                .thenExecute(() -> {
                    deliver(helper, 1);
                    helper.assertEquals(chest, 2L, helper.countContainerContentAt(chest).get(planks()));
                })
                .thenSucceed());
    }

    private static void interfaceOrder(PlotBuilder plot, boolean part, Consumer<PlotTestHelper> event) {
        interfaceOrder(plot, part, event, STOCK - BEFORE);
    }

    private static void interfaceOrder(PlotBuilder plot, boolean part, Consumer<PlotTestHelper> event, int after) {
        setup(plot, part);
        plot.test(helper -> helper.startSequence()
                .thenWaitUntil(() -> checkRequesting(helper))
                .thenExecute(() -> {
                    deliver(helper, BEFORE);
                    helper.assertEquals(MACHINE, (long) BEFORE, logic(helper).getStorage().getAmount(0));
                    event.accept(helper);
                    deliver(helper, after);
                    checkTotal(helper);
                })
                .thenWaitUntil(() -> {
                    checkTotal(helper);
                    helper.assertEquals(MACHINE, (long) STOCK, logic(helper).getStorage().getAmount(0));
                })
                // Everything is back to normal: it orders again when its stock is gone
                .thenExecute(() -> logic(helper).getStorage().extract(0, planks(), STOCK, Actionable.MODULATE))
                .thenIdle(5)
                .thenWaitUntil(() -> checkRequesting(helper))
                .thenExecute(() -> {
                    deliver(helper, STOCK);
                    helper.assertEquals(MACHINE, (long) STOCK, logic(helper).getStorage().getAmount(0));
                    checkTotal(helper);
                })
                .thenSucceed());
    }

    private static void network(PlotBuilder plot) {
        plot.creativeEnergyCell(ENERGY);
        plot.block(ENERGY.east(), AEBlocks.CRAFTING_STORAGE_1K);
        plot.cable(ENERGY.west()).craftingEmitter(Direction.WEST, Items.OAK_PLANKS);
        // The front of the drive looks away from the energy cell, it doesn't connect there
        plot.drive(ENERGY.north()).addItemCell64k();
    }

    private static void setup(PlotBuilder plot, boolean part) {
        network(plot);
        if (part) {
            plot.cable(MACHINE).part(Direction.UP, AEParts.INTERFACE, iface -> configure(iface.getInterfaceLogic()));
        } else {
            plot.blockEntity(MACHINE, AEBlocks.INTERFACE, iface -> configure(iface.getInterfaceLogic()));
        }
    }

    private static void configure(InterfaceLogic logic) {
        logic.getUpgrades().addItems(AEItems.CRAFTING_CARD.stack());
        logic.getConfig().setStack(0, new GenericStack(planks(), STOCK));
    }

    private static void cardOutAndIn(PlotTestHelper helper) {
        var upgrades = logic(helper).getUpgrades();
        var card = upgrades.removeItems(1, ItemStack.EMPTY, null);
        helper.check(AEItems.CRAFTING_CARD.is(card), "no crafting card in the interface", MACHINE);
        upgrades.addItems(card);
    }

    private static void memoryCard(PlotTestHelper helper) {
        var host = machine(helper);
        var settings = DataComponentMap.builder();
        MemoryCardItem.exportGenericSettings(host, settings);
        var player = Platform.getFakePlayer(helper.getLevel(), null);
        MemoryCardItem.importGenericSettings(host, settings.build(), player);
        helper.check(logic(helper).getUpgrades().isInstalled(AEItems.CRAFTING_CARD), "crafting card is gone", MACHINE);
    }

    private static void reload(PlotTestHelper helper) {
        var level = helper.getLevel();
        var pos = helper.absolutePos(MACHINE);
        var data = save(helper);
        helper.getBlockEntity(MACHINE, AEBaseBlockEntity.class).onChunkUnloaded();
        level.removeBlockEntity(pos);
        // The next items arrive before the grid knows the new block entity
        level.setBlockEntity(BlockEntity.loadStatic(pos, level.getBlockState(pos), data, level.registryAccess()));
    }

    private static CompoundTag save(PlotTestHelper helper) {
        return helper.getBlockEntity(MACHINE, AEBaseBlockEntity.class)
                .saveWithFullMetadata(helper.getLevel().registryAccess());
    }

    private static void read(PlotTestHelper helper, CompoundTag data) {
        helper.getBlockEntity(MACHINE, AEBaseBlockEntity.class).loadWithComponents(
                TagValueInput.create(ProblemReporter.DISCARDING, helper.getLevel().registryAccess(), data));
    }

    private static void changeJob(CompoundTag machineData) {
        var link = machineData.getCompound("links-0").orElseThrow();
        link.store("craftId", UUIDUtil.CODEC, NbtOps.INSTANCE, UUID.randomUUID());
    }

    private static Object machine(PlotTestHelper helper) {
        var be = helper.getLevel().getBlockEntity(helper.absolutePos(MACHINE));
        return be instanceof InterfaceBlockEntity ? be : helper.getPart(MACHINE, Direction.UP, InterfacePart.class);
    }

    private static InterfaceLogic logic(PlotTestHelper helper) {
        return machine(helper) instanceof InterfaceBlockEntity be ? be.getInterfaceLogic()
                : helper.getPart(MACHINE, Direction.UP, InterfacePart.class).getInterfaceLogic();
    }

    /**
     * Unlike the helper's method this also works while the machine is being reloaded.
     */
    private static IGrid grid(PlotTestHelper helper) {
        var grid = helper.getBlockEntity(ENERGY, AENetworkedBlockEntity.class).getMainNode().getGrid();
        helper.check(grid != null, "no grid", ENERGY);
        return grid;
    }

    private static void checkRequesting(PlotTestHelper helper) {
        // Refused items need a place to go
        helper.check(grid(helper).getStorageService().getInventory().insert(AEItemKey.of(Items.STICK), 1,
                Actionable.SIMULATE, new BaseActionSource()) == 1, "the network has no storage", ENERGY);
        helper.check(grid(helper).getCraftingService().isRequesting(planks()), "no job is running", MACHINE);
    }

    /**
     * Hands a crafting result to the network, like the machine that made it.
     */
    private static void deliver(PlotTestHelper helper, long amount) {
        var inserted = grid(helper).getStorageService().getInventory().insert(planks(), amount,
                Actionable.MODULATE, new BaseActionSource());
        helper.assertEquals(ENERGY, amount, inserted);
    }

    private static long inNetwork(PlotTestHelper helper) {
        return grid(helper).getStorageService().getInventory().getAvailableStacks().get(planks());
    }

    private static void checkTotal(PlotTestHelper helper) {
        var inInterface = logic(helper).getStorage().getAmount(0);
        var inNetwork = inNetwork(helper);
        helper.check(inInterface + inNetwork == STOCK,
                inInterface + " in the interface + " + inNetwork + " in the network, expected " + STOCK, MACHINE);
    }
}
