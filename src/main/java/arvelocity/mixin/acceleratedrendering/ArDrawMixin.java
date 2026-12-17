// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity.mixin.acceleratedrendering;

import com.github.argon4w.acceleratedrendering.core.buffers.accelerated.AcceleratedBufferSource;
import org.spongepowered.asm.mixin.Mixin;

// DrawSites captures the actual operands in postApply. No redirect claims drawElements.
@Mixin(value = AcceleratedBufferSource.class, remap = false)
public abstract class ArDrawMixin {}
