package appeng.me.storage;

import java.util.List;
import java.util.Map;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntArrays;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;

import appeng.api.stacks.AEKey;
import appeng.api.storage.MEStorage;

/**
 * Knows which of the basic drive cells mounted in a {@link NetworkStorage} may contain a key, so that an extraction
 * doesn't have to ask all of them. Only valid for the mounts it was created for.
 */
final class ExtractionIndex {
    /**
     * All mounted storage in the order it is extracted from. The other fields refer to positions in this list.
     */
    private final List<MEStorage> mounts;
    /**
     * Mounted storage that isn't a basic drive cell, and has to be asked for every key.
     */
    private final IntArrayList others = new IntArrayList();
    private final Reference2IntOpenHashMap<MEStorage> cellPositions = new Reference2IntOpenHashMap<>();
    /**
     * Sorted positions of the cells that contained the key at any time since this index was created.
     */
    private final Map<AEKey, IntArrayList> cellsByKey = new Object2ObjectOpenHashMap<>();

    ExtractionIndex(List<MEStorage> mountsInExtractionOrder) {
        this.mounts = mountsInExtractionOrder;
        for (int i = 0; i < mounts.size(); i++) {
            var cell = NetworkStorage.getBasicDriveCell(mounts.get(i));
            if (cell == null) {
                others.add(i);
            } else {
                cellPositions.put(mounts.get(i), i);
                for (var key : cell.getStoredKeys()) {
                    cellsByKey.computeIfAbsent(key, k -> new IntArrayList(1)).add(i);
                }
            }
        }
    }

    /**
     * Has to be called when a key was inserted into a basic drive cell.
     */
    void onInserted(MEStorage driveCell, AEKey key) {
        int position = cellPositions.getInt(driveCell);
        var positions = cellsByKey.computeIfAbsent(key, k -> new IntArrayList(1));
        int i = IntArrays.binarySearch(positions.elements(), 0, positions.size(), position);
        if (i < 0) {
            positions.add(-i - 1, position);
        }
    }

    /**
     * @return the mounted storage that may contain the given key, in extraction order.
     */
    Cursor find(AEKey key) {
        var cells = cellsByKey.get(key);
        return new Cursor(cells == null ? IntList.of() : cells);
    }

    final class Cursor {
        private final IntList cells;
        private int nextCell;
        private int nextOther;

        private Cursor(IntList cells) {
            this.cells = cells;
        }

        boolean hasNext() {
            return nextCell < cells.size() || nextOther < others.size();
        }

        MEStorage next() {
            boolean takeCell = nextOther >= others.size()
                    || nextCell < cells.size() && cells.getInt(nextCell) < others.getInt(nextOther);
            return mounts.get(takeCell ? cells.getInt(nextCell++) : others.getInt(nextOther++));
        }
    }
}
