package dev.bali.module.combat;

import dev.bali.Bali;
import dev.bali.event.EventHandler;
import dev.bali.event.events.Events;
import dev.bali.manager.RotationPriority;
import dev.bali.module.Category;
import dev.bali.module.Module;
import dev.bali.module.client.Recorder;
import dev.bali.setting.BoolSetting;
import dev.bali.setting.NumberSetting;
import dev.bali.util.ChatUtil;
import dev.bali.util.DamageUtil;
import dev.bali.util.EntityUtil;
import dev.bali.util.FlightGuard;
import dev.bali.util.GrimBoost;
import dev.bali.util.InvUtil;
import dev.bali.util.MaceUtil;
import dev.bali.util.MaceWatch;
import dev.bali.util.TargetTrack;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

public final class ElytraPvPBot extends Module {
    public enum Mode { Idle, Mace, Crystal, Sword, Retreat }

    private final NumberSetting targetRange = number("Target Range", 64, 16, 160, 1, "Fight players within this distance");
    private final BoolSetting useMace = bool("Use Mace", true, "Dive with ElytraMace when the target is on the ground or well below");
    private final BoolSetting useCrystals = bool("Use Crystals", true, "AirCrystal on slow or hovering targets");
    private final BoolSetting useSword = bool("Use Sword", true, "ElytraAura on fast flyers");
    private final NumberSetting crystalSpeed = number("Crystal Speed", 9, 0, 30, 0.5, "Use crystals when the target flies slower than this (blocks/s)");
    private final NumberSetting maceBelow = number("Mace Below", 8, 2, 40, 1, "Dive on an airborne target at least this far below us (and slower than Mace Speed)");
    private final NumberSetting maceSpeed = number("Mace Speed", 18, 0, 34, 1, "Fastest airborne target worth diving on (blocks/s; ElytraMace's hit rate falls off past ~30)");
    private final NumberSetting crystalHealth = number("Crystal Health", 14, 0, 36, 0.5, "Crystals hurt us too: only with more health than this, or 2+ totems");
    private final NumberSetting retreatHealth = number("Retreat Health", 8, 0, 36, 0.5, "Retreat below this health with no totem left");
    private final NumberSetting minRockets = number("Min Rockets", 6, 0, 64, 1, "Retreat with fewer rockets than this (every mode flies on them)");
    private final NumberSetting switchDelay = number("Switch Delay", 30, 0, 200, 5, "Ticks to stay in a mode before switching to another (safety switches are instant)");
    private final BoolSetting stayAbove = bool("Stay Above", true, "Sword and Crystal fight only from above the target, climbing out of reach when it gets level or higher (anyone may carry a mace)");
    private final BoolSetting manage = bool("Safety Modules", true, "Keep AutoTotem and AntiMace on while running");

    private Mode mode = Mode.Idle;
    private PlayerEntity target;
    private final TargetTrack track = new TargetTrack();
    private int modeTicks, exitTicks;
    private float exitYaw, exitPitch;
    private final Map<Class<? extends Module>, Boolean> restore = new LinkedHashMap<>();
    private String lastNote;

    private static final java.util.List<Class<? extends Module>> DRIVEN = java.util.List.of(ElytraMace.class, ElytraAura.class, AirCrystal.class);

    public ElytraPvPBot() {
        super("ElytraPvPBot", "Fights in the air on its own: mace dives, midair crystals or sword formation flight, whichever fits", Category.COMBAT);
    }

    @Override
    public String getInfo() {
        return target == null ? mode.name() : mode.name() + " " + target.getGameProfile().name();
    }

    public Mode mode() { return mode; }

    public boolean flying() {
        return isEnabled() && mc.player != null && mc.player.isGliding() && (mode == Mode.Retreat || exitTicks > 0);
    }

