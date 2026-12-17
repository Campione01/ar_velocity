/*
 * ar_velocity: per-vertex motion vectors (at_velocity).
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package arvelocity;

import com.github.argon4w.acceleratedrendering.core.buffers.accelerated.builders.AcceleratedBufferBuilder;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.util.Arrays;
import java.util.IdentityHashMap;

/**
 * Optional render-thread counters. CPU vertices are committed reader spans plus their gaps.
 * AR vertices are compute inputs at the end of dispatch, before culling, never screen pixels.
 * No readback from mapped buffers. A delta's stable ring entry survives a buffer remap.
 */
public final class Coverage {
    public static final boolean ENABLED = Boolean.getBoolean("arvelocity.coverage");
    private static final Coverage DATA = ENABLED ? new Coverage() : null;
    private static final long INTERVAL = 10_000_000_000L;

    private final Route cpu = new Route(), particles = new Route(), ar = new Route();
    private final IdentityHashMap<Object, Boolean> owners = new IdentityHashMap<>();
    private final IdentityHashMap<Source, Stage> builders = new IdentityHashMap<>();
    private final IdentityHashMap<Object, LongOpenHashSet> withdrawn = new IdentityHashMap<>();
    private final IdentityHashMap<Object, Boolean> uploads = new IdentityHashMap<>();
    private long since = System.nanoTime(), frames, entries, unique, noExit;
    private long renders, transforms, staged, server, withdrawnVertices, withdrawnEntries;

    private Coverage() {
    }

    public static boolean arEnabled() {
        return ENABLED && ArVelocityMixinPlugin.coverageReady;
    }

    public static void owner(Object owner) {
        if (ENABLED && owner != null) {
            ++DATA.entries;
            DATA.owners.putIfAbsent(owner, Boolean.FALSE);
        }
    }

    public static void cpu(boolean particle, Object owner, Object layer, Object shader, int count, int matched, boolean fresh) {
        if (!ENABLED || count <= 0) return;
        Route route = particle ? DATA.particles : DATA.cpu;
        route.add(owner, null, layer, shader, 0, count, matched);
        if (fresh) route.fresh += count - matched;
    }

    public static void hole(boolean particle, int count) {
        if (!ENABLED || count <= 0) return;
        Route route = particle ? DATA.particles : DATA.cpu;
        route.vertices += count;
        route.gaps += count;
    }

    public static void draw(boolean particle, boolean reader, boolean anyPaired) {
        if (ENABLED) (particle ? DATA.particles : DATA.cpu).draw(reader, anyPaired);
    }

    // Implemented by the separately guarded instrumentation mixin only.
    public interface Source {
    }

    public static void enter(Source source, Object renderer, long stride) {
        if (!VelocityContext.mainView()) return;
        ++DATA.renders;
        Stage s = DATA.builders.computeIfAbsent(source, Stage::new);
        s.snapshot(source);
        s.owner = VelocityContext.currentOwner();
        Object inner = VelocityContext.currentRenderer();
        s.renderer = type(inner == null ? renderer : inner);
        s.stride = stride;
    }

    public static void leave(Source source) {
        Stage s = DATA.builders.get(source);
        if (s == null) return;
        s.snapshot(source);
        s.owner = VelocityContext.currentOwner();
        s.renderer = type(VelocityContext.currentRenderer());
    }

    public static void transform(Source source, Object ring, long entry, long stride) {
        if (!VelocityContext.mainView()) return;
        ++DATA.transforms;
        Stage s = DATA.builders.computeIfAbsent(source, Stage::new);
        s.snapshot(source);
        s.owner = VelocityContext.currentOwner();
        Object renderer = VelocityContext.currentRenderer();
        if (renderer != null) s.renderer = type(renderer);
        s.stride = stride;
        s.ring = ring;
        s.entry = entry;
    }

    public static void end(Source source) {
        Stage s = DATA.builders.get(source);
        if (s != null) {
            s.snapshot(source);
            s.entry = -1L;
        }
    }

