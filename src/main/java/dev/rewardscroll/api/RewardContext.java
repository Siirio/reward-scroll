package dev.rewardscroll.api;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/**
 * A stable snapshot of one event occurrence. Missing values stay null. A condition that needs a
 * missing value fails. The occurrence id makes a replayed event idempotent.
 */
public final class RewardContext {
    private final MinecraftServer server;
    private final ResourceLocation event;
    private final UUID occurrence;
    private UUID actor;
    private UUID lastAttacker;
    private UUID killer;
    private UUID victim;
    private ResourceLocation target;
    private Predicate<ResourceLocation> targetTags = tag -> false;
    private ServerLevel level;
    private BlockPos position;
    private final Map<UUID, Float> contributions = new LinkedHashMap<>();
    private final Map<String, String> metadata = new LinkedHashMap<>();

    private RewardContext(MinecraftServer server, ResourceLocation event, UUID occurrence) {
        this.server = Objects.requireNonNull(server);
        this.event = Objects.requireNonNull(event);
        this.occurrence = Objects.requireNonNull(occurrence);
    }

    public static RewardContext of(MinecraftServer server, ResourceLocation event) {
        return new RewardContext(server, event, UUID.randomUUID());
    }

    /** Use a stable occurrence id when the source can deliver the same event twice. */
    public static RewardContext of(MinecraftServer server, ResourceLocation event, UUID occurrence) {
        return new RewardContext(server, event, occurrence);
    }

    public RewardContext actor(UUID value) { actor = value; return this; }
    public RewardContext lastAttacker(UUID value) { lastAttacker = value; return this; }
    public RewardContext killer(UUID value) { killer = value; return this; }
    public RewardContext victim(UUID value) { victim = value; return this; }
    public RewardContext target(ResourceLocation id, Predicate<ResourceLocation> tags) { target = id; targetTags = tags; return this; }
    public RewardContext target(ResourceLocation id) { target = id; return this; }
    public RewardContext at(ServerLevel world, BlockPos pos) { level = world; position = pos; return this; }
    public RewardContext contribution(UUID player, float amount) { contributions.merge(player, amount, Float::sum); return this; }
    public RewardContext data(String key, String value) { metadata.put(key, value); return this; }

    public MinecraftServer server() { return server; }
    public ResourceLocation event() { return event; }
    public UUID occurrence() { return occurrence; }
    public UUID actor() { return actor; }
    public UUID lastAttacker() { return lastAttacker; }
    public UUID killer() { return killer; }
    public UUID victim() { return victim; }
    public ResourceLocation target() { return target; }
    public boolean targetHasTag(ResourceLocation tag) { return targetTags.test(tag); }
    public ServerLevel level() { return level; }
    public BlockPos position() { return position; }
    public Map<UUID, Float> contributions() { return contributions; }
    public Map<String, String> metadata() { return metadata; }
}
