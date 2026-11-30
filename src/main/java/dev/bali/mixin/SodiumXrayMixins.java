package dev.bali.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.bali.module.render.Xray;
import net.minecraft.block.BlockRenderType;
import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.client.render.block.entity.BlockEntityRenderManager;
import net.minecraft.client.render.block.entity.BlockEntityRenderer;
import net.minecraft.fluid.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderMeshingTask", remap = false)
public abstract class SodiumXrayMixins {
    private static final String EXECUTE = "execute(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildContext;"
        + "Lnet/caffeinemc/mods/sodium/client/util/task/CancellationToken;)Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildOutput;";

    @WrapOperation(method = EXECUTE, at = @At(value = "INVOKE", remap = true,
        target = "Lnet/minecraft/block/BlockState;getRenderType()Lnet/minecraft/block/BlockRenderType;"))
    private BlockRenderType bali$hideBlocks(BlockState state, Operation<BlockRenderType> original) {
        if (Xray.hides(state.getBlock())) return BlockRenderType.INVISIBLE;
        return original.call(state);
    }

    @WrapOperation(method = EXECUTE, at = @At(value = "INVOKE", remap = true,
        target = "Lnet/minecraft/block/BlockState;isOpaqueFullCube()Z"))
    private boolean bali$noOcclusion(BlockState state, Operation<Boolean> original) {
        if (Xray.ACTIVE != null) return false;
        return original.call(state);
    }

    @WrapOperation(method = EXECUTE, at = @At(value = "INVOKE", remap = true,
        target = "Lnet/minecraft/fluid/FluidState;isEmpty()Z"))
    private boolean bali$hideFluids(FluidState fluid, Operation<Boolean> original) {
        if (Xray.ACTIVE != null && !Xray.SHOW_FLUIDS) return true;
        return original.call(fluid);
    }

    @WrapOperation(method = EXECUTE, at = @At(value = "INVOKE", remap = true,
        target = "Lnet/minecraft/client/render/block/entity/BlockEntityRenderManager;get(Lnet/minecraft/block/entity/BlockEntity;)Lnet/minecraft/client/render/block/entity/BlockEntityRenderer;"))
    private BlockEntityRenderer<?, ?> bali$hideBlockEntities(BlockEntityRenderManager manager, BlockEntity be, Operation<BlockEntityRenderer<?, ?>> original) {
        if (Xray.hides(be.getCachedState().getBlock())) return null;
        return original.call(manager, be);
    }
}
