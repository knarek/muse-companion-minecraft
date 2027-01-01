package com.koshnarek.musecompanion;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.entity.npc.AbstractVillager;

/** Shared ordering: neutral mobs can also implement Enemy. */
final class EntityKinds {
    private EntityKinds() {}
    static String category(Entity e) {
        if (e instanceof ServerPlayer) return "player";
        // Vanilla Piglin uses brain-based anger and does not implement NeutralMob.
        if (e instanceof NeutralMob || e instanceof Piglin) return "neutral";
        if (e instanceof Enemy) return "hostile";
        if (e instanceof Animal || e instanceof AbstractVillager) return "passive";
        if (e instanceof ItemEntity) return "item";
        return "other";
    }
}
