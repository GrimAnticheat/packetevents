package com.github.retrooper.packetevents.test;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.protocol.ProtocolManager;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.test.base.BaseDummyAPITest;
import io.github.retrooper.packetevents.injector.SpigotChannelInjector.PreViaState;
import io.github.retrooper.packetevents.injector.connection.PacketHandlerRelocation;
import io.github.retrooper.packetevents.injector.connection.PacketHandlerRelocation.Slot;
import io.github.retrooper.packetevents.injector.handlers.PacketEventsEncoder;
import io.github.retrooper.packetevents.manager.server.ServerManagerImpl;
import io.github.retrooper.packetevents.util.viaversion.ViaVersionUtil;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.Consumer;
import java.util.zip.Deflater;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockStatic;

// ViaBackwards (Protocol26_4To26_3) on a 26.4+ server holds the threshold back, sends an older client a plain Set
// Compression and writes Login Finished already in the compressed format, then reads the client's Login Acknowledged
// in that format until the server's own compression is up. The pre-via handlers sit on that path
class ViaBackwardsFramedLoginTest extends BaseDummyAPITest {

    private static final int THRESHOLD = 256;

    @Test
    void framedLoginFinishedMovesTheClientToConfiguration() throws Exception {
        withPreViaChannel(ClientVersion.V_1_21_11, channel -> {
            User user = ProtocolManager.USERS.get(channel.pipeline());
            writeSetCompression(channel, ClientVersion.V_1_21_11);

            byte[] framed = frame(loginFinished(ClientVersion.V_1_21_11, 0), false);
            assertTrue(channel.writeOutbound(Unpooled.wrappedBuffer(framed)));
            assertSameBytes(framed, channel.readOutbound());
            assertEquals(ConnectionState.CONFIGURATION, user.getClientEncoderState());

            // the first configuration packet, feature flags, maps as one now
            ByteBuf features = Unpooled.buffer();
            ByteBufHelper.writeVarInt(features, PacketType.Configuration.Server.UPDATE_ENABLED_FEATURES.getId(ClientVersion.V_1_21_11));
            ByteBufHelper.writeVarInt(features, 0);
            assertTrue(channel.writeOutbound(features));
            release(channel.readOutbound());
        });
    }

    @Test
    void deflatedLoginFinishedToo() throws Exception {
        // a skin property puts Login Finished over the threshold, its uncompressed length is what used to fail to map
        withPreViaChannel(ClientVersion.V_1_21_11, channel -> {
            User user = ProtocolManager.USERS.get(channel.pipeline());
            writeSetCompression(channel, ClientVersion.V_1_21_11);

            byte[] framed = frame(loginFinished(ClientVersion.V_1_21_11, 1200), true);
            assertTrue(channel.writeOutbound(Unpooled.wrappedBuffer(framed)));
            assertSameBytes(framed, channel.readOutbound());
            assertEquals(ConnectionState.CONFIGURATION, user.getClientEncoderState());
        });
    }

    @Test
    void framedAcknowledgementMovesTheClientDecoderToConfiguration() throws Exception {
        withPreViaChannel(ClientVersion.V_1_21_11, channel -> {
            User user = ProtocolManager.USERS.get(channel.pipeline());
            byte[] framed = {0, (byte) PacketType.Login.Client.LOGIN_SUCCESS_ACK.getId(ClientVersion.V_1_21_11)};
            assertTrue(channel.writeInbound(Unpooled.wrappedBuffer(framed)));
            assertSameBytes(framed, channel.readInbound());
            assertEquals(ConnectionState.CONFIGURATION, user.getClientDecoderState());
        });
    }

    @Test
    void nativeClientIsLeftAlone() throws Exception {
        withPreViaChannel(ClientVersion.V_26_4, channel -> {
            writeSetCompression(channel, ClientVersion.V_26_4);
            PacketEventsEncoder encoder = (PacketEventsEncoder) channel.pipeline().get(Slot.PRE_VIA.encoderName());
            assertFalse(encoder.viaBackwardsFramedLogin);
        });
    }

