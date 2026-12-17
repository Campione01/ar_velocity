/*
 * ar_velocity: per-vertex motion vectors (at_velocity).
 * The motion vector math is adapted from the Iris velocity extension of Super Resolution,
 * Copyright (c) 2025-2026. 187J3X1-114514.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package arvelocity;

import org.lwjgl.opengl.GL;

import java.nio.ByteBuffer;
import java.util.Arrays;

import static org.lwjgl.opengl.GL45C.*;

/**
 * One render-thread draw on a borrowed VAO. Only the stream belongs to us.
 *
 * The caller must have identified a float vec3 at_velocity reader and reserved this
 * context's generic attribute 9 for floating-point use. GL exposes no type tag for
 * GL_CURRENT_VERTEX_ATTRIB. Array formats neither specify nor reveal that type.
 * An integer or long array is evidence of another use, so leave it alone altogether.
 * A third party writing integer or double *constants* to the reserved location
 * without a corresponding array would violate the contract and cannot be detected.
 */
public final class CpuBinding {
    private static final int INDEX = VelocitySidecar.ATTRIBUTE;
    private static final int STRIDE = VelocitySidecar.VELOCITY_SIZE;
    private static final Scope DRAW = new OpenGl();

    private CpuBinding() {
    }

    /** AR owns its buffer and has a separate draw lifetime from the CPU upload stream. */
    static Scope arScope() {
        return new OpenGl();
    }

    /** True only for a velocity array. A declined upload requests constant zero where safe. */
    public static boolean attach(int vao, ByteBuffer packed) {
        return DRAW.attach(vao, packed);
    }

    /** No usable batch or history. True if this draw will see constant zero. */
    public static boolean zero(int vao) {
        return DRAW.zero(vao);
    }

    /** Pair every attach or zero with a finally, including a false result. */
    public static void restore() {
        DRAW.restore();
    }

    /** Render thread, before the context goes away. */
    public static void close() {
        DRAW.close();
    }

    // Cleanup must try every independent GL write before reporting the first failure.
    static Throwable remember(Throwable first, Throwable failure) {
        if (first == null) return failure;
        if (first != failure) first.addSuppressed(failure);
        return first;
    }

    static void rethrow(Throwable first) {
        if (first == null) return;
        if (first instanceof Error error) throw error;
        throw (RuntimeException) first;
    }

    // The tests drive this same transaction without a native context.
    static abstract class Scope {
        private int stream, capacity, next;
        private int attributes, bindings;
        private boolean[] used = new boolean[16];
        private final float[] saved = new float[4];

        private int owner;
        private boolean enabled, streaming;
        private int source, size, type, relative;
        private boolean normalized;
        private int slot, buffer, stride, divisor;
        private long offset;

        private boolean begin(int vao) {
            if (owner != 0 || vao == 0) return false;
            try {
                if (!drawing(vao)) return false;
                if (attributes == 0) attributes = limit(GL_MAX_VERTEX_ATTRIBS);
                if (attributes <= INDEX || attribute(INDEX, GL_VERTEX_ATTRIB_ARRAY_INTEGER) != 0
                        || attribute(INDEX, GL_VERTEX_ATTRIB_ARRAY_LONG) != 0) return false;
                enabled = attribute(INDEX, GL_VERTEX_ATTRIB_ARRAY_ENABLED) != 0;
                // Save on every draw. Shader setup or another renderer may change the context
                // constant between readers, even if the VAO and program did not change.
                readCurrent(saved);
                owner = vao;
                return true;
            } catch (RuntimeException | LinkageError unavailable) {
                return false;
            }
        }

        final boolean zero(int vao) {
            return begin(vao) && installZero();
        }

        private boolean installZero() {
            try {
                if (enabled) enable(owner, false);
                setCurrent(0.0f, 0.0f, 0.0f, 1.0f);
                return true;
            } catch (RuntimeException | LinkageError unavailable) {
                restore();
                return false;
            }
        }

        /** Borrow the ring's computed buffer for this draw only. Never upload, resize or delete it. */
        final void external(int vao, int velocity) {
            borrow(vao, velocity);
        }

        /** AP accepts a draw only when its velocity stream actually reached the VAO. */
        final boolean borrow(int vao, int velocity) {
            if (!begin(vao)) return false;
            try {
                if (velocity != 0 && exists(velocity) && snapshot(true)) {
                    installArray(velocity, 0L);
                    return true;
                }
            } catch (RuntimeException | LinkageError unavailable) {
                // Use constant zero after a failed query or a partial installation.
            }
            if (streaming) undoStream();
            installZero();
            return false;
        }

