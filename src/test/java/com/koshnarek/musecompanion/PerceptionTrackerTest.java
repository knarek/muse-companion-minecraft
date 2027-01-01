package com.koshnarek.musecompanion;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PerceptionTrackerTest {
    private final PerceptionTracker tracker = new PerceptionTracker(16, 2, Set.of("hostile"));
    private static PerceptionTracker.Seen seen(int id, String kind, double distance) {
        return new PerceptionTracker.Seen(new UUID(0, id), kind, distance);
    }
    private List<PerceptionTracker.Edge> scan(PerceptionTracker.Seen... values) {
        return tracker.update(List.of(values), id -> "removed");
    }
    @Test void entryHysteresisAndExit() {
        assertTrue(scan(seen(1,"hostile",17)).isEmpty());
        assertTrue(scan(seen(1,"hostile",16)).getFirst().near());
        assertTrue(scan(seen(1,"hostile",20)).isEmpty());
        var exit = scan(seen(1,"hostile",20.1)).getFirst();
        assertFalse(exit.near());
        assertEquals("out_of_range", exit.reason());
        assertTrue(scan(seen(1,"hostile",16)).getFirst().near());
    }
    @Test void filterAndFates() {
        assertTrue(scan(seen(1,"neutral",2)).isEmpty());
        scan(seen(1,"hostile",2));
        assertEquals("died", tracker.update(List.of(), id -> "died").getFirst().reason());
        scan(seen(1,"hostile",2));
        assertEquals("removed", scan().getFirst().reason());
        scan(seen(1,"hostile",2));
        assertEquals("out_of_range", tracker.update(List.of(), id -> "out_of_range").getFirst().reason());
    }
    @Test void evictionMarginAndReentry() {
        assertEquals(2, scan(seen(1,"hostile",5),seen(2,"hostile",10)).size());
        assertTrue(scan(seen(1,"hostile",5),seen(2,"hostile",10),seen(3,"hostile",8.1)).isEmpty());
        var edges = scan(seen(1,"hostile",5),seen(2,"hostile",10),seen(3,"hostile",8));
        assertEquals("evicted", edges.getFirst().reason());
        assertEquals(new UUID(0,3), edges.getLast().seen().id());
        edges = scan(seen(1,"hostile",5),seen(2,"hostile",6),seen(3,"hostile",8));
        assertEquals("evicted", edges.getFirst().reason());
        assertEquals(new UUID(0,2), edges.getLast().seen().id());
    }
    @Test void categoryChangeEmitsBothEdges() {
        var t = new PerceptionTracker(16, 2, Set.of("hostile","neutral"));
        t.update(List.of(seen(1,"hostile",1)), id -> "removed");
        var edges = t.update(List.of(seen(1,"neutral",1)), id -> "removed");
        assertEquals(2, edges.size());
        assertFalse(edges.getFirst().near());
        assertTrue(edges.getLast().near());
    }
}
