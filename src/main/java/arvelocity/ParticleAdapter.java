// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity;

import com.mojang.blaze3d.systems.RenderSystem;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import pack.asynccompat.api.MotionVectors;
import pack.asynccompat.api.MotionVectors.*;

import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.IdentityHashMap;

/** The only class linking to AP. Loaded by ParticleLink after API negotiation checks.
 * A source publication, a completed TF and a successful slice are separate events. */
public class ParticleAdapter implements ParticlePort, Listener, Binding {
    private static final Object CPU = new Object();
    private final ParticleBackend gpu;
    private final CpuBinding.Scope binding;
    private final IdentityHashMap<Object, Source> sources = new IdentityHashMap<>();
    private ParticleLedger old = new ParticleLedger(), now = new ParticleLedger();
    private Subscription token;
    private Object pipeline;
    private int frame, nextSlot;
    private boolean started, closed, ordinaryFailed, stormFailed, cpuFailed;
    private boolean sawOrdinary, sawStorm, initFailed;
    private IntBuffer indices;
    private ByteBuffer positions;
    private Draw pending;
    private Calculation calculation;
    private Range range;
    private CpuHistory.Batch cpuBatch;
    private int cpuBase;

    public static ParticlePort connect() {
        ParticleAdapter adapter = new ParticleAdapter(new ParticleCompute(), CpuBinding.arScope());
        adapter.subscribe();
        return adapter;
    }

    ParticleAdapter(ParticleBackend gpu, CpuBinding.Scope binding) {
        this.gpu = gpu;
        this.binding = binding;
    }

    final void subscribe() {
        token = MotionVectors.subscribe(1, this);
    }

    private static final class Source {
        final boolean storm;
        long generation;
        WeakReference<Slot> slot;
        WeakReference<Output> output;
        final ArrayList<Calculation> work = new ArrayList<>();

        Source(boolean storm) { this.storm = storm; }

        void publish(Slot value) {
            generation = value.generation();
            slot = new WeakReference<>(value);
            output = null;
            work.clear();
        }

        boolean owns(Slot value) {
            return slot != null && slot.refersTo(value) && generation == value.generation();
        }
    }

    private static final class Calculation {
        final Matrix4f matrix;
        final long generation;
        final int base, velocity;
        final BitSet submitted = new BitSet();

        Calculation(Matrix4fc view, long generation, int base, int velocity) {
            this.matrix = new Matrix4f(view);
            this.generation = generation;
            this.base = base;
            this.velocity = velocity;
        }
    }

    @Override public void advance(int next, boolean contiguous, Object selected) {
        if (closed || initFailed || started && frame == next && pipeline == selected) return;
        boolean same = pipeline == selected;
        if (started && !same) sources.clear();
        old.clear();
        if (!started || !same || !contiguous || next != frame + 1) now.clear();
        ParticleLedger temp = old;
        old = now;
        now = temp;
        gpu.advance();
        frame = next;
        pipeline = selected;
        started = true;
        nextSlot = 1; // Slot zero is only for immediate CPU batches.
        for (Source source : sources.values()) source.work.clear();
    }

    @Override public boolean failed() { return initFailed; }

    private boolean disabled(boolean storm) { return initFailed || (storm ? stormFailed : ordinaryFailed); }

    private boolean failedInit(Throwable problem) {
        if (!(problem instanceof ParticleBackend.InitFailure failure)) return false;
        if (!initFailed) {
            initFailed = true;
            // The provider owns the callback stack. ParticleLink releases the token at selection.
            warning("ap-gpu", "particle_motion.comp#" + failure.stage, failure.getCause());
        }
        return true;
    }

    private void discard(Object renderer, boolean invalidate) {
        Source s = sources.get(renderer);
        if (s == null) return;
        s.output = null;
        s.slot = null;
        s.work.clear();
        if (invalidate) {
            old.invalidate(s);
            now.invalidate(s);
            sources.remove(renderer);
        }
    }

    private void fail(boolean storm, String hook, Throwable reason) {
        if (disabled(storm)) return;
        if (storm) stormFailed = true; else ordinaryFailed = true;
        var it = sources.values().iterator();
        while (it.hasNext()) {
            Source s = it.next();
            if (s.storm != storm) continue;
            old.invalidate(s);
            now.invalidate(s);
            it.remove();
        }
        warning(storm ? "ap-storm" : "ap-ordinary", hook, reason);
    }

    void warning(String branch, String hook, Throwable reason) {
        ArVelocity.LOGGER.warn("[ar_velocity] hook unavailable: {} -> {} ({})",
                branch, hook, reason.getClass().getSimpleName());
    }

    @Override public long id(Object particle) {
        if (closed || initFailed || cpuFailed) return 0;
        try {
            return MotionVectors.id(particle);
        } catch (RuntimeException | LinkageError e) {
            cpuFailed = true;
            warning("ap-cpu", "MotionVectors#id", e);
            return 0;
        }
    }

