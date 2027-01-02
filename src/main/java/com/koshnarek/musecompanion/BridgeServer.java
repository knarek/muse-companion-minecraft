package com.koshnarek.musecompanion;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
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
import java.util.concurrent.atomic.AtomicInteger;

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
 *   GET  /events?since=<id|now>&session=<s>  (SSE stream: chat, join,
 *                          leave, companion_spawn, companion_despawn;
 *                          resumes from the Last-Event-ID header or
 *                          ?since=; a session that is not the current
 *                          one replays from the start, see hello.resync)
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
    private final EventLog events;
    private final CompanionConfig config;
    private final Logger log;
    private final AtomicInteger streams = new AtomicInteger();
    private HttpServer http;

    private static final int MAX_STREAMS = 4;
    private static final int HEARTBEAT_SECONDS = 15;

    public BridgeServer(MinecraftServer server, CompanionManager companion,
                        ChatLog chatLog, EventLog events, CompanionConfig config, Logger log) {
        this.server = server;
        this.companion = companion;
        this.chatLog = chatLog;
        this.events = events;
        this.config = config;
        this.log = log;
    }

    public void start() {
        try {
            http = HttpServer.create(new InetSocketAddress("127.0.0.1", config.port), 0);
            http.createContext("/", this::handle);
            // A pool, not a single thread: an open /events stream holds its thread.
            http.setExecutor(Executors.newCachedThreadPool(r -> {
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
            // Short grace so /events streams can flush their last events.
            http.stop(1);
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
            if ("/events".equals(path)) {
                streamEvents(ex, q);
                return;
            }
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if ("/block".equals(path) || "/look".equals(path) || "/container".equals(path) || "/scan".equals(path)) {
                String json = onServer(() -> switch (path) {
                    case "/block" -> companion.blockJson(blockPos(q));
                    case "/look" -> companion.lookJson();
                    case "/scan" -> companion.scanJson(blockPos(q), scanRadius(q.get("radius")),
                            q.containsKey("x") || q.containsKey("y") || q.containsKey("z"));
                    default -> companion.containerJson(blockPos(q));
                });
                respond(ex, json.startsWith("error") ? 400 : 200, json,
                        json.startsWith("error") ? "text/plain; charset=utf-8" : "application/json; charset=utf-8");
                return;
            }
            if ("/nearby".equals(path)) {
                String json = onServer(() -> companion.nearbyJson(q.get("category")));
                respond(ex, 200, json, "application/json; charset=utf-8");
                return;
            }
            if ("/inventory".equals(path)) {
                String json = onServer(companion::inventoryJson);
                respond(ex, 200, json, "application/json; charset=utf-8");
                return;
            }
            if ("/status".equals(path) && "json".equals(q.get("format"))) {
                String json = onServer(() -> companion.statusJson(server));
                respond(ex, 200, json, "application/json; charset=utf-8");
                return;
            }
            String result = switch (path) {
                case "/mine", "/place", "/interact" -> onServer(() -> companion.blockAction(server,
                        path.substring(1), blockPos(q), q.getOrDefault("item", "")));
                case "/container/take", "/container/put" -> onServer(() -> companion.containerMove(server,
                        path.endsWith("/take"), blockPos(q),
                        q.getOrDefault(path.endsWith("/take") ? "slot" : "item", ""), transferCount(q.get("count"))));
                case "/status" -> onServer(() -> "ok: " + companion.status(server));
                case "/spawn" -> onServer(() -> companion.spawn(server, q.getOrDefault("player", "")));
                case "/goto" -> onServer(() -> companion.goTo(server, coordinate(q.get("x")),
                        coordinate(q.get("y")), coordinate(q.get("z"))));
                case "/stay" -> onServer(() -> companion.stay(server));
                case "/sit" -> onServer(() -> companion.sit(server));
                case "/stand" -> onServer(() -> companion.stand(server));
                case "/follow" -> onServer(() -> companion.follow(server, q.getOrDefault("player", "")));
                case "/stop" -> onServer(() -> companion.stop(server));
                case "/shoot" -> onServer(() -> companion.shoot(server, q.getOrDefault("target", "")));
                case "/use" -> onServer(() -> companion.use(server));
                case "/attack" -> onServer(() -> companion.attack(server, q.getOrDefault("target", "")));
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

    /**
     * Server-Sent Events: holds the connection open and writes one event
     * per game event, with a ": ping" comment every 15s to detect dead
     * clients. Starts with an "event: hello" carrying the boot's session
     * id, the latest id, whether the caller's session was stale (resync),
     * the players online now and the mod's version and feature list, so
     * a listener that connects
     * mid-session knows who is already there.
     */
    private void streamEvents(HttpExchange ex, Map<String, String> q) throws IOException {
        if (streams.incrementAndGet() > MAX_STREAMS) {
            streams.decrementAndGet();
            respond(ex, 429, "error: too many event streams");
            return;
        }
        EventLog.Subscription sub = null;
        try {
            String last = ex.getRequestHeaders().getFirst("Last-Event-ID");
            String rawSince = last != null ? last : q.getOrDefault("since", "0");
            long since = "now".equals(rawSince.strip()) ? events.latestId() : parseLong(rawSince);
            // The caller's cursor came from another boot: its ids mean nothing
            // here, so replay this boot's history from the start.
            String callerSession = q.getOrDefault("session", "").strip();
            boolean resync = !callerSession.isEmpty() && !callerSession.equals(events.session());
            if (resync && !"now".equals(rawSince.strip())) {
                since = 0;
            }
            // Subscribe first, then ask who is online: a join in between is
            // duplicated at worst, never lost.
            sub = events.subscribe(since);
            String online = onServer(() -> {
                StringBuilder sb = new StringBuilder("[");
                for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                    if (sb.length() > 1) {
                        sb.append(',');
                    }
                    sb.append(ChatLog.jsonString(p.getGameProfile().getName()));
                }
                return sb.append(']').toString();
            });
            ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
            ex.getResponseHeaders().set("Cache-Control", "no-cache");
            ex.sendResponseHeaders(200, 0); // chunked
            OutputStream out = ex.getResponseBody();
            write(out, "event: hello\ndata: {\"session\":"
                    + ChatLog.jsonString(events.session())
                    + ",\"latest\":" + events.latestId()
                    + ",\"resync\":" + resync
                    + ",\"online\":" + online
                    + ",\"version\":" + ChatLog.jsonString(companion.version())
                    + ",\"features\":" + JsonObj.array(companion.features()) + "}\n\n");
            while (!sub.dropped()) {
                EventLog.Event e = sub.poll(HEARTBEAT_SECONDS, TimeUnit.SECONDS);
                if (e == EventLog.END) {
                    break;
                }
                write(out, e == null ? ": ping\n\n"
                        : "id: " + e.id() + "\nevent: " + e.type()
                                + "\ndata: " + e.toJson() + "\n\n");
            }
        } catch (IOException ignored) {
            // client went away
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("[MuseCompanion] /events stream failed", e);
        } finally {
            if (sub != null) {
                events.unsubscribe(sub);
            }
            streams.decrementAndGet();
            ex.close();
        }
    }

    private static void write(OutputStream out, String s) throws IOException {
        out.write(s.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private static long parseLong(String raw) {
        try {
            return raw == null ? 0 : Long.parseLong(raw.strip());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static int transferCount(String raw) {
        if (raw == null) return 0;
        try {
            int count = Integer.parseInt(raw.strip());
            return count > 0 ? count : -1;
        } catch (NumberFormatException e) {
            return -1;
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

    private static int scanRadius(String raw) {
        if (raw == null) return 2;
        try { return Integer.parseInt(raw.strip()); }
        catch (NumberFormatException e) { return -1; }
    }

    private static net.minecraft.core.BlockPos blockPos(Map<String, String> q) {
        try {
            return new net.minecraft.core.BlockPos(Integer.parseInt(q.get("x")),
                    Integer.parseInt(q.get("y")), Integer.parseInt(q.get("z")));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static double coordinate(String raw) {
        try {
            return Double.parseDouble(raw);
        } catch (RuntimeException e) {
            return Double.NaN;
        }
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
