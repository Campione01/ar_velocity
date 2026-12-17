// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity;

import com.mojang.blaze3d.vertex.VertexFormat;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Objects;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/** Render-thread history in physical vertex order. Only submitted draws advance an occurrence. */
final class CpuHistory {
    private static final int MAX_BATCH_VERTICES = 131072;
    private Index old = new Index(), now = new Index();
    private int frame;
    private float dx, dy, dz;
    private final Span[] spare = new Span[6];
    private final int[] savedVertices = new int[6];
    private final Batch[] batches = new Batch[2];
    private final int[] savedBatches = new int[2];
    private Search spareSearch;

    void advance(int next, boolean contiguous, float x, float y, float z) {
        if (contiguous && next == frame + 1) reuseLayouts();
        recycle(old);
        if (!contiguous || next != frame + 1) recycle(now);
        Index swap = old;
        old = now;
        now = swap;
        frame = next;
        dx = x;
        dy = y;
        dz = z;
    }

    // A single large draw cannot inflate every small span. Entity and particle pools
    // are separate, as are quad-sized spans, ordinary parts and large meshes.
    private static int spanPool(boolean particle, int vertices) {
        return (particle ? 3 : 0) + (vertices <= 64 ? 0 : vertices <= 4096 ? 1 : 2);
    }

    private void recycle(Index index) {
        Span s = index.head;
        while (s != null) {
            Span next = s.next;
            recycle(s);
            s = next;
        }
        index.clear();
    }

    private void recycle(Span s) {
        if (s.search != null) recycle(s.search);
        int pool = spanPool(s.particle, s.capacity);
        int cost = Math.max(4, s.capacity);
        if (savedVertices[pool] + cost > MAX_BATCH_VERTICES) return;
        s.owner = s.part = s.subdraw = s.layer = s.mode = s.shader = null;
        s.matrix = null;
        s.after = s.tail = s.remaining = s.pending = s.group = s.dirtyNext = null;
        s.search = s.pendingSearch = null;
        s.copies = null;
        s.stagedBy = null;
        s.next = spare[pool];
        spare[pool] = s;
        savedVertices[pool] += cost;
    }

    private void recycle(Search search) {
        if (search.undo.length > MAX_BATCH_VERTICES / 3
                || spareSearch != null && spareSearch.undo.length >= search.undo.length) return;
        Arrays.fill(search.refs, null);
        spareSearch = search;
    }

    Batch acquire(boolean particle, Object mode, Object layer) {
        int pool = particle ? 1 : 0;
        Batch b = batches[pool];
        if (b == null) return new Batch(particle, mode, layer);
        batches[pool] = b.next;
        savedBatches[pool]--;
        b.next = null;
        b.reset(mode, layer);
        return b;
    }

    void release(Batch b) {
        if (b == null || b.released) return;
        b.released = true;
        b.finishClaims(false);
        for (int i = 0; i < b.size; ++i) {
            Span s = b.spans[i];
            if (!b.committed || s.faces == 0) recycle(s);
            b.spans[i] = null;
        }
        int pool = b.particle ? 1 : 0;
        if (savedBatches[pool] >= 8 || b.spans.length > 32768) return;
        b.mode = b.layer = null;
        b.history = null;
        b.next = batches[pool];
        batches[pool] = b;
        savedBatches[pool]++;
    }

    private static int mix(int h) {
        h = (h ^ (h >>> 16)) * 0x7feb352d;
        h = (h ^ (h >>> 15)) * 0x846ca68b;
        return h ^ (h >>> 16);
    }

    static final class Span {
        Object owner, part, subdraw, layer, mode, shader;
        long particleId;
        boolean rejected;

        boolean sharedQuad() {
            return particleId != 0 && faces == 1 && count == 4 && first % 4 == 0;
        }
        boolean particle, requireOwnerMotion, hasOrigin;
        float ox, oy, oz;
        int first, count, width, faces, capacity, key, matched, base;
        // One raw position per corner, no additional projected copy or centroids.
        // The first span owns the draw's matrix snapshot. All spans share that snapshot.
        float[] xyz;
        long[] uv;
        Matrix4f snapshot, matrix;
        Span next, after, group;

