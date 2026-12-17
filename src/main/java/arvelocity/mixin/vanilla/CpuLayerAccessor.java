// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity.mixin.vanilla;

import net.minecraft.client.renderer.RenderStateShard;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(RenderStateShard.class)
public interface CpuLayerAccessor {
    @Accessor("name") String arvelocity$name();
}