    private static void withPreViaChannel(ClientVersion version, Consumer<EmbeddedChannel> test) throws Exception {
        PacketEvents.getAPI().load();
        ServerManagerImpl manager = (ServerManagerImpl) PacketEvents.getAPI().getServerManager();
        Field serverVersion = ServerManagerImpl.class.getDeclaredField("serverVersion");
        serverVersion.setAccessible(true);
        Object previous = serverVersion.get(manager);
        serverVersion.set(manager, ServerVersion.V_26_4);

        EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast("via-decoder", new ChannelInboundHandlerAdapter());
        channel.pipeline().addLast("via-encoder", new ChannelOutboundHandlerAdapter());
        channel.pipeline().addLast("decoder", new ChannelInboundHandlerAdapter());
        channel.pipeline().addLast("encoder", new ChannelOutboundHandlerAdapter());
        User user = new User(channel, ConnectionState.LOGIN, version, new UserProfile(null, null));
        ProtocolManager.USERS.put(channel.pipeline(), user);
        try (MockedStatic<ViaVersionUtil> via = mockStatic(ViaVersionUtil.class)) {
            via.when(ViaVersionUtil::getDecoderName).thenReturn("via-decoder");
            via.when(ViaVersionUtil::getEncoderName).thenReturn("via-encoder");
            PacketHandlerRelocation.inject(channel, user, Slot.PRE_VIA, PreViaState.PRE_VIA);
            test.accept(channel);
        } finally {
            ProtocolManager.USERS.remove(channel.pipeline());
            channel.finishAndReleaseAll();
            serverVersion.set(manager, previous);
        }
    }

    private static void writeSetCompression(EmbeddedChannel channel, ClientVersion version) {
        ByteBuf setCompression = Unpooled.buffer();
        ByteBufHelper.writeVarInt(setCompression, PacketType.Login.Server.SET_COMPRESSION.getId(version));
        ByteBufHelper.writeVarInt(setCompression, THRESHOLD);
        assertTrue(channel.writeOutbound(setCompression));
        release(channel.readOutbound());
    }

    private static byte[] loginFinished(ClientVersion version, int propertyLength) {
        ByteBuf buf = Unpooled.buffer();
        ByteBufHelper.writeVarInt(buf, PacketType.Login.Server.LOGIN_SUCCESS.getId(version));
        buf.writeLong(0x11f18834630a3fe2L);
        buf.writeLong(0x9403475825f17e9dL);
        writeString(buf, "P774n1");
        if (propertyLength == 0) {
            ByteBufHelper.writeVarInt(buf, 0);
        } else {
            ByteBufHelper.writeVarInt(buf, 1);
            writeString(buf, "textures");
            char[] value = new char[propertyLength];
            Arrays.fill(value, 'e');
            writeString(buf, new String(value));
            buf.writeBoolean(false);
        }
        return ByteBufUtil.getBytes(buf);
    }

    // The compressed format ViaVersion's CompressionOptionsHandler.frame writes: the uncompressed length, 0 when the
    // packet follows as it is, else the packet deflated
    private static byte[] frame(byte[] packet, boolean deflate) {
        ByteBuf framed = Unpooled.buffer();
        if (!deflate) {
            ByteBufHelper.writeVarInt(framed, 0);
            framed.writeBytes(packet);
            return ByteBufUtil.getBytes(framed);
        }
        assertTrue(packet.length >= THRESHOLD);
        ByteBufHelper.writeVarInt(framed, packet.length);
        Deflater deflater = new Deflater();
        deflater.setInput(packet);
        deflater.finish();
        byte[] chunk = new byte[1024];
        while (!deflater.finished()) {
            framed.writeBytes(chunk, 0, deflater.deflate(chunk));
        }
        deflater.end();
        return ByteBufUtil.getBytes(framed);
    }

    private static void writeString(ByteBuf buf, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        ByteBufHelper.writeVarInt(buf, bytes.length);
        buf.writeBytes(bytes);
    }

    private static void assertSameBytes(byte[] expected, Object written) {
        assertNotNull(written);
        ByteBuf buf = (ByteBuf) written;
        try {
            assertEquals(Arrays.toString(expected), Arrays.toString(ByteBufUtil.getBytes(buf)));
        } finally {
            buf.release();
        }
    }

    private static void release(Object written) {
        assertNotNull(written);
        ((ByteBuf) written).release();
    }
}
