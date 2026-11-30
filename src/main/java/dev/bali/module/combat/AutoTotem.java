package dev.bali.module.combat;

import dev.bali.event.EventHandler;
import dev.bali.event.events.Events;
import dev.bali.module.Category;
import dev.bali.module.Module;
import dev.bali.setting.BoolSetting;
import dev.bali.setting.EnumSetting;
import dev.bali.setting.NumberSetting;
import dev.bali.util.ClickGate;
import dev.bali.util.DamageUtil;
import dev.bali.util.InvUtil;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.entity.Entity;
import net.minecraft.entity.decoration.EndCrystalEntity;
import net.minecraft.item.Item;
import net.minecraft.item.Items;

public final class AutoTotem extends Module {
    public enum Mode { Totem, Smart }
    public enum Fallback { Crystal, Gapple }

    private final EnumSetting<Mode> mode = mode("Mode", Mode.Totem, "Totem always, or Smart offhand");
    private final EnumSetting<Fallback> fallback = mode("Fallback", Fallback.Crystal, "Item to hold when safe (Smart)");
    private final NumberSetting health = number("Health", 16, 1, 36, 0.5, "Totem below this health+absorption (Smart)");
    private final BoolSetting crystalCheck = bool("Crystal Check", true, "Totem if a nearby crystal could kill you (Smart, and KillAura Offhand Gap)");
    private final BoolSetting elytraCheck = bool("Elytra Check", true, "Totem while flying (Smart, and KillAura Offhand Gap)");
    private final BoolSetting fallCheck = bool("Fall Check", true, "Totem if the fall could kill you (Smart, and KillAura Offhand Gap)");
    private final BoolSetting gappleSword = bool("Sword Gap", true, "Hold a gapple when holding a sword and right-clicking (Smart)");
    private final NumberSetting delay = number("Delay", 0, 0, 10, 1, "Ticks between swaps");
    private final BoolSetting closePacket = bool("Close Packet", false, "Send an inventory close after swapping");
    private final BoolSetting hotbarSwap = bool("Hotbar Swap", true, "After a pop, take a hotbar totem with the offhand key: instant, even while moving");
    private final BoolSetting stageHotbar = bool("Stage Hotbar", false, "Keep a spare totem in an empty hotbar slot, so the refill after a pop is the instant offhand key swap (off: a totem you keep in the hotbar yourself is used the same way)");

    private int timer;
    private volatile Hand popHand;
    private long lastStageHold;

