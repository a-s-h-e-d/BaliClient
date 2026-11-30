package dev.bali.module.combat;

import dev.bali.Bali;
import dev.bali.event.EventHandler;
import dev.bali.event.events.Events;
import dev.bali.manager.RotationPriority;
import dev.bali.module.Category;
import dev.bali.module.Module;
import dev.bali.module.client.Recorder;
import dev.bali.setting.BoolSetting;
import dev.bali.setting.ColorSetting;
import dev.bali.setting.EnumSetting;
import dev.bali.setting.NumberSetting;
import dev.bali.util.DamageUtil;
import dev.bali.util.EntityUtil;
import dev.bali.util.FlightGuard;
import dev.bali.util.GrimBoost;
import dev.bali.util.GrimTick;
import dev.bali.util.InvUtil;
import dev.bali.util.Latency;
import dev.bali.util.MaceUtil;
import dev.bali.util.Render3D;
import dev.bali.util.RotationUtil;
import dev.bali.util.TargetTrack;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.s2c.play.PlayerPositionLookS2CPacket;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.util.Hand;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.Locale;

public final class ElytraAura extends Module {
    public enum Targets { Players, All }
    public enum Weapon { Auto, Sword, Axe }
    public enum Style { Sword, Crystal }
    public enum Caution { Detected, Always, Off }
    private enum Phase { Idle, Launch, Follow, Exit }

    private final EnumSetting<Targets> targets = mode("Targets", Targets.Players, "Who to chase");
    private final NumberSetting targetRange = number("Target Range", 48, 8, 128, 1, "Lock onto targets within this distance");
    private final BoolSetting airOnly = bool("Air Only", true, "Only chase targets that are in the air");
    private final NumberSetting distance = number("Distance", 2.2, 1, 3, 0.05, "How far beside the target to fly (blocks from its body)");
    private final NumberSetting height = number("Height", 0.4, -2, 3, 0.1, "Blocks above the target");
    private final EnumSetting<Caution> maceSafety = mode("Mace Safety", Caution.Detected,
        "Against a mace user (seen holding one, landing a smash, or diving in a chestplate) fight only from above, and when they are level or higher climb out of their dive reach and come back over the top. Always = treat everyone as one");
    private final NumberSetting climbSpeed = number("Climb Speed", 3.0, 1.7, 6, 0.1, "Mace Safety's top climb in blocks/tick (pitched-up glide lift plus the rocket, as ElytraMace's Fast Climb)").visibleWhen(() -> !maceSafety.is(Caution.Off));
    private final BoolSetting lagComp = bool("Lag Comp", true, "Move the spot forward along the target's flight as it speeds up, so the server (which has it further on) still takes the hit");
    private final NumberSetting reach = number("Reach", 3.0, 2, 3.5, 0.05, "Attack range to the hitbox (Grim allows 3.0)");
    private final NumberSetting cooldown = number("Cooldown", 0.93, 0.5, 1, 0.01, "Attack charge needed before hitting");
    private final EnumSetting<Weapon> weapon = mode("Weapon", Weapon.Auto, "Auto = sword, axe against a raised shield");
    private final NumberSetting speed = number("Speed", 34, 10, 34, 1, "Most rocket flight speed in blocks/s per axis (Grim's box allows 34)");
    private final NumberSetting rocketDelay = number("Rocket Delay", 6, 2, 40, 1, "Min ticks between rockets");
    private final BoolSetting autoTakeoff = bool("Auto Takeoff", true, "Jump and open the elytra from the ground");
    private final BoolSetting avoid = bool("Avoid Blocks", true, "Never fly into blocks (including air-placed obsidian)");
    private final NumberSetting crystalDistance = number("Crystal Distance", 4.0, 2, 6, 0.1, "Crystal style (ElytraPvPBot): how far out to hover");
    private final NumberSetting crystalHeight = number("Crystal Height", 2.5, 0, 5, 0.1, "Crystal style (ElytraPvPBot): how far above");
    private final BoolSetting render = bool("Render", true, "Highlight the target and the formation spot");
    private final ColorSetting color = color("Color", 0x60FF8030, "Target highlight");

