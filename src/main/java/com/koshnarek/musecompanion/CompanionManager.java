package com.koshnarek.musecompanion;

import com.mojang.authlib.GameProfile;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Manages the companion in the world: a NeoForge FakePlayer (a player
 * entity with no network connection, rendered by vanilla/modded clients
 * as a regular player, no client mod required).
 *
 * Visibility: addFreshEntity alone is not enough for clients to render
 * it — without a ClientboundPlayerInfoUpdatePacket (ADD_PLAYER) carrying
 * its GameProfile, the client discards the player entity spawn. So spawn
 * broadcasts the player-info (createPlayerInitializing, same as vanilla
 * sends for a joining player) BEFORE adding the entity, despawn
 * broadcasts ClientboundPlayerInfoRemovePacket, and players who log in
 * later get the player-info on PlayerLoggedInEvent. The companion never
 * joins the real PlayerList (no placeNewPlayer): no player data,
 * advancements, or chunk loading by it. Side effect: it appears in the
 * Tab list while spawned, like a Carpet fake player.
 *
 * Following uses bounded A* pathfinding (see Pathfinder) when
 * pathfinding.enabled=true, with teleport as fallback when too far
 * behind, in another dimension, or repeatedly unable to find a path.
 *
 * Known limitations:
 * - Does not open doors, climb ladders, pick up items, fight, or
 *   interact with blocks.
 * - Despawns on server restart.
 */
public final class CompanionManager {
    private final CompanionConfig config;
    private final UUID profileId;

    private FakePlayer companion;
    private MuseConnection connection;
    private String followTargetName;

    // Pathfinding state (server thread only, via tick).
    private java.util.List<Vec3> path;
    private int pathIndex;
    private Vec3 pathGoal;
    private int repathCooldown;
    private int noPathCount;
    private Vec3 lastPos;
    private int stuckTicks;

    public CompanionManager(CompanionConfig config) {
        this.config = config;
        this.profileId = UUID.nameUUIDFromBytes(
                ("OfflinePlayer:" + config.companionName).getBytes(StandardCharsets.UTF_8));
    }

    public String name() {
        return config.companionName;
    }

    public synchronized boolean isSpawned() {
        return companion != null && !companion.isRemoved();
    }

    public synchronized String status(MinecraftServer server) {
        if (!isSpawned()) {
            return "despawned";
        }
        Vec3 p = companion.position();
        return String.format("spawned dim=%s pos=%.1f,%.1f,%.1f follow=%s",
                companion.level().dimension().location(), p.x, p.y, p.z,
                followTargetName == null ? "-" : followTargetName);
    }

    /** Spawns (or teleports) the companion next to the named player. */
    public synchronized String spawn(MinecraftServer server, String playerName) {
        ServerPlayer target = server.getPlayerList().getPlayerByName(playerName);
        if (target == null) {
            return "error: player '" + playerName + "' is not online";
        }
        ServerLevel level = target.serverLevel();
        Vec3 pos = target.position().add(1.5, 0, 1.5);
        if (isSpawned()) {
            moveTo(level, pos, target.getYRot());
            followTargetName = playerName;
            return "ok: " + name() + " teleported near " + playerName;
        }
        companion = newCompanion(level);
        companion.setPos(pos.x, pos.y, pos.z);
        companion.setYRot(target.getYRot());
        companion.setInvulnerable(true);
        if (!addCompanion(server, level)) {
            return "error: server refused to add the entity";
        }
        followTargetName = playerName;
        return "ok: " + name() + " spawned near " + playerName;
    }

    /** Spawns at overworld coordinates (testing/console, no player). */
    public synchronized String spawnAt(MinecraftServer server, double x, double y, double z) {
        ServerLevel level = server.overworld();
        if (isSpawned()) {
            moveTo(level, new Vec3(x, y, z), 0.0f);
            return "ok: " + name() + " teleported to " + x + "," + y + "," + z;
        }
        companion = newCompanion(level);
        companion.setPos(x, y, z);
        companion.setInvulnerable(true);
        if (!addCompanion(server, level)) {
            return "error: server refused to add the entity";
        }
        return "ok: " + name() + " spawned at " + x + "," + y + "," + z;
    }

    public synchronized String follow(MinecraftServer server, String playerName) {
        if (!isSpawned()) {
            return spawn(server, playerName);
        }
        if (server.getPlayerList().getPlayerByName(playerName) == null) {
            return "error: player '" + playerName + "' is not online";
        }
        followTargetName = playerName;
        return "ok: " + name() + " following " + playerName;
    }

