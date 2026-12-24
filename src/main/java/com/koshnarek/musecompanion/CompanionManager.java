package com.koshnarek.musecompanion;

import com.mojang.authlib.GameProfile;
import com.mojang.logging.LogUtils;
import com.mojang.datafixers.util.Pair;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Equipable;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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
 * Inventory: the FakePlayer's real player inventory. It picks up
 * nearby item entities (pickup.enabled), can wear armor / hold items
 * visibly (equipment packets broadcast on every change), and drop
 * items. The inventory is snapshotted on despawn and restored on the
 * next spawn. With inventory.persist=true (default) the snapshot is
 * also saved as NBT to <world>/musecompanion-inventory.nbt on every
 * change, on despawn and on server stopping, and loaded back on
 * server start, so items (with enchantments, custom names and other
 * components) survive restarts. Despawn never drops items.
 *
 * Known limitations:
 * - Does not open doors, climb ladders, fight, or interact with blocks.
 * - Despawns on server restart; spawn it again when you play.
 */
public final class CompanionManager {
    private static final org.slf4j.Logger LOGGER = LogUtils.getLogger();

    private final CompanionConfig config;
    private final EventLog events;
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

    // Inventory snapshot kept across despawn/respawn (same server run).
    private java.util.List<ItemStack> savedItems;
    private java.util.List<ItemStack> savedArmor;
    private java.util.List<ItemStack> savedOffhand;
    private int savedSelected;
    private int pickupCooldown;
    private Path inventoryFile;

