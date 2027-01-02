package com.koshnarek.musecompanion;

import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

/**
 * Configuration in config/musecompanion.properties, created on first run
 * with a random bridge token:
 *
 *   token            bridge token (generated if empty; keep it secret)
 *   port             bridge port on 127.0.0.1 (default 25580)
 *   companion.name   in-game name of the companion (default "Muse";
 *                    1-16 chars of [A-Za-z0-9_], like a player name)
 *   skin.value       optional Mojang-signed "textures" property value
 *   skin.signature   optional signature for skin.value (both or neither;
 *                    empty = default Minecraft skin)
 *   pathfinding.enabled  A* pathfinding when following (default true;
 *                    false = legacy straight-line following)
 *   pickup.enabled   pick up nearby item entities (default true)
 *   inventory.persist  save inventory to <world>/musecompanion-inventory.nbt
 *                    so it survives server restarts (default true;
 *                    false = memory only, lost on restart)
 *   owner            player name the companion belongs to (optional; same
 *                    rules as companion.name). Empty = the last player the
 *                    companion was spawned near or told to follow.
 *   actions.timeout-seconds  longest a finite action (goto, attack...)
 *                    may run before it fails with reason "timeout"
 *                    (default 120; 1-3600)
 *   actions.enabled  master switch for attack (and the other combat/use
 *                    actions that follow); false = those commands answer
 *                    an error (default true)
 *   actions.allow-attack-owner    may attack its own owner (default false)
 *   actions.allow-attack-players  may attack players at all (default false)
 *   actions.target-radius  how far to look for a target given by entity
 *                    type or "nearest-hostile" (default 16; 1-64)
 *   actions.protected-types  comma-separated entity types that are never
 *                    attacked even when asked for by type (default: villagers,
 *                    golems, pets and mounts). Tamed pets are always spared.
 *   actions.skip-creepers  nearest-hostile skips creepers, whose explosions
 *                    break blocks (default true); asking for
 *                    minecraft:creeper by type still works
 */
public final class CompanionConfig {
    public final String token;
    public final int port;
    public final String companionName;
    public final String skinValue;
    public final String skinSignature;
    public final boolean pathfindingEnabled;
    public final boolean pickupEnabled;
    public final boolean inventoryPersist;
    public final int actionTimeoutSeconds;
    /** Empty when not configured (the manager then derives the owner). */
    public final String owner;
    public final boolean actionsEnabled;
    public final boolean allowAttackOwner;
    public final boolean allowAttackPlayers;
    public final int targetRadius;
    public final Set<String> protectedTypes;
    public final boolean skipCreepers;
    public final boolean gotoAllowTeleport;
    public final boolean blocksEnabled;
    public final int scanMaxRadius, containerTheatreTicks;
    public final boolean containerTheatre;
    public final Set<String> blockedMiningTypes;
    public final boolean perceptionEnabled, includePlayerCoords;
    public final int perceptionRadius, maxTracked;
    public final Set<String> perceptionCategories, perceptionIgnoreTypes;

    private static final String DEFAULT_PROTECTED_TYPES = String.join(",",
            "minecraft:villager", "minecraft:wandering_trader", "minecraft:iron_golem",
            "minecraft:snow_golem", "minecraft:allay", "minecraft:cat", "minecraft:wolf",
            "minecraft:parrot", "minecraft:horse", "minecraft:donkey", "minecraft:mule");

    private CompanionConfig(String token, int port, String companionName,
                            String skinValue, String skinSignature,
                            boolean pathfindingEnabled, boolean pickupEnabled,
                            boolean inventoryPersist, int actionTimeoutSeconds,
                            String owner, boolean actionsEnabled, boolean allowAttackOwner,
                            boolean allowAttackPlayers, int targetRadius,
                            Set<String> protectedTypes, boolean skipCreepers,
                            boolean perceptionEnabled, int perceptionRadius, int maxTracked,
                            Set<String> perceptionCategories, Set<String> perceptionIgnoreTypes,
                            boolean includePlayerCoords, boolean gotoAllowTeleport,
                            boolean blocksEnabled, Set<String> blockedMiningTypes, int scanMaxRadius,
                            boolean containerTheatre, int containerTheatreTicks) {
        this.token = token;
        this.port = port;
        this.companionName = companionName;
        this.skinValue = skinValue;
        this.skinSignature = skinSignature;
        this.pathfindingEnabled = pathfindingEnabled;
        this.pickupEnabled = pickupEnabled;
        this.inventoryPersist = inventoryPersist;
        this.actionTimeoutSeconds = actionTimeoutSeconds;
        this.owner = owner;
        this.actionsEnabled = actionsEnabled;
        this.allowAttackOwner = allowAttackOwner;
        this.allowAttackPlayers = allowAttackPlayers;
        this.targetRadius = targetRadius;
        this.protectedTypes = protectedTypes;
        this.skipCreepers = skipCreepers;
        this.perceptionEnabled = perceptionEnabled;
        this.perceptionRadius = perceptionRadius;
        this.maxTracked = maxTracked;
        this.perceptionCategories = perceptionCategories;
        this.perceptionIgnoreTypes = perceptionIgnoreTypes;
        this.includePlayerCoords = includePlayerCoords;
        this.gotoAllowTeleport = gotoAllowTeleport;
        this.blocksEnabled = blocksEnabled;
        this.blockedMiningTypes = blockedMiningTypes;
        this.scanMaxRadius = scanMaxRadius;
        this.containerTheatre = containerTheatre;
        this.containerTheatreTicks = containerTheatreTicks;
    }

