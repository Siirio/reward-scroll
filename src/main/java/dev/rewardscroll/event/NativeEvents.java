package dev.rewardscroll.event;

import dev.rewardscroll.api.RewardContext;
import dev.rewardscroll.api.RewardEvents;
import dev.rewardscroll.rules.RuleEngine;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingDropsEvent;
import net.minecraftforge.event.entity.player.ItemFishedEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.server.ServerLifecycleHooks;

/** Translates Forge server events into stable reward events. */
public final class NativeEvents {
    private static final Map<LivingEntity, Map<UUID, Float>> DAMAGE = new WeakHashMap<>();
    private static final Map<LivingEntity, List<RuleEngine.LootChange>> LOOT = new WeakHashMap<>();
    private static final Map<UUID, ResourceLocation> BIOMES = new HashMap<>();

    public static void clear() {
        DAMAGE.clear();
        LOOT.clear();
        BIOMES.clear();
    }

    private static ResourceLocation id(String path) {
        return new ResourceLocation("rewardscroll", path);
    }

    private static RewardContext context(ServerPlayer player, String event) {
        return RewardContext.of(player.server, id(event)).actor(player.getUUID())
                .at(player.serverLevel(), player.blockPosition());
    }

    private static void emitItem(ServerPlayer player, String event, ItemStack stack) {
        if (stack.isEmpty() || !RuleEngine.listens(id(event))) return;
        ItemStack copy = stack.copy();
        RewardEvents.emit(context(player, event).target(ForgeRegistries.ITEMS.getKey(copy.getItem()),
                tag -> copy.is(TagKey.create(Registries.ITEM, tag))).data("count", Integer.toString(copy.getCount())));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void damage(LivingDamageEvent event) {
        if (event.getEntity().level().isClientSide() || !(event.getSource().getEntity() instanceof ServerPlayer player)) return;
        if (!RuleEngine.listens(id("entity_killed")) && !RuleEngine.listens(id("player_death"))) return;
        DAMAGE.computeIfAbsent(event.getEntity(), key -> new LinkedHashMap<>())
                .merge(player.getUUID(), Math.min(event.getAmount(), event.getEntity().getHealth()), Float::sum);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void death(LivingDeathEvent event) {
        LivingEntity victim = event.getEntity();
        MinecraftServer server = victim.getServer();
        if (server == null || victim.level().isClientSide()) return;
        Map<UUID, Float> damage = DAMAGE.remove(victim);
        ServerPlayer responsible = event.getSource().getEntity() instanceof ServerPlayer player ? player
                : victim.getKillCredit() instanceof ServerPlayer credit ? credit : null;
        List<RuleEngine.LootChange> changes = new ArrayList<>();
        for (String name : victim instanceof ServerPlayer ? List.of("entity_killed", "player_death") : List.of("entity_killed")) {
            if (!RuleEngine.listens(id(name))) continue;
            RewardContext context = RewardContext.of(server, id(name),
                            UUID.nameUUIDFromBytes((name + victim.getUUID() + victim.level().getGameTime()).getBytes()))
                    .victim(victim.getUUID())
                    .target(ForgeRegistries.ENTITY_TYPES.getKey(victim.getType()),
                            tag -> victim.getType().is(TagKey.create(Registries.ENTITY_TYPE, tag)))
                    .at((net.minecraft.server.level.ServerLevel) victim.level(), victim.blockPosition());
            if (damage != null) damage.forEach(context::contribution);
            if (responsible != null) context.killer(responsible.getUUID()).actor(responsible.getUUID())
                    .lastAttacker(responsible.getUUID());
            else if (victim.getLastHurtByMob() instanceof ServerPlayer last) context.lastAttacker(last.getUUID());
            if (victim instanceof ServerPlayer player) context.actor(player.getUUID());
            changes.addAll(RewardEvents.emit(context).loot());
        }
        if (!changes.isEmpty()) LOOT.put(victim, changes);
    }

    /** Applies the matched rule's loot change after its reward is durable. */
    @SubscribeEvent(priority = EventPriority.LOW)
    public void drops(LivingDropsEvent event) {
        List<RuleEngine.LootChange> changes = LOOT.remove(event.getEntity());
        if (changes == null) return;
        var iterator = event.getDrops().iterator();
        while (iterator.hasNext()) {
            ItemEntity drop = iterator.next();
            ItemStack stack = drop.getItem();
            int count = stack.getCount();
            for (RuleEngine.LootChange change : changes) count = change.apply(stack, count);
            if (count <= 0) iterator.remove();
            else if (count != stack.getCount()) drop.setItem(stack.copyWithCount(Math.min(count, stack.getMaxStackSize())));
        }
    }

    @SubscribeEvent
    public void crafted(PlayerEvent.ItemCraftedEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) emitItem(player, "item_crafted", event.getCrafting());
    }

    @SubscribeEvent
    public void pickup(PlayerEvent.ItemPickupEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) emitItem(player, "item_pickup", event.getStack());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void mined(BlockEvent.BreakEvent event) {
        if (!(event.getPlayer() instanceof ServerPlayer player) || !RuleEngine.listens(id("block_mined"))) return;
        var state = event.getState();
        RewardEvents.emit(context(player, "block_mined").at(player.serverLevel(), event.getPos())
                .target(ForgeRegistries.BLOCKS.getKey(state.getBlock()),
                        tag -> state.is(TagKey.create(Registries.BLOCK, tag))));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void fished(ItemFishedEvent event) {
        if (event.getEntity() instanceof ServerPlayer player)
            for (ItemStack stack : event.getDrops()) emitItem(player, "item_fished", stack);
    }

    @SubscribeEvent
    public void dimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && RuleEngine.listens(id("dimension_changed")))
            RewardEvents.emit(context(player, "dimension_changed").target(event.getTo().location())
                    .data("from", event.getFrom().location().toString()));
    }

