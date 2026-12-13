package dev.rewardscroll.storage;

import com.mojang.logging.LogUtils;
import dev.rewardscroll.rules.RewardTypes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.storage.LevelResource;

/** Pending entries, permanent issue receipts, rule counters and recoverable inventory transfers. */
public final class RewardData extends SavedData {
    private static final String NAME = "rewardscroll";
    private static final String CONTAINERS = "RewardContainers:";
    private static final String CRYSTALS = "Crystals:";
    public static final String RECEIPT = "rewardscroll:claim";
    private final CompoundTag root;
    private final Set<String> durableBatches = new HashSet<>();
    private CompoundTag durableIssued;

    private RewardData(CompoundTag saved) {
        root = saved.copy();
        durableIssued = root.getCompound("Issued").copy();
        durableBatches.addAll(root.getCompound("BatchReceipts").getAllKeys());
    }

    public static RewardData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(RewardData::new, () -> new RewardData(new CompoundTag()), NAME);
    }

    public long revision(UUID player) {
        return root.getCompound("PlayerRevisions").getLong(player.toString());
    }

    private void touch(UUID player) {
        CompoundTag revisions = root.getCompound("PlayerRevisions");
        revisions.putLong(player.toString(), revisions.getLong(player.toString()) + 1);
        root.put("PlayerRevisions", revisions);
        setDirty();
    }

    public ListTag containers(UUID player) {
        return root.getList(CONTAINERS + player, Tag.TAG_COMPOUND);
    }

    public ListTag crystals(UUID player) {
        return root.getList(CRYSTALS + player, Tag.TAG_COMPOUND);
    }

    public void putContainers(UUID player, ListTag value) {
        put(CONTAINERS + player, value);
        touch(player);
    }

    public void putCrystals(UUID player, ListTag value) {
        put(CRYSTALS + player, value);
        touch(player);
    }

    private void put(String key, ListTag value) {
        if (value.isEmpty()) root.remove(key);
        else root.put(key, value);
    }

    /** A mutable named section for counters, repeat state and flags. Changes need setDirty. */
    public CompoundTag section(String name) {
        if (!root.contains(name, Tag.TAG_COMPOUND)) root.put(name, new CompoundTag());
        return root.getCompound(name);
    }

    @Override public CompoundTag save(CompoundTag tag) {
        return root.copy();
    }

    @Override public void save(java.io.File file) {
        if (!isDirty()) return;
        Path target = file.toPath();
        Path temporary = null;
        try {
            Files.createDirectories(target.toAbsolutePath().getParent());
            temporary = Files.createTempFile(target.toAbsolutePath().getParent(), NAME + "-", ".tmp");
            CompoundTag wrapper = new CompoundTag();
            wrapper.put("data", root.copy());
            NbtUtils.addCurrentDataVersion(wrapper);
            NbtIo.writeCompressed(wrapper, temporary.toFile());
            if (!root.equals(NbtIo.readCompressed(temporary.toFile()).getCompound("data")))
                throw new IOException("Prepared reward journal not persisted");
            net.minecraft.Util.safeReplaceFile(target, temporary, target.resolveSibling(file.getName() + "_old"));
            if (!root.equals(NbtIo.readCompressed(file).getCompound("data")))
                throw new IOException("Reward journal replacement not persisted");
            durableBatches.clear();
            durableBatches.addAll(root.getCompound("BatchReceipts").getAllKeys());
            durableIssued = root.getCompound("Issued").copy();
            super.setDirty(false);
        } catch (IOException failure) {
            setDirty();
            LogUtils.getLogger().error("Reward journal remains dirty after a save failure", failure);
        } finally {
            if (temporary != null) try { Files.deleteIfExists(temporary); }
            catch (IOException failure) { LogUtils.getLogger().warn("Could not remove prepared reward journal {}", temporary, failure); }
        }
    }

    public void flush(MinecraftServer server) {
        setDirty();
        save(server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(NAME + ".dat").toFile());
        if (isDirty()) throw new IllegalStateException("storage_unavailable");
    }

    public boolean issued(UUID player, String source) {
        return root.getCompound("Issued").getBoolean(player + ":" + source);
    }

    public boolean issuedDurably(UUID player, String source) {
        return durableIssued.getBoolean(player + ":" + source);
    }

    public void markIssued(UUID player, String source) {
        CompoundTag receipts = section("Issued");
        receipts.putBoolean(player + ":" + source, true);
        setDirty();
    }

    public void enqueueBatch(MinecraftServer server, String source, ListTag grants) {
        if (root.getCompound("BatchReceipts").getBoolean(source)) { flush(server); return; }
        String key = "Batch:" + source;
        // Keep the exact resolved snapshot even when its first disk write fails.
        if (!root.contains(key, Tag.TAG_LIST)) root.put(key, grants.copy());
        flush(server);
        finishBatch(server, source);
    }

    public boolean batchCommitted(String source) {
        return durableBatches.contains(source);
    }

    private void finishBatch(MinecraftServer server, String source) {
        String key = "Batch:" + source;
        ListTag grants = root.getList(key, Tag.TAG_COMPOUND);
        for (Tag value : grants) recover(server, ((CompoundTag) value).getUUID("Player"));
        for (Tag value : grants) {
            CompoundTag grant = (CompoundTag) value;
            UUID owner = grant.getUUID("Player");
            if (issued(owner, source)) continue;
            ListTag rows = containers(owner);
            rows.add(grant.getCompound("Container").copy());
            putContainers(owner, rows);
            markIssued(owner, source);
        }
        section("BatchReceipts").putBoolean(source, true);
        flush(server);
        root.remove(key);
        flush(server);
    }

    public void retryBatches(MinecraftServer server) {
        int remaining = 4;
        for (String key : List.copyOf(root.getAllKeys())) {
            if (!key.startsWith("Batch:") || remaining-- <= 0) continue;
            try { finishBatch(server, key.substring("Batch:".length())); }
            catch (RuntimeException failure) { LogUtils.getLogger().error("Reward batch {} remains pending", key, failure); }
        }
    }

    private static CompoundTag savedPlayer(MinecraftServer server, UUID owner) {
        var host = server.getSingleplayerProfile();
        try {
            if (host != null && owner.equals(host.getId()) && server.isSingleplayerOwner(host)) {
                Path file = server.getWorldPath(LevelResource.LEVEL_DATA_FILE);
                if (!Files.exists(file)) return new CompoundTag();
                return NbtIo.readCompressed(file.toFile()).getCompound("Data").getCompound("Player");
            }
            Path file = server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(owner + ".dat");
            if (!Files.exists(file)) return new CompoundTag();
            return NbtIo.readCompressed(file.toFile());
        } catch (IOException failure) {
            throw new IllegalStateException("storage_unavailable", failure);
        }
    }

    private static void savePlayer(ServerPlayer player) {
        CompoundTag expected = player.saveWithoutId(new CompoundTag());
        player.server.getPlayerList().saveAll();
        if (player.server.isSingleplayerOwner(player.getGameProfile())) saveOwnerLevelData(player.server);
        CompoundTag actual = savedPlayer(player.server, player.getUUID());
        if (!expected.getList("Inventory", Tag.TAG_COMPOUND).equals(actual.getList("Inventory", Tag.TAG_COMPOUND))
                || !Objects.equals(expected.getCompound("ForgeData").get(RECEIPT), actual.getCompound("ForgeData").get(RECEIPT)))
            throw new IllegalStateException("storage_unavailable");
    }

    /**
     * The integrated owner's restart inventory lives in level.dat, so write only that file.
     * A full world save also waits for every chunk in every dimension, which froze claims for up to 134 s.
     */
    private static void saveOwnerLevelData(MinecraftServer server) {
        try {
            var storage = (net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess) StorageField.FIELD.get(server);
            storage.saveDataTag(server.registryAccess(), server.getWorldData(), server.getPlayerList().getSingleplayerData());
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException("storage_unavailable", failure);
        }
    }

    private static final class StorageField {
        static final java.lang.reflect.Field FIELD =
                net.minecraftforge.fml.util.ObfuscationReflectionHelper.findField(MinecraftServer.class, "f_129744_");
    }

    /** Resolves a prepared transfer before any mutation, also for offline players. */
    public void recover(MinecraftServer server, UUID owner) {
        ServerPlayer online = server.getPlayerList().getPlayer(owner);
        if (online != null) { recover(online); return; }
        String key = "Claim:" + owner;
        if (!root.contains(key, Tag.TAG_COMPOUND)) return;
        finishRecovery(server, owner, root.getCompound(key),
                savedPlayer(server, owner).getCompound("ForgeData").getCompound(RECEIPT));
    }

    public void recover(ServerPlayer player) {
        String key = "Claim:" + player.getUUID();
        if (!root.contains(key, Tag.TAG_COMPOUND)) return;
        CompoundTag journal = root.getCompound(key);
        CompoundTag receipt = player.getPersistentData().getCompound(RECEIPT);
        if (receipt.hasUUID("Id") && journal.getUUID("Id").equals(receipt.getUUID("Id"))) savePlayer(player);
        finishRecovery(player.server, player.getUUID(), journal, receipt);
    }

    private void finishRecovery(MinecraftServer server, UUID owner, CompoundTag journal, CompoundTag receipt) {
        if (receipt.hasUUID("Id") && journal.getUUID("Id").equals(receipt.getUUID("Id"))) {
            putContainers(owner, journal.getList("Remaining", Tag.TAG_COMPOUND).copy());
            putCrystals(owner, journal.getList("Crystals", Tag.TAG_COMPOUND).copy());
        }
        root.remove("Claim:" + owner);
        flush(server);
    }

    /**
     * Journal, apply inventory and player-state actions, save the player with a receipt, finalize.
     * An action with a world side effect (a command) runs at most once and is not rolled back.
     */
    public void commit(ServerPlayer player, ListTag remaining, ListTag crystals, List<ItemStack> inventory,
                       List<CompoundTag> actions) {
        UUID owner = player.getUUID();
        String key = "Claim:" + owner;
        UUID operation = UUID.randomUUID();
        CompoundTag journal = new CompoundTag();
        journal.putUUID("Id", operation);
        journal.put("Remaining", remaining.copy());
        journal.put("Crystals", crystals.copy());
        root.put(key, journal);
        flush(player.server);
        for (int slot = 0; slot < inventory.size(); slot++) player.getInventory().items.set(slot, inventory.get(slot));
        CompoundTag receipt = new CompoundTag();
        receipt.putUUID("Id", operation);
        player.getPersistentData().put(RECEIPT, receipt);
        for (CompoundTag action : actions) {
            try { RewardTypes.execute(player, action); }
            catch (RuntimeException failure) { LogUtils.getLogger().error("Reward action failed for {}: {}", owner, action, failure); }
        }
        player.getInventory().setChanged();
        savePlayer(player);
        putContainers(owner, remaining.copy());
        putCrystals(owner, crystals.copy());
        root.remove(key);
        flush(player.server);
        // Creative category tabs ignore ordinary slot packets and accept full contents.
        if (player.isCreative()) player.inventoryMenu.sendAllDataToRemote();
        else player.inventoryMenu.broadcastChanges();
    }
}
