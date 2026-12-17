// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity;

import arvelocity.CpuHistory.Batch;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.particle.Particle;
import org.joml.Matrix4f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.IdentityHashMap;

/** Only the selected level view owns CPU histories. No class or GL handle identifies a particle. */
public final class CpuMotion {
    private static CpuMotion session;
    private static int frame, mask;
    private static boolean continuous, observedItems;
    private static float dx, dy, dz;
    private final Object pipeline;
    private final CpuHistory history = new CpuHistory();
    private final IdentityHashMap<CpuCounts, Batch> building = new IdentityHashMap<>();
    private final ArrayList<CpuCounts> dirty = new ArrayList<>();
    private final IdentityHashMap<MeshData, Batch> built = new IdentityHashMap<>();
    private final IdentityHashMap<Object, Batch> uploaded = new IdentityHashMap<>();
    private ByteBuffer packed;
    private Object part;
    private Object faceOwner;
    private final ItemDraws items = new ItemDraws();
    private Batch drawing;
    private ParticlePort particleDraw;
    private boolean matched;

    private CpuMotion(Object pipeline) {
        this.pipeline = pipeline;
    }

    static void frame(int next, boolean follows, float x, float y, float z) {
        frame = next;
        continuous = follows;
        dx = x;
        dy = y;
        dz = z;
        mask = -1; // Sample lazily, after Iris selects the level pipeline.
        if (session != null) session.discardPending();
    }

    private void clear(IdentityHashMap<?, Batch> table) {
        if (table.isEmpty()) return;
        for (Batch b : table.values()) history.release(b);
        table.clear();
    }

    private void discardPending() {
        for (int i = 0; i < dirty.size(); i++) dirty.get(i).arvelocity$drained();
        dirty.clear();
        part = null;
        faceOwner = null;
        items.reset();
        clear(building);
        clear(built);
        clear(uploaded);
    }

    static void finish() {
        if (session != null) {
            if (mask <= 0) dropSession();
            else session.discardPending();
        }
        mask = 0;
    }

    public static void close() {
        ParticleFrames.dispose();
        dropSession();
    }

    private static void dropSession() {
        CpuMotion old = session;
        session = null;
        mask = 0;
        if (old != null) old.discardPending();
        CpuBinding.close();
    }

    static void select(Object pipeline) {
        if (session == null || session.pipeline != pipeline) {
            if (session != null) {
                session.discardPending();
                CpuBinding.close();
            }
            session = new CpuMotion(pipeline);
        }
    }

    static void unlink() {
        Object retained = ParticleFrames.unlink();
        if (session != null && session.pipeline != retained) dropSession();
    }

    private static boolean active(int channel) {
        int allowed = ArVelocityMixinPlugin.cpuMask;
        if ((mask & allowed & channel) == 0 || !VelocityAttribute.hasReaders()
                || !RenderSystem.isOnRenderThread() || !VelocityContext.mainView()) return false;
        if (mask == -1) {
            ParticleFrames.select();
            mask = CpuReaders.active(allowed);
            if (mask == 0) {
                if (session != null) dropSession();
                return false;
            }
            select(CpuReaders.pipeline());
            session.items.advance();
            session.history.advance(frame, continuous, dx, dy, dz);
        }
        return (mask & channel) != 0;
    }

    // One decision per builder, made after Iris has selected the final format.
    public static boolean trackBuilder(VertexFormat format) {
        if (!VelocityAttribute.hasReaders() || !RenderSystem.isOnRenderThread()
                || format.getVertexSize() != 56 || !active(CpuReaders.ENTITY)) return false;
        var names = format.getElementAttributeNames();
        return names.size() == 9 && "Position".equals(names.get(0)) && "iris_Entity".equals(names.get(6))
                && "mc_midTexCoord".equals(names.get(7)) && "at_tangent".equals(names.get(8));
    }

    public static boolean touch(CpuCounts builder, VertexFormat format, Object mode) {
        if (!active(CpuReaders.ENTITY)) return false;
        Batch b = session.building.get(builder);
        if (b == null) {
            b = session.history.acquire(false, mode, null);
            session.building.put(builder, b);
        }
        b.cursor = builder.arvelocity$count();
        session.dirty.add(builder);
        return true;
    }

