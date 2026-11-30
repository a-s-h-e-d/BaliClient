package dev.bali.mixin;

import dev.bali.module.render.Xray;
import net.minecraft.block.BlockState;
import net.minecraft.util.math.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.model.AbstractBlockRenderContext", remap = false)
public abstract class SodiumXrayCullMixin {
    @Shadow protected BlockState state;

    @Inject(method = "shouldDrawSide", at = @At("HEAD"), cancellable = true)
    private void bali$drawAllSides(Direction side, CallbackInfoReturnable<Boolean> cir) {
        if (Xray.shows(state.getBlock())) cir.setReturnValue(true);
    }
}
