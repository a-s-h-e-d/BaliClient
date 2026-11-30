package dev.bali.module.combat;

import dev.bali.Bali;
import dev.bali.module.Category;
import dev.bali.module.Module;
import dev.bali.util.ChatUtil;
import net.minecraft.util.Formatting;

import java.util.List;

public final class FightSwitch extends Module {
    private final List<Class<? extends Module>> on, off;

    private FightSwitch(String name, String description, List<Class<? extends Module>> on, List<Class<? extends Module>> off) {
        super(name, description, Category.COMBAT);
        this.on = on;
        this.off = off;
        setDrawn(false);
    }

    public static FightSwitch maceMode() {
        return new FightSwitch("MaceMode", "Key: ElytraMace on (AirCrystal and ElytraAura off); again: ElytraMace off",
            List.of(ElytraMace.class), List.of(ElytraPvPBot.class, AirCrystal.class, ElytraAura.class));
    }

    public static FightSwitch crystalMode() {
        return new FightSwitch("CrystalMode", "Key: AirCrystal and ElytraAura on (ElytraMace off); again: both off",
            List.of(AirCrystal.class, ElytraAura.class), List.of(ElytraPvPBot.class, ElytraMace.class));
    }

    @Override
    protected void onEnable() {
        StringBuilder names = new StringBuilder();
        for (Class<? extends Module> c : on) names.append(names.length() == 0 ? "" : " + ").append(Bali.MODULES.get(c).name);
        if (Bali.MODULES.get(on.get(0)).isEnabled()) {
            for (Class<? extends Module> c : on) Bali.MODULES.get(c).setEnabled(false);
            ChatUtil.info(name + ": " + Formatting.RED + names + Formatting.GRAY + " off");
        } else {
            for (Class<? extends Module> c : off) Bali.MODULES.get(c).setEnabled(false);
            for (Class<? extends Module> c : on) Bali.MODULES.get(c).setEnabled(true);
            ChatUtil.info(name + ": " + Formatting.GREEN + names + Formatting.GRAY + " on");
        }
        mc.send(() -> setEnabled(false));
    }
}