    private Phase phase = Phase.Idle;
    private LivingEntity target, forced;
    private final TargetTrack track = new TargetTrack();
    private Style style = Style.Sword;
    private int rocketTimer, phaseTicks, ticksSinceRocket = 1000, hits, swings;
    private volatile int setbackPause;
    private boolean jumpDown, holdingJump, avoiding;
    private double side = 1;
    private Vec3d goal, steerPrev;
    private float exitYaw, exitPitch;
    private int logTick;

    public ElytraAura() {
        super("ElytraAura", "Flies right beside a flying target and hits it whenever the sword is charged", Category.COMBAT);
    }

    @Override
    public String getInfo() {
        String name = target instanceof PlayerEntity p ? p.getGameProfile().name() : target != null ? target.getName().getString() : null;
        return name == null ? phase.name() : phase.name() + " " + name;
    }

    public boolean busy() { return isEnabled() && phase != Phase.Idle; }

    public boolean ownsChestSlot() { return isEnabled(); }

    public LivingEntity target() { return isEnabled() ? target : null; }

    public int hits() { return hits; }

    public void setForcedTarget(LivingEntity t) { forced = t; }

    public void setStyle(Style s) { style = s == null ? Style.Sword : s; }

    public void setCaution(Caution c) { cautionOverride = c; }

    private Caution cautionOverride;
    private boolean roofLogged;

    private static double headroom(LivingEntity t, double max) {
        Box box = t.getBoundingBox().contract(0.05, 0, 0.05);
        Vec3d dir = new Vec3d(0, Math.signum(max), 0);
        Box start = max > 0 ? new Box(box.minX, box.maxY, box.minZ, box.maxX, box.maxY + 0.6, box.maxZ)
            : new Box(box.minX, box.minY - 0.6, box.minZ, box.maxX, box.minY, box.maxZ);
        return FlightGuard.freeDistance(start, dir, Math.abs(max));
    }
    private boolean cautionLogged;

    private boolean maceCaution() {
        Caution c = cautionOverride != null ? cautionOverride : maceSafety.get();
        boolean on = c == Caution.Always || c == Caution.Detected && target instanceof PlayerEntity p
            && dev.bali.util.MaceWatch.recentMaceUser(p, 90_000, 5 * 60_000);
        if (on != cautionLogged) {
            cautionLogged = on;
            if (on) Recorder.log("EAURA", "mace safety on vs " + target.getName().getString() + ": "
                + (c == Caution.Always ? "Always" : target instanceof PlayerEntity p ? String.valueOf(dev.bali.util.MaceWatch.reason(p)) : "?"));
            else Recorder.log("EAURA", "mace safety off (no recent mace evidence)");
        }
        return on;
    }

    public boolean climbingOut() { return isEnabled() && climbingOut; }

    @Override
    protected void onEnable() {
        climbingOut = false;
        climbYaw = Float.NaN;
        phase = Phase.Idle;
        target = null;
        track.clear();
        steerPrev = null;
        goal = null;
        hits = swings = 0;
    }

    @Override
    protected void onDisable() {
        releaseJump();
        target = null;
        phase = Phase.Idle;
        track.clear();
    }

    @EventHandler(priority = 60)
    private void onTick(Events.TickPre e) {
        if (nullCheck()) return;
        if (rocketTimer > 0) rocketTimer--;
        if (ticksSinceRocket < 1000) ticksSinceRocket++;
        phaseTicks++;
        if (mc.player.hasVehicle() || mc.player.isTouchingWater() || mc.player.getAbilities().flying) {
            releaseJump();
            return;
        }
        if (phase != Phase.Idle && mc.player.isGliding()) GrimBoost.holdRocket();

        LivingEntity before = target;
        target = pickTarget();
        track.update(target);
        if (target != before && target != null) {
            Recorder.log("EAURA", String.format(Locale.ROOT, "target -> %s (%.1f away)", target.getName().getString(), mc.player.distanceTo(target)));
        }
        if (Bali.MODULES.get(AntiMace.class).diveThreat() != null) {
            releaseJump();
            return;
        }
        if (target == null) {
            if (phase == Phase.Follow && mc.player.isGliding()) setPhase(Phase.Exit, "target lost");
            else if (phase != Phase.Exit) {
                releaseJump();
                setPhase(Phase.Idle, null);
                return;
            }
        } else if (phase == Phase.Idle || phase == Phase.Exit) {
            setPhase(mc.player.isGliding() ? Phase.Follow : Phase.Launch, null);
        }

        switch (phase) {
            case Launch -> launch();
            case Follow -> follow();
            case Exit -> exit();
            default -> {}
        }
    }

