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
import dev.bali.setting.EnumSetting;
import dev.bali.setting.NumberSetting;
import dev.bali.util.DamageUtil;
import dev.bali.util.EntityUtil;
import dev.bali.util.FlightGuard;
import dev.bali.util.GrimBoost;
import dev.bali.util.InvUtil;
import dev.bali.util.MaceUtil;
import dev.bali.util.Render3D;
import dev.bali.util.RotationUtil;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.network.packet.s2c.play.PlayerPositionLookS2CPacket;
import net.minecraft.util.Hand;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.Locale;

public final class ElytraMace extends Module {
    public enum Targets { Players, All }
    public enum DiveStyle { Auto, Over, Tail }
    private enum Phase { Idle, Launch, Approach, Dive, Strike, Recover, Exit }

    private final EnumSetting<Targets> targets = mode("Targets", Targets.Players, "Who to hunt");
    private final NumberSetting targetRange = number("Target Range", 64, 8, 160, 1, "Lock onto targets within this distance");
    private final EnumSetting<DiveStyle> diveStyle = mode("Dive Style", DiveStyle.Over, "Over = climb Height above and dive down; Tail = fly with the target, behind and above it, then a short shallow dive (more hits, smaller ones); Auto = Tail on targets faster than 31 b/s, Over otherwise");
    private final NumberSetting height = number("Height", 20, 6, 60, 1, "Blocks above the target to dive from; higher = more damage, slower cycle").visibleWhen(() -> !diveStyle.is(DiveStyle.Tail));
    private final NumberSetting tailHeight = number("Tail Height", 9, 4, 20, 0.5, "Tail: blocks above the target to tail it from (the fall the smash gets)").visibleWhen(() -> !diveStyle.is(DiveStyle.Over));
    private final NumberSetting tailBack = number("Tail Back", 8, 2, 20, 0.5, "Tail: blocks behind the target, along its flight").visibleWhen(() -> !diveStyle.is(DiveStyle.Over));
    private final NumberSetting speed = number("Speed", 34, 10, 34, 1, "Rocket flight speed in blocks/s (Grim's box allows 34 per axis)");
    private final NumberSetting reach = number("Reach", 3.0, 2, 3.5, 0.05, "Attack range to the hitbox (Grim allows 3.0)");
    private final NumberSetting swapLead = number("Swap Lead", 3, 1, 8, 1, "Swap to the chestplate when the predicted hit lands at most this many ticks later (at least Hit Delay); raise for laggy connections");
    private final NumberSetting hitDelay = number("Hit Delay", 2, 1, 6, 1, "Ticks after the swap before hitting, so the server has stopped gliding");
    private final BoolSetting crits = bool("Crits", true, "Hover until the hit will be a full-charge crit: the whole smash x1.5");
    private final NumberSetting rocketDelay = number("Rocket Delay", 10, 2, 40, 1, "Min ticks between rockets");
    private final BoolSetting autoTakeoff = bool("Auto Takeoff", true, "Jump and open the elytra from the ground");
    private final BoolSetting avoid = bool("Avoid Blocks", true, "Never fly or dive into blocks: steer around them, only dive on a clear path, bail out of a strike that would hit the ground");
    private final BoolSetting fastClimb = bool("Fast Climb", true, "Climb pitched up with sideways speed: the glide's lift adds to the rocket, beyond the rocket's 1.7 b/t, inside what Grim's firework check accepts (an elytra-mace player out-climbed us this way on 2b2t)");
    private final NumberSetting climbSpeed = number("Climb Speed", 3.0, 1.7, 6, 0.1, "Fast Climb's top vertical speed in blocks/tick (a rocket alone: 1.7; seen on 2b2t: 2.75)").visibleWhen(() -> fastClimb.on());
    private final BoolSetting bailRocket = bool("Bail Rocket", true, "Avoid Blocks: fire a fresh rocket just before the swap if the attached one would burn out mid-strike, so a dodged strike can still brake (about +1 rocket per dive with flight duration 1 rockets)");
    private final BoolSetting keepClear = bool("Keep Clear", true, "Hunting a known mace user: keep out of its dive range around where it really is (we see it ~4 ticks late), wider the faster it flies. Fewer smashes taken, fewer dives of your own");
    private final BoolSetting render = bool("Render", true, "Highlight the target and dive point");
    private final ColorSetting color = color("Color", 0x60A040FF, "Target highlight");

    private Phase phase = Phase.Idle;
    private LivingEntity target;
    private int rocketTimer, phaseTicks, hits;
    private volatile int setbackPause;
    private boolean swapped, jumpDown, holdingJump;
    private boolean bailAfterHit;
    private double diveHeight = 20;
    private static final double MIN_DIVE = 8;
    private static final double SAFE_RADIUS = 10, SAFE_ABOVE = 2;
    private boolean climbingOut;
    private float exitYaw, exitPitch;
    private int ticksSinceRocket = 1000;
    private double diveStartY;
    private Vec3d divePoint;
    private boolean restoreChestplate;
    private Entity tracked;
    private Vec3d serverPosLast;
    private int serverPosAge;
    private Vec3d trackedPrev, trackedVel = Vec3d.ZERO;
    private double turnRate;
    private final java.util.ArrayDeque<Vec3d> trackedPath = new java.util.ArrayDeque<>();
    private static final int TURN_SPAN = 4;
    private static final double MAX_TURN = Math.toRadians(18), MAX_ARC = Math.PI;
    private Vec3d strikeVel;
    private Vec3d steerPrev, diveOffset = Vec3d.ZERO;
    private int offsetCheck;
    private boolean avoiding, covered, holdSwapLogged;

    public ElytraMace() {
        super("ElytraMace", "Elytra dive-bombs the target with a mace and a timed chestplate swap", Category.COMBAT);
    }

    @Override
    public String getInfo() {
        String name = target instanceof PlayerEntity p ? p.getGameProfile().name() : target != null ? target.getName().getString() : null;
        return name == null ? phase.name() : phase.name() + " " + name;
    }

    public boolean ownsChestSlot() { return isEnabled(); }

    public int hits() { return hits; }

    public boolean busy() { return isEnabled() && phase != Phase.Idle; }

    public boolean striking() { return isEnabled() && phase == Phase.Strike; }

    public boolean committed() {
        return isEnabled() && (phase == Phase.Dive || phase == Phase.Strike || phase == Phase.Recover || swapped);
    }

    private LivingEntity forced;

    public void setForcedTarget(LivingEntity t) { forced = t; }

    private PlayerEntity counter;
    private long counterUntil;

    @Override
    protected void onEnable() {
        phase = Phase.Idle;
        target = null;
        swapped = false;
        hits = 0;
        tracked = null;
        counter = null;
        steerPrev = null;
        strikeVel = null;
        turnRate = 0;
        trackedPath.clear();
        diveOffset = Vec3d.ZERO;
        offsetCheck = 0;
        avoiding = covered = holdSwapLogged = bailAfterHit = climbingOut = false;
        diveHeight = height.getD();
        restoreChestplate = !nullCheck() && mc.player.getEquippedStack(EquipmentSlot.CHEST).isIn(ItemTags.CHEST_ARMOR);
    }

