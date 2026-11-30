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
import dev.bali.util.BlockUtil;
import dev.bali.util.DamageUtil;
import dev.bali.util.EntityUtil;
import dev.bali.util.GrimTick;
import dev.bali.util.InvUtil;
import dev.bali.util.Latency;
import dev.bali.util.Render3D;
import dev.bali.util.RotationUtil;
import dev.bali.util.TargetTrack;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.decoration.EndCrystalEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.common.CommonPongC2SPacket;
import net.minecraft.network.packet.c2s.play.HandSwingC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerInteractEntityC2SPacket;
import net.minecraft.network.packet.s2c.common.CommonPingS2CPacket;
import net.minecraft.network.packet.s2c.play.EntitySpawnS2CPacket;
import net.minecraft.util.Formatting;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

public final class AirCrystal extends Module {
    public enum AirMethod { Auto, Normal, Swap, Off }

    private final NumberSetting targetRange = number("Target Range", 12, 4, 24, 0.5, "Max distance to targets");
    private final BoolSetting airOnly = bool("Air Only", true, "Only work on targets in the air (on the ground AutoCrystal does it better)");
    private final BoolSetting follow = bool("Follow", true, "Fly after the target like ElytraAura, in the crystal formation (out to the side and above, clear of your own blasts); turns ElytraAura on for you");
    private final NumberSetting followRange = number("Follow Range", 48, 8, 128, 1, "Follow: chase targets within this distance (crystals still need them in reach)").visibleWhen(() -> follow.on());
    private final EnumSetting<AirMethod> airPlace = mode("Air Place", AirMethod.Auto,
        "How obsidian goes into empty air: Normal = click the air block itself; Swap = through the offhand (swap, place, swap back); Auto = Normal, then Swap if the server keeps undoing it; Off = only existing obsidian and blocks next to something");
    private final BoolSetting support = bool("Support", true, "Also place obsidian against nearby blocks the normal way (no air click needed)");
    private final NumberSetting placeRange = number("Place Range", 4.5, 1, 5, 0.05, "Eye-to-block reach for placing (Grim: 4.5)");
    private final NumberSetting breakRange = number("Break Range", 3.0, 1, 3.5, 0.05, "Eye-to-hitbox reach for breaking (Grim: 3.0)");
    private final NumberSetting placeDelay = number("Place Delay", 2, 0, 20, 1, "Ticks between crystal places");
    private final NumberSetting minDamage = number("Min Damage", 6, 0, 36, 0.5, "Min damage to the target");
    private final NumberSetting maxSelf = number("Self Damage", 6, 0, 36, 0.5, "Most damage a crystal may do to you (in an elytra there is no chestplate: keep this low)");
    private final NumberSetting maxSpeed = number("Max Target Speed", 15, 0, 60, 0.5, "No crystals on targets flying faster than this (blocks/s): a crystal goes off 7-10 ticks after the click, and an erratic fast flyer is somewhere else by then (Follow fights them with the sword instead)");
    private final NumberSetting ratio = number("Ratio", 1.2, 0, 5, 0.1, "Damage to them must be at least this many times the damage to you");
    private final BoolSetting antiSuicide = bool("Anti Suicide", true, "Never take lethal damage");
    private final NumberSetting facePlace = number("Face Place HP", 8, 0, 36, 0.5, "Below this target health any damage is worth it");
    private final BoolSetting hurtSync = bool("Hurt Sync", true, "Hold the break while the target is in its hit cooldown (crystals then only add the difference)");
    private final BoolSetting holdAim = bool("Hold Aim", true, "While hovering, keep looking at the crystal until it spawns, so it is broken the moment the server confirms it");
    private final BoolSetting pauseEating = bool("Pause Eating", true, "Pause while eating");
    private final BoolSetting render = bool("Render", true, "Show the spot");
    private final ColorSetting color = color("Color", 0x50C060FF, "Render color");

    private static final float SUICIDE_MARGIN = 4;

    private PlayerEntity target;
    private PlayerEntity forced;
    private final TargetTrack track = new TargetTrack();
    private int placeTimer;

    private final Map<BlockPos, Long> placed = new ConcurrentHashMap<>();
    private final Map<Integer, Long> attacked = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<Integer> awaitingPing = new ConcurrentLinkedQueue<>();
    private final Map<Integer, List<Integer>> afterPong = new ConcurrentHashMap<>();
    private final Map<Integer, Vec3d> spawnPos = new ConcurrentHashMap<>();
    private final Map<BlockPos, Long> awaitingSpawn = new ConcurrentHashMap<>();