    private LivingEntity pickTarget() {
        double maxSq = targetRange.getD() * targetRange.getD();
        if (forced != null && valid(forced, maxSq * 2)) return forced;
        if (target != null && valid(target, maxSq * 1.5)) return target;
        LivingEntity best = null;
        double bestSq = maxSq;
        for (Entity ent : mc.world.getEntities()) {
            if (!(ent instanceof LivingEntity l) || !valid(l, maxSq)) continue;
            EntityUtil.Kind kind = EntityUtil.kind(ent);
            if (kind != EntityUtil.Kind.PLAYER && (targets.is(Targets.Players) || kind == EntityUtil.Kind.OTHER)) continue;
            double d = mc.player.squaredDistanceTo(ent);
            if (d < bestSq) {
                bestSq = d;
                best = l;
            }
        }
        return best;
    }

    private boolean valid(LivingEntity l, double maxSq) {
        if (l == null || l.isRemoved() || !EntityUtil.isAliveTarget(l) || EntityUtil.isFriend(l)) return false;
        if (airOnly.on() && l.isOnGround() && l != forced) return false;
        return mc.player.squaredDistanceTo(l) <= maxSq;
    }

    private void launch() {
        if (!MaceUtil.wearingElytra()) {
            releaseJump();
            dev.bali.util.ClickGate.hold();
            if (!dev.bali.util.ClickGate.ready()) return;
            MaceUtil.equipChest(MaceUtil.findElytra());
            return;
        }
        if (mc.player.isGliding()) {
            releaseJump();
            setPhase(Phase.Follow, null);
            follow();
            return;
        }
        if (mc.player.isOnGround()) {
            if (autoTakeoff.on()) setJump(true);
            else releaseJump();
        } else if (mc.player.getVelocity().y < 0.1 && !mc.world.isSpaceEmpty(mc.player, mc.player.getBoundingBox().offset(0, -0.3, 0))) {
            releaseJump();
        } else {
            setJump(!jumpDown);
        }
    }

