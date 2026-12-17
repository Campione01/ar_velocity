// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity.mixin.vanilla;

import arvelocity.CpuMotion;
import com.mojang.blaze3d.vertex.VertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(VertexBuffer.class)
public abstract class CpuVertexBufferMixin {
    @Shadow private int arrayObjectId;

    @Inject(method = "close()V", at = @At("HEAD"), require = 0)
    private void arvelocity$closeBuffer(CallbackInfo ci) { CpuMotion.invalidate(this); }

    // DrawSites inserts the typed before and finally hooks around the actual invocation.
}