    private record AirClick(BlockPos pos, long at, AirMethod method) {}
    private final List<AirClick> airClicks = new ArrayList<>();
    private int normalFails, swapFails, normalOk, swapOk;
    private long blockedSince;
    private boolean blockedNotified;

    private float holdYaw, holdPitch;
    private long holdUntil;
    private BlockPos holdSpot;

    private Spot current, renderSpot;
    private long renderTime;
    private int crystalsPlaced, crystalsBroken;
    private String lastWhy;

    public AirCrystal() {
        super("AirCrystal", "Places obsidian in midair next to flying targets and crystals on it", Category.COMBAT);
    }

    @Override
    public String getInfo() {
        String air = switch (airPlace.get()) {
            case Off -> "";
            default -> airBlocked() ? " air blocked" : " " + (normalOk + swapOk) + " air";
        };
        return target == null ? (air.isEmpty() ? null : air.trim()) : target.getGameProfile().name() + air;
    }

    public void setForcedTarget(PlayerEntity p) { forced = p; }

    public PlayerEntity target() { return isEnabled() ? target : null; }

    public boolean busy() {
        return isEnabled() && target != null && (current != null || System.currentTimeMillis() < holdUntil);
    }

    public boolean engaged() {
        return isEnabled() && target != null && !fast && (current != null || !placed.isEmpty() || System.currentTimeMillis() < holdUntil);
    }

    public boolean airBlocked() {
        return switch (airPlace.get()) {
            case Off -> true;
            case Normal -> normalFails >= 3;
            case Swap -> swapFails >= 3;
            case Auto -> normalFails >= 3 && swapFails >= 3;
        };
    }

    public static boolean hasSupplies() {
        if (mc.player == null) return false;
        boolean crystals = mc.player.getOffHandStack().isOf(Items.END_CRYSTAL) || InvUtil.findHotbar(Items.END_CRYSTAL) != -1;
        return crystals && InvUtil.findHotbar(Items.OBSIDIAN) != -1;
    }

    @Override
    protected void onEnable() {
        crystalsPlaced = crystalsBroken = 0;
        lastWhy = null;
    }

    private boolean ownsAura, followSword;

    private void driveFollow() {
        ElytraAura aura = Bali.MODULES.get(ElytraAura.class);
        if (!follow.on() || Bali.MODULES.get(ElytraPvPBot.class).isEnabled()) return;
        if (!aura.isEnabled() && target != null) {
            aura.setEnabled(true);
            ownsAura = true;
        }
        boolean sword = target != null && fast;
        if (sword != followSword) {
            followSword = sword;
            dbg(sword ? "follow: target too fast for crystals, sword formation" : "follow: crystal formation");
        }
        aura.setStyle(sword ? ElytraAura.Style.Sword : ElytraAura.Style.Crystal);
        aura.setForcedTarget(target);
    }

    @Override
    protected void onDisable() {
        if (!Bali.MODULES.get(ElytraPvPBot.class).isEnabled()) {
            ElytraAura aura = Bali.MODULES.get(ElytraAura.class);
            if (ownsAura && aura.isEnabled()) aura.setEnabled(false);
            aura.setStyle(ElytraAura.Style.Sword);
            aura.setForcedTarget(null);
        }
        ownsAura = false;
        target = null;
        awaitingSpawn.clear();
        current = null;
        track.clear();
        placed.clear();
        attacked.clear();
        awaitingPing.clear();
        afterPong.clear();
        spawnPos.clear();
        airClicks.clear();
        holdUntil = 0;
    }

    private static void dbg(String msg) {
        Recorder.log("AIRC", msg);
    }

    private void why(String msg) {
        if (msg.equals(lastWhy)) return;
        lastWhy = msg;
        dbg(msg);
    }

