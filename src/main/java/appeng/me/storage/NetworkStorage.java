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
import java.util.HashSet;
import java.util.List;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;

import com.google.common.base.Preconditions;

import org.jetbrains.annotations.Nullable;

import net.minecraft.network.chat.Component;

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

    // Queued mount/unmount operations that occurred while an insert/extract was ongoing
    // Is only non-null if something is queued
    @Nullable
    private List<QueuedOperation> queuedOperations;

    // Called when the listed contents may have changed
    private final Runnable changeListener;

    /**
     * Upper bound for {@link #insertedSinceListing}; past it the listing is dropped until the next one.
     */
    private static final int MAX_INSERTED_SINCE_LISTING = 1024;

    /**
     * The last full listing of this storage (see {@link #setListing}), or null if none is usable. Basic cells in a
     * drive only change through this class: mounts and unmounts drop the listing, inserts are recorded in
     * {@link #insertedSinceListing}, and extracts can only lower amounts. So a key that is neither in the listing nor
     * inserted since cannot be in any of those cells, and {@link #extract} skips them for it.
     */
    @Nullable
    private KeyCounter listing;
    private final Set<AEKey> insertedSinceListing = new HashSet<>();
    /**
     * Whether every mounted storage was a basic drive cell when {@link #listing} was set (mounts drop the listing).
     */
    private boolean listingCoversAllMounts;

    public NetworkStorage(Runnable changeListener) {
        this.priorityInventory = new TreeMap<>(PRIORITY_SORTER);
        this.changeListener = changeListener;
    }

    public void mount(int priority, MEStorage inventory) {
        changeListener.run();
        dropListing();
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
        changeListener.run();
        dropListing();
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
            for (var invList : this.priorityInventory.values()) {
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
                        remaining -= inv.insert(what, remaining, type, src);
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

                    remaining -= inv.insert(what, remaining, type, src);
                }
            }

        } finally {
            mountsInUse = false;
        }

        if (remaining != amount && type == Actionable.MODULATE && listing != null) {
            insertedSinceListing.add(what);
            if (insertedSinceListing.size() > MAX_INSERTED_SINCE_LISTING) {
                dropListing();
            }
        }

        flushQueuedOperations();

        if (remaining != amount && type == Actionable.MODULATE) {
            changeListener.run();
        }

        return amount - remaining;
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
        var skipBasicDriveCells = isAbsentFromBasicDriveCells(what);
        if (skipBasicDriveCells && listingCoversAllMounts && queuedOperations == null) {
            return 0;
        }

        mountsInUse = true;
        try {
            for (var invList : this.priorityInventory.descendingMap().values()) {
                var ii = invList.iterator();
                while (ii.hasNext() && extracted < amount) {
                    var inv = ii.next();

                    if (isQueuedForRemoval(inv)) {
                        continue;
                    }

                    if (skipBasicDriveCells && isBasicDriveCell(inv)) {
                        continue;
                    }

                    extracted += inv.extract(what, amount - extracted, mode, source);
                }
            }
        } finally {
            mountsInUse = false;
        }

        flushQueuedOperations();

        if (extracted > 0 && mode == Actionable.MODULATE) {
            changeListener.run();
        }

        return extracted;
    }

    /**
     * @return true if any mounted storage can change without notifying {@link #changeListener}.
     * @see ChangeTrackedStorage
     */
    public boolean hasUntrackedStorage() {
        for (var inventories : this.priorityInventory.values()) {
            for (var inventory : inventories) {
                if (!(inventory instanceof ChangeTrackedStorage tracked) || !tracked.isChangeTracked()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Called by the owner right after it listed this storage into {@code listing} with {@link #getAvailableStacks},
     * before anything else can insert. The owner must not change {@code listing} until it calls this again or
     * {@link #dropListing}.
     */
    public void setListing(KeyCounter listing) {
        if (mountsInUse) {
            // getAvailableStacks refused the recursive call, so the listing is incomplete
            dropListing();
            return;
        }
        this.listing = listing;
        this.insertedSinceListing.clear();
        this.listingCoversAllMounts = true;
        for (var inventories : this.priorityInventory.values()) {
            for (var inventory : inventories) {
                if (!isBasicDriveCell(inventory)) {
                    this.listingCoversAllMounts = false;
                    return;
                }
            }
        }
    }

    /**
     * Stop trusting the last listing (also call this before changing the listed counter).
     */
    public void dropListing() {
        this.listing = null;
        this.insertedSinceListing.clear();
    }

    private boolean isAbsentFromBasicDriveCells(AEKey what) {
        var listing = this.listing;
        return listing != null && listing.get(what) <= 0 && !insertedSinceListing.contains(what);
    }

    /**
     * A basic cell in a drive: only changed through the grid, and it lists everything it can extract.
     */
    private static boolean isBasicDriveCell(MEStorage inv) {
        return inv instanceof DriveWatcher watcher && watcher.getCell() instanceof BasicCellInventory;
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
