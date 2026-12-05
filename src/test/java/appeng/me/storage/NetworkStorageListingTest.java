package appeng.me.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import appeng.api.config.Actionable;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import appeng.api.storage.MEStorage;
import appeng.api.storage.StorageCells;
import appeng.api.storage.cells.StorageCell;
import appeng.core.definitions.AEItems;
import appeng.me.helpers.BaseActionSource;
import appeng.util.BootstrapMinecraft;

/**
 * {@link NetworkStorage#extract} skips basic drive cells for keys that are absent from the last listing.
 */
@BootstrapMinecraft
public class NetworkStorageListingTest {
    private static final IActionSource SRC = new BaseActionSource();
    private static final AEItemKey DIAMOND = AEItemKey.of(Items.DIAMOND);
    private static final AEItemKey STONE = AEItemKey.of(Items.STONE);

    private NetworkStorage storage;
    private KeyCounter listing;
    private List<CountingWatcher> cells;

    @BeforeEach
    void setUp() {
        storage = new NetworkStorage(() -> {
        });
        listing = new KeyCounter();
        cells = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            var cell = newCell();
            cells.add(cell);
            storage.mount(i % 2, cell);
        }
        cells.get(3).insert(STONE, 10, Actionable.MODULATE, SRC);
    }

    private static CountingWatcher newCell() {
        var cell = StorageCells.getCellInventory(new ItemStack(AEItems.ITEM_CELL_64K.get()), null);
        return new CountingWatcher(Objects.requireNonNull(cell));
    }

    private void list() {
        listing.clear();
        storage.getAvailableStacks(listing);
        storage.setListing(listing);
    }

    private long cellExtractCalls() {
        return cells.stream().mapToLong(c -> c.extractCalls).sum();
    }

    @Test
    void withoutListingEveryCellIsAsked() {
        assertThat(storage.extract(DIAMOND, 1, Actionable.SIMULATE, SRC)).isZero();
        assertThat(cellExtractCalls()).isEqualTo(4);
    }

    @Test
    void absentKeySkipsCells() {
        list();
        assertThat(storage.extract(DIAMOND, 1, Actionable.SIMULATE, SRC)).isZero();
        assertThat(storage.extract(DIAMOND, 1, Actionable.MODULATE, SRC)).isZero();
        assertThat(cellExtractCalls()).isZero();
        // Present keys are still extracted normally
        assertThat(storage.extract(STONE, 4, Actionable.MODULATE, SRC)).isEqualTo(4);
        assertThat(storage.extract(STONE, 100, Actionable.MODULATE, SRC)).isEqualTo(6);
    }

    @Test
    void absentKeyWithOnlyCellsSkipsTheWalk() {
        list();
        assertThat(storage.extract(DIAMOND, 1, Actionable.MODULATE, SRC)).isZero();
        assertThat(cellExtractCalls()).isZero();
        assertThat(storage.extract(STONE, 1, Actionable.MODULATE, SRC)).isEqualTo(1);
    }

    @Test
    void keyInsertedAfterListingIsFound() {
        list();
        assertThat(storage.insert(DIAMOND, 5, Actionable.MODULATE, SRC)).isEqualTo(5);
        assertThat(storage.extract(DIAMOND, 10, Actionable.MODULATE, SRC)).isEqualTo(5);
    }

    @Test
    void simulatedInsertIsNotRecorded() {
        list();
        assertThat(storage.insert(DIAMOND, 5, Actionable.SIMULATE, SRC)).isEqualTo(5);
        assertThat(storage.extract(DIAMOND, 10, Actionable.SIMULATE, SRC)).isZero();
        assertThat(cellExtractCalls()).isZero();
    }

    @Test
    void mountingACellDropsTheListing() {
        list();
        var full = newCell();
        full.insert(DIAMOND, 7, Actionable.MODULATE, SRC);
        storage.mount(0, full);
        assertThat(storage.extract(DIAMOND, 10, Actionable.MODULATE, SRC)).isEqualTo(7);
    }

    @Test
    void cellChangedOutsideTheGridWhileUnmountedIsFound() {
        list();
        var cell = cells.get(0);
        storage.unmount(cell);
        cell.insert(DIAMOND, 3, Actionable.MODULATE, SRC);
        storage.mount(0, cell);
        assertThat(storage.extract(DIAMOND, 10, Actionable.MODULATE, SRC)).isEqualTo(3);
    }

    @Test
    void otherStorageIsStillAsked() {
        var other = new OneKeyStorage(DIAMOND, 0);
        storage.mount(0, other);
        list();
        other.amount = 20; // changed without telling the grid, like a storage bus target
        assertThat(storage.extract(DIAMOND, 50, Actionable.MODULATE, SRC)).isEqualTo(20);
        assertThat(cellExtractCalls()).isZero();
    }

    @Test
    void manyInsertedKeysDropTheListing() {
        list();
        var inserted = new ArrayList<AEKey>();
        for (var item : net.minecraft.core.registries.BuiltInRegistries.ITEM) {
            if (inserted.size() > 1100) {
                break;
            }
            var key = AEItemKey.of(item);
            if (key == null || key.equals(STONE)) {
                continue;
            }
            // Insert into the non-cell storage path is not possible here; cells hold 63 types each, so
            // most of these inserts fail and are not recorded. Insert-and-extract keeps the cells empty.
            if (storage.insert(key, 1, Actionable.MODULATE, SRC) == 1) {
                inserted.add(key);
                assertThat(storage.extract(key, 1, Actionable.MODULATE, SRC)).isEqualTo(1);
            }
        }
        assertThat(inserted.size()).isGreaterThan(1024);
        // After the drop, every cell is asked again
        var before = cellExtractCalls();
        storage.extract(DIAMOND, 1, Actionable.SIMULATE, SRC);
        assertThat(cellExtractCalls() - before).isEqualTo(4);
    }

    @Test
    void listingTakenDuringRecursiveUseIsIgnored() {
        var reentrant = new OneKeyStorage(STONE, 1) {
            @Override
            public long extract(AEKey what, long amount, Actionable mode, IActionSource source) {
                // getAvailableStacks refuses the recursive call and lists nothing
                var partial = new KeyCounter();
                storage.getAvailableStacks(partial);
                storage.setListing(partial);
                return 0;
            }
        };
        cells.get(0).insert(DIAMOND, 2, Actionable.MODULATE, SRC);
        storage.mount(5, reentrant);
        storage.extract(STONE, 1, Actionable.SIMULATE, SRC);
        assertThat(storage.extract(DIAMOND, 10, Actionable.MODULATE, SRC)).isEqualTo(2);
    }

    /**
     * Not an assertion: prints the cost of a missed extract over many cells with and without the listing.
     */
    @Test
    void timing() {
        var big = new NetworkStorage(() -> {
        });
        for (int i = 0; i < 1000; i++) {
            var cell = newCell();
            cell.insert(STONE, 1, Actionable.MODULATE, SRC);
            big.mount(i % 3, cell);
        }
        int n = 20_000;
        long t0 = System.nanoTime();
        for (int i = 0; i < n; i++) {
            big.extract(DIAMOND, 64, Actionable.SIMULATE, SRC);
        }
        long t1 = System.nanoTime();
        var l = new KeyCounter();
        big.getAvailableStacks(l);
        big.setListing(l);
        long t2 = System.nanoTime();
        for (int i = 0; i < n; i++) {
            big.extract(DIAMOND, 64, Actionable.SIMULATE, SRC);
        }
        long t3 = System.nanoTime();
        System.out.printf(
                "NetworkStorageListingTest timing: absent-key extract over 1000 cells: %.2f us without listing, %.3f us with%n",
                (t1 - t0) / 1e3 / n, (t3 - t2) / 1e3 / n);
    }

    private static class CountingWatcher extends DriveWatcher {
        long extractCalls;

        CountingWatcher(StorageCell cell) {
            super(cell, () -> {
            });
        }

        @Override
        public long extract(AEKey what, long amount, Actionable mode, IActionSource source) {
            extractCalls++;
            return super.extract(what, amount, mode, source);
        }
    }

    private static class OneKeyStorage implements MEStorage {
        final AEKey key;
        long amount;

        OneKeyStorage(AEKey key, long amount) {
            this.key = key;
            this.amount = amount;
        }

        @Override
        public long extract(AEKey what, long amount, Actionable mode, IActionSource source) {
            if (!what.equals(key)) {
                return 0;
            }
            var n = Math.min(amount, this.amount);
            if (mode == Actionable.MODULATE) {
                this.amount -= n;
            }
            return n;
        }

        @Override
        public void getAvailableStacks(KeyCounter out) {
            if (amount > 0) {
                out.add(key, amount);
            }
        }

        @Override
        public net.minecraft.network.chat.Component getDescription() {
            return net.minecraft.network.chat.Component.literal("one key");
        }
    }
}
