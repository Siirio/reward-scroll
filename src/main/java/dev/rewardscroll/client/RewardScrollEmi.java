package dev.rewardscroll.client;

import dev.emi.emi.api.EmiEntrypoint;
import dev.emi.emi.api.EmiPlugin;
import dev.emi.emi.api.EmiRegistry;
import dev.emi.emi.api.widget.Bounds;
import java.util.function.Consumer;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;

/** EMI discovers this optional client plugin through its annotation. */
@EmiEntrypoint
public final class RewardScrollEmi implements EmiPlugin {
    @Override public void register(EmiRegistry registry) {
        registry.addExclusionArea(InventoryScreen.class, (screen, consumer) -> reserve(screen, consumer));
        registry.addExclusionArea(CreativeModeInventoryScreen.class, (screen, consumer) -> reserve(screen, consumer));
    }

    private static void reserve(AbstractContainerScreen<?> screen, Consumer<Bounds> consumer) {
        for (var area : RewardOverlay.areas(screen))
            consumer.accept(new Bounds(area.getX(), area.getY(), area.getWidth(), area.getHeight()));
    }
}