    @Override
    protected void onDisable() {
        releaseJump();
        if (!nullCheck()) {
            boolean down = mc.player.isOnGround() || mc.player.isTouchingWater();
            if (!down) {
                if (!MaceUtil.wearingElytra()) Bali.EVENTS.subscribe(new ElytraBack());
                if (restoreChestplate) {
                    Bali.EVENTS.subscribe(new ChestRestore());
                    dev.bali.util.ChatUtil.info("ElytraMace: chestplate goes back on when you land");
                }
            } else if (restoreChestplate && MaceUtil.wearingElytra()) {
                Bali.EVENTS.subscribe(new ChestRestore());
            }
        }
        target = null;
        phase = Phase.Idle;
    }

    @EventHandler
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

        PlayerEntity threat = Bali.MODULES.get(AntiMace.class).threat();
        if (threat != null && threat != counter) {
            counter = threat;
            counterUntil = System.currentTimeMillis() + 10_000;
            Recorder.log("EMACE", "counter: " + threat.getGameProfile().name() + " is diving at us, hunting them next");
        }
        LivingEntity before = target;
        target = pickTarget();
        if (target != before && before != null && target != null && phase == Phase.Dive) setPhase(Phase.Approach, "switched target");
        if (target != before) {
            diveOffset = Vec3d.ZERO;
            offsetCheck = 0;
            covered = false;
            if (target != null) Recorder.log("EMACE", String.format(Locale.ROOT, "target -> %s (%.1f away)", target.getName().getString(), mc.player.distanceTo(target)));
        }
        trackTarget();
        styleSpeed = target == null ? 0 : styleSpeed * 0.9 + targetVelocity(target).horizontalLength() * 20 * 0.1;
        if (Bali.MODULES.get(AntiMace.class).diveThreat() != null && phase != Phase.Strike && !(phase == Phase.Recover && !mc.player.isOnGround())) {
            releaseJump();
            return;
        }
        if (target == null) {
            if (phase == Phase.Strike || swapped) setPhase(Phase.Recover, "target lost");
            else if ((phase == Phase.Dive || phase == Phase.Approach) && mc.player.isGliding()) {
                setPhase(Phase.Exit, "target lost, pulling out");
            } else if (phase != Phase.Recover && phase != Phase.Exit) {
                releaseJump();
                setPhase(Phase.Idle, null);
                return;
            }
        } else if (phase == Phase.Idle || phase == Phase.Exit) {
            setPhase(mc.player.isGliding() ? Phase.Approach : Phase.Launch, null);
        }

