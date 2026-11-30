package dev.bali.module.render;

import dev.bali.Bali;
import dev.bali.event.EventHandler;
import dev.bali.event.events.Events;
import dev.bali.module.Category;
import dev.bali.module.Module;
import dev.bali.module.movement.Blink;
import dev.bali.setting.BoolSetting;
import dev.bali.setting.ColorSetting;
import dev.bali.setting.EnumSetting;
import dev.bali.setting.NumberSetting;
import dev.bali.util.ChatUtil;
import dev.bali.util.Render3D;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.network.packet.s2c.play.PlayerListS2CPacket;
import net.minecraft.network.packet.s2c.play.PlayerRemoveS2CPacket;
import net.minecraft.registry.RegistryKey;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public final class LogoutSpots extends Module {
    public enum Mode { Box, Outline, Fill }

    private final EnumSetting<Mode> mode = mode("Mode", Mode.Box, "Box = fill + outline");
    private final NumberSetting lineWidth = number("Line Width", 1.5, 0.5, 5, 0.1, "Outline width");
    private final NumberSetting fillAlpha = number("Fill Alpha", 40, 0, 255, 1, "Fill transparency");
    private final ColorSetting color = color("Color", 0xFFFFB020, "Spot color");
    private final ColorSetting friendColor = color("Friend Color", 0xFF40FFFF, "Spot color for friends");
    private final BoolSetting label = bool("Label", true, "Name, health, pops and time since logout");
    private final BoolSetting distance = bool("Distance", true, "Blocks away in the label").visibleWhen(() -> label.on());
    private final NumberSetting scale = number("Scale", 1.0, 0.5, 3.0, 0.05, "Label size").visibleWhen(() -> label.on());
    private final BoolSetting tracers = bool("Tracers", false, "Line from the crosshair to each spot");
    private final BoolSetting chat = bool("Chat", true, "Chat message when a player logs out or back in");
    private final BoolSetting removeOnRejoin = bool("Remove On Rejoin", true, "Drop the spot when that player logs back in");
    private final NumberSetting maxAge = number("Max Age", 0, 0, 240, 1, "Minutes a spot is kept (0 = until they rejoin or you leave)");

    private static final int MATCH_TICKS = 40;

    public record Spot(UUID uuid, String name, Box box, float health, int pops, RegistryKey<World> dimension, long time) {
        public Vec3d feet() { return new Vec3d((box.minX + box.maxX) / 2, box.minY, (box.minZ + box.maxZ) / 2); }
    }

    private record Unloaded(Spot spot, World world, int tick) {}
    private record Waiting(World world, int deadline) {}

    private final Map<UUID, Spot> spots = new LinkedHashMap<>();
    private final Map<UUID, Unloaded> unloaded = new HashMap<>();
    private final Map<UUID, Waiting> waiting = new HashMap<>();
    private World lastWorld;
    private int ticks;

    public LogoutSpots() {
        super("LogoutSpots", "Marks where players logged out", Category.RENDER);
    }

    @Override
    public String getInfo() { return spots.isEmpty() ? null : String.valueOf(spots.size()); }

    public List<Spot> spots() { return List.copyOf(spots.values()); }

    @Override
    protected void onDisable() { clear(); }

    @EventHandler
    private void onJoin(Events.Join e) { clear(); }

    @EventHandler
    private void onLeave(Events.Leave e) { clear(); }

    private void clear() {
        spots.clear();
        unloaded.clear();
        waiting.clear();
        lastWorld = null;
    }

    @EventHandler
    private void onUnload(Events.EntityUnload e) {
        if (!(e.entity instanceof PlayerEntity p) || mc.player == null || p == mc.player || p.getId() == Blink.GHOST_ID) return;
        Spot spot = capture(p);
        Waiting w = waiting.remove(p.getUuid());
        if (w != null && w.world == p.getEntityWorld()) add(spot);
        else unloaded.put(p.getUuid(), new Unloaded(spot, p.getEntityWorld(), ticks));
    }

    @EventHandler
    private void onReceive(Events.PacketReceive e) {
        if (e.packet instanceof PlayerRemoveS2CPacket p) {
            List<UUID> ids = List.copyOf(p.profileIds());
            mc.execute(() -> loggedOut(ids));
        } else if (e.packet instanceof PlayerListS2CPacket p && p.getActions().contains(PlayerListS2CPacket.Action.ADD_PLAYER)) {
            List<UUID> ids = p.getPlayerAdditionEntries().stream().map(PlayerListS2CPacket.Entry::profileId).toList();
            mc.execute(() -> loggedIn(ids));
        }
    }

    private void loggedOut(List<UUID> ids) {
        if (!isEnabled() || mc.world == null || mc.player == null) return;
        for (UUID id : ids) {
            if (id.equals(mc.player.getUuid())) continue;
            Unloaded u = unloaded.remove(id);
            if (u != null) {
                if (u.world == mc.world) add(u.spot);
                continue;
            }
            PlayerEntity p = mc.world.getPlayerByUuid(id);
            if (p != null && p != mc.player) waiting.put(id, new Waiting(mc.world, ticks + MATCH_TICKS));
        }
    }

    private void loggedIn(List<UUID> ids) {
        if (!isEnabled()) return;
        for (UUID id : ids) {
            waiting.remove(id);
            if (!removeOnRejoin.on()) continue;
            Spot s = spots.remove(id);
            if (s != null && chat.on()) ChatUtil.info(Formatting.WHITE + s.name + Formatting.GRAY + " logged back in");
        }
    }

    private Spot capture(PlayerEntity p) {
        float hp = p.getHealth() + p.getAbsorptionAmount();
        return new Spot(p.getUuid(), p.getGameProfile().name(), p.getBoundingBox(), hp, Bali.POPS.get(p),
            p.getEntityWorld().getRegistryKey(), System.currentTimeMillis());
    }

    private void add(Spot s) {
        spots.remove(s.uuid);
        spots.put(s.uuid, s);
        if (!chat.on() || mc.player == null) return;
        Vec3d f = s.feet();
        StringBuilder sb = new StringBuilder()
            .append(Formatting.WHITE).append(s.name).append(Formatting.GRAY).append(" logged out at ")
            .append(Formatting.WHITE).append((int) Math.floor(f.x)).append(", ").append((int) Math.floor(f.y)).append(", ").append((int) Math.floor(f.z))
            .append(Formatting.GRAY).append(" (").append((int) mc.player.getEntityPos().distanceTo(f)).append("m, ")
            .append(healthColor(s.health)).append(hp(s.health)).append(Formatting.GRAY).append(" hp");
        if (s.pops > 0) sb.append(", ").append(Formatting.GOLD).append(s.pops).append(Formatting.GRAY).append(s.pops == 1 ? " pop" : " pops");
        ChatUtil.info(sb.append(')').toString());
    }

    @EventHandler
    private void onTick(Events.TickPost e) {
        ticks++;
        if (mc.world != lastWorld) {
            unloaded.clear();
            waiting.clear();
            lastWorld = mc.world;
        }
        unloaded.values().removeIf(u -> ticks - u.tick > MATCH_TICKS);
        waiting.values().removeIf(w -> ticks > w.deadline);
        if (maxAge.getI() > 0) {
            long cutoff = System.currentTimeMillis() - maxAge.getI() * 60_000L;
            spots.values().removeIf(s -> s.time < cutoff);
        }
    }

    private int colorOf(Spot s) { return Bali.FRIENDS.isFriend(s.name) ? friendColor.argb() : color.argb(); }

    @EventHandler
    private void onRender(Events.Render3D e) {
        if (spots.isEmpty()) return;
        Vec3d start = tracers.on() ? Render3D.crosshair() : null;
        for (Spot s : spots.values()) {
            if (!s.dimension.equals(mc.world.getRegistryKey())) continue;
            int c = colorOf(s);
            int fill = (c & 0x00FFFFFF) | (fillAlpha.getI() << 24);
            switch (mode.get()) {
                case Box -> Render3D.box(s.box, fill, c, lineWidth.getF());
                case Outline -> Render3D.boxOutline(s.box, c, lineWidth.getF());
                case Fill -> Render3D.boxFill(s.box, fill);
            }
            if (start != null) Render3D.lineFromCamera(start, s.box.getCenter(), c, lineWidth.getF());
        }
    }

    private record Label(Spot spot, Vec3d screen, double dist) {}

    @EventHandler
    private void onRender2D(Events.Render2D e) {
        if (!label.on() || spots.isEmpty() || mc.world == null) return;
        DrawContext ctx = e.context;
        int gw = ctx.getScaledWindowWidth(), gh = ctx.getScaledWindowHeight();
        Vec3d cam = mc.gameRenderer.getCamera().getCameraPos();
        List<Label> labels = new ArrayList<>();
        for (Spot s : spots.values()) {
            if (!s.dimension.equals(mc.world.getRegistryKey())) continue;
            Vec3d top = new Vec3d(s.box.getCenter().x, s.box.maxY + 0.35, s.box.getCenter().z);
            Vec3d screen = Render3D.project(top, gw, gh);
            if (screen != null) labels.add(new Label(s, screen, top.distanceTo(cam)));
        }
        labels.sort((a, b) -> Double.compare(b.dist, a.dist));
        long now = System.currentTimeMillis();
        TextRenderer tr = mc.textRenderer;
        for (Label l : labels) {
            Spot s = l.spot;
            StringBuilder sb = new StringBuilder().append(s.name)
                .append(' ').append(healthColor(s.health)).append(hp(s.health));
            if (s.pops > 0) sb.append(' ').append(Formatting.GOLD).append('-').append(s.pops);
            sb.append(' ').append(Formatting.GRAY).append(ago(now - s.time));
            if (distance.on()) sb.append(' ').append(Formatting.GRAY).append((int) l.dist).append('m');
            String text = sb.toString();
            int tw = tr.getWidth(text);
            float sc = scale.getF() * (float) MathHelper.clamp(12.0 / Math.max(l.dist, 0.1), 0.5, 1.0);
            var m = ctx.getMatrices();
            m.pushMatrix();
            m.translate((float) l.screen.x, (float) l.screen.y);
            m.scale(sc, sc);
            ctx.fill(-tw / 2 - 2, -11, tw / 2 + 2, 0, 0x78000000);
            ctx.drawTextWithShadow(tr, text, -tw / 2, -10, colorOf(s) | 0xFF000000);
            m.popMatrix();
        }
    }

    private static Formatting healthColor(float hp) {
        return hp > 15 ? Formatting.GREEN : hp > 8 ? Formatting.YELLOW : Formatting.RED;
    }

    private static String hp(float hp) {
        return hp % 1 == 0 ? String.valueOf((int) hp) : String.format(Locale.ROOT, "%.1f", hp);
    }

    private static String ago(long ms) {
        long s = Math.max(0, ms / 1000);
        if (s < 60) return s + "s";
        long min = s / 60;
        if (min < 60) return min + "m";
        return min / 60 + "h" + (min % 60 > 0 ? " " + min % 60 + "m" : "");
    }
}
