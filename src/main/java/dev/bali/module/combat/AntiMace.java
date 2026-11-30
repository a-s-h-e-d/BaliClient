package dev.bali.module.combat;

import dev.bali.manager.RotationPriority;
import dev.bali.Bali;
import dev.bali.event.EventHandler;
import dev.bali.event.events.Events;
import dev.bali.module.Category;
import dev.bali.module.Module;
import dev.bali.module.client.Recorder;
import dev.bali.setting.BoolSetting;
import dev.bali.setting.ColorSetting;
import dev.bali.setting.NumberSetting;
import dev.bali.util.ChatUtil;
import dev.bali.util.EntityUtil;
import dev.bali.util.FlightGuard;
import dev.bali.util.GrimBoost;
import dev.bali.util.Latency;
import dev.bali.util.InvUtil;
import dev.bali.util.MaceUtil;
import dev.bali.util.Render3D;
import dev.bali.util.RotationUtil;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public final class AntiMace extends Module {
    private final NumberSetting range = number("Range", 32, 8, 64, 1, "Watch players within this distance");
    private final NumberSetting react = number("React", 12, 5, 30, 1, "Respond when a smash could land within this many ticks (a shield needs 5 plus your ping)");
    private final BoolSetting requireMace = bool("Require Mace", true, "Only mace users: holding one, or seen holding or smashing with one in the last 5 minutes (off: anyone diving at you)");
    private final BoolSetting shield = bool("Shield", true, "Raise a shield facing the attacker");
    private final BoolSetting chestplate = bool("Chestplate", true, "Standing in an elytra: swap a chestplate in");
    private final BoolSetting dodge = bool("Dodge", true, "Gliding: rocket sideways out of the dive");
    private final BoolSetting avoid = bool("Avoid Blocks", true, "Dodge: never into a wall or the ground, take the nearest clear way instead");
    private final BoolSetting alert = bool("Alert", true, "Chat warning when someone dives at you");
    private final ColorSetting color = color("Color", 0x60FF2020, "Attacker highlight");

    private static final class Track {
        Vec3d prev, vel = Vec3d.ZERO;
        double fall;
    }

    private final Map<Integer, Track> tracks = new HashMap<>();
    private PlayerEntity threat;
    private double threatEta;
    private boolean shielding, alerted;
    private int restoreSlot = -1, calmTicks, rocketTimer;
    private Vec3d dodgePrev;
    private boolean dodgeSteered;

    public AntiMace() {
        super("AntiMace", "Shields, armors up or dodges when someone mace-dives at you", Category.COMBAT);
    }

    @Override
    public String getInfo() { return threat == null ? null : String.format(Locale.ROOT, "%s %.0ft", threat.getGameProfile().name(), threatEta); }

    public PlayerEntity threat() { return isEnabled() ? threat : null; }

    public PlayerEntity diveThreat() { return isEnabled() && !lurkedLast ? threat : null; }

    @Override
    protected void onDisable() {
        lowerShield();
        tracks.clear();
        threat = null;
    }

    @EventHandler(priority = -100)
    private void onTick(Events.TickPre e) {
        if (nullCheck()) return;
        if (rocketTimer > 0) rocketTimer--;
        updateTracks();
        PlayerEntity t = findThreat();
        if (t != null) {
            calmTicks = 0;
            if (threat != t) {
                alerted = false;
                Recorder.log("ANTIMACE", String.format(Locale.ROOT, "threat %s%s eta=%.1f fall=%.1f vy=%.2f above=%.1f (seen; real est. %.1f)",
                    t.getGameProfile().name(), lurking.contains(t.getId()) ? " (lurking above)" : "", threatEta, tracks.get(t.getId()).fall,
                    tracks.get(t.getId()).vel.y, t.getY() - mc.player.getY(),
                    t.getY() + tracks.get(t.getId()).vel.y * Latency.viewLagTicks() - mc.player.getY()));
            }
            threat = t;
            lurkedLast = lurking.contains(t.getId());
            if (alert.on() && !alerted) {
                ChatUtil.info(String.format(Locale.ROOT, "AntiMace: %s is mace-diving at you", t.getGameProfile().name()));
                alerted = true;
            }
            respond(t);
        } else if (threat != null && ++calmTicks > (lurkedLast ? 20 : 8)) {
            threat = null;
            lowerShield();
        } else if (threat != null && shielding) {
            faceAttacker(threat);
        }
    }

    private void updateTracks() {
        Map<Integer, Track> seen = new HashMap<>();
        for (PlayerEntity p : mc.world.getPlayers()) {
            if (p == mc.player) continue;
            Track tr = tracks.getOrDefault(p.getId(), new Track());
            Vec3d pos = p.getEntityPos();
            if (tr.prev != null) {
                Vec3d raw = pos.subtract(tr.prev);
                if (raw.lengthSquared() > 25) raw = tr.vel;
                tr.vel = tr.vel.multiply(0.4).add(raw.multiply(0.6));
                if (p.isOnGround() || raw.y > 0.01) tr.fall = 0;
                else if (raw.y < 0) tr.fall -= raw.y;
            }
            tr.prev = pos;
            seen.put(p.getId(), tr);
        }
        tracks.clear();
        tracks.putAll(seen);
    }

    private boolean isMaceUser(PlayerEntity p) {
        return dev.bali.util.MaceWatch.isMaceUser(p);
    }

    private static final double WORST_DIVE = 2.4;
    private static final double LURK_REACT = 10;
    private static final double LURK_DEFER = 4;
    private final java.util.Set<Integer> lurking = new java.util.HashSet<>();
    private boolean lurkedLast;

    private PlayerEntity findThreat() {
        lurking.clear();
        PlayerEntity best = null;
        double bestEta = react.getD();
        double rangeSq = range.getD() * range.getD();
        Box me = mc.player.getBoundingBox();
        Vec3d myVel = mc.player.getVelocity();
        for (PlayerEntity p : mc.world.getPlayers()) {
            if (p == mc.player || !EntityUtil.isAliveTarget(p) || EntityUtil.isFriend(p)) continue;
            if (mc.player.squaredDistanceTo(p) > rangeSq) continue;
            if (requireMace.on() && !isMaceUser(p)) continue;
            Track tr = tracks.get(p.getId());
            if (tr == null) continue;

            Vec3d late = tr.vel.multiply(Latency.viewLagTicks());
            Vec3d eye = p.getEyePos().add(late);
            double above = p.getY() + late.y - mc.player.getY();
            if (above < 0.5) continue;
            Vec3d closest = RotationUtil.closestPoint(me, eye);
            double dist = eye.distanceTo(closest);
            Vec3d toMe = closest.subtract(eye);
            double closing = toMe.lengthSquared() < 1e-6 ? -tr.vel.y : tr.vel.subtract(myVel).dotProduct(toMe.normalize());
            double eta;
            boolean diving = tr.vel.y <= -0.15 || tr.fall > 1.5;
            if (diving && (dist <= 3.2 || closing >= 0.05)) {
                eta = dist <= 3.2 ? 0 : (dist - 3.2) / closing;
                if (tr.fall + Math.max(0, -tr.vel.y) * eta <= 1.5) continue;
            } else if (above >= 1.5 && mc.player.isGliding()) {
                double worst = (dist - 3.2) / WORST_DIVE;
                if (worst > LURK_REACT) continue;
                eta = worst + (react.getD() - LURK_REACT);
                lurking.add(p.getId());
            } else {
                continue;
            }
            if (eta < bestEta) {
                bestEta = eta;
                best = p;
            }
        }
        threatEta = bestEta;
        return best;
    }

    private void respond(PlayerEntity t) {
        ElytraMace em = Bali.MODULES.get(ElytraMace.class);
        if (em.striking()) return;
        double worst = threatEta - (react.getD() - LURK_REACT);
        if (lurkedLast && worst > LURK_DEFER && (em.busy() || Bali.MODULES.get(ElytraAura.class).busy())) return;
        boolean gliding = mc.player.isGliding();

        if (chestplate.on() && !gliding && MaceUtil.wearingElytra()
            && !Bali.MODULES.get(dev.bali.module.movement.ElytraRecast.class).busy()) {
            int chest = MaceUtil.findChestplate();
            if (chest != -1 && dev.bali.util.ClickGate.tryClick() && MaceUtil.equipChest(chest)) Recorder.log("ANTIMACE", "chestplate in");
        }

        if (gliding) {
            if (dodge.on()) dodgeFrom(t);
            return;
        }
        if (shield.on()) raiseShield(t);
    }

    private void raiseShield(PlayerEntity t) {
        faceAttacker(t);
        if (mc.player.isUsingItem() && mc.player.getActiveItem().isOf(Items.SHIELD)) {
            mc.options.useKey.setPressed(true);
            return;
        }
        Hand hand;
        if (mc.player.getOffHandStack().isOf(Items.SHIELD)) {
            hand = Hand.OFF_HAND;
        } else {
            int slot = InvUtil.findHotbar(Items.SHIELD);
            if (slot == -1) return;
            if (restoreSlot == -1) restoreSlot = InvUtil.selected();
            InvUtil.select(slot);
            hand = Hand.MAIN_HAND;
        }
        if (mc.player.isUsingItem()) mc.interactionManager.stopUsingItem(mc.player);
        mc.interactionManager.interactItem(mc.player, hand);
        mc.options.useKey.setPressed(true);
        shielding = true;
        Recorder.log("ANTIMACE", "shield up (" + hand + ")");
    }

    private void faceAttacker(PlayerEntity t) {
        float yaw = RotationUtil.rotationsTo(mc.player.getEyePos(), t.getEyePos())[0];
        Vec3d d = t.getEntityPos().subtract(mc.player.getEntityPos());
        if (d.horizontalLengthSquared() < 0.01) yaw = mc.player.getYaw();
        Bali.ROTATIONS.rotate(yaw, mc.player.getPitch(), RotationPriority.ANTI_MACE, null);
    }

    private void lowerShield() {
        if (shielding && mc.player != null) {
            mc.options.useKey.setPressed(false);
            if (mc.player.isUsingItem() && mc.player.getActiveItem().isOf(Items.SHIELD)) mc.interactionManager.stopUsingItem(mc.player);
            Recorder.log("ANTIMACE", "shield down");
        }
        shielding = false;
        if (restoreSlot != -1 && mc.player != null) InvUtil.select(restoreSlot);
        restoreSlot = -1;
    }

    private double groundBelow(double max) {
        return FlightGuard.freeDistance(mc.player.getBoundingBox(), new Vec3d(0, -1, 0), max);
    }

    private int jinkTicks;
    private float jinkSide = 1;
    private double jinkUp;

    private void dodgeFrom(PlayerEntity t) {
        Track tr = tracks.get(t.getId());
        Vec3d late = tr != null ? tr.vel.multiply(Latency.viewLagTicks()) : Vec3d.ZERO;
        Vec3d real = t.getEntityPos().add(late);
        Vec3d away = new Vec3d(mc.player.getX() - real.x, 0, mc.player.getZ() - real.z);
        if (away.horizontalLengthSquared() < 0.01) away = Vec3d.fromPolar(0, mc.player.getYaw());
        away = away.normalize();
        java.util.concurrent.ThreadLocalRandom rnd = java.util.concurrent.ThreadLocalRandom.current();
        if (--jinkTicks <= 0) {
            jinkTicks = rnd.nextInt(3, 7);
            if (rnd.nextDouble() < 0.75) jinkSide = -jinkSide;
            jinkUp = rnd.nextDouble(-0.6, 0.9);
        }
        Vec3d perp = new Vec3d(-away.z, 0, away.x).multiply(jinkSide);
        Vec3d h = away.multiply(1.0).add(perp.multiply(1.7));
        double k = 1.7 / Math.max(1e-6, Math.max(Math.abs(h.x), Math.abs(h.z)));
        if (k < 1) h = h.multiply(k);
        double up = jinkUp;
        if (groundBelow(8) < 5) up = Math.max(up, 0.3);
        if (mc.world.getDimension().hasCeiling() && mc.player.getY() > 112) up = Math.min(up, 0);
        Vec3d want = new Vec3d(h.x, up, h.z);
        Vec3d offset = mc.player.getEntityPos().subtract(real);
        if (avoid.on()) {
            Vec3d lean = dodgePrev != null ? dodgePrev : new Vec3d(offset.x, 0, offset.z);
            Vec3d got = FlightGuard.steer(want, 12, false, lean);
            boolean steered = got != want;
            if (steered && !dodgeSteered) Recorder.log("ANTIMACE", String.format(Locale.ROOT, "dodge blocked that way, going (%.2f %.2f %.2f)", got.x, got.y, got.z));
            dodgeSteered = steered;
            dodgePrev = steered ? got : null;
            want = got;
        }
        float[] r = GrimBoost.lookAlong(want);
        GrimBoost.holdRocket();
        boolean attached = GrimBoost.rocketAttached();
        if (attached) GrimBoost.requestVelocity(want);
        int life = GrimBoost.rocketLifeLeft();
        Runnable fire = null;
        if (rocketTimer <= 0 && (!attached || life >= 0 && life <= 3)) {
            rocketTimer = 8;
            fire = GrimBoost::fireRocket;
        }
        GrimBoost.face(r[0], r[1], RotationPriority.ANTI_MACE, fire);
    }

    @EventHandler
    private void onRender(Events.Render3D e) {
        if (threat == null) return;
        Vec3d p = threat.getLerpedPos(e.tickDelta);
        Box b = threat.getBoundingBox().offset(p.subtract(threat.getEntityPos()));
        Render3D.box(b, color.argb(), color.withAlpha(255), 2f);
    }
}
