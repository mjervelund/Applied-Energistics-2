package appeng.server.testplots;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Items;

import appeng.api.config.Actionable;
import appeng.api.stacks.AEItemKey;
import appeng.core.definitions.AEParts;
import appeng.me.helpers.BaseActionSource;
import appeng.server.testworld.PlotBuilder;

/**
 * The grid storage skips drive cells for keys that were absent from its last listing; an export bus must still export a
 * key that arrives after that listing.
 */
@TestPlotClass
public final class ExportBusListingTestPlots {
    private ExportBusListingTestPlots() {
    }

    @TestPlot("export_bus_item_inserted_after_listing")
    public static void exportBusItemInsertedAfterListing(PlotBuilder plot) {
        var origin = BlockPos.ZERO;
        var output = origin.above().east();
        plot.creativeEnergyCell(origin);
        plot.cable(origin.above())
                .part(Direction.EAST, AEParts.EXPORT_BUS, bus -> bus.getConfig().addFilter(Items.DIAMOND));
        plot.chest(output);
        plot.storageDrive(origin.above().west());

        plot.test(helper -> helper.startSequence()
                .thenWaitUntil(() -> helper.getGrid(origin))
                .thenIdle(20) // the bus finds nothing and slows down
                .thenExecute(() -> {
                    helper.assertContainerEmpty(output);
                    var storage = helper.getGrid(origin).getStorageService();
                    // Take a listing without diamonds, then insert them through the grid
                    helper.check(storage.getCachedInventory().get(AEItemKey.of(Items.DIAMOND)) == 0,
                            "no diamonds listed yet");
                    var inserted = storage.getInventory().insert(AEItemKey.of(Items.DIAMOND), 5,
                            Actionable.MODULATE, new BaseActionSource());
                    helper.check(inserted == 5, "diamonds inserted into the drive");
                })
                .thenWaitUntil(() -> helper.assertContainerContains(output, Items.DIAMOND))
                .thenSucceed());
    }
}