        final boolean attach(int vao, ByteBuffer packed) {
            if (!begin(vao)) return false;
            boolean fresh = stream == 0;
            try {
                if (packed != null && packed.isDirect() && packed.hasRemaining()
                        && packed.remaining() % STRIDE == 0 && snapshot(false) && upload(packed)) {
                    installArray(stream, next - packed.remaining());
                    return true;
                }
            } catch (RuntimeException | LinkageError unavailable) {
                // Fall back exactly like a missing batch, after undoing partial writes.
            }
            if (streaming) undoStream();
            if (fresh) release();
            installZero();
            return false;
        }

        private void installArray(int name, long start) {
            // All queries precede the first VAO write. Roll back even partial setup.
            streaming = true;
            vertexBuffer(owner, slot, name, start, STRIDE);
            if (divisor != 0) setDivisor(owner, slot, 0);
            format(owner, 3, GL_FLOAT, false, 0);
            if (source != slot) assign(owner, slot);
            if (!enabled) enable(owner, true);
        }

        private boolean upload(ByteBuffer packed) {
            if (stream == 0) {
                stream = create();
                if (stream == 0) return false;
            }
            int bytes = packed.remaining();
            if (bytes > capacity) {
                int grown = (int) Math.min(Integer.MAX_VALUE, Math.max(65536L, 2L * capacity));
                int requested = Math.max(grown, bytes);
                capacity = next = 0;
                if (!allocate(stream, requested)) return false;
                capacity = requested;
            }
            // Use successive disjoint slices until wrap. GL orders updates on reuse.
            int start = next <= capacity - bytes ? next : 0;
            subData(stream, start, packed);
            next = start + bytes;
            return true;
        }

        private boolean snapshot(boolean checkSharing) {
            if (bindings == 0) bindings = limit(GL_MAX_VERTEX_ATTRIB_BINDINGS);
            if (bindings <= INDEX) return false;
            source = attribute(INDEX, GL_VERTEX_ATTRIB_BINDING);
            if (source < 0 || source >= bindings) return false;
            slot = INDEX;
            buffer = binding(slot, GL_VERTEX_BINDING_BUFFER);
            // The CPU path skips the scan for an empty, disabled, unmapped slot. AR allows
            // external layouts on its VAO, so even disabled aliases are checked on every draw.
            if (checkSharing || enabled || source != INDEX || buffer != 0) {
                if (!findSlot()) return false;
                if (slot != INDEX) buffer = binding(slot, GL_VERTEX_BINDING_BUFFER);
            }
            if (buffer != 0 && !exists(buffer)) return false; // Deleted names cannot be rebound.
            offset = offset(slot);
            stride = binding(slot, GL_VERTEX_BINDING_STRIDE);
            divisor = binding(slot, GL_VERTEX_BINDING_DIVISOR);
            size = attribute(INDEX, GL_VERTEX_ATTRIB_ARRAY_SIZE);
            type = attribute(INDEX, GL_VERTEX_ATTRIB_ARRAY_TYPE);
            normalized = attribute(INDEX, GL_VERTEX_ATTRIB_ARRAY_NORMALIZED) != 0;
            relative = attribute(INDEX, GL_VERTEX_ATTRIB_RELATIVE_OFFSET);
            return true;
        }

        private boolean findSlot() {
            if (used.length < bindings) used = new boolean[bindings];
            Arrays.fill(used, false);
            for (int i = 0; i < attributes; i++) {
                if (i == INDEX) continue;
                int other = attribute(i, GL_VERTEX_ATTRIB_BINDING);
                if (other < 0 || other >= bindings) return false;
                used[other] = true;
            }
            if (used[slot]) {
                for (slot = 0; slot < bindings && used[slot]; slot++) {
                    // Find an unreferenced binding.
                }
            }
            return slot < bindings;
        }

        private void undoStream() {
            streaming = false;
            Throwable first = null;
            try {
                if (!enabled) enable(owner, false);
            } catch (RuntimeException | Error failure) {
                first = failure;
            }
            try {
                if (source != slot) assign(owner, source);
            } catch (RuntimeException | Error failure) {
                first = remember(first, failure);
            }
            try {
                format(owner, size, type, normalized, relative);
            } catch (RuntimeException | Error failure) {
                first = remember(first, failure);
            }
            try {
                if (divisor != 0) setDivisor(owner, slot, divisor);
            } catch (RuntimeException | Error failure) {
                first = remember(first, failure);
            }
            try {
                vertexBuffer(owner, slot, buffer, offset, stride);
            } catch (RuntimeException | Error failure) {
                first = remember(first, failure);
            }
            // A partial install also calls undoStream before attempting a zero draw.
            // If rollback failed, finish this scope before propagating the failure.
            if (first != null) restoreCurrent(first);
        }