    public static CompanionConfig load(Logger log) throws IOException {
        Path file = FMLPaths.CONFIGDIR.get().resolve("musecompanion.properties");
        Properties props = new Properties();
        if (Files.exists(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                props.load(in);
            }
        }
        String token = props.getProperty("token", "").strip();
        if (token.isEmpty()) {
            token = UUID.randomUUID().toString().replace("-", "")
                    + UUID.randomUUID().toString().replace("-", "");
            props.setProperty("token", token);
        }
        int port = parsePort(props.getProperty("port", "25580"));
        props.setProperty("port", Integer.toString(port));
        String name = sanitizeName(props.getProperty("companion.name", "Muse"));
        props.setProperty("companion.name", name);
        String skinValue = props.getProperty("skin.value", "").strip();
        String skinSignature = props.getProperty("skin.signature", "").strip();
        props.setProperty("skin.value", skinValue);
        props.setProperty("skin.signature", skinSignature);
        boolean pathfinding = !"false".equalsIgnoreCase(
                props.getProperty("pathfinding.enabled", "true").strip());
        props.setProperty("pathfinding.enabled", Boolean.toString(pathfinding));
        boolean pickup = !"false".equalsIgnoreCase(
                props.getProperty("pickup.enabled", "true").strip());
        props.setProperty("pickup.enabled", Boolean.toString(pickup));
        boolean persist = !"false".equalsIgnoreCase(
                props.getProperty("inventory.persist", "true").strip());
        props.setProperty("inventory.persist", Boolean.toString(persist));
        int actionTimeout = parseTimeout(props.getProperty("actions.timeout-seconds", "120"));
        props.setProperty("actions.timeout-seconds", Integer.toString(actionTimeout));
        String owner = props.getProperty("owner", "").strip();
        if (!owner.isEmpty() && !owner.matches("[A-Za-z0-9_]{1,16}")) {
            log.warn("[MuseCompanion] Ignoring invalid owner '{}' (1-16 chars of [A-Za-z0-9_])", owner);
            owner = "";
        }
        props.setProperty("owner", owner);

        boolean actionsEnabled = ConfigValues.bool(props.getProperty("actions.enabled"), true);
        boolean allowAttackOwner = ConfigValues.bool(props.getProperty("actions.allow-attack-owner"), false);
        boolean allowAttackPlayers = ConfigValues.bool(props.getProperty("actions.allow-attack-players"), false);
        int targetRadius = ConfigValues.intInRange(props.getProperty("actions.target-radius"), 1, 64, 16);
        // Absent key = the defaults; a blank value = protect nothing (explicit).
        Set<String> protectedTypes = ConfigValues.idSet(
                props.getProperty("actions.protected-types", DEFAULT_PROTECTED_TYPES));
        boolean skipCreepers = ConfigValues.bool(props.getProperty("actions.skip-creepers"), true);
        props.setProperty("actions.enabled", Boolean.toString(actionsEnabled));
        props.setProperty("actions.allow-attack-owner", Boolean.toString(allowAttackOwner));
        props.setProperty("actions.allow-attack-players", Boolean.toString(allowAttackPlayers));
        props.setProperty("actions.target-radius", Integer.toString(targetRadius));
        props.setProperty("actions.protected-types", String.join(",", protectedTypes));
        props.setProperty("actions.skip-creepers", Boolean.toString(skipCreepers));

        boolean perception = ConfigValues.bool(props.getProperty("perception.enabled"), true);
        int radius = 16;
        try {
            radius = Integer.parseInt(props.getProperty("perception.radius", "16").strip());
            if (radius < 4 || radius > 64) {
                log.warn("[MuseCompanion] perception.radius outside 4-64, clamping");
                radius = Math.max(4, Math.min(64, radius));
            }
        } catch (NumberFormatException e) {
            log.warn("[MuseCompanion] Invalid perception.radius, using 16");
            radius = 16;
        }
        int maxTracked = ConfigValues.intInRange(props.getProperty("perception.max-tracked"), 1, 4096, 64);
        Set<String> categories = new java.util.LinkedHashSet<>();
        for (String part : props.getProperty("perception.categories", "hostile,player").split(",")) {
            String category = part.strip().toLowerCase(java.util.Locale.ROOT);
            if (Set.of("player", "neutral", "hostile", "passive", "item", "other").contains(category)) {
                categories.add(category);
            }
        }
        Set<String> ignore = ConfigValues.idSet(props.getProperty("perception.ignore-types", ""));
        boolean coords = ConfigValues.bool(props.getProperty("perception.include-player-coords"), false);
        props.setProperty("perception.enabled", Boolean.toString(perception));
        props.setProperty("perception.radius", Integer.toString(radius));
        props.setProperty("perception.max-tracked", Integer.toString(maxTracked));
        props.setProperty("perception.categories", String.join(",", categories));
        props.setProperty("perception.ignore-types", String.join(",", ignore));
        props.setProperty("perception.include-player-coords", Boolean.toString(coords));
        boolean gotoTeleport = ConfigValues.bool(props.getProperty("goto.allow-teleport"), true);
        props.setProperty("goto.allow-teleport", Boolean.toString(gotoTeleport));
        boolean blocksEnabled = ConfigValues.bool(props.getProperty("blocks.enabled"), true);
        Set<String> blockedMining = ConfigValues.idSet(props.getProperty("blocks.no-mine",
                "minecraft:bedrock,minecraft:spawner,minecraft:barrier"));
        props.setProperty("blocks.enabled", Boolean.toString(blocksEnabled));
        props.setProperty("blocks.no-mine", String.join(",", blockedMining));
        // Keep the default scan radius available and bound main-thread work.
        int scanMax = ConfigValues.intInRange(props.getProperty("blocks.scan-max-radius"), 2, 8, 4);
        boolean theatre = ConfigValues.bool(props.getProperty("blocks.container-theatre"), true);
        int theatreTicks = ConfigValues.intInRange(props.getProperty("blocks.container-theatre-ticks"), 0, 4, 2);
        props.setProperty("blocks.scan-max-radius", Integer.toString(scanMax));
        props.setProperty("blocks.container-theatre", Boolean.toString(theatre));
        props.setProperty("blocks.container-theatre-ticks", Integer.toString(theatreTicks));
        Files.createDirectories(file.getParent());
        try (OutputStream out = Files.newOutputStream(file)) {
            props.store(out, "Muse Companion - local bridge. Do NOT share the token.");
        }
        try {
            Files.setPosixFilePermissions(file,
                    java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        } catch (Exception ignored) {
            // filesystem without POSIX permissions: carry on
        }
        log.info("[MuseCompanion] Companion name '{}', bridge port {}", name, port);
        return new CompanionConfig(token, port, name, skinValue, skinSignature, pathfinding, pickup,
                persist, actionTimeout, owner, actionsEnabled, allowAttackOwner,
                allowAttackPlayers, targetRadius, protectedTypes, skipCreepers,
                perception, radius, maxTracked, categories, ignore, coords, gotoTeleport, blocksEnabled, blockedMining, scanMax, theatre, theatreTicks);
    }

    private static int parsePort(String raw) {
        try {
            int port = Integer.parseInt(raw.strip());
            if (port >= 1 && port <= 65535) {
                return port;
            }
        } catch (NumberFormatException ignored) {
        }
        return 25580;
    }

    private static int parseTimeout(String raw) {
        try {
            int seconds = Integer.parseInt(raw.strip());
            if (seconds >= 1 && seconds <= 3600) {
                return seconds;
            }
        } catch (NumberFormatException ignored) {
        }
        return 120;
    }

    /** Player names: 1-16 chars of [A-Za-z0-9_]. Anything else -> "Muse". */
    private static String sanitizeName(String raw) {
        String name = raw == null ? "" : raw.strip();
        if (name.matches("[A-Za-z0-9_]{1,16}")) {
            return name;
        }
        return "Muse";
    }
}
