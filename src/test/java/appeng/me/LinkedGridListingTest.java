package appeng.me;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import appeng.api.config.Actionable;
import appeng.api.config.IncludeExclude;
import appeng.api.networking.IStackWatcher;
import appeng.api.networking.security.IActionSource;
import appeng.api.networking.storage.IStorageWatcherNode;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import appeng.api.storage.IStorageMounts;
import appeng.api.storage.IStorageProvider;
import appeng.api.storage.MEStorage;
import appeng.api.storage.StorageCells;
import appeng.core.definitions.AEItems;
import appeng.me.storage.DriveWatcher;
import appeng.me.storage.LinkedNetworkStorage;
import appeng.me.storage.MEInventoryHandler;
import appeng.me.storage.NetworkStorage;
import appeng.me.storage.NullInventory;
import appeng.util.prioritylist.IPartitionList;

/**
 * A grid that shows another grid's contents (a storage bus on an interface) follows the listing of that grid.
 */
class LinkedGridListingTest extends AbstractGridNodeTest {
    private static final AEKey DIAMOND = AEItemKey.of(Items.DIAMOND);
    private static final AEKey STONE = AEItemKey.of(Items.STONE);

    @Test
    void changesOfTheOtherGridAreSeenWithoutListingItsCells() {
        var main = new TestGrid();
        var cell = main.addCell();
        var sub = new TestGrid();
        sub.watch();
        sub.link(main);
        main.insert(DIAMOND, 5);
        sub.tick();
        assertThat(sub.notified).containsEntry(DIAMOND, 5L);

        var listings = cell.listCalls;
        for (int i = 0; i < 10; i++) {
            main.insert(DIAMOND, 1);
            // Seen in the same tick, even though the main grid's turn comes later
            sub.tick();
            assertThat(sub.notified).containsEntry(DIAMOND, 6L + i);
            main.tick();
        }
        main.extract(DIAMOND, 15);
        sub.tick();
        assertThat(sub.notified).containsEntry(DIAMOND, 0L);
        assertThat(cell.listCalls).isEqualTo(listings);
    }

    @Test
    void chainOfGridsIsFollowed() {
        var main = new TestGrid();
        var cell = main.addCell();
        var middle = new TestGrid();
        middle.link(main);
        var sub = new TestGrid();
        sub.link(middle);
        sub.watch();
        sub.tick();
        var listings = cell.listCalls;

        main.insert(DIAMOND, 5);
        sub.tick();
        assertThat(sub.notified).containsEntry(DIAMOND, 5L);
        assertThat(cell.listCalls).isEqualTo(listings);
    }

    @Test
    void filterChangesAreSeen() {
        var main = new TestGrid();
        main.addCell();
        main.insert(DIAMOND, 5);
        main.insert(STONE, 7);
        var sub = new TestGrid();
        sub.watch();
        var link = sub.link(main);
        sub.tick();
        assertThat(sub.cached()).isEqualTo(Map.of(DIAMOND, 5L, STONE, 7L));

        link.filter(DIAMOND);
        sub.tick();
        assertThat(sub.cached()).isEqualTo(Map.of(DIAMOND, 5L));
        assertThat(sub.notified).containsEntry(STONE, 0L);

        link.filter(null);
        sub.tick();
        assertThat(sub.cached()).isEqualTo(Map.of(DIAMOND, 5L, STONE, 7L));
    }

    @Test
    void storageWithUnseenChangesBehindTheOtherGridIsStillSeen() {
        var main = new TestGrid();
        var hidden = new KeyCounter();
        main.mount(new MEStorage() {
            @Override
            public void getAvailableStacks(KeyCounter out) {
                out.addAll(hidden);
            }

            @Override
            public net.minecraft.network.chat.Component getDescription() {
                return net.minecraft.network.chat.Component.literal("hidden");
            }
        });
        var sub = new TestGrid();
        sub.watch();
        sub.link(main);
        sub.tick();
        hidden.add(DIAMOND, 3);
        sub.tick();
        assertThat(sub.notified).containsEntry(DIAMOND, 3L);
    }