    public CompanionManager(CompanionConfig config, EventLog events) {
        this.config = config;
        this.events = events;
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
        restoreInventory();
        companion.setPos(pos.x, pos.y, pos.z);
        companion.setYRot(target.getYRot());
        companion.setInvulnerable(true);
        if (!addCompanion(server, level)) {
            return "error: server refused to add the entity";
        }
        broadcastEquipment(server);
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
        restoreInventory();
        companion.setPos(x, y, z);
        companion.setInvulnerable(true);
        if (!addCompanion(server, level)) {
            return "error: server refused to add the entity";
        }
        broadcastEquipment(server);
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
            savePersistedInventory(server);
            return "ok: already despawned";
        }
        snapshotInventory();
        savePersistedInventory(server);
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
        events.publish("companion_despawn", name(), null);
        return "ok: " + name() + " despawned";
    }

    /** Called every server tick (main thread). */
    public synchronized void tick(MinecraftServer server) {
        if (!isSpawned()) {
            return;
        }
        pickupNearby(server);
        if (followTargetName == null) {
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

    // ---- Inventory, equipment, pickup, drop ----

    private void snapshotInventory() {
        Inventory inv = companion.getInventory();
        savedItems = copyAll(inv.items);
        savedArmor = copyAll(inv.armor);
        savedOffhand = copyAll(inv.offhand);
        savedSelected = inv.selected;
    }

    private void restoreInventory() {
        if (savedItems == null) {
            return;
        }
        Inventory inv = companion.getInventory();
        copyInto(savedItems, inv.items);
        copyInto(savedArmor, inv.armor);
        copyInto(savedOffhand, inv.offhand);
        inv.selected = savedSelected;
    }

    // ---- Inventory persistence (NBT in the world folder) ----

    /**
     * Loads the persisted inventory snapshot from
     * <world>/musecompanion-inventory.nbt. Called once on server start,
     * before the bridge answers, so /inventory while despawned and the
     * first spawn already reflect the restored items. Missing file =
     * empty inventory; corrupt file or unknown item ids are logged and
     * skipped, never fatal.
     */
    public synchronized void loadPersistedInventory(MinecraftServer server) {
        inventoryFile = server.getWorldPath(LevelResource.ROOT)
                .resolve("musecompanion-inventory.nbt");
        if (!config.inventoryPersist || !Files.exists(inventoryFile)) {
            return;
        }
        try {
            CompoundTag root = NbtIo.readCompressed(inventoryFile, NbtAccounter.unlimitedHeap());
            HolderLookup.Provider registries = server.registryAccess();
            savedItems = emptySlots(36);
            savedArmor = emptySlots(4);
            savedOffhand = emptySlots(1);
            readSlots(root.getList("items", Tag.TAG_COMPOUND), savedItems, registries);
            readSlots(root.getList("armor", Tag.TAG_COMPOUND), savedArmor, registries);
            readSlots(root.getList("offhand", Tag.TAG_COMPOUND), savedOffhand, registries);
            savedSelected = Math.max(0, Math.min(8, root.getInt("selected")));
            LOGGER.info("[MuseCompanion] Restored companion inventory from {}",
                    inventoryFile.getFileName());
        } catch (Exception e) {
            LOGGER.warn("[MuseCompanion] Could not load {}, starting with empty inventory: {}",
                    inventoryFile, e.toString());
            savedItems = null;
            savedArmor = null;
            savedOffhand = null;
            savedSelected = 0;
        }
    }

    /**
     * Saves the current inventory (live if spawned, snapshot otherwise)
     * as NBT, atomically via temp file + rename. No-op when
     * inventory.persist=false or before the world path is known.
     */
    public synchronized void savePersistedInventory(MinecraftServer server) {
        if (!config.inventoryPersist || server == null) {
            return;
        }
        if (inventoryFile == null) {
            inventoryFile = server.getWorldPath(LevelResource.ROOT)
                    .resolve("musecompanion-inventory.nbt");
        }
        if (isSpawned()) {
            snapshotInventory();
        }
        if (savedItems == null) {
            return; // nothing ever held; do not create an empty file
        }
        try {
            HolderLookup.Provider registries = server.registryAccess();
            CompoundTag root = new CompoundTag();
            root.putInt("version", 1);
            root.putInt("selected", savedSelected);
            root.put("items", writeSlots(savedItems, registries));
            root.put("armor", writeSlots(savedArmor, registries));
            root.put("offhand", writeSlots(savedOffhand, registries));
            Path tmp = inventoryFile.resolveSibling(inventoryFile.getFileName() + ".tmp");
            NbtIo.writeCompressed(root, tmp);
            try {
                Files.move(tmp, inventoryFile,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(tmp, inventoryFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            LOGGER.warn("[MuseCompanion] Could not save {}: {}", inventoryFile, e.toString());
        }
    }

    private static java.util.List<ItemStack> emptySlots(int size) {
        java.util.List<ItemStack> out = new java.util.ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            out.add(ItemStack.EMPTY);
        }
        return out;
    }

    private static ListTag writeSlots(java.util.List<ItemStack> slots,
                                      HolderLookup.Provider registries) {
        ListTag list = new ListTag();
        if (slots == null) {
            return list;
        }
        for (int i = 0; i < slots.size(); i++) {
            ItemStack stack = slots.get(i);
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            CompoundTag entry = new CompoundTag();
            entry.putInt("slot", i);
            entry.put("item", stack.save(registries));
            list.add(entry);
        }
        return list;
    }

    private static void readSlots(ListTag list, java.util.List<ItemStack> slots,
                                  HolderLookup.Provider registries) {
        for (int i = 0; i < list.size(); i++) {
            CompoundTag entry = list.getCompound(i);
            int slot = entry.getInt("slot");
            if (slot < 0 || slot >= slots.size() || !entry.contains("item", Tag.TAG_COMPOUND)) {
                continue;
            }
            CompoundTag itemTag = entry.getCompound("item");
            ItemStack stack = ItemStack.parseOptional(registries, itemTag);
            if (stack.isEmpty()) {
                LOGGER.warn("[MuseCompanion] Skipping unknown persisted item '{}'",
                        itemTag.getString("id"));
                continue;
            }
            slots.set(slot, stack);
        }
    }

    private static java.util.List<ItemStack> copyAll(
            net.minecraft.core.NonNullList<ItemStack> list) {
        java.util.List<ItemStack> out = new java.util.ArrayList<>(list.size());
        for (ItemStack stack : list) {
            out.add(stack.copy());
        }
        return out;
    }

    private static void copyInto(java.util.List<ItemStack> from,
                                 net.minecraft.core.NonNullList<ItemStack> to) {
        for (int i = 0; i < Math.min(from.size(), to.size()); i++) {
            to.set(i, from.get(i).copy());
        }
    }

    /** Picks up item entities within ~1.5 blocks, like a player walking over them. */
    private void pickupNearby(MinecraftServer server) {
        if (!config.pickupEnabled) {
            return;
        }
        if (pickupCooldown > 0) {
            pickupCooldown--;
            return;
        }
        pickupCooldown = 4; // scan every 5 ticks
        ServerLevel level = companion.serverLevel();
        boolean pickedUp = false;
        AABB box = companion.getBoundingBox().inflate(2.0, 0.5, 2.0);
        for (ItemEntity entity : level.getEntitiesOfClass(ItemEntity.class, box)) {
            if (!entity.isAlive() || entity.hasPickUpDelay()) {
                continue;
            }
            if (entity.getOwner() != null && entity.getOwner() != companion
                    && entity.getAge() < 40) {
                // Thrown by someone else less than ~2s ago: give them a
                // grace period (they may want it back). After that it is
                // fair game — that is how players gift items to the
                // companion by throwing them at its feet.
                continue;
            }
            ItemStack stack = entity.getItem();
            if (stack.isEmpty()) {
                continue;
            }
            int before = stack.getCount();
            ItemStack toAdd = stack.copy();
            if (!companion.getInventory().add(toAdd)) {
                continue; // inventory full (or no room for this stack)
            }
            int taken = before - toAdd.getCount();
            if (taken <= 0) {
                continue;
            }
            companion.take(entity, taken);
            pickedUp = true;
            if (toAdd.isEmpty()) {
                entity.discard();
            } else {
                entity.setItem(toAdd);
            }
        }
        if (pickedUp) {
            savePersistedInventory(server);
        }
    }

    /** JSON: inventory slots, armor and hands. Works while despawned too (snapshot). */
    public synchronized String inventoryJson() {
        Inventory inv = isSpawned() ? companion.getInventory() : null;
        StringBuilder sb = new StringBuilder("{\"spawned\":").append(isSpawned());
        sb.append(",\"items\":[");
        boolean first = true;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = inv != null ? inv.items.get(i)
                    : (savedItems != null ? savedItems.get(i) : ItemStack.EMPTY);
            if (stack.isEmpty()) {
                continue;
            }
            if (!first) sb.append(',');
            first = false;
            sb.append(stackJson(i, stack));
        }
        sb.append("],\"armor\":{");
        String[] parts = {"feet", "legs", "chest", "head"};
        for (int i = 0; i < 4; i++) {
            if (i > 0) sb.append(',');
            ItemStack stack = inv != null ? inv.armor.get(i)
                    : (savedArmor != null ? savedArmor.get(i) : ItemStack.EMPTY);
            sb.append('"').append(parts[i]).append("\":")
                    .append(stack.isEmpty() ? "null" : stackJson(-1, stack));
        }
        ItemStack main = inv != null ? inv.getSelected()
                : (savedItems != null ? savedItems.get(savedSelected) : ItemStack.EMPTY);
        ItemStack off = inv != null ? inv.offhand.get(0)
                : (savedOffhand != null ? savedOffhand.get(0) : ItemStack.EMPTY);
        sb.append("},\"mainhand\":").append(main.isEmpty() ? "null" : stackJson(-1, main));
        sb.append(",\"offhand\":").append(off.isEmpty() ? "null" : stackJson(-1, off));
        sb.append(",\"selected\":").append(inv != null ? inv.selected : savedSelected);
        return sb.append('}').toString();
    }

    private static String stackJson(int slot, ItemStack stack) {
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        String name = stack.getHoverName().getString();
        return "{\"slot\":" + slot + ",\"item\":\"" + id + "\",\"count\":"
                + stack.getCount() + ",\"name\":\"" + jsonEscape(name) + "\"}";
    }

    private static String jsonEscape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }

    /**
     * Equips an inventory stack: armor/clothing goes to its equipment
     * slot (swapping the worn piece back), anything else is held in the
     * main hand. Argument is a slot index (0-35) or an item id
     * (exact "minecraft:diamond_helmet" or a unique substring).
     */
    public synchronized String equip(MinecraftServer server, String arg) {
        if (!isSpawned()) {
            return "error: companion is not spawned";
        }
        Inventory inv = companion.getInventory();
        int index = resolveSlot(inv, arg);
        if (index < 0) {
            return "error: no item matching '" + arg + "' in inventory";
        }
        ItemStack stack = inv.items.get(index);
        Equipable equipable = Equipable.get(stack);
        EquipmentSlot slot = equipable != null ? equipable.getEquipmentSlot() : null;
        if (slot != null && slot != EquipmentSlot.MAINHAND && slot != EquipmentSlot.OFFHAND) {
            ItemStack worn = companion.getItemBySlot(slot).copy();
            companion.setItemSlot(slot, stack.copy());
            inv.items.set(index, worn);
            broadcastEquipment(server);
            savePersistedInventory(server);
            return "ok: equipped " + itemId(stack) + " on " + partName(slot);
        }
        // Hold in main hand: swap into the selected hotbar slot.
        if (index != inv.selected) {
            ItemStack held = inv.items.get(inv.selected).copy();
            inv.items.set(inv.selected, stack.copy());
            inv.items.set(index, held);
        }
        broadcastEquipment(server);
        savePersistedInventory(server);
        return "ok: holding " + itemId(inv.getSelected()) + " in mainhand";
    }

    /** Moves an equipped piece back to the inventory (drops it if full). */
    public synchronized String unequip(MinecraftServer server, String part) {
        if (!isSpawned()) {
            return "error: companion is not spawned";
        }
        EquipmentSlot slot = slotForPart(part);
        if (slot == null) {
            return "error: unknown part '" + part
                    + "' (helmet|chest|legs|feet|mainhand|offhand)";
        }
        ItemStack stack = companion.getItemBySlot(slot).copy();
        if (stack.isEmpty()) {
            return "error: nothing equipped on " + partName(slot);
        }
        companion.setItemSlot(slot, ItemStack.EMPTY);
        ItemStack rest = stack.copy();
        if (!companion.getInventory().add(rest) || !rest.isEmpty()) {
            dropStack(rest);
        }
        broadcastEquipment(server);
        savePersistedInventory(server);
        return "ok: unequipped " + itemId(stack) + " from " + partName(slot);
    }

    /** Drops count items (default: whole stack) from an inventory slot or equipped part. */
    public synchronized String drop(MinecraftServer server, String arg, int count) {
        if (!isSpawned()) {
            return "error: companion is not spawned";
        }
        EquipmentSlot slot = slotForPart(arg);
        ItemStack stack;
        if (slot != null) {
            stack = companion.getItemBySlot(slot);
            if (stack.isEmpty()) {
                return "error: nothing equipped on " + partName(slot);
            }
            int n = count > 0 ? Math.min(count, stack.getCount()) : stack.getCount();
            ItemStack dropped = stack.split(n);
            companion.setItemSlot(slot, stack);
            dropStack(dropped);
            broadcastEquipment(server);
            savePersistedInventory(server);
            return "ok: dropped " + n + "x " + itemId(dropped);
        }
        Inventory inv = companion.getInventory();
        int index = resolveSlot(inv, arg);
        if (index < 0) {
            return "error: no item matching '" + arg + "' in inventory";
        }
        stack = inv.items.get(index);
        int n = count > 0 ? Math.min(count, stack.getCount()) : stack.getCount();
        ItemStack dropped = stack.split(n);
        if (stack.isEmpty()) {
            inv.items.set(index, ItemStack.EMPTY);
        }
        dropStack(dropped);
        broadcastEquipment(server);
        savePersistedInventory(server);
        return "ok: dropped " + n + "x " + itemId(dropped);
    }

    private void dropStack(ItemStack stack) {
        if (stack.isEmpty()) {
            return;
        }
        Vec3 look = companion.getLookAngle();
        Vec3 pos = companion.position().add(look.x * 0.8, 0.5, look.z * 0.8);
        ItemEntity entity = new ItemEntity(companion.serverLevel(),
                pos.x, pos.y, pos.z, stack.copy());
        entity.setDeltaMovement(look.x * 0.25, 0.2, look.z * 0.25);
        entity.setPickUpDelay(40); // don't instantly re-pick our own drop
        entity.setThrower(companion);
        companion.serverLevel().addFreshEntity(entity);
    }

    private int resolveSlot(Inventory inv, String arg) {
        if (arg == null || arg.isBlank()) {
            return -1;
        }
        String a = arg.strip().toLowerCase(java.util.Locale.ROOT);
        try {
            int index = Integer.parseInt(a);
            return index >= 0 && index < 36 && !inv.items.get(index).isEmpty()
                    ? index : -1;
        } catch (NumberFormatException notANumber) {
            // fall through to item-id matching
        }
        int substringMatch = -1;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = inv.items.get(i);
            if (stack.isEmpty()) {
                continue;
            }
            String id = itemId(stack);
            if (id.equals(a) || id.equals("minecraft:" + a)) {
                return i;
            }
            if (substringMatch < 0 && id.contains(a)) {
                substringMatch = i;
            }
        }
        return substringMatch;
    }

    private static String itemId(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    private static EquipmentSlot slotForPart(String part) {
        if (part == null) {
            return null;
        }
        return switch (part.strip().toLowerCase(java.util.Locale.ROOT)) {
            case "helmet", "head" -> EquipmentSlot.HEAD;
            case "chest", "chestplate" -> EquipmentSlot.CHEST;
            case "legs", "leggings" -> EquipmentSlot.LEGS;
            case "feet", "boots" -> EquipmentSlot.FEET;
            case "mainhand", "hand" -> EquipmentSlot.MAINHAND;
            case "offhand" -> EquipmentSlot.OFFHAND;
            default -> null;
        };
    }

    private static String partName(EquipmentSlot slot) {
        return switch (slot) {
            case HEAD -> "helmet";
            case CHEST -> "chest";
            case LEGS -> "legs";
            case FEET -> "feet";
            case MAINHAND -> "mainhand";
            case OFFHAND -> "offhand";
            default -> slot.getName();
        };
    }

    /** Sends current equipment to every online player so clothing renders. */
    private void broadcastEquipment(MinecraftServer server) {
        if (server == null || !isSpawned()) {
            return;
        }
        java.util.List<Pair<EquipmentSlot, ItemStack>> equipment = new java.util.ArrayList<>();
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            if (slot == EquipmentSlot.BODY) {
                continue;
            }
            equipment.add(Pair.of(slot, companion.getItemBySlot(slot).copy()));
        }
        server.getPlayerList().broadcastAll(
                new ClientboundSetEquipmentPacket(companion.getId(), equipment));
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
        events.publish("companion_spawn", name(), null);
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
            java.util.List<Pair<EquipmentSlot, ItemStack>> equipment = new java.util.ArrayList<>();
            for (EquipmentSlot slot : EquipmentSlot.values()) {
                if (slot != EquipmentSlot.BODY) {
                    equipment.add(Pair.of(slot, companion.getItemBySlot(slot).copy()));
                }
            }
            player.connection.send(
                    new ClientboundSetEquipmentPacket(companion.getId(), equipment));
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
