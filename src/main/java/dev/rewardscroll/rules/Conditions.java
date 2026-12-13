package dev.rewardscroll.rules;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import dev.rewardscroll.api.RewardContext;
import dev.rewardscroll.storage.RewardData;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraftforge.registries.ForgeRegistries;

/** Registered filters. A condition never changes state. */
public final class Conditions {
    @FunctionalInterface public interface Condition { boolean test(RewardContext context); }
    @FunctionalInterface public interface Factory { Condition create(JsonObject definition); }

    private static final Map<ResourceLocation, Factory> TYPES = new LinkedHashMap<>();

    private Conditions() {}

    public static synchronized void register(ResourceLocation id, Factory factory) {
        if (TYPES.putIfAbsent(id, factory) != null) throw new IllegalStateException("Duplicate condition type " + id);
    }

    /** Parses all/any/not groups and registered types. Occurrence counters are collected for the engine. */
    static Condition parse(JsonObject json, List<Counter> counters) {
        if (json.has("all") || json.has("any")) {
            String key = json.has("all") ? "all" : "any";
            List<Condition> children = new ArrayList<>();
            for (JsonElement child : json.getAsJsonArray(key)) children.add(parse(child.getAsJsonObject(), counters));
            return key.equals("all") ? context -> children.stream().allMatch(c -> c.test(context))
                    : context -> children.stream().anyMatch(c -> c.test(context));
        }
        if (json.has("not")) {
            Condition child = parse(Json.object(json, "not"), counters);
            return context -> !child.test(context);
        }
        ResourceLocation type = Json.id(json, "type");
        if (type.toString().equals("rewardscroll:occurrence_count")) {
            Counter counter = Counter.parse(json);
            counters.add(counter);
            return counter;
        }
        Factory factory = TYPES.get(type);
        if (factory == null) throw new JsonParseException("unknown condition type " + type);
        return factory.create(json);
    }

    /** "The Nth matching occurrence". Counted once per occurrence for each distinct key. */
    static final class Counter implements Condition {
        private final String scope;
        private final String subject;
        private final int equals;
        private final int minimum;
        private final int every;
        private String filter = "";

        private Counter(String scope, String subject, int equals, int minimum, int every) {
            this.scope = scope; this.subject = subject; this.equals = equals; this.minimum = minimum; this.every = every;
        }

        static Counter parse(JsonObject json) {
            String scope = Json.string(json, "scope", "player");
            if (!List.of("player", "party", "world", "server").contains(scope))
                throw new JsonParseException("field 'scope' must be player, party, world or server");
            Counter counter = new Counter(scope, Json.string(json, "subject", "actor"),
                    Json.integer(json, "equals", 0, 1), Json.integer(json, "min", 0, 1), Json.integer(json, "every", 0, 1));
            if (counter.equals + counter.minimum + counter.every == 0)
                throw new JsonParseException("occurrence_count needs equals, min or every");
            return counter;
        }

        void bind(String eventFilter) { filter = eventFilter; }

        /** Null when the context lacks the subject. */
        String key(RewardContext context) {
            String owner = scope.equals("world") || scope.equals("server") ? "*"
                    : scopeOwner(context, scope, Subjects.resolve(context, subject));
            return owner == null ? null : context.event() + "|" + filter + "|" + scope + "|" + owner;
        }

        @Override public boolean test(RewardContext context) {
            String key = key(context);
            if (key == null) return false;
            int count = RewardData.get(context.server()).section("Counters").getInt(key);
            return (equals == 0 || count == equals) && (minimum == 0 || count >= minimum) && (every == 0 || count % every == 0);
        }
    }

    static String scopeOwner(RewardContext context, String scope, UUID player) {
        if (player == null) return null;
        if (scope.equals("party")) {
            ServerPlayer online = context.server().getPlayerList().getPlayer(player);
            String team = online == null || online.getTeam() == null ? null : online.getTeam().getName();
            return team == null ? player.toString() : "team:" + team;
        }
        return player.toString();
    }

    private static ServerPlayer subjectPlayer(RewardContext context, JsonObject json) {
        UUID id = Subjects.resolve(context, Json.string(json, "subject", "actor"));
        return id == null ? null : context.server().getPlayerList().getPlayer(id);
    }

    private static void builtin(String path, Factory factory) {
        register(new ResourceLocation("rewardscroll", path), factory);
    }

    static {
        builtin("dimension", json -> {
            ResourceLocation dimension = Json.id(json, "dimension");
            return context -> context.level() != null && context.level().dimension().location().equals(dimension);
        });
        builtin("biome", json -> {
            boolean tag = json.has("tag");
            ResourceLocation id = Json.id(json, tag ? "tag" : "biome");
            return context -> {
                if (context.level() == null || context.position() == null) return false;
                var biome = context.level().getBiome(context.position());
                return tag ? biome.is(TagKey.create(Registries.BIOME, id)) : biome.is(id);
            };
        });
        builtin("time", json -> {
            String period = Json.string(json, "period");
            if (!period.equals("day") && !period.equals("night")) throw new JsonParseException("field 'period' must be day or night");
            return context -> context.level() != null
                    && (context.level().getDayTime() % 24000 >= 13000) == period.equals("night");
        });
        builtin("target_tag", json -> {
            ResourceLocation tag = Json.id(json, "tag");
            return context -> context.targetHasTag(tag);
        });
        builtin("weapon", json -> {
            boolean tag = json.has("tag");
            ResourceLocation id = Json.id(json, tag ? "tag" : "item");
            return context -> {
                ServerPlayer player = subjectPlayer(context, json);
                if (player == null) return false;
                var held = player.getMainHandItem();
                return tag ? held.is(TagKey.create(Registries.ITEM, id)) : id.equals(ForgeRegistries.ITEMS.getKey(held.getItem()));
            };
        });
        builtin("player_level", json -> {
            int minimum = Json.integer(json, "min", 0, 0);
            return context -> {
                ServerPlayer player = subjectPlayer(context, json);
                return player != null && player.experienceLevel >= minimum;
            };
        });
        builtin("advancement", json -> {
            ResourceLocation id = Json.id(json, "advancement");
            return context -> {
                ServerPlayer player = subjectPlayer(context, json);
                var advancement = context.server().getAdvancements().getAdvancement(id);
                return player != null && advancement != null && player.getAdvancements().getOrStartProgress(advancement).isDone();
            };
        });
        builtin("prior_event", json -> {
            String rule = Json.id(json, "rule").toString();
            return context -> RewardData.get(context.server()).section("FiredRules").getBoolean(rule);
        });
        builtin("world_flag", json -> {
            String flag = Json.string(json, "flag");
            return context -> RewardData.get(context.server()).section("Flags").getBoolean(flag);
        });
        builtin("singleplayer", json -> context -> context.server().isSingleplayer());
        builtin("game_mode", json -> {
            String mode = Json.string(json, "mode");
            return context -> {
                ServerPlayer player = subjectPlayer(context, json);
                return player != null && player.gameMode.getGameModeForPlayer().getName().equals(mode);
            };
        });
        builtin("metadata", json -> {
            String key = Json.string(json, "key"), value = Json.string(json, "value");
            return context -> value.equals(context.metadata().get(key));
        });
    }
}
