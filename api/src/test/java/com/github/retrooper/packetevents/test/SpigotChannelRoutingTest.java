package com.github.retrooper.packetevents.test;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.protocol.ProtocolManager;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.test.base.BaseDummyAPITest;
import io.github.retrooper.packetevents.injector.SpigotChannelInjector;
import io.github.retrooper.packetevents.injector.SpigotChannelInjector.PreViaState;
import io.github.retrooper.packetevents.injector.connection.PacketHandlerRelocation.Slot;
import io.github.retrooper.packetevents.injector.handlers.PacketEventsDecoder;
import io.github.retrooper.packetevents.injector.handlers.PacketEventsEncoder;
import io.github.retrooper.packetevents.util.viaversion.ViaVersionUtil;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class SpigotChannelRoutingTest extends BaseDummyAPITest {
    @Test
    void reconcileExistingChannelPreservesClientStateAndUpdatesBothHandlers() {
        PacketEvents.getAPI().load();
        EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast("via-decoder", new ChannelInboundHandlerAdapter());
        channel.pipeline().addLast("via-encoder", new ChannelOutboundHandlerAdapter());
        channel.pipeline().addLast("decoder", new ChannelInboundHandlerAdapter());
        channel.pipeline().addLast("encoder", new ChannelOutboundHandlerAdapter());
        SpigotChannelInjector injector = new SpigotChannelInjector() {
            @Override
            public void injectNetworkManagers(Consumer<Channel> action) {
                channel.eventLoop().execute(() -> action.accept(channel));
            }
        };
        User user = new User(channel, ConnectionState.CONFIGURATION, ClientVersion.V_1_20, new UserProfile(null, null));
        ProtocolManager.USERS.put(channel.pipeline(), user);
        try (MockedStatic<ViaVersionUtil> via = mockStatic(ViaVersionUtil.class)) {
            via.when(ViaVersionUtil::getDecoderName).thenReturn("via-decoder");
            via.when(ViaVersionUtil::getEncoderName).thenReturn("via-encoder");
            injector.injectHandlers(channel, user);
            Player player = mock(Player.class);
            when(player.getUniqueId()).thenReturn(UUID.randomUUID());
            injector.setPlayer(channel, player);
            injector.setPreViaFallback();
            channel.runPendingTasks();
            assertEquals(PreViaState.FALLBACK, injector.getDecoder(channel).preVia);
            user.setClientDecoderState(ConnectionState.PLAY);

            injector.activatePreViaVersion();
            channel.runPendingTasks();
            PacketEventsDecoder preDecoder = (PacketEventsDecoder) channel.pipeline().get(Slot.PRE_VIA.decoderName());
            PacketEventsEncoder preEncoder = (PacketEventsEncoder) channel.pipeline().get(Slot.PRE_VIA.encoderName());
            assertSame(player, preDecoder.player);
            assertSame(player, preEncoder.player);
            assertEquals(PreViaState.NORMAL, injector.getDecoder(channel).preVia);
            assertEquals(ConnectionState.PLAY, user.getClientDecoderState());

            User replacement = new User(channel, ConnectionState.PLAY, ClientVersion.V_1_20, new UserProfile(null, null));
            ProtocolManager.USERS.put(channel.pipeline(), replacement);
            injector.updateUser(channel, replacement);
            Player replacementPlayer = mock(Player.class);
            when(replacementPlayer.getUniqueId()).thenReturn(UUID.randomUUID());
            injector.setPlayer(channel, replacementPlayer);
            assertSame(replacement, preEncoder.user);
            assertSame(replacement, preDecoder.user);
            assertSame(replacementPlayer, preEncoder.player);
            assertSame(replacementPlayer, preDecoder.player);
            assertSame(replacement, injector.getDecoder(channel).user);
            assertSame(replacementPlayer, injector.getEncoder(channel).player);

            injector.setPreViaFallback();
            channel.runPendingTasks();
            assertNull(channel.pipeline().get(Slot.PRE_VIA.decoderName()));
            assertNull(channel.pipeline().get(Slot.PRE_VIA.encoderName()));
            assertEquals(PreViaState.FALLBACK, injector.getDecoder(channel).preVia);
            assertEquals(PreViaState.FALLBACK, injector.getEncoder(channel).preVia);
        } finally {
            ProtocolManager.USERS.remove(channel.pipeline());
            channel.finishAndReleaseAll();
        }
    }
}
