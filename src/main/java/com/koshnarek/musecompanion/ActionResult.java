package com.koshnarek.musecompanion;

import java.util.Map;

/** What an Action.tick() reports. Plain Java. */
public final class ActionResult {
    public enum Kind { RUNNING, DONE, FAILED }

    private static final ActionResult RUNNING = new ActionResult(Kind.RUNNING, null, Map.of());

    private final Kind kind;
    private final String reason;
    private final Map<String, Object> extra;

    private ActionResult(Kind kind, String reason, Map<String, Object> extra) {
        this.kind = kind;
        this.reason = reason;
        this.extra = extra;
    }

    public static ActionResult running() {
        return RUNNING;
    }

    public static ActionResult done() {
        return new ActionResult(Kind.DONE, null, Map.of());
    }

    /**
     * Done with extra fields for the action_done event's data object
     * (values: String, Number or Boolean; iteration order is kept if the
     * map keeps it, e.g. LinkedHashMap).
     */
    public static ActionResult done(Map<String, Object> extra) {
        return new ActionResult(Kind.DONE, null, extra);
    }

    public static ActionResult failed(String reason) {
        return new ActionResult(Kind.FAILED, reason, Map.of());
    }

    public Kind kind() {
        return kind;
    }

    public String reason() {
        return reason;
    }

    public Map<String, Object> extra() {
        return extra;
    }
}
