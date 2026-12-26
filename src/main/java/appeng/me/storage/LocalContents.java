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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;

import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;

/**
 * The amounts in everything mounted into one grid, except for the contents of other grids. Remembers which keys changed
 * recently, so that several grids can follow it.
 */
public final class LocalContents {
    /**
     * How many changed keys are remembered. Whoever fell further behind compares all keys.
     */
    private static final int MAX_CHANGE_LOG_KEYS = 4096;

    private final NetworkStorage storage;
    private final Object2LongOpenHashMap<AEKey> amounts = new Object2LongOpenHashMap<>();
    private boolean changed = true;
    private int fullListings;

    /**
     * Counts the changes of {@link #amounts}. The change log has the keys that changed in each revision after
     * {@link #changeLogStart}.
     */
    private long revision;
    private long changeLogStart;
    private final ArrayDeque<Set<AEKey>> changeLog = new ArrayDeque<>();
    private int changeLogKeys;

    LocalContents(NetworkStorage storage) {
        this.storage = storage;
    }

    /**
     * Has to be called when the mounted storage changed, or may have changed.
     */
    public void onChanged() {
        changed = true;
    }

    boolean mayHaveChanged() {
        // Storage that doesn't report its changes has to be listed again every tick
        return changed || storage.hasUntrackedStorage();
    }

    /**
     * Brings the amounts up to date. While the storage is in use, this has to wait until the next time.
     */
    void refresh() {
        if (storage.isInUse() || !mayHaveChanged()) {
            return;
        }

        changed = false;
        var changes = new Object2LongOpenHashMap<AEKey>();
        if (!storage.collectChanges(changes)) {
            fullListings++;
            changes.clear();
            var listing = new KeyCounter();
            storage.list(listing);
            for (var entry : listing) {
                changes.addTo(entry.getKey(), entry.getLongValue());
            }
            for (var entry : Object2LongMaps.fastIterable(amounts)) {
                changes.addTo(entry.getKey(), -entry.getLongValue());
            }
            changes.values().removeIf(change -> change == 0);
        }
        if (changes.isEmpty()) {
            return;
        }

        for (var entry : Object2LongMaps.fastIterable(changes)) {
            addTo(amounts, entry.getKey(), entry.getLongValue());
        }

        revision++;
        changeLog.addLast(changes.keySet());
        changeLogKeys += changes.size();
        while (changeLogKeys > MAX_CHANGE_LOG_KEYS) {
            changeLogKeys -= changeLog.removeFirst().size();
            changeLogStart++;
        }
    }

    static void addTo(Object2LongOpenHashMap<AEKey> amounts, AEKey what, long change) {
        if (amounts.addTo(what, change) + change == 0) {
            amounts.removeLong(what);
        }
    }

    Object2LongMap<AEKey> getAmounts() {
        return amounts;
    }

    long getRevision() {
        return revision;
    }

    /**
     * @return a number that increases whenever all storage was listed again.
     */
    public int getFullListings() {
        return fullListings;
    }

    /**
     * @return the keys whose amounts changed after the given revision, some maybe more than once, or null if that is
     *         not known anymore.
     */
    @Nullable
    Collection<AEKey> getKeysChangedSince(long since) {
        if (since < changeLogStart) {
            return null;
        }

        var result = new ArrayList<AEKey>();
        var logRevision = changeLogStart;
        for (var keys : changeLog) {
            if (++logRevision > since) {
                result.addAll(keys);
            }
        }
        return result;
    }
}