    private void follow() {
        releaseJump();
        if (!mc.player.isGliding()) {
            setPhase(Phase.Launch, "not gliding");
            return;
        }
        if (setbackPause > 0) return;
        holdWeapon();

        Vec3d pos = mc.player.getEntityPos();
        Vec3d eye = mc.player.getEyePos();
        Vec3d tpos = target.getEntityPos();
        Vec3d tv = track.velocityAt(0);
        double tSpeed = tv.horizontalLength();
        double lag = Latency.viewLagTicks();
        boolean crystal = style == Style.Crystal;
        double dist = crystal ? crystalDistance.getD() : distance.getD();
        double up = crystal ? crystalHeight.getD() : height.getD();

        double headroom = headroom(target, 8);
        boolean roofed = headroom < (crystal ? crystalHeight.getD() + 1 : TOP_CLEAR + 1.2);
        if (roofed != roofLogged) {
            roofLogged = roofed;
            Recorder.log("EAURA", roofed ? String.format(Locale.ROOT, "roof %.1f over %s: fighting from beside/below", headroom, target.getName().getString())
                : "open sky over the target again");
        }
        if (roofed) {
            if (crystal) {
                up = headroom(target, -6) >= crystalHeight.getD() + 1 ? -crystalHeight.getD() : 0;
            } else {
                up = Math.min(up, headroom - 0.8);
            }
        }
        boolean caution = maceCaution() && !roofed;
        double above = pos.y - Math.max(tpos.y, track.predict(lag).y);
        if (caution) {
            boolean was = climbingOut;
            climbingOut = climbingOut ? above < TOP_CLEAR || track.velocity().y > 0.4 : above < TOP_DANGER;
            if (climbingOut != was) Recorder.log("EAURA", climbingOut
                ? String.format(Locale.ROOT, "mace safety: %s is %.1f above us, climbing out of reach", target.getName().getString(), -above)
                : String.format(Locale.ROOT, "mace safety: %.1f above %s, back in from the top", above, target.getName().getString()));
            if (climbingOut) {
                climbOut(pos);
                return;
            }
            up = Math.max(up, TOP_HEIGHT);
            if (!crystal) dist = Math.min(dist, TOP_BESIDE);
        } else {
            climbingOut = false;
        }
        climbYaw = Float.NaN;

        double lead = 0;
        if (lagComp.on() && !crystal && tSpeed > 0.15) lead = MathHelper.clamp(lag * tSpeed - 4.0, 0, dist * 0.9);
        double leadTicks = tSpeed > 0.15 ? lead / tSpeed : 0;
        Vec3d anchor = track.predict(1 + leadTicks);
        Vec3d heading = track.velocityAt(1 + leadTicks);
        double hs = heading.horizontalLength();

        Vec3d rel = new Vec3d(pos.x - tpos.x, 0, pos.z - tpos.z);
        Vec3d sideDir;
        if (tSpeed > 0.15 && hs > 1e-3) {
            Vec3d fwd = new Vec3d(heading.x / hs, 0, heading.z / hs);
            if (Math.abs(track.turnRate()) > 0.05) {
                side = Math.signum(track.turnRate());
            } else {
                double cross = fwd.x * rel.z - fwd.z * rel.x;
                if (Math.abs(cross) > 0.5) side = Math.signum(cross);
            }
            sideDir = new Vec3d(-fwd.z * side, 0, fwd.x * side);
        } else {
            sideDir = rel.lengthSquared() > 0.04 ? rel.normalize() : Vec3d.fromPolar(0, mc.player.getYaw() + 90);
        }
        double beside = Math.sqrt(Math.max(0.8 * 0.8, dist * dist - lead * lead));
        goal = anchor.add(sideDir.multiply(beside + 0.3)).add(0, up, 0);
        goal = new Vec3d(goal.x, Math.min(goal.y, maxY()), goal.z);

        Vec3d tvNext = track.velocityAt(1);
        Vec3d delta = goal.subtract(pos);
        Vec3d want = tvNext.add(delta.subtract(tvNext).multiply(0.5));
        double cap = speed.getD() / 20;
        double axis = Math.max(Math.abs(want.x), Math.max(Math.abs(want.y), Math.abs(want.z)));
        if (axis > cap) want = want.multiply(cap / axis);
        if (avoid.on()) want = steer(want, Math.max(2, delta.length()));

        boolean rocket = GrimBoost.rocketAttached();
        int life = GrimBoost.rocketLifeLeft();
        Vec3d step = rocket ? want : mc.player.getVelocity();
        Vec3d eyeAfter = eye.add(step);
        Box seen = track.boxAt(0.5);
        Box real = track.boxAt(lag);
        double dSeen = eyeAfter.distanceTo(RotationUtil.closestPoint(seen, eyeAfter));
        double dReal = eyeAfter.distanceTo(RotationUtil.closestPoint(real, eyeAfter));
        boolean charged = mc.player.getAttackCooldownProgress(0.5f) >= cooldown.getF();
        boolean crystalWork = Bali.MODULES.get(AirCrystal.class).engaged();
        boolean hit = charged && !crystalWork && holdingWeapon() && dSeen <= reach.getD() - 0.25 && dReal <= SERVER_REACH - 0.6
            && !GrimTick.otherClicked() && !Bali.MODULES.get(AutoCrystal.class).busy()
            && (!caution || above >= SAFE_SWING);

        if (Recorder.active() && ++logTick % 10 == 0) {
            Recorder.log("EAURA", String.format(Locale.ROOT, "follow %s %.0f b/s lag %.1ft lead %.1f | gap to spot %.2f, seen %.2f real %.2f charged=%b rocket=%b life=%d",
                style, tSpeed * 20, lag, lead, delta.length(), dSeen, dReal, charged, rocket, life));
        }

        Runnable fire = null;
        if (!hit && setbackPause == 0) {
            if (!rocket && rocketTimer <= 0) fire = this::fireRocket;
            else if (rocket && life >= 0 && life <= 2 && ticksSinceRocket > 6) {
                rocketTimer = 0;
                fire = this::fireRocket;
            }
        }

        if (hit) want = new Vec3d(want.x, Math.min(want.y, -0.1), want.z);
        if (rocket) GrimBoost.requestVelocity(want);
        if (hit) {
            if (mc.player.isSprinting()) mc.player.setSprinting(false);
            Vec3d aim = seen.getCenter();
            float[] r = RotationUtil.rotationsTo(eyeAfter, aim);
            LivingEntity t = target;
            GrimBoost.face(r[0], r[1], RotationPriority.ELYTRA_AURA_HIT, () -> attack(t));
            return;
        }
        float yaw, pitch;
        if (rocket) {
            float[] r = want.lengthSquared() > 0.01 ? GrimBoost.lookAlong(want) : RotationUtil.rotationsTo(eye, target.getBoundingBox().getCenter());
            yaw = r[0];
            pitch = r[1];
        } else {
            yaw = RotationUtil.rotationsTo(pos, goal)[0];
            pitch = GrimBoost.glidePitch(mc.player.getVelocity(), yaw, MathHelper.clamp(delta.y / 10, -0.5, 0.1));
            float[] safe = avoid.on() ? FlightGuard.safeGlide(yaw, pitch, 12) : null;
            if (safe != null) {
                yaw = safe[0];
                pitch = safe[1];
                if (rocketTimer > 0 && rocketDelay.getI() - rocketTimer >= 4) rocketTimer = 0;
                if (fire == null && rocketTimer <= 0) fire = this::fireRocket;
            }
        }
        if (fire != null || ticksSinceRocket <= 4) {
            float[] r = rocketLook(yaw, pitch);
            yaw = r[0];
            pitch = r[1];
        }
        GrimBoost.face(yaw, pitch, RotationPriority.ELYTRA_AURA, fire);
    }

