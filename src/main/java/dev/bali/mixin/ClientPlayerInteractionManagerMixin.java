package dev.bali.mixin;

import dev.bali.Bali;
import dev.bali.event.events.Events;
import net.minecraft.client.network.ClientPlayerInteractionManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPlayerInteractionManager.class)
public abstract class ClientPlayerInteractionManagerMixin {
    @Inject(method = "attackBlock", at = @At("HEAD"), cancellable = true)
    private void bali$packetMineStart(net.minecraft.util.math.BlockPos pos, net.minecraft.util.math.Direction direction,
                                      org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> cir) {
        if (Bali.MODULES != null && Bali.MODULES.get(dev.bali.module.player.PacketMine.class).onAttackBlock(pos, direction)) cir.setReturnValue(true);
    }

    @Inject(method = "updateBlockBreakingProgress", at = @At("HEAD"), cancellable = true)
    private void bali$packetMineHold(net.minecraft.util.math.BlockPos pos, net.minecraft.util.math.Direction direction,
                                     org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> cir) {
        if (Bali.MODULES != null && Bali.MODULES.get(dev.bali.module.player.PacketMine.class).onUpdateBreaking(pos)) cir.setReturnValue(true);
    }

    @Inject(method = "clickSlot", at = @At("HEAD"), cancellable = true)
    private void bali$antiDropClick(int syncId, int slotId, int button, net.minecraft.screen.slot.SlotActionType actionType, PlayerEntity player, CallbackInfo ci) {
        if (Bali.MODULES != null && Bali.MODULES.get(dev.bali.module.player.AntiDrop.class).blockClick(slotId, actionType)) ci.cancel();
    }

    @Inject(method = "attackEntity", at = @At("HEAD"), cancellable = true)
    private void bali$onAttack(PlayerEntity player, Entity target, CallbackInfo ci) {
        if (Bali.EVENTS.post(new Events.Attack(target)).isCancelled()) ci.cancel();
    }
}