        // Only the head of a submitted key uses these cursors. Each draw stages
        // changes to the committed prefix and, on a topology change, the UV queues.
        Span tail, remaining, pending, dirtyNext;
        Search search, pendingSearch;
        Batch stagedBy;
        boolean duplicateParticle;
        int orderBase, totalFaces;
        Copies copies;

        void ensure() {
            int n = faces * width;
            if (capacity >= n && capacity <= Math.max(64, 4 * n)) return;
            capacity = n;
            xyz = new float[3 * n];
            if (!particle) uv = new long[n];
        }

        void identify(Object type, Object program) {
            layer = type;
            shader = program;
            int h = 31 * (particleId == 0 ? System.identityHashCode(owner) : Long.hashCode(particleId)) + System.identityHashCode(part);
            h = 31 * h + System.identityHashCode(subdraw);
            h = 31 * h + System.identityHashCode(mode);
            h = 31 * h + System.identityHashCode(shader);
            key = mix(31 * h + (particle ? System.identityHashCode(layer) : layer.hashCode()));
        }

        boolean sameKey(Span other) {
            return key == other.key && particleId == other.particleId
                    && (particleId != 0 || owner == other.owner) && part == other.part && subdraw == other.subdraw
                    && mode == other.mode && shader == other.shader && particle == other.particle
                    && (particle ? layer == other.layer : Objects.equals(layer, other.layer));
        }

        boolean sameTopology(Span prev) {
            int n = faces * width;
            return count == prev.count && faces == prev.faces && Arrays.equals(uv, 0, n, prev.uv, 0, n);
        }

        int hashUV(int f) {
            int h = 1;
            for (int k = f * width, end = k + width; k < end; ++k) {
                long bits = uv[k];
                h = h * 31 + (int) bits;
                h = h * 31 + (int) (bits >>> 32);
            }
            return mix(h);
        }

        boolean sameUV(int f, Span other, int p) {
            return Arrays.equals(uv, f * width, (f + 1) * width, other.uv, p * width, (p + 1) * width);
        }
    }

    // One slot per owner/part/subdraw/mode/layer/shader, independent of its face count.
    // Appending in commit order makes split draws and delayed layer selection unambiguous.
    private static final class Index {
        Span head;
        Span[] groups = new Span[32];
        int size;
        final IdentityHashMap<Object, Boolean> owners = Coverage.ENABLED ? new IdentityHashMap<>() : null;

        void clear() {
            head = null;
            size = 0;
            if (groups.length > 131072) groups = new Span[32];
            else Arrays.fill(groups, null);
            if (Coverage.ENABLED) owners.clear();
        }

        int slot(Span s) {
            int mask = groups.length - 1;
            int at = s.key & mask;
            while (groups[at] != null && !s.sameKey(groups[at])) at = (at + 1) & mask;
            return at;
        }

        void put(Span s) {
            s.next = head;
            head = s;
            int at = slot(s);
            Span first = groups[at];
            if (first != null) {
                s.orderBase = first.totalFaces;
                first.totalFaces += s.faces;
                first.tail.after = s;
                first.tail = s;
                return;
            }
            if (size * 2 >= groups.length) {
                Span[] saved = groups;
                groups = new Span[saved.length * 2];
                for (Span entry : saved) if (entry != null) groups[slot(entry)] = entry;
                at = slot(s);
            }
            groups[at] = s;
            s.orderBase = 0;
            s.totalFaces = s.faces;
            s.tail = s.remaining = s;
            ++size;
        }
    }

    // Constructed lazily for the unmatched suffix of ONE key, only if its ordered UVs
    // or count changed. The one-based indices form a FIFO for each exact ordered UV.
    // A negative head retains the key of an exhausted queue across hash collisions.
    private static final class Search {
        final Span[] refs;
        final int[] heads, next, undo;
        int used;

        Search(int faces) {
            refs = new Span[faces + 1];
            next = new int[faces + 1];
            heads = new int[Integer.highestOneBit(Math.max(1, faces - 1)) << 2];
            undo = new int[faces];
        }

        int slot(Span s, int f) {
            int mask = heads.length - 1;
            int at = s.hashUV(f) & mask;
            while (heads[at] != 0) {
                int i = Math.abs(heads[at]);
                Span prev = refs[i];
                if (s.sameUV(f, prev, i - prev.base)) break;
                at = (at + 1) & mask;
            }
            return at;
        }

