package com.koshnarek.musecompanion;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeMap;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.common.util.FakePlayer;

/**
 * The companion's body: a FakePlayer plus the few per-tick effects combat and
 * item use depend on.
 *
 * NeoForge's FakePlayer overrides tick() with an empty method, and nothing
 * else ticks it (ServerPlayer.doTick belongs to a real network connection).
 * So the things Player.tick() would do never happen: the attack cooldown
 * never advances, a sword's damage and speed modifiers are never applied to
 * the attributes, and item cooldowns never count down. tickPassive(), called
 * once per server tick by CompanionManager, reproduces exactly those three
 * (nothing else: movement stays under the Navigator's control).
 */
final class CompanionPlayer extends FakePlayer {
    private static final int MAX_TICKER = 10_000;

    /** The main-hand stack whose attribute modifiers are currently applied. */
    private ItemStack appliedMainHand = ItemStack.EMPTY;

    CompanionPlayer(ServerLevel level, GameProfile profile) {
        super(level, profile);
    }

    /** Server thread, once per tick while spawned. */
    void tickPassive() {
        // Same order as Player.tick(): count a tick, then notice a weapon change.
        if (attackStrengthTicker < MAX_TICKER) {
            attackStrengthTicker++;
        }
        syncMainHandAttributes();
        getCooldowns().tick();
    }

    /**
     * A right click with the main-hand item, through the game mode (cooldowns,
     * other mods' right-click hooks and the item's own rules apply).
     */
    InteractionResult useMainHand() {
        return gameMode.useItem(this, serverLevel(), getMainHandItem(), InteractionHand.MAIN_HAND);
    }

    /**
     * Releases a drawn bow as if it had been drawn for {@code chargeTicks}
     * ticks (the item use timer does not run, so the draw time is counted by
     * the action), then stops using it.
     */
    void releaseBow(int chargeTicks) {
        ItemStack stack = getMainHandItem();
        stack.releaseUsing(level(), this, stack.getUseDuration(this) - chargeTicks);
        stopUsingItem();
    }

    /**
     * Finishes the item being used (eating, drinking). Nothing ticks the
     * companion, so the "use ticks" that would normally end it are counted by
     * the action and this is called at the end.
     */
    void finishUsingHeldItem() {
        completeUsingItem();
    }

    /**
     * What LivingEntity.collectEquipmentChanges does for the main hand (it is
     * private, so it is repeated here): take the old stack's attribute
     * modifiers off and put the new stack's on, so ATTACK_DAMAGE and
     * ATTACK_SPEED reflect the weapon actually held. Like vanilla, switching
     * to a different item restarts the attack cooldown.
     */
    private void syncMainHandAttributes() {
        ItemStack now = getMainHandItem();
        if (ItemStack.matches(appliedMainHand, now)) {
            return;
        }
        AttributeMap attributes = getAttributes();
        if (!appliedMainHand.isEmpty()) {
            appliedMainHand.forEachModifier(EquipmentSlot.MAINHAND, (attribute, modifier) -> {
                AttributeInstance instance = attributes.getInstance(attribute);
                if (instance != null) {
                    instance.removeModifier(modifier);
                }
            });
        }
        if (!now.isEmpty()) {
            now.forEachModifier(EquipmentSlot.MAINHAND, (attribute, modifier) -> {
                AttributeInstance instance = attributes.getInstance(attribute);
                if (instance != null) {
                    instance.removeModifier(modifier.id());
                    instance.addTransientModifier(modifier);
                }
            });
        }
        if (!ItemStack.isSameItem(appliedMainHand, now)) {
            resetAttackStrengthTicker();
        }
        appliedMainHand = now.copy();
    }
}
