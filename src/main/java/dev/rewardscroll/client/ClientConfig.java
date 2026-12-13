package dev.rewardscroll.client;

import net.minecraftforge.common.ForgeConfigSpec;

public final class ClientConfig {
    public static final ForgeConfigSpec SPEC;
    public static final ForgeConfigSpec.BooleanValue REDUCED_MOTION;

    static {
        ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder();
        REDUCED_MOTION = builder.comment("Shortens reward animations. Reward timing and validation do not change.")
                .define("reducedMotion", false);
        SPEC = builder.build();
    }

    private ClientConfig() {}
}
