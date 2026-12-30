package com.koshnarek.musecompanion;

import java.util.List;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;

/**
 * One step per tick of "walk toward a point": bounded A* (Pathfinder),
 * waypoint following, line-of-sight shortcut when close, stuck detection.
 * Extracted from the follow logic so follow, goto and the approach phase
 * of other actions share it. The companion moves by setPos (no physics),
 * so reach and collision checks elsewhere should use distances.
 *
 * It only walks and faces the direction of movement. Policy stays with
 * the caller: when to teleport (see failures()), whom to look at when it
 * is not moving, and what "arrived" means (stopDistance).
 *
 * Server thread only.
 */
final class Navigator {

    /** What happened this tick. */
    enum Nav {
        /** Within stopDistance of the goal; path cleared, nothing moved. */
        ARRIVED,
        /** Walked straight at the goal (close, clear line of sight). */
        DIRECT,
        /** Stepped along the path and faced the movement. */
        MOVING,
        /** Did not move (cooling down before a new search, path used up). */
        WAITING,
        /** A search found no path; failures() was incremented. */
        NO_PATH,
        /** Barely moved for 40 ticks: path dropped, failures() incremented. */
        STUCK
    }

    private List<Vec3> path;
    private int pathIndex;
    private Vec3 pathGoal;
    private int repathCooldown;
    private int noPathCount;
    private Vec3 lastPos;
    private int stuckTicks;

    /** Consecutive failed searches / stuck episodes since the last success or teleport. */
    int failures() {
        return noPathCount;
    }

    /** Forgets everything: path, failures, stuck detection. Call when a new walk begins. */
    void reset() {
        path = null;
        pathIndex = 0;
        pathGoal = null;
        repathCooldown = 0;
        noPathCount = 0;
        lastPos = null;
        stuckTicks = 0;
    }

    /** Drops the current path (a new search happens on the next step). */
    void clearPath() {
        path = null;
    }

    /** Call after teleporting the companion: the old path and failures mean nothing now. */
    void onTeleport() {
        path = null;
        noPathCount = 0;
    }

    Nav step(FakePlayer self, Vec3 goal, double stopDistance) {
        ServerLevel level = self.serverLevel();
        double dist = self.position().distanceTo(goal);
        if (repathCooldown > 0) {
            repathCooldown--;
        }
        if (dist <= stopDistance) {
            path = null;
            return Nav.ARRIVED;
        }
        // Close with line of sight: walk straight, no search needed.
        if (dist < 3.5 && hasLineOfSight(self, level, goal)) {
            path = null;
            stepToward(self, goal, goal.y);
            return Nav.DIRECT;
        }
        boolean goalMoved = pathGoal == null || pathGoal.distanceTo(goal) > 3.0;
        boolean exhausted = path == null || pathIndex >= path.size();
        if ((exhausted || goalMoved) && repathCooldown == 0) {
            repathCooldown = 15;
            path = Pathfinder.findPath(level, self.position(), goal);
            pathIndex = 0;
            pathGoal = goal;
            if (path == null || path.isEmpty()) {
                path = null;
                noPathCount++;
                return Nav.NO_PATH;
            }
            noPathCount = 0;
        }
        if (path == null) {
            return Nav.WAITING;
        }
        // Advance past reached waypoints.
        while (pathIndex < path.size()) {
            Vec3 wp = path.get(pathIndex);
            double dx = wp.x - self.position().x;
            double dz = wp.z - self.position().z;
            if (dx * dx + dz * dz < 0.16 && Math.abs(wp.y - self.position().y) < 1.2) {
                pathIndex++;
            } else {
                break;
            }
        }
        if (pathIndex >= path.size()) {
            path = null;
            return Nav.WAITING;
        }
        Vec3 wp = path.get(pathIndex);
        stepToward(self, wp, wp.y);
        faceMovement(self, wp);
        return checkStuck(self) ? Nav.STUCK : Nav.MOVING;
    }

    /** If barely moving along a path for 40 ticks, drop it and count a failure. */
    private boolean checkStuck(FakePlayer self) {
        Vec3 pos = self.position();
        if (lastPos != null && pos.distanceTo(lastPos) < 0.02) {
            stuckTicks++;
        } else {
            stuckTicks = 0;
        }
        lastPos = pos;
        if (stuckTicks >= 40) {
            stuckTicks = 0;
            path = null;
            repathCooldown = 0;
            noPathCount++;
            return true;
        }
        return false;
    }

    /** Moves horizontally at walk speed, easing y toward groundY. */
    private static void stepToward(FakePlayer self, Vec3 dest, double groundY) {
        Vec3 pos = self.position();
        double dx = dest.x - pos.x;
        double dz = dest.z - pos.z;
        double horiz = Math.hypot(dx, dz);
        double speed = 0.215; // ~4.3 blocks/s
        double nx = pos.x, nz = pos.z;
        if (horiz > 1e-4) {
            double step = Math.min(speed, horiz);
            nx += dx / horiz * step;
            nz += dz / horiz * step;
        }
        double dy = groundY - pos.y;
        double maxDy = dy > 0 ? 0.28 : 0.45; // step up gently, fall faster
        double ny = pos.y + Math.max(-maxDy, Math.min(maxDy, dy));
        self.setPos(nx, ny, nz);
        self.setDeltaMovement(nx - pos.x, ny - pos.y, nz - pos.z);
    }

    private static void faceMovement(FakePlayer self, Vec3 dest) {
        Vec3 pos = self.position();
        double dx = dest.x - pos.x;
        double dz = dest.z - pos.z;
        if (dx * dx + dz * dz < 1e-4) {
            return;
        }
        float desired = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float yaw = self.getYRot();
        float diff = Mth.wrapDegrees(desired - yaw);
        float turn = Math.max(-25.0f, Math.min(25.0f, diff));
        self.setYRot(yaw + turn);
        self.yBodyRot = self.getYRot();
        self.yHeadRot = self.getYRot();
    }

    /** Turns the companion to look at a point (eyes), body following the head. */
    static void lookAt(FakePlayer self, Vec3 eyePos) {
        self.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES, eyePos);
        self.yBodyRot = self.getYRot();
    }

    private static boolean hasLineOfSight(FakePlayer self, ServerLevel level, Vec3 targetPos) {
        Vec3 from = self.getEyePosition();
        Vec3 to = targetPos.add(0, 1.0, 0);
        net.minecraft.world.phys.BlockHitResult hit = level.clip(
                new net.minecraft.world.level.ClipContext(from, to,
                        net.minecraft.world.level.ClipContext.Block.COLLIDER,
                        net.minecraft.world.level.ClipContext.Fluid.NONE, self));
        return hit.getType() == net.minecraft.world.phys.HitResult.Type.MISS;
    }
}
