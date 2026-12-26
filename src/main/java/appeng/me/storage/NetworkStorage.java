/*
 * This file is part of Applied Energistics 2.
 * Copyright (c) 2013 - 2014, AlgorithmX2, All rights reserved.
 *
 * Applied Energistics 2 is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Applied Energistics 2 is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Applied Energistics 2.  If not, see <http://www.gnu.org/licenses/lgpl>.
 */

package appeng.me.storage;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;

import com.google.common.base.Preconditions;

import org.jetbrains.annotations.Nullable;

import net.minecraft.network.chat.Component;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;

import appeng.api.config.Actionable;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import appeng.api.storage.MEStorage;
import appeng.core.localization.GuiText;
import appeng.me.cells.BasicCellInventory;

/**
 * Manages all available {@link MEStorage} on the network.
 */
public class NetworkStorage implements MEStorage {
    private static final Comparator<Integer> PRIORITY_SORTER = (o1, o2) -> Integer.compare(o2, o1);

    // This flag prevents both concurrent modifications of the mounted storage while
    // they're being iterated, and recursive extract/insert/list operations.
    private boolean mountsInUse;

    private final NavigableMap<Integer, List<MEStorage>> priorityInventory;
    private final List<MEStorage> secondPassInventories = new ArrayList<>();
    private final IntArrayList preferredPositions = new IntArrayList();

    // Queued mount/unmount operations that occurred while an insert/extract was ongoing
    // Is only non-null if something is queued
    @Nullable
    private List<QueuedOperation> queuedOperations;

    // Increased when any mounted storage starts or stops showing another grid, or shows other parts of it
    private static int linksVersion;

    private final LocalContents localContents = new LocalContents(this);

    /**
     * The last full listing of this storage (see {@link #list}), or null if none is usable. Mounts and unmounts drop
     * the listing.
     */
    @Nullable
    private KeyCounter listing;
    /**
     * Where to look for a key. Not null while {@link #listing} is usable.
     */
    @Nullable
    private ExtractionIndex extractionIndex;

    /**
     * What basic drive cells gained or lost through this class since {@link #listing} was taken, so that
     * {@link #collectChanges} doesn't have to list every cell again.
     */
    private final Object2LongOpenHashMap<AEKey> basicDriveCellChanges = new Object2LongOpenHashMap<>();
    /**
     * Mounted storage that is neither a basic drive cell nor in {@link #links}. Null after mounts or unmounts, until it
     * is needed again.
     */
    @Nullable
    private List<MEStorage> otherMounts;
    /**
     * Mounted storage that shows the contents of another grid. These are not part of {@link #listing}.
     */
    private List<LinkedNetworkStorage> links = List.of();
    /**
     * The {@link #linksVersion} that {@link #otherMounts} and {@link #links} are for.
     */
    private int mountsLinksVersion;
    /**
     * The part of {@link #listing} that came from {@link #otherMounts}.
     */
    private KeyCounter otherListing = new KeyCounter();

    public NetworkStorage() {
        this.priorityInventory = new TreeMap<>(PRIORITY_SORTER);
    }

    /**
     * Has to be called when any {@link LinkedNetworkStorage} shows something else than before.
     */
    public static void onLinksChanged() {
        linksVersion++;
    }

    static int getLinksVersion() {
        return linksVersion;
    }

    public LocalContents getLocalContents() {
        return localContents;
    }

    boolean isInUse() {
        return mountsInUse;
    }

    private void onChanged() {
        localContents.onChanged();
    }

    public void mount(int priority, MEStorage inventory) {
        onChanged();
        dropListing();
        otherMounts = null;
        if (!(inventory instanceof DriveWatcher)) {
            onLinksChanged();
        }
        if (mountsInUse) {
            if (queuedOperations == null) {
                queuedOperations = new ArrayList<>();
            }
            queuedOperations.add(new MountOperation(priority, inventory));
        } else {
            this.priorityInventory.computeIfAbsent(priority, k -> new ArrayList<>())
                    .add(inventory);
        }
    }

    public void unmount(MEStorage inventory) {
        onChanged();
        dropListing();
        otherMounts = null;
        if (!(inventory instanceof DriveWatcher)) {
            onLinksChanged();
        }
        if (mountsInUse) {
            if (queuedOperations == null) {
                queuedOperations = new ArrayList<>();
            }
            queuedOperations.add(new UnmountOperation(inventory));
        } else {
            var prioIt = this.priorityInventory.entrySet().iterator();
            while (prioIt.hasNext()) {
                var prioEntry = prioIt.next();

                var inventories = prioEntry.getValue();
                if (inventories.remove(inventory) && inventories.isEmpty()) {
                    prioIt.remove();
                }
            }
        }
    }

