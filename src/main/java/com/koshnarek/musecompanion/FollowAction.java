package com.koshnarek.musecompanion;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;

/**
 * Follows a player until replaced or stopped: A* via the Navigator (or a
 * legacy straight line with pathfinding.enabled=false), teleport when
 * more than 24 blocks behind or in another dimension, and teleport as a
 * fallback after repeated path failures when still far (> 6 blocks).
 * If the player is offline it stays put and keeps waiting for them.
 */
final class FollowAction implements Action<CompanionContext> {
    private static final double TELEPORT_DISTANCE = 24.0;
    private static final double STOP_DISTANCE = 2.5;
    private static final double FALLBACK_MIN_DISTANCE = 6.0;
    private static final int FALLBACK_FAILURES = 3;

    private String targetName;

    FollowAction(String targetName) {
        this.targetName = targetName;
    }

    String target() {
        return targetName;
    }

    /** Same mode, another player: keeps the navigator state as it is. */
    void retarget(String name) {
        this.targetName = name;
    }

    @Override
    public String type() {
        return "follow";
    }

    @Override
    public String mode() {
        return "following";
    }

    @Override
    public boolean finite() {
        return false;
    }

    @Override
    public void start(CompanionContext ctx) {
        ctx.navigator().reset(); // failures left over from another action must not trigger teleports
    }

    @Override
    public ActionResult tick(CompanionContext ctx) {
        ServerPlayer target = ctx.server().getPlayerList().getPlayerByName(targetName);
        if (target == null) {
            return ActionResult.running(); // target offline: stay put
        }
        FakePlayer self = ctx.self();
        Vec3 targetPos = target.position();
        boolean otherDim = self.level() != target.level();
        double dist = self.position().distanceTo(targetPos);
        if (otherDim || dist > TELEPORT_DISTANCE) {
            teleportNear(ctx, target, targetPos);
            return ActionResult.running();
        }
        if (!ctx.config().pathfindingEnabled) {
            if (dist <= STOP_DISTANCE) {
                Navigator.lookAt(self, target.getEyePosition());
                return ActionResult.running();
            }
            // Legacy straight-line step (~4.3 blocks/s) at target height.
            Vec3 dir = targetPos.subtract(self.position()).normalize().scale(0.22);
            Vec3 next = self.position().add(dir.x, 0, dir.z);
            self.setPos(next.x, targetPos.y, next.z);
            Navigator.lookAt(self, target.getEyePosition());
            return ActionResult.running();
        }
        Navigator nav = ctx.navigator();
        switch (nav.step(self, targetPos, STOP_DISTANCE)) {
            case ARRIVED, DIRECT, WAITING -> Navigator.lookAt(self, target.getEyePosition());
            case MOVING -> {
                // Already facing the direction of movement.
            }
            case NO_PATH -> {
                if (nav.failures() >= FALLBACK_FAILURES && dist > FALLBACK_MIN_DISTANCE) {
                    teleportNear(ctx, target, targetPos); // repeatedly unable to reach
                }
                Navigator.lookAt(self, target.getEyePosition());
            }
            case STUCK -> {
                if (nav.failures() >= FALLBACK_FAILURES
                        && self.position().distanceTo(targetPos) > FALLBACK_MIN_DISTANCE) {
                    teleportNear(ctx, target, targetPos);
                }
            }
        }
        return ActionResult.running();
    }

    private static void teleportNear(CompanionContext ctx, ServerPlayer target, Vec3 targetPos) {
        ctx.teleport(target.serverLevel(), targetPos.add(1.5, 0, 1.5), target.getYRot());
    }

    @Override
    public void cancel(CompanionContext ctx) {
        ctx.navigator().clearPath();
    }
}