        void build(Span first, int count) {
            used = 0;
            Arrays.fill(heads, 0);
            int start = 1;
            for (Span s = first; s != null; s = s.after) {
                s.base = start;
                Arrays.fill(refs, start, start + s.faces, s);
                start += s.faces;
            }
            for (int i = count; i > 0; --i) {
                Span s = refs[i];
                int at = slot(s, i - s.base);
                next[i] = heads[at];
                heads[at] = i;
            }
        }

        int take(Span s, int f) {
            int at = slot(s, f);
            int i = heads[at];
            if (i <= 0) return 0;
            undo[used++] = i;
            heads[at] = next[i] == 0 ? -i : next[i];
            return i;
        }

        void rollback() {
            while (used > 0) {
                int i = undo[--used];
                Span s = refs[i];
                heads[slot(s, i - s.base)] = i;
            }
        }
    }

    private Search search(Span first) {
        int count = 0;
        for (Span s = first; s != null; s = s.after) count += s.faces;
        Search result = spareSearch;
        if (result != null && result.undo.length >= count && result.undo.length <= Math.max(64, 4 * count))
            spareSearch = null;
        else result = new Search(count);
        result.build(first, count);
        return result;
    }

    // Duplicate membership belongs to the ordered UV layout, not a draw or a
    // position. Reuse it on consecutive frames with identical span boundaries.
    // The negative/positive queue cursor used for matching is never cached here.
    private static final class Copies {
        static final Copies UNIQUE = new Copies(0, 0);
        final int[] member, start, length;
        final Span[] previous, current;
        final int[] previousFace, currentFace;
        final long[] sorted;
        final boolean[] rejected, pendingReject;
        int groups;

        Copies(int faces, int repeated) {
            member = new int[faces];
            start = new int[repeated / 2];
            length = new int[start.length];
            previous = new Span[repeated];
            current = new Span[repeated];
            previousFace = new int[repeated];
            currentFace = new int[repeated];
            sorted = new long[repeated];
            rejected = new boolean[start.length];
            pendingReject = new boolean[start.length];
        }

        static Copies layout(Search table, int count) {
            int repeated = 0;
            for (int head : table.heads) {
                if (head == 0 || table.next[head] == 0) continue;
                for (int i = head; i != 0; i = table.next[i]) repeated++;
            }
            if (repeated == 0) return UNIQUE;
            Copies layout = new Copies(count, repeated);
            int slot = 0;
            for (int head : table.heads) {
                if (head == 0 || table.next[head] == 0) continue;
                int group = layout.groups++;
                layout.start[group] = slot;
                for (int i = head; i != 0; i = table.next[i]) layout.member[i-1] = ++slot;
                layout.length[group] = slot - layout.start[group];
            }
            return layout;
        }

        void link(Span first) {
            Arrays.fill(rejected, false);
            for (Span s = first; s != null; s = s.after) {
                for (int f = 0; f < s.faces; f++) {
                    int slot = member[s.orderBase + f] - 1;
                    if (slot < 0) continue;
                    previous[slot] = s;
                    previousFace[slot] = f;
                }
            }
        }

        boolean stage(Span prev, int p, Span s, int f) {
            int slot = member[prev.orderBase + p] - 1;
            if (slot < 0) return false;
            current[slot] = s;
            currentFace[slot] = f;
            return true;
        }

        void finish(boolean commit) {
            if (commit) for (int g = 0; g < groups; g++) rejected[g] |= pendingReject[g];
            Arrays.fill(pendingReject, false);
            Arrays.fill(current, null);
        }

        // Use face centers in the owner's frame, or camera-compensated positions
        // when this is a stable part with no available dispatcher origin.
        private static float center(Span s, int f, int axis, float camera) {
            float total = 0;
            int at = f * s.width * 3 + axis;
            for (int k = 0; k < s.width; k++) total += s.xyz[at + k * 3];
            float origin = axis == 0 ? s.ox : axis == 1 ? s.oy : s.oz;
            return total / s.width + (s.hasOrigin ? -origin : camera);
        }

        private float before(int i, int axis) {
            return center(previous[i], previousFace[i], axis, 0);
        }

        private float after(int i, int axis, CpuHistory h) {
            float camera = axis == 0 ? h.dx : axis == 1 ? h.dy : h.dz;
            return center(current[i], currentFace[i], axis, camera);
        }

