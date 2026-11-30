package dev.bali.module.player;

import dev.bali.Bali;
import dev.bali.module.Category;
import dev.bali.module.Module;
import dev.bali.setting.BoolSetting;
import dev.bali.util.ChatUtil;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Formatting;

public final class AntiDrop extends Module {
    private final BoolSetting mace = bool("Mace", true, "Never drop a mace");
    private final BoolSetting elytra = bool("Elytra", false, "Never drop an elytra");
    private final BoolSetting totems = bool("Totems", false, "Never drop totems");
    private final BoolSetting netherite = bool("Netherite", false, "Never drop netherite weapons, tools and armor");
    private final BoolSetting enchanted = bool("Enchanted", false, "Never drop anything enchanted");
    private final BoolSetting notify = bool("Notify", true, "Say in chat when a drop was stopped");

    private long lastNote;

    public AntiDrop() {
        super("AntiDrop", "Stops you accidentally dropping your mace (and other items you pick)", Category.PLAYER);
    }

    public boolean protects(ItemStack s) {
        if (!isEnabled() || s == null || s.isEmpty()) return false;
        if (mace.on() && s.isOf(Items.MACE)) return true;
        if (elytra.on() && s.contains(DataComponentTypes.GLIDER)) return true;
        if (totems.on() && s.isOf(Items.TOTEM_OF_UNDYING)) return true;
        if (enchanted.on() && s.hasEnchantments()) return true;
        if (netherite.on() && isNetherite(s)) return true;
        return false;
    }

    private static boolean isNetherite(ItemStack s) {
        return s.isOf(Items.NETHERITE_SWORD) || s.isOf(Items.NETHERITE_AXE) || s.isOf(Items.NETHERITE_PICKAXE) || s.isOf(Items.NETHERITE_SHOVEL)
            || s.isOf(Items.NETHERITE_HOE) || s.isOf(Items.NETHERITE_HELMET) || s.isOf(Items.NETHERITE_CHESTPLATE)
            || s.isOf(Items.NETHERITE_LEGGINGS) || s.isOf(Items.NETHERITE_BOOTS) || s.isIn(ItemTags.SPEARS) && s.getItem().toString().contains("netherite");
    }

    public boolean blockDrop(ItemStack held) {
        if (!protects(held)) return false;
        note(held);
        return true;
    }

    public boolean blockClick(int slotId, SlotActionType type) {
        if (!isEnabled() || mc.player == null) return false;
        ItemStack s = null;
        if (type == SlotActionType.THROW && slotId >= 0 && slotId < mc.player.currentScreenHandler.slots.size()) {
            s = mc.player.currentScreenHandler.getSlot(slotId).getStack();
        } else if (slotId == -999 && (type == SlotActionType.PICKUP || type == SlotActionType.QUICK_CRAFT)) {
            s = mc.player.currentScreenHandler.getCursorStack();
        }
        if (!protects(s)) return false;
        note(s);
        return true;
    }

    private void note(ItemStack s) {
        dev.bali.module.client.Recorder.log("ANTIDROP", "kept " + s.getItem());
        if (!notify.on() || System.currentTimeMillis() - lastNote < 1000) return;
        lastNote = System.currentTimeMillis();
        ChatUtil.info("AntiDrop: kept your " + Formatting.AQUA + s.getName().getString() + Formatting.GRAY + " (turn it off to drop it)");
    }

    public static void enableByDefault() {
        if (Bali.MODULES != null) Bali.MODULES.get(AntiDrop.class).setEnabled(true);
    }
}
