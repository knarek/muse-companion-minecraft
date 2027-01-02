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
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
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

    // What the companion is doing (one action at a time) and the walking state it uses.
    private final ActionManager<CompanionContext> actions;
    // Last player of a successful spawn/follow; used when config owner is empty.
    private String derivedOwner;
    private final Navigator navigator = new Navigator();
    private final ContainerTheatre containerTheatre = new ContainerTheatre();
    private final PerceptionTracker perception;
    private net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> perceptionLevel;
    private int perceptionTicks;

    // Inventory snapshot kept across despawn/respawn (same server run).
    private java.util.List<ItemStack> savedItems;
    private java.util.List<ItemStack> savedArmor;
    private java.util.List<ItemStack> savedOffhand;
    private int savedSelected;
    private int pickupCooldown;
    private Path inventoryFile;

    public CompanionManager(CompanionConfig config, EventLog events) {
        this.config = config;
        this.perception = new PerceptionTracker(config.perceptionRadius, config.maxTracked,
                config.perceptionCategories);
        this.events = events;
        this.profileId = UUID.nameUUIDFromBytes(
                ("OfflinePlayer:" + config.companionName).getBytes(StandardCharsets.UTF_8));
        this.actions = new ActionManager<>(
                (type, player, data) -> events.publish(type, player, null, data),
                this::name, config.actionTimeoutSeconds * 20);
        this.actions.onError((what, error) ->
                LOGGER.error("[MuseCompanion] action failed unexpectedly: {}", what, error));
    }

    public String name() {
        return config.companionName;
    }

    public synchronized boolean isSpawned() {
        return companion != null && !companion.isRemoved();
    }

    public synchronized String status(MinecraftServer server) {
        if (!isSpawned()) {
            return "despawned" + StatusFormat.suffix("despawned", 0, ownerName(), ModVersion.get(), "");
        }
        Vec3 p = companion.position();
        return String.format("spawned dim=%s pos=%.1f,%.1f,%.1f follow=%s",
                companion.level().dimension().location(), p.x, p.y, p.z,
                followTarget() == null ? "-" : followTarget())
                + StatusFormat.suffix(actions.mode(), actions.currentId(), ownerName(),
                        ModVersion.get(), actions.describe());
    }

    /** GET /status?format=json */
    public synchronized String statusJson(MinecraftServer server) {
        if (!isSpawned()) {
            return StatusFormat.json("despawned", 0, ownerName(), ModVersion.get(),
                    features(), null, null, null);
        }
        Vec3 p = companion.position();
        return StatusFormat.json(actions.mode(), actions.currentId(), ownerName(), ModVersion.get(),
                features(), companion.level().dimension().location().toString(),
                new double[] {p.x, p.y, p.z}, followTarget(),
                actions.current() instanceof GotoAction g
                        ? new double[] {g.target().x, g.target().y, g.target().z} : null);
    }

    /** The mod version, from the build (or "unknown"). */
    public String version() {
        return ModVersion.get();
    }

    /** What this build can do; each new capability adds its name. */
    public List<String> features() {
        List<String> f = new ArrayList<>(List.of("events", "follow", "inventory", "actions", "goto", "stay", "sit"));
        if (config.perceptionEnabled) f.add("perception");
        if (config.blocksEnabled) f.addAll(List.of("blocks", "mine", "place", "interact", "container", "look", "scan"));
        if (config.pathfindingEnabled) {
            f.add("pathfinding");
        }
        if (config.actionsEnabled) {
            f.add("attack");
            f.add("use");
            f.add("shoot");
        }
        return f;
    }

    /** Configured owner, else the last player spawned near / told to follow; null if none. */
    public synchronized String ownerName() {
        return !config.owner.isEmpty() ? config.owner : derivedOwner;
    }

    public synchronized boolean isOwner(ServerPlayer player) {
        String owner = ownerName();
        return owner != null && owner.equalsIgnoreCase(player.getGameProfile().getName());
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
            startFollow(server, playerName);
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
        startFollow(server, playerName);
        scanPerception();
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
        scanPerception();
        return "ok: " + name() + " spawned at " + x + "," + y + "," + z;
    }

    public synchronized String follow(MinecraftServer server, String playerName) {
        if (!isSpawned()) {
            return spawn(server, playerName);
        }
        if (server.getPlayerList().getPlayerByName(playerName) == null) {
            return "error: player '" + playerName + "' is not online";
        }
        startFollow(server, playerName);
        return "ok: " + name() + " following " + playerName;
    }

    /** The player being followed, or null when not following anyone. */
    private String followTarget() {
        return actions.current() instanceof FollowAction f ? f.target() : null;
    }

    private void startFollow(MinecraftServer server, String playerName) {
        derivedOwner = playerName;
        if (actions.current() instanceof FollowAction f) {
            f.retarget(playerName);
        } else {
            actions.start(new FollowAction(playerName), new CompanionContext(this, server));
        }
    }

    // ---- Used by actions, through CompanionContext ----

    FakePlayer entity() {
        return companion;
    }

    CompanionConfig config() {
        return config;
    }

    Navigator navigator() {
        return navigator;
    }

    /**
     * POST /attack?target=...: walk to the target and hit it until it dies.
     * Everything that can be refused is refused before the current action is
     * touched (a rejected command changes nothing).
     */
    public synchronized String attack(MinecraftServer server, String rawTarget) {
        if (!config.actionsEnabled) {
            return "error: actions are disabled (actions.enabled=false)";
        }
        if (!isSpawned()) {
            return "error: companion is not spawned";
        }
        TargetSpec spec;
        try {
            spec = TargetSpec.parse(rawTarget);
        } catch (IllegalArgumentException e) {
            return "error: " + e.getMessage();
        }
        Targets.Found found = Targets.resolve(this, server, companion, spec);
        if (found.error() != null) {
            return "error: " + found.error();
        }
        long id = actions.start(new AttackAction(found.entity(), found.label()),
                new CompanionContext(this, server));
        return "ok: started attack id=" + id;
    }

    /** Items that must be held down to work (bow, shield, spyglass) last longer than this. */
    private static final int HOLD_TO_USE_TICKS = 1200;

    /**
     * POST /use: right click with the main-hand item (eat, drink, throw...).
     * The cheap checks happen here, before the current action is touched;
     * whether the item has any use at all is only known once it is tried, in
     * the action (then it fails with reason cannot_use).
     */
    public synchronized String use(MinecraftServer server) {
        if (!config.actionsEnabled) {
            return "error: actions are disabled (actions.enabled=false)";
        }
        if (!isSpawned()) {
            return "error: companion is not spawned";
        }
        ItemStack stack = companion.getMainHandItem();
        if (stack.isEmpty()) {
            return "error: nothing in the main hand (equip something first)";
        }
        String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        if (companion.getCooldowns().isOnCooldown(stack.getItem())) {
            return "error: " + itemId + " is on cooldown";
        }
        if (stack.getUseDuration(companion) >= HOLD_TO_USE_TICKS) {
            return "error: " + itemId + " has to be held to be used (use shoot for a bow)";
        }
        long id = actions.start(new UseItemAction(itemId), new CompanionContext(this, server));
        return "ok: started use id=" + id;
    }

    /**
     * POST /shoot?target=...: draw the bow in the main hand and release one
     * arrow at the target. Everything that can be refused is refused here,
     * before the current action is touched.
     */
    public synchronized String shoot(MinecraftServer server, String rawTarget) {
        if (!config.actionsEnabled) {
            return "error: actions are disabled (actions.enabled=false)";
        }
        if (!isSpawned()) {
            return "error: companion is not spawned";
        }
        ItemStack bow = companion.getMainHandItem();
        if (!(bow.getItem() instanceof BowItem)) {
            return "error: hold a bow in the main hand (crossbows are not supported yet)";
        }
        if (companion.getCooldowns().isOnCooldown(bow.getItem())) {
            return "error: the bow is on cooldown";
        }
        if (!companion.hasInfiniteMaterials() && companion.getProjectile(bow).isEmpty()) {
            return "error: no arrows in the inventory";
        }
        TargetSpec spec;
        try {
            spec = TargetSpec.parse(rawTarget);
        } catch (IllegalArgumentException e) {
            return "error: " + e.getMessage();
        }
        Targets.Found found = Targets.resolve(this, server, companion, spec);
        if (found.error() != null) {
            return "error: " + found.error();
        }
        String problem = ShootAction.problem(companion, found.entity());
        if (problem != null) {
            return "error: " + problem;
        }
        long id = actions.start(new ShootAction(found.entity(), found.label()),
                new CompanionContext(this, server));
        return "ok: started shoot id=" + id;
    }

    void blockInventoryChanged(MinecraftServer server) {
        savePersistedInventory(server);
        broadcastEquipment(server);
    }

    /** Start a block action only after validating the request. */
    public synchronized String blockAction(MinecraftServer server, String op,
            net.minecraft.core.BlockPos pos, String item) {
        if (!config.blocksEnabled) return "error: blocks disabled";
        if (!isSpawned()) return "error: companion is not spawned";
        if (pos == null || !BlockAccess.reachable(companion, pos)) return "error: block out of reach or not loaded";
        var level = companion.serverLevel();
        if (!level.mayInteract(companion, pos)) return "error: interaction denied";
        var state = level.getBlockState(pos);
        int slot = 0;
        ItemStack stack = ItemStack.EMPTY;
        if (op.equals("mine") && (state.isAir() || state.getDestroySpeed(level, pos) < 0
                || config.blockedMiningTypes.contains(BlockAccess.id(state)))) return "error: protected or unbreakable block";
        if (!op.equals("place") && BlockAccess.hit(companion, pos) == null) return "error: block not visible";
        if (op.equals("place")) {
            slot = resolveSlot(companion.getInventory(), item);
            if (slot < 0) return "error: no matching item in inventory";
            stack = companion.getInventory().getItem(slot);
            if (!(stack.getItem() instanceof net.minecraft.world.item.BlockItem)) return "error: item is not a block";
            if (!state.canBeReplaced()) return "error: destination is occupied";
        }
        long id = actions.start(new BlockAction(op, pos, slot, stack), new CompanionContext(this, server));
        return "ok: started " + op + " id=" + id;
    }

    /** Read loaded block states only; never request a chunk. */
    public synchronized String scanJson(net.minecraft.core.BlockPos requested, int radius, boolean explicit) {
        if (!config.blocksEnabled) return "error: blocks disabled";
        if (!isSpawned()) return "error: companion is not spawned";
        if (!TerrainGrid.validRadius(radius, config.scanMaxRadius)) {
            return "error: scan radius must be between 0 and " + config.scanMaxRadius;
        }
        var feet = companion.blockPosition();
        if (explicit && requested == null) return "error: invalid coordinates";
        var center = explicit ? requested : feet;
        var origin = new TerrainGrid.Cell(center.getX(), center.getY(), center.getZ());
        var player = new TerrainGrid.Cell(feet.getX(), feet.getY(), feet.getZ());
        if (!TerrainGrid.local(origin, player)) return "error: scan center farther than 16 blocks";
        var level = companion.serverLevel();
        return TerrainGrid.render(origin, player, radius, cell -> {
            var pos = new net.minecraft.core.BlockPos(cell.x(), cell.y(), cell.z());
            if (!level.isInWorldBounds(pos) || !level.hasChunkAt(pos)) return null;
            var state = level.getBlockState(pos);
            return state.isAir() ? "minecraft:air" : BlockAccess.id(state);
        });
    }

    public synchronized String blockJson(net.minecraft.core.BlockPos pos) {
        if (!config.blocksEnabled) return "error: blocks disabled";
        if (!isSpawned()) return "error: companion is not spawned";
        return pos == null ? "error: invalid coordinates" : BlockAccess.describe(companion, pos);
    }

    public synchronized String lookJson() {
        if (!config.blocksEnabled) return "error: blocks disabled";
        if (!isSpawned()) return "error: companion is not spawned";
        return BlockAccess.look(companion);
    }

    public synchronized String containerJson(net.minecraft.core.BlockPos pos) {
        if (!config.blocksEnabled) return "error: blocks disabled";
        if (!isSpawned()) return "error: companion is not spawned";
        var container = pos == null ? null : BlockAccess.container(companion, pos);
        return container == null ? "error: container unavailable" : BlockAccess.containerJson(container);
    }

    /** Transfer on the server thread, merging matching stacks before using empty slots. */
    public synchronized String containerMove(MinecraftServer server, boolean take,
            net.minecraft.core.BlockPos pos, String arg, int count) {
        if (!config.blocksEnabled) return "error: blocks disabled";
        if (!isSpawned()) return "error: companion is not spawned";
        var container = pos == null ? null : BlockAccess.container(companion, pos);
        if (container == null) return "error: container unavailable";
        var inv = companion.getInventory();
        int slot;
        if (take) {
            try { slot = Integer.parseInt(arg); } catch (RuntimeException e) { return "error: invalid container slot"; }
            if (slot < 0 || slot >= container.getContainerSize()) return "error: invalid container slot";
        } else {
            slot = resolveSlot(inv, arg);
            if (slot < 0) return "error: no matching item in inventory";
        }
        net.minecraft.world.Container from = take ? container : inv;
        net.minecraft.world.Container to = take ? inv : container;
        ItemStack source = from.getItem(slot);
        if (source.isEmpty() || !from.canTakeItem(to, slot, source)) return "error: empty or unavailable slot";
        if (count < 0) return "error: invalid count";
        int requested = count > 0 ? Math.min(count, source.getCount()) : source.getCount();
        int size = take ? 36 : to.getContainerSize();
        var slots = new StackTransferPlan.Slot[size];
        for (int i = 0; i < size; i++) {
            ItemStack dest = to.getItem(i);
            slots[i] = new StackTransferPlan.Slot(dest.getCount(),
                    Math.min(to.getMaxStackSize(), source.getMaxStackSize()),
                    ItemStack.isSameItemSameComponents(dest, source), to.canPlaceItem(i, source));
        }
        int[] amounts = StackTransferPlan.plan(requested, slots);
        int moved = java.util.Arrays.stream(amounts).sum();
        if (moved == 0) return "error: destination full";
        var opened = config.containerTheatre
                ? containerTheatre.open(companion.serverLevel(), pos, companion)
                : java.util.List.<ContainerTheatre.Ticket>of();
        try {
            for (int i = 0; i < size; i++) {
                if (amounts[i] == 0) continue;
                to.setItem(i, source.copyWithCount(slots[i].count() + amounts[i]));
            }
            from.removeItem(slot, moved);
            from.setChanged();
            to.setChanged();
            savePersistedInventory(server);
            broadcastEquipment(server);
        } finally {
            containerTheatre.finish(opened, config.containerTheatreTicks);
        }
        return "ok: moved " + moved;
    }

    /** Validate before replacing the current action. */
    public synchronized String goTo(MinecraftServer server, double x, double y, double z) {
        if (!isSpawned()) return "error: companion is not spawned";
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || Math.abs(x) >= 29999984 || Math.abs(z) >= 29999984
                || y < companion.serverLevel().getMinBuildHeight()
                || y >= companion.serverLevel().getMaxBuildHeight()) {
            return "error: invalid destination";
        }
        Vec3 goal = new Vec3(x, y, z);
        if (!companion.serverLevel().getWorldBorder().isWithinBounds(
                net.minecraft.core.BlockPos.containing(goal))) return "error: destination outside world border";
        long id = actions.start(new GotoAction(goal), new CompanionContext(this, server));
        return "ok: started goto id=" + id;
    }

    public synchronized String stay(MinecraftServer server) {
        if (!isSpawned()) return "error: companion is not spawned";
        actions.start(new PositionMode(false), new CompanionContext(this, server));
        return "ok: staying";
    }

    public synchronized String sit(MinecraftServer server) {
        if (!isSpawned()) return "error: companion is not spawned";
        if (!(actions.current() instanceof PositionMode m && m.type().equals("sit"))) {
            actions.start(new PositionMode(true), new CompanionContext(this, server));
        }
        return "ok: sitting";
    }

    public synchronized String stand(MinecraftServer server) {
        if (!isSpawned()) return "error: companion is not spawned";
        if (actions.current() instanceof PositionMode m && m.type().equals("sit")) {
            actions.stop(new CompanionContext(this, server));
        }
        return "ok: standing";
    }

    /** Cancels whatever the companion is doing; it stays where it is. */
    public synchronized String stop(MinecraftServer server) {
        actions.stop(new CompanionContext(this, server));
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
        containerTheatre.closeAll();
        if (!isSpawned()) {
            actions.despawn(new CompanionContext(this, server));
            companion = null;
            savePersistedInventory(server);
            return "ok: already despawned";
        }
        actions.despawn(new CompanionContext(this, server));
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
        perception.clear();
        perceptionTypes.clear();
        perceptionLevel = null;
        events.publish("companion_despawn", name(), null);
        return "ok: " + name() + " despawned";
    }

    /** Called every server tick (main thread). */
    public synchronized void tick(MinecraftServer server) {
        containerTheatre.tick();
        if (!isSpawned()) {
            return;
        }
        if (config.perceptionEnabled && ++perceptionTicks >= 10) {
            perceptionTicks = 0;
            scanPerception();
        }
        pickupNearby(server);
        if (companion instanceof CompanionPlayer body) {
            body.tickPassive(); // attack cooldown, held-item attributes, item cooldowns
        }
        actions.tick(new CompanionContext(this, server));
    }

    /** Main-thread scan; the tracker retains only UUIDs and distances. */
    private void scanPerception() {
        if (!config.perceptionEnabled || !isSpawned()) return;
        var level = companion.serverLevel();
        if (perceptionLevel != null && !perceptionLevel.equals(level.dimension())) {
            for (var old : perception.current()) publishGone(old, "dimension_change");
            perception.clear();
        }
        perceptionLevel = level.dimension();
        var entities = level.getEntities(companion,
                companion.getBoundingBox().inflate(config.perceptionRadius + 4),
                e -> e.isAlive() && !(e instanceof net.minecraft.world.entity.projectile.Projectile)
                        && !(e instanceof net.minecraft.world.entity.ExperienceOrb)
                        && !(e instanceof net.neoforged.neoforge.common.util.FakePlayer)
                        && !(e instanceof ServerPlayer p && p.isSpectator()));
        var observed = new java.util.ArrayList<PerceptionTracker.Seen>();
        var byId = new java.util.HashMap<UUID, net.minecraft.world.entity.Entity>();
        for (var e : entities) {
            String category = EntityKinds.category(e);
            String type = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE
                    .getKey(e.getType()).toString();
            if (!config.perceptionCategories.contains(category) || config.perceptionIgnoreTypes.contains(type)) continue;
            double distance = companion.distanceTo(e);
            if (distance > config.perceptionRadius + 4) continue;
            observed.add(new PerceptionTracker.Seen(e.getUUID(), category, distance));
            byId.put(e.getUUID(), e);
        }
        var edges = perception.update(observed, id -> {
            var e = level.getEntity(id);
            if (e instanceof net.minecraft.world.entity.LivingEntity living && living.isDeadOrDying()) return "died";
            if (e == null || e.isRemoved()) return "removed";
            return companion.distanceTo(e) > config.perceptionRadius + 4 ? "out_of_range" : "removed";
        });
        for (var edge : edges) {
            if (edge.near()) {
                var e = byId.get(edge.seen().id());
                if (e != null) events.publish("entity_near", name(), null, perceptionData(e, edge.seen()));
            } else {
                publishGone(edge.seen(), edge.reason());
            }
        }
    }

    private void publishGone(PerceptionTracker.Seen old, String reason) {
        String type = oldEntityType(old);
        perceptionTypes.remove(old.id());
        events.publish("entity_gone", name(), null, new JsonObj()
                .put("uuid", old.id().toString()).put("entity", type)
                .put("category", old.category()).put("reason", reason));
    }

    private String oldEntityType(PerceptionTracker.Seen old) {
        // Entity type is stable across normal lifetime; cache it for removed entities.
        return perceptionTypes.getOrDefault(old.id(), "minecraft:unknown");
    }

    private final java.util.Map<UUID, String> perceptionTypes = new java.util.HashMap<>();

    private JsonObj perceptionData(net.minecraft.world.entity.Entity e, PerceptionTracker.Seen seen) {
        String type = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString();
        perceptionTypes.put(e.getUUID(), type);
        String raw = e instanceof ServerPlayer p ? p.getGameProfile().getName()
                : e.hasCustomName() ? e.getCustomName().getString() : null;
        String clean = raw == null ? null : raw.replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}]", "");
        if (clean != null && clean.codePointCount(0, clean.length()) > 32) {
            clean = clean.substring(0, clean.offsetByCodePoints(0, 32));
        }
        boolean player = e instanceof ServerPlayer;
        boolean protectedEntity = config.protectedTypes.contains(type)
                || e instanceof net.minecraft.world.entity.TamableAnimal pet && pet.isTame();
        JsonObj data = new JsonObj().put("uuid", e.getUUID().toString()).put("entity", type)
                .put("category", seen.category()).put("name", clean)
                .put("distance", Math.round(seen.distance() * 10) / 10.0);
        if (!player || config.includePlayerCoords) {
            var pos = e.blockPosition();
            data.put("x", pos.getX()).put("y", pos.getY()).put("z", pos.getZ());
        }
        if (e instanceof net.minecraft.world.entity.LivingEntity living) {
            data.put("health", living.getHealth()).put("max_health", living.getMaxHealth());
        }
        return data.put("los", companion.hasLineOfSight(e))
                .put("owner", player && isOwner((ServerPlayer) e)).put("protected", protectedEntity);
    }

    /** Snapshot and transitions share the server thread and event sequence. */
    public synchronized String nearbyJson(String category) {
        var entries = new java.util.ArrayList<String>();
        if (config.perceptionEnabled && isSpawned()) {
            for (var seen : perception.current()) {
                if (category != null && !category.equals(seen.category())) continue;
                var e = companion.serverLevel().getEntity(seen.id());
                if (e == null || !e.isAlive()) continue;
                var fresh = new PerceptionTracker.Seen(seen.id(), seen.category(), companion.distanceTo(e));
                entries.add(perceptionData(e, fresh).build());
            }
        }
        return new JsonObj().put("as_of", events.latestId()).put("radius", config.perceptionRadius)
                .putRaw("entities", "[" + String.join(",", entries) + "]").build();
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
        perception.clear();
        perceptionTypes.clear();
        perceptionLevel = null;
        perceptionTicks = 0;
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
        FakePlayer player = new CompanionPlayer(level, profile());
        connection = new MuseConnection();
        player.connection = new MuseConnection.Listener(level.getServer(), connection, player);
        return player;
    }

    private GameProfile profile() {
        GameProfile profile = new GameProfile(profileId, name());
        SkinTexture.apply(profile, config);
        return profile;
    }

    void moveTo(ServerLevel level, Vec3 pos, float yaw) {
        navigator.onTeleport();
        if (companion.level() == level) {
            companion.setPos(pos.x, pos.y, pos.z);
            companion.setYRot(yaw);
        } else {
            companion.teleportTo(level, pos.x, pos.y, pos.z, Set.of(), yaw, 0.0f);
        }
    }
}
