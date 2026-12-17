// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity.mixin.vanilla;

import arvelocity.CpuCounts;
import arvelocity.CpuMotion;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(BufferBuilder.class)
public abstract class CpuBuilderMixin implements CpuCounts {
    @Shadow private int vertices;
    @Shadow @Final private VertexFormat format;
    @Shadow @Final private VertexFormat.Mode mode;
    // VertexSites sets this at constructor return, after Iris has selected the actual format.
    @Unique private boolean arvelocity$needsQueue;

    @Override public int arvelocity$count() { return vertices; }
    @Override public void arvelocity$writing() {
        // A rejected touch (e.g. a closed view) also stays off for this builder.
        arvelocity$needsQueue = false;
        CpuMotion.touch(this, format, mode);
    }
    @Override public void arvelocity$drained() { arvelocity$needsQueue = true; }

    @ModifyReturnValue(method = "build()Lcom/mojang/blaze3d/vertex/MeshData;", at = @At("RETURN"), require = 0)
    private MeshData arvelocity$built(MeshData mesh) {
        CpuMotion.built(this, mesh);
        return mesh;
    }
}
