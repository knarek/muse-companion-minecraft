package com.koshnarek.musecompanion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.OptionalDouble;
import org.junit.jupiter.api.Test;

class BallisticAimTest {
    private static final double SPEED = 3.0; // a fully drawn bow

    private static double angle(double distance, double heightDiff) {
        OptionalDouble a = BallisticAim.solve(distance, heightDiff, SPEED);
        assertTrue(a.isPresent(), "no solution for d=" + distance + " dy=" + heightDiff);
        return a.getAsDouble();
    }

    /** Reference angles from an independent bisection solver (same arrow physics). */
    @Test
    void matchesIndependentlyComputedAngles() {
        assertEquals(1.1755, angle(10, 0), 0.05);
        assertEquals(2.8505, angle(20, 0), 0.05);
        assertEquals(4.6501, angle(30, 0), 0.05);
        assertEquals(6.5549, angle(40, 0), 0.05);
        assertEquals(8.1790, angle(48, 0), 0.05);
        assertEquals(16.9534, angle(20, 5), 0.05);
        assertEquals(-18.9679, angle(20, -8), 0.05);
    }

    @Test
    void theArrowActuallyCrossesTheTargetHeightAtTheTargetDistance() {
        double[][] cases = {{10, 0}, {25, 3}, {35, -6}, {48, 2}, {15, 12}};
        for (double[] c : cases) {
            double a = angle(c[0], c[1]);
            assertEquals(c[1], BallisticAim.heightAt(a, c[0], SPEED), 0.05, "d=" + c[0]);
        }
    }

    @Test
    void fartherTargetsNeedAHigherAngle() {
        assertTrue(angle(10, 0) < angle(20, 0));
        assertTrue(angle(20, 0) < angle(30, 0));
        assertTrue(angle(30, 0) < angle(40, 0));
    }

    @Test
    void higherTargetsNeedAHigherAngleAndLowerOnesALowerAngle() {
        assertTrue(angle(20, -5) < angle(20, 0));
        assertTrue(angle(20, 0) < angle(20, 5));
    }

    @Test
    void outOfReachHasNoSolution() {
        assertFalse(BallisticAim.solve(500, 0, SPEED).isPresent());
    }

    @Test
    void pointBlankIsAStraightLine() {
        assertEquals(78.69, BallisticAim.solve(0.2, 1.0, SPEED).getAsDouble(), 0.05);
        assertEquals(0.0, BallisticAim.solve(0.1, 0.0, SPEED).getAsDouble(), 1e-9);
    }

    @Test
    void aSlowerArrowNeedsAHigherAngleForTheSameShot() {
        double fast = BallisticAim.solve(20, 0, 3.0).getAsDouble();
        double slow = BallisticAim.solve(20, 0, 2.0).getAsDouble();
        assertTrue(slow > fast, "slow=" + slow + " fast=" + fast);
    }
}
