package dev.rewardscroll.storage;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/** A reward that is not an item travels as a display stack that carries its action payload. */
public final class ActionStacks {
    private static final String CARRIER = "RewardScrollPendingAction";

    private ActionStacks() {}

    public static ItemStack create(Item icon, Component name, CompoundTag action) {
        ItemStack stack = new ItemStack(icon);
        stack.setHoverName(name);
        stack.getOrCreateTag().put(CARRIER, action.copy());
        return stack;
    }

    static CompoundTag payload(ItemStack stack) {
        return stack.hasTag() && stack.getTag().contains(CARRIER, Tag.TAG_COMPOUND)
                ? stack.getTag().getCompound(CARRIER).copy() : null;
    }

    static ItemStack display(ItemStack stack) {
        ItemStack copy = stack.copyWithCount(1);
        copy.getOrCreateTag().remove(CARRIER);
        return copy;
    }
}
