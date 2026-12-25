package com.koshnarek.musecompanion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/** ActionManager is plain Java: actions here are fakes, no Minecraft involved. */
class ActionManagerTest {

    /** Shared timeline so tests can assert the ORDER of events versus start/cancel calls. */
    private final List<String> timeline = new ArrayList<>();
    private final List<String> events = new ArrayList<>();
    private final List<Throwable> errors = new ArrayList<>();

    private final ActionManager<Object> manager = newManager(5);

    private ActionManager<Object> newManager(int timeoutTicks) {
        ActionManager<Object> m = new ActionManager<>((type, player, data) -> {
            String line = type + " " + player + " " + data.build();
            events.add(line);
            timeline.add("event:" + line);
        }, () -> "Muse", timeoutTicks);
        m.onError((what, e) -> errors.add(e));
        return m;
    }

    private static final Object CTX = new Object();

    /** Fake action; behavior of tick() comes from a function of the tick number. */
    private final class Fake implements Action<Object> {
        final String type;
        final boolean finite;
        final Function<Integer, ActionResult> script;
        int ticks;
        int starts;
        int cancels;
        boolean throwOnStart;

        Fake(String type, boolean finite, Function<Integer, ActionResult> script) {
            this.type = type;
            this.finite = finite;
            this.script = script;
        }

        @Override public String type() { return type; }
        @Override public String mode() { return type + "-mode"; }
        @Override public boolean finite() { return finite; }
        @Override public String describe() { return "target=1,2,3"; }

        @Override public void start(Object ctx) {
            starts++;
            timeline.add("start:" + type);
            if (throwOnStart) {
                throw new IllegalStateException("boom on start");
            }
        }

        @Override public ActionResult tick(Object ctx) {
            ticks++;
            return script.apply(ticks);
        }

        @Override public void cancel(Object ctx) {
            cancels++;
            timeline.add("cancel:" + type);
        }
    }

    private Fake forever(String type, boolean finite) {
        return new Fake(type, finite, n -> ActionResult.running());
    }

    private Fake doneAfter(String type, int ticks) {
        return new Fake(type, true, n -> n >= ticks ? ActionResult.done() : ActionResult.running());
    }

    @Test
    void idleManagerDoesNothing() {
        manager.tick(CTX);
        assertEquals("idle", manager.mode());
        assertEquals(0L, manager.currentId());
        assertFalse(manager.stop(CTX));
        assertFalse(manager.despawn(CTX));
        assertTrue(events.isEmpty());
    }

    @Test
    void finiteActionsGetIncreasingIdsAndPerpetualOnesGetZero() {
        assertEquals(0L, manager.start(forever("follow", false), CTX));
        assertEquals(1L, manager.start(forever("goto", true), CTX));
        assertEquals(1L, manager.currentId());
        assertEquals(0L, manager.start(forever("follow", false), CTX));
        assertEquals(2L, manager.start(forever("goto", true), CTX));
    }

    @Test
    void modeAndDescribeComeFromTheCurrentAction() {
        manager.start(forever("goto", true), CTX);
        assertEquals("goto-mode", manager.mode());
        assertEquals("target=1,2,3", manager.describe());
    }

    @Test
    void doneEmitsExactlyOneActionDoneWithTheStartedId() {
        long id = manager.start(doneAfter("goto", 2), CTX);
        manager.tick(CTX);
        assertTrue(events.isEmpty());
        manager.tick(CTX);
        manager.tick(CTX); // idle again: nothing more
        assertEquals(List.of("action_done Muse {\"action\":\"goto\",\"id\":" + id + "}"), events);
        assertEquals("idle", manager.mode());
    }

    @Test
    void doneCarriesExtraDataAfterActionAndId() {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("x", 10);
        extra.put("y", 64);
        extra.put("z", -3);
        manager.start(new Fake("goto", true, n -> ActionResult.done(extra)), CTX);
        manager.tick(CTX);
        assertEquals(List.of("action_done Muse {\"action\":\"goto\",\"id\":1,\"x\":10,\"y\":64,\"z\":-3}"),
                events);
    }

    @Test
    void doneDoesNotCallCancel() {
        Fake a = doneAfter("goto", 1);
        manager.start(a, CTX);
        manager.tick(CTX);
        assertEquals(0, a.cancels);
    }

    @Test
    void failedFromTheActionEmitsItsReasonAndCancels() {
        Fake a = new Fake("goto", true, n -> ActionResult.failed("unreachable"));
        manager.start(a, CTX);
        manager.tick(CTX);
        assertEquals(List.of("action_failed Muse {\"action\":\"goto\",\"id\":1,\"reason\":\"unreachable\"}"),
                events);
        assertEquals(1, a.cancels);
        assertEquals("idle", manager.mode());
    }

    @Test
    void startingAnActionCancelsThePreviousOneExactlyOnce() {
        Fake a = forever("follow", false);
        manager.start(a, CTX);
        manager.start(forever("follow", false), CTX);
        assertEquals(1, a.cancels);
    }

    @Test
    void supersededFiniteActionFailsBeforeTheNewOneStarts() {
        manager.start(forever("goto", true), CTX);            // id 1
        manager.start(doneAfter("attack", 1), CTX);           // id 2
        manager.tick(CTX);
        assertEquals(List.of(
                "start:goto",
                "event:action_failed Muse {\"action\":\"goto\",\"id\":1,\"reason\":\"superseded\"}",
                "cancel:goto",
                "start:attack",
                "event:action_done Muse {\"action\":\"attack\",\"id\":2}"), timeline);
    }

