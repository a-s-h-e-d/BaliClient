package dev.bali.module.render;

import dev.bali.Bali;
import dev.bali.module.Category;
import dev.bali.module.Module;
import dev.bali.setting.NumberSetting;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Arm;
import net.minecraft.util.Hand;
import net.minecraft.util.math.RotationAxis;

public final class ViewModel extends Module {
    private final NumberSetting mainX = number("Main X", 0, -1, 1, 0.01, "Main hand: sideways (+ = outward)");
    private final NumberSetting mainY = number("Main Y", 0, -1, 1, 0.01, "Main hand: up/down");
    private final NumberSetting mainZ = number("Main Z", 0, -1.5, 1, 0.01, "Main hand: toward (+) or away from (-) you");
    private final NumberSetting mainScale = number("Main Scale", 1, 0.1, 2, 0.05, "Main hand item size");
    private final NumberSetting mainRotX = number("Main Rot X", 0, -180, 180, 1, "Main hand: tilt forward/back (degrees)");
    private final NumberSetting mainRotY = number("Main Rot Y", 0, -180, 180, 1, "Main hand: turn left/right (degrees)");
    private final NumberSetting mainRotZ = number("Main Rot Z", 0, -180, 180, 1, "Main hand: roll (degrees)");
    private final NumberSetting offX = number("Off X", 0, -1, 1, 0.01, "Off hand: sideways (+ = outward)");
    private final NumberSetting offY = number("Off Y", 0, -1, 1, 0.01, "Off hand: up/down");
    private final NumberSetting offZ = number("Off Z", 0, -1.5, 1, 0.01, "Off hand: toward (+) or away from (-) you");
    private final NumberSetting offScale = number("Off Scale", 1, 0.1, 2, 0.05, "Off hand item size");
    private final NumberSetting offRotX = number("Off Rot X", 0, -180, 180, 1, "Off hand: tilt forward/back (degrees)");
    private final NumberSetting offRotY = number("Off Rot Y", 0, -180, 180, 1, "Off hand: turn left/right (degrees)");
    private final NumberSetting offRotZ = number("Off Rot Z", 0, -180, 180, 1, "Off hand: roll (degrees)");

    public ViewModel() {
        super("ViewModel", "Moves, turns and sizes the items in your hands", Category.RENDER);
    }

    public static void apply(MatrixStack matrices, Hand hand, Arm arm) {
        if (Bali.MODULES == null) return;
        ViewModel m = Bali.MODULES.get(ViewModel.class);
        if (m == null || !m.isEnabled()) return;
        boolean main = hand == Hand.MAIN_HAND;
        float side = arm == Arm.RIGHT ? 1 : -1;
        matrices.translate(side * (main ? m.mainX : m.offX).getF(), (main ? m.mainY : m.offY).getF(), (main ? m.mainZ : m.offZ).getF());
        matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees((main ? m.mainRotX : m.offRotX).getF()));
        matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(side * (main ? m.mainRotY : m.offRotY).getF()));
        matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(side * (main ? m.mainRotZ : m.offRotZ).getF()));
        float s = (main ? m.mainScale : m.offScale).getF();
        matrices.scale(s, s, s);
    }
}