    private void attack(LivingEntity t) {
        if (!t.isAlive() || GrimTick.otherClicked()) return;
        Vec3d eye = mc.player.getEyePos();
        double ray = RotationUtil.rayBox(eye, Bali.ROTATIONS.serverYaw(), Bali.ROTATIONS.serverPitch(), t.getBoundingBox().expand(0.05));
        if (ray < 0 || ray > reach.getD() - 0.05) return;
        mc.interactionManager.attackEntity(mc.player, t);
        mc.player.swingHand(Hand.MAIN_HAND);
        GrimTick.markOther();
        hits++;
        if (Recorder.active()) {
            Box real = track.boxAt(Latency.viewLagTicks());
            Recorder.log("EAURA", String.format(Locale.ROOT, "HIT #%d seen %.2f real(est) %.2f fall=%.2f sprint=%b target %.0f b/s",
                hits, ray, eye.distanceTo(RotationUtil.closestPoint(real, eye)), mc.player.fallDistance, mc.player.isSprinting(), track.velocity().horizontalLength() * 20));
        }
    }

    private static final double TOP_DANGER = 1.5, TOP_CLEAR = 3.0;
    private static final double TOP_HEIGHT = 2.2, TOP_BESIDE = 1.2;
    private static final double SAFE_SWING = 0.5;
    private static final double KITE_RANGE = 16;
    private static final float CLIMB_PITCH = -60, CLIMB_TURN = 20;
    private static final double CLIMB_SIDEWAYS = 1.6;
    private boolean climbingOut;
    private float climbYaw = Float.NaN;

