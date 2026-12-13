package dev.rewardscroll.api;

import dev.rewardscroll.storage.InventoryPlan;
import dev.rewardscroll.storage.RewardData;
import dev.rewardscroll.storage.Snapshots;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerPlayer;

/** Server-validated claim, crystal opening and choice selection. Every commit is journaled. */
public final class ClaimService {
    /** An item index of -1 selects every pending entry of the container. */
    public record Selection(UUID container, int item) {}

    private ClaimService() {}

    public static boolean mayClaim(ServerPlayer player) {
        return player.isAlive() && !player.isSpectator() && player.containerMenu == player.inventoryMenu
                && player.inventoryMenu.getCarried().isEmpty();
    }

    public static boolean claim(ServerPlayer player, List<Selection> selections) {
        if (!mayClaim(player) || selections.isEmpty()) return false;
        RewardData data = RewardData.get(player.server);
        data.recover(player);
        ListTag containers = data.containers(player.getUUID()).copy();
        InventoryPlan plan = InventoryPlan.of(player);
        List<CompoundTag> actions = new ArrayList<>();
        boolean transferred = false;
        for (Selection selection : selections) {
            for (Tag value : containers) {
                CompoundTag container = (CompoundTag) value;
                if (!container.getUUID("Id").equals(selection.container())) continue;
                int index = 0;
                for (ListTag items : Snapshots.itemLists(container)) for (int slot = 0; slot < items.size(); slot++, index++) {
                    CompoundTag item = items.getCompound(slot);
                    if (selection.item() >= 0 && selection.item() != index) continue;
                    if (item.getByte("Count") <= 0 || !plan.addEntry(item)) continue;
                    if (Snapshots.isAction(item)) actions.add(item.getCompound(Snapshots.ACTION).copy());
                    item.putByte("Count", (byte) 0);
                    transferred = true;
                }
            }
        }
        if (!transferred) return false;
        Snapshots.removeCompleted(containers);
        data.commit(player, containers, data.crystals(player.getUUID()), plan.slots(), actions);
        return true;
    }

    /** Result of a crystal interaction. Entries are filled only after a committed grant. */
    public record Outcome(boolean accepted, boolean committed, ListTag entries) {
        static Outcome rejected() { return new Outcome(false, false, new ListTag()); }
    }

    /** Opens the first queued crystal. A random crystal grants now. A choice crystal waits for choices. */
    public static Outcome open(ServerPlayer player, UUID crystalId) {
        if (!mayClaim(player)) return Outcome.rejected();
        RewardData data = RewardData.get(player.server);
        data.recover(player);
        ListTag crystals = data.crystals(player.getUUID()).copy();
        if (crystals.isEmpty() || !crystals.getCompound(0).getUUID("Id").equals(crystalId)) return Outcome.rejected();
        CompoundTag crystal = crystals.getCompound(0);
        if (isRandom(crystal)) return commitCrystal(player, data, crystals, crystal.getList("Results", Tag.TAG_COMPOUND));
        if (!canOpen(player, crystal)) return Outcome.rejected();
        crystal.putBoolean("Opened", true);
        data.putCrystals(player.getUUID(), crystals);
        data.flush(player.server);
        return new Outcome(true, false, new ListTag());
    }

    /** Toggles one option. The last required selection commits the whole bundle. */
    public static Outcome select(ServerPlayer player, UUID crystalId, String option) {
        if (!mayClaim(player)) return Outcome.rejected();
        RewardData data = RewardData.get(player.server);
        data.recover(player);
        ListTag crystals = data.crystals(player.getUUID()).copy();
        if (crystals.isEmpty() || !crystals.getCompound(0).getUUID("Id").equals(crystalId)) return Outcome.rejected();
        CompoundTag crystal = crystals.getCompound(0);
        if (isRandom(crystal) || !crystal.getBoolean("Opened")) return Outcome.rejected();
        List<String> selected = new ArrayList<>(selected(crystal));
        if (!selected.remove(option)) {
            if (optionItems(crystal, option) == null) return Outcome.rejected();
            selected.add(option);
        } else {
            save(data, player, crystals, crystal, selected);
            return new Outcome(true, false, new ListTag());
        }
        int required = crystal.getInt("Choose");
        if (selected.size() >= required) {
            ListTag entries = new ListTag();
            for (String id : selected) entries.addAll(optionItems(crystal, id));
            if (selected.size() == required) {
                Outcome outcome = commitCrystal(player, data, crystals, entries);
                if (outcome.accepted()) return outcome;
            }
            return Outcome.rejected();
        }
        if (!completable(player, crystal, selected)) return Outcome.rejected();
        save(data, player, crystals, crystal, selected);
        return new Outcome(true, false, new ListTag());
    }