    @EventHandler(priority = 45)
    private void onTick(Events.TickPre e) {
        if (nullCheck()) return;
        if (placeTimer > 0) placeTimer--;
        long now = System.currentTimeMillis();
        double rtt = Latency.rttMs();
        placed.values().removeIf(t -> now - t > 1500);
        attacked.values().removeIf(t -> now - t > Math.max(100, rtt * 1.5 + 50));
        if (spawnPos.size() > 64) spawnPos.clear();
        awaitingSpawn.values().removeIf(t -> now - t > rtt * 2 + 250);
        checkAirClicks(now, rtt);

        current = null;
        target = pickTarget();
        track.update(target);
        if (target != null) tooFast();
        driveFollow();
        if (target == null) {
            holdUntil = 0;
            return;
        }
        if (airOnly.on() && target.isOnGround()) {
            why("waiting: target on the ground (Air Only)");
            return;
        }
        if (Bali.MODULES.get(AutoCrystal.class).busy()) {
            why("waiting: AutoCrystal is working a spot");
            return;
        }
        if (pauseEating.on() && (mc.player.isUsingItem() && !mc.player.getActiveItem().isOf(Items.END_CRYSTAL)
            || Bali.MODULES.get(dev.bali.module.player.AutoEat.class).isEating())) {
            why("paused: eating");
            return;
        }
        boolean offCrystals = mc.player.getOffHandStack().isOf(Items.END_CRYSTAL);
        int cSlot = offCrystals ? -1 : InvUtil.findHotbar(Items.END_CRYSTAL);
        if (!offCrystals && cSlot == -1) {
            why("no crystals in the hotbar or offhand");
            return;
        }
        int oSlot = InvUtil.findHotbar(Items.OBSIDIAN);

        boolean cooling = holdForCooldown();
        EndCrystalEntity crystal = cooling ? null : bestCrystal();
        if (crystal != null) {
            breakCrystal(crystal);
            return;
        }
        if (now < holdUntil && holdSpot != null && placed.containsKey(holdSpot)) {
            Bali.ROTATIONS.rotate(holdYaw, holdPitch, RotationPriority.AIR_CRYSTAL, null);
            return;
        }
        holdUntil = 0;
        if (placeTimer > 0) return;
        if (awaitingSpawn.size() >= 2) return;
        if (fast) {
            why(String.format(Locale.ROOT, "waiting: target at %.0f b/s, faster than Max Target Speed", track.velocity().length() * 20));
            return;
        }
        if (cooling && target.hurtTime - (Latency.rttMs() + 50) / 50.0 > breakTicks() + 1) return;

        Spot s = bestSpot(oSlot);
        if (s == null) return;
        current = s;
        Vec3d eye = aimEye();
        float[] rot = RotationUtil.rotationsTo(eye, s.hit);
        Hand cHand = offCrystals ? Hand.OFF_HAND : Hand.MAIN_HAND;
        Bali.ROTATIONS.rotate(rot[0], rot[1], RotationPriority.AIR_CRYSTAL, () -> place(s, oSlot, cHand, cSlot));
    }