    @EventHandler(priority = 2000)
    private void onReceive(Events.PacketReceive e) {
        if (!(e.packet instanceof net.minecraft.network.packet.s2c.play.EntityStatusS2CPacket p) || p.getStatus() != 35) return;
        if (mc.player == null || mc.world == null || p.getEntity(mc.world) != mc.player) return;
        popHand = mc.player.getMainHandStack().isOf(Items.TOTEM_OF_UNDYING) ? Hand.MAIN_HAND
            : mc.player.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING) ? Hand.OFF_HAND : null;
    }

    public AutoTotem() {
        super("AutoTotem", "Keeps a totem in the offhand", Category.COMBAT);
    }

    @Override
    public String getInfo() { return String.valueOf(InvUtil.count(Items.TOTEM_OF_UNDYING)); }

    @EventHandler(priority = 100)
    private void onTick(Events.TickPre e) {
        if (timer > 0) { timer--; return; }
        doSwap();
    }

    @EventHandler(priority = 100)
    private void onPop(Events.TotemPop e) {
        if (e.player != mc.player) return;
        Hand used = popHand;
        popHand = null;
        if (used != null && !mc.player.getStackInHand(used).isOf(Items.TOTEM_OF_UNDYING)) used = null;
        if (used != null) {
            ItemStack st = mc.player.getStackInHand(used);
            if (st.getCount() <= 1) mc.player.setStackInHand(used, ItemStack.EMPTY);
            else st.decrement(1);
            dev.bali.module.client.Recorder.log("TOTEM", "popped: " + used + " totem used, refilling now");
        }
        timer = 0;
        doSwap();
    }

    private void doSwap() {
        if (!InvUtil.canClickInventory() || mc.player.isCreative()) return;
        Item wanted = wantedItem();
        if (mc.player.getOffHandStack().isOf(wanted)) {
            stage();
            return;
        }

        int slot = InvUtil.findInventory(wanted);
        if (slot == -1 && wanted != Items.TOTEM_OF_UNDYING) {
            wanted = Items.TOTEM_OF_UNDYING;
            if (mc.player.getOffHandStack().isOf(wanted)) return;
            slot = InvUtil.findInventory(wanted);
        }
        if (slot == -1) return;

        int hot = wanted == Items.TOTEM_OF_UNDYING ? InvUtil.findHotbar(Items.TOTEM_OF_UNDYING) : slot < 9 ? slot : -1;
        if (dev.bali.module.client.Recorder.active()) dev.bali.module.client.Recorder.log("TOTEM", "refill: inventory slot " + slot + ", hotbar totem " + hot
            + ", selected " + InvUtil.selected() + ", hotbar0=" + mc.player.getInventory().getStack(0).getItem() + ", using=" + mc.player.isUsingItem());
        if (hot != -1 && hotbarSwap.on() && offhandKeySwap(hot)) {
            timer = delay.getI();
            dev.bali.module.client.Recorder.log("TOTEM", "offhand key swap from hotbar slot " + hot);
            return;
        }
        if (!ClickGate.tryClick()) return;
        InvUtil.swapClick(InvUtil.toScreenSlot(slot), 40);
        if (closePacket.on()) InvUtil.closeInventoryPacket();
        timer = delay.getI();
    }

    private boolean offhandKeySwap(int slot) {
        if (mc.player.isUsingItem() || mc.interactionManager.isBreakingBlock() || mc.getNetworkHandler() == null) return false;
        InvUtil.silentSwap(slot, () -> mc.getNetworkHandler().sendPacket(
            new PlayerActionC2SPacket(PlayerActionC2SPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ORIGIN, Direction.DOWN)));
        ItemStack hot = mc.player.getInventory().getStack(slot);
        mc.player.getInventory().setStack(slot, mc.player.getOffHandStack());
        mc.player.setStackInHand(Hand.OFF_HAND, hot);
        return true;
    }

    private void stage() {
        if (!stageHotbar.on() || !wantedItem().equals(Items.TOTEM_OF_UNDYING) || InvUtil.findHotbar(Items.TOTEM_OF_UNDYING) != -1) return;
        int empty = -1;
        for (int i = 0; i < 9; i++) {
            if (i != InvUtil.selected() && mc.player.getInventory().getStack(i).isEmpty()) {
                empty = i;
                break;
            }
        }
        if (empty == -1) return;
        int spare = -1;
        for (int i = 9; i < 36; i++) if (mc.player.getInventory().getStack(i).isOf(Items.TOTEM_OF_UNDYING)) { spare = i; break; }
        if (spare == -1) return;
        if (!mc.player.isGliding() && !ClickGate.ready() && System.currentTimeMillis() - lastStageHold < 2000) return;
        if (!ClickGate.tryClick()) {
            lastStageHold = System.currentTimeMillis();
            return;
        }
        InvUtil.swapClick(InvUtil.toScreenSlot(spare), empty);
        timer = Math.max(timer, 2);
        dev.bali.module.client.Recorder.log("TOTEM", "spare totem staged in hotbar slot " + empty);
    }

    private Item wantedItem() {
        Item gap = dev.bali.Bali.MODULES.get(KillAura.class).offhandGapple();
        if (gap != null && !danger()) return gap;
        if (mode.is(Mode.Totem)) return Items.TOTEM_OF_UNDYING;
        if (DamageUtil.health(mc.player) <= health.getF()) return Items.TOTEM_OF_UNDYING;
        if (danger()) return Items.TOTEM_OF_UNDYING;

        if (gappleSword.on() && mc.options.useKey.isPressed()
            && mc.player.getMainHandStack().isIn(net.minecraft.registry.tag.ItemTags.SWORDS)) {
            return Items.ENCHANTED_GOLDEN_APPLE;
        }
        return fallback.is(Fallback.Crystal) ? Items.END_CRYSTAL : Items.ENCHANTED_GOLDEN_APPLE;
    }

    private boolean danger() {
        if (elytraCheck.on() && mc.player.isGliding()) return true;
        if (fallCheck.on() && mc.player.fallDistance > 3 && mc.player.fallDistance - 3 >= DamageUtil.health(mc.player)) return true;
        return crystalCheck.on() && crystalDanger();
    }

    private boolean crystalDanger() {
        float hp = DamageUtil.health(mc.player);
        for (Entity ent : mc.world.getEntities()) {
            if (!(ent instanceof EndCrystalEntity c)) continue;
            if (c.squaredDistanceTo(mc.player) > 12 * 12) continue;
            if (DamageUtil.crystalDamage(mc.player, c.getEntityPos()) + 1f >= hp) return true;
        }
        return false;
    }
}
