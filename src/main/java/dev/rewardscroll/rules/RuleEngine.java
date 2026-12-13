package dev.rewardscroll.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import dev.rewardscroll.api.ClaimService;
import dev.rewardscroll.api.Crystal;
import dev.rewardscroll.api.RewardApi;
import dev.rewardscroll.api.RewardContext;
import dev.rewardscroll.storage.RewardData;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;

/** Indexed rule evaluation. Rules are only read for their own event type. */
public final class RuleEngine {
    /** Loot changes that the matched rules request for this occurrence, in precedence order. */
    public record Result(List<ResourceLocation> fired, List<LootChange> loot) {}

    public record LootChange(Rule.Loot loot) {
        /** Returns the new count of one original drop. */
        public int apply(ItemStack stack, int count) {
            if (loot.mode().equals("replace_all")) return 0;
            ResourceLocation id = ForgeRegistries.ITEMS.getKey(stack.getItem());
            boolean matches = loot.items().contains(id) || loot.tags().stream().anyMatch(tag ->
                    stack.is(net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.ITEM, tag)));
            if (!matches) return count;
            return loot.mode().equals("remove") ? 0 : (int) Math.round(count * loot.keep());
        }
    }

    private static volatile Map<ResourceLocation, List<Rule>> datapack = Map.of();
    private static final Map<ResourceLocation, Rule> scripted = new LinkedHashMap<>();

    private RuleEngine() {}

    static void replace(List<Rule> rules) {
        Map<ResourceLocation, List<Rule>> index = new LinkedHashMap<>();
        rules.forEach(rule -> index.computeIfAbsent(rule.event, key -> new ArrayList<>()).add(rule));
        datapack = index;
    }

    /** Registers or replaces a code-owned rule. It survives datapack reload. */
    public static synchronized void register(ResourceLocation id, JsonObject definition) {
        scripted.put(id, Rule.parse(id, definition));
    }

    public static synchronized List<Rule> rules() {
        List<Rule> all = new ArrayList<>(scripted.values());
        datapack.values().forEach(all::addAll);
        return all;
    }

    private static synchronized List<Rule> rules(ResourceLocation event) {
        List<Rule> matching = new ArrayList<>(datapack.getOrDefault(event, List.of()));
        scripted.values().stream().filter(rule -> rule.event.equals(event)).forEach(matching::add);
        matching.sort(Comparator.<Rule>comparingInt(rule -> -rule.priority).thenComparing(rule -> rule.id.toString()));
        return matching;
    }

    public static boolean listens(ResourceLocation event) {
        return !rules(event).isEmpty();
    }

    public static Result emit(RewardContext context) {
        List<ResourceLocation> fired = new ArrayList<>();
        List<LootChange> loot = new ArrayList<>();
        List<Rule> matching = rules(context.event()).stream().filter(rule -> matchesTarget(rule, context)).toList();
        if (matching.isEmpty()) return new Result(fired, loot);
        RewardData data = RewardData.get(context.server());
        CompoundTag seen = data.section("Occurrences");
        String occurrence = context.occurrence().toString();
        if (seen.contains(occurrence)) return new Result(fired, loot);
        // Count each occurrence once for every distinct counter key, before any rule reads a counter.
        Set<String> keys = new LinkedHashSet<>();
        matching.forEach(rule -> rule.counters.forEach(counter -> {
            String key = counter.key(context);
            if (key != null) keys.add(key);
        }));
        CompoundTag counters = data.section("Counters");
        keys.forEach(key -> counters.putInt(key, counters.getInt(key) + 1));
        data.setDirty();
        for (Rule rule : matching) {
            try {
                if (!rule.condition.test(context)) continue;
                if (apply(rule, context, data)) {
                    fired.add(rule.id);
                    data.section("FiredRules").putBoolean(rule.id.toString(), true);
                    if (!rule.loot.mode().equals("preserve") && !rule.loot.mode().equals("append")) loot.add(new LootChange(rule.loot));
                }
            } catch (RuntimeException failure) {
                // A failed enqueue leaves original loot intact and the rule unconsumed.
                LogUtils.getLogger().error("Reward rule {} failed for event {} source {}", rule.id, context.event(),
                        context.occurrence(), failure);
            }
        }
        // Bounded replay protection for sources that deliver one occurrence twice.
        seen.putLong(occurrence, System.currentTimeMillis());
        if (seen.size() > 512) seen.getAllKeys().stream()
                .min(Comparator.comparingLong(seen::getLong)).ifPresent(seen::remove);
        data.setDirty();
        return new Result(fired, loot);
    }

    private static boolean matchesTarget(Rule rule, RewardContext context) {
        if (rule.target != null) return rule.target.equals(context.target());
        if (rule.targetTag != null) return context.targetHasTag(rule.targetTag);
        return true;
    }

    /** Recipients that the repeat policy still permits, then durable enqueue, then consumption. */
    private static boolean apply(Rule rule, RewardContext context, RewardData data) {
        List<UUID> recipients = new ArrayList<>(rule.recipients.select(context));
        if (recipients.isEmpty()) return false;
        CompoundTag consumed = data.section("Consumed");
        Map<UUID, String> repeatKeys = new LinkedHashMap<>();
        for (UUID recipient : recipients) {
            Rule.Repeat repeat = rule.repeat;
            String owner = repeat.scope().equals("world") || repeat.scope().equals("server") ? "*"
                    : Conditions.scopeOwner(context, repeat.scope(), recipient);
            repeatKeys.put(recipient, rule.id + "|" + owner);
        }
        long now = System.currentTimeMillis();
        if (rule.repeat.type().equals("every")) {
            Map<String, Boolean> due = new LinkedHashMap<>();
            for (String key : new LinkedHashSet<>(repeatKeys.values())) {
                int count = consumed.getInt(key) + 1;
                consumed.putInt(key, count);
                due.put(key, count % rule.repeat.every() == 0);
            }
            recipients.removeIf(id -> !due.get(repeatKeys.get(id)));
        } else if (rule.repeat.type().equals("once")) {
            recipients.removeIf(id -> consumed.contains(repeatKeys.get(id)));
        } else if (rule.repeat.type().equals("cooldown")) {
            recipients.removeIf(id -> consumed.contains(repeatKeys.get(id))
                    && now - consumed.getLong(repeatKeys.get(id)) < rule.repeat.cooldownSeconds() * 1000L);
        }
        data.setDirty();
        if (recipients.isEmpty()) return false;
        grant(rule, context, recipients, "rule:" + rule.id + ":" + context.occurrence());
        if (!rule.repeat.type().equals("every") && !rule.repeat.type().equals("always")) {
            recipients.forEach(id -> consumed.putLong(repeatKeys.get(id), now));
            data.flush(context.server());
        }
        return true;
    }

    /** Resolves the rule's rewards once and persists them. Also used by the admin test command. */
    public static void grant(Rule rule, RewardContext context, List<UUID> recipients, String source) {
        RandomSource random = context.server().overworld().getRandom();
        List<List<ItemStack>> bundles = new ArrayList<>();
        if (rule.distribution == null) {
            recipients.forEach(id -> bundles.add(resolve(context, rule.rewards, random)));
        } else {
            recipients.forEach(id -> bundles.add(new ArrayList<>()));
            // One shared roll. Item counts are split, indivisible actions rotate between recipients.
            int turn = 0;
            for (ItemStack stack : resolve(context, rule.rewards, random)) {
                if (stack.hasTag() && stack.getTag().contains("RewardScrollPendingAction")) {
                    bundles.get(turn++ % recipients.size()).add(stack);
                    continue;
                }
                int[] shares = rule.distribution.split(stack.getCount(), recipients, context);
                for (int index = 0; index < shares.length; index++)
                    if (shares[index] > 0) bundles.get(index).add(stack.copyWithCount(shares[index]));
            }
        }
        for (int index = 0; index < recipients.size(); index++) {
            UUID recipient = recipients.get(index);
            List<Crystal> crystals = crystals(rule, context, random);
            if (bundles.get(index).isEmpty() && crystals.isEmpty()) continue;
            RewardApi.enqueue(context.server(), recipient, source, "rewardscroll.title", bundles.get(index), List.of(), crystals);
            ServerPlayer player = context.server().getPlayerList().getPlayer(recipient);
            // Immediate delivery claims what fits. The rest stays pending.
            if (rule.immediate && player != null) RewardApi.bundles(player, source).forEach(row ->
                    RewardApi.claim(player, ((CompoundTag) row).getUUID("id")));
        }
    }

    private static List<ItemStack> resolve(RewardContext context, JsonArray definitions, RandomSource random) {
        List<ItemStack> result = new ArrayList<>();
        for (JsonElement element : definitions) {
            JsonObject definition = element.getAsJsonObject();
            if (random.nextDouble() >= Json.number(definition, "chance", 1, 0, 1)) continue;
            result.addAll(RewardTypes.require(Json.id(definition, "type")).resolve(context.server(), definition, random));
        }
        return result;
    }

    private static List<Crystal> crystals(Rule rule, RewardContext context, RandomSource random) {
        List<Crystal> crystals = new ArrayList<>();
        for (JsonElement element : rule.groups) {
            JsonObject group = element.getAsJsonObject();
            if (Json.id(group, "type").getPath().equals("random")) {
                List<JsonObject> pool = new ArrayList<>();
                group.getAsJsonArray("pool").forEach(option -> pool.add(option.getAsJsonObject()));
                boolean replacement = !group.has("replacement") || group.get("replacement").getAsBoolean();
                List<ItemStack> result = new ArrayList<>();
                for (int roll = 0; roll < Json.integer(group, "rolls", 1, 1) && !pool.isEmpty(); roll++) {
                    double total = pool.stream().mapToDouble(o -> Json.number(o, "weight", 1, 1.0E-6, 1.0E9)).sum();
                    double pick = random.nextDouble() * total;
                    int chosen = 0;
                    while (chosen < pool.size() - 1 && (pick -= Json.number(pool.get(chosen), "weight", 1, 1.0E-6, 1.0E9)) >= 0) chosen++;
                    result.addAll(resolve(context, pool.get(chosen).getAsJsonArray("rewards"), random));
                    if (!replacement) pool.remove(chosen);
                }
                if (!result.isEmpty()) crystals.add(Crystal.random("rewardscroll.title", result));
            } else {
                List<Crystal.Option> options = new ArrayList<>();
                for (JsonElement option : group.getAsJsonArray("options")) {
                    List<ItemStack> items = resolve(context, option.getAsJsonObject().getAsJsonArray("rewards"), random);
                    if (!items.isEmpty()) options.add(new Crystal.Option(Json.string(option.getAsJsonObject(), "id"), items));
                }
                int choose = Math.min(options.size(), Json.integer(group, "choose_count", 1, 1));
                if (choose > 0) crystals.add(Crystal.choice("rewardscroll.title", options, choose));
            }
        }
        return crystals;
    }
}
