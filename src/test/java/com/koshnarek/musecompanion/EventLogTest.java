package com.koshnarek.musecompanion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** EventLog is plain Java: no Minecraft classes needed. */
class EventLogTest {

    private static EventLog.Event next(EventLog.Subscription s) throws InterruptedException {
        return s.poll(1, TimeUnit.SECONDS);
    }

    @Test
    void idsAreMonotonicAndStartAtOne() throws Exception {
        EventLog log = new EventLog();
        assertEquals(0L, log.latestId());
        log.publish("join", "Steve", null);
        log.publish("chat", "Steve", "hi");
        assertEquals(2L, log.latestId());
        EventLog.Subscription s = log.subscribe(0);
        assertEquals(1L, next(s).id());
        assertEquals(2L, next(s).id());
    }

    @Test
    void sessionIsEightHexCharsAndDiffersBetweenBoots() {
        EventLog a = new EventLog();
        EventLog b = new EventLog();
        assertTrue(a.session().matches("[0-9a-f]{8}"), a.session());
        assertNotEquals(a.session(), b.session());
    }

    @Test
    void jsonCarriesSessionAndEscapesText() throws Exception {
        EventLog log = new EventLog();
        log.publish("chat", "Steve", "oi \"Muse\"\n");
        EventLog.Event e = next(log.subscribe(0));
        assertEquals("{\"session\":\"" + log.session() + "\",\"id\":1,\"ts\":" + e.timestamp()
                + ",\"type\":\"chat\",\"player\":\"Steve\",\"text\":\"oi \\\"Muse\\\"\\n\"}",
                e.toJson());
    }

    @Test
    void textIsOmittedWhenNull() throws Exception {
        EventLog log = new EventLog();
        log.publish("join", "Steve", null);
        assertFalse(next(log.subscribe(0)).toJson().contains("\"text\""));
    }

    @Test
    void eventsWithoutDataSerializeExactlyAsBefore() throws Exception {
        EventLog log = new EventLog();
        log.publish("join", "Steve", null);
        log.publish("join", "Alex", null, null);
        EventLog.Subscription s = log.subscribe(0);
        for (int i = 0; i < 2; i++) {
            String json = next(s).toJson();
            assertFalse(json.contains("\"data\""), json);
            assertTrue(json.endsWith("\"player\":\"" + (i == 0 ? "Steve" : "Alex") + "\"}"), json);
        }
    }

    @Test
    void dataIsEmbeddedAsAJsonObjectAfterText() throws Exception {
        EventLog log = new EventLog();
        log.publish("action_done", "Muse", null,
                new JsonObj().put("action", "goto").put("id", 7).put("x", 1.5));
        EventLog.Event e = next(log.subscribe(0));
        assertEquals("{\"session\":\"" + log.session() + "\",\"id\":1,\"ts\":" + e.timestamp()
                + ",\"type\":\"action_done\",\"player\":\"Muse\""
                + ",\"data\":{\"action\":\"goto\",\"id\":7,\"x\":1.5}}", e.toJson());
    }

    @Test
    void pollTimesOutWhenIdle() throws Exception {
        EventLog log = new EventLog();
        assertNull(log.subscribe(0).poll(50, TimeUnit.MILLISECONDS));
    }

    @Test
    void liveEventsReachSubscribersAndResumeSkipsSeenOnes() throws Exception {
        EventLog log = new EventLog();
        log.publish("join", "Steve", null);
        log.publish("chat", "Steve", "x");
        EventLog.Subscription live = log.subscribe(log.latestId());
        log.publish("leave", "Steve", null);
        assertEquals("leave", next(live).type());
        assertEquals(3L, next(log.subscribe(2)).id());
    }

    @Test
    void slowSubscriberIsDroppedNotBlocking() {
        EventLog log = new EventLog();
        EventLog.Subscription slow = log.subscribe(0);
        for (int i = 0; i < 300; i++) {
            log.publish("chat", "x", "m" + i);
        }
        assertTrue(slow.dropped());
    }

    @Test
    void closeDrainsThenEndsAndIgnoresLaterEvents() throws Exception {
        EventLog log = new EventLog();
        EventLog.Subscription s = log.subscribe(0);
        log.publish("companion_spawn", "Muse", null);
        log.close();
        log.publish("chat", "late", "ignored");
        assertEquals("companion_spawn", next(s).type());
        assertSame(EventLog.END, next(s));
        assertEquals(1L, log.latestId());
        // History survives the close and a late subscriber still gets END after it.
        EventLog.Subscription late = log.subscribe(0);
        assertEquals(1L, next(late).id());
        assertSame(EventLog.END, next(late));
    }

    @Test
    void historyIsCappedAtTwoHundred() throws Exception {
        EventLog log = new EventLog();
        for (int i = 0; i < 250; i++) {
            log.publish("chat", "x", "m" + i);
        }
        EventLog.Subscription s = log.subscribe(0);
        int n = 0;
        EventLog.Event first = null;
        EventLog.Event e;
        while ((e = s.poll(20, TimeUnit.MILLISECONDS)) != null) {
            if (first == null) {
                first = e;
            }
            n++;
        }
        assertEquals(200, n);
        assertEquals(51L, first.id());
    }
    @Test
    void perceptionIsLiveOnly() throws Exception {
        EventLog log = new EventLog();
        var live = log.subscribe(0);
        log.publish("chat", "Player", "hello");
        log.publish("entity_near", "Muse", null, new JsonObj().put("uuid", "a"));
        log.publish("entity_gone", "Muse", null);
        assertEquals("chat", next(live).type());
        assertEquals("entity_near", next(live).type());
        assertEquals("entity_gone", next(live).type());
        var replay = log.subscribe(0);
        assertEquals("chat", next(replay).type());
        assertNull(replay.poll(20, TimeUnit.MILLISECONDS));
        assertEquals(3, log.latestId());
    }
}
