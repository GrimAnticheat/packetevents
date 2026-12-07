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

import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.PatchableComponentMap;
import com.github.retrooper.packetevents.protocol.component.StaticComponentMap;
import com.github.retrooper.packetevents.test.base.BaseDummyAPITest;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PacketDecodingBoundsTest extends BaseDummyAPITest {
    @Test
    void readsShortStringsWithAnUnrestrictedCharacterLimit() {
        ByteBuf buffer = Unpooled.buffer();
        try {
            PacketWrapper<?> packet = PacketWrapper.createUniversalPacketWrapper(buffer, ServerVersion.V_1_21_1);
            packet.writeString("caf\u00e9");
            packet.writeByte(42);

            assertEquals("caf\u00e9", packet.readString(Integer.MAX_VALUE));
            assertEquals(42, packet.readByte());
        } finally {
            buffer.release();
        }
    }

    @Test
    void readsAComponentRemovalAtTheEndOfThePacket() {
        ByteBuf buffer = Unpooled.buffer();
        try {
            ServerVersion version = ServerVersion.V_1_21_11;
            PacketWrapper<?> packet = PacketWrapper.createUniversalPacketWrapper(buffer, version);
            packet.writeVarInt(0);
            packet.writeVarInt(1);
            packet.writeVarInt(ComponentTypes.MAX_STACK_SIZE.getId(version.toClientVersion()));

            StaticComponentMap base = new StaticComponentMap(Collections.singletonMap(ComponentTypes.MAX_STACK_SIZE, 64));
            PatchableComponentMap map = PatchableComponentMap.read(packet, base, false);
            assertFalse(map.has(ComponentTypes.MAX_STACK_SIZE));
            assertEquals(Integer.valueOf(64), base.get(ComponentTypes.MAX_STACK_SIZE));
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }

    @Test
    void checksCollectionLengthBeforeCallingItsFactory() {
        ByteBuf buffer = Unpooled.buffer();
        try {
            PacketWrapper<?> packet = PacketWrapper.createUniversalPacketWrapper(buffer, ServerVersion.V_1_21_11);
            packet.writeVarInt(2);
            packet.writeByte(7);
            assertThrows(IllegalStateException.class, () -> packet.readCollection(count -> {
                throw new AssertionError("Factory called before length validation");
            }, PacketWrapper::readByte));
        } finally {
            buffer.release();
        }
    }
}
