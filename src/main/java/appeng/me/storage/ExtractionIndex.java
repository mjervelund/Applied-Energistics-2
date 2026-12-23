package appeng.me.storage;

import java.util.List;
import java.util.Map;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntArrays;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;

import appeng.api.stacks.AEKey;
import appeng.api.storage.MEStorage;

/**
 * Knows which of the basic drive cells mounted in a {@link NetworkStorage} may contain a key, so that an extraction, or
 * the search for the preferred storage of an insertion, doesn't have to ask all of them. Only valid for the mounts it
 * was created for.
 */
final class ExtractionIndex {
    private static final IntArrayList NO_CELLS = new IntArrayList(0);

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
        return find(key, 0, mounts.size());
    }

    /**
     * @return the mounted storage at the positions {@code from} (inclusive) to {@code to} (exclusive) that may contain
     *         the given key, in extraction order. The other storage in that range are basic drive cells without the
     *         key.
     */
    Cursor find(AEKey key, int from, int to) {
        var cells = cellsByKey.get(key);
        return new Cursor(cells == null ? NO_CELLS : cells, from, to);
    }

    MEStorage get(int position) {
        return mounts.get(position);
    }

    int size() {
        return mounts.size();
    }

    private static int firstAtLeast(IntArrayList sorted, int position) {
        int i = IntArrays.binarySearch(sorted.elements(), 0, sorted.size(), position);
        return i < 0 ? -i - 1 : i;
    }

    final class Cursor {
        private final IntArrayList cells;
        private final int end;
        private int nextCell;
        private int nextOther;

        private Cursor(IntArrayList cells, int from, int to) {
            this.cells = cells;
            this.end = to;
            this.nextCell = from == 0 ? 0 : firstAtLeast(cells, from);
            this.nextOther = from == 0 ? 0 : firstAtLeast(others, from);
        }

        boolean hasNext() {
            return nextCell < cells.size() && cells.getInt(nextCell) < end
                    || nextOther < others.size() && others.getInt(nextOther) < end;
        }

        /**
         * @return the position of the next storage, see {@link #get}.
         */
        int nextPosition() {
            boolean takeCell = nextOther >= others.size()
                    || nextCell < cells.size() && cells.getInt(nextCell) < others.getInt(nextOther);
            return takeCell ? cells.getInt(nextCell++) : others.getInt(nextOther++);
        }

        MEStorage next() {
            return get(nextPosition());
        }
    }
}
