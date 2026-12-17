// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity;

import com.github.argon4w.acceleratedrendering.core.buffers.accelerated.draw.pools.IDrawContextPool.IDrawContext;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;

/** One per AR ring. Capture and compute belong to a pipeline, but a VAO bind can span many shaders. */
public class ArDraw {
    private boolean sampled;
    private Object owner;
    private int vao;
    private int buffer;
    private final CpuBinding.Scope binding;
    private int depth;

    public ArDraw() {
        this(CpuBinding.arScope());
    }

    ArDraw(CpuBinding.Scope binding) {
        this.binding = binding;
    }

    /** Builders in one cycle must agree about the extra entry behind each transform. */
    public final boolean capture() {
        if (!sampled) {
            sampled = true;
            if ((active() & CpuReaders.ENTITY) != 0) owner = pipeline();
        }
        return owner != null;
    }

    /** Recheck before the first compute dispatch, while both writers can still use AR's own programs. */
    public final boolean canWrite() {
        return owner != null && (active() & CpuReaders.ENTITY) != 0 && owner == pipeline();
    }

    /** Called at bindDrawBuffers. The layer's shader is still unknown here. */
    public final void prepare(int vao, int buffer) {
        this.vao = vao;
        this.buffer = buffer;
    }

    public final void reset() {
        sampled = false;
        owner = null;
        prepare(0, 0);
    }

    /** The shader is the instance AR just applied. Bracket only the original draw invocation. */
    public static ArDraw enter(Object buffers, Object shader) {
        ArDraw scope = VelocityAttribute.hasReaders() && buffers instanceof VelocityRing ring
                ? ring.arvelocity$draw(shader) : null;
        if (scope != null) scope.begin(shader);
        return scope;
    }

    public static void leave(ArDraw scope) {
        if (scope != null) scope.end();
    }

    public final void begin(Object shader) {
        // A reentrant callback on this ring must not release the outer draw's snapshot.
        if (depth == 0 && vao != 0 && CpuReaders.reads(shader)) {
            int velocity = buffer != 0 && owner != null && owner == pipeline() && entityShader(owner, shader)
                    ? buffer : 0;
            binding.external(vao, velocity);
        }
        ++depth;
    }

    public final void end() {
        if (depth > 0 && --depth == 0) binding.restore();
    }

    public final void draw(IDrawContext context, VertexFormat.Mode mode, Object shader) {
        begin(shader);
        try {
            context.drawElements(mode);
        } finally {
            end();
        }
    }

    // Host-dependent operations kept separate so the draw lifetime can be checked without a GL context.
    int active() {
        if (!ArVelocityMixinPlugin.drawReady || !VelocityAttribute.hasReaders() || !RenderSystem.isOnRenderThread()
                || !VelocityPrograms.available() || !VelocityContext.mainView()) return 0;
        return CpuReaders.active(CpuReaders.ENTITY);
    }

    Object pipeline() {
        return CpuReaders.pipeline();
    }

    boolean entityShader(Object pipeline, Object shader) {
        return VelocityContext.mainView() && CpuReaders.entityShader(pipeline, shader);
    }

}