    public static boolean canOpen(ServerPlayer player, CompoundTag crystal) {
        if (isRandom(crystal)) {
            InventoryPlan plan = InventoryPlan.of(player);
            return plan.addAll(crystal.getList("Results", Tag.TAG_COMPOUND));
        }
        // A saved selection that no longer fits stays selected. The player can still change it.
        return completable(player, crystal, List.of()) ;
    }

    /** True when at least one legal completion of the selection fits the current inventory. */
    private static boolean completable(ServerPlayer player, CompoundTag crystal, List<String> fixed) {
        InventoryPlan base = InventoryPlan.of(player);
        for (String id : fixed) {
            ListTag items = optionItems(crystal, id);
            if (items == null || !base.addAll(items)) return false;
        }
        List<ListTag> rest = new ArrayList<>();
        for (Tag value : crystal.getList("Options", Tag.TAG_COMPOUND)) {
            CompoundTag option = (CompoundTag) value;
            if (!fixed.contains(option.getString("Id"))) rest.add(option.getList("Items", Tag.TAG_COMPOUND));
        }
        int[] budget = {4000};
        return search(base, rest, 0, crystal.getInt("Choose") - fixed.size(), budget);
    }

    private static boolean search(InventoryPlan plan, List<ListTag> options, int from, int remaining, int[] budget) {
        if (remaining <= 0) return true;
        for (int index = from; index <= options.size() - remaining; index++) {
            if (--budget[0] < 0) return false;
            InventoryPlan next = plan.copy();
            if (next.addAll(options.get(index)) && search(next, options, index + 1, remaining - 1, budget)) return true;
        }
        return false;
    }

    private static Outcome commitCrystal(ServerPlayer player, RewardData data, ListTag crystals, ListTag entries) {
        InventoryPlan plan = InventoryPlan.of(player);
        if (!plan.addAll(entries)) return Outcome.rejected();
        List<CompoundTag> actions = new ArrayList<>();
        for (Tag value : entries)
            if (Snapshots.isAction((CompoundTag) value)) actions.add(((CompoundTag) value).getCompound(Snapshots.ACTION).copy());
        crystals.remove(0);
        data.commit(player, data.containers(player.getUUID()), crystals, plan.slots(), actions);
        return new Outcome(true, true, entries.copy());
    }

    private static void save(RewardData data, ServerPlayer player, ListTag crystals, CompoundTag crystal, List<String> selected) {
        ListTag saved = new ListTag();
        selected.forEach(id -> saved.add(StringTag.valueOf(id)));
        crystal.put("Selected", saved);
        data.putCrystals(player.getUUID(), crystals);
        data.flush(player.server);
    }

    public static boolean isRandom(CompoundTag crystal) {
        return crystal.getString("Type").equals("RANDOM");
    }

    private static List<String> selected(CompoundTag crystal) {
        return crystal.getList("Selected", Tag.TAG_STRING).stream().map(Tag::getAsString).toList();
    }

    private static ListTag optionItems(CompoundTag crystal, String id) {
        for (Tag value : crystal.getList("Options", Tag.TAG_COMPOUND)) {
            CompoundTag option = (CompoundTag) value;
            if (option.getString("Id").equals(id)) return option.getList("Items", Tag.TAG_COMPOUND);
        }
        return null;
    }
}
