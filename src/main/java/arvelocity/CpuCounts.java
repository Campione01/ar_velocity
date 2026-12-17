// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity;

/** Injected into BufferBuilder, including bulk writers merged by other mixins. */
public interface CpuCounts {
    int arvelocity$count();
    /** Reached only when the builder is armed, immediately before its first count write. */
    void arvelocity$writing();
    /** Only builders accepted into the dirty queue can be armed again. */
    void arvelocity$drained();
}
