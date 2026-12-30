package com.koshnarek.musecompanion;

import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;

/**
 * Uses the item in the main hand the way a right click would: eats or drinks
 * it, throws it, and so on. The call goes through the game mode, so item
 * cooldowns, other mods' right-click hooks and the item's own rules apply.
 *
 * Items that are consumed over time (food, potions) are used for their real
 * duration, then finished. Things that happen at once (a snowball, an ender
 * pearl) end on the next tick. Items that must be held to be used (bows,
 * shields) are refused before the action starts; shoot handles bows.
 *
 * The companion's hunger never drops (nothing ticks it), so before eating the
 * food level is lowered by one point when it is full: without that vanilla
 * would refuse every ordinary food. Hunger is cosmetic for an invulnerable
 * companion.
 *
 * Ends with action_done (data: item) or action_failed: cannot_use (the item
 * has no use here) or interrupted (the held item changed while using it).
 */
final class UseItemAction implements Action<CompanionContext> {
    private final String itemId;
    private String startFailure;
    private boolean instant;
    private int duration;
    private int elapsed;

    UseItemAction(String itemId) {
        this.itemId = itemId;
    }

    @Override
    public String type() {
        return "use";
    }

    @Override
    public String mode() {
        return "using";
    }

    @Override
    public boolean finite() {
        return true;
    }

    @Override
    public String describe() {
        return "item=" + itemId;
    }

    @Override
    public void start(CompanionContext ctx) {
        CompanionPlayer body = ctx.body();
        if (body == null) {
            startFailure = "cannot_use";
            return;
        }
        ctx.navigator().clearPath();
        ItemStack stack = body.getMainHandItem();
        if (stack.get(DataComponents.FOOD) != null && body.getFoodData().getFoodLevel() >= 20) {
            body.getFoodData().setFoodLevel(19);
        }
        duration = stack.getUseDuration(body);
        InteractionResult result = body.useMainHand();
        if (result == InteractionResult.PASS || result == InteractionResult.FAIL) {
            startFailure = "cannot_use";
        } else if (!body.isUsingItem()) {
            instant = true; // thrown, placed, applied: nothing to wait for
        }
    }

    @Override
    public ActionResult tick(CompanionContext ctx) {
        if (startFailure != null) {
            return ActionResult.failed(startFailure);
        }
        if (instant) {
            return done();
        }
        CompanionPlayer body = ctx.body();
        if (body == null || !body.isUsingItem()) {
            return ActionResult.failed("interrupted");
        }
        if (++elapsed >= duration) {
            body.finishUsingHeldItem();
            return done();
        }
        return ActionResult.running();
    }

    private ActionResult done() {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("item", itemId);
        return ActionResult.done(extra);
    }

    @Override
    public void cancel(CompanionContext ctx) {
        CompanionPlayer body = ctx.body();
        if (body != null && body.isUsingItem()) {
            body.stopUsingItem();
        }
    }
}
