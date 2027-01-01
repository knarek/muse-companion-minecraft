package com.koshnarek.musecompanion;

import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/** Walk to a fixed point. Teleport only to an already loaded destination. */
final class GotoAction implements Action<CompanionContext> {
    private final Vec3 goal;

    GotoAction(Vec3 goal) { this.goal = goal; }
    Vec3 target() { return goal; }
    public String type() { return "goto"; }
    public String mode() { return "going"; }
    public boolean finite() { return true; }
    public String describe() { return "target=" + goal.x + "," + goal.y + "," + goal.z; }
    public void start(CompanionContext ctx) { ctx.navigator().reset(); }

    private ActionResult arrived(Vec3 p) {
        return ActionResult.done(Map.of("x", p.x, "y", p.y, "z", p.z));
    }

    public ActionResult tick(CompanionContext ctx) {
        var self = ctx.self();
        if (self == null) return ActionResult.failed("despawned");
        double distance = self.position().distanceTo(goal);
        if (distance <= 1.0) {
            return arrived(self.position());
        }
        if (ctx.config().gotoAllowTeleport && distance > 24 && canTeleport(ctx)) {
            ctx.teleport(self.serverLevel(), goal, self.getYRot());
            return arrived(self.position());
        }
        if (!ctx.config().pathfindingEnabled) {
            Vec3 dir = goal.subtract(self.position()).normalize().scale(0.22);
            self.setPos(self.getX() + dir.x, self.getY() + dir.y, self.getZ() + dir.z);
            Navigator.lookAt(self, goal.add(0, 1, 0));
            return ActionResult.running();
        }
        var nav = ctx.navigator();
        var step = nav.step(self, goal, 1.0);
        if (step == Navigator.Nav.NO_PATH || step == Navigator.Nav.STUCK) {
            if (nav.failures() >= 3) {
                if (ctx.config().gotoAllowTeleport && distance > 6 && canTeleport(ctx)) {
                    ctx.teleport(self.serverLevel(), goal, self.getYRot());
                    return arrived(self.position());
                }
                return ActionResult.failed("unreachable");
            }
        }
        return ActionResult.running();
    }

    private boolean canTeleport(CompanionContext ctx) {
        var level = ctx.self().serverLevel();
        var pos = BlockPos.containing(goal);
        return level.isInWorldBounds(pos) && level.hasChunkAt(pos)
                && level.getWorldBorder().isWithinBounds(pos)
                && level.noCollision(ctx.self(), ctx.self().getBoundingBox().move(goal.subtract(ctx.self().position())));
    }

    public void cancel(CompanionContext ctx) { ctx.navigator().reset(); }
}