        switch (phase) {
            case Launch -> launch();
            case Approach -> approach();
            case Dive -> dive();
            case Strike -> strike();
            case Recover -> {
                if (bailAfterHit) {
                    bailAfterHit = false;
                    FlightGuard.Fall f = avoid.on() && !mc.player.isOnGround() ? FlightGuard.fall(30) : null;
                    if (f != null && f.impact() >= 0 && f.impact() <= 10 && f.fallAtImpact() > 3.5) {
                        emergencyRocket();
                        Recorder.log("EMACE", String.format(Locale.ROOT, "bail after the swing: ground in %d ticks (fall %.1f) if the server missed it", f.impact(), f.fallAtImpact()));
                        bailOut();
                        break;
                    }
                }
                recover();
            }
            case Exit -> exit();
            default -> {}
        }
    }

    private void exit() {
        releaseJump();
        Vec3d v = mc.player.getVelocity();
        if (!mc.player.isGliding()) {
            setPhase(Phase.Idle, null);
            return;
        }
        boolean silent = Bali.MODULES.get(dev.bali.module.client.Rotations.class).moveFix.on();
        if (silent && (Math.abs(MathHelper.wrapDegrees(mc.player.getYaw() - exitYaw)) > 3 || Math.abs(mc.player.getPitch() - exitPitch) > 3)) {
            setPhase(Phase.Idle, "you took the glide back");
            return;
        }
        boolean burning = GrimBoost.rocketAttached() || ticksSinceRocket <= 4;
        if (phaseTicks >= 4 && v.y > -0.3 && !burning && (!silent || FlightGuard.glideHurtTick(mc.player.getYaw(), mc.player.getPitch(), 100) < 0)) {
            setPhase(Phase.Idle, "pulled out");
            return;
        }
        float yaw = v.horizontalLengthSquared() > 0.01 ? GrimBoost.lookAlong(v)[0] : mc.player.getYaw();
        boolean climbOut = v.y < -0.3;
        if (GrimBoost.rocketAttached() && setbackPause == 0) {
            Vec3d want = Vec3d.fromPolar(0, yaw).multiply(speed.getD() / 20 * 0.7).add(0, climbOut ? 0.8 : 0.2, 0);
            if (avoid.on()) want = steer(want, 20);
            GrimBoost.requestVelocity(want);
            float[] r = GrimBoost.lookAlong(want);
            GrimBoost.face(r[0], r[1], RotationPriority.ELYTRA_MACE, null);
            return;
        }
        float pitch = GrimBoost.glidePitch(v, yaw, climbOut ? 0.1 : 0);
        float[] safe = avoid.on() ? FlightGuard.safeGlide(yaw, pitch, 20) : null;
        if (safe != null) {
            yaw = safe[0];
            pitch = safe[1];
        }
        boolean boost = climbOut || safe != null || v.horizontalLength() < 0.6;
        if (boost) emergencyRocket();
        Runnable fire = boost && needRocket(false) ? this::fireRocket : null;
        if (fire != null || ticksSinceRocket <= 4) {
            float[] r = rocketLook(yaw, pitch);
            yaw = r[0];
            pitch = r[1];
        }
        GrimBoost.face(yaw, pitch, RotationPriority.ELYTRA_MACE, fire);
    }

    private float[] rocketLook(float yaw, float pitch) {
        if (!avoid.on()) return new float[]{yaw, pitch};
        Vec3d look = Vec3d.fromPolar(pitch, yaw);
        if (FlightGuard.clear(mc.player.getBoundingBox(), look, 5)) return new float[]{yaw, pitch};
        Vec3d got = FlightGuard.steer(look.multiply(1.7), 5, true, null);
        float[] r = GrimBoost.lookAlong(got);
        Recorder.log("EMACE", String.format(Locale.ROOT, "avoid: rocket would push into a block at %.0f/%.0f, firing at %.0f/%.0f", yaw, pitch, r[0], r[1]));
        return r;
    }

    private void launch() {
        if (!MaceUtil.wearingElytra()) {
            releaseJump();
            if (!gate()) return;
            if (!MaceUtil.equipChest(MaceUtil.findElytra())) return;
            swapped = false;
            return;
        }
        if (mc.player.isGliding()) {
            releaseJump();
            setPhase(Phase.Approach, null);
            approach();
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

    private void approach() {
        releaseJump();
        if (!mc.player.isGliding()) {
            setPhase(Phase.Launch, "not gliding");
            return;
        }
        if (setbackPause > 0) return;
        holdMace();
        Vec3d pos = mc.player.getEntityPos();
        double s = speed.getD() / 20;
        boolean tail = tailing();
        Vec3d off = tail ? Vec3d.ZERO : diveOffset();
        Vec3d goal = tail ? tailSpot() : intercept(pos, new Vec3d(off.x, diveHeight, off.z), s);
        goal = new Vec3d(goal.x, Math.min(goal.y, maxY()), goal.z);
        Vec3d them = threatPos();
        double safeR = safeRadius();
        boolean below = target instanceof PlayerEntity && pos.y < them.y + SAFE_ABOVE;
        double up = goal.y - pos.y;
        boolean underThem = below && pos.y < them.y - 3
            && Math.hypot(pos.x - them.x, pos.z - them.z) < safeR - 1.5;
        climbing = fastClimb.on() && !underThem && (climbing ? up > 2 : up > 6);
        if (!climbing && below) {
            Vec3d out = new Vec3d(pos.x - them.x, 0, pos.z - them.z);
            double hd = out.length();
            if (hd < safeR) {
                if (hd < 0.5) out = Vec3d.fromPolar(0, mc.player.getYaw());
                out = out.normalize();
                boolean outFirst = pos.y < them.y - 3 && hd < safeR - 1.5;
                double gy = outFirst ? pos.y + 1 : Math.max(goal.y, them.y + (tail ? tailHeight.getD() : diveHeight));
                goal = new Vec3d(them.x + out.x * safeR, gy, them.z + out.z * safeR);
                if (!climbingOut) Recorder.log("EMACE", String.format(Locale.ROOT, "climbing outside %s's dive range (%.1f sideways, %.1f below%s; drawn %.1f out; range %.1f)",
                    target.getName().getString(), hd, them.y - pos.y, keepClear() ? " where it really is" : "", Math.hypot(pos.x - target.getX(), pos.z - target.getZ()), safeR));
                climbingOut = true;
            } else {
                climbingOut = false;
            }
        } else {
            climbingOut = false;
        }
        divePoint = goal;
        Vec3d diveHit = intercept(mc.player.getEyePos(), Vec3d.ZERO, s);
        double hDist = Math.hypot(diveHit.x - pos.x, diveHit.z - pos.z);

        double above = pos.y - target.getY();
        double diveTicks = Math.max(0, above - reach.getD()) / (speed.getD() / 20);
        boolean charged = !crits.on() || mc.player.getAttackCooldownProgress(0.5f + (float) diveTicks) > 0.92f;
        double lead = Math.max(Math.abs(diveHit.x - pos.x), Math.abs(diveHit.z - pos.z));
        boolean nearGround = !mc.world.isSpaceEmpty(target.getBoundingBox().offset(0, -2, 0));
        double maxLead = nearGround ? Math.max(3, (above - reach.getD()) * 0.5) : Math.max(4, above - reach.getD());
        boolean tailReady = tail && !climbingOut && pos.distanceTo(goal) < 3.5 && above >= tailHeight.getD() * 0.6;
        if ((tail ? tailReady : above >= diveHeight * 0.8 && lead <= maxLead) && charged && verticallySteady()
            && (!avoid.on() || strikePathClear(mc.player.getBoundingBox(), mc.player.getEyePos(), diveAim(), diveTargetBox()))) {
            diveStartY = pos.y;
            holdSwapLogged = false;
            setPhase(Phase.Dive, String.format(Locale.ROOT, "%s dive from %.1f above, %.1f out", tail ? "tail" : "over", above, hDist));
            dive();
            return;
        }

        if (climbing) {
            climbFlight(pos, goal, below);
            return;
        }
        trackClimb(false);
        Vec3d delta = goal.subtract(pos);
        boolean rocket = GrimBoost.rocketAttached();
        Runnable fire = needRocket(rocket) ? this::fireRocket : null;
        if (rocket) {
            double len = delta.length();
            double axis = Math.max(Math.abs(delta.x), Math.max(Math.abs(delta.y), Math.abs(delta.z)));
            Vec3d want = axis < 1e-3 ? Vec3d.ZERO : delta.multiply(Math.min(s, axis / 4) / axis);
            want = want.add(targetVelocity(target).multiply(Math.max(0, 1 - len / 8)));
            if (tail) {
                Vec3d tv = targetVelocity(target);
                want = tv.add(delta.subtract(tv).multiply(0.5));
                double ax = Math.max(Math.abs(want.x), Math.max(Math.abs(want.y), Math.abs(want.z)));
                if (ax > s) want = want.multiply(s / ax);
            }
            if (avoid.on()) want = steer(want, len);
            GrimBoost.requestVelocity(want);
            float[] r = want.lengthSquared() > 0.04 ? GrimBoost.lookAlong(want)
                : RotationUtil.rotationsTo(mc.player.getEyePos(), target.getBoundingBox().getCenter());
            GrimBoost.face(r[0], r[1], RotationPriority.ELYTRA_MACE, fire);
        } else {
            float yaw = RotationUtil.rotationsTo(pos, goal)[0];
            double wantVy = MathHelper.clamp(delta.y / 20, -0.5, 0);
            float pitch = GrimBoost.glidePitch(mc.player.getVelocity(), yaw, wantVy);
            float[] safe = avoid.on() ? FlightGuard.safeGlide(yaw, pitch, 12) : null;
            if (safe != null) {
                if (!avoiding) Recorder.log("EMACE", String.format(Locale.ROOT, "avoid: glide would hit a block, turning %.0f/%.0f -> %.0f/%.0f and rocketing",
                    yaw, pitch, safe[0], safe[1]));
                avoiding = true;
                yaw = safe[0];
                pitch = safe[1];
                emergencyRocket();
                fire = needRocket(false) ? this::fireRocket : null;
            }
            if (fire != null || ticksSinceRocket <= 4) {
                float[] r = rocketLook(yaw, pitch);
                yaw = r[0];
                pitch = r[1];
            }
            GrimBoost.face(yaw, pitch, RotationPriority.ELYTRA_MACE, fire);
        }
    }

    private void dive() {
        releaseJump();
        if (!mc.player.isGliding()) {
            setPhase(Phase.Launch, "stopped gliding mid-dive");
            return;
        }
        if (setbackPause > 0) return;
        holdMace();
        Vec3d eye = mc.player.getEyePos();
        Vec3d vel = mc.player.getVelocity();
        Box box = target.getBoundingBox();
        double dist = eye.distanceTo(RotationUtil.closestPoint(box, eye));
        double s = speed.getD() / 20;
        Vec3d aim = intercept(eye, new Vec3d(0, target.getHeight() * 0.7, 0), s, aimLead());
        divePoint = aim;
        Vec3d flyVel = aim.subtract(eye).multiply(1.0 / interceptTicks);
        Vec3d dir = flyVel.normalize();

        if (mc.player.isOnGround() || mc.player.getY() < target.getY() - 1) {
            setPhase(Phase.Recover, "passed the target in the dive");
            return;
        }
        if (phaseTicks > 3 && mc.player.getY() < target.getY() + 1.5) {
            offsetCheck = 0;
            setPhase(Phase.Approach, String.format(Locale.ROOT, "level with the target at %.1f without a strike window, climbing back | %s", dist, targetInfo()));
            approach();
            return;
        }
        if (avoid.on() && !strikePathClear(mc.player.getBoundingBox(), eye, aim, box.offset(aim.subtract(target.getEntityPos().add(0, target.getHeight() * 0.7, 0))))) {
            offsetCheck = 0;
            setPhase(Phase.Approach, String.format(Locale.ROOT, "dive path blocked %.1f from the target, pulling out", dist));
            approach();
            return;
        }

        Vec3d rel = vel.subtract(targetVelocity(target));
        Vec3d to = RotationUtil.closestPoint(box, eye).subtract(eye);
        double closing = to.lengthSquared() < 1e-6 ? 1 : Math.max(0.2, rel.dotProduct(to.normalize()));
        double ticksToReach = (dist - reach.getD()) / closing;

        boolean rocket = GrimBoost.rocketAttached();
        Runnable fire = needRocket(rocket) ? this::fireRocket : null;
        if (avoid.on() && bailRocket.on() && rocket && fire == null && ticksToReach <= swapLead.getI() + 4
            && GrimBoost.rocketLifeLeft() < swapLead.getI() + 10 && rocketDelay.getI() - rocketTimer >= 4 && setbackPause == 0) {
            rocketTimer = 0;
            fire = this::fireRocket;
            Recorder.log("EMACE", "fresh rocket for the strike (the attached one would burn out)");
        }
        if (rocket) GrimBoost.requestVelocity(flyVel);
        float[] r = GrimBoost.lookAlong(dir);
        GrimBoost.face(r[0], r[1], RotationPriority.ELYTRA_MACE, fire);

        Vec3d plan = rocket ? flyVel : vel;
        boolean fastEnough = plan.y < -0.6;
        int lo = hitDelay.getI(), hi = Math.max(lo, swapLead.getI());
        int hitAt = fastEnough && verticallySteady() ? strikeTick(plan, rocket ? 2 : 0, lo, hi + 1) : -1;
        if (phaseTicks % 10 == 9 && Recorder.active()) {
            Vec3d me = mc.player.getEntityPos(), tp = target.getEntityPos();
            Recorder.log("EMACE", String.format(Locale.ROOT, "dive t=%d dist=%.2f rel=(%.1f %.1f %.1f) plan=(%.2f %.2f %.2f) fast=%b hit=%d rocket=%b | %s",
                phaseTicks, dist, me.x - tp.x, me.y - tp.y, me.z - tp.z, plan.x, plan.y, plan.z, fastEnough, hitAt, rocket, targetInfo()));
        }
        if (hitAt > hi) dev.bali.util.ClickGate.hold();
        if (hitAt >= 0 && hitAt <= hi) {
            if (avoid.on()) {
                FlightGuard.Fall f = FlightGuard.fall(30);
                if (f.impact() >= 0 && f.fallAtImpact() > 3.5 && reachTick(f, f.impact()) < 0) {
                    if (!holdSwapLogged) Recorder.log("EMACE", String.format(Locale.ROOT, "holding the swap: the fall would land in %d ticks before reaching the target, pulling out", f.impact()));
                    holdSwapLogged = true;
                    offsetCheck = 0;
                    setPhase(Phase.Approach, null);
                    approach();
                    return;
                }
            }
            int chest = MaceUtil.findChestplate();
            if (chest == -1) {
                Recorder.log("EMACE", "no chestplate to swap in; hitting while gliding gives no smash bonus");
                setPhase(Phase.Strike, null);
                return;
            }
            if (!gate()) return;
            if (MaceUtil.equipChest(chest)) {
                swapped = true;
                strikeVel = rocket ? flyVel : null;
                setPhase(Phase.Strike, String.format(Locale.ROOT, "chestplate in: dist=%.2f hit in %d ticks (est %.1f) vy=%.2f fall=%.1f | %s",
                    dist, hitAt, ticksToReach, plan.y, mc.player.fallDistance, targetInfo()));
            }
        }
    }

    private void strike() {
        releaseJump();
        if (mc.player.isSprinting()) mc.player.setSprinting(false);
        dev.bali.util.ClickGate.hold();
        Vec3d eye = mc.player.getEyePos();
        Box box = target.getBoundingBox();
        Vec3d aim = RotationUtil.closestPoint(box, eye);
        double dist = eye.distanceTo(aim);
        divePoint = aim;
        if (Recorder.active()) {
            Vec3d v = mc.player.getVelocity();
            Recorder.log("EMACE", String.format(Locale.ROOT, "strike t=%d dist=%.2f real=%.2f (lag %.1f) y=%.2f vel=(%.2f %.2f %.2f) gliding=%b ground=%b fall=%.1f | %s",
                phaseTicks, dist, realDist(target, mc.player.getEntityPos().add(0, mc.player.getEyeHeight(net.minecraft.entity.EntityPose.STANDING), 0), 0), viewLag(), mc.player.getY(), v.x, v.y, v.z, mc.player.isGliding(), mc.player.isOnGround(), mc.player.fallDistance, targetInfo()));
        }

        if (mc.player.isGliding() && GrimBoost.rocketAttached() && setbackPause == 0) {
            Vec3d at = intercept(eye, new Vec3d(0, target.getHeight() * 0.7, 0), speed.getD() / 20, aimLead());
            Vec3d replan = at.subtract(eye).multiply(1.0 / interceptTicks);
            int lo = Math.max(0, hitDelay.getI() - phaseTicks), hi = Math.max(hitDelay.getI(), swapLead.getI()) - phaseTicks;
            Vec3d go = strikeVel == null || hi < 0 || strikeTick(replan, 1, lo, hi) >= 0 || strikeTick(strikeVel, 1, lo, hi) < 0 ? replan : strikeVel;
            GrimBoost.requestVelocity(go);
        }

        boolean waitCharge = crits.on() && mc.player.getAttackCooldownProgress(0.5f) < 0.92f
            && mc.player.getAttackCooldownProgress(1.5f) >= 0.92f && strikeTick(mc.player.getVelocity(), 0, 1, 1) >= 0;
        Vec3d vel = mc.player.getVelocity();
        double standH = mc.player.getEyeHeight(net.minecraft.entity.EntityPose.STANDING);
        Vec3d feet1 = mc.player.getEntityPos().add(vel);
        Vec3d vel2 = new Vec3d(vel.x * 0.91, (vel.y - 0.08) * 0.98, vel.z * 0.91);
        Vec3d feet2 = feet1.add(vel2);
        double real1 = realDistSpread(target, feet1.add(0, standH, 0), 0), real2 = realDistSpread(target, feet2.add(0, standH, 0), 1);
        Vec3d eye2 = feet2.add(0, mc.player.getStandingEyeHeight(), 0);
        Box seen2 = box.offset(predict(target, 1).subtract(target.getEntityPos()));
        boolean closerNext = real2 < real1 - 0.05 && eye2.distanceTo(RotationUtil.closestPoint(seen2, eye2)) <= reach.getD() - 0.1
            && phaseTicks < 20 && feet2.y > target.getY() - 1;
        boolean serverReach = real1 <= SERVER_REACH - SERVER_MARGIN;
        if (dist <= reach.getD() && phaseTicks >= hitDelay.getI() && !waitCharge && !serverReach && closerNext) {
            if (Recorder.active()) Recorder.log("EMACE", String.format(Locale.ROOT, "strike t=%d: holding the swing, real box %.2f -> %.2f next tick", phaseTicks, real1, real2));
        } else if (dist <= reach.getD() && phaseTicks >= hitDelay.getI() && !waitCharge) {
            final double realAtSwing = real1;
            final Vec3d latestAt = latestServerPos(target);
            final int ageAt = serverPosAge;
            final Vec3d realAt = realPos(target, 0), eyeAt = feet1.add(0, standH, 0), seenAt = target.getEntityPos();
            holdMace();
            LivingEntity t = target;
            double fall = mc.player.fallDistance;
            Bali.ROTATIONS.rotate(aim, RotationPriority.ELYTRA_MACE, () -> {
                if (!t.isAlive() || mc.player.getEyePos().distanceTo(RotationUtil.closestPoint(t.getBoundingBox(), mc.player.getEyePos())) > reach.getD()) return;
                mc.interactionManager.attackEntity(mc.player, t);
                bailAfterHit = true;
                mc.player.swingHand(Hand.MAIN_HAND);
                hits++;
                int density = DamageUtil.enchantLevel(mc.player.getMainHandStack(), Enchantments.DENSITY);
                setPhase(Phase.Recover, String.format(Locale.ROOT, "SMASH #%d fall=%.1f (dove %.1f) est bonus=%.1f gliding=%b real box %.2f%s (lag %.1f)",
                    hits, fall, diveStartY - mc.player.getY(), MaceUtil.smashBonus(fall, density), mc.player.isGliding(),
                    realAtSwing, realAtSwing <= SERVER_REACH - SERVER_MARGIN ? "" : " (out of reach, last chance)", viewLag())
                    + String.format(Locale.ROOT, " eye=%.2f,%.2f,%.2f seen=%.2f,%.2f,%.2f latest=%.2f,%.2f,%.2f age %d rtt %.1f real=%.2f,%.2f,%.2f",
                        eyeAt.x, eyeAt.y, eyeAt.z, seenAt.x, seenAt.y, seenAt.z, latestAt.x, latestAt.y, latestAt.z, ageAt, dev.bali.util.Latency.rttTicks(), realAt.x, realAt.y, realAt.z));
            });
            return;
        }
        float[] r = RotationUtil.rotationsTo(eye, aim);
        GrimBoost.face(r[0], r[1], RotationPriority.ELYTRA_MACE, null);

        if (phaseTicks > 25 || mc.player.isOnGround() || mc.player.getY() < target.getY() - 2) {
            setPhase(Phase.Recover, String.format(Locale.ROOT, "missed: dist=%.2f after %d ticks | %s", dist, phaseTicks, targetInfo()));
            return;
        }
        if (avoid.on() && !mc.player.isOnGround()) {
            FlightGuard.Fall f = FlightGuard.fall(30);
            int bail = GrimBoost.rocketAttached() ? 6 : 9;
            if (f.impact() >= 0 && f.impact() <= bail && f.fallAtImpact() > 3.5 && reachTick(f, f.impact()) < 0) {
                emergencyRocket();
                setPhase(Phase.Recover, String.format(Locale.ROOT, "bail: ground in %d ticks (fall %.1f), target out of reach at %.2f", f.impact(), f.fallAtImpact(), dist));
                bailOut();
            }
        }
    }

    private void recover() {
        if (!MaceUtil.wearingElytra()) {
            if (MaceUtil.findElytra() == -1) {
                Recorder.log("EMACE", "no elytra left, disabling");
                toggle();
                return;
            }
            releaseJump();
            if (gate() && MaceUtil.equipChest(MaceUtil.findElytra())) swapped = false;
            return;
        }
        swapped = false;
        setPhase(target == null ? Phase.Idle : Phase.Launch, null);
        if (target != null) launch();
    }

    private static final float CLIMB_PITCH = -60;
    private static final double CLIMB_SIDEWAYS = 1.6;
    private static final double CLIMB_ORBIT = 5;
    private static final float CLIMB_TURN = 20;

    private boolean climbing;
    private float climbYaw = Float.NaN;

    private static final double MAX_TARGET_VY = 1.6;

    private boolean verticallySteady() {
        boolean steady = target.isOnGround() || Math.abs(targetVelocity(target).y) <= MAX_TARGET_VY;
        if (!steady && !waitingVertical) Recorder.log("EMACE", String.format(Locale.ROOT, "waiting: target moving %.1f b/t vertically | %s",
            targetVelocity(target).y, targetInfo()));
        waitingVertical = !steady;
        return steady;
    }

    private boolean waitingVertical;

    private void climbFlight(Vec3d pos, Vec3d goal, boolean below) {
        Vec3d center = below ? threatPos() : goal;
        double radius = below ? safeRadius() + 1 : CLIMB_ORBIT;
        Vec3d out = new Vec3d(pos.x - center.x, 0, pos.z - center.z);
        double r = out.length();
        if (Float.isNaN(climbYaw)) {
            Vec3d v = mc.player.getVelocity();
            climbYaw = v.horizontalLengthSquared() > 0.01 ? GrimBoost.lookAlong(v)[0] : mc.player.getYaw();
        }
        Vec3d dir;
        if (r > radius + 3) {
            dir = out.multiply(-1 / r);
        } else {
            Vec3d o = r < 0.3 ? Vec3d.fromPolar(0, climbYaw + 90) : out.multiply(1 / r);
            Vec3d tangent = new Vec3d(-o.z, 0, o.x);
            dir = tangent.add(o.multiply((radius - r) * 0.25)).normalize();
        }
        float wantYaw = (float) Math.toDegrees(Math.atan2(-dir.x, dir.z));
        climbYaw += MathHelper.clamp(MathHelper.wrapDegrees(wantYaw - climbYaw), -CLIMB_TURN, CLIMB_TURN);

        boolean rocket = GrimBoost.rocketAttached();
        Runnable fire = null;
        int life = GrimBoost.rocketLifeLeft();
        if (!rocket ? needRocket(false) : life >= 0 && life <= 3 && ticksSinceRocket > 6 && setbackPause == 0) {
            rocketTimer = 0;
            fire = this::fireRocket;
        }
        float yaw = climbYaw, pitch = CLIMB_PITCH;
        if (rocket && setbackPause == 0) {
            Vec3d h = Vec3d.fromPolar(0, climbYaw).multiply(CLIMB_SIDEWAYS);
            Vec3d want = new Vec3d(h.x, Math.min(climbSpeed.getD(), Math.max(0.6, (goal.y - pos.y) / 3)), h.z);
            if (avoid.on()) {
                Vec3d got = steer(want, goal.distanceTo(pos));
                if (got != want) {
                    float[] rr = GrimBoost.lookAlong(got);
                    yaw = rr[0];
                    pitch = rr[1];
                    want = got;
                    climbing = false;
                }
            }
            GrimBoost.requestVelocity(want);
            trackClimb(true);
        } else {
            float[] safe = avoid.on() ? FlightGuard.safeGlide(yaw, pitch, 12) : null;
            if (safe != null) {
                yaw = safe[0];
                pitch = safe[1];
                emergencyRocket();
                if (fire == null && needRocket(false)) fire = this::fireRocket;
            }
            if (fire != null || ticksSinceRocket <= 4) {
                float[] rr = rocketLook(yaw, pitch);
                yaw = rr[0];
                pitch = rr[1];
            }
        }
        GrimBoost.face(yaw, pitch, RotationPriority.ELYTRA_MACE, fire);
    }

    private int climbTicks;
    private double climbPeak;

    private void trackClimb(boolean climbing) {
        if (climbing) {
            climbTicks++;
            climbPeak = Math.max(climbPeak, mc.player.getVelocity().y);
        } else if (climbTicks > 0) {
            Recorder.log("EMACE", String.format(Locale.ROOT, "fast climb: %d ticks, top %.2f b/t up", climbTicks, climbPeak));
            climbTicks = 0;
            climbPeak = 0;
        }
    }

    private Vec3d steer(Vec3d want, double distToGoal) {
        double look = Math.min(MathHelper.clamp(want.length() * 8, 1.5, 14), distToGoal + 1.5);
        Vec3d got = FlightGuard.steer(want, look, true, steerPrev);
        if (got != want) {
            if (!avoiding) Recorder.log("EMACE", String.format(Locale.ROOT, "avoid: blocked ahead, steering (%.2f %.2f %.2f) -> (%.2f %.2f %.2f)",
                want.x, want.y, want.z, got.x, got.y, got.z));
            avoiding = true;
            steerPrev = got;
        } else {
            avoiding = false;
            steerPrev = null;
        }
        return got;
    }

    private boolean autoTail;
    private double styleSpeed;

    private boolean tailing() {
        if (diveStyle.is(DiveStyle.Tail)) return true;
        if (diveStyle.is(DiveStyle.Over) || target == null) return false;
        double bps = styleSpeed;
        boolean was = autoTail;
        autoTail = autoTail ? bps > 27 : bps > 31;
        if (autoTail != was) Recorder.log("EMACE", String.format(Locale.ROOT, "dive style -> %s (target %.0f b/s)", autoTail ? "Tail" : "Over", bps));
        return autoTail;
    }

    private Vec3d tailSpot() {
        Vec3d real = realPos(target, 1);
        Vec3d v = targetVelocity(target);
        Vec3d h = new Vec3d(v.x, 0, v.z);
        Vec3d back;
        if (h.lengthSquared() > 0.04) back = h.normalize().multiply(-tailBack.getD());
        else {
            Vec3d rel = new Vec3d(mc.player.getX() - target.getX(), 0, mc.player.getZ() - target.getZ());
            back = rel.lengthSquared() > 0.04 ? rel.normalize().multiply(tailBack.getD()) : Vec3d.fromPolar(0, mc.player.getYaw()).multiply(-tailBack.getD());
        }
        return real.add(back).add(0, tailHeight.getD(), 0);
    }

    private Vec3d diveAim() {
        return intercept(mc.player.getEyePos(), new Vec3d(0, target.getHeight() * 0.7, 0), speed.getD() / 20, aimLead());
    }

    private Box diveTargetBox() {
        Vec3d aim = diveAim();
        return target.getBoundingBox().offset(aim.subtract(target.getEntityPos().add(0, target.getHeight() * 0.7, 0)));
    }

    private boolean strikePathClear(Box box, Vec3d eye, Vec3d aim, Box targetBox) {
        Vec3d d = aim.subtract(eye);
        double len = d.length();
        if (len < 1e-6) return true;
        Vec3d u = d.multiply(1 / len);
        Vec3d standEye = new Vec3d(box.getCenter().x, box.minY + mc.player.getEyeHeight(net.minecraft.entity.EntityPose.STANDING), box.getCenter().z);
        double strikeAt = reach.getD() - 0.2, need = len;
        for (double t = 0; t <= len; t += 0.25) {
            Vec3d e = standEye.add(u.multiply(t));
            if (e.distanceTo(RotationUtil.closestPoint(targetBox, e)) <= strikeAt) {
                need = t;
                break;
            }
        }
        return FlightGuard.clear(box, u, need);
    }

    private Vec3d diveOffset() {
        if (target == null) return Vec3d.ZERO;
        if (offsetCheck-- > 0) return diveOffset;
        offsetCheck = 5;
        double top = Math.min(height.getD(), maxY() - target.getY());
        if (!avoid.on()) {
            diveHeight = Math.max(MIN_DIVE, top);
            return Vec3d.ZERO;
        }
        for (double h = top; h >= MIN_DIVE - 1e-6; h -= 2) {
            Vec3d off = findOffset(h);
            if (off != null) return pickOffset(off, h);
        }
        if (!covered) Recorder.log("EMACE", "avoid: no clear dive line onto the target (covered), waiting above it");
        covered = true;
        diveOffset = Vec3d.ZERO;
        diveHeight = Math.max(MIN_DIVE, top);
        return diveOffset;
    }

    private Vec3d findOffset(double h) {
        if (diveLineClear(Vec3d.ZERO, h)) return Vec3d.ZERO;
        if (diveOffset.lengthSquared() > 0 && diveLineClear(diveOffset, h)) return diveOffset;
        Vec3d me = mc.player.getEntityPos().subtract(target.getEntityPos());
        double start = Math.atan2(me.z, me.x);
        for (double r : new double[]{4, 8, 12}) {
            for (int k = 0; k < 8; k++) {
                double a = start + Math.PI / 4 * ((k + 1) / 2) * (k % 2 == 0 ? 1 : -1);
                Vec3d off = new Vec3d(Math.cos(a) * r, 0, Math.sin(a) * r);
                if (diveLineClear(off, h)) return off;
            }
        }
        return null;
    }

    private Vec3d pickOffset(Vec3d off, double h) {
        if (off.squaredDistanceTo(diveOffset) > 1e-6 || covered || Math.abs(h - diveHeight) > 0.5) {
            Recorder.log("EMACE", String.format(Locale.ROOT, "avoid: diving from %.0f,%.0f off the target, %.0f above", off.x, off.z, h));
        }
        covered = false;
        diveOffset = off;
        diveHeight = h;
        return off;
    }

    private boolean diveLineClear(Vec3d off, double h) {
        Vec3d feet = target.getEntityPos();
        Vec3d eye = feet.add(off.x, h, off.z);
        Box box = FlightGuard.boxAtEye(eye);
        if (!mc.world.isSpaceEmpty(mc.player, box)) return false;
        return strikePathClear(box, eye, feet.add(0, target.getHeight() * 0.7, 0), target.getBoundingBox());
    }

    private int reachTick(FlightGuard.Fall f, int before) {
        double eyeH = mc.player.getEyeHeight(net.minecraft.entity.EntityPose.STANDING);
        Box tb = target.getBoundingBox();
        Vec3d tp = target.getEntityPos();
        for (int t = 0; t < Math.min(before, f.path().size()); t++) {
            Vec3d eye = f.path().get(t).add(0, eyeH, 0);
            Box at = tb.offset(predict(target, t).subtract(tp));
            if (eye.distanceTo(RotationUtil.closestPoint(at, eye)) <= reach.getD()) return t;
        }
        return -1;
    }

    private void bailOut() {
        recover();
        if (!MaceUtil.wearingElytra() || mc.player.isGliding() || mc.player.isOnGround()) return;
        dev.bali.util.ClickGate.cancelHold();
        setJump(true);
        Vec3d v = mc.player.getVelocity();
        float yaw = v.horizontalLengthSquared() > 0.01 ? GrimBoost.lookAlong(v)[0] : mc.player.getYaw();
        float pitch = GrimBoost.glidePitch(v, yaw, 0);
        float[] safe = FlightGuard.safeGlide(yaw, pitch, 8);
        if (safe != null) {
            yaw = safe[0];
            pitch = safe[1];
        }
        Runnable fire = needRocket(GrimBoost.rocketAttached()) ? this::fireRocket : null;
        if (fire != null) {
            float[] r = rocketLook(yaw, pitch);
            yaw = r[0];
            pitch = r[1];
        }
        GrimBoost.face(yaw, pitch, RotationPriority.ELYTRA_MACE, fire);
    }

    private void emergencyRocket() {
        if (rocketTimer > 0 && rocketDelay.getI() - rocketTimer >= 6) rocketTimer = 0;
    }

    private LivingEntity pickTarget() {
        double maxSq = targetRange.getD() * targetRange.getD();
        if (forced != null && phase != Phase.Strike && forced.isAlive() && !forced.isRemoved() && EntityUtil.isAliveTarget(forced)
            && mc.player.squaredDistanceTo(forced) <= maxSq * 2) return forced;
        if (counter != null && phase != Phase.Strike) {
            PlayerEntity c = counter;
            boolean valid = System.currentTimeMillis() < counterUntil && c.isAlive() && !c.isRemoved()
                && EntityUtil.isAliveTarget(c) && !EntityUtil.isFriend(c) && mc.player.squaredDistanceTo(c) <= maxSq;
            if (valid) return c;
            counter = null;
        }
        if (target != null && target.isAlive() && !target.isRemoved() && mc.player.squaredDistanceTo(target) <= maxSq * 1.5) return target;
        LivingEntity best = null;
        double bestSq = maxSq;
        for (Entity ent : mc.world.getEntities()) {
            if (!EntityUtil.isAliveTarget(ent) || EntityUtil.isFriend(ent)) continue;
            EntityUtil.Kind kind = EntityUtil.kind(ent);
            if (kind != EntityUtil.Kind.PLAYER && (targets.is(Targets.Players) || kind == EntityUtil.Kind.OTHER)) continue;
            double d = mc.player.squaredDistanceTo(ent);
            if (d < bestSq) {
                bestSq = d;
                best = (LivingEntity) ent;
            }
        }
        return best;
    }

    private void trackTarget() {
        if (target == null) {
            tracked = null;
            return;
        }
        Vec3d pos = target.getEntityPos();
        if (tracked != target || trackedPrev == null) {
            tracked = target;
            trackedVel = new Vec3d(target.getX() - target.lastX, target.getY() - target.lastY, target.getZ() - target.lastZ);
            turnRate = 0;
            trackedPath.clear();
        } else {
            Vec3d raw = pos.subtract(trackedPrev);
            if (raw.lengthSquared() > 16) {
                raw = trackedVel;
                trackedPath.clear();
            }
            trackedVel = trackedVel.multiply(0.5).add(raw.multiply(0.5));
        }
        Vec3d latest = latestServerPos(target);
        if (serverPosLast == null || trackedPath.isEmpty() || !latest.equals(serverPosLast)) {
            serverPosLast = latest;
            serverPosAge = 0;
        } else {
            serverPosAge = Math.min(serverPosAge + 1, 6);
        }
        trackedPrev = pos;
        trackedPath.addLast(pos);
        while (trackedPath.size() > 2 * TURN_SPAN + 1) trackedPath.removeFirst();
        turnRate = estimateTurn();
    }

    private double estimateTurn() {
        if (target.isOnGround() || trackedPath.size() < 2 * TURN_SPAN + 1) return turnRate * 0.5;
        Vec3d[] p = trackedPath.toArray(new Vec3d[0]);
        Vec3d a = p[0], b = p[TURN_SPAN], c = p[2 * TURN_SPAN];
        double ax = b.x - a.x, az = b.z - a.z, bx = c.x - b.x, bz = c.z - b.z;
        double min = 0.35 * TURN_SPAN;
        if (Math.hypot(ax, az) < min || Math.hypot(bx, bz) < min) return 0;
        double raw = MathHelper.clamp(Math.atan2(ax * bz - az * bx, ax * bx + az * bz) / TURN_SPAN, -MAX_TURN, MAX_TURN);
        return turnRate * 0.5 + raw * 0.5;
    }

    private String targetInfo() {
        if (target == null) return "no target";
        Vec3d p = target.getEntityPos(), v = targetVelocity(target);
        return String.format(Locale.ROOT, "target %s at %.1f,%.1f,%.1f %.0f b/s turn %.1f/t%s", target.getName().getString(), p.x, p.y, p.z,
            v.horizontalLength() * 20, Math.toDegrees(turnRate), target.isGliding() ? " gliding" : target.isOnGround() ? " ground" : "");
    }

    private Vec3d threatPos() {
        return keepClear() ? realPos(target, 0) : target.getEntityPos();
    }

    private boolean keepClear() {
        return keepClear.on() && target instanceof PlayerEntity p && dev.bali.util.MaceWatch.isMaceUser(p);
    }

    private double safeRadius() {
        return keepClear() ? SAFE_RADIUS + Math.min(6, targetVelocity(target).length() * 4) : SAFE_RADIUS;
    }

    private static Vec3d latestServerPos(Entity t) {
        var ip = t.getInterpolator();
        return ip != null ? ip.getLerpedPos() : t.getEntityPos();
    }

    private Vec3d realPos(Entity t, double ahead) {
        int age = t == tracked && serverPosLast != null ? serverPosAge : 1;
        double ticks = age + 1 + dev.bali.util.Latency.rttTicks() + ahead;
        return latestServerPos(t).add(predict(t, ticks).subtract(t.getEntityPos()));
    }

    private Vec3d targetVelocity(Entity t) {
        return t == tracked ? trackedVel : new Vec3d(t.getX() - t.lastX, t.getY() - t.lastY, t.getZ() - t.lastZ);
    }

    private Vec3d predict(Entity t, double ticks) {
        Vec3d v = targetVelocity(t);
        if (t.isOnGround()) v = new Vec3d(v.x, 0, v.z);
        double w = t == tracked ? turnRate : 0;
        if (Math.abs(w) < 0.005 || ticks <= 0) return t.getEntityPos().add(v.multiply(ticks));
        double c = Math.cos(w), s = Math.sin(w), c0 = Math.cos(1.5 * w), s0 = Math.sin(1.5 * w);
        double vx = v.x * c0 - v.z * s0, vz = v.x * s0 + v.z * c0;
        double x = 0, z = 0, turned = 1.5 * Math.abs(w);
        int whole = (int) ticks;
        for (int i = 0; i < whole; i++) {
            x += vx;
            z += vz;
            if (turned < MAX_ARC) {
                double nx = vx * c - vz * s;
                vz = vx * s + vz * c;
                vx = nx;
                turned += Math.abs(w);
            }
        }
        double frac = ticks - whole;
        return t.getEntityPos().add(x + vx * frac, v.y * ticks, z + vz * frac);
    }

    private int strikeTick(Vec3d v, int steered, int lo, int hi) {
        double eyeH = mc.player.getEyeHeight(net.minecraft.entity.EntityPose.STANDING);
        double r = reach.getD() - 0.25;
        Vec3d pos = mc.player.getEntityPos();
        Box box = mc.player.getBoundingBox();
        Vec3d[] at = new Vec3d[hi + 2];
        boolean landed = false;
        for (int k = 0; k <= hi + 1; k++) {
            at[k] = pos;
            if (k > hi || landed) continue;
            Vec3d got = Entity.adjustMovementForCollisions(mc.player, v, box, mc.world, java.util.List.of());
            pos = pos.add(got);
            box = box.offset(got);
            if (got.y != v.y && v.y < 0) landed = true;
            if (k >= steered) v = new Vec3d(v.x * 0.91, (v.y - 0.08) * 0.98, v.z * 0.91);
        }
        Box tb = target.getBoundingBox();
        Vec3d tp = target.getEntityPos();
        for (int k = Math.max(0, lo); k <= hi; k++) {
            Box tk = tb.offset(predict(target, k).subtract(tp));
            Vec3d e1 = at[k].add(0, eyeH, 0), e2 = at[k + 1].add(0, eyeH, 0);
            if (e1.distanceTo(RotationUtil.closestPoint(tk, e1)) > r || e2.distanceTo(RotationUtil.closestPoint(tk, e2)) > r) continue;
            Box real = tb.offset(realPos(target, k).subtract(tp));
            if (e2.distanceTo(RotationUtil.closestPoint(real, e2)) <= SERVER_REACH - 0.6) return k;
        }
        return -1;
    }

    private double realDist(Entity t, Vec3d eye, double ahead) {
        Box real = t.getBoundingBox().offset(realPos(t, ahead).subtract(t.getEntityPos()));
        return eye.distanceTo(RotationUtil.closestPoint(real, eye));
    }

    private double realDistSpread(Entity t, Vec3d eye, double ahead) {
        return Math.max(realDist(t, eye, ahead - 0.5), realDist(t, eye, ahead + 0.5));
    }

    private static final double SERVER_MARGIN = 0.3;

    private static final double SERVER_REACH = 6.0;

    private double viewLag() {
        return dev.bali.util.Latency.viewLagTicks();
    }

    private double aimLead() {
        return viewLag() / 4;
    }

    private int interceptTicks;

    private Vec3d intercept(Vec3d from, Vec3d offset, double s) { return intercept(from, offset, s, 0); }

    private Vec3d intercept(Vec3d from, Vec3d offset, double s, double lead) {
        for (int t = 1; t <= 60; t++) {
            Vec3d p = predict(target, t + lead).add(offset);
            Vec3d d = p.subtract(from);
            if (Math.max(Math.abs(d.x), Math.max(Math.abs(d.y), Math.abs(d.z))) <= s * t) {
                interceptTicks = t;
                return p;
            }
        }
        interceptTicks = 60;
        return predict(target, 60 + lead).add(offset);
    }

    private static final class ElytraBack {
        private int ticks;

        @EventHandler
        private void onTick(Events.TickPre e) {
            if (mc.player == null || MaceUtil.wearingElytra() || Bali.MODULES.get(ElytraMace.class).isEnabled()) {
                Bali.EVENTS.unsubscribe(this);
                return;
            }
            dev.bali.util.ClickGate.hold();
            if ((dev.bali.util.ClickGate.ready() || ++ticks > 5) && MaceUtil.equipChest(MaceUtil.findElytra())) Bali.EVENTS.unsubscribe(this);
        }
    }

    private static final class ChestRestore {
        private int timeout = 20 * 60 * 10;

        @EventHandler
        private void onTick(Events.TickPre e) {
            if (mc.player == null || --timeout <= 0 || Bali.MODULES.get(ElytraMace.class).isEnabled()) {
                Bali.EVENTS.unsubscribe(this);
                return;
            }
            if (mc.player.isGliding() || !(mc.player.isOnGround() || mc.player.isTouchingWater())) return;
            if (!MaceUtil.wearingElytra()) {
                Bali.EVENTS.unsubscribe(this);
                return;
            }
            dev.bali.util.ClickGate.hold();
            if (dev.bali.util.ClickGate.ready() && MaceUtil.equipChest(MaceUtil.findChestplate())) Bali.EVENTS.unsubscribe(this);
        }
    }

    private static boolean gate() {
        dev.bali.util.ClickGate.hold();
        return dev.bali.util.ClickGate.ready();
    }

    private boolean needRocket(boolean attached) {
        return !attached && rocketTimer <= 0 && setbackPause == 0;
    }

    private void fireRocket() {
        if (rocketTimer > 0) return;
        if (GrimBoost.fireRocket()) {
            rocketTimer = rocketDelay.getI();
            ticksSinceRocket = 0;
        }
    }

    private void holdMace() {
        if (MaceUtil.isMace(mc.player.getMainHandStack())) return;
        int slot = MaceUtil.findMace();
        if (slot != -1) InvUtil.select(slot);
    }

    private double maxY() {
        return mc.world.getDimension().hasCeiling() && mc.player.getY() < 127 ? 120 : 1000;
    }

    private void setPhase(Phase p, String why) {
        if (why != null) Recorder.log("EMACE", phase + " -> " + p + ": " + why);
        if (p != phase) {
            climbing = false;
            climbYaw = Float.NaN;
        }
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
            Recorder.log("EMACE", "setback in phase " + phase);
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
        if (divePoint != null && (phase == Phase.Approach || phase == Phase.Dive)) {
            Render3D.box(new Box(divePoint.add(-0.25, -0.25, -0.25), divePoint.add(0.25, 0.25, 0.25)), color.argb(), color.withAlpha(255), 1.5f);
        }
    }
}