    static void boundary() {
        CpuMotion current = session;
        if (current == null || current.dirty.isEmpty()) return;
        current.faceOwner = null;
        current.drain(VelocityContext.mainView() ? VelocityContext.currentOwner() : null, null);
    }

    public static void startFace() {
        if (!active(CpuReaders.ENTITY)) return;
        boundary();
        session.faceOwner = VelocityContext.currentOwner();
    }

    public static void finishFace(Class<?> actual, Class<?> renderer) {
        CpuMotion current = session;
        if (current == null || current.faceOwner == null) return;
        Object owner = current.faceOwner;
        current.faceOwner = null;
        if (VelocityContext.mainView() && owner == VelocityContext.currentOwner()) {
            current.drain(owner, actual == renderer && current.dirty.size() == 1 ? renderer : null);
        }
    }

    // Exactly one face (#0) for each registered renderer class. UV corner
    // order, owner, mode, layer and shader remain part of the normal match.
    static Object singleFace(Class<?> renderer, Object mode, int start, int end) {
        if (renderer == null || mode != VertexFormat.Mode.QUADS || (start & 3) != 0 || end - start != 4) return null;
        return switch (renderer.getName()) {
            case "net.minecraft.client.renderer.entity.FishingHookRenderer",
                 "net.minecraft.client.renderer.entity.ExperienceOrbRenderer",
                 "net.minecraft.client.renderer.entity.DragonFireballRenderer" -> renderer;
            default -> null;
        };
    }

    private void drain(Object owner, Class<?> renderer) {
        for (int i = 0; i < dirty.size(); ++i) {
            CpuCounts builder = dirty.get(i);
            builder.arvelocity$drained();
            Batch b = building.get(builder);
            ItemDraws.Key key = items.current(owner);
            int end = builder.arvelocity$count();
            Object face = part == null && key == null ? singleFace(renderer, b.mode, b.cursor, end) : null;
            b.add(history, owner, part, face != null ? face : key, b.cursor, end,
                    VelocityContext.origin(0), VelocityContext.origin(1), VelocityContext.origin(2),
                    key != null && key.requireOrigin);
        }
        dirty.clear();
    }

    public static Object part(Object next) {
        if (!active(CpuReaders.ENTITY)) return null;
        boundary();
        Object previous = session.part;
        session.part = next;
        return previous;
    }

    public static int item(Object stack, Object display, boolean left, Object model) {
        if (!active(CpuReaders.ENTITY)) return -1;
        if (!observedItems) {
            observedItems = true;
            ArVelocity.LOGGER.info("ar_velocity: verified draw scope cpu-items in ItemRenderer.render (first active call)");
        }
        boundary();
        return session.items.enter(VelocityContext.currentOwner(), stack, display, left, model);
    }

    public static void leaveItem(int depth) {
        if (depth < 0 || session == null) return;
        boundary();
        session.items.leave(depth);
    }

    public static int startParticle(Object consumer) {
        return consumer instanceof CpuCounts builder && active(CpuReaders.PARTICLE)
                ? builder.arvelocity$count() : -1;
    }

    // An unwrapped or substituted counting consumer is already handled at Particle.render.
    public static int startDecorated(Object decorated, Object original) {
        return decorated instanceof CpuCounts ? -1 : startParticle(original);
    }

    public static void particle(Object consumer, Object particle, int start) {
        // An optional Storm interface can also be implemented by non-Particle renderers.
        if (start < 0 || session == null || !(particle instanceof Particle)) return;
        CpuCounts builder = (CpuCounts) consumer;
        int end = builder.arvelocity$count();
        if (start >= end) return;
        Batch b = session.building.get(builder);
        if (b == null) {
            b = session.history.acquire(true, VertexFormat.Mode.QUADS, ((Particle) particle).getRenderType());
            session.building.put(builder, b);
        }
        if (b.particle) {
            ParticlePort port = ParticleFrames.current();
            b.addParticle(session.history, particle, port == null ? 0L : port.id(particle), start, end);
        }
    }