    @SubscribeEvent
    public void entityInteract(PlayerInteractEvent.EntityInteract event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || event.getHand() != net.minecraft.world.InteractionHand.MAIN_HAND
                || !RuleEngine.listens(id("interaction"))) return;
        var type = event.getTarget().getType();
        RewardEvents.emit(context(player, "interaction").target(ForgeRegistries.ENTITY_TYPES.getKey(type),
                tag -> type.is(TagKey.create(Registries.ENTITY_TYPE, tag))));
    }

    @SubscribeEvent
    public void blockInteract(PlayerInteractEvent.RightClickBlock event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || event.getHand() != net.minecraft.world.InteractionHand.MAIN_HAND
                || !RuleEngine.listens(id("interaction"))) return;
        var state = event.getLevel().getBlockState(event.getPos());
        RewardEvents.emit(context(player, "interaction").target(ForgeRegistries.BLOCKS.getKey(state.getBlock()),
                tag -> state.is(TagKey.create(Registries.BLOCK, tag))));
    }

    /** Biome entry is a transition. The first observation after join only records the biome. */
    @SubscribeEvent
    public void tick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || event.getServer().getTickCount() % 20 != 0) return;
        if (!RuleEngine.listens(id("biome_entered"))) { BIOMES.clear(); return; }
        for (ServerPlayer player : ServerLifecycleHooks.getCurrentServer().getPlayerList().getPlayers()) {
            var biome = player.serverLevel().getBiome(player.blockPosition());
            ResourceLocation current = biome.unwrapKey().map(key -> key.location()).orElse(null);
            if (current == null) continue;
            ResourceLocation previous = BIOMES.put(player.getUUID(), current);
            if (previous != null && !previous.equals(current))
                RewardEvents.emit(context(player, "biome_entered").target(current,
                        tag -> biome.is(TagKey.create(Registries.BIOME, tag))));
        }
    }
}
