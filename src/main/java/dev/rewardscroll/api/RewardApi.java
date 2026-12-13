package dev.rewardscroll.api;

import dev.rewardscroll.storage.RewardData;
import dev.rewardscroll.storage.Snapshots;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/**
 * Public server-side entry point. Call every method on the server thread.
 * A source id is the idempotency key: one player receives one source id at most once.
 * Every enqueue returns after the entitlement and its receipt are read back from disk.
 */
public final class RewardApi {
    private RewardApi() {}

    public static boolean hasIssued(MinecraftServer server, UUID player, String sourceId) {
        requireSource(sourceId);
        return RewardData.get(server).issuedDurably(player, sourceId);
    }

    public static boolean containsPending(MinecraftServer server, UUID player, Predicate<ItemStack> matches) {
        RewardData data = RewardData.get(server);
        data.recover(server, player);
        for (Tag value : data.containers(player))
            for (Tag item : Snapshots.allItems((CompoundTag) value)) {
                ItemStack stack = ItemStack.of((CompoundTag) item);
                if (!stack.isEmpty() && matches.test(stack)) return true;
            }
        for (Tag value : data.crystals(player))
            for (Tag item : Snapshots.crystalItems((CompoundTag) value)) {
                ItemStack stack = ItemStack.of((CompoundTag) item);
                if (!stack.isEmpty() && matches.test(stack)) return true;
            }
        return false;
    }

    public static void enqueue(MinecraftServer server, UUID player, String sourceId, String titleKey, List<ItemStack> items) {
        enqueue(server, player, sourceId, titleKey, items, List.of(), List.of());
    }

    public static void enqueueGrouped(MinecraftServer server, UUID player, String sourceId, String titleKey,
                                      List<RewardGroup> groups) {
        if (groups == null || groups.isEmpty()) return;
        enqueue(server, player, sourceId, titleKey, List.of(), groups, List.of());
    }

    /** Fixed entries, titled groups and crystal events commit together under one receipt. */
    public static void enqueue(MinecraftServer server, UUID player, String sourceId, String titleKey,
                               List<ItemStack> items, List<RewardGroup> groups, List<Crystal> crystals) {
        requireSource(sourceId);
        RewardData data = RewardData.get(server);
        data.recover(server, player);
        if (data.issued(player, sourceId)) { data.flush(server); return; }
        ListTag slots = Snapshots.items(items);
        ListTag savedGroups = Snapshots.groups(groups);
        if (!slots.isEmpty() || !savedGroups.isEmpty()) {
            CompoundTag container = Snapshots.container(sourceId, titleKey, slots);
            if (!savedGroups.isEmpty()) container.put("Groups", savedGroups);
            ListTag containers = data.containers(player);
            containers.add(container);
            data.putContainers(player, containers);
        }
        if (!crystals.isEmpty()) {
            ListTag rows = data.crystals(player);
            for (int index = 0; index < crystals.size(); index++)
                rows.add(Snapshots.crystal(sourceId + "#" + index, crystals.get(index)));
            data.putCrystals(player, rows);
        }
        data.markIssued(player, sourceId);
        data.flush(server);
    }

    /** Persists all resolved results before touching any recipient. */
    public static void enqueueBatch(MinecraftServer server, String sourceId, List<RewardGrant> grants) {
        enqueueFrozenBatch(server, sourceId, freezeBatch(sourceId, grants));
    }

    /** The caller may persist this immutable snapshot and retry it without a second roll. */
    public static ListTag freezeBatch(String sourceId, List<RewardGrant> grants) {
        requireSource(sourceId);
        ListTag snapshot = new ListTag();
        Set<UUID> recipients = new HashSet<>();
        for (RewardGrant grant : grants) {
            if (!recipients.add(grant.recipient())) throw new IllegalArgumentException("Duplicate batch recipient");
            CompoundTag container = Snapshots.container(sourceId, grant.titleKey(), new ListTag());
            container.put("Groups", Snapshots.groups(grant.groups()));
            CompoundTag row = new CompoundTag();
            row.putUUID("Player", grant.recipient());
            row.put("Container", container);
            snapshot.add(row);
        }
        return snapshot;
    }

