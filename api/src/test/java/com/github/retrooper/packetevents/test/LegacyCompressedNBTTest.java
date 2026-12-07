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
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.nbt.NBTIntArray;
import com.github.retrooper.packetevents.protocol.nbt.NBTLimiter;
import com.github.retrooper.packetevents.protocol.nbt.NBTList;
import com.github.retrooper.packetevents.protocol.nbt.NBTString;
import com.github.retrooper.packetevents.protocol.nbt.codec.NBTCodec;
import com.github.retrooper.packetevents.test.base.BaseDummyAPITest;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LegacyCompressedNBTTest extends BaseDummyAPITest {
    @Test
    void readsCompressedLoreAtTheEndOfThePacketAndHonorsDepth() {
        NBTList<NBTString> lore = NBTList.createStringList();
        lore.addTag(new NBTString("Line 1"));
        lore.addTag(new NBTString("Line 2"));
        NBTCompound tag = new NBTCompound();
        tag.setTag("Lore", lore);
        ByteBuf buffer = Unpooled.buffer();
        try {
            NBTCodec.writeNBTToBuffer(buffer, ServerVersion.V_1_7_10, tag);
            buffer.markReaderIndex();
            assertEquals(tag, NBTCodec.readNBTFromBuffer(buffer, ServerVersion.V_1_7_10));
            assertEquals(0, buffer.readableBytes());

            buffer.resetReaderIndex();
            NBTLimiter shallow = NBTLimiter.forBuffer(buffer, NBTLimiter.DEFAULT_MAX_SIZE, 1);
            assertThrows(IllegalArgumentException.class,
                    () -> NBTCodec.readNBTFromBuffer(buffer, ServerVersion.V_1_7_10, shallow));
        } finally {
            buffer.release();
        }
    }

    @Test
    void readsCompressedItemDataAndHonorsTheDecodedBudget() {
        ByteBuf buffer = Unpooled.buffer();
        try {
            NBTCompound tag = new NBTCompound();
            int[] values = new int[128];
            tag.setTag("values", new NBTIntArray(values));
            NBTCodec.writeNBTToBuffer(buffer, ServerVersion.V_1_7_10, tag);
            assertTrue(buffer.readableBytes() < values.length * Integer.BYTES);
            buffer.writeByte(42);
            buffer.markReaderIndex();

            assertEquals(tag, NBTCodec.readNBTFromBuffer(buffer, ServerVersion.V_1_7_10));
            assertEquals(42, buffer.readByte());

            buffer.resetReaderIndex();
            NBTLimiter smallBudget = NBTLimiter.forBuffer(buffer, 128);
            assertThrows(IllegalArgumentException.class,
                    () -> NBTCodec.readNBTFromBuffer(buffer, ServerVersion.V_1_7_10, smallBudget));
        } finally {
            buffer.release();
        }
    }
}
