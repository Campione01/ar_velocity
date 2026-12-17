// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity;

import com.mojang.blaze3d.systems.RenderSystem;

/** The provider can publish between real frames. Keep its subscription alive across
 * frame boundaries, including frames in which no CPU entity builder is opened. */
final class ParticleFrames {
    private static final ParticleLink LINK = new ParticleLink();
    private static Object pipeline, camera;
    private static int frame;
    private static boolean contiguous;
    private static ParticlePort port;

    private ParticleFrames() {}

    static void begin(int next, boolean follows, Object mainCamera) {
        frame = next;
        camera = mainCamera;
        contiguous = follows;
        select();
    }

    // HEAD can precede Iris.preparePipeline on a dimension change. Sample again
    // after selection and at the end of the view for a GPU-only scene.
    static void select() {
        if (camera == null || !ArVelocityMixinPlugin.apReady || !RenderSystem.isOnRenderThread()) return;
        Object selected = VelocityAttribute.hasReaders() ? CpuReaders.particlePipeline() : null;
        if (selected != pipeline) {
            release();
            pipeline = selected;
        }
        ParticlePort next = LINK.update(selected != null);
        if (next != null && next != port) ArVelocity.LOGGER.info("ar_velocity: subscribed to MotionVectors API v1");
        port = next;
        if (port != null) port.advance(frame, contiguous, selected);
    }

    static void finish() {
        select();
        camera = null;
    }

    // Shader close can run between views, when there is no camera. Only release
    // here: a replacement subscription needs the next main-view selection.
    static Object unlink() {
        if (pipeline != null && (!ArVelocityMixinPlugin.apReady || !VelocityAttribute.hasReaders()
                || pipeline != CpuReaders.particlePipeline() || port != null && port.failed())) release();
        return port == null ? null : pipeline;
    }

    private static void release() {
        pipeline = null;
        port = null;
        LINK.close();
    }

    static void dispose() {
        camera = null;
        release();
    }

    static ParticlePort current() { return port; }

    static boolean accepts(Object selected, Object actualCamera, Object shader, int program) {
        return camera != null && camera == actualCamera && pipeline == selected
                && RenderSystem.isOnRenderThread() && VelocityContext.mainView()
                && selected == CpuReaders.pipeline() && CpuReaders.particleShader(selected, shader, program);
    }

    static boolean cpuReader(Object selected, Object shader) {
        return camera != null && pipeline == selected && selected == CpuReaders.pipeline()
                && CpuReaders.particleShader(selected, shader, 0);
    }
}
