// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity;

import java.nio.ByteBuffer;
import org.joml.Matrix4fc;

/** No optional types in any signatures used by the normal render path. */
interface ParticlePort extends AutoCloseable {
    default boolean failed() { return false; }
    long id(Object particle);
    void advance(int frame, boolean continuous, Object pipeline);
    default boolean cpu(int vao, Object shader, Matrix4fc view, CpuHistory.Batch b, ByteBuffer fallback) { return false; }
    default void cpuDone(boolean drawn) {}
    @Override void close();
}
