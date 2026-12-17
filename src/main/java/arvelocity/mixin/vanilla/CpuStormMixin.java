// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity.mixin.vanilla;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

// Optional class marker. Do not link against either ParticleStorm or its bundled renderers.
@Pseudo
@Mixin(targets = "org.mesdag.particlestorm.particle.MolangParticleManager", remap = false)
public abstract class CpuStormMixin {}