    public static void withdraw(Object ring, long entry) {
        if (DATA.withdrawn.computeIfAbsent(ring, ignored -> new LongOpenHashSet()).add(entry)) {
            ++DATA.withdrawnEntries;
        }
    }

    public static void transformProgram(Object builder, Object override, boolean velocity) {
        Stage s = DATA.builders.get(builder);
        if (s != null) {
            s.program = override;
            s.velocity = velocity;
        }
    }

    public static void uploadProgram(Object override, boolean velocity) {
        DATA.uploads.put(override, velocity);
    }

    /**
     * AR dispatches sparse and dense server meshes first, then direct vertices. This is the
     * return of the latter collection dispatch. Each builder contributes both ranges once.
     */
    public static void dispatched(Iterable<?> builders) {
        boolean main = VelocityContext.mainView();
        for (Object builder : builders) {
            if (!(builder instanceof Source source)) continue;
            Stage s = DATA.builders.remove(source);
            if (!main) continue;
            AcceleratedBufferBuilder input = (AcceleratedBufferBuilder) source;
            int direct = input.getVertexCount(), mesh = input.getMeshVertexCount();
            if (direct + mesh == 0) continue;
            DATA.server += mesh;
            if (s == null) {
                DATA.ar.vertices += direct + mesh;
                DATA.ar.gaps += direct + mesh;
                DATA.ar.draw(false, false);
            } else {
                s.snapshot(source);
                s.commit(direct + mesh);
            }
        }
        DATA.uploads.clear();
    }

    // One record per nonempty interval between transform, polygon or renderer boundaries.
    // Parallel arrays grow geometrically. No per-vertex objects and no native memory access.
    private static final class Stage {
        Object ring, program, owner;
        Class<?> renderer;
        long stride, entry = -1L;
        boolean velocity;
        int direct, mesh, size, tracked;
        int[] counts = new int[8], meshes = new int[8];
        long[] entries = new long[8];
        Object[] owners = new Object[8];
        Class<?>[] renderers = new Class<?>[8];
        final Object layer;

        Stage(Source source) {
            AcceleratedBufferBuilder input = (AcceleratedBufferBuilder) source;
            direct = input.getVertexCount();
            mesh = input.getMeshVertexCount();
            layer = input.getRenderType();
        }

        void snapshot(Source source) {
            AcceleratedBufferBuilder input = (AcceleratedBufferBuilder) source;
            int d = input.getVertexCount(), m = input.getMeshVertexCount();
            int count = (d - direct) + (m - mesh);
            if (count <= 0) return;
            if (size == counts.length) {
                int capacity = size * 2;
                counts = Arrays.copyOf(counts, capacity);
                meshes = Arrays.copyOf(meshes, capacity);
                entries = Arrays.copyOf(entries, capacity);
                owners = Arrays.copyOf(owners, capacity);
                renderers = Arrays.copyOf(renderers, capacity);
            }
            counts[size] = count;
            meshes[size] = m - mesh;
            entries[size] = entry;
            owners[size] = owner;
            renderers[size++] = renderer;
            direct = d;
            mesh = m;
            tracked += count;
            DATA.staged += count;
        }

        void commit(int total) {
            LongOpenHashSet cancelled = DATA.withdrawn.get(ring);
            // Sparse meshes use the transform program. Dense uploads share their override
            // across builders. A rejected upload override cannot establish mesh coverage.
            boolean upload = DATA.uploads.get(program) != Boolean.FALSE;
            long before = DATA.ar.paired;
            for (int i = 0; i < size; ++i) {
                int matched = 0;
                if (entries[i] >= 0L) {
                    if (cancelled != null && cancelled.contains(entries[i])) DATA.withdrawnVertices += counts[i];
                    else if (velocity) matched = counts[i] - (upload ? 0 : meshes[i]);
                }
                DATA.ar.add(owners[i], renderers[i], layer, program, stride, counts[i], matched);
            }
            DATA.ar.vertices += total - tracked;
            DATA.ar.gaps += total - tracked;
            DATA.ar.draw(velocity, before != DATA.ar.paired);
        }
    }

