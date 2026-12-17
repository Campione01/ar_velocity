// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import org.joml.Matrix4fc;

/** GPU storage and dispatch, isolated from the optional provider and from the CPU index. */
interface ParticleBackend {
    final class InitFailure extends IllegalStateException {
        private static final long serialVersionUID = 1L;
        final String stage;

        InitFailure(String stage, Throwable cause) {
            super(stage, cause);
            this.stage = stage;
        }
    }

    void advance();
    default void origin(double x, double y, double z) {}
    default void rewind(int base) {}
    default void coverage(CpuHistory.Batch b) {}
    int compute(int vbo, int count, Matrix4fc view, IntBuffer indices, int base, int slot,
                ByteBuffer cpuPositions, ByteBuffer cpuVelocity);
    void close();
}
