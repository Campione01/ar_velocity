/*
 * ar_velocity: per-vertex motion vectors (at_velocity).
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package arvelocity.mixin.acceleratedrendering;

import arvelocity.Coverage;
import com.github.argon4w.acceleratedrendering.core.buffers.accelerated.builders.AcceleratedBufferBuilder;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexConsumer;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Applied only with coverage enabled and all three getters and transform boundaries present. */
@Mixin(value = AcceleratedBufferBuilder.class, remap = false)
public abstract class CoverageBuilderMixin implements Coverage.Source {
    @Inject(method = "endTransform()V", at = @At("TAIL"))
    private void arvelocity$endTransform(CallbackInfo ci) {
        if (RenderSystem.isOnRenderThread()) Coverage.end(this);
    }

    // Individual vertices implicitly end their transform at the last vertex of a polygon.
    // Both counts already include that vertex when the builder resets activeSharing.
    @Inject(method = "addVertex(FFF)Lcom/mojang/blaze3d/vertex/VertexConsumer;", at = @At(value = "FIELD",
            target = "Lcom/github/argon4w/acceleratedrendering/core/buffers/accelerated/builders/AcceleratedBufferBuilder;activeSharing:I",
            opcode = Opcodes.PUTFIELD))
    private void arvelocity$endPolygon(CallbackInfoReturnable<VertexConsumer> ci) {
        if (RenderSystem.isOnRenderThread()) Coverage.end(this);
    }

    @Inject(method = "addVertex(FFFIFFIIFFF)V", at = @At(value = "FIELD",
            target = "Lcom/github/argon4w/acceleratedrendering/core/buffers/accelerated/builders/AcceleratedBufferBuilder;activeSharing:I",
            opcode = Opcodes.PUTFIELD))
    private void arvelocity$endColoredPolygon(CallbackInfo ci) {
        if (RenderSystem.isOnRenderThread()) Coverage.end(this);
    }
}
