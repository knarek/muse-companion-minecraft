package com.koshnarek.musecompanion;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;

/**
 * What an Action may touch in the game: the server, the companion entity
 * and the few operations that belong to the manager. A fresh, cheap
 * object per call, so it never holds a stale entity across respawns.
 */
final class CompanionContext {
    private final CompanionManager manager;
    private final MinecraftServer server;

    CompanionContext(CompanionManager manager, MinecraftServer server) {
        this.manager = manager;
        this.server = server;
    }

    /** May be null where no server is at hand (cancel on /stop). */
    MinecraftServer server() {
        return server;
    }

    /** The companion entity; null when not spawned. */
    FakePlayer self() {
        return manager.entity();
    }

    /** The companion's body, or null when not spawned. */
    CompanionPlayer body() {
        return manager.entity() instanceof CompanionPlayer body ? body : null;
    }

    CompanionConfig config() {
        return manager.config();
    }

    void inventoryChanged() {
        manager.blockInventoryChanged(server);
    }

    Navigator navigator() {
        return manager.navigator();
    }

    /** Teleports the companion (also resets the navigator's path and failures). */
    void teleport(ServerLevel level, Vec3 pos, float yaw) {
        manager.moveTo(level, pos, yaw);
    }
}
