package com.koshnarek.musecompanion;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class AttackMathTest {
    // A 1x2x1 box standing on y=0, centred on x=0,z=0 (like a player-sized mob).
    private static double d(double x, double y, double z) {
        return AttackMath.distanceSqToBox(x, y, z, -0.5, 0, -0.5, 0.5, 2, 0.5);
    }

    @Test
    void insideTheBoxIsZero() {
        assertEquals(0.0, d(0, 1, 0));
        assertEquals(0.0, d(0.5, 2, -0.5)); // on the surface counts as inside
    }

    @Test
    void alongOneAxisIsTheGapSquared() {
        assertEquals(9.0, d(3.5, 1, 0), 1e-9);   // 3 blocks past the +x face
        assertEquals(4.0, d(0, 4, 0), 1e-9);     // 2 blocks above the top
        assertEquals(1.0, d(0, 1, -1.5), 1e-9);  // 1 block past the -z face
    }

    @Test
    void cornersCombineTheAxes() {
        assertEquals(1.0 + 4.0 + 4.0, d(1.5, 4, 2.5), 1e-9);
    }

    @Test
    void aHitboxCloserThanItsCentreIsWhatCounts() {
        // Eye at x=2.4: centre is 2.4 away but the face is only 1.9 away.
        assertEquals(1.9 * 1.9, d(2.4, 1, 0), 1e-9);
    }
}
