package dev.rewardscroll.rules;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import dev.rewardscroll.storage.ActionStacks;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.registries.ForgeRegistries;

/**
 * Registered reward types. A type turns a definition into queue entries on the server.
 * A non-item type also executes its stored payload when the player collects the entry.
 */
public final class RewardTypes {
    public interface Type {
        /** Rejects a bad definition at reload. */
        void validate(JsonObject definition);
        /** Resolves one definition into item stacks or action display stacks. */
        List<ItemStack> resolve(MinecraftServer server, JsonObject definition, RandomSource random);
        default void execute(ServerPlayer player, CompoundTag payload) {}
    }

    private static final Map<ResourceLocation, Type> TYPES = new LinkedHashMap<>();

    private RewardTypes() {}

    public static synchronized void register(ResourceLocation id, Type type) {
        if (TYPES.putIfAbsent(id, type) != null) throw new IllegalStateException("Duplicate reward type " + id);
    }

    public static Type require(ResourceLocation id) {
        Type type = TYPES.get(id);
        if (type == null) throw new JsonParseException("unknown reward type " + id);
        return type;
    }

    public static void execute(ServerPlayer player, CompoundTag payload) {
        ResourceLocation id = ResourceLocation.tryParse(payload.getString("type"));
        Type type = id == null ? null : TYPES.get(id);
        if (type == null) throw new IllegalStateException("unknown reward type " + payload.getString("type"));
        type.execute(player, payload);
    }

    private static ResourceLocation builtin(String path) {
        return new ResourceLocation("rewardscroll", path);
    }

    private static CompoundTag payload(String path) {
        CompoundTag tag = new CompoundTag();
        tag.putString("type", builtin(path).toString());
        return tag;
    }

    private static Item item(ResourceLocation id) {
        Item item = ForgeRegistries.ITEMS.getValue(id);
        if (item == null || item == Items.AIR) throw new JsonParseException("unknown item " + id);
        return item;
    }

