// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity.mixin.vanilla;

import arvelocity.CpuMotion;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;

/** Share the existing ItemRenderer.render wrapper chain with AR's item filter.
 * Capture the item arguments before that chain enters the model-specific code. */
@Mixin(ItemRenderer.class)
public abstract class CpuItemMixin {
    @WrapMethod(method = "render(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemDisplayContext;ZLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;IILnet/minecraft/client/resources/model/BakedModel;)V", require = 0)
    private void arvelocity$item(ItemStack stack, ItemDisplayContext context, boolean left, PoseStack pose,
                                  MultiBufferSource buffers, int light, int overlay, BakedModel model, Operation<Void> original) {
        int depth = CpuMotion.item(stack, context, left, model);
        try {
            original.call(stack, context, left, pose, buffers, light, overlay, model);
        } finally {
            CpuMotion.leaveItem(depth);
        }
    }
}
