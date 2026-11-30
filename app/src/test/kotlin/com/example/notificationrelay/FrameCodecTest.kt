package com.example.notificationrelay

import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class FrameCodecTest {
    @Test fun encodesProtocolV1GoldenFrame() {
        val frame = FrameCodec.encode("""{"v":1}""".toByteArray(Charsets.UTF_8), 23, 0x01020304).single()
        val expected = byteArrayOf(1, 1, 2, 3, 4, 0, 0, 0, 1, 123, 34, 118, 34, 58, 49, 125)
        assertArrayEquals(expected, frame)
    }

    @Test fun fragmentsAndReassemblesAtDefaultMtu() {
        val record = ByteArray(100) { it.toByte() }
        val frames = FrameCodec.encode(record, 23, 0x12345678)
        assertEquals(10, frames.size)
        val output = ByteArrayOutputStream()
        frames.forEachIndexed { index, frame ->
            assertTrue(frame.size <= 20)
            assertEquals(1, frame[0].toInt())
            assertEquals(0x12, frame[1].toInt())
            assertEquals(0x78, frame[4].toInt())
            assertEquals(index, frame[6].toInt())
            assertEquals(10, frame[8].toInt())
            output.write(frame, 9, frame.size - 9)
        }
        assertArrayEquals(record, output.toByteArray())
    }

    @Test fun handlesSingleFrameAndRejectsBadSizes() {
        assertEquals(1, FrameCodec.encode(byteArrayOf(1), 23, -1).size)
        assertThrows(IllegalArgumentException::class.java) { FrameCodec.encode(byteArrayOf(), 23, 0) }
        assertThrows(IllegalArgumentException::class.java) { FrameCodec.encode(ByteArray(8193), 23, 0) }
        assertThrows(IllegalArgumentException::class.java) { FrameCodec.encode(byteArrayOf(1), 12, 0) }
    }

    @Test fun encodesLargeFragmentCountsInNetworkByteOrder() {
        val frames = FrameCodec.encode(ByteArray(8192), 23, -1)
        assertEquals(745, frames.size)
        val frame = frames[256]
        assertEquals(255, frame[1].toInt() and 255)
        assertEquals(1, frame[5].toInt() and 255)
        assertEquals(0, frame[6].toInt() and 255)
        assertEquals(2, frame[7].toInt() and 255)
        assertEquals(233, frame[8].toInt() and 255)
    }
}
