/*
 * This file is part of packetevents - https://github.com/retrooper/packetevents
 * Copyright (C) 2026 retrooper and contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package com.github.retrooper.packetevents.test;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.EventManager;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.ProtocolPacketEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.PacketSide;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.test.base.BaseDummyAPITest;
import com.github.retrooper.packetevents.util.PacketEventsImplHelper;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ClientVersionedDispatchTest extends BaseDummyAPITest {
    private abstract static class Recorder extends PacketListenerAbstract {
        final List<String> calls;
        final String label;

        Recorder(List<String> calls, String label) {
            this.calls = calls;
            this.label = label;
        }

        @Override
        public void onPacketReceive(PacketReceiveEvent event) {
            calls.add(label);
        }
    }

    @Test
    void legacyHelperUsesTheClientStateAndOnlyTheClientListeners() throws Exception {
        EmbeddedChannel channel = new EmbeddedChannel();
        ClientVersion clientVersion = ServerVersion.V_1_20_1.toClientVersion();
        User user = new User(channel, ConnectionState.CONFIGURATION, clientVersion,
                new UserProfile(new UUID(0L, 1L), "Player"));
        user.setPreViaDecoderState(ConnectionState.PLAY);
        assertEquals(ConnectionState.PLAY, user.getClientDecoderState());
        assertEquals(ConnectionState.CONFIGURATION, user.getPostViaDecoderState());

        List<String> calls = new ArrayList<>();
        EventManager manager = PacketEvents.getAPI().getEventManager();
        PacketListenerCommon[] listeners = manager.registerListeners(new Recorder(calls, "server") {},
                new Recorder(calls, "legacy") {
                    @Override public boolean isPreVia() { return true; }
                }, new Recorder(calls, "client") {
                    @Override public boolean useClientVersion() { return true; }
                });
        ByteBuf buffer = Unpooled.buffer();
        try {
            PacketWrapper<?> packet = PacketWrapper.createUniversalPacketWrapper(buffer, ServerVersion.V_1_20_1);
            packet.writeVarInt(PacketType.Play.Client.HELD_ITEM_CHANGE.getId(clientVersion));
            packet.writeShort(1);
            ProtocolPacketEvent event = PacketEventsImplHelper.handlePacket(channel, user, null, buffer, false, PacketSide.CLIENT);
            assertNotNull(event);
            assertEquals(PacketType.Play.Client.HELD_ITEM_CHANGE, event.getPacketType());
            assertEquals(ConnectionState.PLAY, event.getConnectionState());
            assertEquals(clientVersion, event.getServerVersion().toClientVersion());
            ProtocolPacketEvent clone = event.clone();
            try {
                assertEquals(event.getClass(), clone.getClass());
                assertEquals(ConnectionState.PLAY, clone.getConnectionState());
                assertFalse(clone.isAutoProtocolTranslation());
            } finally {
                clone.cleanUp();
            }
            Collections.sort(calls);
            assertEquals(Arrays.asList("client", "legacy"), calls);

            calls.clear();
            buffer.clear();
            ClientVersion serverVersion = PacketEvents.getAPI().getServerManager().getVersion().toClientVersion();
            packet.writeVarInt(PacketType.Configuration.Client.CONFIGURATION_END_ACK.getId(serverVersion));
            event = PacketEventsImplHelper.handlePacket(channel, user, null, buffer, true, PacketSide.CLIENT);
            assertNotNull(event);
            assertEquals(PacketType.Configuration.Client.CONFIGURATION_END_ACK, event.getPacketType());
            assertEquals(ConnectionState.CONFIGURATION, event.getConnectionState());
            assertEquals(Collections.singletonList("server"), calls);
        } finally {
            manager.unregisterListeners(listeners);
            assertFalse(manager.hasClientVersionedListeners());
            buffer.release();
            channel.finishAndReleaseAll();
        }
    }
}
