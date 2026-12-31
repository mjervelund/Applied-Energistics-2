package appeng.blockentity.storage;

import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;

import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;

import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.util.Util;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueOutput;

import appeng.api.ids.AEComponents;
import appeng.core.definitions.AEItems;

/**
 * Keeps the saved form of the storage cells in a drive, because turning the content of a cell into NBT is slow and most
 * cells do not change between two saves of their chunk.
 * <p>
 * There is no "changed" flag that somebody could forget to set. A saved form is only used again while the cell's item
 * has the same count and holds the very same component objects (compared by identity) it was made from. Every change to
 * a cell, whoever makes it, replaces at least one of these objects. That only holds for component types whose values
 * never change in place, so items with any component that is not in {@link #IMMUTABLE_TYPES} are always packed again.
 */
final class PackedCells {
    private static final Set<DataComponentType<?>> IMMUTABLE_TYPES = Set.of(
            AEComponents.STORAGE_CELL_INV,
            AEComponents.STORAGE_CELL_CONFIG_INV,
            AEComponents.STORAGE_CELL_FUZZY_MODE,
            AEComponents.UPGRADES);

    private static final String MISSING_CONTENT = AEItems.MISSING_CONTENT.id().toString();

    private final PackedCell[] cells;

    PackedCells(int slots) {
        this.cells = new PackedCell[slots];
    }

    /**
     * Does the same as {@code output.store(name, ItemStack.OPTIONAL_CODEC, stack)}.
     */
    void store(ValueOutput output, int slot, String name, ItemStack stack) {
        if (output instanceof TagValueOutput tagOutput) {
            var packed = pack(tagOutput.ops, slot, stack);
            if (packed != null) {
                var tag = new CompoundTag();
                tag.put(name, packed);
                output.store(tag);
                return;
            }
        }

        output.store(name, ItemStack.OPTIONAL_CODEC, stack);
    }

    /**
     * Forget the saved form of the cell in the given slot. This only frees the memory.
     */
    void clear(int slot) {
        cells[slot] = null;
    }

    @VisibleForTesting
    boolean isReusable(DynamicOps<Tag> ops, int slot, ItemStack stack) {
        var cell = cells[slot];
        return cell != null && cell.isFor(ops, stack, stack.getComponentsPatch());
    }

    /**
     * @return A tag that belongs to the caller. Null if the stack has to be stored the usual way.
     */
    @Nullable
    private Tag pack(DynamicOps<Tag> ops, int slot, ItemStack stack) {
        var patch = stack.getComponentsPatch();
        var cell = cells[slot];
        if (cell != null && cell.isFor(ops, stack, patch)) {
            return cell.takeCopy();
        }

        cells[slot] = null;
        if (!IMMUTABLE_TYPES.containsAll(patch.keySet())) {
            return null;
        }
        // Errors are left to the usual way, which reports them
        if (!(ItemStack.OPTIONAL_CODEC.encodeStart(ops, stack) instanceof DataResult.Success<Tag> success)) {
            return null;
        }

        var tag = success.value();
        // Content that could not be saved is replaced by this item. The next save has to try again.
        if (mentionsMissingContent(tag)) {
            return tag;
        }

        var packed = new PackedCell(ops, stack.getItem(), stack.getCount(), componentsOf(patch), tag,
                new AtomicReference<>());
        cells[slot] = packed;
        return packed.takeCopy();
    }

    /**
     * @return The type and value of each component in turn.
     */
    private static Object[] componentsOf(DataComponentPatch patch) {
        var result = new Object[patch.size() * 2];
        int i = 0;
        for (var type : patch.keySet()) {
            result[i++] = type;
            result[i++] = patch.getPatch(type);
        }
        return result;
    }

    private static boolean mentionsMissingContent(Tag tag) {
        return switch (tag) {
            case StringTag(String value) -> value.equals(MISSING_CONTENT);
            case CompoundTag compound -> {
                for (var entry : compound.entrySet()) {
                    if (mentionsMissingContent(entry.getValue())) {
                        yield true;
                    }
                }
                yield false;
            }
            case ListTag list -> {
                for (var entry : list) {
                    if (mentionsMissingContent(entry)) {
                        yield true;
                    }
                }
                yield false;
            }
            default -> false;
        };
    }

    /**
     * @param tag      The saved form. It never leaves this class and nobody changes it, so any thread may read it.
     * @param nextCopy A copy of the tag that was made in the background for the next save.
     */
    private record PackedCell(DynamicOps<Tag> ops, Item item, int count, Object[] components, Tag tag,
            AtomicReference<Tag> nextCopy) {

        /**
         * Whoever gets a saved form may change it, or write it to disk on another thread, so everybody gets their own
         * copy.
         */
        Tag takeCopy() {
            // An empty cell without settings is copied faster than a task is queued
            if (components.length == 0) {
                return tag.copy();
            }

            var copy = nextCopy.getAndSet(null);
            try {
                Util.backgroundExecutor().execute(() -> nextCopy.set(tag.copy()));
            } catch (RejectedExecutionException ignored) {
                // The game is shutting down
            }
            return copy != null ? copy : tag.copy();
        }

        boolean isFor(DynamicOps<Tag> ops, ItemStack stack, DataComponentPatch patch) {
            if (stack.getItem() != item || stack.getCount() != count || patch.size() * 2 != components.length
                    || !ops.equals(this.ops)) {
                return false;
            }

            int i = 0;
            for (var type : patch.keySet()) {
                if (type != components[i++] || patch.getPatch(type) != components[i++]) {
                    return false;
                }
            }
            return true;
        }
    }
}
