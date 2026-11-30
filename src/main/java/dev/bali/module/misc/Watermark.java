package dev.bali.module.misc;

import dev.bali.Bali;
import dev.bali.module.Category;
import dev.bali.module.Module;
import dev.bali.setting.BoolSetting;
import dev.bali.setting.StringSetting;

import java.util.Random;

public class Watermark extends Module {
    private static final int CHAT_MAX = 256;

    private final StringSetting text = string("Text", "| BaliClient v1.1.1", 64, "Added to the end of every chat message you send, after a space");
    public Watermark() {
        super("Watermark", "Adds a line of text to the end of every chat message you send", Category.MISC);
    }

    @Override
    public String getInfo() { return text.get().trim(); }

    public String Suffix() {
        Random rand = new Random();
        String charList = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
        StringBuilder suffix = new StringBuilder("    [");
        for(int i=0; i<6;i++) {
            int index = rand.nextInt(charList.length());
            suffix.append(charList.charAt(index));
        }
        suffix.append("]");
        return suffix.toString();
    }

    public static String apply(String message) {
        Watermark w = Bali.MODULES == null ? null : Bali.MODULES.get(Watermark.class);
        if (w == null || !w.isEnabled() || message == null || message.isBlank()) return message;

        String text = w.text.get() + w.Suffix();
        String suffix = text.replace("§", "").replaceAll("\\p{Cntrl}", "").trim();
        if (suffix.isEmpty() || message.stripTrailing().endsWith(suffix)) return message;
        String out = message.stripTrailing() + " " + suffix;
        return out.length() <= CHAT_MAX ? out : message;
    }
}