    private void climbOut(Vec3d pos) {
        Vec3d c = track.predict(Latency.viewLagTicks());
        Vec3d out = new Vec3d(pos.x - c.x, 0, pos.z - c.z);
        double r = out.length();
        if (Float.isNaN(climbYaw)) {
            Vec3d v = mc.player.getVelocity();
            climbYaw = v.horizontalLengthSquared() > 0.01 ? GrimBoost.lookAlong(v)[0] : mc.player.getYaw();
        }
        Vec3d o = r < 0.3 ? Vec3d.fromPolar(0, climbYaw) : out.multiply(1 / r);
        boolean kite = pos.distanceTo(c) < KITE_RANGE;
        if (kiteHit(pos)) return;

        boolean rocket = GrimBoost.rocketAttached();
        int life = GrimBoost.rocketLifeLeft();
        Runnable fire = null;
        if (setbackPause == 0 && (!rocket ? rocketTimer <= 0 : life >= 0 && life <= 3 && ticksSinceRocket > 6)) {
            rocketTimer = 0;
            fire = this::fireRocket;
        }
        float yaw, pitch;
        Vec3d want;
        if (kite) {
            double cap = speed.getD() / 20;
            double k = cap / Math.max(Math.abs(o.x), Math.abs(o.z));
            want = new Vec3d(o.x * k, cap, o.z * k);
            float[] rr = GrimBoost.lookAlong(want);
            yaw = rr[0];
            pitch = rr[1];
            climbYaw = yaw;
        } else {
            Vec3d dir = new Vec3d(-o.z * side, 0, o.x * side).add(o.multiply(r < KITE_RANGE + 2 ? 0.4 : 0)).normalize();
            float wantYaw = (float) Math.toDegrees(Math.atan2(-dir.x, dir.z));
            climbYaw += MathHelper.clamp(MathHelper.wrapDegrees(wantYaw - climbYaw), -CLIMB_TURN, CLIMB_TURN);
            double goalUp = c.y + TOP_CLEAR + 1 - pos.y;
            Vec3d h = Vec3d.fromPolar(0, climbYaw).multiply(CLIMB_SIDEWAYS);
            want = new Vec3d(h.x, Math.min(climbSpeed.getD(), Math.max(0.6, goalUp / 3)), h.z);
            yaw = climbYaw;
            pitch = CLIMB_PITCH;
        }
        if (rocket && setbackPause == 0) {
            if (avoid.on()) {
                Vec3d got = steerFlat(want, 20);
                if (got != want) {
                    float[] rr = GrimBoost.lookAlong(got);
                    yaw = rr[0];
                    pitch = rr[1];
                    want = got;
                }
            }
            GrimBoost.requestVelocity(want);
        } else {
            float[] safe = avoid.on() ? FlightGuard.safeGlide(yaw, pitch, 12) : null;
            if (safe != null) {
                yaw = safe[0];
                pitch = safe[1];
            }
        }
        if (fire != null || ticksSinceRocket <= 4) {
            float[] rr = rocketLook(yaw, pitch);
            yaw = rr[0];
            pitch = rr[1];
        }
        goal = pos.add(want.multiply(4));
        if (Recorder.active() && ++logTick % 10 == 0) {
            Recorder.log("EAURA", String.format(Locale.ROOT, "mace safety %s: %.1f out, %.1f %s them (real, est), vy %.2f rocket=%b",
                kite ? "kiting" : "climbing", r, Math.abs(pos.y - c.y), pos.y >= c.y ? "above" : "below", mc.player.getVelocity().y, rocket));
        }
        GrimBoost.face(yaw, pitch, RotationPriority.ELYTRA_AURA, fire);
    }