        private float error(int i, int j, CpuHistory h) {
            float x = after(i, 0, h) - before(j, 0);
            float y = after(i, 1, h) - before(j, 1);
            float z = after(i, 2, h) - before(j, 2);
            return x*x + y*y + z*z;
        }

        // A reversal of a resolved spatial order contradicts the key's ordinal
        // assignment. Never reassign the copies by nearest position. Sorting a
        // reusable primitive array bounds this check even for long runs of UVs.
        private boolean contradicts(int lo, int hi, CpuHistory h) {
            final float eps = 1.0f / 1024;
            for (int axis = 0; axis < 3; axis++) {
                int n = 0;
                for (int i = lo; i < hi; i++) {
                    float x = before(i, axis);
                    if (!Float.isFinite(x)) return true;
                    if (current[i] == null) continue;
                    if (current[i].hasOrigin != previous[i].hasOrigin) return true;
                    int bits = Float.floatToIntBits(x);
                    bits ^= (bits >> 31) & Integer.MAX_VALUE;
                    sorted[n++] = ((long) bits << 32) | (i & 0xffffffffL);
                }
                if (n == 0) return false;
                // Split draws do not expose all copies at once. If one has moved
                // closer to a missing sibling's old position, do not borrow it.
                if (axis == 0 && n < hi - lo) {
                    for (int k = 0; k < n; k++) {
                        int i = (int) sorted[k];
                        float own = error(i, i, h);
                        if (own <= eps * eps) continue;
                        for (int j = lo; j < hi; j++)
                            if (current[j] == null && error(i, j, h) + eps * eps < own) return true;
                    }
                }
                Arrays.sort(sorted, 0, n);
                int lower = 0;
                float high = Float.NEGATIVE_INFINITY;
                for (int k = 0; k < n; ++k) {
                    int i = (int) sorted[k];
                    float x = before(i, axis), y = after(i, axis, h);
                    if (!Float.isFinite(y)) return true;
                    while (lower < k && before((int) sorted[lower], axis) < x - eps)
                        high = Math.max(high, after((int) sorted[lower++], axis, h));
                    if (high > y + eps) return true;
                }
            }
            return false;
        }

        boolean emit(CpuHistory h, ByteBuffer dst) {
            boolean wrote = false;
            for (int g = 0; g < groups; g++) {
                int lo = start[g], hi = lo + length[g];
                if (rejected[g] || (pendingReject[g] = contradicts(lo, hi, h))) continue;
                for (int i = lo; i < hi; i++) {
                    Span s = current[i];
                    if (s == null) continue;
                    int f = currentFace[i];
                    int at = 12 * (s.first + f * s.width);
                    if (!h.compatible(s, previous[i], 3 * f * s.width, 3 * previousFace[i] * s.width)) continue;
                    if (write(s, previous[i], 3 * f * s.width, 3 * previousFace[i] * s.width, dst, at)) {
                        wrote = true;
                        if (Coverage.ENABLED) s.matched += s.width;
                    } else {
                        for (int j = 0; j < 3 * s.width; j++) dst.putInt(at + 4*j, 0);
                    }
                }
            }
            return wrote;
        }
    }

    private void reuseLayouts() {
        for (Span incoming : now.groups) {
            if (incoming == null || incoming.particle || incoming.totalFaces < 2) continue;
            Span prior = old.groups[old.slot(incoming)];
            if (prior == null || prior.copies == null || prior.totalFaces != incoming.totalFaces) continue;
            Span a = incoming, b = prior;
            while (a != null && b != null && a.sameTopology(b)) {
                a = a.after;
                b = b.after;
            }
            if (a != null || b != null) continue;
            incoming.copies = prior.copies;
            prior.copies = null;
            if (incoming.copies != Copies.UNIQUE) incoming.copies.link(incoming);
        }
    }

    private void indexCopies(Span g) {
        if (g.copies != null || g.particle || g.totalFaces < 2) return;
        Search table = search(g);
        g.copies = Copies.layout(table, g.totalFaces);
        if (g.copies != Copies.UNIQUE) g.copies.link(g);
        recycle(table);
    }

    private Span reserve(boolean particle, int count) {
        int pool = spanPool(particle, count);
        Span s = spare[pool];
        if (s == null) s = new Span();
        else {
            spare[pool] = s.next;
            savedVertices[pool] -= Math.max(4, s.capacity);
            s.next = null;
        }
        s.particle = particle;
        s.count = count;
        return s;
    }

