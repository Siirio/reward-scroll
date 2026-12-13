package dev.rewardscroll.storage;

import dev.rewardscroll.api.Crystal;
import dev.rewardscroll.api.RewardGroup;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;

/** The saved shape of queued rewards. An entry is an item stack tag, optionally with an action. */
public final class Snapshots {
    public static final String ACTION = "rewardscroll_action";

    private Snapshots() {}

    public static boolean isAction(CompoundTag entry) {
        return entry.contains(ACTION, Tag.TAG_COMPOUND);
    }

    /** Splits oversized quantities into legal display stacks. Action entries keep their payload. */
    public static ListTag items(List<ItemStack> items) {
        ListTag slots = new ListTag();
        for (ItemStack item : items) {
            CompoundTag action = ActionStacks.payload(item);
            if (action != null) {
                CompoundTag saved = ActionStacks.display(item).save(new CompoundTag());
                saved.put(ACTION, action);
                slots.add(saved);
                continue;
            }
            int remaining = item.getCount();
            while (!item.isEmpty() && remaining > 0) {
                int count = Math.min(remaining, item.getMaxStackSize());
                slots.add(item.copyWithCount(count).save(new CompoundTag()));
                remaining -= count;
            }
        }
        return slots;
    }

    public static ListTag groups(List<RewardGroup> groups) {
        ListTag result = new ListTag();
        for (RewardGroup group : groups) {
            ListTag items = items(group.items());
            if (items.isEmpty()) continue;
            CompoundTag saved = new CompoundTag();
            saved.putString("TitleKey", group.titleKey());
            saved.put("Items", items);
            result.add(saved);
        }
        return result;
    }

    public static CompoundTag container(String sourceId, String titleKey, ListTag items) {
        CompoundTag container = new CompoundTag();
        container.putUUID("Id", UUID.randomUUID());
        container.putString("SourceId", sourceId);
        container.putString("TitleKey", titleKey);
        container.putLong("CreatedAt", System.currentTimeMillis());
        container.put("Items", items);
        return container;
    }

    public static CompoundTag crystal(String sourceId, Crystal crystal) {
        CompoundTag row = new CompoundTag();
        row.putUUID("Id", UUID.randomUUID());
        row.putString("SourceId", sourceId);
        row.putString("TitleKey", crystal.titleKey());
        row.putString("Type", crystal.type().name());
        row.put("Results", items(crystal.result()));
        ListTag options = new ListTag();
        for (Crystal.Option option : crystal.options()) {
            CompoundTag saved = new CompoundTag();
            saved.putString("Id", option.id());
            saved.put("Items", items(option.items()));
            options.add(saved);
        }
        row.put("Options", options);
        row.putInt("Choose", crystal.chooseCount());
        return row;
    }

    public static List<ListTag> itemLists(CompoundTag container) {
        List<ListTag> lists = new ArrayList<>();
        ListTag direct = container.getList("Items", Tag.TAG_COMPOUND);
        if (!direct.isEmpty()) lists.add(direct);
        for (Tag value : container.getList("Groups", Tag.TAG_COMPOUND))
            lists.add(((CompoundTag) value).getList("Items", Tag.TAG_COMPOUND));
        return lists;
    }

    public static List<Tag> allItems(CompoundTag container) {
        List<Tag> items = new ArrayList<>();
        itemLists(container).forEach(items::addAll);
        return items;
    }

    public static List<Tag> crystalItems(CompoundTag crystal) {
        List<Tag> items = new ArrayList<>(crystal.getList("Results", Tag.TAG_COMPOUND));
        for (Tag value : crystal.getList("Options", Tag.TAG_COMPOUND))
            items.addAll(((CompoundTag) value).getList("Items", Tag.TAG_COMPOUND));
        return items;
    }

    public static void removeCompleted(ListTag containers) {
        containers.removeIf(value -> allItems((CompoundTag) value).stream()
                .noneMatch(item -> ((CompoundTag) item).getByte("Count") > 0));
    }

    public static ListTag visibleBundles(ListTag containers, String source, int offset, int limit) {
        ListTag bundles = new ListTag();
        int visible = 0;
        for (Tag value : containers) {
            CompoundTag container = (CompoundTag) value;
            String sourceId = container.getString("SourceId");
            if (!source.isEmpty() && !sourceId.equals(source) && !sourceId.startsWith(source + ":")) continue;
            ListTag items = pending(allItems(container));
            if (items.isEmpty() || visible++ < offset) continue;
            if (bundles.size() >= limit) break;
            CompoundTag bundle = new CompoundTag();
            bundle.putUUID("id", container.getUUID("Id"));
            bundle.putString("sourceId", sourceId);
            bundle.putString("titleKey", container.getString("TitleKey"));
            bundle.putLong("createdAt", container.getLong("CreatedAt"));
            bundle.put("items", items);
            ListTag groups = new ListTag();
            for (Tag group : container.getList("Groups", Tag.TAG_COMPOUND)) {
                ListTag members = pending(((CompoundTag) group).getList("Items", Tag.TAG_COMPOUND));
                if (members.isEmpty()) continue;
                CompoundTag shown = new CompoundTag();
                shown.putString("titleKey", ((CompoundTag) group).getString("TitleKey"));
                shown.put("items", members);
                groups.add(shown);
            }
            if (!groups.isEmpty()) bundle.put("groups", groups);
            bundles.add(bundle);
        }
        return bundles;
    }

    private static ListTag pending(List<Tag> items) {
        ListTag result = new ListTag();
        for (Tag item : items) if (((CompoundTag) item).getByte("Count") > 0) result.add(item.copy());
        return result;
    }
}
