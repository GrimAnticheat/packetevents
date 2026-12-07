package com.github.retrooper.packetevents;

import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.manager.server.ServerManager;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.settings.PacketEventsSettings;
import io.github.retrooper.packetevents.sponge.factory.SpongePacketEventsBuilder;
import io.github.retrooper.packetevents.sponge.injector.SpongeChannelInjector;
import io.github.retrooper.packetevents.sponge.injector.connection.ServerConnectionInitializer;
import io.github.retrooper.packetevents.sponge.injector.handlers.PacketEventsDecoder;
import io.github.retrooper.packetevents.sponge.injector.handlers.PacketEventsEncoder;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.plugin.PluginContainer;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SpongeClientStateTest {
    @Test
    void preViaLoginAdvancesBothDirectionsAndCancelledInputStopsAtTheDecoder() {
        PacketEventsAPI<PluginContainer> api = spy(SpongePacketEventsBuilder.buildNoCache(null,
                new PacketEventsSettings().preViaInjection(true)));
        ServerManager server = () -> ServerVersion.V_1_21_11;
        doReturn(server).when(api).getServerManager();
        PacketEvents.setAPI(api);
        EmbeddedChannel channel = new EmbeddedChannel();
        PacketEvents.DECODER_NAME = "pe-decoder";
        PacketEvents.ENCODER_NAME = "pe-encoder";
        try {
            api.registerInternalListener();
            ClientVersion version = server.getVersion().toClientVersion();
            User user = new User(channel, ConnectionState.LOGIN, version, new UserProfile(null, null));
            PacketEventsDecoder decoder = new PacketEventsDecoder(user, true);
            PacketEventsEncoder encoder = new PacketEventsEncoder(user, true);
            channel.pipeline().addLast("pre-pe-decoder", decoder);
            channel.pipeline().addLast("pre-pe-encoder", encoder);

            assertTrue(channel.writeOutbound(Unpooled.buffer().writeByte(PacketType.Login.Server.LOGIN_SUCCESS.getId(version))));
            assertEquals(ConnectionState.CONFIGURATION, user.getClientEncoderState());
            assertTrue(channel.writeInbound(Unpooled.buffer().writeByte(PacketType.Login.Client.LOGIN_SUCCESS_ACK.getId(version))));
            assertEquals(ConnectionState.CONFIGURATION, user.getClientDecoderState());
            assertTrue(channel.writeInbound(Unpooled.buffer().writeByte(PacketType.Configuration.Client.CONFIGURATION_END_ACK.getId(version))));
            assertEquals(ConnectionState.PLAY, user.getClientDecoderState());

            api.getEventManager().registerListener(new PacketListenerAbstract() {
                @Override public boolean useClientVersion() { return true; }
                @Override public void onPacketReceive(PacketReceiveEvent event) { event.setCancelled(true); }
            });
            assertEquals(2, channel.inboundMessages().size());
            channel.<ByteBuf>readInbound().release();
            channel.<ByteBuf>readInbound().release();
            ByteBuf cancelled = Unpooled.buffer().writeByte(PacketType.Play.Client.HELD_ITEM_CHANGE.getId(version)).writeShort(1);
            assertFalse(channel.writeInbound(cancelled));
            assertEquals(0, cancelled.refCnt());

            channel.pipeline().addLast("pe-decoder", new PacketEventsDecoder(user, false));
            channel.pipeline().addLast("pe-encoder", new PacketEventsEncoder(user, false));
            SpongeChannelInjector injector = (SpongeChannelInjector) api.getInjector();
            User replacement = new User(channel, ConnectionState.PLAY, version, new UserProfile(null, null));
            injector.updateUser(channel, replacement);
            ServerPlayer player = mock(ServerPlayer.class);
            UUID id = UUID.randomUUID();
            when(player.uniqueId()).thenReturn(id);
            injector.setPlayer(channel, player);
            assertSame(replacement, decoder.user);
            assertSame(replacement, encoder.user);
            assertEquals(id, decoder.player);
            assertEquals(id, encoder.player);
            ServerConnectionInitializer.destroyHandlers(channel);
            assertNull(channel.pipeline().get("pre-pe-decoder"));
            assertNull(channel.pipeline().get("pre-pe-encoder"));
            assertFalse(injector.isPlayerSet(channel));
        } finally {
            channel.finishAndReleaseAll();
            PacketEvents.setAPI(null);
        }
    }
}
