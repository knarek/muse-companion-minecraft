package com.koshnarek.musecompanion;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * In-memory queue of the last real-player chat messages, captured via
 * ServerChatEvent. Capped at 100, monotonic ids. Read through the HTTP
 * bridge at GET /chat?since=<id>.
 *
 * Privacy: only reachable through the 127.0.0.1 bridge with its token,
 * like the rest of the control surface. Nothing is written to disk; the
 * queue is gone on server restart.
 */
public final class ChatLog {
    private static final int MAX = 100;

    public record Message(long id, long timestamp, String player, String text) {
    }

    private final Deque<Message> messages = new ArrayDeque<>();
    private long nextId = 1;

    public synchronized Message add(String player, String text) {
        Message msg = new Message(nextId++, System.currentTimeMillis(), player, text);
        messages.addLast(msg);
        while (messages.size() > MAX) {
            messages.removeFirst();
        }
        return msg;
    }

    /** Messages with id > since, in order. */
    public synchronized List<Message> since(long since) {
        List<Message> out = new ArrayList<>();
        for (Message m : messages) {
            if (m.id() > since) {
                out.add(m);
            }
        }
        return out;
    }

    public synchronized long latestId() {
        return nextId - 1;
    }

    public String toJson(long since) {
        List<Message> list = since(since);
        StringBuilder sb = new StringBuilder();
        sb.append("{\"latest\":").append(latestId()).append(",\"messages\":[");
        for (int i = 0; i < list.size(); i++) {
            Message m = list.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"id\":").append(m.id())
                    .append(",\"ts\":").append(m.timestamp())
                    .append(",\"player\":").append(jsonString(m.player()))
                    .append(",\"text\":").append(jsonString(m.text()))
                    .append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String jsonString(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }
}
