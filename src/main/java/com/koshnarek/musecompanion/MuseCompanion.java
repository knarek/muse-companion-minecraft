package com.koshnarek.musecompanion;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;

/**
 * Muse Companion: a server-only NeoForge mod that puts your Muse agent
 * in the world as a companion character (a FakePlayer, no client mod and
 * no extra Minecraft account needed) and exposes a localhost HTTP bridge
 * so the agent can control it from outside the game.
 *
 * In-game commands (operator permission):
 *   /muse spawn <player> | follow <player> | stop | say <text> |
 *         despawn | status | inventory | equip <slot-or-item> |
 *         unequip <part> | drop <slot-or-item> [count]
 */
@Mod(MuseCompanion.MODID)
public final class MuseCompanion {
    public static final String MODID = "musecompanion";
    private static final Logger LOGGER = LogUtils.getLogger();

    private final ChatLog chatLog = new ChatLog();
    private final EventLog events = new EventLog();
    private CompanionConfig config;
    private CompanionManager companion;
    private BridgeServer bridge;
    private MinecraftServer server;

    public MuseCompanion(IEventBus modEventBus, ModContainer modContainer) {
        NeoForge.EVENT_BUS.addListener(this::onServerStarting);
        NeoForge.EVENT_BUS.addListener(this::onServerStopping);
        NeoForge.EVENT_BUS.addListener(this::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this::onServerTick);
        NeoForge.EVENT_BUS.addListener(this::onPlayerLoggedIn);
        NeoForge.EVENT_BUS.addListener(this::onPlayerLoggedOut);
        NeoForge.EVENT_BUS.addListener(this::onServerChat);
        LOGGER.info("[MuseCompanion] Mod loaded");
    }

    private void onServerStarting(ServerStartingEvent event) {
        server = event.getServer();
        try {
            config = CompanionConfig.load(LOGGER);
        } catch (Exception e) {
            LOGGER.error("[MuseCompanion] Failed to load config", e);
            return;
        }
        companion = new CompanionManager(config, events);
        companion.loadPersistedInventory(server);
        bridge = new BridgeServer(server, companion, chatLog, events, config, LOGGER);
        bridge.start();
        LOGGER.info("muse-companion-minecraft started");
    }

    private void onServerStopping(ServerStoppingEvent event) {
        // Players are disconnected only after this event, when the bridge
        // is already gone: announce their departure now so /events
        // listeners see it, then close the streams and stop the bridge.
        for (ServerPlayer p : event.getServer().getPlayerList().getPlayers()) {
            if (isRealPlayer(p)) {
                events.publish("leave", p.getGameProfile().getName(), null);
            }
        }
        if (companion != null) {
            companion.despawn(server); // snapshots + persists inventory
            companion.savePersistedInventory(server);
        }
        events.close();
        if (bridge != null) {
            bridge.stop();
            bridge = null;
        }
    }

    private void onServerTick(ServerTickEvent.Post event) {
        if (server != null && companion != null) {
            companion.tick(server);
        }
    }

