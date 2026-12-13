package dev.rewardscroll;

import com.mojang.logging.LogUtils;
import dev.rewardscroll.event.NativeEvents;
import dev.rewardscroll.net.RewardNetwork;
import dev.rewardscroll.rules.RuleLoader;
import dev.rewardscroll.storage.RewardData;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.AddReloadListenerEvent;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.loading.FMLEnvironment;

@Mod(RewardScroll.MOD_ID)
public final class RewardScroll {
    public static final String MOD_ID = "rewardscroll";

    public RewardScroll() {
        RewardNetwork.register();
        if (FMLEnvironment.dist == Dist.CLIENT)
            ModLoadingContext.get().registerConfig(ModConfig.Type.CLIENT, dev.rewardscroll.client.ClientConfig.SPEC);
        MinecraftForge.EVENT_BUS.register(new NativeEvents());
        MinecraftForge.EVENT_BUS.addListener((AddReloadListenerEvent event) -> event.addListener(new RuleLoader()));
        MinecraftForge.EVENT_BUS.addListener((RegisterCommandsEvent event) -> RewardCommands.register(event.getDispatcher()));
        MinecraftForge.EVENT_BUS.addListener(this::started);
        MinecraftForge.EVENT_BUS.addListener(this::stopped);
        MinecraftForge.EVENT_BUS.addListener(this::tick);
        MinecraftForge.EVENT_BUS.addListener(this::login);
        MinecraftForge.EVENT_BUS.addListener(this::cloned);
    }

    private void started(ServerStartedEvent event) {
        RewardData.get(event.getServer()).retryBatches(event.getServer());
    }

    private void stopped(ServerStoppedEvent event) {
        RewardNetwork.clear();
        NativeEvents.clear();
    }

    private void tick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END && event.getServer().getTickCount() % 20 == 0)
            RewardData.get(event.getServer()).retryBatches(event.getServer());
    }

    private void login(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        try {
            RewardData.get(player.server).recover(player);
        } catch (RuntimeException failure) {
            LogUtils.getLogger().error("Reward recovery remains pending for {}", player.getUUID(), failure);
            player.connection.disconnect(Component.translatable("rewardscroll.storage_unavailable"));
        }
    }

    private void cloned(PlayerEvent.Clone event) {
        var receipt = event.getOriginal().getPersistentData().get(RewardData.RECEIPT);
        if (receipt != null) event.getEntity().getPersistentData().put(RewardData.RECEIPT, receipt.copy());
    }
}
