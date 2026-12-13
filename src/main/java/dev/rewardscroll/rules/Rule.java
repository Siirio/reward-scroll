package dev.rewardscroll.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.resources.ResourceLocation;

/** One validated rule. Parsing rejects every unknown type before the rule can replace an older one. */
public final class Rule {
    record Repeat(String type, String scope, int every, int cooldownSeconds) {}
    record Loot(String mode, Set<ResourceLocation> items, Set<ResourceLocation> tags, double keep) {}

    final ResourceLocation id;
    final ResourceLocation event;
    final String filter;
    final ResourceLocation target;
    final ResourceLocation targetTag;
    final Conditions.Condition condition;
    final List<Conditions.Counter> counters = new ArrayList<>();
    final Subjects.Selector recipients;
    final Subjects.Distribution distribution;
    final Repeat repeat;
    final Loot loot;
    final boolean immediate;
    final int priority;
    final JsonArray rewards;
    final JsonArray groups;

    private Rule(ResourceLocation fileId, JsonObject json) {
        if (Json.integer(json, "schema_version", 1, 1) != 1) throw new JsonParseException("unsupported schema_version");
        id = json.has("id") ? Json.id(json, "id") : fileId;
        JsonObject trigger = Json.object(json, "event");
        event = Json.id(trigger, "type");
        ResourceLocation found = null, tag = null;
        for (String key : List.of("entity", "item", "block", "advancement", "biome", "dimension", "quest", "target")) {
            if (!trigger.has(key)) continue;
            String text = Json.string(trigger, key);
            if (text.startsWith("#")) tag = ResourceLocation.tryParse(text.substring(1));
            else found = Json.id(trigger, key);
            if (found == null && tag == null) throw new JsonParseException("field 'event." + key + "' is not an id");
        }
        target = found;
        targetTag = tag;
        filter = target != null ? target.toString() : targetTag != null ? "#" + targetTag : "*";
        condition = json.has("conditions") ? Conditions.parse(Json.object(json, "conditions"), counters) : context -> true;
        counters.forEach(counter -> counter.bind(filter));
        JsonObject selector = new JsonObject();
        selector.addProperty("type", "rewardscroll:event_subject");
        recipients = Subjects.selector(json.has("recipients") ? Json.object(json, "recipients") : selector);
        distribution = Subjects.distribution(json.has("distribution") ? Json.object(json, "distribution") : null);
        repeat = repeat(json.has("repeat") ? Json.object(json, "repeat") : new JsonObject());
        loot = loot(json.has("loot") ? Json.object(json, "loot") : new JsonObject());
        String delivery = json.has("delivery") ? Json.id(Json.object(json, "delivery"), "type").toString() : "rewardscroll:papyrus_queue";
        if (!delivery.equals("rewardscroll:papyrus_queue") && !delivery.equals("rewardscroll:immediate"))
            throw new JsonParseException("unknown delivery type " + delivery);
        immediate = delivery.equals("rewardscroll:immediate");
        priority = json.has("priority") ? json.get("priority").getAsInt() : 0;
        rewards = json.has("rewards") ? json.getAsJsonArray("rewards") : new JsonArray();
        groups = json.has("groups") ? json.getAsJsonArray("groups") : new JsonArray();
        if (rewards.isEmpty() && groups.isEmpty() && loot.mode.equals("preserve"))
            throw new JsonParseException("rule has no rewards, groups or loot change");
        rewards.forEach(entry -> validateReward(entry.getAsJsonObject()));
        groups.forEach(entry -> validateGroup(entry.getAsJsonObject()));
    }

    public static Rule parse(ResourceLocation fileId, JsonObject json) {
        return new Rule(fileId, json);
    }

    public ResourceLocation id() { return id; }

    private static Repeat repeat(JsonObject json) {
        String type = json.has("type") ? Json.id(json, "type").getPath() : "always";
        if (!List.of("always", "once", "every", "cooldown").contains(type)) throw new JsonParseException("unknown repeat type " + type);
        String scope = Json.string(json, "scope", "player");
        if (!List.of("player", "party", "world", "server").contains(scope)) throw new JsonParseException("unknown repeat scope " + scope);
        return new Repeat(type, scope, Json.integer(json, "n", 1, 1), Json.integer(json, "seconds", 1, 1));
    }

    private static Loot loot(JsonObject json) {
        String mode = Json.string(json, "mode", "preserve");
        if (!List.of("preserve", "append", "replace_all", "remove", "modify").contains(mode))
            throw new JsonParseException("unknown loot mode " + mode);
        Set<ResourceLocation> items = new LinkedHashSet<>(), tags = new LinkedHashSet<>();
        if (json.has("items")) for (JsonElement value : json.getAsJsonArray("items")) {
            String text = value.getAsString();
            ResourceLocation id = ResourceLocation.tryParse(text.startsWith("#") ? text.substring(1) : text);
            if (id == null) throw new JsonParseException("loot item is not an id: " + text);
            (text.startsWith("#") ? tags : items).add(id);
        }
        if ((mode.equals("remove") || mode.equals("modify")) && items.isEmpty() && tags.isEmpty())
            throw new JsonParseException("loot mode " + mode + " needs items");
        return new Loot(mode, items, tags, Json.number(json, "multiplier", 1, 0, 1000));
    }

    private static void validateReward(JsonObject json) {
        Json.number(json, "chance", 1, 0, 1);
        RewardTypes.require(Json.id(json, "type")).validate(json);
    }

    private static void validateGroup(JsonObject json) {
        String type = Json.id(json, "type").toString();
        if (type.equals("rewardscroll:random")) {
            JsonArray pool = json.getAsJsonArray("pool");
            if (pool == null || pool.isEmpty()) throw new JsonParseException("random group needs a pool");
            int rolls = Json.integer(json, "rolls", 1, 1);
            boolean replacement = !json.has("replacement") || json.get("replacement").getAsBoolean();
            if (!replacement && rolls > pool.size()) throw new JsonParseException("rolls exceed the pool without replacement");
            pool.forEach(option -> {
                Json.number(option.getAsJsonObject(), "weight", 1, 1.0E-6, 1.0E9);
                validateOption(option.getAsJsonObject());
            });
        } else if (type.equals("rewardscroll:choice")) {
            JsonArray options = json.getAsJsonArray("options");
            if (options == null || options.isEmpty()) throw new JsonParseException("choice group needs options");
            if (Json.integer(json, "choose_count", 1, 1) > options.size())
                throw new JsonParseException("choose_count exceeds the option count");
            Set<String> ids = new LinkedHashSet<>();
            options.forEach(option -> {
                if (!ids.add(Json.string(option.getAsJsonObject(), "id"))) throw new JsonParseException("duplicate option id");
                validateOption(option.getAsJsonObject());
            });
        } else {
            throw new JsonParseException("unknown group type " + type);
        }
    }

    private static void validateOption(JsonObject option) {
        JsonArray rewards = option.getAsJsonArray("rewards");
        if (rewards == null || rewards.isEmpty()) throw new JsonParseException("option needs rewards");
        rewards.forEach(entry -> validateReward(entry.getAsJsonObject()));
    }
}
