package dev.bali.module.player;

import dev.bali.Bali;
import dev.bali.event.EventHandler;
import dev.bali.event.events.Events;
import dev.bali.manager.RotationPriority;
import dev.bali.module.Category;
import dev.bali.module.Module;
import dev.bali.module.client.Recorder;
import dev.bali.setting.BoolSetting;
import dev.bali.setting.NumberSetting;
import dev.bali.util.BlockUtil;
import dev.bali.util.DamageUtil;
import dev.bali.util.InvUtil;
import net.minecraft.block.BlockState;
import net.minecraft.client.network.PendingUpdateManager;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.effect.StatusEffectUtil;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.c2s.play.HandSwingC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.Locale;

public final class PacketMine extends Module {
    private final NumberSetting range = number("Range", 4.5, 2, 6, 0.1, "Reach to the block (Grim: 4.5); further away the dig waits, past Range + 2 it is dropped");
    private final BoolSetting silent = bool("Swap", true, "Swap to the best tool for the last two ticks of the dig, then back (off: use what you hold)");
    private final BoolSetting rotate = bool("Rotate", true, "Look at the block for the start and the finish (Grim)");
    private final BoolSetting autoFinish = bool("Auto Finish", true, "Break it the moment it's ready (off: click it again to finish)");

    private BlockPos pos;
    private Direction face = Direction.UP;
    private double progress;
    private int ticks, finishTries;
    private boolean finishSent;
    private int swapBack = -1;

    public PacketMine() {
        super("PacketMine", "Click a block once: it's mined in the background and broken with your best tool when ready", Category.PLAYER);
    }

    @Override
    public String getInfo() { return pos == null ? null : Math.min(100, Math.round(progress * 100)) + "%"; }

    public BlockPos minePos() { return isEnabled() ? pos : null; }

    public double mineProgress() { return Math.min(1, progress); }

    @Override
    protected void onDisable() {
        if (pos != null) abort("disabled");
    }

    public boolean onAttackBlock(BlockPos target, Direction side) {
        if (!isEnabled() || nullCheck() || mc.player.isCreative() || mc.player.isSpectator()) return false;
        BlockState st = mc.world.getBlockState(target);
        if (st.isAir() || st.getHardness(mc.world, target) < 0) return false;
        if (st.calcBlockBreakingDelta(mc.player, mc.world, target) >= 1) return false;
        if (target.equals(pos)) {
            if (!autoFinish.on() && progress >= 1) finish();
            return true;
        }
        if (pos != null) abort("switched to another block");
        start(target, side);
        return true;
    }

    public boolean onUpdateBreaking(BlockPos target) {
        return isEnabled() && pos != null;
    }

    private void start(BlockPos target, Direction side) {
        pos = target.toImmutable();
        face = visibleFace(pos, side);
        progress = 0;
        ticks = 0;
        finishTries = 0;
        finishSent = false;
        Runnable send = () -> {
            sendAction(PlayerActionC2SPacket.Action.START_DESTROY_BLOCK, pos, face);
            mc.getNetworkHandler().sendPacket(new HandSwingC2SPacket(Hand.MAIN_HAND));
            Recorder.log("PMINE", "start " + pos.toShortString() + " face " + face + " " + mc.world.getBlockState(pos).getBlock().getName().getString());
        };
        if (rotate.on()) Bali.ROTATIONS.rotate(Vec3d.ofCenter(pos).add(Vec3d.of(face.getVector()).multiply(0.5)), RotationPriority.SCAFFOLD - 1, send);
        else send.run();
    }

    @EventHandler
    private void onTick(Events.TickPre e) {
        if (nullCheck() || pos == null) return;
        BlockState st = mc.world.getBlockState(pos);
        if (st.isAir() || !st.getFluidState().isEmpty() && st.isReplaceable()) {
            Recorder.log("PMINE", "done: " + pos.toShortString() + (finishSent ? "" : " (gone before we finished)"));
            pos = null;
            return;
        }
        double dist = mc.player.getEyePos().distanceTo(Vec3d.ofCenter(pos));
        if (dist > range.getD() + 2.5) {
            abort("out of range");
            return;
        }
        int slot = silent.on() ? bestTool(st) : InvUtil.selected();
        ticks++;
        progress = breakDelta(st, slot == -1 ? mc.player.getMainHandStack() : mc.player.getInventory().getStack(slot)) * ticks;
        if (finishSent && ++finishTries > 20) {
            Recorder.log("PMINE", "no break after finishing, restarting " + pos.toShortString());
            BlockPos p = pos;
            pos = null;
            start(p, face);
            return;
        }
        if (!finishSent && autoFinish.on() && dist <= range.getD()) {
            double delta = progress / ticks;
            if (swapBack == -1 && slot != -1 && slot != InvUtil.selected() && progress + delta >= 1) {
                swapBack = InvUtil.selected();
                InvUtil.select(slot);
            }
            if (progress >= 1 && (slot == -1 || slot == InvUtil.selected())) finish();
        }
    }