    @Override
    protected void onEnable() {
        restore.clear();
        for (Class<? extends Module> c : java.util.List.of(ElytraMace.class, ElytraAura.class, AirCrystal.class, AntiMace.class, AutoTotem.class, KillAura.class)) {
            restore.put(c, Bali.MODULES.get(c).isEnabled());
        }
        for (Class<? extends Module> c : DRIVEN) Bali.MODULES.get(c).setEnabled(false);
        Bali.MODULES.get(KillAura.class).setEnabled(false);
        if (manage.on()) {
            Bali.MODULES.get(AntiMace.class).setEnabled(true);
            Bali.MODULES.get(AutoTotem.class).setEnabled(true);
        }
        mode = Mode.Idle;
        target = null;
        track.clear();
        modeTicks = 0;
        exitTicks = 0;
        lastNote = null;
    }

    @Override
    protected void onDisable() {
        clearDriven();
        for (Class<? extends Module> c : DRIVEN) Bali.MODULES.get(c).setEnabled(false);
        for (var e : restore.entrySet()) Bali.MODULES.get(e.getKey()).setEnabled(e.getValue());
        restore.clear();
        mode = Mode.Idle;
        target = null;
        exitTicks = 0;
    }

    private void clearDriven() {
        Bali.MODULES.get(ElytraMace.class).setForcedTarget(null);
        Bali.MODULES.get(ElytraAura.class).setForcedTarget(null);
        Bali.MODULES.get(ElytraAura.class).setStyle(ElytraAura.Style.Sword);
        Bali.MODULES.get(ElytraAura.class).setCaution(null);
        Bali.MODULES.get(AirCrystal.class).setForcedTarget(null);
    }

    @EventHandler(priority = 70)
    private void onTick(Events.TickPre e) {
        if (nullCheck()) return;
        modeTicks++;
        target = pickTarget();
        track.update(target);

        Mode want = decide();
        if (want != mode && canSwitch(want)) apply(want);

        Bali.MODULES.get(ElytraMace.class).setForcedTarget(mode == Mode.Mace ? target : null);
        Bali.MODULES.get(ElytraAura.class).setForcedTarget(mode == Mode.Sword || mode == Mode.Crystal ? target : null);
        Bali.MODULES.get(AirCrystal.class).setForcedTarget(mode == Mode.Crystal ? target : null);
        Bali.MODULES.get(ElytraAura.class).setCaution(stayAbove.on() ? ElytraAura.Caution.Always : ElytraAura.Caution.Detected);

        if (Bali.MODULES.get(AntiMace.class).diveThreat() != null) return;
        if (mode == Mode.Retreat) retreat();
        else if (mode == Mode.Idle && exitTicks > 0) levelOut();
    }

    private PlayerEntity pickTarget() {
        double maxSq = targetRange.getD() * targetRange.getD();
        if (target != null && valid(target, maxSq * 1.4)) return target;
        PlayerEntity best = null;
        double bestSq = maxSq;
        for (PlayerEntity p : mc.world.getPlayers()) {
            if (!valid(p, maxSq)) continue;
            double d = p.squaredDistanceTo(mc.player);
            if (d < bestSq) {
                bestSq = d;
                best = p;
            }
        }
        return best;
    }

    private static boolean valid(PlayerEntity p, double maxSq) {
        return p != null && !p.isRemoved() && EntityUtil.isAliveTarget(p) && !EntityUtil.isFriend(p) && p.squaredDistanceTo(mc.player) <= maxSq;
    }

    private static final double MACE_USER_DIVE = 5;

