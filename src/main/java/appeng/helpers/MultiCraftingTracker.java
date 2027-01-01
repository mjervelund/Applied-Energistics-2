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

package appeng.helpers;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

import com.google.common.collect.ImmutableSet;

import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.ICraftingLink;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingRequester;
import appeng.api.networking.crafting.ICraftingService;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEKey;
import appeng.api.storage.StorageHelper;
import appeng.crafting.CraftingLink;
import appeng.me.service.CraftingService;

public class MultiCraftingTracker {

    private final int size;
    private final ICraftingRequester owner;

    private Future<ICraftingPlan>[] jobs = null;
    private ICraftingLink[] links = null;

    public MultiCraftingTracker(ICraftingRequester o, int size) {
        this.owner = o;
        this.size = size;
    }

    public void readFromNBT(ValueInput input) {
        for (int x = 0; x < this.size; x++) {
            var data = input.child("links-" + x).orElse(null);
            if (data == null || data.keySet().isEmpty()) {
                continue;
            }

            var link = StorageHelper.loadCraftingLink(data, this.owner);

            // The data of a machine that is already running can be read again. The crafting CPU delivers to the link it
            // got when the job was submitted, so that one has to stay.
            var current = this.getLink(x);
            if (current != null) {
                if (current.getCraftingID().equals(link.getCraftingID())) {
                    continue;
                }
                current.cancel();
            }

            this.setLink(x, link);
            if (this.getLink(x) == link) {
                this.addToGrid(link);
            }
        }
    }

    /**
     * The grid asks for our links when the node joins it. A link that is loaded later has to be announced, or nobody
     * will ever tell us that it's done.
     */
    private void addToGrid(ICraftingLink link) {
        var node = this.owner.getActionableNode();
        if (node != null && link instanceof CraftingLink craftingLink
                && node.getGrid().getCraftingService() instanceof CraftingService craftingService) {
            craftingService.addLink(craftingLink);
        }
    }

    public void writeToNBT(ValueOutput output) {
        for (int x = 0; x < this.size; x++) {
            var link = this.getLink(x);

            if (link != null) {
                link.writeToNBT(output.child("links-" + x));
            }
        }
    }

    public boolean handleCrafting(int x, AEKey what, long amount,
            Level level, ICraftingService cg, IActionSource mySrc) {
        var craftingJob = this.getJob(x);
        if (this.getLink(x) != null) {
            return false;
        }

        // We're already running a crafting job
        if (craftingJob != null) {
            try {
                ICraftingPlan job = null;
                if (craftingJob.isDone()) {
                    job = craftingJob.get();
                }

                // Check if job is complete
                if (job != null) {
                    var result = cg.submitJob(job, this.owner, null, false, mySrc);

                    this.setJob(x, null);

                    if (result.successful()) {
                        this.setLink(x, result.link());

                        return true;
                    }
                }
            } catch (InterruptedException e) {
                // :P
            } catch (ExecutionException e) {
                // :P
            }
        } else if (this.getLink(x) == null) {
            this.setJob(x,
                    cg.beginCraftingCalculation(level, () -> mySrc, what, amount, CalculationStrategy.CRAFT_LESS));
        }
        return false;
    }

    public ImmutableSet<ICraftingLink> getRequestedJobs() {
        if (this.links == null) {
            return ImmutableSet.of();
        }

        return ImmutableSet.copyOf(new NonNullArrayIterator<>(this.links));
    }

    public void jobStateChange(ICraftingLink link) {
        if (this.links != null) {
            for (int x = 0; x < this.links.length; x++) {
                if (this.links[x] == link) {
                    this.setLink(x, null);
                    return;
                }
            }
        }
    }

    /**
     * @return -1 if the link is unknown.
     */
    int getSlot(ICraftingLink link) {
        if (this.links != null) {
            for (int x = 0; x < this.links.length; x++) {
                if (this.links[x] == link) {
                    return x;
                }
            }
        }

        return -1;
    }

    void cancel() {
        if (this.links != null) {
            for (ICraftingLink l : this.links) {
                if (l != null) {
                    l.cancel();
                }
            }

            this.links = null;
        }

        if (this.jobs != null) {
            for (Future<ICraftingPlan> l : this.jobs) {
                if (l != null) {
                    l.cancel(true);
                }
            }

            this.jobs = null;
        }
    }

    boolean isBusy(int slot) {
        return this.getLink(slot) != null || this.getJob(slot) != null;
    }

    private ICraftingLink getLink(int slot) {
        if (this.links == null) {
            return null;
        }

        var link = this.links[slot];
        // Only one requester is told about the end of a job. If a copy of this machine was placed that is not us.
        if (link != null && (link.isCanceled() || link.isDone())) {
            this.setLink(slot, null);
            return null;
        }

        return link;
    }

    private void setLink(int slot, ICraftingLink l) {
        if (this.links == null) {
            this.links = new ICraftingLink[this.size];
        }

        this.links[slot] = l;

        boolean hasStuff = false;
        for (int x = 0; x < this.links.length; x++) {
            final ICraftingLink g = this.links[x];

            if (g == null || g.isCanceled() || g.isDone()) {
                this.links[x] = null;
            } else {
                hasStuff = true;
            }
        }

        if (!hasStuff) {
            this.links = null;
        }
    }

    private Future<ICraftingPlan> getJob(int slot) {
        if (this.jobs == null) {
            return null;
        }

        return this.jobs[slot];
    }

    private void setJob(int slot, Future<ICraftingPlan> l) {
        if (this.jobs == null) {
            this.jobs = new Future[this.size];
        }

        this.jobs[slot] = l;

        boolean hasStuff = false;

        for (Future<ICraftingPlan> job : this.jobs) {
            if (job != null) {
                hasStuff = true;
                break;
            }
        }

        if (!hasStuff) {
            this.jobs = null;
        }
    }
}
