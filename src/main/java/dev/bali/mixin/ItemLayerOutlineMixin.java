package dev.bali.mixin;

import dev.bali.module.render.ESP;
import net.minecraft.client.render.command.OrderedRenderCommandQueue;
import net.minecraft.client.render.model.BakedQuad;
import net.minecraft.client.util.math.MatrixStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

@Mixin(targets = "net.minecraft.client.render.item.ItemRenderState$LayerRenderState")
public abstract class ItemLayerOutlineMixin {
    @Shadow @Final private List<BakedQuad> quads;

    @Inject(method = "render", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/render/command/OrderedRenderCommandQueue;submitItem(Lnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/item/ItemDisplayContext;III[ILjava/util/List;Lnet/minecraft/client/render/RenderLayer;Lnet/minecraft/client/render/item/ItemRenderState$Glint;)V"))
    private void bali$handOutline(MatrixStack matrices, OrderedRenderCommandQueue queue, int light, int overlay, int i, CallbackInfo ci) {
        if (ESP.drawingHand) ESP.handOutline(matrices, queue, quads);
    }
}