    @Test
    void gridsThatShowEachOtherAreNotCountedTwice() {
        var a = new TestGrid();
        a.addCell();
        a.insert(DIAMOND, 5);
        var b = new TestGrid();
        b.addCell();
        b.insert(DIAMOND, 7);
        a.link(b);
        b.link(a);
        a.watch();
        b.watch();
        for (int i = 0; i < 3; i++) {
            a.tick();
            b.tick();
            assertThat(a.cached()).isEqualTo(Map.of(DIAMOND, 12L));
            assertThat(b.cached()).isEqualTo(Map.of(DIAMOND, 12L));
        }
    }

    /**
     * The usual way to connect a large grid with a subnet: each one shows a part of the other.
     */
    @Test
    void gridsThatShowEachOtherAreFollowed() {
        var main = new TestGrid();
        var cell = main.addCell();
        var sub = new TestGrid();
        sub.addCell();
        sub.link(main).filter(DIAMOND);
        main.link(sub);
        sub.watch();
        main.watch();
        main.tick();
        sub.tick();
        var listings = cell.listCalls;
        for (int i = 1; i <= 5; i++) {
            main.insert(DIAMOND, 2);
            main.insert(STONE, 1);
            sub.tick();
            main.tick();
            assertThat(sub.cached()).isEqualTo(sub.listed()).containsEntry(DIAMOND, 2L * i);
            assertThat(main.cached()).isEqualTo(main.listed()).containsEntry(STONE, (long) i);
            listings += 2; // by listed()
            assertThat(cell.listCalls).isEqualTo(listings);
        }
    }

    /**
     * Random grids, links (also in circles), filters and transfers: the cached listing always equals a full one.
     */
    @Test
    void randomChangesMatchAFullListing() {
        var items = List.<Item>of(Items.DIAMOND, Items.STONE, Items.DIRT, Items.APPLE, Items.STICK);
        for (int seed = 0; seed < 150; seed++) {
            var random = new Random(seed);
            var grids = new ArrayList<TestGrid>();
            var links = new ArrayList<Link>();
            for (int i = 0; i < 4; i++) {
                var grid = new TestGrid();
                grid.addCell();
                if (random.nextInt(3) > 0) {
                    grid.watch();
                }
                grids.add(grid);
            }
            for (int step = 0; step < 150; step++) {
                var grid = grids.get(random.nextInt(4));
                var key = AEItemKey.of(items.get(random.nextInt(items.size())));
                switch (random.nextInt(12)) {
                    case 0 -> {
                        if (links.size() < 5) {
                            var from = random.nextInt(4);
                            // Every other run has no circles
                            var to = seed % 2 == 0 ? random.nextInt(4) : random.nextInt(from + 1);
                            if (from != to) {
                                links.add(grids.get(from).link(grids.get(to)));
                            }
                        }
                    }
                    case 1 -> {
                        if (!links.isEmpty()) {
                            links.get(random.nextInt(links.size())).filter(random.nextBoolean() ? key : null);
                        }
                    }
                    case 2 -> {
                        if (!links.isEmpty() && random.nextInt(4) == 0) {
                            var link = links.remove(random.nextInt(links.size()));
                            link.setDelegate(NullInventory.of());
                            link.owner.node.getGrid().getStorageService().invalidateCache();
                        }
                    }
                    case 3 -> {
                        if (random.nextInt(4) == 0) {
                            grid.addCell();
                        } else if (seed % 5 == 0 && random.nextInt(8) == 0) {
                            // Lists another grid without telling anyone
                            grid.mount(new MEInventoryHandler(grids.get(random.nextInt(4)).node.getGrid()
                                    .getStorageService().getInventory()));
                        }
                    }
                    case 4, 5, 6 -> grid.extract(key, 1 + random.nextInt(20));
                    default -> grid.insert(key, 1 + random.nextInt(20));
                }

                if (random.nextInt(3) == 0) {
                    for (var ticked : grids) {
                        ticked.tick();
                        assertThat(ticked.cached()).as("seed %d step %d", seed, step).isEqualTo(ticked.listed());
                        if (ticked.watched) {
                            var notified = new HashMap<>(ticked.notified);
                            notified.values().removeIf(amount -> amount == 0);
                            assertThat(notified).as("seed %d step %d", seed, step).isEqualTo(ticked.listed());
                        }
                    }
                }
            }
        }
    }

