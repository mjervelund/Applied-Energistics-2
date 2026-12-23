package appeng.me.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;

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
 * {@link NetworkStorage#extract}, and {@link NetworkStorage#insert} when it looks for the preferred storage, only ask
 * the basic drive cells that may hold the key.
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
        storage.list(listing);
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
    void presentKeyOnlyAsksCellsThatHoldIt() {
        list();
        assertThat(storage.extract(STONE, 100, Actionable.SIMULATE, SRC)).isEqualTo(10);
        assertThat(cellExtractCalls()).isEqualTo(1);
        // The cell that received the key after the listing is asked as well
        storage.insert(DIAMOND, 1, Actionable.MODULATE, SRC);
        assertThat(storage.extract(DIAMOND, 5, Actionable.MODULATE, SRC)).isEqualTo(1);
        assertThat(cellExtractCalls()).isEqualTo(2);
    }

    @Test
    void insertOnlyLooksForThePreferredCellAmongThoseThatHoldTheKey() {
        assertThat(storage.insert(STONE, 1, Actionable.MODULATE, SRC)).isEqualTo(1);
        assertThat(preferredCalls()).isEqualTo(2); // both cells of the higher priority
        list();
        assertThat(storage.insert(STONE, 1, Actionable.MODULATE, SRC)).isEqualTo(1);
        assertThat(preferredCalls()).isEqualTo(3);
        assertThat(cells.get(3).getAvailableStacks().get(STONE)).isEqualTo(12);
        // Nobody has the key, so it goes to the first cell of the higher priority
        assertThat(storage.insert(DIAMOND, 1, Actionable.MODULATE, SRC)).isEqualTo(1);
        assertThat(preferredCalls()).isEqualTo(3);
        assertThat(cells.get(1).getAvailableStacks().get(DIAMOND)).isEqualTo(1);
    }

    private long preferredCalls() {
        return cells.stream().mapToLong(c -> c.preferredCalls).sum();
    }

    /**
     * The same operations on two identical storages, only one of which has a listing, move the same amounts from and to
     * the same cells.
     */
    @Test
    void movesTheSameToAndFromTheSameCellsAsWithoutListing() {
        var random = new Random(3);
        var keys = Stream.of(Items.DIAMOND, Items.STONE, Items.DIRT, Items.IRON_SWORD, Items.STICK, Items.SAND)
                .map(AEItemKey::of).toList();
        var listed = new NetworkStorage(() -> {
        });
        var plain = new NetworkStorage(() -> {
        });
        var mounts = new ArrayList<List<MEStorage>>();
        for (int i = 0; i < 24; i++) {
            var pair = new ArrayList<MEStorage>();
            int priority = random.nextInt(4);
            for (var target : List.of(listed, plain)) {
                MEStorage mount;
                if (i % 6 == 0) {
                    mount = new OneKeyStorage(keys.get(i / 6), 50);
                } else {
                    mount = new CountingWatcher(Objects.requireNonNull(
                            StorageCells.getCellInventory(new ItemStack(AEItems.ITEM_CELL_1K.get()), null)));
                }
                target.mount(priority, mount);
                pair.add(mount);
            }
            mounts.add(pair);
        }

        for (int step = 0; step < 5000; step++) {
            if (step % 500 == 0) {
                listed.list(new KeyCounter());
            }
            var key = keys.get(random.nextInt(keys.size()));
            var mode = random.nextInt(4) == 0 ? Actionable.SIMULATE : Actionable.MODULATE;
            long amount = 1 + random.nextInt(9000);
            if (random.nextBoolean()) {
                assertThat(listed.insert(key, amount, mode, SRC)).isEqualTo(plain.insert(key, amount, mode, SRC));
            } else {
                assertThat(listed.extract(key, amount, mode, SRC)).isEqualTo(plain.extract(key, amount, mode, SRC));
            }
            for (var pair : mounts) {
                assertThat(toMap(pair.get(0).getAvailableStacks())).as("step %d", step)
                        .isEqualTo(toMap(pair.get(1).getAvailableStacks()));
            }
        }
    }

    @Test
    void listingTakenDuringRecursiveUseIsIgnored() {
        var reentrant = new OneKeyStorage(STONE, 1) {
            @Override
            public long extract(AEKey what, long amount, Actionable mode, IActionSource source) {
                // list refuses the recursive call and lists nothing
                storage.list(new KeyCounter());
                return 0;
            }
        };
        cells.get(0).insert(DIAMOND, 2, Actionable.MODULATE, SRC);
        storage.mount(5, reentrant);
        storage.extract(STONE, 1, Actionable.SIMULATE, SRC);
        assertThat(storage.extract(DIAMOND, 10, Actionable.MODULATE, SRC)).isEqualTo(2);
    }

    @Test
    void collectChangesNeedsAListing() {
        assertThat(storage.collectChanges(new Object2LongOpenHashMap<>())).isFalse();
        list();
        assertThat(storage.collectChanges(new Object2LongOpenHashMap<>())).isTrue();
        storage.mount(0, newCell());
        assertThat(storage.collectChanges(new Object2LongOpenHashMap<>())).isFalse();
    }

    @Test
    void collectChangesDoesNotListCells() {
        list();
        storage.insert(DIAMOND, 5, Actionable.MODULATE, SRC);
        storage.extract(STONE, 4, Actionable.MODULATE, SRC);
        storage.insert(STONE, 1, Actionable.SIMULATE, SRC);
        var listCalls = cells.stream().mapToLong(c -> c.listCalls).sum();
        var changes = new Object2LongOpenHashMap<AEKey>();
        assertThat(storage.collectChanges(changes)).isTrue();
        assertThat(changes).isEqualTo(Map.of(DIAMOND, 5L, STONE, -4L));
        assertThat(cells.stream().mapToLong(c -> c.listCalls).sum()).isEqualTo(listCalls);
        changes.clear();
        assertThat(storage.collectChanges(changes)).isTrue();
        assertThat(changes).isEmpty();
    }

    @Test
    void storageMountedWhileChangesAreCollected() {
        var added = newCell();
        added.insert(DIAMOND, 7, Actionable.MODULATE, SRC);
        var mounting = new OneKeyStorage(STONE, 1) {
            boolean mount;

            @Override
            public void getAvailableStacks(KeyCounter out) {
                super.getAvailableStacks(out);
                if (mount) {
                    mount = false;
                    storage.mount(0, added);
                }
            }
        };
        storage.mount(0, mounting);
        list();
        mounting.mount = true;
        assertThat(storage.collectChanges(new Object2LongOpenHashMap<>())).isFalse();
        list();
        assertThat(listing.get(DIAMOND)).isEqualTo(7);
    }

    /**
     * After random operations, the last listing plus the collected changes is always the same as a new listing.
     */
    @Test
    void changesMatchAFullListing() {
        var random = new Random(26);
        var keys = Stream.of(Items.DIAMOND, Items.STONE, Items.DIRT, Items.IRON_SWORD, Items.STICK, Items.SAND)
                .map(AEItemKey::of).toList();
        // Small cells that fill up, half of them with a void card
        for (int i = 0; i < 4; i++) {
            var stack = new ItemStack(AEItems.ITEM_CELL_1K.get());
            if (i % 2 == 0) {
                AEItems.ITEM_CELL_1K.get().getUpgrades(stack).addItems(new ItemStack(AEItems.VOID_CARD.get()));
            }
            var cell = new CountingWatcher(Objects.requireNonNull(StorageCells.getCellInventory(stack, null)));
            cells.add(cell);
            storage.mount(2 + i % 2, cell);
        }
        var others = List.of(new OneKeyStorage(DIAMOND, 40), new OneKeyStorage(AEItemKey.of(Items.SAND), 0));
        others.forEach(o -> storage.mount(1, o));

        list();
        for (int step = 0; step < 5000; step++) {
            for (int i = random.nextInt(4); i >= 0; i--) {
                var key = keys.get(random.nextInt(keys.size()));
                var mode = random.nextInt(4) == 0 ? Actionable.SIMULATE : Actionable.MODULATE;
                switch (random.nextInt(8)) {
                    case 0, 1, 2 -> storage.insert(key, 1 + random.nextInt(6000), mode, SRC);
                    case 3, 4, 5, 6 -> storage.extract(key, 1 + random.nextInt(9000), mode, SRC);
                    default -> others.get(random.nextInt(2)).amount = random.nextInt(3) * 10;
                }
            }
            if (random.nextInt(200) == 0) {
                var cell = cells.get(random.nextInt(cells.size()));
                storage.unmount(cell);
                storage.mount(random.nextInt(4), cell);
            }

            var changes = new Object2LongOpenHashMap<AEKey>();
            if (storage.collectChanges(changes)) {
                changes.forEach(listing::add);
                listing.removeZeros();
            } else {
                list();
            }
            var expected = new KeyCounter();
            storage.getAvailableStacks(expected);
            assertThat(toMap(listing)).as("step %d", step).isEqualTo(toMap(expected));
        }
    }

    private static Map<AEKey, Long> toMap(KeyCounter counter) {
        var map = new HashMap<AEKey, Long>();
        for (var entry : counter) {
            map.put(entry.getKey(), entry.getLongValue());
        }
        return map;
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
        big.list(new KeyCounter());
        long t2 = System.nanoTime();
        for (int i = 0; i < n; i++) {
            big.extract(DIAMOND, 64, Actionable.SIMULATE, SRC);
        }
        long t3 = System.nanoTime();
        long t4 = System.nanoTime();
        for (int i = 0; i < n; i++) {
            big.insert(DIAMOND, 1, Actionable.MODULATE, SRC);
            big.extract(DIAMOND, 1, Actionable.MODULATE, SRC);
        }
        long t5 = System.nanoTime();
        System.out.printf("NetworkStorageListingTest timing: insert and extract over 1000 cells: %.2f us%n",
                (t5 - t4) / 1e3 / n);
        System.out.printf(
                "NetworkStorageListingTest timing: absent-key extract over 1000 cells: %.2f us without listing, %.3f us with%n",
                (t1 - t0) / 1e3 / n, (t3 - t2) / 1e3 / n);
    }

    private static class CountingWatcher extends DriveWatcher {
        long extractCalls;
        long listCalls;
        long preferredCalls;

        CountingWatcher(StorageCell cell) {
            super(cell, () -> {
            });
        }

        @Override
        public void getAvailableStacks(KeyCounter out) {
            listCalls++;
            super.getAvailableStacks(out);
        }

        @Override
        public boolean isPreferredStorageFor(AEKey input, IActionSource source) {
            preferredCalls++;
            return super.isPreferredStorageFor(input, source);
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
