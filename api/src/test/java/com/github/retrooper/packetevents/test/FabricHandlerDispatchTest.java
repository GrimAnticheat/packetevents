package com.github.retrooper.packetevents.test;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.EventManager;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.PacketSide;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.test.base.BaseDummyAPITest;
import io.github.retrooper.packetevents.handler.PacketDecoder;
import io.github.retrooper.packetevents.handler.PacketEncoder;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FabricHandlerDispatchTest extends BaseDummyAPITest {
    private final List<String> calls = new ArrayList<>();
    private boolean cancelServer;

    private PacketListenerAbstract observer(boolean clientView) {
        String label = clientView ? "client" : "server";
        return new PacketListenerAbstract() {
            @Override
            public boolean useClientVersion() {
                return clientView;
            }

            @Override
            public void onPacketSend(PacketSendEvent event) {
                calls.add("send " + label);
                event.getTasksAfterSend().add(() -> calls.add("after " + label));
                event.setCancelled(cancelServer && !clientView);
            }

            @Override
            public void onPacketReceive(PacketReceiveEvent event) {
                calls.add("receive " + label);
            }
        };
    }

    private EmbeddedChannel channel(PacketSide side) {
        EmbeddedChannel channel = new EmbeddedChannel();
        PacketEvents.getAPI().getSettings().preViaInjection(true);
        ClientVersion version = PacketEvents.getAPI().getServerManager().getVersion().toClientVersion();
        User user = new User(channel, ConnectionState.STATUS, version, new UserProfile(null, null));
        channel.pipeline().addLast("encoder", new PacketEncoder(side, user, false));
        channel.pipeline().addLast("decoder", new PacketDecoder(side, user, false));
        return channel;
    }

    @ParameterizedTest
    @EnumSource(PacketSide.class)
    void fallbackUsesBothViewsInWireOrder(PacketSide side) {
        EventManager manager = PacketEvents.getAPI().getEventManager();
        boolean original = PacketEvents.getAPI().getSettings().isPreViaInjection();
        EmbeddedChannel channel = channel(side);
        PacketListenerAbstract server = observer(false);
        PacketListenerAbstract client = observer(true);
        manager.registerListeners(server, client);
        try {
            assertTrue(channel.writeOutbound(Unpooled.buffer().writeByte(0)));
            if (side == PacketSide.SERVER) {
                assertEquals(Arrays.asList("send server", "send client", "after server", "after client"), calls);
            } else {
                assertEquals(Arrays.asList("receive server", "receive client"), calls);
            }
            calls.clear();
            assertTrue(channel.writeInbound(Unpooled.buffer().writeByte(0)));
            String event = side == PacketSide.SERVER ? "receive " : "send ";
            assertEquals(Arrays.asList(event + "client", event + "server"), calls);
        } finally {
            manager.unregisterListeners(server, client);
            channel.finishAndReleaseAll();
            PacketEvents.getAPI().getSettings().preViaInjection(original);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cancelReleasesTheBufferAndCompletesThePromiseOnce(boolean completed) throws Exception {
        EventManager manager = PacketEvents.getAPI().getEventManager();
        boolean original = PacketEvents.getAPI().getSettings().isPreViaInjection();
        EmbeddedChannel channel = channel(PacketSide.SERVER);
        PacketListenerAbstract server = observer(false);
        PacketListenerAbstract client = observer(true);
        manager.registerListeners(server, client);
        try {
            cancelServer = true;
            ByteBuf buffer = Unpooled.buffer().writeByte(0);
            ChannelPromise promise = channel.newPromise();
            if (completed) {
                promise.setSuccess();
            }
            PacketEncoder encoder = (PacketEncoder) channel.pipeline().get("encoder");
            encoder.write(channel.pipeline().context(encoder), buffer, promise);
            channel.runPendingTasks();
            assertTrue(promise.isSuccess());
            assertEquals(0, buffer.refCnt());
            assertNull(channel.readOutbound());
            assertEquals(Arrays.asList("send server", "after server"), calls);
        } finally {
            manager.unregisterListeners(server, client);
            channel.finishAndReleaseAll();
            PacketEvents.getAPI().getSettings().preViaInjection(original);
        }
    }
}
