package dev.bali.module.misc;

import dev.bali.Bali;
import dev.bali.module.Category;
import dev.bali.module.Module;
import dev.bali.setting.StringSetting;

public class Watermark extends Module {
    private static final int CHAT_MAX = 256;

    private final StringSetting text = string("Text", "| Bali", 64, "Added to the end of every chat message you send, after a space");

    public Watermark() {
        super("Watermark", "Adds a line of text to the end of every chat message you send", Category.MISC);
    }

    @Override
    public String getInfo() { return text.get().trim(); }

    public static String apply(String message) {
        Watermark w = Bali.MODULES == null ? null : Bali.MODULES.get(Watermark.class);
        if (w == null || !w.isEnabled() || message == null || message.isBlank()) return message;
        String suffix = w.text.get().replace("§", "").replaceAll("\\p{Cntrl}", "").trim();
        if (suffix.isEmpty() || message.stripTrailing().endsWith(suffix)) return message;
        String out = message.stripTrailing() + " " + suffix;
        return out.length() <= CHAT_MAX ? out : message;
    }
}