    private PlayerEntity pickTarget() {
        double range = follow.on() && !Bali.MODULES.get(ElytraPvPBot.class).isEnabled() ? Math.max(targetRange.getD(), followRange.getD()) : targetRange.getD();
        double maxSq = range * range;
        if (forced != null && valid(forced, maxSq * 4)) return forced;
        if (target != null && valid(target, maxSq * 1.3)) return target;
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

    private boolean tooFast() {
        double bps = track.velocity().length() * 20;
        fast = fast ? bps > maxSpeed.getD() - 3 : bps > maxSpeed.getD();
        return fast;
    }

    private boolean fast;

    private boolean holdForCooldown() {
        return hurtSync.on() && target.hurtTime > 0 && target.hurtTime * 50.0 > Latency.rttMs() + 50;
    }

    private Vec3d aimEye() {
        return mc.player.getEyePos().add(ourStep());
    }

    private Vec3d ourStep() {
        Vec3d planned = dev.bali.util.GrimBoost.plannedVelocity();
        if (planned != null) return planned;
        Vec3d v = mc.player.getVelocity();
        return mc.player.isOnGround() ? new Vec3d(v.x, 0, v.z) : v;
    }

    private static double breakTicks() {
        return Latency.rttTicks() + 1.5;
    }

    private static double explodeTicks() {
        return Latency.rttTicks() * 2 + 4.5;
    }

    private enum Kind { CRYSTAL, SUPPORT, AIR }

    private record Spot(BlockPos base, Kind kind, Direction side, Vec3d hit, BlockPos clicked, AirMethod method,
                        float damage, float self, boolean locked) {}

    private record Cand(BlockPos base, Kind kind, double est) {}

    private Spot bestSpot(int oSlot) {
        Vec3d eye = aimEye();
        Vec3d step = ourStep();
        double tb = breakTicks(), te = explodeTicks();
        Vec3d eyeAtBreak = mc.player.getEyePos().add(step.multiply(tb + 1));
        Box selfAtBreak = mc.player.getBoundingBox().offset(step.multiply(tb + 1));
        Vec3d tgtAtExp = track.predict(te);
        Box tgtBoxAtExp = track.boxAt(te);
        double lag = Latency.viewLagTicks();
        AirMethod method = airMethod();

        List<Box> bodies = new ArrayList<>();
        for (int k = 0; k <= 6; k++) bodies.add(mc.player.getBoundingBox().offset(step.multiply(k)).expand(0.15));
        for (double k = 0; k <= lag + 2; k += 1) bodies.add(track.boxAt(k).expand(0.1));

        double pr = placeRange.getD() - 0.05, br = breakRange.getD() - 0.15;
        int r = (int) Math.ceil(pr);
        BlockPos center = BlockPos.ofFloored(eye);
        List<Cand> cands = new ArrayList<>();
        int nAir = 0, nRange = 0, nBody = 0;
        for (int x = -r; x <= r; x++) {
            for (int y = -r; y <= r; y++) {
                for (int z = -r; z <= r; z++) {
                    BlockPos base = center.add(x, y, z);
                    Box baseBox = new Box(base);
                    if (eye.distanceTo(RotationUtil.closestPoint(baseBox, eye)) > pr) continue;
                    BlockState st = mc.world.getBlockState(base);
                    Kind kind;
                    if (st.isOf(Blocks.OBSIDIAN) || st.isOf(Blocks.BEDROCK)) kind = Kind.CRYSTAL;
                    else if (st.isAir() && oSlot != -1) kind = Kind.AIR;
                    else continue;
                    BlockPos up = base.up();
                    if (!mc.world.getBlockState(up).isAir()) continue;
                    Vec3d crystal = new Vec3d(up.getX() + 0.5, up.getY(), up.getZ() + 0.5);
                    if (eyeAtBreak.distanceTo(RotationUtil.closestPoint(crystalBox(crystal), eyeAtBreak)) > br) { nRange++; continue; }
                    double dt = crystal.distanceTo(tgtAtExp);
                    if (dt > 7) continue;
                    Box space = new Box(up.getX(), up.getY(), up.getZ(), up.getX() + 1, up.getY() + 2, up.getZ() + 1);
                    if (blocked(bodies, kind == Kind.CRYSTAL ? null : baseBox, space)) { nBody++; continue; }
                    if (kind == Kind.AIR) {
                        if (support.on() && BlockUtil.placeInfo(base, true, pr) != null) kind = Kind.SUPPORT;
                        else if (method == null) { nAir++; continue; }
                    }
                    double ds = crystal.distanceTo(selfAtBreak.getCenter().add(0, -selfAtBreak.getLengthY() / 2, 0));
                    if (ds < 1.5) continue;
                    double est = rawDamage(dt) - rawDamage(ds) * 0.5 - (kind == Kind.CRYSTAL ? 0 : 1);
                    if (tgtBoxAtExp.maxY <= up.getY() + 0.05) est *= 0.2;
                    cands.add(new Cand(base, kind, est));
                }
            }
        }
        if (cands.isEmpty()) {
            why(String.format(Locale.ROOT, "no spot: target %.1f away at %.0f b/s, explodes %.1f ticks ahead | out of break reach %d, in the way %d, air place %s %d",
                mc.player.distanceTo(target), track.velocity().length() * 20, te, nRange, nBody, method == null ? "blocked" : method.name(), nAir));
            return null;
        }
        cands.sort((a, b) -> Double.compare(b.est, a.est));

        float need = requiredDamage();
        float hp = DamageUtil.health(mc.player);
        Spot best = null;
        double bestScore = -Double.MAX_VALUE;
        float bestLow = 0;
        int checked = 0, nSelf = 0, nRatio = 0, nClick = 0;
        for (Cand c : cands) {
            if (checked++ >= 12) break;
            BlockPos up = c.base.up();
            Vec3d crystal = new Vec3d(up.getX() + 0.5, up.getY(), up.getZ() + 0.5);
            BlockPos solid = c.kind == Kind.CRYSTAL ? null : c.base;
            float dmg = DamageUtil.crystalDamage(target, tgtBoxAtExp, crystal, null, solid);
            float self = Math.max(DamageUtil.crystalDamage(mc.player, selfAtBreak, crystal, null, solid),
                DamageUtil.selfCrystalDamage(crystal, tb + 1, solid));
            if (dmg < need) { bestLow = Math.max(bestLow, dmg); continue; }
            if (self > maxSelf.getF() || antiSuicide.on() && self >= hp - SUICIDE_MARGIN) { nSelf++; continue; }
            if (ratio.getD() > 0 && dmg < self * ratio.getF() && DamageUtil.health(target) > facePlace.getF()) { nRatio++; continue; }
            Spot s = click(c, eye, crystal, dmg, self, method);
            if (s == null) { nClick++; continue; }
            double score = dmg - self * 0.5 + (s.locked ? 1 : 0) - (c.kind == Kind.CRYSTAL ? 0 : 0.5);
            if (score > bestScore) {
                bestScore = score;
                best = s;
            }
        }
        if (best == null) {
            why(String.format(Locale.ROOT, "no spot: %d candidates, best too-low damage %.1f (need %.1f); of the best 12: %d too much self damage (hp %.1f), %d under Ratio, %d no face to click | target %.0f b/s",
                cands.size(), bestLow, need, nSelf, hp, nRatio, nClick, track.velocity().length() * 20));
        } else {
            lastWhy = null;
        }
        return best;
    }

    private boolean blocked(List<Box> bodies, Box baseBox, Box space) {
        for (Box b : bodies) {
            if (b.intersects(space) || baseBox != null && b.intersects(baseBox)) return true;
        }
        Box all = baseBox == null ? space : space.union(baseBox);
        for (Entity e : mc.world.getOtherEntities(null, all)) {
            if (!e.isAlive() || e.isSpectator()) continue;
            if (e instanceof EndCrystalEntity c && attacked.containsKey(c.getId())) continue;
            if (e.getBoundingBox().intersects(space) || baseBox != null && e.getBoundingBox().intersects(baseBox)) return true;
        }
        return false;
    }

    private static double rawDamage(double d) {
        double impact = Math.max(0, 1 - d / 12);
        return (impact * impact + impact) / 2 * 7 * 12 + 1;
    }

    private float requiredDamage() {
        return DamageUtil.health(target) <= facePlace.getF() ? 1.5f : minDamage.getF();
    }

    private static final double[] GRID = {0.5, 0.35, 0.65, 0.2, 0.8};

    private Spot click(Cand c, Vec3d eye, Vec3d crystal, float dmg, float self, AirMethod method) {
        BlockPos base = c.base;
        if (c.kind == Kind.SUPPORT) {
            BlockUtil.PlaceInfo info = BlockUtil.placeInfo(base, true, placeRange.getD() - 0.05);
            if (info == null) return null;
            return new Spot(base, Kind.SUPPORT, info.side(), info.hitVec(), info.neighbor(), null, dmg, self, false);
        }
        Box cbox = crystalBox(crystal);
        double reach = Math.min(breakRange.getD(), 3.0) - 0.05;
        double pr = placeRange.getD() - 0.05;
        Spot best = null;
        double bestOff = Double.MAX_VALUE;
        for (Direction d : Direction.values()) {
            if (!BlockUtil.faceVisible(eye, base, d)) continue;
            if (c.kind == Kind.CRYSTAL && d != Direction.UP && !mc.world.getBlockState(base.offset(d)).isReplaceable()) continue;
            for (double u : GRID) {
                for (double v : GRID) {
                    Vec3d p = facePoint(base, d, u, v);
                    if (eye.distanceTo(p) > pr) continue;
                    Vec3d dir = p.subtract(eye);
                    double enter = RotationUtil.rayBox(eye, dir, cbox);
                    boolean locked = enter >= 0 && enter <= reach;
                    double edge = Math.abs(u - 0.5) + Math.abs(v - 0.5);
                    double off = (locked ? enter : 10) + edge * 2;
                    if (off < bestOff) {
                        bestOff = off;
                        best = new Spot(base, c.kind, d, p, base, c.kind == Kind.AIR ? method : null, dmg, self, locked);
                    }
                }
            }
        }
        return best;
    }

    private static Vec3d facePoint(BlockPos pos, Direction d, double u, double v) {
        double x = pos.getX(), y = pos.getY(), z = pos.getZ();
        return switch (d.getAxis()) {
            case Y -> new Vec3d(x + u, y + (d == Direction.UP ? 1 : 0), z + v);
            case X -> new Vec3d(x + (d == Direction.EAST ? 1 : 0), y + u, z + v);
            case Z -> new Vec3d(x + u, y + v, z + (d == Direction.SOUTH ? 1 : 0));
        };
    }

    private void place(Spot s, int oSlot, Hand cHand, int cSlot) {
        if (GrimTick.otherClicked()) return;
        long now = System.currentTimeMillis();
        BlockHitResult hit = new BlockHitResult(s.hit, s.side, s.clicked, false);
        switch (s.kind) {
            case SUPPORT -> {
                InvUtil.silentSwap(oSlot, () -> {
                    mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
                    mc.player.swingHand(Hand.MAIN_HAND);
                });
                dbg("support obsidian at " + s.base.toShortString() + " against " + s.clicked.toShortString());
                GrimTick.markOther();
                return;
            }
            case AIR -> {
                airClick(hit, oSlot, s.method);
                airClicks.add(new AirClick(s.base, now, s.method));
                dbg(String.format(Locale.ROOT, "air obsidian (%s) at %s face %s", s.method, s.base.toShortString(), s.side));
            }
            default -> {}
        }
        Runnable crystal = () -> {
            mc.interactionManager.interactBlock(mc.player, cHand, hit);
            mc.player.swingHand(cHand);
        };
        if (cHand == Hand.OFF_HAND) crystal.run();
        else InvUtil.silentSwap(cSlot, crystal);
        GrimTick.markOther();
        placed.put(s.base.up(), now);
        awaitingSpawn.put(s.base.up(), now);
        placeTimer = placeDelay.getI();
        crystalsPlaced++;
        renderSpot = s;
        renderTime = now;
        dbg(String.format(Locale.ROOT, "crystal on %s (%s) dmg=%.1f self=%.1f lock=%b rtt=%.0f target %.0f b/s | server rot %.1f,%.1f",
            s.base.toShortString(), s.kind, s.damage, s.self, s.locked, Latency.rttMs(), track.velocity().length() * 20,
            Bali.ROTATIONS.serverYaw(), Bali.ROTATIONS.serverPitch()));
        if (holdAim.on() && s.locked && mc.player.getVelocity().horizontalLength() < 0.5) {
            holdYaw = Bali.ROTATIONS.serverYaw();
            holdPitch = Bali.ROTATIONS.serverPitch();
            holdSpot = s.base.up();
            holdUntil = now + (long) (Latency.rttMs() * 1.5 + 150);
        }
    }

    private void airClick(BlockHitResult hit, int oSlot, AirMethod method) {
        if (method == AirMethod.Swap) {
            InvUtil.silentSwap(oSlot, () -> {
                mc.getNetworkHandler().sendPacket(new PlayerActionC2SPacket(PlayerActionC2SPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ORIGIN, Direction.DOWN));
                mc.interactionManager.interactBlock(mc.player, Hand.OFF_HAND, hit);
                mc.getNetworkHandler().sendPacket(new HandSwingC2SPacket(Hand.OFF_HAND));
                mc.getNetworkHandler().sendPacket(new PlayerActionC2SPacket(PlayerActionC2SPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ORIGIN, Direction.DOWN));
            });
        } else {
            InvUtil.silentSwap(oSlot, () -> {
                mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
                mc.player.swingHand(Hand.MAIN_HAND);
            });
        }
    }

    private AirMethod airMethod() {
        AirMethod m = switch (airPlace.get()) {
            case Off -> null;
            case Normal -> normalFails < 3 ? AirMethod.Normal : null;
            case Swap -> swapFails < 3 ? AirMethod.Swap : null;
            case Auto -> normalFails < 3 ? AirMethod.Normal : swapFails < 3 ? AirMethod.Swap : null;
        };
        if (m != null || airPlace.is(AirMethod.Off)) return m;
        long now = System.currentTimeMillis();
        if (blockedSince == 0) blockedSince = now;
        if (!blockedNotified) {
            blockedNotified = true;
            dev.bali.util.ChatUtil.info("AirCrystal: the server undoes air-placed obsidian here; only existing obsidian and blocks next to something are used (retrying every 15 s)");
            Bali.MODULES.get(dev.bali.module.client.Notifications.class).alert(Formatting.YELLOW + "AirCrystal" + Formatting.GRAY + ": air place blocked", false);
        }
        if (now - blockedSince > 15_000) {
            blockedSince = now;
            if (airPlace.is(AirMethod.Swap)) swapFails = 2;
            else normalFails = 2;
            if (airPlace.is(AirMethod.Auto)) swapFails = 2;
            return airPlace.is(AirMethod.Swap) ? AirMethod.Swap : AirMethod.Normal;
        }
        return null;
    }

    private void checkAirClicks(long now, double rtt) {
        long wait = (long) Math.max(350, rtt * 2 + 150);
        airClicks.removeIf(c -> {
            if (now - c.at < wait) return false;
            boolean ok = mc.world.getBlockState(c.pos).isOf(Blocks.OBSIDIAN);
            if (c.method == AirMethod.Swap) {
                if (ok) { swapOk++; swapFails = 0; } else swapFails++;
            } else {
                if (ok) { normalOk++; normalFails = 0; } else normalFails++;
            }
            if (ok) {
                blockedSince = 0;
                blockedNotified = false;
            }
            dbg(String.format(Locale.ROOT, "air place %s at %s: %s (normal %d ok %d failing, swap %d ok %d failing)",
                c.method, c.pos.toShortString(), ok ? "kept" : "UNDONE", normalOk, normalFails, swapOk, swapFails));
            return true;
        });
    }

    private EndCrystalEntity bestCrystal() {
        Vec3d eye = aimEye();
        Box self = mc.player.getBoundingBox().offset(ourStep());
        Box tgt = track.boxAt(Latency.viewLagTicks());
        float need = requiredDamage();
        float hp = DamageUtil.health(mc.player);
        EndCrystalEntity best = null;
        float bestDmg = 0;
        for (Entity ent : mc.world.getEntities()) {
            if (!(ent instanceof EndCrystalEntity c) || !c.isAlive() || attacked.containsKey(c.getId())) continue;
            boolean ours = placed.containsKey(c.getBlockPos());
            Box box = crystalBox(c.getEntityPos());
            double reachTo = eye.distanceTo(RotationUtil.closestPoint(box.contract(0.05), eye));
            if (reachTo > breakRange.getD() - 0.05) {
                if (ours) skipped(c, String.format(Locale.ROOT, "out of reach (%.2f)", reachTo));
                continue;
            }
            float s = Math.max(DamageUtil.crystalDamage(mc.player, self, c.getEntityPos(), null),
                DamageUtil.selfCrystalDamage(c.getEntityPos(), Latency.rttTicks() / 2 + 1.5, null));
            if (s > maxSelf.getF() || antiSuicide.on() && s >= hp - SUICIDE_MARGIN) {
                if (ours) skipped(c, String.format(Locale.ROOT, "self damage %.1f", s));
                continue;
            }
            float d = Math.min(DamageUtil.crystalDamage(target, tgt, c.getEntityPos(), null),
                DamageUtil.crystalDamage(target, target.getBoundingBox(), c.getEntityPos(), null));
            if (ours && d < 1.5f) skipped(c, String.format(Locale.ROOT, "target damage %.1f (%.1f from it)", d, tgt.getCenter().distanceTo(c.getEntityPos())));
            if (ratio.getD() > 0 && d < s * ratio.getF() && DamageUtil.health(target) > facePlace.getF()) {
                if (ours) skipped(c, String.format(Locale.ROOT, "%.1f to them is under Ratio x %.1f to us", d, s));
                continue;
            }
            if ((d >= need || ours && d >= 1.5f) && d > bestDmg) {
                bestDmg = d;
                best = c;
            }
        }
        return best;
    }

    private final java.util.Set<Integer> skipLogged = new java.util.HashSet<>();

    private void skipped(EndCrystalEntity c, String why) {
        if (!Recorder.active() || !skipLogged.add(c.getId())) return;
        if (skipLogged.size() > 256) skipLogged.clear();
        dbg("not breaking our crystal id=" + c.getId() + " at " + c.getBlockPos().toShortString() + ": " + why);
    }

    private void breakCrystal(EndCrystalEntity c) {
        Box box = crystalBox(c.getEntityPos());
        Vec3d eye = aimEye();
        int id = c.getId();
        Vec3d pos = c.getEntityPos();
        if (serverLooksAt(mc.player.getEyePos(), box) && serverLooksAt(eye, box)) {
            if (attack(id, c, pos, "tick")) Bali.ROTATIONS.rotate(Bali.ROTATIONS.serverYaw(), Bali.ROTATIONS.serverPitch(), RotationPriority.AIR_CRYSTAL, null);
            return;
        }
        Vec3d aim = eye.distanceTo(box.getCenter()) <= breakRange.getD() + 0.6 ? box.getCenter()
            : RotationUtil.closestPoint(box.contract(0.5), eye);
        float[] r = RotationUtil.rotationsTo(eye, aim);
        Bali.ROTATIONS.rotate(r[0], r[1], RotationPriority.AIR_CRYSTAL, () -> attack(id, c, pos, "rotated"));
    }

    private boolean attack(int id, Entity entity, Vec3d pos, String how) {
        if (mc.getNetworkHandler() == null || attacked.containsKey(id) || GrimTick.otherClicked()) return false;
        if (!serverLooksAt(mc.player.getEyePos(), crystalBox(pos))) {
            dbg("break id=" + id + " skipped: server look is not on it");
            return false;
        }
        Entity e = entity;
        if (e == null) {
            e = new EndCrystalEntity(mc.world, pos.x, pos.y, pos.z);
            e.setId(id);
        }
        mc.getNetworkHandler().sendPacket(PlayerInteractEntityC2SPacket.attack(e, mc.player.isSneaking()));
        mc.getNetworkHandler().sendPacket(new HandSwingC2SPacket(Hand.MAIN_HAND));
        GrimTick.markOther();
        attacked.put(id, System.currentTimeMillis());
        crystalsBroken++;
        if (target != null) {
            dbg(String.format(Locale.ROOT, "break id=%d (%s) target %.1f from it, us %.1f", id, how,
                target.getEntityPos().distanceTo(pos), mc.player.getEntityPos().distanceTo(pos)));
        }
        return true;
    }

    private static Box crystalBox(Vec3d pos) {
        return new Box(pos.x - 1, pos.y, pos.z - 1, pos.x + 1, pos.y + 2, pos.z + 1).contract(0.02);
    }

    private boolean serverLooksAt(Vec3d eye, Box box) {
        double d = RotationUtil.rayBox(eye, Bali.ROTATIONS.serverYaw(), Bali.ROTATIONS.serverPitch(), box);
        return d >= 0 && d <= breakRange.getD() - 0.02;
    }

    @EventHandler
    private void onReceive(Events.PacketReceive e) {
        if (mc.player == null) return;
        if (e.packet instanceof CommonPingS2CPacket ping) {
            if (awaitingPing.isEmpty()) return;
            List<Integer> ids = new ArrayList<>();
            Integer id;
            while ((id = awaitingPing.poll()) != null) ids.add(id);
            afterPong.put(ping.getParameter(), ids);
            return;
        }
        if (!(e.packet instanceof EntitySpawnS2CPacket p) || p.getEntityType() != EntityType.END_CRYSTAL) return;
        BlockPos pos = BlockPos.ofFloored(p.getX(), p.getY(), p.getZ());
        if (!placed.containsKey(pos)) return;
        awaitingSpawn.remove(pos);
        spawnPos.put(p.getEntityId(), new Vec3d(p.getX(), p.getY(), p.getZ()));
        awaitingPing.add(p.getEntityId());
    }

    @EventHandler
    private void onSend(Events.PacketSend e) {
        if (!(e.packet instanceof CommonPongC2SPacket pong)) return;
        List<Integer> ids = afterPong.remove(pong.getParameter());
        if (ids == null) return;
        mc.send(() -> {
            for (int id : ids) instantBreak(id);
        });
    }

    private void instantBreak(int id) {
        if (mc.world == null || mc.player == null || !isEnabled() || target == null) return;
        Vec3d pos = spawnPos.remove(id);
        Entity ent = mc.world.getEntityById(id);
        if (pos == null || ent != null && !ent.isAlive()) return;
        if (holdForCooldown()) return;
        float s = DamageUtil.selfCrystalDamage(pos, Latency.rttTicks() / 2 + 1.5, null);
        if (s > maxSelf.getF() || antiSuicide.on() && s >= DamageUtil.health(mc.player) - SUICIDE_MARGIN) return;
        if (attack(id, ent, pos, "pong")) holdUntil = 0;
    }

    @EventHandler
    private void onRender(Events.Render3D e) {
        if (!render.on()) return;
        Spot s = current != null ? current : renderSpot;
        if (s == null) return;
        long age = current != null ? 0 : System.currentTimeMillis() - renderTime;
        if (age > 600) return;
        float fade = 1f - MathHelper.clamp(age / 600f, 0f, 1f);
        Render3D.box(new Box(s.base), color.withAlpha((int) (color.a() * fade)), color.withAlpha((int) (255 * fade)), 1.5f);
        BlockPos up = s.base.up();
        Render3D.box(new Box(up.getX() + 0.25, up.getY(), up.getZ() + 0.25, up.getX() + 0.75, up.getY() + 0.5, up.getZ() + 0.75),
            color.withAlpha((int) (color.a() * fade)), color.withAlpha((int) (255 * fade)), 1f);
    }

    public int crystalsPlaced() { return crystalsPlaced; }
    public int crystalsBroken() { return crystalsBroken; }
    public int airKept() { return normalOk + swapOk; }
}
