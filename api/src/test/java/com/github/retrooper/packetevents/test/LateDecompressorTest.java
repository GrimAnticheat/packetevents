package com.github.retrooper.packetevents.test;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.manager.InternalPacketListener;
import com.github.retrooper.packetevents.manager.protocol.ProtocolManager;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.test.base.BaseDummyAPITest;
import io.github.retrooper.packetevents.injector.SpigotChannelInjector;
import io.github.retrooper.packetevents.injector.SpigotChannelInjector.PreViaState;
import io.github.retrooper.packetevents.injector.connection.PacketHandlerRelocation;
import io.github.retrooper.packetevents.injector.connection.PacketHandlerRelocation.Slot;
import io.github.retrooper.packetevents.manager.server.ServerManagerImpl;
import io.github.retrooper.packetevents.util.SpigotReflectionUtil;
import io.github.retrooper.packetevents.util.viaversion.CustomPipelineUtil;
import io.github.retrooper.packetevents.util.viaversion.ViaVersionUtil;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.MessageToByteEncoder;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockStatic;

// A 26.4+ client on a server without Paper's compression event (1.8.8, 1.12.2, 1.16.5): ViaVersion 5.13+ holds the
// server's compression back until the client acknowledged the options, so compress and decompress go in while that
// acknowledgement is being read, right in front of encoder and decoder and behind everything Via and we added. The
// client's next packet is in the compressed format, and nothing was written in between to have the encoders relocate
class LateDecompressorTest extends BaseDummyAPITest {

    private static final int THRESHOLD = 256;
    private static final ClientVersion CLIENT = ClientVersion.V_26_4;

    @Test
    void loginAcknowledgedInTheCompressedFormatMovesTheClientToConfiguration() throws Exception {
        withLateDecompressor((channel, via) -> {
            User user = ProtocolManager.USERS.get(channel.pipeline());
            channel.writeInbound(Unpooled.wrappedBuffer(frame(acknowledgement())));

            assertEquals(ConnectionState.CONFIGURATION, user.getClientDecoderState());
            // from 1.20.2 on Via passes it on, and the server-versioned handlers have to see it too
            assertEquals(ConnectionState.CONFIGURATION, user.getDecoderState());
            assertEquals(1, via.read.size());
            assertArrayEquals(acknowledgement(), via.read.get(0));
        });
    }

    @Test
    void packetsAfterItAreReadOnceAndDecompressed() throws Exception {
        withLateDecompressor((channel, via) -> {
            channel.writeInbound(Unpooled.wrappedBuffer(frame(acknowledgement())));
            // the packet the reports get kicked on, 7 isn't a login packet
            byte[] small = packet(PacketType.Configuration.Client.SELECT_KNOWN_PACKS.getId(CLIENT), 1);
            byte[] deflated = packet(PacketType.Configuration.Client.PLUGIN_MESSAGE.getId(CLIENT), 600);
            channel.writeInbound(Unpooled.wrappedBuffer(frame(small)));
            channel.writeInbound(Unpooled.wrappedBuffer(frame(deflated)));

            assertEquals(3, via.read.size());
            assertArrayEquals(small, via.read.get(1));
            assertArrayEquals(deflated, via.read.get(2));
            List<PacketTypeCommon> once = Arrays.asList(PacketType.Login.Client.LOGIN_SUCCESS_ACK,
                    PacketType.Configuration.Client.SELECT_KNOWN_PACKS, PacketType.Configuration.Client.PLUGIN_MESSAGE);
            assertEquals(once, clientVersioned.types);
            assertEquals(once, serverVersioned.types);
            assertOrder(channel, "decompress", Slot.PRE_VIA.decoderName(), "via-decoder", Slot.NORMAL.decoderName(), "decoder");
            assertOrder(channel, "compress", Slot.PRE_VIA.encoderName(), "via-encoder", Slot.NORMAL.encoderName(), "encoder");
        });
    }

    private static void withLateDecompressor(PipelineTest test) throws Exception {
        PacketEvents.getAPI().load();
        // no server to look these up on
        SpigotReflectionUtil.BYTE_BUF_CLASS = ByteBuf.class;
        SpigotReflectionUtil.BYTE_TO_MESSAGE_DECODER = ByteToMessageDecoder.class;
        SpigotReflectionUtil.MESSAGE_TO_BYTE_ENCODER = MessageToByteEncoder.class;
        CustomPipelineUtil.init();
        // move both connection states on, as the real API registers them
        clientVersioned = new Received(true);
        serverVersioned = new Received(false);
        PacketListenerCommon[] listeners = {new InternalPacketListener(PacketListenerPriority.LOWEST, true),
                new InternalPacketListener(), clientVersioned, serverVersioned};
        PacketEvents.getAPI().getEventManager().registerListeners(listeners);
        ServerManagerImpl manager = (ServerManagerImpl) PacketEvents.getAPI().getServerManager();
        Field serverVersion = ServerManagerImpl.class.getDeclaredField("serverVersion");
        serverVersion.setAccessible(true);
        Object previous = serverVersion.get(manager);
        // the stand-in for Via doesn't translate, so a server with the client's ids
        serverVersion.set(manager, ServerVersion.V_26_3);
        EmbeddedChannel channel = new EmbeddedChannel();
        ViaDecoder viaDecoder = new ViaDecoder();
        channel.pipeline().addLast("via-decoder", viaDecoder);
        channel.pipeline().addLast("via-encoder", new ViaEncoder());
        channel.pipeline().addLast("decoder", new ChannelInboundHandlerAdapter());
        channel.pipeline().addLast("encoder", new ChannelOutboundHandlerAdapter());
        User user = new User(channel, ConnectionState.LOGIN, CLIENT, new UserProfile(null, null));
        ProtocolManager.USERS.put(channel.pipeline(), user);
        try (MockedStatic<ViaVersionUtil> via = mockStatic(ViaVersionUtil.class)) {
            via.when(ViaVersionUtil::getDecoderName).thenReturn("via-decoder");
            via.when(ViaVersionUtil::getEncoderName).thenReturn("via-encoder");
            PacketHandlerRelocation.inject(channel, user, Slot.NORMAL, PreViaState.NORMAL);
            PacketHandlerRelocation.inject(channel, user, Slot.PRE_VIA, PreViaState.PRE_VIA);
            // what our listener does on Set Compression, then what the server does once Via lets that write complete
            new SpigotChannelInjector().setCompressionEnabled(channel);
            channel.pipeline().addBefore("decoder", "decompress", new Decompressor());
            channel.pipeline().addBefore("encoder", "compress", new Compressor());
            test.run(channel, viaDecoder);
        } finally {
            PacketEvents.getAPI().getEventManager().unregisterListeners(listeners);
            serverVersion.set(manager, previous);
            ProtocolManager.USERS.remove(channel.pipeline());
            channel.finishAndReleaseAll();
        }
    }