    public static void built(CpuCounts builder, MeshData mesh) {
        CpuMotion current = session;
        if (current == null || !RenderSystem.isOnRenderThread()) return;
        Batch b = current.building.get(builder);
        if (b == null) return;
        if (!b.particle) boundary();
        current.building.remove(builder);
        if (mesh == null || b.size == 0 || !VelocityContext.mainView()) {
            current.history.release(b);
            return;
        }
        MeshData.DrawState state = mesh.drawState();
        VertexFormat format = state.format();
        int count = state.vertexCount();
        int stride = format.getVertexSize();
        ByteBuffer src = mesh.vertexBuffer();
        if ((b.particle && format != DefaultVertexFormat.PARTICLE) || count < b.cursor
                || stride < 12 || count > src.remaining() / stride) {
            current.history.release(b);
            return;
        }
        // The host closes MeshData in upload. Keep only the pooled input needed by the draw.
        b.copy(src.duplicate().order(ByteOrder.nativeOrder()), stride, count);
        current.built.put(mesh, b);
    }

    public static boolean pending() {
        return session != null && RenderSystem.isOnRenderThread() && !session.built.isEmpty();
    }

    static boolean trackedLayer(String name) {
        return !"entity_shadow".equals(name);
    }

    public static void layer(MeshData mesh, Object type, String name) {
        Batch b = session.built.get(mesh);
        if (b == null || b.particle) return;
        if (trackedLayer(name)) b.setLayer(type);
        else session.history.release(session.built.remove(mesh));
    }

    public static void invalidate(Object buffer) {
        if (session != null && RenderSystem.isOnRenderThread())
            session.history.release(session.uploaded.remove(buffer));
    }

    // Only normal exits run this. Invalid buffers also have a normal early return.
    public static void uploaded(VertexBuffer buffer, MeshData mesh) {
        if (session == null || !RenderSystem.isOnRenderThread()) return;
        Batch b = session.built.remove(mesh);
        if (b == null) return;
        if (buffer.isInvalid() || !VelocityContext.mainView()) session.history.release(b);
        else session.uploaded.put(buffer, b);
    }

    // 0 untouched, 1 restore only, 2 CPU, 3 CPU using shared GPU history.
    public static int bind(Object buffer, int vao, Matrix4f modelView, Object shader) {
        CpuMotion current = session;
        Batch b = current == null ? null : current.uploaded.remove(buffer);
        if (!VelocityAttribute.hasReaders() || !CpuReaders.reads(shader)) {
            if (b != null) {
                if (Coverage.ENABLED) Coverage.draw(b.particle, false, false);
                current.history.release(b);
            }
            return 0;
        }
        if (b == null || !VelocityContext.mainView() || current.pipeline != CpuReaders.pipeline()) {
            if (b != null) current.history.release(b);
            CpuBinding.zero(vao);
            return 1;
        }
        int bytes = b.vertices * 12;
        if (current.packed == null || current.packed.capacity() < bytes) {
            current.packed = ByteBuffer.allocateDirect(Math.max(bytes, current.packed == null ? 4096 :
                    current.packed.capacity() * 2)).order(ByteOrder.nativeOrder());
        }
        boolean paired = current.history.prepare(b, modelView, shader, current.packed);
        ParticlePort port = b.particle ? ParticleFrames.current() : null;
        if (port != null && port.cpu(vao, shader, modelView, b, current.packed)) {
            current.drawing = b;
            current.particleDraw = port;
            if (Coverage.ENABLED) current.matched = paired;
            return 3;
        }
        if (!(paired ? CpuBinding.attach(vao, current.packed) : CpuBinding.zero(vao))) {
            current.history.release(b);
            return 1;
        }
        current.drawing = b;
        if (Coverage.ENABLED) current.matched = paired;
        return 2;
    }

    public static void done(int scope, boolean submitted) {
        if (scope == 0) return;
        CpuMotion current = session;
        if (scope == 3) {
            if (current == null || current.particleDraw == null) return;
            current.particleDraw.cpuDone(submitted);
            current.particleDraw = null;
        } else {
            CpuBinding.restore();
            if (scope != 2 || current == null) return;
        }
        Batch b = current.drawing;
        current.drawing = null;
        if (submitted) {
            b.commit();
            if (Coverage.ENABLED && !b.deferredCoverage) Coverage.draw(b.particle, true, current.matched);
        }
        current.history.release(b);
    }
}
