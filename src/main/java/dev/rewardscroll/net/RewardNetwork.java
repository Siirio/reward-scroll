package dev.rewardscroll.net;

import com.mojang.logging.LogUtils;
import dev.rewardscroll.api.ClaimService;
import dev.rewardscroll.storage.InventoryPlan;
import dev.rewardscroll.storage.RewardData;
import dev.rewardscroll.storage.Snapshots;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

/** The client sends only ids. The server owns amounts, results and validation. */
public final class RewardNetwork {
    public static final int REFRESH = 0, CLAIM = 1, OPEN = 2, SELECT = 3;
    private static final int VISIBLE_LIMIT = 200;
    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation("rewardscroll", "main"), () -> "1", "1"::equals, "1"::equals);
    private static final Map<UUID, Long> LAST_REFRESH = new HashMap<>();
    private static final UUID NONE = new UUID(0, 0);

    public record Request(int action, long revision, UUID target, int item, String option) {
        static Request read(FriendlyByteBuf b) {
            return new Request(b.readVarInt(), b.readLong(), b.readUUID(), b.readVarInt(), b.readUtf(256));
        }
        static void write(Request p, FriendlyByteBuf b) {
            b.writeVarInt(p.action); b.writeLong(p.revision); b.writeUUID(p.target); b.writeVarInt(p.item); b.writeUtf(p.option, 256);
        }
    }

    /** State holds revision, entries, crystal count and the first crystal. Reveal is set after a grant. */
    public record State(CompoundTag data) {
        static State read(FriendlyByteBuf b) { CompoundTag tag = b.readNbt(); return new State(tag == null ? new CompoundTag() : tag); }
        static void write(State p, FriendlyByteBuf b) { b.writeNbt(p.data); }
    }

    private RewardNetwork() {}

    public static void register() {
        CHANNEL.messageBuilder(Request.class, 0, NetworkDirection.PLAY_TO_SERVER).encoder(Request::write)
                .decoder(Request::read).consumerMainThread((packet, context) -> {
                    ServerPlayer player = context.get().getSender();
                    if (player != null) {
                        try { handle(player, packet); }
                        catch (RuntimeException failure) {
                            LogUtils.getLogger().error("Reward operation retained for {}", player.getUUID(), failure);
                            player.connection.disconnect(Component.translatable("rewardscroll.storage_unavailable"));
                        }
                    }
                    context.get().setPacketHandled(true);
                }).add();
        CHANNEL.messageBuilder(State.class, 1, NetworkDirection.PLAY_TO_CLIENT).encoder(State::write)
                .decoder(State::read).consumerMainThread((packet, context) -> {
                    DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                            () -> () -> dev.rewardscroll.client.RewardOverlay.accept(packet.data()));
                    context.get().setPacketHandled(true);
                }).add();
    }

    public static void send(int action, long revision, UUID target, int item, String option) {
        CHANNEL.sendToServer(new Request(action, revision, target == null ? NONE : target, item, option));
    }

    public static void clear() {
        LAST_REFRESH.clear();
    }

    private static void handle(ServerPlayer player, Request request) {
        long now = player.server.getTickCount();
        if (request.action == REFRESH) {
            Long last = LAST_REFRESH.get(player.getUUID());
            if (last != null && now - last < 4 && now >= last) return;
            LAST_REFRESH.put(player.getUUID(), now);
        }
        RewardData data = RewardData.get(player.server);
        data.recover(player);
        ClaimService.Outcome outcome = null;
        // A stale revision never mutates. The fresh state lets the client retry.
        if (request.action != REFRESH && request.revision == data.revision(player.getUUID())) {
            switch (request.action) {
                case CLAIM -> {
                    if (request.item >= 0) ClaimService.claim(player,
                            List.of(new ClaimService.Selection(request.target, request.item)));
                }
                case OPEN -> outcome = ClaimService.open(player, request.target);
                case SELECT -> outcome = ClaimService.select(player, request.target, request.option);
                default -> { }
            }
        }
        CompoundTag state = state(player, data);
        if (request.action != REFRESH) {
            state.putInt("Reply", request.action);
            state.putBoolean("Accepted", outcome == null || outcome.accepted());
            if (outcome != null && outcome.committed()) {
                state.putUUID("Committed", request.target);
                state.put("Reveal", outcome.entries());
            }
        }
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new State(state));
    }

    private static CompoundTag state(ServerPlayer player, RewardData data) {
        CompoundTag state = new CompoundTag();
        state.putLong("Revision", data.revision(player.getUUID()));
        InventoryPlan plan = InventoryPlan.of(player);
        ListTag entries = new ListTag();
        int total = 0;
        for (Tag value : data.containers(player.getUUID())) {
            CompoundTag container = (CompoundTag) value;
            int index = 0;
            for (ListTag items : Snapshots.itemLists(container)) for (Tag item : items) {
                CompoundTag entry = (CompoundTag) item;
                int current = index++;
                if (entry.getByte("Count") <= 0) continue;
                total++;
                if (entries.size() >= VISIBLE_LIMIT) continue;
                CompoundTag row = new CompoundTag();
                row.putUUID("Container", container.getUUID("Id"));
                row.putInt("Item", current);
                row.put("Stack", entry.copy());
                row.putBoolean("Fits", plan.copy().addEntry(entry));
                entries.add(row);
            }
        }
        state.put("Entries", entries);
        state.putInt("Total", total);
        ListTag crystals = data.crystals(player.getUUID());
        state.putInt("Crystals", crystals.size());
        if (!crystals.isEmpty()) {
            CompoundTag first = crystals.getCompound(0).copy();
            // The random result stays on the server until the grant commits.
            first.remove("Results");
            first.remove("SourceId");
            first.putBoolean("CanOpen", ClaimService.canOpen(player, crystals.getCompound(0)));
            state.put("Crystal", first);
        }
        return state;
    }
}