    private void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer p && isRealPlayer(p)) {
            events.publish("join", p.getGameProfile().getName(), null);
        }
        if (companion != null && event.getEntity() instanceof ServerPlayer player) {
            companion.onPlayerLoggedIn(player);
        }
    }

    private void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer p && isRealPlayer(p)) {
            events.publish("leave", p.getGameProfile().getName(), null);
        }
    }

    /** Not a fake player and not the companion itself. */
    private boolean isRealPlayer(ServerPlayer p) {
        return !(p instanceof FakePlayer)
                && (config == null || !config.companionName.equals(p.getGameProfile().getName()));
    }

    /**
     * Real player chat -> queue the agent reads through the bridge
     * (GET /chat). ServerChatEvent only fires for player chat, not for
     * system messages, so the companion's own "<Name> ..." speech does
     * not echo; the checks below are extra defense against fake players
     * and the companion itself.
     */
    private void onServerChat(ServerChatEvent event) {
        ServerPlayer player = event.getPlayer();
        if (player instanceof FakePlayer) {
            return;
        }
        String name = player.getGameProfile().getName();
        if (config != null && config.companionName.equals(name)) {
            return;
        }
        chatLog.add(name, event.getRawText());
        events.publish("chat", name, event.getRawText());
    }

    private void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("muse")
                .requires(src -> src.hasPermission(2))
                .then(Commands.literal("spawn")
                        .then(Commands.argument("player", StringArgumentType.word())
                                .executes(ctx -> reply(ctx.getSource(),
                                        companion().spawn(ctx.getSource().getServer(),
                                                StringArgumentType.getString(ctx, "player"))))))
                .then(Commands.literal("spawnat")
                        .then(Commands.argument("x", DoubleArgumentType.doubleArg())
                        .then(Commands.argument("y", DoubleArgumentType.doubleArg())
                        .then(Commands.argument("z", DoubleArgumentType.doubleArg())
                                .executes(ctx -> reply(ctx.getSource(),
                                        companion().spawnAt(ctx.getSource().getServer(),
                                                DoubleArgumentType.getDouble(ctx, "x"),
                                                DoubleArgumentType.getDouble(ctx, "y"),
                                                DoubleArgumentType.getDouble(ctx, "z"))))))))
                .then(Commands.literal("scan")
                        .executes(ctx -> reply(ctx.getSource(), companion().scanJson(null, 2, false)))
                        .then(Commands.argument("radius", IntegerArgumentType.integer())
                                .executes(ctx -> reply(ctx.getSource(), companion().scanJson(null,
                                        IntegerArgumentType.getInteger(ctx, "radius"), false)))))
                .then(Commands.literal("goto")
                        .then(Commands.argument("x", DoubleArgumentType.doubleArg())
                        .then(Commands.argument("y", DoubleArgumentType.doubleArg())
                        .then(Commands.argument("z", DoubleArgumentType.doubleArg())
                                .executes(ctx -> reply(ctx.getSource(),
                                        companion().goTo(ctx.getSource().getServer(),
                                                DoubleArgumentType.getDouble(ctx, "x"),
                                                DoubleArgumentType.getDouble(ctx, "y"),
                                                DoubleArgumentType.getDouble(ctx, "z"))))))))
                .then(Commands.literal("stay")
                        .executes(ctx -> reply(ctx.getSource(), companion().stay(ctx.getSource().getServer()))))
                .then(Commands.literal("sit")
                        .executes(ctx -> reply(ctx.getSource(), companion().sit(ctx.getSource().getServer()))))
                .then(Commands.literal("stand")
                        .executes(ctx -> reply(ctx.getSource(), companion().stand(ctx.getSource().getServer()))))
                .then(Commands.literal("follow")
                        .then(Commands.argument("player", StringArgumentType.word())
                                .executes(ctx -> reply(ctx.getSource(),
                                        companion().follow(ctx.getSource().getServer(),
                                                StringArgumentType.getString(ctx, "player"))))))
                .then(Commands.literal("attack")
                        .then(Commands.argument("target", StringArgumentType.greedyString())
                                .executes(ctx -> reply(ctx.getSource(),
                                        companion().attack(ctx.getSource().getServer(),
                                                StringArgumentType.getString(ctx, "target"))))))
                .then(Commands.literal("shoot")
                        .then(Commands.argument("target", StringArgumentType.greedyString())
                                .executes(ctx -> reply(ctx.getSource(),
                                        companion().shoot(ctx.getSource().getServer(),
                                                StringArgumentType.getString(ctx, "target"))))))
                .then(Commands.literal("use")
                        .executes(ctx -> reply(ctx.getSource(),
                                companion().use(ctx.getSource().getServer()))))
                .then(Commands.literal("stop")
                        .executes(ctx -> reply(ctx.getSource(),
                                companion().stop(ctx.getSource().getServer()))))
                .then(Commands.literal("say")
                        .then(Commands.argument("text", StringArgumentType.greedyString())
                                .executes(ctx -> reply(ctx.getSource(),
                                        companion().say(ctx.getSource().getServer(),
                                                StringArgumentType.getString(ctx, "text"))))))
                .then(Commands.literal("despawn")
                        .executes(ctx -> reply(ctx.getSource(),
                                companion().despawn(ctx.getSource().getServer()))))
                .then(Commands.literal("status")
                        .executes(ctx -> reply(ctx.getSource(),
                                companion().status(ctx.getSource().getServer()))))
                .then(Commands.literal("inventory")
                        .executes(ctx -> reply(ctx.getSource(),
                                companion().inventoryJson())))
                .then(Commands.literal("equip")
                        .then(Commands.argument("item", StringArgumentType.word())
                                .executes(ctx -> reply(ctx.getSource(),
                                        companion().equip(ctx.getSource().getServer(),
                                                StringArgumentType.getString(ctx, "item"))))))
                .then(Commands.literal("unequip")
                        .then(Commands.argument("part", StringArgumentType.word())
                                .executes(ctx -> reply(ctx.getSource(),
                                        companion().unequip(ctx.getSource().getServer(),
                                                StringArgumentType.getString(ctx, "part"))))))
                .then(Commands.literal("drop")
                        .then(Commands.argument("item", StringArgumentType.word())
                                .executes(ctx -> reply(ctx.getSource(),
                                        companion().drop(ctx.getSource().getServer(),
                                                StringArgumentType.getString(ctx, "item"), 0)))
                                .then(Commands.argument("count", IntegerArgumentType.integer(1))
                                        .executes(ctx -> reply(ctx.getSource(),
                                                companion().drop(ctx.getSource().getServer(),
                                                        StringArgumentType.getString(ctx, "item"),
                                                        IntegerArgumentType.getInteger(ctx, "count"))))))));
    }

    private CompanionManager companion() {
        if (companion == null) {
            throw new IllegalStateException("Muse Companion is not initialized yet");
        }
        return companion;
    }

    private static int reply(net.minecraft.commands.CommandSourceStack src, String msg) {
        src.sendSuccess(() -> Component.literal("[Muse] " + msg), false);
        return msg.startsWith("error") ? 0 : 1;
    }
}
