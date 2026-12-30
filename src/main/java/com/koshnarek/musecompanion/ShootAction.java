package com.koshnarek.musecompanion;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalDouble;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;

/**
 * Draws the bow in the main hand, aims at the target and releases one arrow.
 * The companion stands still while it draws (a full draw takes
 * BowItem.MAX_DRAW_DURATION = 20 ticks) and tracks the target the whole time.
 *
 * The aim compensates for gravity and drag (BallisticAim). It does not lead a
 * moving target, so moving targets can be missed. The arrow is a normal
 * vanilla arrow fired through BowItem.releaseUsing: it uses (and consumes)
 * an arrow from the inventory, honours Infinity and enchantments, and counts
 * as the companion's.
 *
 * action_done means the arrow was released, not that it hit (data: target,
 * charge). action_failed: cannot_use (the bow would not start drawing),
 * interrupted (the held item changed), target_lost, no_line_of_sight,
 * out_of_range, plus the common reasons.
 */
final class ShootAction implements Action<CompanionContext> {
    /** Bows stay reasonably accurate up to about this far (blocks, horizontal). */
    static final double MAX_RANGE = 48.0;
    /** Arrow speed in blocks per tick for a fully drawn bow (BowItem: power 1.0 * 3.0). */
    private static final double ARROW_SPEED = 3.0;

    private final LivingEntity target;
    private final String label;
    private String startFailure;
    private int charge;

    ShootAction(LivingEntity target, String label) {
        this.target = target;
        this.label = label;
    }

    /** Why a shot at this target cannot be taken right now, or null if it can. */
    static String problem(FakePlayer self, LivingEntity target) {
        Vec3 eye = self.getEyePosition();
        Vec3 aim = target.getBoundingBox().getCenter();
        double distance = Math.hypot(aim.x - eye.x, aim.z - eye.z);
        if (distance > MAX_RANGE) {
            return String.format(Locale.ROOT,
                    "target is %.0f blocks away (a bow is accurate up to %d)", distance, (int) MAX_RANGE);
        }
        if (!self.hasLineOfSight(target)) {
            return "no line of sight to the target";
        }
        return null;
    }

    @Override
    public String type() {
        return "shoot";
    }

    @Override
    public String mode() {
        return "shooting";
    }

    @Override
    public boolean finite() {
        return true;
    }

    @Override
    public String describe() {
        return "target=" + label;
    }

    @Override
    public void start(CompanionContext ctx) {
        CompanionPlayer body = ctx.body();
        if (body == null) {
            startFailure = "cannot_use";
            return;
        }
        ctx.navigator().clearPath();
        InteractionResult result = body.useMainHand(); // BowItem.use: checks ammo, starts the draw
        if (result == InteractionResult.PASS || result == InteractionResult.FAIL || !body.isUsingItem()) {
            startFailure = "cannot_use";
        }
    }

    @Override
    public ActionResult tick(CompanionContext ctx) {
        if (startFailure != null) {
            return ActionResult.failed(startFailure);
        }
        CompanionPlayer body = ctx.body();
        if (body == null || !body.isUsingItem()) {
            return ActionResult.failed("interrupted");
        }
        if (target.isRemoved() || target.isDeadOrDying() || target.level() != body.level()) {
            return ActionResult.failed("target_lost");
        }

        Vec3 eye = body.getEyePosition();
        Vec3 aim = target.getBoundingBox().getCenter();
        double dx = aim.x - eye.x;
        double dz = aim.z - eye.z;
        double distance = Math.hypot(dx, dz);
        if (distance > MAX_RANGE) {
            return ActionResult.failed("out_of_range");
        }
        if (!body.hasLineOfSight(target)) {
            return ActionResult.failed("no_line_of_sight");
        }
        OptionalDouble angle = BallisticAim.solve(distance, aim.y - eye.y, ARROW_SPEED);
        if (angle.isEmpty()) {
            return ActionResult.failed("out_of_range");
        }
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        body.setYRot(yaw);
        body.setXRot((float) -angle.getAsDouble()); // Minecraft: negative pitch looks up
        body.yHeadRot = yaw;
        body.yBodyRot = yaw;

        charge++;
        if (charge >= BowItem.MAX_DRAW_DURATION) {
            body.releaseBow(charge);
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("target", label);
            extra.put("charge", charge);
            return ActionResult.done(extra);
        }
        return ActionResult.running();
    }

    @Override
    public void cancel(CompanionContext ctx) {
        CompanionPlayer body = ctx.body();
        if (body != null && body.isUsingItem()) {
            body.stopUsingItem();
        }
    }
}
