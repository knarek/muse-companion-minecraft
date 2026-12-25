package com.koshnarek.musecompanion;

import java.util.Map;

/**
 * Tiny builder for flat-ish JSON objects, so event data is never built by
 * string concatenation. Plain Java.
 *
 *   new JsonObj().put("action", "goto").put("id", 7).build()
 *     -> {"action":"goto","id":7}
 */
public final class JsonObj {
    private final StringBuilder sb = new StringBuilder("{");
    private boolean first = true;

    private JsonObj key(String key) {
        if (!first) {
            sb.append(',');
        }
        first = false;
        sb.append(ChatLog.jsonString(key)).append(':');
        return this;
    }

    public JsonObj put(String key, String value) {
        key(key);
        sb.append(value == null ? "null" : ChatLog.jsonString(value));
        return this;
    }

    public JsonObj put(String key, long value) {
        key(key);
        sb.append(value);
        return this;
    }

    /** NaN and infinities are not valid JSON numbers and become null. */
    public JsonObj put(String key, double value) {
        key(key);
        sb.append(Double.isFinite(value) ? Double.toString(value) : "null");
        return this;
    }

    public JsonObj put(String key, boolean value) {
        key(key);
        sb.append(value);
        return this;
    }

    /** Inserts already-built JSON (a nested JsonObj.build() or array()). */
    public JsonObj putRaw(String key, String json) {
        key(key);
        sb.append(json);
        return this;
    }

    /** Values may be String, Boolean, any Number or null. */
    public JsonObj putAll(Map<String, Object> values) {
        for (Map.Entry<String, Object> e : values.entrySet()) {
            Object v = e.getValue();
            if (v == null) {
                put(e.getKey(), (String) null);
            } else if (v instanceof Boolean b) {
                put(e.getKey(), b.booleanValue());
            } else if (v instanceof Byte || v instanceof Short
                    || v instanceof Integer || v instanceof Long) {
                put(e.getKey(), ((Number) v).longValue());
            } else if (v instanceof Number n) {
                put(e.getKey(), n.doubleValue());
            } else {
                put(e.getKey(), v.toString());
            }
        }
        return this;
    }

    /** JSON array of strings: ["a","b"]. */
    public static String array(Iterable<String> items) {
        StringBuilder out = new StringBuilder("[");
        boolean firstItem = true;
        for (String item : items) {
            if (!firstItem) {
                out.append(',');
            }
            firstItem = false;
            out.append(item == null ? "null" : ChatLog.jsonString(item));
        }
        return out.append(']').toString();
    }

    public String build() {
        return sb.toString() + "}";
    }

    @Override
    public String toString() {
        return build();
    }
}
