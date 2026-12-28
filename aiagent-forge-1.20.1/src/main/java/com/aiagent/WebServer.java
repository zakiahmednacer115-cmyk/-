package com.aiagent;

import com.google.gson.*;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.MinecraftServer;

import java.io.*;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Local page on 127.0.0.1 only. Every API call needs the secret token. */
public class WebServer {
    private static HttpServer http;
    private static final String TOKEN = UUID.randomUUID().toString();

    static String url() { return "http://localhost:" + Config.PORT.get() + "/#" + TOKEN; }

    static void start(MinecraftServer server) {
        try {
            http = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), Config.PORT.get()), 0);
            http.createContext("/", ex -> {
                try (InputStream in = WebServer.class.getResourceAsStream("/web/index.html")) {
                    send(ex, 200, "text/html; charset=utf-8", in.readAllBytes());
                }
            });
            http.createContext("/api/", ex -> api(server, ex));
            http.start();
        } catch (IOException e) {
            System.err.println("[aiagent] web page failed: " + e);
        }
    }

    static void stop() {
        if (http != null) http.stop(0);
        http = null;
    }

    private static void api(MinecraftServer server, HttpExchange ex) throws IOException {
        if (!TOKEN.equals(ex.getRequestHeaders().getFirst("X-Token"))) { reply(ex, 403, "bad token"); return; }
        String path = ex.getRequestURI().getPath();
        byte[] body = ex.getRequestBody().readNBytes(6_000_001);
        if (body.length > 6_000_000) { reply(ex, 413, "الملف أكبر من 6MB"); return; }
        if (path.equals("/api/status")) {
            server.submit(() -> {
                JsonObject o = new JsonObject();
                o.addProperty("status", Builder.status());
                JsonArray a = new JsonArray();
                Builder.log.forEach(a::add);
                o.add("log", a);
                return o.toString();
            }).thenAccept(json -> {
                try { send(ex, 200, "application/json", json.getBytes(StandardCharsets.UTF_8)); }
                catch (IOException ignored) {}
            });
            return;
        }
        server.execute(() -> {
            var player = server.getPlayerList().getPlayers().stream().filter(AIAgentMod::allowed).findFirst().orElse(null);
            if (player == null) return;
            try {
                if (path.equals("/api/command")) {
                    AIAgentMod.run(player, new String(body, StandardCharsets.UTF_8).trim());
                } else if (path.equals("/api/image")) {
                    String data = new String(body, StandardCharsets.UTF_8);
                    if (data.startsWith("data:image/"))
                        Brain.ask(player, "ابن هذا التصميم أمامي", data);
                } else if (path.equals("/api/nbt")) {
                    Builder.planNbt(player, NbtIo.readCompressed(new ByteArrayInputStream(body)));
                } else if (path.equals("/api/json")) {
                    Builder.planJson(player, player.blockPosition(),
                        JsonParser.parseString(new String(body, StandardCharsets.UTF_8)).getAsJsonObject());
                }
            } catch (Exception e) {
                Builder.say(player, "تعذرت قراءة الملف: " + e.getMessage());
            }
        });
        reply(ex, 200, "ok");
    }

    private static void reply(HttpExchange ex, int code, String text) throws IOException {
        send(ex, code, "text/plain; charset=utf-8", text.getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange ex, int code, String type, byte[] data) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.sendResponseHeaders(code, data.length);
        try (OutputStream out = ex.getResponseBody()) { out.write(data); }
    }
}