    static final class Batch {
        final boolean particle;
        Object mode, layer;
        Span[] spans = new Span[8];
        int size, cursor, vertices;
        private int width;
        private boolean released, prepared, committed, conflict;
        boolean deferredCoverage;
        private CpuHistory history;
        private Batch next;
        private Span dirty;

        Batch(boolean particle, Object mode, Object layer) {
            this.particle = particle;
            reset(mode, layer);
        }

        private void reset(Object mode, Object layer) {
            this.mode = mode;
            this.layer = layer;
            width = particle || mode == VertexFormat.Mode.QUADS ? 4 : mode == VertexFormat.Mode.TRIANGLES ? 3 : 0;
            size = cursor = vertices = 0;
            released = prepared = committed = conflict = false;
            if (Coverage.ENABLED) deferredCoverage = false;
        }

        void addParticle(CpuHistory h, Object instance, long id, int start, int end) {
            int before = size;
            add(h, instance, null, start, end);
            if (size > before) spans[before].particleId = id;
        }

        void add(CpuHistory h, Object owner, Object part, int start, int end) {
            add(h, owner, part, null, start, end, Float.NaN, Float.NaN, Float.NaN);
        }

        void add(CpuHistory h, Object owner, Object part, Object subdraw, int start, int end,
                 float ox, float oy, float oz) {
            add(h, owner, part, subdraw, start, end, ox, oy, oz, false);
        }

        void add(CpuHistory h, Object owner, Object part, Object subdraw, int start, int end,
                 float ox, float oy, float oz, boolean requireOwnerMotion) {
            if (end <= start) return;
            if (start < cursor) conflict = true;
            cursor = end;
            if (owner == null) return;
            history = h;
            if (size == spans.length) spans = Arrays.copyOf(spans, size * 2);
            Span s = spans[size++] = h.reserve(particle, end - start);
            s.owner = owner;
            s.particleId = 0;
            s.part = part;
            s.subdraw = subdraw;
            s.requireOwnerMotion = !particle && (requireOwnerMotion || part == null && subdraw == null);
            s.ox = ox;
            s.oy = oy;
            s.oz = oz;
            s.hasOrigin = Float.isFinite(ox) && Float.isFinite(oy) && Float.isFinite(oz);
            s.mode = mode;
            s.width = width;
            // Never cross an owner boundary inside a physical quad or triangle.
            s.first = width == 0 ? start : start + (width - start % width) % width;
            s.faces = width == 0 ? 0 : Math.max(0, (end - s.first) / width);
        }

        // A delayed RenderType.draw can supply the layer after copy.
        void setLayer(Object type) {
            if (layer == type) return;
            if (layer != null) {
                if (particle || !layer.equals(type)) conflict = true;
                return;
            }
            layer = type;
        }

        // Copy straight into the pooled history, before the host closes MeshData.
        // Sprite changes do not invalidate particle corners. Invalid coordinates
        // reserve their occurrence so a later copy cannot steal a different motion.
        void copy(ByteBuffer src, int stride, int count) {
            vertices = count;
            if (count < cursor || stride < (particle ? 12 : 24) || count > src.remaining() / stride) conflict = true;
            if (conflict || width == 0) return;
            for (int i = 0; i < size; ++i) {
                Span s = spans[i];
                if (s.faces == 0) continue;
                s.ensure();
                int pos = src.position() + s.first * stride;
                for (int k = 0, v = 0; k < s.faces * width; ++k, pos += stride, v += 3) {
                    s.xyz[v] = src.getFloat(pos);
                    s.xyz[v+1] = src.getFloat(pos + 4);
                    s.xyz[v+2] = src.getFloat(pos + 8);
                    if (!particle) {
                        long bits = s.uv[k] = src.getLong(pos + 16);
                        if (!Float.isFinite(Float.intBitsToFloat((int) bits))
                                || !Float.isFinite(Float.intBitsToFloat((int) (bits >>> 32))))
                            s.xyz[v] = Float.NaN;
                    }
                }
            }
        }

        void stage(Span s, Span group) {
            if (group == null) return;
            if (group.stagedBy == null) {
                history.indexCopies(group);
                group.stagedBy = this;
                group.dirtyNext = dirty;
                dirty = group;
                group.pending = group.remaining;
                group.pendingSearch = group.search;
                group.duplicateParticle = particle && group.after != null;
            } else if (group.stagedBy != this) return;
            else if (particle) group.duplicateParticle = true;
            s.group = group;
        }