        final void restore() {
            if (owner == 0) return;
            Throwable first = null;
            if (streaming) undoStream();
            else if (enabled) {
                try {
                    enable(owner, true);
                } catch (RuntimeException | Error failure) {
                    first = failure;
                }
            }
            restoreCurrent(first);
        }

        private void restoreCurrent(Throwable first) {
            try {
                setCurrent(saved[0], saved[1], saved[2], saved[3]);
            } catch (RuntimeException | Error failure) {
                first = remember(first, failure);
            } finally {
                owner = 0;
            }
            rethrow(first);
        }

        final void close() {
            restore();
            release();
            attributes = bindings = 0;
        }

        private void release() {
            if (stream != 0) {
                delete(stream);
                stream = capacity = next = 0;
            }
        }

        abstract boolean drawing(int vao);
        abstract int limit(int name);
        abstract int attribute(int index, int name);
        abstract int binding(int slot, int name);
        abstract long offset(int slot);
        abstract boolean exists(int buffer);
        abstract int create();
        abstract boolean allocate(int buffer, int bytes);
        abstract void subData(int buffer, int start, ByteBuffer packed);
        abstract void delete(int buffer);
        abstract void vertexBuffer(int vao, int slot, int buffer, long offset, int stride);
        abstract void setDivisor(int vao, int slot, int divisor);
        abstract void format(int vao, int size, int type, boolean normalized, int relative);
        abstract void assign(int vao, int slot);
        abstract void enable(int vao, boolean enabled);
        abstract void readCurrent(float[] saved);
        abstract void setCurrent(float x, float y, float z, float w);
    }

    private static final class OpenGl extends Scope {
        @Override boolean drawing(int vao) {
            var caps = GL.getCapabilities();
            return (caps.OpenGL45 || (caps.OpenGL44 && caps.GL_ARB_direct_state_access))
                    && glGetInteger(GL_VERTEX_ARRAY_BINDING) == vao;
        }

        @Override int limit(int name) {
            return glGetInteger(name);
        }

        @Override int attribute(int index, int name) {
            return glGetVertexAttribi(index, name);
        }

        @Override int binding(int slot, int name) {
            return glGetIntegeri(name, slot);
        }

        @Override long offset(int slot) {
            return glGetInteger64i(GL_VERTEX_BINDING_OFFSET, slot);
        }

        @Override boolean exists(int buffer) {
            return glIsBuffer(buffer);
        }

        @Override int create() {
            return glCreateBuffers();
        }

        @Override boolean allocate(int buffer, int bytes) {
            glNamedBufferData(buffer, (long) bytes, GL_STREAM_DRAW);
            return glGetNamedBufferParameteri(buffer, GL_BUFFER_SIZE) == bytes;
        }

        @Override void subData(int buffer, int start, ByteBuffer packed) {
            glNamedBufferSubData(buffer, (long) start, packed);
        }

        @Override void delete(int buffer) {
            glDeleteBuffers(buffer);
        }

        @Override void vertexBuffer(int vao, int slot, int buffer, long offset, int stride) {
            glVertexArrayVertexBuffer(vao, slot, buffer, offset, stride);
        }

        @Override void setDivisor(int vao, int slot, int divisor) {
            glVertexArrayBindingDivisor(vao, slot, divisor);
        }

        @Override void format(int vao, int size, int type, boolean normalized, int relative) {
            glVertexArrayAttribFormat(vao, INDEX, size, type, normalized, relative);
        }

        @Override void assign(int vao, int slot) {
            glVertexArrayAttribBinding(vao, INDEX, slot);
        }

        @Override void enable(int vao, boolean enabled) {
            if (enabled) glEnableVertexArrayAttrib(vao, INDEX);
            else glDisableVertexArrayAttrib(vao, INDEX);
        }

        @Override void readCurrent(float[] saved) {
            glGetVertexAttribfv(INDEX, GL_CURRENT_VERTEX_ATTRIB, saved);
        }

        @Override void setCurrent(float x, float y, float z, float w) {
            glVertexAttrib4f(INDEX, x, y, z, w);
        }
    }
}
