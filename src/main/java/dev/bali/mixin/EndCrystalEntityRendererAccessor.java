package dev.bali.mixin;

import net.minecraft.client.render.entity.EndCrystalEntityRenderer;
import net.minecraft.client.render.entity.model.EndCrystalEntityModel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(EndCrystalEntityRenderer.class)
public interface EndCrystalEntityRendererAccessor {
    @Accessor("model")
    EndCrystalEntityModel bali$getModel();
}