        void finishClaims(boolean submitted) {
            while (dirty != null) {
                Span g = dirty;
                dirty = g.dirtyNext;
                if (submitted) {
                    g.remaining = g.pending;
                    g.search = g.pendingSearch;
                    if (g.search != null) g.search.used = 0;
                } else if (g.search != null) g.search.rollback();
                else if (g.pendingSearch != null) history.recycle(g.pendingSearch);
                if (g.copies != null && g.copies != Copies.UNIQUE) g.copies.finish(submitted);
                g.pendingSearch = null;
                g.pending = g.dirtyNext = null;
                g.stagedBy = null;
            }
        }

        void commit() {
            if (!prepared || committed || released) return;
            committed = true;
            finishClaims(true);
            int covered = 0;
            for (int i = 0; i < size; ++i) {
                Span s = spans[i];
                if (s.faces > 0) history.now.put(s);
                if (Coverage.ENABLED) {
                    covered += s.count;
                    history.now.owners.put(s.owner, Boolean.TRUE);
                    if (deferredCoverage && s.sharedQuad()) continue;
                    Coverage.cpu(particle, s.owner, s.layer, s.shader, s.count, s.matched,
                            !history.old.owners.containsKey(s.owner));
                }
            }
            if (Coverage.ENABLED && covered < vertices) Coverage.hole(particle, vertices - covered);
        }
    }

    private boolean plausible(float x, float y, float z) {
        x += dx;
        y += dy;
        z += dz;
        return x*x + y*y + z*z <= VelocityHistory.MAX_JUMP * VelocityHistory.MAX_JUMP;
    }

    private static boolean agrees(float x, float y, float z) {
        // Subtracting two camera-relative translations cancels camera motion.
        // Allow float roundoff, at most 1/1024 of a block in owner-local space.
        return x*x + y*y + z*z <= 1.0f / (1024 * 1024);
    }

    private static float distance(float[] v, int a, int b) {
        float x = v[a] - v[b], y = v[a+1] - v[b+1], z = v[a+2] - v[b+2];
        return x*x + y*y + z*z;
    }

    private static boolean similar(Span s, Span prev, int a, int b, int i, int j) {
        float current = distance(s.xyz, a+i, a+j), before = distance(prev.xyz, b+i, b+j);
        return Float.isFinite(current) && Float.isFinite(before) && current <= 4 * before && before <= 4 * current;
    }

    private boolean compatible(Span s, Span prev, int a, int b) {
        boolean strict = s.requireOwnerMotion || prev.requireOwnerMotion;
        float ox = s.ox - prev.ox, oy = s.oy - prev.oy, oz = s.oz - prev.oz;
        if (s.hasOrigin && prev.hasOrigin) {
            if (!plausible(ox, oy, oz)) return false;
        } else if (strict) return false;
        float sx = 0, sy = 0, sz = 0;
        float tx = s.xyz[a] - prev.xyz[b], ty = s.xyz[a+1] - prev.xyz[b+1], tz = s.xyz[a+2] - prev.xyz[b+2];
        boolean translated = true;
        int length = s.width * 3;
        for (int k = 0; k < length; k += 3) {
            float x = s.xyz[a+k] - prev.xyz[b+k];
            float y = s.xyz[a+k+1] - prev.xyz[b+k+1];
            float z = s.xyz[a+k+2] - prev.xyz[b+k+2];
            if (strict && !agrees(x - ox, y - oy, z - oz)) return false;
            translated &= x == tx && y == ty && z == tz;
            sx += x;
            sy += y;
            sz += z;
        }
        if (!plausible(sx / s.width, sy / s.width, sz / s.width)) return false;
        if (s.particle) return true;
        // A uniform translation preserves every edge. Rotations and deformations
        // take the same shape test regardless of how this candidate was found.
        if (translated) return true;
        for (int i = 0; i < length; i += 3)
            for (int j = i + 3; j < length; j += 3)
                if (!similar(s, prev, a, b, i, j)) return false;
        return true;
    }

