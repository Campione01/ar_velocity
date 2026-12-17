// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.Arrays;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;

/** A physical allocation is not history. Only successful submissions enter the
 * lookup. Keys are scoped to the current world/view and to the actual layer.
 * The renderer stamp is for lifecycle invalidation, never part of the key. */
final class ParticleLedger {
    private final IdentityHashMap<Object, Long2IntOpenHashMap> layers = new IdentityHashMap<>();
    private final ArrayDeque<Long2IntOpenHashMap> spare = new ArrayDeque<>();
    private Object[] sources = new Object[0];
    private int size;

    void clear() {
        for (Long2IntOpenHashMap map : layers.values()) {
            map.clear();
            spare.addLast(map);
        }
        layers.clear();
        Arrays.fill(sources, 0, size, null);
        size = 0;
    }

    // Capacity can grow before dispatch, but no index is consumed on failure.
    int prepare(int count) {
        int end = Math.addExact(size, count);
        if (end > sources.length) sources = Arrays.copyOf(sources, Math.max(end, 2 * sources.length));
        return size;
    }

    void confirm(int count, Object stamp) {
        Arrays.fill(sources, size, size + count, stamp);
        size += count;
    }

    // A CPU draw has a single submit point. Only its still-private tail can be returned.
    boolean cancel(int base, int count) {
        if (base + count != size) return false;
        Arrays.fill(sources, base, size, null);
        size = base;
        return true;
    }

    void invalidate(Object stamp) {
        for (int i = 0; i < size; i++) if (sources[i] == stamp) sources[i] = null;
    }

    int find(Object layer, long id) {
        if (id == 0) return -1;
        var map = layers.get(layer);
        int at = map == null ? -1 : map.get(id);
        return at < 0 || sources[at] == null ? -1 : at;
    }

    void commit(Object layer, long id, int at) {
        if (id == 0 || sources[at] == null) return;
        var map = layers.get(layer);
        if (map == null) {
            map = spare.pollFirst();
            if (map == null) map = new Long2IntOpenHashMap();
            map.defaultReturnValue(-1);
            layers.put(layer, map);
        }
        int old = map.get(id);
        // A second successful draw of the same particle in this frame is not a
        // second frame. Keep the first valid main-view representative.
        if (old < 0 || sources[old] == null) map.put(id, at);
    }
}
