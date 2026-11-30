package dev.bali.module.movement;

import dev.bali.Bali;
import dev.bali.event.EventHandler;
import dev.bali.event.events.Events;
import dev.bali.module.Category;
import dev.bali.module.Module;
import dev.bali.module.client.Recorder;
import dev.bali.setting.BoolSetting;
import dev.bali.setting.NumberSetting;
import dev.bali.util.ClickGate;
import dev.bali.util.InvUtil;
import dev.bali.util.MaceUtil;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.registry.tag.ItemTags;

public final class ElytraSwap extends Module {
    private final NumberSetting groundDelay = number("Ground Delay", 4, 0, 40, 1, "Ticks on the ground before the chestplate goes on (a bounce or a quick hop keeps the elytra)");
    private final BoolSetting onJump = bool("On Jump", true, "Elytra on as soon as you jump");
    private final BoolSetting onFall = bool("On Fall", true, "Elytra on when you fall more than 3 blocks without jumping (walked off an edge, knocked off)");

    private int groundTicks;
    private boolean wasOnGround, jumped;

    public ElytraSwap() {
        super("ElytraSwap", "Chestplate on when you land, elytra back on when you jump, so you can always just jump and fly", Category.MOVEMENT);
    }

    public boolean ownsChestSlot() { return isEnabled(); }

    @Override
    public String getInfo() {
        if (nullCheck()) return null;
        return MaceUtil.wearingElytra() ? "Elytra" : mc.player.getEquippedStack(EquipmentSlot.CHEST).isIn(ItemTags.CHEST_ARMOR) ? "Chest" : null;
    }

    @EventHandler
    private void onTick(Events.TickPre e) {
        if (nullCheck() || !InvUtil.canClickInventory() || !mc.player.currentScreenHandler.getCursorStack().isEmpty()) return;
        boolean onGround = mc.player.isOnGround();
        boolean justLeft = wasOnGround && !onGround;
        wasOnGround = onGround;
        if (dev.bali.util.CombatFlight.active() || Bali.MODULES.get(dev.bali.module.combat.ElytraMace.class).isEnabled()
            || Bali.MODULES.get(ElytraRecast.class).busy() || Bali.MODULES.get(dev.bali.module.combat.AntiMace.class).threat() != null) return;
        if (mc.player.isGliding() || mc.player.isTouchingWater() || mc.player.hasVehicle() || mc.player.getAbilities().flying) {
            groundTicks = 0;
            return;
        }
        boolean elytra = MaceUtil.wearingElytra();
        if (onGround) {
            jumped = false;
            groundTicks++;
            int chest = MaceUtil.findChestplate();
            if (elytra && groundTicks >= groundDelay.getI() && chest != -1 && gate() && MaceUtil.equipChest(chest)) {
                Recorder.log("ESWAP", "landed: chestplate on");
            }
            return;
        }
        groundTicks = 0;
        if (justLeft && mc.player.getVelocity().y > 0.1) jumped = true;
        if (elytra) return;
        int el = MaceUtil.findElytra();
        if (el == -1) return;
        boolean want = onJump.on() && jumped || onFall.on() && mc.player.fallDistance > 3;
        if (want && gate() && MaceUtil.equipChest(el)) {
            Recorder.log("ESWAP", (jumped ? "jumped" : "falling") + ": elytra on");
        }
    }

    private static boolean gate() {
        ClickGate.hold();
        return ClickGate.ready();
    }
}