    private static Received clientVersioned, serverVersioned;

    private static final class Received extends PacketListenerAbstract {
        private final List<PacketTypeCommon> types = new ArrayList<>();
        private final boolean preVia;

        private Received(boolean preVia) {
            this.preVia = preVia;
        }

        @Override
        public boolean isPreVia() {
            return this.preVia;
        }

        @Override
        public void onPacketReceive(PacketReceiveEvent event) {
            this.types.add(event.getPacketType());
        }
    }

    private interface PipelineTest {
        void run(EmbeddedChannel channel, ViaDecoder via);
    }

    private static void assertOrder(EmbeddedChannel channel, String... handlers) {
        List<String> names = new ArrayList<>(channel.pipeline().names());
        names.retainAll(Arrays.asList(handlers));
        assertEquals(Arrays.asList(handlers), names);
    }

    private static byte[] acknowledgement() {
        return packet(PacketType.Login.Client.LOGIN_SUCCESS_ACK.getId(CLIENT), 0);
    }

    private static byte[] packet(int id, int zeros) {
        ByteBuf buf = Unpooled.buffer();
        ByteBufHelper.writeVarInt(buf, id);
        buf.writeZero(zeros);
        return ByteBufUtil.getBytes(buf);
    }

    private static byte[] frame(byte[] packet) {
        ByteBuf framed = Unpooled.buffer();
        Compressor.write(packet, framed);
        return ByteBufUtil.getBytes(framed);
    }

    // BukkitDecodeHandler since ViaVersion 5.13.1: finds the decompressor behind itself, decompresses the packet and moves
    // Via's handlers behind the server's
    private static final class ViaDecoder extends ChannelInboundHandlerAdapter {
        private final List<byte[]> read = new ArrayList<>();

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
            ChannelPipeline pipeline = ctx.pipeline();
            List<String> names = pipeline.names();
            if (names.indexOf("decompress") > names.indexOf("via-decoder")) {
                Object packet = CustomPipelineUtil.callDecode(pipeline.get("decompress"), ctx, msg).get(0);
                pipeline.addAfter("compress", "via-encoder", pipeline.remove("via-encoder"));
                pipeline.addAfter("decompress", "via-decoder", pipeline.remove("via-decoder"));
                ((ByteBuf) msg).release();
                pipeline.context("decompress").fireChannelRead(packet);
                return;
            }
            this.read.add(ByteBufUtil.getBytes((ByteBuf) msg));
            ctx.fireChannelRead(msg);
        }

        @Override
        public boolean isSharable() {
            return true;
        }
    }

    private static final class ViaEncoder extends ChannelOutboundHandlerAdapter {
        @Override
        public boolean isSharable() {
            return true;
        }
    }

    private static final class Decompressor extends ByteToMessageDecoder {
        @Override
        protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) throws Exception {
            if (!in.isReadable()) {
                return;
            }
            int length = ByteBufHelper.readVarInt(in);
            if (length == 0) {
                out.add(in.readBytes(in.readableBytes()));
                return;
            }
            assertTrue(length >= THRESHOLD, "badly compressed packet, size of " + length);
            byte[] compressed = new byte[in.readableBytes()];
            in.readBytes(compressed);
            Inflater inflater = new Inflater();
            inflater.setInput(compressed);
            byte[] packet = new byte[length];
            assertEquals(length, inflater.inflate(packet));
            inflater.end();
            out.add(Unpooled.wrappedBuffer(packet));
        }
    }

    private static final class Compressor extends MessageToByteEncoder<ByteBuf> {
        @Override
        protected void encode(ChannelHandlerContext ctx, ByteBuf msg, ByteBuf out) {
            byte[] packet = new byte[msg.readableBytes()];
            msg.readBytes(packet);
            write(packet, out);
        }

        private static void write(byte[] packet, ByteBuf out) {
            if (packet.length < THRESHOLD) {
                ByteBufHelper.writeVarInt(out, 0);
                out.writeBytes(packet);
                return;
            }
            ByteBufHelper.writeVarInt(out, packet.length);
            Deflater deflater = new Deflater();
            deflater.setInput(packet);
            deflater.finish();
            byte[] chunk = new byte[1024];
            while (!deflater.finished()) {
                out.writeBytes(chunk, 0, deflater.deflate(chunk));
            }
            deflater.end();
        }
    }
}