    private void finish() {
        BlockPos p = pos;
        Direction f = visibleFace(p, face);
        BlockState st = mc.world.getBlockState(p);
        int slot = silent.on() ? bestTool(st) : InvUtil.selected();
        Runnable send = () -> {
            if (!p.equals(pos)) return;
            Runnable stop = () -> {
                mc.getNetworkHandler().sendPacket(new HandSwingC2SPacket(Hand.MAIN_HAND));
                sendAction(PlayerActionC2SPacket.Action.STOP_DESTROY_BLOCK, p, f);
            };
            if (slot != -1 && slot != InvUtil.selected()) InvUtil.silentSwap(slot, stop);
            else stop.run();
            if (swapBack != -1) {
                InvUtil.select(swapBack);
                swapBack = -1;
            }
            finishSent = true;
            finishTries = 0;
            Recorder.log("PMINE", String.format(Locale.ROOT, "finish %s after %d ticks (progress %.2f, tool slot %d)", p.toShortString(), ticks, progress, slot));
        };
        if (rotate.on()) Bali.ROTATIONS.rotate(Vec3d.ofCenter(p).add(Vec3d.of(f.getVector()).multiply(0.5)), RotationPriority.SCAFFOLD - 1, send);
        else send.run();
    }

    private void abort(String why) {
        if (swapBack != -1 && !nullCheck()) {
            InvUtil.select(swapBack);
            swapBack = -1;
        }
        if (pos != null && mc.getNetworkHandler() != null) sendAction(PlayerActionC2SPacket.Action.ABORT_DESTROY_BLOCK, pos, face);
        Recorder.log("PMINE", "abort " + (pos == null ? "" : pos.toShortString()) + ": " + why);
        pos = null;
        progress = 0;
    }

    private void sendAction(PlayerActionC2SPacket.Action action, BlockPos p, Direction d) {
        try (PendingUpdateManager pending = ((dev.bali.mixin.ClientWorldAccessor) mc.world).bali$pendingUpdates().incrementSequence()) {
            mc.getNetworkHandler().sendPacket(new PlayerActionC2SPacket(action, p, d, pending.getSequence()));
        }
    }

    private Direction visibleFace(BlockPos p, Direction preferred) {
        Vec3d eye = mc.player.getEyePos();
        if (BlockUtil.faceVisible(eye, p, preferred)) return preferred;
        Direction best = preferred;
        double bestD = Double.MAX_VALUE;
        for (Direction d : Direction.values()) {
            if (!BlockUtil.faceVisible(eye, p, d)) continue;
            double dd = eye.squaredDistanceTo(Vec3d.ofCenter(p).add(Vec3d.of(d.getVector()).multiply(0.5)));
            if (dd < bestD) {
                bestD = dd;
                best = d;
            }
        }
        return best;
    }

    private int bestTool(BlockState st) {
        int best = -1;
        double bestDelta = 0;
        for (int i = 0; i < 9; i++) {
            double d = breakDelta(st, mc.player.getInventory().getStack(i));
            if (d > bestDelta) {
                bestDelta = d;
                best = i;
            }
        }
        return best;
    }

    private double breakDelta(BlockState st, ItemStack tool) {
        float hardness = st.getHardness(mc.world, pos == null ? BlockPos.ORIGIN : pos);
        if (hardness < 0) return 0;
        if (hardness == 0) return 1;
        float f = tool.getMiningSpeedMultiplier(st);
        if (f > 1) {
            int eff = DamageUtil.enchantLevel(tool, Enchantments.EFFICIENCY);
            if (eff > 0) f += eff * eff + 1;
        }
        if (StatusEffectUtil.hasHaste(mc.player)) f *= 1 + (StatusEffectUtil.getHasteAmplifier(mc.player) + 1) * 0.2f;
        if (mc.player.hasStatusEffect(StatusEffects.MINING_FATIGUE)) {
            f *= switch (mc.player.getStatusEffect(StatusEffects.MINING_FATIGUE).getAmplifier()) {
                case 0 -> 0.3f;
                case 1 -> 0.09f;
                case 2 -> 0.0027f;
                default -> 8.1E-4f;
            };
        }
        f *= (float) mc.player.getAttributeValue(EntityAttributes.BLOCK_BREAK_SPEED);
        if (mc.player.isSubmergedIn(FluidTags.WATER)) f *= (float) mc.player.getAttributeInstance(EntityAttributes.SUBMERGED_MINING_SPEED).getValue();
        if (!mc.player.isOnGround()) f /= 5;
        boolean harvest = !st.isToolRequired() || tool.isSuitableFor(st);
        return f / hardness / (harvest ? 30 : 100);
    }
}
