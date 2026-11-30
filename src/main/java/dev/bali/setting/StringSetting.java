package dev.bali.setting;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;

public class StringSetting extends Setting<String> {
    public final int maxLength;

    public StringSetting(String name, String description, String defaultValue, int maxLength) {
        super(name, description, defaultValue);
        this.maxLength = maxLength;
    }

    @Override
    public void set(String text) {
        if (text == null) text = "";
        this.value = text.length() > maxLength ? text.substring(0, maxLength) : text;
    }

    @Override
    public boolean parse(String text) {
        if (text == null) return false;
        set(text);
        return true;
    }

    @Override
    public JsonElement toJson() { return new JsonPrimitive(value); }

    @Override
    public void fromJson(JsonElement json) {
        if (json != null && json.isJsonPrimitive()) set(json.getAsString());
    }
}
