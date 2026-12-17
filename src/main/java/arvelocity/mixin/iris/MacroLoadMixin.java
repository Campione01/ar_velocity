package arvelocity.mixin.iris;

import arvelocity.VelocityMacro;
import net.irisshaders.iris.Iris;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = Iris.class, remap = false)
public class MacroLoadMixin {
    @Inject(method = "loadExternalShaderpack(Ljava/lang/String;)Z", at = @At("HEAD"), require = 0)
    private static void arvelocity$beginPackLoad(CallbackInfoReturnable<Boolean> cir) {
        VelocityMacro.beginPackLoad();
    }

    // Invalid paths can return before Iris asks for any macros.
    @Inject(method = "loadExternalShaderpack(Ljava/lang/String;)Z", at = @At("RETURN"), require = 0)
    private static void arvelocity$endPackLoad(CallbackInfoReturnable<Boolean> cir) {
        VelocityMacro.endPackLoad();
    }
}
