package com.koshnarek.musecompanion;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * HTTP control bridge, ONLY on 127.0.0.1, token required.
 *
 * Config: config/musecompanion.properties (created on first run with a
 * random token; default port 25580).
 *
 * Endpoints (header X-Muse-Token: <token>):
 *   GET  /status
 *   POST /spawn?player=Name
 *   POST /follow?player=Name
 *   POST /stop
 *   POST /say            (body = text)
 *   POST /despawn
 *   GET  /chat?since=<id>  (JSON: player chat messages after the id)
 *   GET  /inventory        (JSON: items, armor, hands)
 *   POST /equip?item=<slot index or item id>
 *   POST /unequip?part=helmet|chest|legs|feet|mainhand|offhand
 *   POST /drop?item=<slot index, item id or part>&count=<n>
 *
 * Every world action runs on the server main thread (server.execute),
 * never on the HTTP thread.
 */
public final class BridgeServer {
    private final MinecraftServer server;
    private final CompanionManager companion;
    private final ChatLog chatLog;
    private final CompanionConfig config;
    private final Logger log;
    private HttpServer http;

    public BridgeServer(MinecraftServer server, CompanionManager companion,
                        ChatLog chatLog, CompanionConfig config, Logger log) {
        this.server = server;
        this.companion = companion;
        this.chatLog = chatLog;
        this.config = config;
        this.log = log;
    }

    public void start() {
        try {
            http = HttpServer.create(new InetSocketAddress("127.0.0.1", config.port), 0);
            http.createContext("/", this::handle);
            http.setExecutor(Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "muse-bridge");
                t.setDaemon(true);
                return t;
            }));
            http.start();
            log.info("[MuseCompanion] HTTP bridge at http://127.0.0.1:{}/ "
                    + "(token in config/musecompanion.properties)", config.port);
        } catch (IOException e) {
            log.error("[MuseCompanion] Failed to open the HTTP bridge", e);
        }
    }

    public void stop() {
        if (http != null) {
            http.stop(0);
            http = null;
        }
    }

    private void handle(HttpExchange ex) throws IOException {
        try {
            String provided = ex.getRequestHeaders().getFirst("X-Muse-Token");
            if (provided == null || !constantTimeEquals(provided.strip(), config.token)) {
                respond(ex, 401, "error: invalid token");
                return;
            }
            String path = ex.getRequestURI().getPath();
            Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());
            if ("/chat".equals(path)) {
                long since = 0;
                try {
                    since = Long.parseLong(q.getOrDefault("since", "0").strip());
                } catch (NumberFormatException ignored) {
                    since = 0;
                }
                respond(ex, 200, chatLog.toJson(since), "application/json; charset=utf-8");
                return;
            }
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if ("/inventory".equals(path)) {
                String json = onServer(companion::inventoryJson);
                respond(ex, 200, json, "application/json; charset=utf-8");
                return;
            }
            String result = switch (path) {
                case "/status" -> onServer(() -> "ok: " + companion.status(server));
                case "/spawn" -> onServer(() -> companion.spawn(server, q.getOrDefault("player", "")));
                case "/follow" -> onServer(() -> companion.follow(server, q.getOrDefault("player", "")));
                case "/stop" -> onServer(companion::stopFollow);
                case "/say" -> onServer(() -> companion.say(server, body));
                case "/despawn" -> onServer(() -> companion.despawn(server));
                case "/equip" -> onServer(() -> companion.equip(server,
                        q.getOrDefault("item", q.getOrDefault("slot", ""))));
                case "/unequip" -> onServer(() -> companion.unequip(server,
                        q.getOrDefault("part", "")));
                case "/drop" -> onServer(() -> companion.drop(server,
                        q.getOrDefault("item", q.getOrDefault("slot", "")),
                        parseCount(q.get("count"))));
                default -> null;
            };
            if (result == null) {
                respond(ex, 404, "error: unknown route " + path);
            } else {
                respond(ex, result.startsWith("error") ? 400 : 200, result);
            }
        } catch (Exception e) {
            log.error("[MuseCompanion] HTTP bridge error", e);
            respond(ex, 500, "error: " + e.getMessage());
        }
    }

    private static int parseCount(String raw) {
        try {
            return raw == null ? 0 : Integer.parseInt(raw.strip());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private interface ServerAction {
        String run();
    }

    private String onServer(ServerAction action) throws Exception {
        CompletableFuture<String> future = new CompletableFuture<>();
        server.execute(() -> {
            try {
                future.complete(action.run());
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        });
        return future.get(10, TimeUnit.SECONDS);
    }

    private static Map<String, String> parseQuery(String raw) {
        Map<String, String> map = new HashMap<>();
        if (raw == null || raw.isEmpty()) {
            return map;
        }
        for (String pair : raw.split("&")) {
            int i = pair.indexOf('=');
            if (i > 0) {
                map.put(URLDecoder.decode(pair.substring(0, i), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(i + 1), StandardCharsets.UTF_8));
            }
        }
        return map;
    }

    private static boolean constantTimeEquals(String a, String b) {
        return java.security.MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static void respond(HttpExchange ex, int code, String text) throws IOException {
        respond(ex, code, text, "text/plain; charset=utf-8");
    }

    private static void respond(HttpExchange ex, int code, String text, String contentType)
            throws IOException {
        byte[] bytes = (text + "\n").getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.sendResponseHeaders(code, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }
}
