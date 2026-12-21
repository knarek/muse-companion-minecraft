package com.koshnarek.musecompanion;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.neoforged.neoforge.network.connection.ConnectionType;
import net.neoforged.neoforge.network.registration.ChannelAttributes;

/**
 * Dummy connection backed by a real Netty channel (EmbeddedChannel).
 *
 * Why: NeoForge's FakePlayer uses a shared Connection with no channel
 * (channel() == null). Mods that sync data to players every tick (e.g.
 * AppleSkin) call NetworkRegistry.hasChannel(...) ->
 * ChannelAttributes.getPayloadSetup(...) -> connection.channel().attr(...)
 * and crash the server with an NPE. With an EmbeddedChannel attached,
 * channel() is never null, hasChannel returns false (no payload setup),
 * and those mods simply never try to send anything to the companion.
 *
 * Nothing is actually sent: send() is a no-op and any direct channel
 * write is discarded by the outbound handler.
 */
final class MuseConnection extends Connection {
    private final EmbeddedChannel embedded;

    MuseConnection() {
        super(PacketFlow.SERVERBOUND);
        // channelActive (fired by the EmbeddedChannel) fills in
        // Connection.channel and the remote address.
        this.embedded = new EmbeddedChannel(this, new DiscardOutbound());
        ChannelAttributes.setConnectionType(this, ConnectionType.OTHER);
    }

    @Override
    public void send(Packet<?> packet) {
    }

    @Override
    public void send(Packet<?> packet, PacketSendListener listener) {
    }

    @Override
    public void send(Packet<?> packet, PacketSendListener listener, boolean flush) {
    }

    @Override
    public void flushChannel() {
    }

    @Override
    public void disconnect(Component reason) {
    }

    @Override
    public boolean isMemoryConnection() {
        return true;
    }

    void closeChannel() {
        embedded.close();
    }

    /** Discards any packet written directly to the channel. */
    private static final class DiscardOutbound extends ChannelOutboundHandlerAdapter {
        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            ReferenceCountUtil.release(msg);
            promise.setSuccess();
        }
    }

    /** Dummy listener: never sends, no keepalive, never disconnects. */
    static final class Listener extends ServerGamePacketListenerImpl {
        Listener(MinecraftServer server, MuseConnection connection, ServerPlayer player) {
            super(server, connection, player,
                    CommonListenerCookie.createInitial(player.getGameProfile(), false));
        }

        @Override
        public void tick() {
        }

        @Override
        public void send(Packet<?> packet) {
        }

        @Override
        public void send(Packet<?> packet, PacketSendListener listener) {
        }

        @Override
        public void disconnect(Component reason) {
        }

        @Override
        public boolean isAcceptingMessages() {
            return false;
        }
    }
}
