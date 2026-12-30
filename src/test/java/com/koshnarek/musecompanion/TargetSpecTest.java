package com.koshnarek.musecompanion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TargetSpecTest {

    @Test
    void nearestHostileInAnyCaseAndWithUnderscore() {
        assertEquals(TargetSpec.Kind.NEAREST_HOSTILE, TargetSpec.parse("nearest-hostile").kind());
        assertEquals(TargetSpec.Kind.NEAREST_HOSTILE, TargetSpec.parse("  Nearest_Hostile ").kind());
        assertNull(TargetSpec.parse("nearest-hostile").typeId());
    }

    @Test
    void namespacedTypeIsLowercasedAndKept() {
        TargetSpec spec = TargetSpec.parse("Minecraft:Zombie");
        assertEquals(TargetSpec.Kind.TYPE, spec.kind());
        assertEquals("minecraft:zombie", spec.typeId());
        assertEquals("othermod:big_thing", TargetSpec.parse("othermod:big_thing").typeId());
    }

    @Test
    void bareWordIsAPlayerNameOrAShortcutForAVanillaType() {
        TargetSpec spec = TargetSpec.parse("Zombie");
        assertEquals(TargetSpec.Kind.PLAYER_OR_TYPE, spec.kind());
        assertEquals("Zombie", spec.value());          // keeps the case for the player lookup
        assertEquals("minecraft:zombie", spec.typeId());
    }

    @Test
    void blankOrMissingTargetIsRejectedWithAUsefulMessage() {
        for (String raw : new String[] {null, "", "   "}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> TargetSpec.parse(raw));
            assertTrue(e.getMessage().contains("nearest-hostile"), e.getMessage());
        }
    }

    @Test
    void invalidShapesAreRejected() {
        for (String raw : new String[] {"minecraft:", ":zombie", "a b", "x".repeat(17), "ev!l",
                "minecraft:zom bie", "mine craft:zombie"}) {
            assertThrows(IllegalArgumentException.class, () -> TargetSpec.parse(raw), raw);
        }
    }
}
