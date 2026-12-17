// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity.mixin.vanilla;

import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Mixin;

// Bracket the surviving compile instruction after the other injectors have run.
@Mixin(ModelPart.class)
public abstract class CpuPartMixin {}