    private boolean kiteHit(Vec3d pos) {
        if (!holdingWeapon() || mc.player.getAttackCooldownProgress(0.5f) < cooldown.getF() || GrimTick.otherClicked()) return false;
        if (Bali.MODULES.get(AirCrystal.class).engaged()) return false;
        if (!GrimBoost.rocketAttached() || setbackPause > 0) return false;
        double lag = Latency.viewLagTicks();
        if (pos.y - Math.max(target.getY(), track.predict(lag).y) < SAFE_SWING) return false;
        Vec3d v = mc.player.getVelocity();
        Vec3d step = new Vec3d(v.x, Math.min(v.y, -0.1), v.z);
        Vec3d eyeAfter = mc.player.getEyePos().add(step);
        Box seen = track.boxAt(0.5), real = track.boxAt(lag);
        if (eyeAfter.distanceTo(RotationUtil.closestPoint(seen, eyeAfter)) > reach.getD() - 0.25) return false;
        if (eyeAfter.distanceTo(RotationUtil.closestPoint(real, eyeAfter)) > SERVER_REACH - 0.6) return false;
        if (mc.player.isSprinting()) mc.player.setSprinting(false);
        GrimBoost.requestVelocity(step);
        float[] r = RotationUtil.rotationsTo(eyeAfter, seen.getCenter());
        LivingEntity t = target;
        GrimBoost.face(r[0], r[1], RotationPriority.ELYTRA_AURA_HIT, () -> attack(t));
        return true;
    }

    private static final double SERVER_REACH = 6.0;

    private void exit() {
        releaseJump();
        if (!mc.player.isGliding()) {
            setPhase(Phase.Idle, null);
            return;
        }
        boolean silent = Bali.MODULES.get(dev.bali.module.client.Rotations.class).moveFix.on();
        if (silent && (Math.abs(MathHelper.wrapDegrees(mc.player.getYaw() - exitYaw)) > 3 || Math.abs(mc.player.getPitch() - exitPitch) > 3)) {
            setPhase(Phase.Idle, "you took the glide back");
            return;
        }
        Vec3d v = mc.player.getVelocity();
        boolean burning = GrimBoost.rocketAttached() || ticksSinceRocket <= 4;
        if (phaseTicks >= 4 && v.y > -0.3 && !burning && (!silent || FlightGuard.glideHurtTick(mc.player.getYaw(), mc.player.getPitch(), 100) < 0)) {
            setPhase(Phase.Idle, "pulled out");
            return;
        }
        float yaw = v.horizontalLengthSquared() > 0.01 ? GrimBoost.lookAlong(v)[0] : mc.player.getYaw();
        if (GrimBoost.rocketAttached() && setbackPause == 0) {
            Vec3d want = Vec3d.fromPolar(0, yaw).multiply(Math.max(0.8, v.horizontalLength())).add(0, v.y < -0.3 ? 0.6 : 0.15, 0);
            if (avoid.on()) want = steer(want, 20);
            GrimBoost.requestVelocity(want);
            float[] r = GrimBoost.lookAlong(want);
            GrimBoost.face(r[0], r[1], RotationPriority.ELYTRA_AURA, null);
            return;
        }
        float pitch = GrimBoost.glidePitch(v, yaw, v.y < -0.3 ? 0.1 : 0);
        float[] safe = avoid.on() ? FlightGuard.safeGlide(yaw, pitch, 20) : null;
        if (safe != null) {
            yaw = safe[0];
            pitch = safe[1];
        }
        GrimBoost.face(yaw, pitch, RotationPriority.ELYTRA_AURA, null);
    }

    private Vec3d steer(Vec3d want, double distToGoal) {
        double look = Math.min(MathHelper.clamp(want.length() * 8, 1.5, 14), distToGoal + 1.5);
        Vec3d got = FlightGuard.steer(want, look, true, steerPrev);
        if (got != want) {
            if (!avoiding) Recorder.log("EAURA", String.format(Locale.ROOT, "avoid: blocked ahead, steering (%.2f %.2f %.2f) -> (%.2f %.2f %.2f)",
                want.x, want.y, want.z, got.x, got.y, got.z));
            avoiding = true;
            steerPrev = got;
        } else {
            avoiding = false;
            steerPrev = null;
        }
        return got;
    }