    private class TestGrid {
        final GridNode node = makeNode();
        final List<MEStorage> mounts = new ArrayList<>();
        final Map<AEKey, Long> notified = new HashMap<>();
        boolean watched;

        TestGrid() {
            node.addService(IStorageProvider.class, new IStorageProvider() {
                @Override
                public void mountInventories(IStorageMounts storageMounts) {
                    mounts.forEach(storageMounts::mount);
                }
            });
            node.addService(IStorageWatcherNode.class, new IStorageWatcherNode() {
                @Override
                public void updateWatcher(IStackWatcher newWatcher) {
                    watcher = newWatcher;
                }

                @Override
                public void onStackChange(AEKey what, long amount) {
                    notified.put(what, amount);
                }
            });
            node.markReady();
        }

        private IStackWatcher watcher;

        void watch() {
            watched = true;
            watcher.setWatchAll(true);
        }

        void mount(MEStorage storage) {
            mounts.add(storage);
            node.getGrid().getStorageService().refreshNodeStorageProvider(node);
        }

        CountingCell addCell() {
            var cell = new CountingCell();
            mount(cell);
            return cell;
        }

        Link link(TestGrid other) {
            var link = new Link(this, (NetworkStorage) other.node.getGrid().getStorageService().getInventory());
            mount(link);
            return link;
        }

        void insert(AEKey what, long amount) {
            node.getGrid().getStorageService().getInventory().insert(what, amount, Actionable.MODULATE,
                    IActionSource.empty());
        }

        void extract(AEKey what, long amount) {
            node.getGrid().getStorageService().getInventory().extract(what, amount, Actionable.MODULATE,
                    IActionSource.empty());
        }

        void tick() {
            runTick(node.getGrid());
        }

        Map<AEKey, Long> cached() {
            return toMap(node.getGrid().getStorageService().getCachedInventory());
        }

        Map<AEKey, Long> listed() {
            return toMap(node.getGrid().getStorageService().getInventory().getAvailableStacks());
        }

        private static Map<AEKey, Long> toMap(KeyCounter counter) {
            var result = new HashMap<AEKey, Long>();
            for (var entry : counter) {
                if (entry.getLongValue() != 0) {
                    result.put(entry.getKey(), entry.getLongValue());
                }
            }
            return result;
        }
    }

    private static class CountingCell extends DriveWatcher {
        int listCalls;

        CountingCell() {
            super(Objects.requireNonNull(
                    StorageCells.getCellInventory(new ItemStack(AEItems.ITEM_CELL_64K.get()), null)), () -> {
                    });
        }

        @Override
        public void getAvailableStacks(KeyCounter out) {
            listCalls++;
            super.getAvailableStacks(out);
        }
    }

    /**
     * Behaves like the inventory of a storage bus.
     */
    private static class Link extends MEInventoryHandler implements LinkedNetworkStorage {
        final TestGrid owner;

        Link(TestGrid owner, NetworkStorage network) {
            super(network);
            this.owner = owner;
            setExtractFiltering(true, true);
        }

        void filter(@Nullable AEKey key) {
            var builder = IPartitionList.builder();
            if (key != null) {
                builder.add(key);
            }
            setWhitelist(IncludeExclude.WHITELIST);
            setPartitionList(builder.build());
            NetworkStorage.onLinksChanged();
            owner.node.getGrid().getStorageService().invalidateCache();
        }

        @Override
        protected void setDelegate(MEStorage delegate) {
            super.setDelegate(delegate);
            NetworkStorage.onLinksChanged();
        }

        @Override
        public boolean isChangeTracked() {
            return getDelegate() instanceof NullInventory;
        }

        @Nullable
        @Override
        public NetworkStorage getLinkedNetwork() {
            return getDelegate() instanceof NetworkStorage network ? network : null;
        }

        @Override
        public boolean isLocal() {
            return isChangeTracked();
        }
    }
}
