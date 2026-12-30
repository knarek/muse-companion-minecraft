package com.koshnarek.musecompanion;

import java.util.OptionalDouble;

/**
 * Launch angle for an arrow to pass through a point. Plain Java.
 *
 * Mirrors how vanilla moves an arrow each tick: move by the current velocity,
 * then multiply the velocity by 0.99 (drag), then subtract 0.05 from the
 * vertical velocity (gravity). Air only: water, wind charges and terrain are
 * ignored.
 */
final class BallisticAim {
    static final double DRAG = 0.99;
    static final double GRAVITY = 0.05;
    private static final int MAX_TICKS = 400;
    private static final double STEP_DEGREES = 0.25;

    private BallisticAim() {
    }

    /**
     * Height, relative to the launch point, at which an arrow fired at
     * {@code angleDegrees} (positive = up) with {@code speed} blocks per tick
     * crosses the horizontal distance {@code distance}. NaN if it never gets
     * that far.
     */
    static double heightAt(double angleDegrees, double distance, double speed) {
        double radians = Math.toRadians(angleDegrees);
        double vx = speed * Math.cos(radians);
        double vy = speed * Math.sin(radians);
        double x = 0.0;
        double y = 0.0;
        for (int tick = 0; tick < MAX_TICKS; tick++) {
            double nx = x + vx;
            double ny = y + vy;
            if (nx >= distance) {
                double fraction = (distance - x) / (nx - x);
                return y + (ny - y) * fraction;
            }
            x = nx;
            y = ny;
            vx *= DRAG;
            vy *= DRAG;
            vy -= GRAVITY;
            if (vx <= 1e-6) {
                return Double.NaN; // stalled before reaching the distance
            }
        }
        return Double.NaN;
    }

    /**
     * The flattest launch angle (degrees, positive = up) that makes the arrow
     * cross {@code distance} blocks away at {@code heightDiff} blocks above the
     * launch point; empty when the target is out of reach at this speed.
     * (Past the flattest one there is also a lobbed arc; it is never used.)
     */
    static OptionalDouble solve(double distance, double heightDiff, double speed) {
        if (distance < 0.5) {
            return OptionalDouble.of(Math.toDegrees(Math.atan2(heightDiff, Math.max(distance, 1e-6))));
        }
        double previousAngle = Double.NaN;
        double previousError = Double.NaN;
        for (double angle = -80.0; angle <= 80.0; angle += STEP_DEGREES) {
            double height = heightAt(angle, distance, speed);
            if (Double.isNaN(height)) {
                if (!Double.isNaN(previousError)) {
                    return OptionalDouble.empty(); // the arrow stopped reaching: out of range
                }
                continue;
            }
            double error = height - heightDiff;
            if (Double.isNaN(previousError)) {
                if (error >= 0.0) {
                    return OptionalDouble.of(angle); // even the steepest dive overshoots
                }
            } else if (error >= 0.0) {
                double t = -previousError / (error - previousError);
                return OptionalDouble.of(previousAngle + t * (angle - previousAngle));
            }
            previousAngle = angle;
            previousError = error;
        }
        return OptionalDouble.empty();
    }
}
