/*
 * ar_velocity: per-vertex motion vectors (at_velocity).
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package arvelocity;

import net.irisshaders.iris.Iris;
import net.irisshaders.iris.pipeline.ShaderRenderingPipeline;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.pipeline.programs.ShaderMap;

import java.lang.ref.WeakReference;
import java.util.ArrayList;

/** Render-thread link results, matched by object identity against the shaders of the current view. */
public final class CpuReaders {
    public static final int ENTITY = 1;
    public static final int PARTICLE = 2;

    private static final class Reader extends WeakReference<Object> {
        final int program;
        Reader(Object shader, int program) {
            super(shader);
            this.program = program;
        }
    }

    private static final ArrayList<Reader> readers = new ArrayList<>();

    private CpuReaders() {
    }

    /** Only called for a successful link with an active at_velocity at location 9. */
    public static void linked(Object shader) {
        linked(shader, 0);
    }

    static void linked(Object shader, int program) {
        if (shader != null && !reads(shader)) readers.add(new Reader(shader, program));
    }

    public static void closed(Object shader) {
        for (int i = readers.size() - 1; i >= 0; --i) {
            WeakReference<Object> reader = readers.get(i);
            if (reader.refersTo(shader) || reader.refersTo(null)) {
                readers.remove(i);
            }
        }
    }

    /** Draw-time check. Program handles can be reused, and a shader subclass may override equals. */
    public static boolean reads(Object shader) {
        if (shader != null) {
            for (int i = readers.size() - 1; i >= 0; --i) {
                if (readers.get(i).refersTo(shader)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Identity for invalidating history on a pack reload or dimension switch. */
    public static Object pipeline() {
        return Current.pipeline();
    }

    /** Sample for a main view or AR ring. A reader in a cached pipeline must not enable capture here. */
    public static int active(int enabledMask) {
        if ((enabledMask & (ENTITY | PARTICLE)) == 0) {
            return 0;
        }
        // A partially built pack can drop its linked shaders without closing them.
        closed(null);
        return readers.isEmpty() ? 0 : Current.active(Current.pipeline(), enabledMask);
    }

    /** Resolve the owner and both particle routes from the same pipeline snapshot. */
    static Object particlePipeline() {
        closed(null);
        if (readers.isEmpty()) return null;
        var selected = Current.pipeline();
        return Current.active(selected, PARTICLE) != 0 ? selected : null;
    }

    /** Is this exact draw shader one of the supplied pipeline's main-view entity shaders? */
    static boolean entityShader(Object pipeline, Object shader) {
        return shader != null && Current.entityShader(pipeline, shader);
    }

    // The supplied GL program must belong to this exact linked ShaderInstance.
    // A zero program argument is used only by the typed CPU draw in VertexBuffer.
    static boolean particleShader(Object pipeline, Object shader, int program) {
        if (shader == null) return false;
        for (int i = readers.size() - 1; i >= 0; i--) {
            Reader r = readers.get(i);
            if (r.refersTo(shader) && (program == 0 || r.program == program))
                return Current.particleShader(pipeline, shader);
        }
        return false;
    }

    // Keep the attribute link and close callbacks independent of the optional Iris pipeline hooks.
    private static final class Current {
        static ShaderRenderingPipeline pipeline() {
            var manager = Iris.getPipelineManager();
            return manager != null && manager.getPipelineNullable() instanceof ShaderRenderingPipeline current ? current : null;
        }

        static int active(ShaderRenderingPipeline current, int enabledMask) {
            ShaderMap map = current == null ? null : current.getShaderMap();
            if (map == null) {
                return 0;
            }
            // ShaderMap is populated in its constructor. Each lookup reads an existing array slot.
            int mask = 0;
            if ((enabledMask & ENTITY) != 0 && entityReads(map, null)) {
                mask |= ENTITY;
            }
            if ((enabledMask & PARTICLE) != 0 && particleReads(map)) {
                mask |= PARTICLE;
            }
            return mask;
        }

        static boolean entityShader(Object pipeline, Object shader) {
            ShaderMap map = pipeline instanceof ShaderRenderingPipeline current ? current.getShaderMap() : null;
            return map != null && entityReads(map, shader);
        }

        // Null asks whether any route reads the attribute. At draw time the caller has already
        // checked the link, so only identity comparisons are needed for the exact shader.
        private static boolean matches(Object candidate, Object shader) {
            return shader == null ? reads(candidate) : candidate == shader;
        }

        // Only main-view ENTITY routes. Hands and shadows share the vertex format.
        private static boolean entityReads(ShaderMap map, Object shader) {
            return matches(map.getShader(ShaderKey.ENTITIES_CUTOUT_DIFFUSE), shader)
                    || matches(map.getShader(ShaderKey.ENTITIES_TRANSLUCENT), shader)
                    || matches(map.getShader(ShaderKey.ENTITIES_SOLID_DIFFUSE), shader)
                    || matches(map.getShader(ShaderKey.ENTITIES_SOLID), shader)
                    || matches(map.getShader(ShaderKey.ENTITIES_CUTOUT), shader)
                    || matches(map.getShader(ShaderKey.ENTITIES_ALPHA), shader)
                    || matches(map.getShader(ShaderKey.ENTITIES_EYES), shader)
                    || matches(map.getShader(ShaderKey.ENTITIES_EYES_TRANS), shader)
                    || matches(map.getShader(ShaderKey.BLOCK_ENTITY), shader)
                    || matches(map.getShader(ShaderKey.BLOCK_ENTITY_DIFFUSE), shader)
                    || matches(map.getShader(ShaderKey.BE_TRANSLUCENT), shader);
        }

        // GameRenderer.getParticleShader and ShaderAccess.getParticleTranslucentShader, respectively.
        static boolean particleShader(Object pipeline, Object shader) {
            ShaderMap map = pipeline instanceof ShaderRenderingPipeline p ? p.getShaderMap() : null;
            return map != null && (map.getShader(ShaderKey.PARTICLES) == shader
                    || map.getShader(ShaderKey.PARTICLES_TRANS) == shader);
        }

        private static boolean particleReads(ShaderMap map) {
            return reads(map.getShader(ShaderKey.PARTICLES))
                    || reads(map.getShader(ShaderKey.PARTICLES_TRANS));
        }
    }
}