    private Mode decide() {
        int rockets = InvUtil.count(Items.FIREWORK_ROCKET);
        int totems = InvUtil.count(Items.TOTEM_OF_UNDYING);
        float hp = DamageUtil.health(mc.player);
        if (rockets == 0) {
            note("no rockets: standing down");
            return Mode.Idle;
        }
        if (target == null) return Mode.Idle;
        boolean low = totems == 0 && hp < retreatHealth.getF(), fewRockets = rockets < minRockets.getI();
        if (low || fewRockets) {
            String why = fewRockets ? "low on rockets (" + rockets + ")" : "no totems and " + String.format(Locale.ROOT, "%.0f", hp) + " hp";
            note(why + (mc.player.isGliding() ? ": retreating" : ": staying down"));
            return mc.player.isGliding() || mode == Mode.Retreat ? Mode.Retreat : Mode.Idle;
        }
        boolean air = !target.isOnGround();
        double tSpeed = track.velocity().length() * 20;
        double above = mc.player.getY() - target.getY();
        boolean mace = useMace.on() && MaceUtil.findMace() != -1 && MaceUtil.findChestplate() != -1 && (MaceUtil.wearingElytra() || MaceUtil.findElytra() != -1);
        boolean weapon = InvUtil.findHotbar(s -> s.isIn(ItemTags.SWORDS) || s.isIn(ItemTags.AXES)) != -1;
        AirCrystal ac = Bali.MODULES.get(AirCrystal.class);
        boolean crystals = useCrystals.on() && AirCrystal.hasSupplies() && !ac.airBlocked() && (hp > crystalHealth.getF() || totems >= 2);

        if (!air) return mace ? Mode.Mace : Mode.Idle;
        if (MaceWatch.isMaceUser(target)) {
            if (mace && above >= MACE_USER_DIVE && track.velocity().y <= 0.2) return Mode.Mace;
            if (mode == Mode.Mace && Bali.MODULES.get(ElytraMace.class).committed()) return Mode.Mace;
            if (crystals && tSpeed < crystalSpeed.getD() && above >= 2) return Mode.Crystal;
            if (useSword.on() && weapon) return Mode.Sword;
            return Mode.Idle;
        }
        if (mace && above >= maceBelow.getD() && tSpeed <= maceSpeed.getD()) return Mode.Mace;
        if (crystals && tSpeed < crystalSpeed.getD()) return Mode.Crystal;
        if (useSword.on() && weapon) return Mode.Sword;
        if (mace) return Mode.Mace;
        return Mode.Idle;
    }

    private boolean canSwitch(Mode want) {
        if (mode == Mode.Mace && Bali.MODULES.get(ElytraMace.class).committed()) return false;
        if (want == Mode.Retreat || mode == Mode.Idle) return true;
        if ((mode == Mode.Sword || mode == Mode.Crystal) && MaceWatch.isMaceUser(target)) return true;
        if (want == Mode.Idle) return target == null || modeTicks >= 5;
        return modeTicks >= switchDelay.getI();
    }

    private void apply(Mode want) {
        Recorder.log("BOT", String.format(Locale.ROOT, "%s -> %s%s", mode, want, target == null ? "" : String.format(Locale.ROOT,
            " | target %s %.0f b/s, %.1f below us, %s%s%s", target.getGameProfile().name(), track.velocity().length() * 20,
            mc.player.getY() - target.getY(), target.isOnGround() ? "on the ground" : "in the air",
            MaceWatch.isMaceUser(target) ? ", mace user" : "",
            MaceWatch.sinceSmashedUs(target) < 10_000 ? String.format(Locale.ROOT, ", smashed us %.1f s ago", MaceWatch.sinceSmashedUs(target) / 1000.0) : "")));
        if (want != mode && (want != Mode.Idle || mode != Mode.Idle)) {
            ChatUtil.info("ElytraPvPBot: " + Formatting.AQUA + want.name() + Formatting.GRAY + (target == null ? "" : " vs " + target.getGameProfile().name()));
        }
        if (want == Mode.Idle && mc.player.isGliding() && mode != Mode.Idle) {
            exitTicks = 100;
            exitYaw = mc.player.getYaw();
            exitPitch = mc.player.getPitch();
        } else {
            exitTicks = 0;
        }
        Bali.MODULES.get(AirCrystal.class).setEnabled(want == Mode.Crystal);
        Bali.MODULES.get(ElytraAura.class).setStyle(want == Mode.Crystal ? ElytraAura.Style.Crystal : ElytraAura.Style.Sword);
        Bali.MODULES.get(ElytraAura.class).setEnabled(want == Mode.Sword || want == Mode.Crystal);
        Bali.MODULES.get(ElytraMace.class).setEnabled(want == Mode.Mace);
        mode = want;
        modeTicks = 0;
    }

