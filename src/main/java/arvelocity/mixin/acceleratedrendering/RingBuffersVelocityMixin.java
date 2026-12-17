/*
 * ar_velocity: per-vertex motion vectors (at_velocity) for the compute path of Accelerated Rendering.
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

package arvelocity.mixin.acceleratedrendering;

import arvelocity.ArDraw;
import arvelocity.Coverage;
import arvelocity.CpuReaders;
import arvelocity.VelocityAttribute;
import arvelocity.VelocityDeltas;
import arvelocity.VelocityPrograms;
import arvelocity.VelocityRing;
import arvelocity.VelocitySidecar;
import arvelocity.VelocityWriter;
import com.github.argon4w.acceleratedrendering.core.backends.VertexArray;
import com.github.argon4w.acceleratedrendering.core.backends.buffers.MappedBuffer;
import com.github.argon4w.acceleratedrendering.core.backends.buffers.MutableBuffer;
import com.github.argon4w.acceleratedrendering.core.buffers.accelerated.AcceleratedRingBuffers;
import com.github.argon4w.acceleratedrendering.core.buffers.accelerated.builders.AcceleratedBufferBuilder;
import com.github.argon4w.acceleratedrendering.core.buffers.accelerated.layers.LayerKey;
import com.github.argon4w.acceleratedrendering.core.buffers.accelerated.pools.StagingBufferPool;
import com.github.argon4w.acceleratedrendering.core.buffers.environments.IBufferEnvironment;
import com.github.argon4w.acceleratedrendering.core.programs.overrides.ProgramOverride;
import org.lwjgl.opengl.GL44C;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;

/**
 * Gives a ring buffer set that holds Iris entity vertices a velocity buffer next to its shared vertex
 * buffer: as many slots as the vertex buffer has vertices, written by the same compute dispatches, drawn
 * through the same vertex array, deleted together. All of it only in cycles that start while a shader pack
 * program reads velocities; in any other cycle the set is left as Accelerated Rendering runs it.
 */
@Mixin(value = AcceleratedRingBuffers.Buffers.class, remap = false)
public abstract class RingBuffersVelocityMixin implements VelocityRing {
    @Shadow
    @Final
    private IBufferEnvironment environment;

    @Shadow
    @Final
    private StagingBufferPool vertexBuffer;

    @Shadow
    @Final
    private VertexArray vertexArray;

    @Shadow
    @Final
    private Map<LayerKey, AcceleratedBufferBuilder> builders;

    @Shadow
    @Final
    private MappedBuffer sharingBuffer;

    @Unique
    private MutableBuffer arvelocity$velocities;

    @Unique
    private ArDraw arvelocity$drawState;

    @Unique
    private boolean arvelocity$skipCapture;

    // True when the compute dispatches of the current cycle write the velocity buffer.
    @Unique
    private boolean arvelocity$written;

    // Which cycle of the set is being filled, and whether its entries can still be changed: they are in mapped
    // memory, which the compute programs read once they have been given the buffer.
    @Unique
    private int arvelocity$serial;

    @Unique
    private boolean arvelocity$sealed;

    @Override
    public boolean arvelocity$velocityCycle() {
        if (this.arvelocity$skipCapture) return false;
        if (this.arvelocity$drawState == null) {
            if (!VelocityAttribute.hasReaders()) {
                this.arvelocity$skipCapture = true;
                return false;
            }
            this.arvelocity$drawState = new ArDraw();
        }
        return this.arvelocity$drawState.capture();
    }

    @Override
    public ArDraw arvelocity$draw(Object shader) {
        // A shader can first link after capture, even after the VAO bind. There is no data in that
        // case, but the newly linked reader still needs a zero input for this draw.
        if (this.arvelocity$drawState == null && CpuReaders.reads(shader)
                && VelocitySidecar.isVelocityLayout(this.environment.getLayout())) {
            this.arvelocity$drawState = new ArDraw();
            this.arvelocity$drawState.prepare(((VertexArrayAccessor) this.vertexArray).arvelocity$vaoHandle(), 0);
        }
        return this.arvelocity$drawState;
    }

    @Override
    public boolean arvelocity$writesVelocities() {
        return this.arvelocity$written;
    }

    @Override
    public long arvelocity$entry(long address) {
        long offset = address - this.sharingBuffer.getAddress();
        return offset < 0L || offset > Integer.MAX_VALUE ? -1L : ((long) this.arvelocity$serial << 32) | offset;
    }

    @Override
    public boolean arvelocity$open(long entry) {
        return entry >= 0L && (int) (entry >>> 32) == this.arvelocity$serial && !this.arvelocity$sealed
                && (entry & 0xFFFFFFFFL) + VelocityDeltas.ENTRY_SIZE <= this.sharingBuffer.getPosition();
    }