    // The camera correction is only for rejection. Output remains current view
    // position minus previous view position, including both draws' own matrices.
    private static boolean write(Span s, Span prev, int a, int b, ByteBuffer dst, int at) {
        Matrix4f m = s.matrix, n = prev.matrix;
        for (int end = a + 3 * s.width; a < end; a += 3, b += 3, at += 12) {
            float x = s.xyz[a], y = s.xyz[a+1], z = s.xyz[a+2];
            float px = prev.xyz[b], py = prev.xyz[b+1], pz = prev.xyz[b+2];
            float vx = (m.m00()*x + m.m10()*y + m.m20()*z + m.m30())
                    - (n.m00()*px + n.m10()*py + n.m20()*pz + n.m30());
            float vy = (m.m01()*x + m.m11()*y + m.m21()*z + m.m31())
                    - (n.m01()*px + n.m11()*py + n.m21()*pz + n.m31());
            float vz = (m.m02()*x + m.m12()*y + m.m22()*z + m.m32())
                    - (n.m02()*px + n.m12()*py + n.m22()*pz + n.m32());
            if (!Float.isFinite(vx) || !Float.isFinite(vy) || !Float.isFinite(vz)) return false;
            dst.putFloat(at, vx + 1e-30f);
            dst.putFloat(at + 4, vy);
            dst.putFloat(at + 8, vz);
        }
        return true;
    }

    boolean prepare(Batch b, Matrix4fc m, Object shader, ByteBuffer dst) {
        dst.clear().limit(b.vertices * 12);
        b.finishClaims(false);
        b.prepared = true;
        Matrix4f snapshot = null;
        for (int i = 0; i < b.size; ++i) {
            Span s = b.spans[i];
            if (Coverage.ENABLED) s.matched = 0;
            if (b.particle) s.rejected = false;
            s.layer = b.layer;
            s.shader = shader;
            if (b.conflict || s.layer == null || shader == null) s.faces = 0;
            if (s.faces == 0) continue;
            if (snapshot == null) {
                if (s.snapshot == null) s.snapshot = new Matrix4f();
                snapshot = s.snapshot.set(m);
            }
            s.matrix = snapshot;
            s.identify(b.layer, shader);
            if (old.size != 0) b.stage(s, old.groups[old.slot(s)]);
        }

        int cursor = 0;
        boolean anyPaired = false;
        for (int i = 0; i < b.size; ++i) {
            Span s = b.spans[i], g = s.group;
            s.group = null;
            if (g == null) continue; // GPU may own the previous frame.
            // A known CPU mismatch cannot be rescued by a shared ID lookup.
            if (s.particle) s.rejected = true;
            if (g.duplicateParticle) continue;
            Span ordered = g.pending;
            if (ordered != null) {
                if (s.particle || s.sameTopology(ordered)) g.pending = ordered.after;
                else {
                    // The matched prefix has already consumed exactly the right
                    // occurrences. Index only the suffix, once for the whole key.
                    g.pendingSearch = search(ordered);
                    g.pending = ordered = null;
                }
            }
            Search search = g.pendingSearch;
            if (ordered == null && search == null) continue;
            int length = 3 * s.width;
            for (int f = 0; f < s.faces; ++f) {
                Span prev = ordered;
                int p = f;
                if (search != null) {
                    int node = search.take(s, f);
                    if (node == 0) continue;
                    prev = search.refs[node];
                    p = node - prev.base;
                } else if (f >= prev.faces) break;
                // Both direct and searched matches go through the same whole-group decision.
                if (g.copies != null && g.copies != Copies.UNIQUE && g.copies.stage(prev, p, s, f)) continue;
                int a = f * length, b0 = p * length;
                int start = s.first * 3 + a;
                if (!compatible(s, prev, a, b0)
                        || !write(s, prev, a, b0, dst, 4 * start)) continue;
                // Clear holes, invalid primitives and missed matches only.
                while (cursor < start) dst.putInt(4 * cursor++, 0);
                cursor = start + length;
                anyPaired = true;
                if (s.particle) s.rejected = false;
                if (Coverage.ENABLED) s.matched += s.width;
            }
        }
        while (cursor < 3 * b.vertices) dst.putInt(4 * cursor++, 0);
        for (Span g = b.dirty; g != null; g = g.dirtyNext) {
            if (g.copies != null && g.copies != Copies.UNIQUE) anyPaired |= g.copies.emit(this, dst);
        }
        return anyPaired;
    }
}
