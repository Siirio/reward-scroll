package dev.rewardscroll.api;

import java.util.List;
import net.minecraft.world.item.ItemStack;

/**
 * One separately consumable crystal event. A random crystal holds the result that the server
 * already rolled. A choice crystal holds every eligible option and the exact number to choose.
 */
public record Crystal(String titleKey, Type type, List<ItemStack> result, List<Option> options, int chooseCount) {
    public enum Type { RANDOM, CHOICE }

    public record Option(String id, List<ItemStack> items) {
        public Option {
            if (id == null || id.isBlank()) throw new IllegalArgumentException("Missing option id");
            items = items.stream().map(ItemStack::copy).toList();
            if (items.isEmpty()) throw new IllegalArgumentException("Empty option " + id);
        }
    }

    public Crystal {
        result = result.stream().map(ItemStack::copy).toList();
        options = List.copyOf(options);
        if (type == Type.RANDOM && result.isEmpty()) throw new IllegalArgumentException("Random crystal has no result");
        if (type == Type.CHOICE) {
            if (chooseCount < 1 || chooseCount > options.size())
                throw new IllegalArgumentException("choose_count must be between 1 and the option count");
            if (options.stream().map(Option::id).distinct().count() != options.size())
                throw new IllegalArgumentException("Option ids must be distinct");
        }
    }

    public static Crystal random(String titleKey, List<ItemStack> result) {
        return new Crystal(titleKey, Type.RANDOM, result, List.of(), 0);
    }

    public static Crystal choice(String titleKey, List<Option> options, int chooseCount) {
        return new Crystal(titleKey, Type.CHOICE, List.of(), options, chooseCount);
    }
}
