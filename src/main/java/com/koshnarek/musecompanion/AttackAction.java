package com.koshnarek.musecompanion;

import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;

/**
 * Walks up to a target and hits it with the main hand until it dies.
 *
 * Damage, enchantments, knockback, events and claim/protection hooks all go
 * through Player.attack, like a real player's hit. The cooldown comes from
 * the real attack-strength ticker (CompanionPlayer advances it), so a sword
 * swings about as often as it does for a player.
 *
 * Ends with action_done (target dead; data has target, hits, killed) or
 * action_failed: target_lost (left, logged off, changed dimension, vanished),
 * unreachable (the Navigator keeps failing to find a way), plus the common
 * timeout / stopped / superseded / despawned.
 */
final class AttackAction implements Action<CompanionContext> {
    /** Vanilla's entity interaction range is 3.0; stay a little inside it. */
    private static final double REACH = 2.9;
    /** Stop walking when this close (centre to centre). */
    private static final double APPROACH_STOP = 1.5;
    private static final int GIVE_UP_FAILURES = 3;

    private final LivingEntity target;
    private final String label;
    private int hits;

    AttackAction(LivingEntity target, String label) {
        this.target = target;
        this.label = label;
    }

    @Override
    public String type() {
        return "attack";
    }

    @Override
    public String mode() {
        return "attacking";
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
        ctx.navigator().reset();
    }

    @Override
    public ActionResult tick(CompanionContext ctx) {
        FakePlayer self = ctx.self();
        if (target.isDeadOrDying()) {
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("target", label);
            extra.put("hits", hits);
            extra.put("killed", true);
            return ActionResult.done(extra);
        }
        if (target.isRemoved() || target.level() != self.level()) {
            return ActionResult.failed("target_lost");
        }

        AABB box = target.getBoundingBox();
        Vec3 eye = self.getEyePosition();
        double reachSq = AttackMath.distanceSqToBox(eye.x, eye.y, eye.z,
                box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
        if (reachSq <= REACH * REACH && self.hasLineOfSight(target)) {
            ctx.navigator().clearPath();
            Navigator.lookAt(self, box.getCenter());
            if (self.getAttackStrengthScale(0.0F) >= 1.0F) {
                self.swing(InteractionHand.MAIN_HAND);
                self.attack(target);
                hits++;
            }
            return ActionResult.running();
        }

        Navigator nav = ctx.navigator();
        switch (nav.step(self, target.position(), APPROACH_STOP)) {
            case ARRIVED, DIRECT, WAITING -> Navigator.lookAt(self, box.getCenter());
            case MOVING -> {
                // Already facing the direction of movement.
            }
            case NO_PATH, STUCK -> {
                if (nav.failures() >= GIVE_UP_FAILURES) {
                    return ActionResult.failed("unreachable");
                }
            }
        }
        return ActionResult.running();
    }

    @Override
    public void cancel(CompanionContext ctx) {
        ctx.navigator().clearPath();
    }
}
