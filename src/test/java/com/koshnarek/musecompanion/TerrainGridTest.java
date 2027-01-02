package com.koshnarek.musecompanion;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TerrainGridTest {
    @Test void layersAndRowsFollowWorldAxes() {
        var center = new TerrainGrid.Cell(0, 0, 0);
        String json = TerrainGrid.render(center, center, 1, p -> {
            if (p.y() == 1 && p.z() == -1 && p.x() == -1) return "minecraft:stone";
            if (p.y() == -1 && p.z() == 1 && p.x() == 1) return "minecraft:water";
            if (p.y() == 0 && p.z() == -1 && p.x() == 0) return null;
            return "minecraft:air";
        });
        assertTrue(json.contains("\"#\":\"minecraft:stone\""));
        assertTrue(json.contains("\"A\":\"minecraft:water\""));
        assertTrue(json.contains("{\"y\":1,\"rows\":[\"#..\",\"...\",\"...\"]}"));
        assertTrue(json.contains("{\"y\":0,\"rows\":[\".? .\",\".@.\",\"...\"]}".replace(" ", "")));
        assertTrue(json.contains("{\"y\":-1,\"rows\":[\"...\",\"...\",\"..A\"]}"));
    }

    @Test void radiusAndDistanceAreBounded() {
        var origin = new TerrainGrid.Cell(0, 0, 0);
        assertTrue(TerrainGrid.validRadius(0, 4));
        assertTrue(TerrainGrid.validRadius(4, 4));
        assertFalse(TerrainGrid.validRadius(5, 4));
        assertFalse(TerrainGrid.validRadius(-1, 4));
        assertTrue(TerrainGrid.local(new TerrainGrid.Cell(16, 0, 0), origin));
        assertFalse(TerrainGrid.local(new TerrainGrid.Cell(12, 12, 0), origin));
    }

    @Test void readsExactlyTheCubeAndKeepsTypesDistinct() {
        var reads = new AtomicInteger();
        var center = new TerrainGrid.Cell(0, 0, 0);
        String json = TerrainGrid.render(center, new TerrainGrid.Cell(20, 0, 0), 2, p -> {
            reads.incrementAndGet();
            return p.x() < 0 ? "minecraft:stone" : "minecraft:dirt";
        });
        assertEquals(125, reads.get());
        assertTrue(json.contains("\"#\":\"minecraft:stone\""));
        assertTrue(json.contains("\"A\":\"minecraft:dirt\""));
    }
}