    public long insert(AEKey what, long amount, Actionable type, IActionSource src) {
        if (mountsInUse) {
            return 0; // Prevent recursive use
        }

        var remaining = amount;

        mountsInUse = true;
        try {
            // The index has the mounts by ascending priority, this goes through them by descending priority. A mount or
            // unmount during the insertion drops the index, but only changes the inventories afterwards.
            var index = extractionIndex;
            int end = index == null ? 0 : index.size();
            for (var invList : this.priorityInventory.values()) {
                if (remaining <= 0) {
                    break;
                }

                if (index != null) {
                    int start = end - invList.size();
                    remaining = insertUsingIndex(index, start, end, what, remaining, type, src);
                    end = start;
                    continue;
                }

                secondPassInventories.clear();

                // First give every inventory a chance to accept the item if it's preferential storage for the given
                // stack
                var ii = invList.iterator();
                while (ii.hasNext() && remaining > 0) {
                    var inv = ii.next();

                    if (isQueuedForRemoval(inv)) {
                        continue;
                    }

                    if (inv.isPreferredStorageFor(what, src)) {
                        remaining -= insertInto(inv, what, remaining, type, src);
                    } else {
                        secondPassInventories.add(inv);
                    }
                }

                // Then give every remaining inventory a chance
                for (var inv : secondPassInventories) {
                    if (remaining <= 0) {
                        break;
                    }

                    if (isQueuedForRemoval(inv)) {
                        continue;
                    }

                    remaining -= insertInto(inv, what, remaining, type, src);
                }
            }

        } finally {
            mountsInUse = false;
        }

        flushQueuedOperations();

        if (remaining != amount && type == Actionable.MODULATE) {
            onChanged();
        }

        return amount - remaining;
    }

    /**
     * Inserts into the mounted storage of one priority, at the positions {@code start} to {@code end} of the index.
     * Does the same as asking every one of them if it is the preferred storage, but a basic drive cell without the key
     * never is.
     *
     * @return the amount that is left.
     */
    private long insertUsingIndex(ExtractionIndex index, int start, int end, AEKey what, long amount, Actionable type,
            IActionSource src) {
        var remaining = amount;

        // First the preferred storage
        preferredPositions.clear();
        var cursor = index.find(what, start, end);
        while (remaining > 0 && cursor.hasNext()) {
            int position = cursor.nextPosition();
            var inv = index.get(position);
            if (!isQueuedForRemoval(inv) && inv.isPreferredStorageFor(what, src)) {
                preferredPositions.add(position);
                remaining -= insertInto(inv, what, remaining, type, src);
            }
        }

        // Then give every remaining inventory a chance
        int nextPreferred = 0;
        for (int position = start; position < end && remaining > 0; position++) {
            if (nextPreferred < preferredPositions.size() && preferredPositions.getInt(nextPreferred) == position) {
                nextPreferred++;
                continue;
            }

            var inv = index.get(position);
            if (!isQueuedForRemoval(inv)) {
                remaining -= insertInto(inv, what, remaining, type, src);
            }
        }

        return remaining;
    }

    /**
     * Inserts into one mounted storage and records what a basic drive cell gained.
     */
    private long insertInto(MEStorage inv, AEKey what, long amount, Actionable type, IActionSource src) {
        var cell = type == Actionable.MODULATE && listing != null ? getBasicDriveCell(inv) : null;
        if (cell == null) {
            return inv.insert(what, amount, type, src);
        }

        // With a void card, the returned amount includes what the cell destroyed
        var canVoid = cell.canVoidOverflow();
        var before = canVoid ? cell.getStoredAmount(what) : 0;
        var inserted = inv.insert(what, amount, type, src);
        // The listing is gone if the cell changed the mounts
        if (inserted > 0 && listing != null) {
            extractionIndex.onInserted(inv, what);
            basicDriveCellChanges.addTo(what, canVoid ? cell.getStoredAmount(what) - before : inserted);
        }
        return inserted;
    }

