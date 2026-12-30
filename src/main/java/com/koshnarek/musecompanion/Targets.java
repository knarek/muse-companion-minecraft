package com.koshnarek.musecompanion;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.neoforged.neoforge.common.util.FakePlayer;

/**
 * Turns a TargetSpec into an entity, applying the safety rules: never the
 * companion itself or another companion, never the owner unless
 * actions.allow-attack-owner, never any player unless
 * actions.allow-attack-players, never tamed pets or the types in
 * actions.protected-types, and (by default) creepers are skipped by
 * nearest-hostile because their explosions break blocks.
 */
final class Targets {
    private Targets() {
    }

    /** Either an entity and a label for events, or an error message. */
    record Found(LivingEntity entity, String label, String error) {
        static Found of(LivingEntity entity, String label) {
            return new Found(entity, label, null);
        }

        static Found error(String message) {
            return new Found(null, null, message);
        }
    }

    static Found resolve(CompanionManager manager, MinecraftServer server,
                         FakePlayer self, TargetSpec spec) {
        CompanionConfig config = manager.config();
        ServerLevel level = self.serverLevel();
        switch (spec.kind()) {
            case NEAREST_HOSTILE:
                return nearest(level, self, config, "hostile mob",
                        e -> e instanceof Enemy && !(config.skipCreepers && e instanceof Creeper));
            case PLAYER_OR_TYPE:
                ServerPlayer player = server.getPlayerList().getPlayerByName(spec.value());
                if (player != null) {
                    return player(manager, self, player);
                }
                return byType(level, self, config, spec.typeId());
            default:
                return byType(level, self, config, spec.typeId());
        }
    }

    private static Found player(CompanionManager manager, FakePlayer self, ServerPlayer player) {
        CompanionConfig config = manager.config();
        String name = player.getGameProfile().getName();
        if (player instanceof FakePlayer) {
            return Found.error("will not attack another companion");
        }
        if (manager.isOwner(player) && !config.allowAttackOwner) {
            return Found.error("will not attack the owner (actions.allow-attack-owner=false)");
        }
        if (!config.allowAttackPlayers) {
            return Found.error("attacking players is disabled (actions.allow-attack-players=false)");
        }
        if (player.isSpectator()) {
            return Found.error(name + " is a spectator");
        }
        if (player.level() != self.level()) {
            return Found.error(name + " is in another dimension");
        }
        return Found.of(player, name);
    }

    private static Found byType(ServerLevel level, FakePlayer self, CompanionConfig config,
                                String typeId) {
        ResourceLocation id = ResourceLocation.tryParse(typeId);
        Optional<EntityType<?>> type =
                id == null ? Optional.empty() : BuiltInRegistries.ENTITY_TYPE.getOptional(id);
        if (type.isEmpty()) {
            return Found.error("unknown entity type '" + typeId + "' (and no player has that name)");
        }
        if (type.get() == EntityType.PLAYER) {
            return Found.error("use the player's name to attack a player");
        }
        if (config.protectedTypes.contains(typeId)) {
            return Found.error("'" + typeId + "' is protected (actions.protected-types)");
        }
        EntityType<?> wanted = type.get();
        return nearest(level, self, config, typeId, e -> e.getType() == wanted);
    }

    private static Found nearest(ServerLevel level, FakePlayer self, CompanionConfig config,
                                 String what, Predicate<LivingEntity> wanted) {
        double radius = config.targetRadius;
        List<LivingEntity> candidates = level.getEntitiesOfClass(LivingEntity.class,
                self.getBoundingBox().inflate(radius),
                e -> eligible(e, self, config) && wanted.test(e)
                        && e.distanceToSqr(self) <= radius * radius);
        LivingEntity best = null;
        for (LivingEntity candidate : candidates) {
            if (best == null || candidate.distanceToSqr(self) < best.distanceToSqr(self)) {
                best = candidate;
            }
        }
        if (best == null) {
            return Found.error("no " + what + " within " + config.targetRadius + " blocks");
        }
        return Found.of(best, typeId(best));
    }

    /** Things that may be picked by type / nearest-hostile (never players). */
    private static boolean eligible(LivingEntity entity, FakePlayer self, CompanionConfig config) {
        if (entity == self || !entity.isAlive() || entity instanceof ServerPlayer) {
            return false;
        }
        if (entity instanceof TamableAnimal pet && pet.isTame()) {
            return false;
        }
        return !config.protectedTypes.contains(typeId(entity));
    }

    static String typeId(LivingEntity entity) {
        return BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
    }
}
