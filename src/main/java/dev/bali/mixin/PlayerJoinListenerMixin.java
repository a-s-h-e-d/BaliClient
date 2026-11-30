package dev.bali.mixin;

import com.mojang.authlib.GameProfile;
import dev.bali.Bali;
import dev.bali.event.events.Events;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.network.packet.s2c.play.PlayerListS2CPacket;
import net.minecraft.network.packet.s2c.play.PlayerRemoveS2CPacket;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Mixin(ClientPlayNetworkHandler.class)
public abstract class PlayerJoinListenerMixin {
    @Shadow public abstract @Nullable PlayerListEntry getPlayerListEntry(UUID uuid);
    @Shadow public abstract Collection<PlayerListEntry> getListedPlayerListEntries();
    @Shadow public abstract GameProfile getProfile();

    private final java.util.Set<UUID> bali$known = new java.util.HashSet<>();

    @Inject(method = "onPlayerList", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
        target = "Lnet/minecraft/network/NetworkThreadUtils;forceMainThread(Lnet/minecraft/network/packet/Packet;Lnet/minecraft/network/listener/PacketListener;Lnet/minecraft/network/PacketApplyBatcher;)V"))
    private void bali$beforePlayerList(PlayerListS2CPacket packet, CallbackInfo ci) {
        bali$known.clear();
        for (PlayerListS2CPacket.Entry entry : packet.getPlayerAdditionEntries()) {
            if (getPlayerListEntry(entry.profileId()) != null) bali$known.add(entry.profileId());
        }
    }

    @Inject(method = "onPlayerList", at = @At("TAIL"))
    private void bali$onPlayerList(PlayerListS2CPacket packet, CallbackInfo ci) {
        if (!packet.getActions().contains(PlayerListS2CPacket.Action.ADD_PLAYER)) return;
        boolean listing = packet.getActions().contains(PlayerListS2CPacket.Action.UPDATE_LISTED);
        List<GameProfile> joined = new ArrayList<>();
        for (PlayerListS2CPacket.Entry entry : packet.getPlayerAdditionEntries()) {
            if (entry.profile() == null || entry.profileId().equals(getProfile().id()) || bali$known.contains(entry.profileId())) continue;
            if (listing && !entry.listed()) continue;
            joined.add(entry.profile());
        }
        if (!joined.isEmpty()) Bali.EVENTS.post(new Events.PlayerListChange(true, joined, packet.getEntries().size()));
    }

    @Inject(method = "onPlayerRemove", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
        target = "Lnet/minecraft/network/NetworkThreadUtils;forceMainThread(Lnet/minecraft/network/packet/Packet;Lnet/minecraft/network/listener/PacketListener;Lnet/minecraft/network/PacketApplyBatcher;)V"))
    private void bali$onPlayerRemove(PlayerRemoveS2CPacket packet, CallbackInfo ci) {
        Collection<PlayerListEntry> listed = getListedPlayerListEntries();
        List<GameProfile> left = new ArrayList<>();
        for (UUID id : packet.profileIds()) {
            PlayerListEntry entry = getPlayerListEntry(id);
            if (entry == null || !listed.contains(entry) || id.equals(getProfile().id())) continue;
            left.add(entry.getProfile());
        }
        if (!left.isEmpty()) Bali.EVENTS.post(new Events.PlayerListChange(false, left, packet.profileIds().size()));
    }
}