    static {
        register(builtin("item"), new Type() {
            @Override public void validate(JsonObject json) {
                item(Json.id(json, "item"));
                Json.integer(json, "count", 1, 1);
                if (json.has("max_count")) Json.integer(json, "max_count", 1, Json.integer(json, "count", 1, 1));
                if (json.has("nbt")) nbt(json);
            }
            private CompoundTag nbt(JsonObject json) {
                try { return TagParser.parseTag(Json.string(json, "nbt")); }
                catch (com.mojang.brigadier.exceptions.CommandSyntaxException failure) {
                    throw new JsonParseException("field 'nbt' is invalid: " + failure.getMessage());
                }
            }
            @Override public List<ItemStack> resolve(MinecraftServer server, JsonObject json, RandomSource random) {
                int minimum = Json.integer(json, "count", 1, 1);
                int maximum = Json.integer(json, "max_count", minimum, minimum);
                int count = minimum + random.nextInt(maximum - minimum + 1);
                ItemStack template = new ItemStack(item(Json.id(json, "item")));
                if (json.has("nbt")) template.setTag(nbt(json));
                List<ItemStack> stacks = new ArrayList<>();
                while (count > 0) {
                    int size = Math.min(count, template.getMaxStackSize());
                    stacks.add(template.copyWithCount(size));
                    count -= size;
                }
                return stacks;
            }
        });
        register(builtin("xp"), new Type() {
            @Override public void validate(JsonObject json) { Json.integer(json, "amount", 1, 1); }
            @Override public List<ItemStack> resolve(MinecraftServer server, JsonObject json, RandomSource random) {
                CompoundTag action = payload("xp");
                int amount = Json.integer(json, "amount", 1, 1);
                action.putInt("amount", amount);
                return List.of(ActionStacks.create(Items.EXPERIENCE_BOTTLE,
                        Component.translatable("rewardscroll.action.xp", amount), action));
            }
            @Override public void execute(ServerPlayer player, CompoundTag payload) {
                player.giveExperiencePoints(payload.getInt("amount"));
            }
        });
        register(builtin("effect"), new Type() {
            @Override public void validate(JsonObject json) {
                if (ForgeRegistries.MOB_EFFECTS.getValue(Json.id(json, "effect")) == null)
                    throw new JsonParseException("unknown effect " + Json.id(json, "effect"));
                Json.integer(json, "seconds", 30, 1);
                Json.integer(json, "amplifier", 0, 0);
            }
            @Override public List<ItemStack> resolve(MinecraftServer server, JsonObject json, RandomSource random) {
                CompoundTag action = payload("effect");
                action.putString("effect", Json.id(json, "effect").toString());
                action.putInt("seconds", Json.integer(json, "seconds", 30, 1));
                action.putInt("amplifier", Json.integer(json, "amplifier", 0, 0));
                var effect = ForgeRegistries.MOB_EFFECTS.getValue(Json.id(json, "effect"));
                return List.of(ActionStacks.create(Items.POTION,
                        Component.translatable("rewardscroll.action.effect", effect.getDisplayName()), action));
            }
            @Override public void execute(ServerPlayer player, CompoundTag payload) {
                var effect = ForgeRegistries.MOB_EFFECTS.getValue(new ResourceLocation(payload.getString("effect")));
                if (effect != null) player.addEffect(new MobEffectInstance(effect,
                        payload.getInt("seconds") * 20, payload.getInt("amplifier")));
            }
        });
        register(builtin("attribute"), new Type() {
            @Override public void validate(JsonObject json) {
                if (ForgeRegistries.ATTRIBUTES.getValue(Json.id(json, "attribute")) == null)
                    throw new JsonParseException("unknown attribute " + Json.id(json, "attribute"));
                if (!json.has("amount")) throw new JsonParseException("field 'amount' is required");
                json.get("amount").getAsDouble();
            }
            @Override public List<ItemStack> resolve(MinecraftServer server, JsonObject json, RandomSource random) {
                CompoundTag action = payload("attribute");
                action.putString("attribute", Json.id(json, "attribute").toString());
                action.putDouble("amount", json.get("amount").getAsDouble());
                action.putUUID("modifier", UUID.randomUUID());
                var attribute = ForgeRegistries.ATTRIBUTES.getValue(Json.id(json, "attribute"));
                return List.of(ActionStacks.create(Items.NETHER_STAR, Component.translatable("rewardscroll.action.attribute",
                        Component.translatable(attribute.getDescriptionId())), action));
            }
            @Override public void execute(ServerPlayer player, CompoundTag payload) {
                var attribute = ForgeRegistries.ATTRIBUTES.getValue(new ResourceLocation(payload.getString("attribute")));
                var instance = attribute == null ? null : player.getAttribute(attribute);
                if (instance != null && instance.getModifier(payload.getUUID("modifier")) == null)
                    instance.addPermanentModifier(new AttributeModifier(payload.getUUID("modifier"), "rewardscroll",
                            payload.getDouble("amount"), AttributeModifier.Operation.ADDITION));
            }
        });
        register(builtin("command"), new Type() {
            @Override public void validate(JsonObject json) { Json.string(json, "command"); }
            @Override public List<ItemStack> resolve(MinecraftServer server, JsonObject json, RandomSource random) {
                CompoundTag action = payload("command");
                action.putString("command", Json.string(json, "command"));
                Component name = json.has("name") ? Component.translatable(Json.string(json, "name"))
                        : Component.translatable("rewardscroll.action.command");
                return List.of(ActionStacks.create(Items.PAPER, name, action));
            }
            /** Runs with server permission. Only trusted datapacks and server code define commands. */
            @Override public void execute(ServerPlayer player, CompoundTag payload) {
                String command = payload.getString("command").replace("{player}", player.getScoreboardName());
                player.server.getCommands().performPrefixedCommand(
                        player.createCommandSourceStack().withPermission(2).withSuppressedOutput(), command);
            }
        });
        register(builtin("advancement"), new Type() {
            @Override public void validate(JsonObject json) { Json.id(json, "advancement"); }
            @Override public List<ItemStack> resolve(MinecraftServer server, JsonObject json, RandomSource random) {
                CompoundTag action = payload("advancement");
                action.putString("advancement", Json.id(json, "advancement").toString());
                return List.of(ActionStacks.create(Items.KNOWLEDGE_BOOK, Component.translatable(
                        "rewardscroll.action.advancement", Json.id(json, "advancement").toString()), action));
            }
            @Override public void execute(ServerPlayer player, CompoundTag payload) {
                var advancement = player.server.getAdvancements().getAdvancement(new ResourceLocation(payload.getString("advancement")));
                if (advancement == null) return;
                for (String criterion : player.getAdvancements().getOrStartProgress(advancement).getRemainingCriteria())
                    player.getAdvancements().award(advancement, criterion);
            }
        });
        register(builtin("message"), new Type() {
            @Override public void validate(JsonObject json) { Json.string(json, "text"); }
            @Override public List<ItemStack> resolve(MinecraftServer server, JsonObject json, RandomSource random) {
                CompoundTag action = payload("message");
                action.putString("text", Json.string(json, "text"));
                if (json.has("sound")) action.putString("sound", Json.id(json, "sound").toString());
                return List.of(ActionStacks.create(Items.WRITABLE_BOOK,
                        Component.translatable("rewardscroll.action.message"), action));
            }
            @Override public void execute(ServerPlayer player, CompoundTag payload) {
                player.sendSystemMessage(Component.translatable(payload.getString("text")));
                if (payload.contains("sound")) {
                    var sound = ForgeRegistries.SOUND_EVENTS.getValue(new ResourceLocation(payload.getString("sound")));
                    if (sound != null) player.playNotifySound(sound, net.minecraft.sounds.SoundSource.PLAYERS, 1, 1);
                }
            }
        });
        register(builtin("loot_table"), new Type() {
            @Override public void validate(JsonObject json) { Json.id(json, "table"); }
            @Override public List<ItemStack> resolve(MinecraftServer server, JsonObject json, RandomSource random) {
                ServerLevel level = server.overworld();
                LootParams params = new LootParams.Builder(level)
                        .withParameter(LootContextParams.ORIGIN, Vec3.atCenterOf(level.getSharedSpawnPos()))
                        .create(LootContextParamSets.CHEST);
                return List.copyOf(server.getLootData().getLootTable(Json.id(json, "table")).getRandomItems(params));
            }
        });
    }
}
