// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity.mixin.vanilla;

import arvelocity.CpuMotion;
import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(RenderType.class)
public abstract class CpuEntityMixin {
    // The Iris wrappers delegate draw to the underlying RenderType.
    @ModifyVariable(method = "draw(Lcom/mojang/blaze3d/vertex/MeshData;)V", at = @At("HEAD"), argsOnly = true, index = 1, require = 0)
    private MeshData arvelocity$layer(MeshData mesh) {
        if (CpuMotion.pending()) CpuMotion.layer(mesh, this, ((CpuLayerAccessor) this).arvelocity$name());
        return mesh;
    }
}
