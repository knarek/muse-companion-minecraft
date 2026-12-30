package com.koshnarek.musecompanion;

/** Small geometry helpers for combat. Plain Java. */
final class AttackMath {
    private AttackMath() {
    }

    /**
     * Squared distance from a point to the closest point of an axis-aligned
     * box (0 when the point is inside). Reach is measured to the target's
     * hitbox, not its centre, so big mobs can be hit from further away.
     */
    static double distanceSqToBox(double px, double py, double pz,
                                  double minX, double minY, double minZ,
                                  double maxX, double maxY, double maxZ) {
        double dx = Math.max(Math.max(minX - px, 0.0), px - maxX);
        double dy = Math.max(Math.max(minY - py, 0.0), py - maxY);
        double dz = Math.max(Math.max(minZ - pz, 0.0), pz - maxZ);
        return dx * dx + dy * dy + dz * dz;
    }
}