    private void note(String msg) {
        if (msg.equals(lastNote)) return;
        lastNote = msg;
        Recorder.log("BOT", msg);
    }

    private void retreat() {
        if (!mc.player.isGliding()) return;
        GrimBoost.holdRocket();
        if (target == null || mc.player.distanceTo(target) > 72) {
            Vec3d v = mc.player.getVelocity();
            float yaw = v.horizontalLengthSquared() > 0.01 ? GrimBoost.lookAlong(v)[0] : mc.player.getYaw();
            fly(Vec3d.fromPolar(0, yaw).multiply(Math.max(1.0, v.horizontalLength())).add(0, v.y < -0.3 ? 0.6 : 0.05, 0));
            return;
        }
        Vec3d pos = mc.player.getEntityPos();
        Vec3d away = target == null ? Vec3d.fromPolar(0, mc.player.getYaw())
            : new Vec3d(pos.x - target.getX(), 0, pos.z - target.getZ());
        if (away.lengthSquared() < 0.01) away = Vec3d.fromPolar(0, mc.player.getYaw());
        away = away.normalize();
        double climb = mc.world.getDimension().hasCeiling() && pos.y > 110 ? 0 : 0.6;
        Vec3d want = away.multiply(1.6).add(0, climb, 0);
        fly(want);
    }

    private void levelOut() {
        exitTicks--;
        if (!mc.player.isGliding()) {
            exitTicks = 0;
            return;
        }
        GrimBoost.holdRocket();
        boolean silent = Bali.MODULES.get(dev.bali.module.client.Rotations.class).moveFix.on();
        if (silent && (Math.abs(MathHelper.wrapDegrees(mc.player.getYaw() - exitYaw)) > 3 || Math.abs(mc.player.getPitch() - exitPitch) > 3)) {
            exitTicks = 0;
            return;
        }
        Vec3d v = mc.player.getVelocity();
        if (v.y > -0.3 && !GrimBoost.rocketAttached() && (!silent || FlightGuard.glideHurtTick(mc.player.getYaw(), mc.player.getPitch(), 100) < 0)) {
            exitTicks = 0;
            return;
        }
        float yaw = v.horizontalLengthSquared() > 0.01 ? GrimBoost.lookAlong(v)[0] : mc.player.getYaw();
        fly(Vec3d.fromPolar(0, yaw).multiply(Math.max(0.8, v.horizontalLength())).add(0, v.y < -0.3 ? 0.6 : 0.1, 0));
    }

    private int rocketTimer;

    private void fly(Vec3d want) {
        if (rocketTimer > 0) rocketTimer--;
        want = FlightGuard.steer(want, MathHelper.clamp(want.length() * 8, 1.5, 14), true, null);
        boolean rocket = GrimBoost.rocketAttached();
        if (rocket) {
            GrimBoost.requestVelocity(want);
            float[] r = GrimBoost.lookAlong(want);
            Runnable fire = GrimBoost.rocketLifeLeft() <= 2 && rocketTimer <= 0 ? this::fireRocket : null;
            GrimBoost.face(r[0], r[1], RotationPriority.PVP_BOT, fire);
            return;
        }
        Vec3d v = mc.player.getVelocity();
        float yaw = GrimBoost.lookAlong(want)[0];
        float pitch = GrimBoost.glidePitch(v, yaw, 0);
        float[] safe = FlightGuard.safeGlide(yaw, pitch, 12);
        if (safe != null) {
            yaw = safe[0];
            pitch = safe[1];
        }
        GrimBoost.face(yaw, pitch, RotationPriority.PVP_BOT, mode == Mode.Retreat && rocketTimer <= 0 ? this::fireRocket : null);
    }

    private void fireRocket() {
        if (rocketTimer > 0) return;
        if (GrimBoost.fireRocket()) rocketTimer = 8;
    }
}
