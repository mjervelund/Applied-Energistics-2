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
import java.util.List;

import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;

import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;

/**
 * Finds out what changed in a grid's {@link NetworkStorage}, including the other grids it shows.
 * <p/>
 * A listing of the storage goes from grid to grid, and a grid that is already being listed is left out. So it is the
 * sum of the {@link LocalContents} at the end of every path through different grids, with the filters on the way
 * applied. Only the changes of these have to be looked at.
 */
public final class GridContents {
    /**
     * With more paths than this, or storage that may list a grid without us knowing, the other grids are listed.
     */
    private static final int MAX_PATHS = 1024;

    private final NetworkStorage storage;
    private List<Path> paths = List.of();
    private boolean pathsKnown;
    private int linksVersion;
    /**
     * What a listing of the other grids found, if it is not known which paths there are.
     */
    private Object2LongOpenHashMap<AEKey> listedLinks = new Object2LongOpenHashMap<>();

    public GridContents(NetworkStorage storage) {
        this.storage = storage;
    }

    /**
     * @return true if {@link #collectChanges} may find something.
     */
    public boolean mayHaveChanged() {
        if (!pathsKnown || linksVersion != NetworkStorage.getLinksVersion()) {
            return true;
        }
        for (var path : paths) {
            if (path.revision != path.contents.getRevision() || path.contents.mayHaveChanged()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Adds what changed since the last call to {@code changes}.
     */
    public void collectChanges(Object2LongOpenHashMap<AEKey> changes) {
        if (paths.isEmpty() || linksVersion != NetworkStorage.getLinksVersion()) {
            findPaths(changes);
        }

        for (var path : paths) {
            path.contents.refresh();
            path.collectChanges(changes);
        }

        if (!pathsKnown && !storage.isInUse()) {
            var listing = new KeyCounter();
            storage.listLinkedNetworks(listing);
            var newListedLinks = new Object2LongOpenHashMap<AEKey>();
            for (var entry : listing) {
                newListedLinks.put(entry.getKey(), entry.getLongValue());
                changes.addTo(entry.getKey(), entry.getLongValue());
            }
            subtract(listedLinks, changes);
            listedLinks = newListedLinks;
        }

        changes.values().removeIf(change -> change == 0);
    }

    private void findPaths(Object2LongOpenHashMap<AEKey> changes) {
        linksVersion = NetworkStorage.getLinksVersion();

        // Our own contents don't depend on any links
        var ownPath = paths.isEmpty() ? new Path(List.of(), storage.getLocalContents()) : paths.getFirst();
        for (var path : paths) {
            if (path != ownPath) {
                subtract(path.amounts, changes);
            }
        }
        subtract(listedLinks, changes);
        listedLinks.clear();

        paths = new ArrayList<>();
        paths.add(ownPath);
        var visiting = new ArrayList<NetworkStorage>();
        visiting.add(storage);
        pathsKnown = findPaths(storage, visiting, new ArrayList<>());
        if (!pathsKnown) {
            paths = List.of(ownPath);
        }
    }

    private boolean findPaths(NetworkStorage from, List<NetworkStorage> visiting, List<LinkedNetworkStorage> links) {
        for (var link : from.getLinks()) {
            var network = link.getLinkedNetwork();
            if (network == null || visiting.contains(network)) {
                continue;
            }
            if (paths.size() >= MAX_PATHS || !network.showsOnlyKnownGrids()) {
                return false;
            }

            links.add(link);
            paths.add(new Path(List.copyOf(links), network.getLocalContents()));
            visiting.add(network);
            var known = findPaths(network, visiting, links);
            visiting.removeLast();
            links.removeLast();
            if (!known) {
                return false;
            }
        }
        return true;
    }

    private static void subtract(Object2LongOpenHashMap<AEKey> amounts, Object2LongOpenHashMap<AEKey> changes) {
        for (var entry : Object2LongMaps.fastIterable(amounts)) {
            changes.addTo(entry.getKey(), -entry.getLongValue());
        }
    }

    /**
     * What we see of the contents of one grid through a chain of links.
     */
    private static class Path {
        private final List<LinkedNetworkStorage> links;
        private final LocalContents contents;
        private final Object2LongOpenHashMap<AEKey> amounts = new Object2LongOpenHashMap<>();
        private long revision = -1;

        Path(List<LinkedNetworkStorage> links, LocalContents contents) {
            this.links = links;
            this.contents = contents;
        }

        void collectChanges(Object2LongOpenHashMap<AEKey> changes) {
            if (revision == contents.getRevision()) {
                return;
            }

            var changedKeys = contents.getKeysChangedSince(revision);
            if (changedKeys == null) {
                // Compare everything
                changedKeys = new ArrayList<>(contents.getAmounts().keySet());
                changedKeys.addAll(amounts.keySet());
            }
            revision = contents.getRevision();

            for (var what : changedKeys) {
                var newAmount = isListed(what) ? contents.getAmounts().getLong(what) : 0;
                var oldAmount = newAmount == 0 ? amounts.removeLong(what) : amounts.put(what, newAmount);
                if (newAmount != oldAmount) {
                    changes.addTo(what, newAmount - oldAmount);
                }
            }
        }

        private boolean isListed(AEKey what) {
            for (var link : links) {
                if (!link.isListed(what)) {
                    return false;
                }
            }
            return true;
        }
    }
}
