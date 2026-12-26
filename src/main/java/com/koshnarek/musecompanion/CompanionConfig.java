package com.koshnarek.musecompanion;

import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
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

    private CompanionConfig(String token, int port, String companionName,
                            String skinValue, String skinSignature,
                            boolean pathfindingEnabled, boolean pickupEnabled,
                            boolean inventoryPersist, int actionTimeoutSeconds,
                            String owner) {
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
                persist, actionTimeout, owner);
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
