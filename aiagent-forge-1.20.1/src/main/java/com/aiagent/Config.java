package com.aiagent;

import net.minecraftforge.common.ForgeConfigSpec;

public class Config {
    public static final ForgeConfigSpec SPEC;
    public static final ForgeConfigSpec.ConfigValue<String> API_KEY, MODEL;
    public static final ForgeConfigSpec.IntValue MAX_BLOCKS, RADIUS, PORT, TICKS;

    static {
        var b = new ForgeConfigSpec.Builder();
        API_KEY = b.comment("OpenAI API key").define("apiKey", "");
        MODEL = b.comment("OpenAI model name").define("model", "gpt-6-luna");
        MAX_BLOCKS = b.comment("Max blocks placed/broken per command").defineInRange("maxBlocks", 2000, 1, 20000);
        RADIUS = b.comment("Scan radius (15 = about 30x30)").defineInRange("scanRadius", 15, 4, 32);
        PORT = b.comment("Local web page port").defineInRange("webPort", 8765, 1024, 65535);
        TICKS = b.comment("Ticks between two blocks").defineInRange("ticksPerBlock", 2, 1, 20);
        SPEC = b.build();
    }
}
