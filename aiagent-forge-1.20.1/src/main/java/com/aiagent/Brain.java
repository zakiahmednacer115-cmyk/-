package com.aiagent;

import com.google.gson.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;

public class Brain {
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    private static final Deque<String[]> MEMORY = new ArrayDeque<>(); // last 5 {command, plan}
    static boolean busy;

    private static final String SYSTEM = """
        You are a Minecraft 1.20.1 building agent. The user writes in Arabic, Algerian Darija or English.
        Reply ONLY with a JSON object:
        {"say":"short reply in the user's language",
         "ops":[{"from":[x,y,z],"to":[x,y,z],"block":"minecraft:oak_planks","replace":false}]}
        Each op fills a cuboid. Coordinates are relative to the player's feet. +x east, +z south, y=0 is feet level,
        y=-1 is usually the floor. Ops apply in order; a later op overrides an earlier one.
        Read the scan first. To divide a floor, find the walls, compute the middle, build partition walls
        of the same height and leave 1x2 door openings with a later op using minecraft:air.
        Never build over or break existing blocks unless the user explicitly asks; only then set replace=true.
        Blocks you built earlier can be changed with replace=false. Do not place doors or beds.
        Never exceed MAXBLOCKS blocks. If the request is unclear, return empty ops and ask in "say".
        If an image is attached, treat it as a floor plan or design and reproduce it.
        """;

    /** image: data URL or null. */
    static void ask(ServerPlayer p, String text, String image) {
        String key = Config.API_KEY.get().trim();
        if (key.isEmpty()) { Builder.say(p, "ضع مفتاح Gemini في config/aiagent-common.toml"); return; }
        if (busy) { Builder.say(p, "ما زلت أفكر في الأمر السابق"); return; }
        busy = true;
        BlockPos origin = p.blockPosition();

        JsonArray messages = new JsonArray();
        messages.add(msg("system", new JsonPrimitive(SYSTEM.replace("MAXBLOCKS", "" + Config.MAX_BLOCKS.get()))));
        for (String[] m : MEMORY) {
            messages.add(msg("user", new JsonPrimitive(m[0])));
            messages.add(msg("assistant", new JsonPrimitive(m[1])));
        }
        String full = "Player at world " + origin.toShortString() + ", facing " + p.getDirection().getName()
            + ". Earlier coordinates were relative to the position given then.\nScan (y z x1..x2 block; unlisted = air):\n"
            + scan(p, origin) + "\nCommand: " + text;
        if (image == null) messages.add(msg("user", new JsonPrimitive(full)));
        else {
            JsonArray parts = new JsonArray();
            JsonObject t = new JsonObject(); t.addProperty("type", "text"); t.addProperty("text", full);
            JsonObject i = new JsonObject(); i.addProperty("type", "image_url");
            JsonObject u = new JsonObject(); u.addProperty("url", image); i.add("image_url", u);
            parts.add(t); parts.add(i);
            messages.add(msg("user", parts));
        }
        JsonObject body = new JsonObject();
        body.addProperty("model", Config.MODEL.get());
        body.add("messages", messages);
        JsonObject format = new JsonObject(); format.addProperty("type", "json_object");
        body.add("response_format", format);

               HttpRequest req = HttpRequest.newBuilder(URI.create("https://generativelanguage" + ".googleapis.com" + "/v1beta/openai/chat/completions"))

            .timeout(Duration.ofSeconds(120))
            .header("Authorization", "Bearer " + key).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        Builder.say(p, "أفكر...");

        HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString()).whenComplete((res, err) -> p.server.execute(() -> {
            busy = false;
            try {
                if (err != null) throw new RuntimeException(err.getMessage());
                JsonObject json = JsonParser.parseString(res.body()).getAsJsonObject();
                if (res.statusCode() != 200)
                    throw new RuntimeException(res.statusCode() + " " + json.getAsJsonObject("error").get("message").getAsString());
                String content = json.getAsJsonArray("choices").get(0).getAsJsonObject()
                    .getAsJsonObject("message").get("content").getAsString();
                MEMORY.add(new String[]{"At " + origin.toShortString() + ": " + text, content});
                while (MEMORY.size() > 5) MEMORY.removeFirst();
                Builder.planJson(p, origin, JsonParser.parseString(content).getAsJsonObject());
            } catch (Exception ex) {
                Builder.say(p, "خطأ: " + ex.getMessage());
            }
        }));
    }

    private static JsonObject msg(String role, JsonElement content) {
        JsonObject o = new JsonObject();
        o.addProperty("role", role);
        o.add("content", content);
        return o;
    }

    private static String scan(ServerPlayer p, BlockPos o) {
        var level = p.serverLevel();
        int r = Config.RADIUS.get();
        StringBuilder out = new StringBuilder();
        // nearest layers first, so truncation drops the least useful ones
        for (int y : new int[]{0, 1, -1, 2, 3, 4, 5}) {
            for (int z = -r; z <= r; z++) {
                String run = null;
                int start = 0;
                for (int x = -r; x <= r + 1; x++) {
                    String name = null;
                    if (x <= r) {
                        var s = level.getBlockState(o.offset(x, y, z));
                        if (!s.isAir()) name = BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath();
                    }
                    if (!Objects.equals(name, run)) {
                        if (run != null) out.append(y).append(' ').append(z).append(' ')
                            .append(start).append("..").append(x - 1).append(' ').append(run).append('\n');
                        run = name;
                        start = x;
                    }
                }
                if (out.length() > 40000) return out.append("(truncated)\n").toString();
            }
        }
        return out.toString();
    }
}

