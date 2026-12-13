package dev.rewardscroll;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import dev.rewardscroll.api.RewardApi;
import dev.rewardscroll.api.RewardContext;
import dev.rewardscroll.rules.Rule;
import dev.rewardscroll.rules.RuleEngine;
import dev.rewardscroll.rules.RuleLoader;
import dev.rewardscroll.storage.RewardData;
import java.util.List;
import java.util.UUID;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;

/** Operator tools: validate, inspect, preview and test grants. */
final class RewardCommands {
    private RewardCommands() {}

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        var player = Commands.argument("player", EntityArgument.player());
        dispatcher.register(Commands.literal("rewardscroll").requires(source -> source.hasPermission(2))
                .then(Commands.literal("validate").executes(context -> {
                    var errors = RuleLoader.lastErrors();
                    errors.forEach(error -> say(context, error));
                    say(context, errors.size() + " rejected files, " + RuleEngine.rules().size() + " active rules");
                    return errors.isEmpty() ? 1 : 0;
                }))
                .then(Commands.literal("reload").executes(context -> {
                    context.getSource().getServer().getCommands().performPrefixedCommand(context.getSource(), "reload");
                    return 1;
                }))
                .then(Commands.literal("pending").then(Commands.argument("player", EntityArgument.player()).executes(context -> {
                    ServerPlayer target = EntityArgument.getPlayer(context, "player");
                    var bundles = RewardApi.bundles(target, "");
                    say(context, bundles.size() + " bundles, " + RewardApi.totalItems(target) + " items, "
                            + RewardApi.pendingCrystals(target) + " crystals");
                    for (int index = 0; index < Math.min(20, bundles.size()); index++)
                        say(context, bundles.getCompound(index).getString("sourceId"));
                    return bundles.size();
                })))
                .then(Commands.literal("counters").executes(context -> {
                    var counters = RewardData.get(context.getSource().getServer()).section("Counters");
                    counters.getAllKeys().stream().sorted().limit(50)
                            .forEach(key -> say(context, key + " = " + counters.getInt(key)));
                    return counters.size();
                }))
                .then(Commands.literal("simulate").then(Commands.argument("rule", ResourceLocationArgument.id())
                        .executes(context -> {
                            var id = ResourceLocationArgument.getId(context, "rule");
                            var found = find(id);
                            say(context, found == null ? "Unknown rule " + id : "Rule " + id + " is valid. No state changed.");
                            return found == null ? 0 : 1;
                        })))
                .then(Commands.literal("give").then(player
                        .then(Commands.literal("rule").then(Commands.argument("rule", ResourceLocationArgument.id())
                                .executes(context -> {
                                    ServerPlayer target = EntityArgument.getPlayer(context, "player");
                                    Rule rule = find(ResourceLocationArgument.getId(context, "rule"));
                                    if (rule == null) return 0;
                                    // Test grant. Conditions, counters and repeat state are not read or changed.
                                    RuleEngine.grant(rule, RewardContext.of(target.server, rule.id()).actor(target.getUUID()),
                                            List.of(target.getUUID()), "admin:" + UUID.randomUUID());
                                    return 1;
                                })))
                        .then(Commands.literal("item").then(Commands.argument("item", ResourceLocationArgument.id())
                                .then(Commands.argument("count", IntegerArgumentType.integer(1, 4096)).executes(context -> {
                                    ServerPlayer target = EntityArgument.getPlayer(context, "player");
                                    var item = ForgeRegistries.ITEMS.getValue(ResourceLocationArgument.getId(context, "item"));
                                    if (item == null) return 0;
                                    ItemStack stack = new ItemStack(item);
                                    int count = IntegerArgumentType.getInteger(context, "count");
                                    var stacks = new java.util.ArrayList<ItemStack>();
                                    while (count > 0) {
                                        int size = Math.min(count, stack.getMaxStackSize());
                                        stacks.add(stack.copyWithCount(size));
                                        count -= size;
                                    }
                                    RewardApi.enqueue(target.server, target.getUUID(), "admin:" + UUID.randomUUID(),
                                            "rewardscroll.title", stacks);
                                    return 1;
                                })))))));
    }

    private static Rule find(net.minecraft.resources.ResourceLocation id) {
        return RuleEngine.rules().stream().filter(rule -> rule.id().equals(id)).findFirst().orElse(null);
    }

    private static void say(CommandContext<CommandSourceStack> context, String text) {
        context.getSource().sendSuccess(() -> Component.literal(text), false);
    }
}