    @Override public void published(Slot value) {
        if (closed || value == null || disabled(value.storm())) return;
        try {
            Object key = value.renderer();
            Source source = sources.get(key);
            if (source != null && source.storm != value.storm()) {
                discard(key, true);
                source = null;
            }
            if (source == null) {
                source = new Source(value.storm());
                sources.put(key, source);
            }
            source.publish(value);
        } catch (RuntimeException | LinkageError e) {
            fail(value.storm(), "MotionVectors#published", e);
        }
    }

    @Override public void completed(Output out) {
        if (closed || out == null) return;
        Slot slot = out.source();
        Source source = sources.get(slot.renderer());
        if (source == null || !source.owns(slot) || disabled(source.storm)) return;
        try {
            if (source.output != null && source.output.refersTo(out)) return;
            source.output = new WeakReference<>(out);
            source.work.clear();
        } catch (RuntimeException | LinkageError e) {
            fail(source.storm, "MotionVectors#completed", e);
        }
    }

    @Override public void changed(Change change) {
        if (closed || initFailed) return;
        Object renderer = change.renderer();
        Event event = change.event();
        Slot kept = change.slot();
        try {
            if (event == Event.RESIZE || event == Event.FROZEN) {
                Source prior = sources.get(renderer);
                if (kept == null || kept.renderer() != renderer) discard(renderer, false);
                else if (event == Event.RESIZE || prior == null || !prior.owns(kept)) published(kept);
            } else if (event == Event.EMPTY) {
                // Forget the TF target, not the last successful private positions.
                // The next real frame may draw the very same particle on the CPU.
                discard(renderer, false);
            } else if (event == Event.RESET || event == Event.CLOSE || event == Event.MAPPING_FAILURE) {
                discard(renderer, true);
            }
        } catch (RuntimeException | LinkageError e) {
            Source s = sources.get(renderer);
            if (s != null) fail(s.storm, "MotionVectors#changed", e);
        }
    }

    Matrix4fc view(Draw d) {
        View captured = d.output().view();
        if (d.program() <= 0 || !ParticleFrames.accepts(pipeline, captured.camera(), d.shader(), d.program())) return null;
        if (!Double.isFinite(captured.x()) || !Double.isFinite(captured.y()) || !Double.isFinite(captured.z())
                || !Float.isFinite(d.output().partialTick())) return null;
        return RenderSystem.getModelViewMatrix();
    }

    boolean cpuReader(Object shader) { return ParticleFrames.cpuReader(pipeline, shader); }

    private static int capacity(int bytes, int previous) {
        return Math.max(bytes, previous == 0 ? 4096 : previous * 2);
    }

    private IntBuffer pairs(int count) {
        if (indices == null || indices.capacity() < count)
            indices = ByteBuffer.allocateDirect(capacity(Math.multiplyExact(count, 4),
                    indices == null ? 0 : indices.capacity() * 4)).order(ByteOrder.nativeOrder()).asIntBuffer();
        return indices.clear().limit(count);
    }

    private Calculation prepare(Source source, Output output, Matrix4fc view) {
        for (int i = 0; i < source.work.size(); i++) {
            var entry = source.work.get(i);
            if (entry.generation == output.generation() && entry.matrix.equals(view)) return entry;
        }
        int count = output.totalCount();
        IntBuffer map = pairs(count);
        // The shortened Slot is NOT the TF layout. Range includes UNKNOWN
        // placeholders between preserved ticks and appends after resize.
        int cursor = 0;
        for (Range r : output.ranges()) {
            Layer layer = r.source();
            if (r.targetOffset() != cursor || r.count() > count - cursor)
                throw new IllegalArgumentException("TF range");
            for (int i = 0; i < r.count(); ++i)
                map.put(cursor + i, old.find(layer.layer(), layer.idAt(i)));
            cursor += r.count();
        }
        if (cursor != count) throw new IllegalArgumentException("TF total");
        int base = now.prepare(count);
        View captured = output.view();
        gpu.origin(captured.x(), captured.y(), captured.z());
        int velocity = gpu.compute(output.vbo(), count, view, map, base, nextSlot, null, null);
        now.confirm(count, source);
        ++nextSlot;
        Calculation result = new Calculation(view, output.generation(), base, velocity);
        source.work.add(result);
        return result;
    }

    private static Range slice(Draw d) {
        int first = d.baseCount(), n = d.count();
        if (first < 0 || n <= 0 || first > d.output().totalCount() - n
                || d.baseVertex() != 4L * first || d.indexCount() != 6L * n) return null;
        for (Range r : d.output().ranges()) {
            int local = first - r.targetOffset();
            if (r.source().layer() == d.layer() && local >= 0 && local <= r.count() - n) return r;
        }
        return null;
    }