    private Vec3d steerFlat(Vec3d want, double distToGoal) {
        double look = Math.min(MathHelper.clamp(want.length() * 8, 1.5, 14), distToGoal + 1.5);
        Vec3d got = FlightGuard.steer(want, look, false, steerPrev);
        steerPrev = got != want ? got : null;
        return got;
    }

    private float[] rocketLook(float yaw, float pitch) {
        if (!avoid.on()) return new float[]{yaw, pitch};
        Vec3d look = Vec3d.fromPolar(pitch, yaw);
        if (FlightGuard.clear(mc.player.getBoundingBox(), look, 5)) return new float[]{yaw, pitch};
        return GrimBoost.lookAlong(FlightGuard.steer(look.multiply(1.7), 5, true, null));
    }

    private void fireRocket() {
        if (rocketTimer > 0) return;
        if (GrimBoost.fireRocket()) {
            rocketTimer = rocketDelay.getI();
            ticksSinceRocket = 0;
        }
    }

    private void holdWeapon() {
        ItemStack held = mc.player.getMainHandStack();
        boolean wantAxe = weapon.is(Weapon.Axe) || weapon.is(Weapon.Auto) && target instanceof PlayerEntity p && p.isBlocking();
        if (wantAxe ? held.isIn(ItemTags.AXES) : held.isIn(ItemTags.SWORDS)) return;
        int slot = bestSlot(wantAxe);
        if (slot == -1) slot = bestSlot(!wantAxe);
        if (slot != -1 && slot != InvUtil.selected()) InvUtil.select(slot);
    }

    private boolean holdingWeapon() {
        ItemStack s = mc.player.getMainHandStack();
        return s.isIn(ItemTags.SWORDS) || s.isIn(ItemTags.AXES);
    }

    private int bestSlot(boolean axe) {
        int best = -1;
        double bestScore = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (!(axe ? s.isIn(ItemTags.AXES) : s.isIn(ItemTags.SWORDS))) continue;
            double score = DamageUtil.enchantLevel(s, net.minecraft.enchantment.Enchantments.SHARPNESS) * 10_000 + s.getMaxDamage();
            if (score > bestScore) {
                bestScore = score;
                best = i;
            }
        }
        return best;
    }

    private double maxY() {
        return mc.world.getDimension().hasCeiling() && mc.player.getY() < 127 ? 120 : 1000;
    }

    private void setPhase(Phase p, String why) {
        if (why != null) Recorder.log("EAURA", phase + " -> " + p + ": " + why);
        if (p == Phase.Exit && phase != Phase.Exit && mc.player != null) {
            exitYaw = mc.player.getYaw();
            exitPitch = mc.player.getPitch();
        }
        if (p != phase) phaseTicks = 0;
        phase = p;
    }

    @EventHandler
    private void onReceive(Events.PacketReceive e) {
        if (e.packet instanceof PlayerPositionLookS2CPacket) {
            setbackPause = 10;
            Recorder.log("EAURA", "setback in phase " + phase);
        }
    }

    @EventHandler
    private void onTickPost(Events.TickPost e) {
        if (setbackPause > 0) setbackPause--;
    }

    private void setJump(boolean down) {
        mc.options.jumpKey.setPressed(down);
        jumpDown = down;
        holdingJump = true;
    }

    private void releaseJump() {
        if (!holdingJump) return;
        holdingJump = false;
        jumpDown = false;
        if (mc.options != null) mc.options.jumpKey.setPressed(false);
    }

    @EventHandler
    private void onRender(Events.Render3D e) {
        if (!render.on() || target == null) return;
        Vec3d p = target.getLerpedPos(e.tickDelta);
        Box b = target.getBoundingBox().offset(p.subtract(target.getEntityPos()));
        Render3D.box(b, color.argb(), color.withAlpha(255), 1.5f);
        if (goal != null && phase == Phase.Follow) {
            Render3D.box(new Box(goal.add(-0.2, 0, -0.2), goal.add(0.2, 0.4, 0.2)), color.argb(), color.withAlpha(255), 1f);
        }
    }
}