    private void flushQueuedOperations() {
        Preconditions.checkState(!this.mountsInUse);
        var queuedOperations = this.queuedOperations;
        if (queuedOperations != null) {
            this.queuedOperations = null;
            for (var op : queuedOperations) {
                if (op instanceof MountOperation mountOp) {
                    mount(mountOp.priority, mountOp.storage);
                } else if (op instanceof UnmountOperation unmountOp) {
                    unmount(unmountOp.storage);
                } else {
                    throw new IllegalStateException("Unknown operation: " + op);
                }
            }
        }
    }

    private boolean isQueuedForRemoval(MEStorage inv) {
        if (queuedOperations != null) {
            for (var queuedOperation : queuedOperations) {
                if (queuedOperation instanceof UnmountOperation unmountOperation && unmountOperation.storage == inv) {
                    return true;
                }
            }
        }
        return false;
    }

    public long extract(AEKey what, long amount, Actionable mode, IActionSource source) {
        if (mountsInUse) {
            return 0; // Prevent recursive use
        }

        var extracted = 0L;

        mountsInUse = true;
        try {
            if (extractionIndex != null) {
                var cursor = extractionIndex.find(what);
                while (cursor.hasNext() && extracted < amount) {
                    extracted += extractFrom(cursor.next(), what, amount - extracted, mode, source);
                }
            } else {
                for (var invList : this.priorityInventory.descendingMap().values()) {
                    var ii = invList.iterator();
                    while (ii.hasNext() && extracted < amount) {
                        extracted += extractFrom(ii.next(), what, amount - extracted, mode, source);
                    }
                }
            }
        } finally {
            mountsInUse = false;
        }

        flushQueuedOperations();

        if (extracted > 0 && mode == Actionable.MODULATE) {
            onChanged();
        }

        return extracted;
    }

    /**
     * Extracts from one mounted storage and records what a basic drive cell lost.
     */
    private long extractFrom(MEStorage inv, AEKey what, long amount, Actionable mode, IActionSource source) {
        if (isQueuedForRemoval(inv)) {
            return 0;
        }

        var extracted = inv.extract(what, amount, mode, source);
        if (extracted > 0 && mode == Actionable.MODULATE && listing != null && getBasicDriveCell(inv) != null) {
            basicDriveCellChanges.addTo(what, -extracted);
        }
        return extracted;
    }

    /**
     * @return true if any mounted storage can change without notifying {@link #localContents}. Doesn't include the
     *         contents of other grids.
     * @see ChangeTrackedStorage
     */
    public boolean hasUntrackedStorage() {
        for (var inventory : getOtherMounts()) {
            if (!(inventory instanceof ChangeTrackedStorage tracked) || !tracked.isChangeTracked()) {
                return true;
            }
        }
        return false;
    }

    private List<MEStorage> getOtherMounts() {
        var otherMounts = this.otherMounts;
        if (otherMounts == null || mountsLinksVersion != linksVersion) {
            otherMounts = new ArrayList<>();
            var links = new ArrayList<LinkedNetworkStorage>();
            for (var inventories : this.priorityInventory.values()) {
                for (var inventory : inventories) {
                    if (inventory instanceof LinkedNetworkStorage link && link.getLinkedNetwork() != null) {
                        links.add(link);
                    } else if (getBasicDriveCell(inventory) == null) {
                        otherMounts.add(inventory);
                    }
                }
            }
            this.otherMounts = otherMounts;
            this.links = links;
            mountsLinksVersion = linksVersion;
        }
        return otherMounts;
    }

    List<LinkedNetworkStorage> getLinks() {
        getOtherMounts();
        return links;
    }

    /**
     * @return false if some mounted storage may list the contents of a grid that is not in {@link #getLinks}.
     */
    boolean showsOnlyKnownGrids() {
        for (var inventory : getOtherMounts()) {
            var local = inventory instanceof LinkedNetworkStorage linked ? linked.isLocal()
                    : inventory instanceof DriveWatcher || inventory instanceof LocalStorage
                            || inventory instanceof ChangeTrackedStorage;
            if (!local) {
                return false;
            }
        }
        return true;
    }

    /**
     * Lists the contents of the grids shown by {@link #getLinks}. Lists nothing if this storage is in use.
     */
    void listLinkedNetworks(KeyCounter out) {
        if (mountsInUse) {
            return;
        }

        mountsInUse = true;
        try {
            for (var link : getLinks()) {
                link.getAvailableStacks(out);
            }
        } finally {
            mountsInUse = false;
        }
        flushQueuedOperations();
    }

