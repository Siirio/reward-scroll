package dev.rewardscroll.rules;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import dev.rewardscroll.api.RewardContext;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

/** Recipient selectors and distribution strategies. Ties break by player id. */
public final class Subjects {
    @FunctionalInterface public interface Selector { List<UUID> select(RewardContext context); }
    @FunctionalInterface public interface SelectorFactory { Selector create(JsonObject definition); }
    /** Returns each recipient's share of one total count. The shares never exceed the total. */
    @FunctionalInterface public interface Distribution {
        int[] split(int total, List<UUID> recipients, RewardContext context);
    }

    private static final Map<ResourceLocation, SelectorFactory> SELECTORS = new LinkedHashMap<>();
    private static final Map<ResourceLocation, Distribution> DISTRIBUTIONS = new LinkedHashMap<>();

    private Subjects() {}

    public static synchronized void registerRecipient(ResourceLocation id, SelectorFactory factory) {
        if (SELECTORS.putIfAbsent(id, factory) != null) throw new IllegalStateException("Duplicate recipient type " + id);
    }

    public static synchronized void registerDistribution(ResourceLocation id, Distribution distribution) {
        if (DISTRIBUTIONS.putIfAbsent(id, distribution) != null) throw new IllegalStateException("Duplicate distribution type " + id);
    }

    static UUID resolve(RewardContext context, String subject) {
        return switch (subject) {
            case "last_attacker" -> context.lastAttacker();
            case "killer" -> context.killer();
            case "victim" -> context.victim();
            default -> context.actor();
        };
    }

    static Selector selector(JsonObject json) {
        SelectorFactory factory = SELECTORS.get(Json.id(json, "type"));
        if (factory == null) throw new JsonParseException("unknown recipient type " + Json.id(json, "type"));
        Selector selector = factory.create(json);
        return context -> new ArrayList<>(new LinkedHashSet<>(selector.select(context)));
    }

    /** Null means that every recipient receives the full bundle. */
    static Distribution distribution(JsonObject json) {
        if (json == null) return null;
        ResourceLocation id = Json.id(json, "type");
        if (id.toString().equals("rewardscroll:per_player")) return null;
        Distribution distribution = DISTRIBUTIONS.get(id);
        if (distribution == null) throw new JsonParseException("unknown distribution type " + id);
        return distribution;
    }

    private static List<UUID> one(UUID id) {
        return id == null ? List.of() : List.of(id);
    }

    private static List<UUID> nearby(RewardContext context, double radius) {
        if (context.level() == null || context.position() == null) return List.of();
        return context.level().players().stream()
                .filter(player -> player.blockPosition().distSqr(context.position()) <= radius * radius)
                .sorted(Comparator.<ServerPlayer>comparingDouble(p -> p.blockPosition().distSqr(context.position()))
                        .thenComparing(ServerPlayer::getUUID))
                .map(ServerPlayer::getUUID).toList();
    }

    private static List<UUID> team(RewardContext context, String subject) {
        UUID id = resolve(context, subject);
        ServerPlayer player = id == null ? null : context.server().getPlayerList().getPlayer(id);
        if (player == null || player.getTeam() == null) return one(id);
        return context.server().getPlayerList().getPlayers().stream()
                .filter(other -> other.getTeam() == player.getTeam()).map(ServerPlayer::getUUID).sorted().toList();
    }

    private static void builtin(String path, SelectorFactory factory) {
        registerRecipient(new ResourceLocation("rewardscroll", path), factory);
    }

    static {
        builtin("last_attacker", json -> context -> one(context.lastAttacker()));
        builtin("killer", json -> context -> one(context.killer()));
        builtin("event_subject", json -> context -> one(context.actor()));
        builtin("top_damage", json -> context -> context.contributions().entrySet().stream()
                .min(Map.Entry.<UUID, Float>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .map(entry -> List.of(entry.getKey())).orElse(List.of()));
        builtin("contributors", json -> {
            double minimum = Json.number(json, "min_damage", 0, 0, Double.MAX_VALUE);
            return context -> context.contributions().entrySet().stream().filter(e -> e.getValue() >= minimum)
                    .map(Map.Entry::getKey).sorted().toList();
        });
        builtin("radius", json -> {
            double radius = Json.number(json, "radius", 32, 0, 30_000_000);
            return context -> nearby(context, radius);
        });
        builtin("nearest", json -> {
            int count = Json.integer(json, "count", 1, 1);
            return context -> nearby(context, 30_000_000).stream().limit(count).toList();
        });
        builtin("team", json -> context -> team(context, Json.string(json, "subject", "actor")));
        builtin("party", json -> context -> team(context, Json.string(json, "subject", "actor")));
        builtin("player", json -> {
            List<UUID> ids = new ArrayList<>();
            if (json.has("uuids")) for (JsonElement id : json.getAsJsonArray("uuids")) ids.add(UUID.fromString(id.getAsString()));
            else ids.add(UUID.fromString(Json.string(json, "uuid")));
            return context -> ids;
        });
        builtin("all_online", json -> context -> context.server().getPlayerList().getPlayers().stream()
                .map(ServerPlayer::getUUID).sorted().toList());

        registerDistribution(new ResourceLocation("rewardscroll", "split"), (total, recipients, context) -> {
            int[] shares = new int[recipients.size()];
            for (int index = 0; index < shares.length; index++)
                shares[index] = total / shares.length + (index < total % shares.length ? 1 : 0);
            return shares;
        });
        // Largest remainder over damage shares. Equal split when no recipient dealt damage.
        registerDistribution(new ResourceLocation("rewardscroll", "contribution"), (total, recipients, context) -> {
            double sum = recipients.stream().mapToDouble(id -> context.contributions().getOrDefault(id, 0F)).sum();
            int[] shares = new int[recipients.size()];
            double[] remainder = new double[shares.length];
            int given = 0;
            for (int index = 0; index < shares.length; index++) {
                double weight = sum <= 0 ? 1.0 / shares.length
                        : context.contributions().getOrDefault(recipients.get(index), 0F) / sum;
                double exact = total * weight;
                shares[index] = (int) exact;
                remainder[index] = exact - shares[index];
                given += shares[index];
            }
            while (given < total) {
                int best = 0;
                for (int index = 1; index < shares.length; index++) if (remainder[index] > remainder[best]) best = index;
                shares[best]++;
                remainder[best] = -1;
                given++;
            }
            return shares;
        });
    }
}