    @Override
    public void arvelocity$withdraw(long entry) {
        if (this.arvelocity$open(entry)) {
            VelocityDeltas.clear(this.sharingBuffer.addressAt(entry & 0xFFFFFFFFL));
            if (Coverage.arEnabled()) Coverage.withdraw(this, entry);
        }
    }

    // The end of a cycle: the builders are gone, the next ones ask again.
    @Inject(method = "reset()V", at = @At("TAIL"))
    private void arvelocity$endCycle(CallbackInfo ci) {
        this.arvelocity$serial = (this.arvelocity$serial + 1) & Integer.MAX_VALUE;
        this.arvelocity$sealed = false;
        if (this.arvelocity$drawState != null) this.arvelocity$drawState.reset();
        this.arvelocity$skipCapture = false;
        this.arvelocity$written = false;
    }

    // Called once per cycle, right after prepare() has given the shared vertex buffer its size for the cycle
    // and before the first compute dispatch that writes into it.
    @Inject(method = "bindTransformBuffers()V", at = @At("TAIL"))
    private void arvelocity$bindVelocities(CallbackInfo ci) {
        this.arvelocity$sealed = true;
        this.arvelocity$written = false;
        boolean writes = false;
        boolean otherPrograms = false;
        // Decide for the entire set before either dispatcher can select a velocity program.
        for (AcceleratedBufferBuilder builder : this.builders.values()) {
            if (!(builder instanceof VelocityWriter writer) || !writer.arvelocity$writesVelocities()) {
                otherPrograms = true;
                continue;
            }
            ProgramOverride override = builder.getProgramOverride();
            if (override.overrideId() != 0) {
                otherPrograms = true;
                continue;
            }
            if (!writes && !this.arvelocity$drawState.canWrite()) return;
            writes = true;
            VelocityPrograms.pair(override);
        }
        // Without the programs of this mod the vertices of the cycle go through those of Accelerated Rendering,
        // which do not look at the delta entries the builders have left.
        if (!writes || !VelocityPrograms.available()) {
            return;
        }
        long bytes = VelocitySidecar.bytesFor(this.vertexBuffer.getBuffer().getSize());
        MutableBuffer velocities = this.arvelocity$velocities;
        if (velocities == null) {
            this.arvelocity$velocities = velocities = new MutableBuffer(bytes, GL44C.GL_DYNAMIC_STORAGE_BIT);
            VelocitySidecar.announceBuffer();
        } else {
            velocities.resizeTo(bytes);
        }
        if (otherPrograms) {
            // Programs that know nothing of velocities write some of the vertices; their slots, which are
            // reused from cycle to cycle, must read "no data".
            VelocitySidecar.clear(velocities.getBufferHandle());
        }
        VelocitySidecar.bindOutput(velocities.getBufferHandle());
        this.arvelocity$written = true;
    }

    // A single bind can be followed by both reader and nonreader draws. Only publish the current
    // handles here. ArDrawMixin brackets each draw after AR has selected and applied its shader.
    @Inject(method = "bindDrawBuffers()V", at = @At("TAIL"))
    private void arvelocity$prepareDraw(CallbackInfo ci) {
        MutableBuffer velocities = this.arvelocity$velocities;
        boolean readers = VelocityAttribute.hasReaders();
        if (velocities != null && (!readers || (!this.arvelocity$written && CpuReaders.active(CpuReaders.ENTITY) == 0))) {
            velocities.delete();
            this.arvelocity$velocities = velocities = null;
            this.arvelocity$written = false;
        }
        if (!readers) this.arvelocity$drawState = null;
        if (this.arvelocity$drawState == null) return;
        if (!VelocitySidecar.isVelocityLayout(this.environment.getLayout())) {
            this.arvelocity$drawState.prepare(0, 0);
            return;
        }
        int vao = ((VertexArrayAccessor) this.vertexArray).arvelocity$vaoHandle();
        int buffer = this.arvelocity$written && velocities != null ? velocities.getBufferHandle() : 0;
        this.arvelocity$drawState.prepare(vao, buffer);
    }

    @Inject(method = "delete()V", at = @At("TAIL"))
    private void arvelocity$deleteVelocities(CallbackInfo ci) {
        if (this.arvelocity$velocities != null) {
            this.arvelocity$velocities.delete();
            this.arvelocity$velocities = null;
        }
        this.arvelocity$drawState = null;
        this.arvelocity$skipCapture = false;
        this.arvelocity$written = false;
        // The mapping of the transform buffer is gone with it.
        this.arvelocity$serial = (this.arvelocity$serial + 1) & Integer.MAX_VALUE;
        this.arvelocity$sealed = true;
    }
}