    public synchronized String stopFollow() {
        followTargetName = null;
        path = null;
        return "ok: " + name() + " stopped";
    }

    /** Speaks in chat as a system message "<Name> text". */
    public synchronized String say(MinecraftServer server, String text) {
        String clean = text == null ? "" : text.strip();
        if (clean.isEmpty()) {
            return "error: empty text";
        }
        if (clean.length() > 256) {
            clean = clean.substring(0, 256);
        }
        server.getPlayerList().broadcastSystemMessage(
                Component.literal("<" + name() + "> " + clean), false);
        return "ok";
    }

    public synchronized String despawn(MinecraftServer server) {
        if (!isSpawned()) {
            companion = null;
            return "ok: already despawned";
        }
        companion.discard();
        companion = null;
        if (server != null) {
            server.getPlayerList().broadcastAll(
                    new ClientboundPlayerInfoRemovePacket(List.of(profileId)));
        }
        if (connection != null) {
            connection.closeChannel();
            connection = null;
        }
        followTargetName = null;
        return "ok: " + name() + " despawned";
    }

    /** Called every server tick (main thread). */
    public synchronized void tick(MinecraftServer server) {
        if (!isSpawned() || followTargetName == null) {
            return;
        }
        ServerPlayer target = server.getPlayerList().getPlayerByName(followTargetName);
        if (target == null) {
            return; // target offline: stay put
        }
        Vec3 targetPos = target.position();
        boolean otherDim = companion.level() != target.level();
        double dist = companion.position().distanceTo(targetPos);
        if (otherDim || dist > 24.0) {
            moveTo(target.serverLevel(), targetPos.add(1.5, 0, 1.5), target.getYRot());
            return;
        }
        if (repathCooldown > 0) {
            repathCooldown--;
        }
        if (dist <= 2.5) {
            path = null;
            lookAtTarget(target);
            return;
        }
        if (!config.pathfindingEnabled) {
            // Legacy straight-line step (~4.3 blocks/s) at target height.
            Vec3 dir = targetPos.subtract(companion.position()).normalize().scale(0.22);
            Vec3 next = companion.position().add(dir.x, 0, dir.z);
            companion.setPos(next.x, targetPos.y, next.z);
            lookAtTarget(target);
            return;
        }
        followWithPath(target, targetPos, dist);
    }

    private void followWithPath(ServerPlayer target, Vec3 targetPos, double dist) {
        ServerLevel level = target.serverLevel();
        // Close with line of sight: walk straight, no search needed.
        if (dist < 3.5 && hasLineOfSight(level, targetPos)) {
            path = null;
            stepToward(targetPos, targetPos.y);
            lookAtTarget(target);
            return;
        }
        boolean goalMoved = pathGoal == null || pathGoal.distanceTo(targetPos) > 3.0;
        boolean exhausted = path == null || pathIndex >= path.size();
        if ((exhausted || goalMoved) && repathCooldown == 0) {
            repathCooldown = 15;
            path = Pathfinder.findPath(level, companion.position(), targetPos);
            pathIndex = 0;
            pathGoal = targetPos;
            if (path == null || path.isEmpty()) {
                path = null;
                noPathCount++;
                if (noPathCount >= 3 && dist > 6.0) {
                    // Repeatedly unable to reach: teleport fallback.
                    moveTo(level, targetPos.add(1.5, 0, 1.5), target.getYRot());
                }
                lookAtTarget(target);
                return;
            }
            noPathCount = 0;
        }
        if (path == null) {
            lookAtTarget(target);
            return;
        }
        // Advance past reached waypoints.
        while (pathIndex < path.size()) {
            Vec3 wp = path.get(pathIndex);
            double dx = wp.x - companion.position().x;
            double dz = wp.z - companion.position().z;
            if (dx * dx + dz * dz < 0.16 && Math.abs(wp.y - companion.position().y) < 1.2) {
                pathIndex++;
            } else {
                break;
            }
        }
        if (pathIndex >= path.size()) {
            path = null;
            lookAtTarget(target);
            return;
        }
        Vec3 wp = path.get(pathIndex);
        stepToward(wp, wp.y);
        faceMovement(wp);
        checkStuck(level, target, targetPos);
    }

