package dev.bali.util;

import dev.bali.Bali;
import dev.bali.event.EventHandler;
import dev.bali.event.events.Events;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerInteractBlockC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerInteractItemC2SPacket;
import net.minecraft.network.packet.s2c.play.PlayerActionResponseS2CPacket;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class Latency {
    public static final Latency INSTANCE = new Latency();

    private Latency() {}

    private static final Map<Integer, Long> sent = new ConcurrentHashMap<>();
    private static volatile double rtt = -1;
    private static volatile long lastSample;

    public static double rttMs() {
        if (rtt >= 0) return rtt;
        int ping = Bali.SERVER == null ? 0 : Bali.SERVER.ping();
        return ping > 0 ? ping : 100;
    }

    public static double rttTicks() {
        return Math.max(0, rttMs() - 25) / 50.0;
    }

    public static double viewLagTicks() {
        return 3 + Math.min(rttTicks(), 12);
    }

    public static long sinceSample() { return System.currentTimeMillis() - lastSample; }

    @EventHandler(priority = -1000)
    private void onSend(Events.PacketSend e) {
        int seq;
        if (e.packet instanceof PlayerInteractBlockC2SPacket p) seq = p.getSequence();
        else if (e.packet instanceof PlayerInteractItemC2SPacket p) seq = p.getSequence();
        else if (e.packet instanceof PlayerActionC2SPacket p && p.getSequence() > 0) seq = p.getSequence();
        else return;
        if (sent.size() > 256) sent.clear();
        sent.put(seq, System.currentTimeMillis());
    }

    @EventHandler
    private void onReceive(Events.PacketReceive e) {
        if (!(e.packet instanceof PlayerActionResponseS2CPacket ack)) return;
        long now = System.currentTimeMillis();
        Long t = sent.get(ack.sequence());
        sent.keySet().removeIf(s -> s <= ack.sequence());
        if (t == null) return;
        double sample = now - t;
        if (sample < 0 || sample > 3000) return;
        rtt = rtt < 0 ? sample : rtt * 0.8 + sample * 0.2;
        lastSample = now;
    }

    @EventHandler
    private void onJoin(Events.Join e) {
        sent.clear();
    }
}
