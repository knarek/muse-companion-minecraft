package com.koshnarek.musecompanion;

/**
 * Something the companion is doing. Exactly one action is current at a
 * time (see ActionManager); passive behavior such as item pickup is not
 * an action and keeps running every tick regardless.
 *
 * Plain Java on purpose (no Minecraft types here): everything the action
 * needs from the game arrives through the context type C, so the
 * bookkeeping around actions can be unit-tested without the game.
 *
 * Finite actions (goto, attack, mine...) end by returning DONE or FAILED
 * and always produce exactly one terminal event. Perpetual actions
 * (follow, stay, sit) are modes: they end only when replaced or
 * cancelled, and never produce a terminal event.
 */
public interface Action<C> {
    /** Name used in events and logs: "follow", "goto"... */
    String type();

    /** Value of "mode" in /status while this action is current. */
    String mode();

    /** True when the action ends by itself (goto), false for modes (follow). */
    boolean finite();

    /** Called once, when the action becomes current. */
    default void start(C ctx) {
    }

    /** Called every server tick while current. */
    ActionResult tick(C ctx);

    /**
     * Called when the action stops being current for any reason other than
     * having returned DONE (replaced, stopped, timed out, despawned, or
     * having returned FAILED). Clean up paths, look targets and so on.
     * Must not publish events: ActionManager does that.
     */
    default void cancel(C ctx) {
    }

    /** Extra "key=value" pairs appended to /status; empty for none. */
    default String describe() {
        return "";
    }
}
