// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity;

import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.ArrayDeque;

import static org.lwjgl.opengl.GL45C.*;

/** Optional CPU draw accounting. A shared index is only a candidate until the
 * shader validates the whole quad. No position data crosses back to the CPU. */
final class ParticleCoverage {
    private final ArrayDeque<Sample> pending = new ArrayDeque<>(), pool = new ArrayDeque<>();

    static final class Sample {
        private Object[] owners = new Object[0];
        private Object layer, shader;
        private int count;
        private boolean localPair;
        private int buffer;
        private IntBuffer result;
        private long fence;

        // Retain no Span or Batch: both may be recycled before the fence signals.
        void capture(CpuHistory.Batch batch) {
            count = batch.vertices / 4;
            if (owners.length < count) owners = new Object[Math.max(count, 2 * owners.length)];
            layer = batch.layer;
            localPair = false;
            for (int i = 0; i < batch.size; i++) {
                CpuHistory.Span s = batch.spans[i];
                if (s.sharedQuad()) {
                    owners[s.first / 4] = s.owner;
                    shader = s.shader;
                } else localPair |= s.matched > 0;
            }
            batch.deferredCoverage = true;
        }

        void account(IntBuffer resolved) {
            boolean paired = localPair;
            for (int i = 0; i < count; i++) {
                Object owner = owners[i];
                if (owner == null) continue;
                int index = resolved.get(i);
                paired |= index >= 0;
                // -1 is a new ID, -3 is a rejected candidate, never a first sighting.
                Coverage.cpu(true, owner, layer, shader, 4, index >= 0 ? 4 : 0, index == -1);
                owners[i] = null;
            }
            Coverage.draw(true, true, paired);
            layer = shader = null;
        }

        void copy(int pairs, int words) {
            if (result == null || result.capacity() < words) {
                long bytes = Math.max(4096L, Math.max(4L * words, result == null ? 0 : 8L * result.capacity()));
                if (buffer != 0) glDeleteBuffers(buffer);
                buffer = glCreateBuffers();
                int flags = GL_MAP_READ_BIT | GL_MAP_PERSISTENT_BIT | GL_MAP_COHERENT_BIT;
                glNamedBufferStorage(buffer, bytes, flags);
                result = glMapNamedBufferRange(buffer, 0L, bytes, flags).order(ByteOrder.nativeOrder()).asIntBuffer();
            }
            glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
            glCopyNamedBufferSubData(pairs, buffer, 0L, 0L, words * 4L);
            fence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        }

        void close() {
            if (fence != 0) glDeleteSync(fence);
            if (buffer != 0) glDeleteBuffers(buffer);
        }
    }

    void submit(CpuHistory.Batch batch, int pairs) {
        Sample sample = pool.pollFirst();
        if (sample == null) sample = new Sample();
        sample.copy(pairs, batch.vertices / 4);
        sample.capture(batch);
        pending.addLast(sample);
    }

    void collect() {
        while (!pending.isEmpty()) {
            Sample sample = pending.getFirst();
            int status = glClientWaitSync(sample.fence, 0, 0L);
            if (status != GL_ALREADY_SIGNALED && status != GL_CONDITION_SATISFIED) return;
            pending.removeFirst();
            glDeleteSync(sample.fence);
            sample.fence = 0;
            sample.account(sample.result);
            pool.addLast(sample);
        }
    }

    void close() {
        for (Sample sample : pending) sample.close();
        for (Sample sample : pool) sample.close();
        pending.clear();
        pool.clear();
    }
}