    /** Moves horizontally at walk speed, easing y toward groundY. */
    private void stepToward(Vec3 dest, double groundY) {
        Vec3 pos = companion.position();
        double dx = dest.x - pos.x;
        double dz = dest.z - pos.z;
        double horiz = Math.hypot(dx, dz);
        double speed = 0.215; // ~4.3 blocks/s
        double nx = pos.x, nz = pos.z;
        if (horiz > 1e-4) {
            double step = Math.min(speed, horiz);
            nx += dx / horiz * step;
            nz += dz / horiz * step;
        }
        double dy = groundY - pos.y;
        double maxDy = dy > 0 ? 0.28 : 0.45; // step up gently, fall faster
        double ny = pos.y + Math.max(-maxDy, Math.min(maxDy, dy));
        companion.setPos(nx, ny, nz);
        companion.setDeltaMovement(nx - pos.x, ny - pos.y, nz - pos.z);
    }

    private void faceMovement(Vec3 dest) {
        Vec3 pos = companion.position();
        double dx = dest.x - pos.x;
        double dz = dest.z - pos.z;
        if (dx * dx + dz * dz < 1e-4) {
            return;
        }
        float desired = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float yaw = companion.getYRot();
        float diff = net.minecraft.util.Mth.wrapDegrees(desired - yaw);
        float turn = Math.max(-25.0f, Math.min(25.0f, diff));
        companion.setYRot(yaw + turn);
        companion.yBodyRot = companion.getYRot();
        companion.yHeadRot = companion.getYRot();
    }

    private void lookAtTarget(ServerPlayer target) {
        companion.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES,
                target.getEyePosition());
        companion.yBodyRot = companion.getYRot();
    }

    private boolean hasLineOfSight(ServerLevel level, Vec3 targetPos) {
        Vec3 from = companion.getEyePosition();
        Vec3 to = targetPos.add(0, 1.0, 0);
        net.minecraft.world.phys.BlockHitResult hit = level.clip(
                new net.minecraft.world.level.ClipContext(from, to,
                        net.minecraft.world.level.ClipContext.Block.COLLIDER,
                        net.minecraft.world.level.ClipContext.Fluid.NONE, companion));
        return hit.getType() == net.minecraft.world.phys.HitResult.Type.MISS;
    }

    /** If barely moving while following a path, repath; give up to teleport if far. */
    private void checkStuck(ServerLevel level, ServerPlayer target, Vec3 targetPos) {
        Vec3 pos = companion.position();
        if (lastPos != null && pos.distanceTo(lastPos) < 0.02) {
            stuckTicks++;
        } else {
            stuckTicks = 0;
        }
        lastPos = pos;
        if (stuckTicks >= 40) {
            stuckTicks = 0;
            path = null;
            repathCooldown = 0;
            noPathCount++;
            if (noPathCount >= 3 && pos.distanceTo(targetPos) > 6.0) {
                moveTo(level, targetPos.add(1.5, 0, 1.5), target.getYRot());
            }
        }
    }

    /**
     * Player-info BEFORE adding the entity: the tracker may emit the
     * add-entity packet during addFreshEntity, and if it reaches the
     * client before the player-info the spawn is discarded and never
     * resent (invisible companion). If the server refuses the entity,
     * undo the player-info.
     */
    private boolean addCompanion(MinecraftServer server, ServerLevel level) {
        broadcastPlayerInfo(server);
        if (!level.addFreshEntity(companion)) {
            server.getPlayerList().broadcastAll(
                    new ClientboundPlayerInfoRemovePacket(List.of(profileId)));
            companion = null;
            return false;
        }
        return true;
    }

    private void broadcastPlayerInfo(MinecraftServer server) {
        server.getPlayerList().broadcastAll(
                ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(List.of(companion)));
    }

    /** Players logging in while the companion is spawned need its player-info too. */
    public synchronized void onPlayerLoggedIn(ServerPlayer player) {
        if (isSpawned()) {
            player.connection.send(
                    ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(List.of(companion)));
        }
    }

    /**
     * Creates the companion with a dummy connection backed by a real
     * Netty channel (EmbeddedChannel). Without it, mods that sync data
     * to players (AppleSkin etc.) crash the server with an NPE on
     * connection.channel() == null.
     */
    private FakePlayer newCompanion(ServerLevel level) {
        FakePlayer player = new FakePlayer(level, profile());
        connection = new MuseConnection();
        player.connection = new MuseConnection.Listener(level.getServer(), connection, player);
        return player;
    }

    private GameProfile profile() {
        GameProfile profile = new GameProfile(profileId, name());
        SkinTexture.apply(profile, config);
        return profile;
    }

    private void moveTo(ServerLevel level, Vec3 pos, float yaw) {
        path = null;
        noPathCount = 0;
        if (companion.level() == level) {
            companion.setPos(pos.x, pos.y, pos.z);
            companion.setYRot(yaw);
        } else {
            companion.teleportTo(level, pos.x, pos.y, pos.z, Set.of(), yaw, 0.0f);
        }
    }
}