    /**
     * Lists the whole storage except for {@link #getLinks} into {@code out}, which must be empty. The caller keeps
     * {@code out} up to date with {@link #collectChanges} and must not change it in any other way until it calls
     * {@link #dropListing}. Lists nothing if this storage is in use.
     */
    public void list(KeyCounter out) {
        dropListing();
        if (mountsInUse) {
            return;
        }

        var otherMounts = getOtherMounts();
        otherListing = new KeyCounter();
        mountsInUse = true;
        try {
            for (var inventory : otherMounts) {
                inventory.getAvailableStacks(otherListing);
            }
            for (var inventories : this.priorityInventory.values()) {
                for (var inventory : inventories) {
                    if (getBasicDriveCell(inventory) != null) {
                        inventory.getAvailableStacks(out);
                    }
                }
            }
        } finally {
            mountsInUse = false;
        }
        out.addAll(otherListing);

        var mounts = new ArrayList<MEStorage>();
        this.priorityInventory.descendingMap().values().forEach(mounts::addAll);
        extractionIndex = new ExtractionIndex(mounts);
        listing = out;
        // Drops the listing again if storage was mounted or unmounted meanwhile
        flushQueuedOperations();
    }

    /**
     * Adds the differences between the current contents and the last {@link #list listing} to {@code changes}. Only
     * mounted storage that isn't a basic drive cell is listed again for this. The caller has to apply the changes to
     * the listing right away.
     *
     * @return false if there is no usable listing, the caller has to {@link #list} again.
     */
    public boolean collectChanges(Object2LongOpenHashMap<AEKey> changes) {
        if (listing == null || mountsInUse) {
            return false;
        }

        var otherMounts = getOtherMounts();
        if (!otherMounts.isEmpty()) {
            var newOtherListing = new KeyCounter();
            mountsInUse = true;
            try {
                for (var inventory : otherMounts) {
                    inventory.getAvailableStacks(newOtherListing);
                }
            } finally {
                mountsInUse = false;
            }

            flushQueuedOperations();
            if (listing == null) {
                return false; // Storage was mounted or unmounted meanwhile
            }

            for (var entry : newOtherListing) {
                changes.addTo(entry.getKey(), entry.getLongValue());
            }
            for (var entry : otherListing) {
                changes.addTo(entry.getKey(), -entry.getLongValue());
            }
            otherListing = newOtherListing;
        }

        for (var entry : Object2LongMaps.fastIterable(basicDriveCellChanges)) {
            changes.addTo(entry.getKey(), entry.getLongValue());
        }
        basicDriveCellChanges.clear();
        changes.values().removeIf(change -> change == 0);
        return true;
    }

    /**
     * Stop trusting the last listing (also call this before changing the listed counter).
     */
    public void dropListing() {
        this.listing = null;
        this.extractionIndex = null;
        this.basicDriveCellChanges.clear();
    }

    /**
     * A basic cell in a drive is only changed through the grid, and lists everything it can extract.
     *
     * @return null if the given storage is anything else.
     */
    @Nullable
    static BasicCellInventory getBasicDriveCell(MEStorage inv) {
        return inv instanceof DriveWatcher watcher && watcher.getCell() instanceof BasicCellInventory cell ? cell
                : null;
    }

    @Override
    public void getAvailableStacks(KeyCounter out) {
        if (mountsInUse) {
            return; // Prevent recursive use
        }

        mountsInUse = true;
        try {
            for (var i : this.priorityInventory.values()) {
                for (var j : i) {
                    j.getAvailableStacks(out);
                }
            }
        } finally {
            mountsInUse = false;
        }
    }

    @Override
    public int getEstimatedStackCount() {
        if (mountsInUse) {
            return 0; // Prevent recursive use
        }

        mountsInUse = true;
        int total = 0;
        try {
            for (var i : this.priorityInventory.values()) {
                for (var j : i) {
                    total += j.getEstimatedStackCount();
                }
            }
        } finally {
            mountsInUse = false;
        }
        return total;
    }

    @Override
    public Component getDescription() {
        return GuiText.MENetworkStorage.text();
    }

    sealed interface QueuedOperation permits MountOperation, UnmountOperation {
    }

    private record MountOperation(int priority, MEStorage storage) implements QueuedOperation {
    }

    private record UnmountOperation(MEStorage storage) implements QueuedOperation {
    }
}
