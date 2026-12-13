package dev.rewardscroll.api;

import dev.rewardscroll.rules.RuleEngine;

/** Emission point for native adapters, other mods and scripts. Call on the server thread. */
public final class RewardEvents {
    private RewardEvents() {}

    public static RuleEngine.Result emit(RewardContext context) {
        return RuleEngine.emit(context);
    }
}
