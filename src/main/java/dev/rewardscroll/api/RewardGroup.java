package dev.rewardscroll.api;

import java.util.List;
import net.minecraft.world.item.ItemStack;

/** A titled set of fixed entries inside one reward bundle. */
public record RewardGroup(String titleKey, List<ItemStack> items) {
    public RewardGroup {
        items = items.stream().map(ItemStack::copy).toList();
    }
}
