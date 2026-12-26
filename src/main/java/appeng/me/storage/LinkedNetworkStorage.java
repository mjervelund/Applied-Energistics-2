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

import org.jetbrains.annotations.Nullable;

import appeng.api.stacks.AEKey;

/**
 * A mounted storage that can show the contents of another grid, i.e. a storage bus on an interface. The grid then
 * follows what the other grid holds instead of listing all of it again, see {@link GridContents}. Whenever
 * {@link #getLinkedNetwork}, {@link #isLocal} or {@link #isListed} change their answer,
 * {@link NetworkStorage#onLinksChanged()} has to be called.
 */
public interface LinkedNetworkStorage extends ChangeTrackedStorage {
    /**
     * @return the storage of the other grid, or null if this currently shows something else.
     */
    @Nullable
    NetworkStorage getLinkedNetwork();

    /**
     * @return true if this currently doesn't show the contents of any grid.
     */
    boolean isLocal();

    /**
     * @return true if this lists the given key when the other grid contains it.
     */
    boolean isListed(AEKey what);
}
