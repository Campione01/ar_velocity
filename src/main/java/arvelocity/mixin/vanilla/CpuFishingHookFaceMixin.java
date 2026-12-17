// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity.mixin.vanilla;

import arvelocity.CpuMotion;
import net.minecraft.client.renderer.entity.FishingHookRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// One quad, face zero. Neither the parent renderer nor any other geometry is in this interval.
@Mixin(FishingHookRenderer.class)
public abstract class CpuFishingHookFaceMixin {
    @Inject(method = "render(Lnet/minecraft/world/entity/projectile/FishingHook;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/entity/FishingHookRenderer;vertex(Lcom/mojang/blaze3d/vertex/VertexConsumer;Lcom/mojang/blaze3d/vertex/PoseStack$Pose;IFIII)V", ordinal = 0), require = 0)
    private void arvelocity$startFace(CallbackInfo ci) {
        CpuMotion.startFace();
    }

    @Inject(method = "render(Lnet/minecraft/world/entity/projectile/FishingHook;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/entity/FishingHookRenderer;vertex(Lcom/mojang/blaze3d/vertex/VertexConsumer;Lcom/mojang/blaze3d/vertex/PoseStack$Pose;IFIII)V", ordinal = 3, shift = At.Shift.AFTER), require = 0)
    private void arvelocity$finishFace(CallbackInfo ci) {
        CpuMotion.finishFace(getClass(), FishingHookRenderer.class);
    }
}
