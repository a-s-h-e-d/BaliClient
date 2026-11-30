package dev.bali.util;

import dev.bali.event.EventHandler;
import dev.bali.event.events.Events;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.damage.DamageTypes;
import net.minecraft.network.packet.s2c.play.EntityDamageS2CPacket;
import net.minecraft.registry.tag.ItemTags;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class MaceWatch {
    public static final MaceWatch INSTANCE = new MaceWatch();

    private MaceWatch() {}

    private static final long MEMORY_MS = 5 * 60_000;
    private static final Map<Integer, Long> users = new ConcurrentHashMap<>();
    private static final Map<Integer, Long> lastSeen = new ConcurrentHashMap<>();
    private static final Map<Integer, Long> lastSmash = new ConcurrentHashMap<>();
    private static final Map<Integer, String> reason = new ConcurrentHashMap<>();
    private static final Map<Integer, Long> smashedUs = new ConcurrentHashMap<>();
    private static final Map<Integer, Double> lastY = new ConcurrentHashMap<>();

    public static boolean isMaceUser(PlayerEntity p) {
        if (p == null) return false;
        if (holdsMace(p)) return true;
        Long until = users.get(p.getId());
        return until != null && until > System.currentTimeMillis();
    }

    public static boolean recentMaceUser(PlayerEntity p, long seenMs, long smashMs) {
        if (p == null) return false;
        if (holdsMace(p)) return true;
        long now = System.currentTimeMillis();
        Long seen = lastSeen.get(p.getId()), smash = lastSmash.get(p.getId());
        return seen != null && now - seen <= seenMs || smash != null && now - smash <= smashMs;
    }

    public static String reason(PlayerEntity p) {
        return p == null ? null : reason.get(p.getId());
    }

    public static long sinceSmashedUs(PlayerEntity p) {
        Long t = p == null ? null : smashedUs.get(p.getId());
        return t == null ? Long.MAX_VALUE : System.currentTimeMillis() - t;
    }

    private static boolean holdsMace(PlayerEntity p) {
        return MaceUtil.isMace(p.getMainHandStack()) || MaceUtil.isMace(p.getOffHandStack());
    }

    private static void mark(int id, String why) {
        long now = System.currentTimeMillis();
        if (why.endsWith("landed a smash")) lastSmash.put(id, now);
        else lastSeen.put(id, now);
        reason.put(id, why);
        Long before = users.put(id, now + MEMORY_MS);
        if (before == null || before < System.currentTimeMillis()) dev.bali.module.client.Recorder.log("MACEWATCH", "entity " + id + " uses a mace: " + why);
    }

    @EventHandler(priority = 900)
    private void onTick(Events.TickPre e) {
        var mc = net.minecraft.client.MinecraftClient.getInstance();
        if (mc.world == null || mc.player == null) return;
        for (PlayerEntity p : mc.world.getPlayers()) {
            if (p == mc.player) continue;
            int id = p.getId();
            Double py = lastY.put(id, p.getY());
            if (holdsMace(p)) mark(id, p.getGameProfile().name() + " holds one");
            double vy = py == null ? 0 : p.getY() - py;
            if (!p.isOnGround() && !p.isGliding() && vy < -0.8 && p.getEquippedStack(EquipmentSlot.CHEST).isIn(ItemTags.CHEST_ARMOR)) {
                mark(id, p.getGameProfile().name() + " dove in a chestplate");
            }
        }
        if (lastY.size() > 512) lastY.clear();
    }

    @EventHandler
    private void onReceive(Events.PacketReceive e) {
        if (!(e.packet instanceof EntityDamageS2CPacket d) || !d.sourceType().matchesKey(DamageTypes.MACE_SMASH) || d.sourceCauseId() < 0) return;
        var mc = net.minecraft.client.MinecraftClient.getInstance();
        if (mc.player != null && d.sourceCauseId() == mc.player.getId()) return;
        mark(d.sourceCauseId(), "landed a smash");
        if (mc.player != null && d.entityId() == mc.player.getId()) smashedUs.put(d.sourceCauseId(), System.currentTimeMillis());
    }

    @EventHandler
    private void onJoin(Events.Join e) {
        users.clear();
        smashedUs.clear();
        lastY.clear();
        lastSeen.clear();
        lastSmash.clear();
        reason.clear();
    }
}
