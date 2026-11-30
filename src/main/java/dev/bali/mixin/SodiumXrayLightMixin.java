package dev.bali.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.bali.module.render.Xray;
import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.BlockView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.model.light.data.LightDataAccess", remap = false)
public abstract class SodiumXrayLightMixin {
    @WrapOperation(method = "compute(III)I", at = @At(value = "INVOKE", remap = true,
        target = "Lnet/minecraft/block/BlockState;hasEmissiveLighting(Lnet/minecraft/world/BlockView;Lnet/minecraft/util/math/BlockPos;)Z"))
    private boolean bali$fullBright(BlockState state, BlockView world, BlockPos pos, Operation<Boolean> original) {
        if (Xray.shows(state.getBlock())) return true;
        return original.call(state, world, pos);
    }
}
