package com.koshnarek.musecompanion;

import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * Holds the one current Action and enforces the event contract agents
 * rely on:
 *
 * - Every finite action that is accepted gets an id and ends with exactly
 *   one terminal event, action_done or action_failed, carrying that id:
 *   done, failed (the action's own reason), timeout, stopped (/stop),
 *   superseded (another command was accepted), despawned, or error.
 * - Starting an action while a finite one is running publishes
 *   action_failed reason=superseded for the old one BEFORE the new one
 *   starts, so the stream order is failed(old) then anything from the new.
 * - Perpetual actions (follow, stay, sit) never produce terminal events;
 *   replacing one is just a change of mode.
 * - Callers validate a command BEFORE calling start(): a rejected command
 *   must leave the current action alone. Once start() is called the
 *   previous action is gone.
 *
 * Plain Java; not thread-safe (CompanionManager calls it under its lock).
 */
public final class ActionManager<C> {

    /** Where terminal events go: the EventLog in the game, a list in tests. */
    @FunctionalInterface
    public interface Sink {
        void publish(String type, String player, JsonObj data);
    }

    private final Sink sink;
    private final Supplier<String> companionName;
    private final int timeoutTicks;
    private BiConsumer<String, Throwable> errorHandler = (what, error) -> { };

    private Action<C> current;
    private long currentId; // 0 when idle or when the current action is perpetual
    private int ticksLeft;
    private long lastId;

    public ActionManager(Sink sink, Supplier<String> companionName, int timeoutTicks) {
        this.sink = sink;
        this.companionName = companionName;
        this.timeoutTicks = timeoutTicks;
    }

    /** Called with a description when an action throws; the action is ended with reason "error". */
    public void onError(BiConsumer<String, Throwable> handler) {
        this.errorHandler = handler;
    }

    public Action<C> current() {
        return current;
    }

    /** Id of the current finite action; 0 when idle or perpetual. */
    public long currentId() {
        return currentId;
    }

    public String mode() {
        return current == null ? "idle" : current.mode();
    }

    /** Extra "key=value" pairs from the current action, or "". */
    public String describe() {
        return current == null ? "" : current.describe();
    }

    /**
     * Makes {@code next} the current action, ending the previous one as
     * described in the class comment. Returns the new action's id, or 0
     * if it is perpetual.
     */
    public long start(Action<C> next, C ctx) {
        Action<C> previous = current;
        if (previous != null) {
            if (previous.finite()) {
                publishFailed(previous, currentId, "superseded");
            }
            cancelQuietly(previous, ctx);
        }
        long id = next.finite() ? ++lastId : 0;
        current = next;
        currentId = id;
        ticksLeft = timeoutTicks;
        try {
            next.start(ctx);
        } catch (RuntimeException e) {
            errorHandler.accept("start of " + next.type(), e);
            end(next, id, ActionResult.failed("error"), ctx);
        }
        return id;
    }

    /** Runs the current action for one server tick. */
    public void tick(C ctx) {
        Action<C> action = current;
        if (action == null) {
            return;
        }
        long id = currentId;
        ActionResult result;
        try {
            result = action.tick(ctx);
        } catch (RuntimeException e) {
            errorHandler.accept("tick of " + action.type(), e);
            result = ActionResult.failed("error");
        }
        if (current != action) {
            return; // the action itself changed what is current; nothing left to do for it
        }
        switch (result.kind()) {
            case RUNNING -> {
                if (action.finite() && --ticksLeft <= 0) {
                    end(action, id, ActionResult.failed("timeout"), ctx);
                }
            }
            case DONE -> {
                current = null;
                currentId = 0;
                if (action.finite()) {
                    publishDone(action, id, result);
                }
            }
            case FAILED -> end(action, id, result, ctx);
        }
    }

    /** /stop: cancels the current action. Returns false if there was none. */
    public boolean stop(C ctx) {
        return endCurrent("stopped", ctx);
    }

    /** The companion is going away (despawn, server stopping). */
    public boolean despawn(C ctx) {
        return endCurrent("despawned", ctx);
    }

    private boolean endCurrent(String reason, C ctx) {
        Action<C> action = current;
        if (action == null) {
            return false;
        }
        end(action, currentId, ActionResult.failed(reason), ctx);
        return true;
    }

    /** Ends the action with a failure: terminal event if finite, then cancel(). */
    private void end(Action<C> action, long id, ActionResult failure, C ctx) {
        current = null;
        currentId = 0;
        if (action.finite()) {
            publishFailed(action, id, failure.reason() == null ? "unknown" : failure.reason());
        }
        cancelQuietly(action, ctx);
    }

    private void cancelQuietly(Action<C> action, C ctx) {
        try {
            action.cancel(ctx);
        } catch (RuntimeException e) {
            errorHandler.accept("cancel of " + action.type(), e);
        }
    }

    private void publishDone(Action<C> action, long id, ActionResult result) {
        sink.publish("action_done", companionName.get(),
                new JsonObj().put("action", action.type()).put("id", id).putAll(result.extra()));
    }

    private void publishFailed(Action<C> action, long id, String reason) {
        sink.publish("action_failed", companionName.get(),
                new JsonObj().put("action", action.type()).put("id", id).put("reason", reason));
    }
}
