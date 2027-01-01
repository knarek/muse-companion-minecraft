package com.koshnarek.musecompanion;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Ring buffer plus live fan-out of game events, served as a Server-Sent
 * Events stream at GET /events.
 *
 * Event types: chat, join, leave, companion_spawn, companion_despawn.
 * All share one monotonic id sequence (separate from ChatLog's ids).
 *
 * Every boot gets a random session id. Ids restart at 1 on each boot, so an
 * id alone is ambiguous across restarts; the pair (session, id) is not. A
 * client that remembers the pair can tell "the server restarted" from "no
 * news" exactly, even when the new run has already passed the old id.
 *
 * Publishing never blocks: it is called from the server main thread. Each
 * subscriber has a bounded queue; one that falls behind is dropped and the
 * stream closes (the client reconnects with Last-Event-ID and replays from
 * the history). Nothing is written to disk.
 */
public final class EventLog {
    private static final int HISTORY = 200;
    private static final int QUEUE = 256;

    /** Sentinel delivered to subscribers when the log is closed (server stopping). */
    public static final Event END = new Event("", 0, 0, "end", "", null, null);

    /**
     * {@code data} is an already-built JSON object (see JsonObj) or null.
     * It appears in the event JSON only when present, so events without
     * it serialize exactly as before.
     */
    public record Event(String session, long id, long timestamp, String type,
                        String player, String text, String data) {
        public String toJson() {
            StringBuilder sb = new StringBuilder();
            sb.append("{\"session\":").append(ChatLog.jsonString(session))
                    .append(",\"id\":").append(id)
                    .append(",\"ts\":").append(timestamp)
                    .append(",\"type\":").append(ChatLog.jsonString(type))
                    .append(",\"player\":").append(ChatLog.jsonString(player));
            if (text != null) {
                sb.append(",\"text\":").append(ChatLog.jsonString(text));
            }
            if (data != null) {
                sb.append(",\"data\":").append(data);
            }
            return sb.append('}').toString();
        }
    }

    public static final class Subscription {
        private final BlockingQueue<Event> queue = new LinkedBlockingQueue<>(QUEUE);
        private volatile boolean dropped;

        /** Next event, {@link #END} when the log closed, or null on timeout. */
        public Event poll(long timeout, TimeUnit unit) throws InterruptedException {
            return queue.poll(timeout, unit);
        }

        /** True when this subscriber fell behind and was cut off. */
        public boolean dropped() {
            return dropped;
        }
    }

    private final String session = UUID.randomUUID().toString().substring(0, 8);
    private final Deque<Event> history = new ArrayDeque<>();
    private final Set<Subscription> subscribers = ConcurrentHashMap.newKeySet();
    private long nextId = 1;
    private boolean closed;

    /** Records and broadcasts an event. Never blocks. */
    public void publish(String type, String player, String text) {
        publish(type, player, text, null);
    }

    /** Same, with a structured data object (null for none). Never blocks. */
    public synchronized void publish(String type, String player, String text, JsonObj data) {
        if (closed) {
            return;
        }
        Event e = new Event(session, nextId++, System.currentTimeMillis(), type, player, text,
                data == null ? null : data.build());
        if (!type.equals("entity_near") && !type.equals("entity_gone")) {
            history.addLast(e);
            while (history.size() > HISTORY) {
                history.removeFirst();
            }
        }
        for (Subscription s : subscribers) {
            if (!s.queue.offer(e)) {
                s.dropped = true;
                subscribers.remove(s);
            }
        }
    }

    /**
     * Registers a subscriber pre-filled with the history after {@code since}.
     * Backlog and registration happen under one lock: no gaps, no duplicates.
     */
    public synchronized Subscription subscribe(long since) {
        Subscription s = new Subscription();
        for (Event e : history) {
            if (e.id() > since) {
                s.queue.offer(e);
            }
        }
        if (closed) {
            s.queue.offer(END);
        } else {
            subscribers.add(s);
        }
        return s;
    }

    public void unsubscribe(Subscription s) {
        subscribers.remove(s);
    }

    /** Random per boot; see the class comment. */
    public String session() {
        return session;
    }

    public synchronized long latestId() {
        return nextId - 1;
    }

    /**
     * Stops accepting events and tells every open stream to finish after
     * draining what it already has. Called when the server is stopping.
     */
    public synchronized void close() {
        closed = true;
        for (Subscription s : subscribers) {
            if (!s.queue.offer(END)) {
                s.dropped = true;
            }
        }
        subscribers.clear();
    }
}
