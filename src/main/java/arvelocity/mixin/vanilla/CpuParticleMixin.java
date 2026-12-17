// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity.mixin.vanilla;

import net.minecraft.client.particle.ParticleEngine;
import org.spongepowered.asm.mixin.Mixin;

// The postApply handler instruments the final body, including an AP overwrite.
@Mixin(ParticleEngine.class)
public abstract class CpuParticleMixin {}