    private static Class<?> type(Object value) {
        return value == null ? null : value.getClass();
    }

    // A bounded breakdown by class and object identity without invoking modded hashCode,
    // equals or toString. Collisions can omit a detail bucket, never a route total.
    private static final class Bucket {
        Class<?> owner, renderer, layer, shader;
        int layerId, shaderId;
        long stride, vertices, paired;

        String label() {
            return name(owner) + "/" + name(renderer) + "/" + name(layer) + "#" + Integer.toHexString(layerId)
                    + "/" + name(shader) + "#" + Integer.toHexString(shaderId) + (stride == 0 ? "" : "/" + stride + "B")
                    + "=" + paired + "/" + vertices;
        }

        static String name(Class<?> type) {
            if (type == null) return "-";
            String name = type.getName();
            return name.substring(name.lastIndexOf('.') + 1);
        }
    }

    private static final class Route {
        long vertices, paired, fresh, gaps, noOwner, draws, readers, withPair;
        final Bucket[] buckets = new Bucket[128];

        void add(Object owner, Class<?> renderer, Object layer, Object shader, long stride, int count, int matched) {
            vertices += count;
            paired += matched;
            if (owner == null) noOwner += count;
            else DATA.owners.replace(owner, Boolean.TRUE);
            Class<?> cls = type(owner);
            int lid = System.identityHashCode(layer), sid = System.identityHashCode(shader);
            int hash = System.identityHashCode(cls) ^ System.identityHashCode(renderer) ^ lid ^ sid;
            for (int probe = 0; probe < 4; ++probe) {
                int index = (hash + probe) & (buckets.length - 1);
                Bucket b = buckets[index];
                if (b == null) {
                    buckets[index] = b = new Bucket();
                    b.owner = cls;
                    b.renderer = renderer;
                    b.layer = type(layer);
                    b.layerId = lid;
                    b.shader = type(shader);
                    b.shaderId = sid;
                    b.stride = stride;
                }
                if (b.owner == cls && b.renderer == renderer && b.layerId == lid && b.shaderId == sid && b.stride == stride) {
                    b.vertices += count;
                    b.paired += matched;
                    return;
                }
            }
        }

        void draw(boolean reader, boolean anyPaired) {
            ++draws;
            if (reader) ++readers;
            if (reader && anyPaired) ++withPair;
        }

        String report(boolean compute) {
            Bucket top = null;
            for (Bucket b : buckets) {
                if (b != null && (top == null || b.vertices > top.vertices)) top = b;
            }
            String line = "v=" + paired + "/" + vertices + (compute ? " builders=" : " draws=")
                    + withPair + "/" + readers + "/" + draws + (compute ? "" : " first=" + fresh)
                    + " miss=" + (vertices - paired - gaps - noOwner - fresh) + " noOwner=" + noOwner
                    + " gaps=" + gaps + (top == null ? "" : " top=" + top.label());
            vertices = paired = fresh = gaps = noOwner = draws = readers = withPair = 0L;
            Arrays.fill(buckets, null);
            return line;
        }
    }

    public static void flush() {
        if (ENABLED) DATA.finish();
    }

    private void finish() {
        ++frames;
        unique += owners.size();
        for (Boolean seen : owners.values()) if (!seen) ++noExit;
        owners.clear();
        builders.clear();
        withdrawn.clear();
        uploads.clear();
        long now = System.nanoTime();
        if (now - since < INTERVAL) return;
        String accelerated = arEnabled() ? ar.report(true) + " render=" + renders + " transform=" + transforms
                + " staged=" + staged + " server=" + server + " withdrawn=" + withdrawnEntries + "/" + withdrawnVertices : "off";
        ArVelocity.LOGGER.info("ar_velocity: coverage frames={} owners={} unique={} noExit={} cpu[{}] particles[{}] ar[{}]",
                frames, entries, unique, noExit, cpu.report(false), particles.report(false), accelerated);
        frames = entries = unique = noExit = 0;
        renders = transforms = staged = server = withdrawnEntries = withdrawnVertices = 0;
        since = now;
    }
}