    public static void enqueueFrozenBatch(MinecraftServer server, String sourceId, ListTag snapshot) {
        Set<UUID> recipients = new HashSet<>();
        for (Tag value : snapshot) {
            CompoundTag row = (CompoundTag) value;
            if (!row.hasUUID("Player") || !recipients.add(row.getUUID("Player"))
                    || !sourceId.equals(row.getCompound("Container").getString("SourceId")))
                throw new IllegalArgumentException("Invalid frozen reward batch");
        }
        RewardData data = RewardData.get(server);
        data.enqueueBatch(server, sourceId, snapshot);
        if (!data.batchCommitted(sourceId)) throw new IllegalStateException("storage_unavailable");
    }

    public static void flush(MinecraftServer server) {
        RewardData.get(server).flush(server);
    }

    public static ListTag bundles(ServerPlayer player, int offset, int limit) {
        if (offset < 0 || limit < 1) throw new IllegalArgumentException("Invalid reward page");
        return Snapshots.visibleBundles(RewardData.get(player.server).containers(player.getUUID()), "", offset, limit);
    }

    public static ListTag bundles(ServerPlayer player, String source) {
        return Snapshots.visibleBundles(RewardData.get(player.server).containers(player.getUUID()), source, 0, Integer.MAX_VALUE);
    }

    public static int count(ServerPlayer player) {
        return bundles(player, "").size();
    }

    public static int totalItems(ServerPlayer player) {
        int count = 0;
        for (Tag value : RewardData.get(player.server).containers(player.getUUID()))
            for (Tag item : Snapshots.allItems((CompoundTag) value))
                count += Math.max(0, ((CompoundTag) item).getByte("Count"));
        return count;
    }

    public static int pendingCrystals(ServerPlayer player) {
        return RewardData.get(player.server).crystals(player.getUUID()).size();
    }

    public static void discardBySource(MinecraftServer server, Collection<UUID> players, String source) {
        RewardData data = RewardData.get(server);
        boolean changed = false;
        for (UUID player : players) {
            data.recover(server, player);
            ListTag containers = data.containers(player);
            ListTag crystals = data.crystals(player);
            boolean removed = containers.removeIf(value -> matches((CompoundTag) value, source));
            boolean removedCrystal = crystals.removeIf(value -> matches((CompoundTag) value, source));
            if (removed) data.putContainers(player, containers);
            if (removedCrystal) data.putCrystals(player, crystals);
            changed |= removed || removedCrystal;
        }
        if (changed) data.flush(server);
    }

    public static boolean claim(ServerPlayer player, UUID bundleId) {
        return claimBundles(player, List.of(bundleId));
    }

    /** Claims each entry that fits completely. An entry is never split. */
    public static boolean claimBundles(ServerPlayer player, Collection<UUID> bundleIds) {
        if (bundleIds == null || bundleIds.isEmpty()) return false;
        List<ClaimService.Selection> selected = new ArrayList<>();
        for (Tag value : RewardData.get(player.server).containers(player.getUUID())) {
            CompoundTag container = (CompoundTag) value;
            if (bundleIds.contains(container.getUUID("Id"))) selected.add(new ClaimService.Selection(container.getUUID("Id"), -1));
        }
        return ClaimService.claim(player, selected);
    }

    private static boolean matches(CompoundTag row, String source) {
        String candidate = row.getString("SourceId");
        return candidate.equals(source) || candidate.startsWith(source + ":") || candidate.startsWith(source + "#");
    }

    private static void requireSource(String sourceId) {
        if (sourceId == null || sourceId.isBlank()) throw new IllegalArgumentException("Missing reward source");
    }
}
