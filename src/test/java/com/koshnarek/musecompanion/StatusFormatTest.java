package com.koshnarek.musecompanion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import org.junit.jupiter.api.Test;

class StatusFormatTest {

    @Test
    void suffixHasDashesForMissingActionAndOwner() {
        assertEquals(" mode=idle action=- owner=- version=0.5.1",
                StatusFormat.suffix("idle", 0, null, "0.5.1", ""));
        assertEquals(" mode=idle action=- owner=- version=0.5.1",
                StatusFormat.suffix("idle", 0, "", "0.5.1", null));
    }

    @Test
    void suffixShowsActionIdOwnerAndDescribePairs() {
        assertEquals(" mode=going action=7 owner=Steve version=0.6.0 target=1,64,2",
                StatusFormat.suffix("going", 7, "Steve", "0.6.0", "target=1,64,2"));
    }

    @Test
    void jsonWhenDespawnedHasNoPositionFields() {
        String json = StatusFormat.json("despawned", 0, null, "0.5.1",
                List.of("events", "follow"), null, null, null);
        assertEquals("{\"spawned\":false,\"mode\":\"despawned\",\"action\":null,\"owner\":null,"
                + "\"version\":\"0.5.1\",\"features\":[\"events\",\"follow\"]}", json);
        assertFalse(json.contains("\"pos\""));
    }

    @Test
    void jsonWhenSpawnedIncludesDimPosAndFollow() {
        String json = StatusFormat.json("following", 0, "Steve", "0.5.1", List.of("events"),
                "minecraft:overworld", new double[] {1.0, 64.0, -2.55}, "Steve");
        assertEquals("{\"spawned\":true,\"mode\":\"following\",\"action\":null,\"owner\":\"Steve\","
                + "\"version\":\"0.5.1\",\"features\":[\"events\"],\"dim\":\"minecraft:overworld\","
                + "\"pos\":[1.0,64.0,-2.6],\"follow\":\"Steve\"}", json);
    }

    @Test
    void jsonShowsTheActionIdAsANumberAndNullFollow() {
        String json = StatusFormat.json("going", 7, "Steve", "0.6.0", List.of(),
                "minecraft:the_nether", new double[] {0, 0, 0}, null);
        assertEquals("{\"spawned\":true,\"mode\":\"going\",\"action\":7,\"owner\":\"Steve\","
                + "\"version\":\"0.6.0\",\"features\":[],\"dim\":\"minecraft:the_nether\","
                + "\"pos\":[0.0,0.0,0.0],\"follow\":null}", json);
    }
}
