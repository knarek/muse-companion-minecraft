package com.koshnarek.musecompanion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class ConfigValuesTest {

    @Test
    void boolParsesTrueAndFalseInAnyCaseAndFallsBackOtherwise() {
        assertTrue(ConfigValues.bool(" TRUE ", false));
        assertFalse(ConfigValues.bool("False", true));
        assertTrue(ConfigValues.bool("yes", true));
        assertFalse(ConfigValues.bool(null, false));
    }

    @Test
    void intInRangeKeepsValidValuesAndFallsBackOnBadOnes() {
        assertEquals(24, ConfigValues.intInRange("24", 1, 64, 16));
        assertEquals(16, ConfigValues.intInRange("0", 1, 64, 16));
        assertEquals(16, ConfigValues.intInRange("65", 1, 64, 16));
        assertEquals(16, ConfigValues.intInRange("abc", 1, 64, 16));
        assertEquals(16, ConfigValues.intInRange(null, 1, 64, 16));
    }

    @Test
    void idSetNormalisesAddsTheMinecraftNamespaceAndDropsGarbage() {
        assertEquals(List.of("minecraft:villager", "minecraft:cat", "mod:thing"),
                List.copyOf(ConfigValues.idSet(" Villager , minecraft:cat,mod:thing, ,bad id!, minecraft:cat")));
    }

    @Test
    void blankMeansProtectNothingNotTheDefaults() {
        assertTrue(ConfigValues.idSet("").isEmpty());
        assertTrue(ConfigValues.idSet("  ").isEmpty());
        assertTrue(ConfigValues.idSet(null).isEmpty());
    }
}
