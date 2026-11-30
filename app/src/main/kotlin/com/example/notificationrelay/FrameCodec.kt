package com.example.notificationrelay

internal object FrameCodec {
    const val HEADER_SIZE = 9
    const val MAX_RECORD_BYTES = 8192

    fun encode(record: ByteArray, mtu: Int, id: Int): List<ByteArray> {
        val payloadSize = mtu - 3 - HEADER_SIZE
        require(record.isNotEmpty() && record.size <= MAX_RECORD_BYTES && payloadSize > 0) {
            "Invalid record or MTU"
        }
        val count = (record.size + payloadSize - 1) / payloadSize
        require(count <= 65535) { "Too many fragments" }
        return List(count) { index ->
            val offset = index * payloadSize
            val size = minOf(payloadSize, record.size - offset)
            ByteArray(HEADER_SIZE + size).also { frame ->
                frame[0] = 1
                frame[1] = (id ushr 24).toByte()
                frame[2] = (id ushr 16).toByte()
                frame[3] = (id ushr 8).toByte()
                frame[4] = id.toByte()
                frame[5] = (index ushr 8).toByte()
                frame[6] = index.toByte()
                frame[7] = (count ushr 8).toByte()
                frame[8] = count.toByte()
                System.arraycopy(record, offset, frame, HEADER_SIZE, size)
            }
        }
    }
}
