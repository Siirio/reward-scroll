package dev.rewardscroll.rules;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import net.minecraft.resources.ResourceLocation;

/** Field readers that report the field path of a bad value. */
public final class Json {
    private Json() {}

    public static JsonObject object(JsonObject source, String key) {
        JsonElement value = source.get(key);
        if (value == null || !value.isJsonObject()) throw new JsonParseException("field '" + key + "' must be an object");
        return value.getAsJsonObject();
    }

    public static String string(JsonObject source, String key) {
        JsonElement value = source.get(key);
        if (value == null || !value.isJsonPrimitive()) throw new JsonParseException("field '" + key + "' must be a string");
        return value.getAsString();
    }

    public static String string(JsonObject source, String key, String fallback) {
        return source.has(key) ? string(source, key) : fallback;
    }

    public static ResourceLocation id(JsonObject source, String key) {
        String text = string(source, key);
        ResourceLocation id = ResourceLocation.tryParse(text);
        if (id == null) throw new JsonParseException("field '" + key + "' is not an id: " + text);
        return id;
    }

    public static int integer(JsonObject source, String key, int fallback, int minimum) {
        if (!source.has(key)) return fallback;
        int value = source.get(key).getAsInt();
        if (value < minimum) throw new JsonParseException("field '" + key + "' must be at least " + minimum);
        return value;
    }

    public static double number(JsonObject source, String key, double fallback, double minimum, double maximum) {
        if (!source.has(key)) return fallback;
        double value = source.get(key).getAsDouble();
        if (!(value >= minimum && value <= maximum))
            throw new JsonParseException("field '" + key + "' must be from " + minimum + " to " + maximum);
        return value;
    }
}
