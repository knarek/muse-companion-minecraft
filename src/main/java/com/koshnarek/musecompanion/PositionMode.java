package com.koshnarek.musecompanion;

import net.minecraft.world.entity.Pose;

/** Perpetual modes. Stay v1 simply stops following at the current position. */
final class PositionMode implements Action<CompanionContext> {
    private final boolean sitting;
    PositionMode(boolean sitting) { this.sitting = sitting; }
    public String type() { return sitting ? "sit" : "stay"; }
    public String mode() { return sitting ? "sitting" : "staying"; }
    public boolean finite() { return false; }
    public void start(CompanionContext ctx) {
        ctx.navigator().reset();
        if (sitting && ctx.self() != null) ctx.self().setPose(Pose.SITTING);
    }
    public ActionResult tick(CompanionContext ctx) { return ActionResult.running(); }
    public void cancel(CompanionContext ctx) {
        if (sitting && ctx.self() != null) ctx.self().setPose(Pose.STANDING);
    }
}