    @Test
    void replacingAPerpetualActionEmitsNothing() {
        Fake follow = forever("follow", false);
        manager.start(follow, CTX);
        manager.start(forever("goto", true), CTX);
        assertEquals(1, follow.cancels);
        assertTrue(events.isEmpty());
    }

    @Test
    void everyAcceptedFiniteActionEndsWithExactlyOneEventSharingItsId() {
        long a = manager.start(forever("goto", true), CTX);                  // superseded
        long b = manager.start(new Fake("attack", true,
                n -> ActionResult.failed("target_lost")), CTX);              // fails in tick
        manager.tick(CTX);
        long c = manager.start(forever("mine", true), CTX);                  // stopped
        manager.stop(CTX);
        long d = manager.start(forever("place", true), CTX);                 // despawned
        manager.despawn(CTX);
        long e = manager.start(doneAfter("goto", 1), CTX);                   // done
        manager.tick(CTX);
        List<Long> terminalIds = new ArrayList<>();
        java.util.regex.Pattern idField = java.util.regex.Pattern.compile("\"id\":(\\d+)");
        for (String line : events) {
            java.util.regex.Matcher m = idField.matcher(line);
            assertTrue(m.find(), line);
            terminalIds.add(Long.parseLong(m.group(1)));
        }
        assertEquals(List.of(a, b, c, d, e), terminalIds);
    }

    @Test
    void timeoutFailsTheActionOnTheConfiguredTick() {
        ActionManager<Object> m = newManager(3);
        Fake a = forever("goto", true);
        m.start(a, CTX);
        m.tick(CTX);
        m.tick(CTX);
        assertTrue(events.isEmpty());
        m.tick(CTX);
        assertEquals(List.of("action_failed Muse {\"action\":\"goto\",\"id\":1,\"reason\":\"timeout\"}"), events);
        assertEquals(1, a.cancels);
        assertEquals("idle", m.mode());
    }

    @Test
    void perpetualActionsNeverTimeOut() {
        ActionManager<Object> m = newManager(2);
        m.start(forever("follow", false), CTX);
        for (int i = 0; i < 10; i++) {
            m.tick(CTX);
        }
        assertTrue(events.isEmpty());
        assertEquals("follow-mode", m.mode());
    }

    @Test
    void stopEmitsStoppedOnlyForFiniteActions() {
        Fake follow = forever("follow", false);
        manager.start(follow, CTX);
        assertTrue(manager.stop(CTX));
        assertTrue(events.isEmpty());
        assertEquals(1, follow.cancels);
        assertEquals("idle", manager.mode());

        manager.start(forever("goto", true), CTX);
        assertTrue(manager.stop(CTX));
        assertEquals(List.of("action_failed Muse {\"action\":\"goto\",\"id\":1,\"reason\":\"stopped\"}"), events);
    }

    @Test
    void despawnEmitsDespawnedOnlyForFiniteActionsAndAlwaysCancels() {
        Fake follow = forever("follow", false);
        manager.start(follow, CTX);
        assertTrue(manager.despawn(CTX));
        assertTrue(events.isEmpty());
        assertEquals(1, follow.cancels);

        Fake go = forever("goto", true);
        manager.start(go, CTX);
        assertTrue(manager.despawn(CTX));
        assertEquals(List.of("action_failed Muse {\"action\":\"goto\",\"id\":1,\"reason\":\"despawned\"}"), events);
        assertEquals(1, go.cancels);
    }

    @Test
    void perpetualActionThatReturnsDoneEndsSilently() {
        manager.start(new Fake("follow", false, n -> ActionResult.done()), CTX);
        manager.tick(CTX);
        assertTrue(events.isEmpty());
        assertEquals("idle", manager.mode());
    }

    @Test
    void anExceptionInTickEndsTheActionWithErrorAndKeepsTheManagerAlive() {
        Fake bad = new Fake("goto", true, n -> { throw new IllegalStateException("boom"); });
        manager.start(bad, CTX);
        manager.tick(CTX);
        assertEquals(List.of("action_failed Muse {\"action\":\"goto\",\"id\":1,\"reason\":\"error\"}"), events);
        assertEquals(1, errors.size());
        assertEquals(1, bad.cancels);
        assertEquals("idle", manager.mode());
        manager.start(doneAfter("goto", 1), CTX);
        manager.tick(CTX);
        assertEquals(2, events.size());
    }

    @Test
    void anExceptionInStartEndsTheNewActionWithError() {
        Fake bad = forever("goto", true);
        bad.throwOnStart = true;
        long id = manager.start(bad, CTX);
        assertEquals(1L, id);
        assertEquals(List.of("action_failed Muse {\"action\":\"goto\",\"id\":1,\"reason\":\"error\"}"), events);
        assertEquals("idle", manager.mode());
        assertEquals(1, errors.size());
    }

    @Test
    void failureWithoutAReasonIsReportedAsUnknown() {
        manager.start(new Fake("goto", true, n -> ActionResult.failed(null)), CTX);
        manager.tick(CTX);
        assertEquals(List.of("action_failed Muse {\"action\":\"goto\",\"id\":1,\"reason\":\"unknown\"}"), events);
    }

    @Test
    void eventsUseTheCompanionNameAtPublishTime() {
        List<String> players = new ArrayList<>();
        String[] name = {"Muse"};
        ActionManager<Object> m = new ActionManager<>((t, p, d) -> players.add(p), () -> name[0], 5);
        m.start(forever("goto", true), CTX);
        name[0] = "Aria";
        m.stop(CTX);
        assertEquals(List.of("Aria"), players);
        assertNull(m.current());
    }
}
