package appeng.server.testplots;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;

import appeng.api.config.AccessRestriction;
import appeng.api.config.Actionable;
import appeng.api.config.Settings;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEItemKey;
import appeng.core.definitions.AEBlocks;
import appeng.core.definitions.AEParts;
import appeng.parts.automation.StorageLevelEmitterPart;
import appeng.server.testworld.PlotBuilder;
import appeng.server.testworld.PlotTestHelper;

/**
 * Level emitters on grids whose storage changes without going through the grid itself.
 */
@TestPlotClass
public final class LevelEmitterTestPlots {
    private LevelEmitterTestPlots() {
    }

    // Not a constant: this class is loaded before items have their components
    private static AEItemKey diamond() {
        return AEItemKey.of(Items.DIAMOND);
    }

    private static void assertEmitter(PlotTestHelper helper, BlockPos pos, boolean on) {
        var emitter = helper.getPart(pos, Direction.UP, StorageLevelEmitterPart.class);
        helper.check((emitter.isProvidingStrongPower() > 0) == on, "emitter should be " + (on ? "on" : "off"), pos);
    }

    /**
     * Items put into or taken out of a chest behind a storage bus by something else than AE2.
     */
    @TestPlot(value = "level_emitter_chest_changed_externally", maxTicks = 400 /* the chest is polled */)
    public static void levelEmitterChest(PlotBuilder plot) {
        var origin = BlockPos.ZERO;
        var chestPos = origin.east();
        plot.creativeEnergyCell(origin.below());
        plot.cable(origin)
                .part(Direction.EAST, AEParts.STORAGE_BUS)
                .part(Direction.UP, AEParts.LEVEL_EMITTER, emitter -> {
                    emitter.getConfig().addFilter(Items.DIAMOND);
                    emitter.setReportingValue(10);
                });
        plot.chest(chestPos);

        plot.test(helper -> helper.startSequence()
                .thenWaitUntil(() -> helper.assertGridOnline(origin))
                .thenIdle(20)
                .thenExecute(() -> {
                    assertEmitter(helper, origin, false);
                    setChest(helper, chestPos, 9);
                })
                .thenIdle(80)
                .thenExecute(() -> {
                    helper.assertNetworkContains(origin, diamond());
                    assertEmitter(helper, origin, false);
                    setChest(helper, chestPos, 10);
                })
                .thenWaitUntil(() -> assertEmitter(helper, origin, true))
                .thenExecute(() -> setChest(helper, chestPos, 9))
                .thenWaitUntil(() -> assertEmitter(helper, origin, false))
                .thenSucceed());
    }

    private static void setChest(PlotTestHelper helper, BlockPos pos, int diamonds) {
        helper.getBlockEntity(pos, BaseContainerBlockEntity.class).setItem(0, new ItemStack(Items.DIAMOND, diamonds));
    }

    /**
     * An emitter on a subnet that sees the main grid through a storage bus on an interface. The main grid has a drive
     * and a storage bus on a chest.
     */
    @TestPlot(value = "level_emitter_on_subnet_of_main_grid", maxTicks = 400 /* the chest is polled */)
    public static void levelEmitterSubnet(PlotBuilder plot) {
        var sub = BlockPos.ZERO;
        var main = sub.east();
        var chestPos = main.east().east();
        plot.block(main, AEBlocks.INTERFACE);
        plot.creativeEnergyCell(main.below());
        plot.storageDrive(main.above());
        plot.cable(main.east()).part(Direction.EAST, AEParts.STORAGE_BUS, bus -> {
            // Inserted items go into the drive
            bus.getConfigManager().putSetting(Settings.ACCESS, AccessRestriction.READ);
        });
        plot.chest(chestPos);
        plot.creativeEnergyCell(sub.west());
        plot.cable(sub)
                .part(Direction.EAST, AEParts.STORAGE_BUS)
                .part(Direction.UP, AEParts.LEVEL_EMITTER, emitter -> {
                    emitter.getConfig().addFilter(Items.DIAMOND);
                    emitter.setReportingValue(10);
                });

        plot.test(helper -> helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertGridOnline(sub);
                    helper.assertGridOnline(main);
                })
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.check(helper.getGrid(sub) != helper.getGrid(main), "grids are connected", sub);
                    insert(helper, main, 9);
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    assertEmitter(helper, sub, false);
                    insert(helper, main, 1);
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    assertEmitter(helper, sub, true);
                    // Through the subnet
                    var extracted = helper.getGrid(sub).getStorageService().getInventory().extract(diamond(), 4,
                            Actionable.MODULATE, IActionSource.empty());
                    helper.check(extracted == 4, "extracted " + extracted, sub);
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    assertEmitter(helper, sub, false);
                    assertAmount(helper, sub, main, 6);
                    // Behind the back of both grids
                    setChest(helper, chestPos, 4);
                })
                .thenWaitUntil(() -> assertEmitter(helper, sub, true))
                .thenExecute(() -> {
                    assertAmount(helper, sub, main, 10);
                    setChest(helper, chestPos, 3);
                })
                .thenWaitUntil(() -> assertEmitter(helper, sub, false))
                .thenExecute(() -> assertAmount(helper, sub, main, 9))
                // The subnet loses sight of the main grid
                .thenExecute(() -> helper.destroyBlock(main))
                .thenWaitUntil(() -> helper.check(
                        helper.getGrid(sub).getStorageService().getCachedInventory().get(diamond()) == 0,
                        "still sees diamonds", sub))
                .thenSucceed());
    }

    private static void insert(PlotTestHelper helper, BlockPos pos, long amount) {
        var inserted = helper.getGrid(pos).getStorageService().getInventory().insert(diamond(), amount,
                Actionable.MODULATE, IActionSource.empty());
        helper.check(inserted == amount, "inserted " + inserted, pos);
    }

    private static void assertAmount(PlotTestHelper helper, BlockPos sub, BlockPos main, long amount) {
        for (var pos : new BlockPos[] { sub, main }) {
            var storage = helper.getGrid(pos).getStorageService();
            helper.assertEquals(pos, amount, storage.getCachedInventory().get(diamond()));
            helper.assertEquals(pos, amount, storage.getInventory().getAvailableStacks().get(diamond()));
        }
    }
}
