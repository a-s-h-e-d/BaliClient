package dev.bali.util;

import dev.bali.Bali;
import dev.bali.module.combat.ElytraAura;
import dev.bali.module.combat.ElytraMace;
import dev.bali.module.combat.ElytraPvPBot;

public final class CombatFlight {
    private CombatFlight() {}

    public static boolean active() {
        if (Bali.MODULES == null) return false;
        return Bali.MODULES.get(ElytraMace.class).busy() || Bali.MODULES.get(ElytraAura.class).busy()
            || Bali.MODULES.get(ElytraPvPBot.class).flying();
    }

    public static boolean ownsChestSlot() {
        if (Bali.MODULES == null) return false;
        return Bali.MODULES.get(ElytraMace.class).ownsChestSlot() || Bali.MODULES.get(ElytraAura.class).ownsChestSlot()
            || Bali.MODULES.get(ElytraPvPBot.class).isEnabled() || Bali.MODULES.get(dev.bali.module.movement.ElytraSwap.class).ownsChestSlot();
    }
}