    @Override public Binding beforeDraw(Draw draw) {
        if (closed || initFailed || !started || !draw.color() || pending != null) return null;
        Output output = draw.output();
        Source source = sources.get(output.source().renderer());
        if (source == null || disabled(source.storm) || source.output == null || !source.output.refersTo(output)
                || !source.owns(output.source())) return null;
        try {
            Matrix4fc m = view(draw);
            if (m == null || !m.isFinite()) return null;
            Range drawnRange = slice(draw);
            if (drawnRange == null || output.vbo() == 0 || draw.vao() == 0 || draw.vao() != output.vao())
                throw new IllegalArgumentException("draw layout");
            Calculation work = prepare(source, output, m);
            // The host draw already applies its baseVertex.
            if (!binding.borrow(draw.vao(), work.velocity)) {
                binding.restore();
                return null;
            }
            pending = draw;
            range = drawnRange;
            calculation = work;
            return this;
        } catch (RuntimeException | LinkageError e) {
            try { binding.restore(); }
            catch (RuntimeException | LinkageError rollback) { e.addSuppressed(rollback); }
            if (!failedInit(e)) fail(source.storm, "MotionVectors#beforeDraw", e);
            return null;
        }
    }

    @Override public void drawn(Draw d) {
        if (closed || d != pending) return;
        try {
            boolean storm = d.output().source().storm();
            if (storm ? !sawStorm : !sawOrdinary) {
                if (storm) sawStorm = true; else sawOrdinary = true;
                ArVelocity.LOGGER.info("ar_velocity: first accepted AP {} color draw ({} particles)", storm ? "Storm" : "ordinary", d.count());
            }
            int end = d.baseCount() + d.count();
            for (int i = calculation.submitted.nextClearBit(d.baseCount()); i < end;
                 i = calculation.submitted.nextClearBit(i + 1)) {
                long id = range.source().idAt(i - range.targetOffset());
                if (id != 0) now.commit(d.layer(), id, calculation.base + i);
                calculation.submitted.set(i);
            }
        } catch (RuntimeException | LinkageError e) {
            fail(d.output().source().storm(), "MotionVectors#drawn", e);
        }
    }

    @Override public void restore() {
        boolean storm = pending != null && pending.output().source().storm();
        pending = null;
        calculation = null;
        range = null;
        try {
            binding.restore();
        } catch (RuntimeException | LinkageError e) {
            fail(storm, "MotionVectors$Binding#restore", e);
        }
    }

    @Override public boolean cpu(int vao, Object shader, Matrix4fc view, CpuHistory.Batch b, ByteBuffer fallback) {
        if (closed || initFailed || !started || cpuFailed || !b.particle || b.vertices % 4 != 0) return false;
        try {
            if (!cpuReader(shader)) return false;
            int count = b.vertices / 4;
            IntBuffer map = pairs(count);
            for (int i = 0; i < count; ++i) map.put(i, -2);
            int bytes = b.vertices * 12;
            if (positions == null || positions.capacity() < bytes)
                positions = ByteBuffer.allocateDirect(capacity(bytes, positions == null ? 0 : positions.capacity()))
                        .order(ByteOrder.nativeOrder());
            positions.clear().limit(bytes);
            boolean participating = false;
            for (int i = 0; i < b.size; ++i) {
                CpuHistory.Span s = b.spans[i];
                if (!s.sharedQuad()) continue;
                participating = true;
                map.put(s.first / 4, s.rejected ? -3 : old.find(b.layer, s.particleId));
                for (int k = 0; k < 12; k++) positions.putFloat(s.first * 12 + k * 4, s.xyz[k]);
            }
            if (!participating) return false;
            cpuBase = now.prepare(count);
            int velocity = gpu.compute(0, count, view, map, cpuBase, 0, positions, fallback);
            now.confirm(count, CPU);
            try {
                if (!binding.borrow(vao, velocity)) {
                    binding.restore();
                    return false;
                }
                cpuBatch = b;
                return true;
            } finally {
                if (cpuBatch == null && now.cancel(cpuBase, count)) gpu.rewind(cpuBase);
            }
        } catch (RuntimeException | LinkageError e) {
            try { binding.restore(); }
            catch (RuntimeException | LinkageError rollback) { e.addSuppressed(rollback); }
            if (!failedInit(e)) {
                cpuFailed = true;
                warning("ap-cpu", "shared particle history", e);
            }
            return false;
        }
    }

    @Override public void cpuDone(boolean drawn) {
        CpuHistory.Batch b = cpuBatch;
        cpuBatch = null;
        try {
            if (!drawn && b != null && now.cancel(cpuBase, b.vertices / 4)) gpu.rewind(cpuBase);
            binding.restore();
            if (!closed && drawn && b != null) {
                for (int i = 0; i < b.size; i++) {
                    CpuHistory.Span s = b.spans[i];
                    if (s.sharedQuad()) now.commit(b.layer, s.particleId, cpuBase + s.first / 4);
                }
                if (Coverage.ENABLED) gpu.coverage(b);
            }
        } catch (RuntimeException | LinkageError e) {
            cpuFailed = true;
            warning("ap-cpu", "shared particle submit", e);
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try {
            if (token != null) token.close();
        } finally {
            token = null;
            sources.clear();
            old.clear();
            now.clear();
            pipeline = null;
            indices = null;
            positions = null;
            try {
                binding.close();
            } finally {
                gpu.close();
            }
        }
    }
}
