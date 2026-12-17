// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity.mixin.vanilla;

import arvelocity.CpuMotion;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
public abstract class CpuCloseMixin {
    @Inject(method = {"close()V","resetData()V"}, at = @At("HEAD"), require = 0)
    private void arvelocity$close(CallbackInfo ci) { CpuMotion.close(); }
}
