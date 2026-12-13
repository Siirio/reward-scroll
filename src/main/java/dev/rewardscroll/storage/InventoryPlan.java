package dev.rewardscroll.storage;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/** A copy of the 36 general storage slots. Armor, offhand and crafting slots are never free storage. */
public final class InventoryPlan {
    private final List<ItemStack> slots;
    private final int limit;

    private InventoryPlan(List<ItemStack> slots, int limit) {
        this.slots = slots;
        this.limit = limit;
    }

    public static InventoryPlan of(ServerPlayer player) {
        List<ItemStack> slots = new ArrayList<>();
        for (ItemStack item : player.getInventory().items) slots.add(item.copy());
        return new InventoryPlan(slots, player.getInventory().getMaxStackSize());
    }

    public InventoryPlan copy() {
        List<ItemStack> copy = new ArrayList<>();
        for (ItemStack item : slots) copy.add(item.copy());
        return new InventoryPlan(copy, limit);
    }

    public List<ItemStack> slots() {
        return slots;
    }

    /** All or nothing for every entry in the list. A failed call may leave this plan changed. */
    public boolean addAll(ListTag entries) {
        for (Tag value : entries) if (!addEntry((CompoundTag) value)) return false;
        return true;
    }

    /** All or nothing for one entry. An action entry needs no slot. */
    public boolean addEntry(CompoundTag entry) {
        if (Snapshots.isAction(entry)) return true;
        ItemStack incoming = ItemStack.of(entry);
        // An item from a removed mod stays queued and is never consumed.
        if (incoming.isEmpty()) return false;
        int max = Math.min(incoming.getMaxStackSize(), limit);
        int room = 0;
        for (ItemStack existing : slots) {
            if (existing.isEmpty()) room += max;
            else if (ItemStack.isSameItemSameTags(existing, incoming))
                room += Math.max(0, Math.min(existing.getMaxStackSize(), limit) - existing.getCount());
        }
        if (room < incoming.getCount()) return false;
        for (ItemStack existing : slots) {
            if (incoming.isEmpty()) return true;
            if (existing.isEmpty() || !ItemStack.isSameItemSameTags(existing, incoming)) continue;
            int moved = Math.min(incoming.getCount(), Math.max(0, Math.min(existing.getMaxStackSize(), limit) - existing.getCount()));
            existing.grow(moved);
            incoming.shrink(moved);
        }
        for (int slot = 0; slot < slots.size() && !incoming.isEmpty(); slot++) {
            if (!slots.get(slot).isEmpty()) continue;
            int moved = Math.min(incoming.getCount(), max);
            slots.set(slot, incoming.copyWithCount(moved));
            incoming.shrink(moved);
        }
        return incoming.isEmpty();
    }
}
