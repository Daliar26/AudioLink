package com.audiolink.app
import java.nio.ByteBuffer
object Proto {
    const val MAGIC = 0x414C4E4B
    const val VERSION: Byte = 1
    const val HEADER = 36
    const val T_AUDIO = 1
    const val T_PING = 2
    const val T_PONG = 3
    const val T_PROBE = 4
    const val T_INFO = 5
    const val T_BYE = 6
    const val ENC_PCM16 = 0
    const val DEFAULT_PORT = 45123
    const val DEFAULT_RATE = 48000
    const val MAX_CHUNK = 1200
    const val SRC_CAPTURE = 0
    const val SRC_MIC = 1
    fun wallMicros(): Long = System.currentTimeMillis() * 1000L
    fun putHeader(bb: ByteBuffer, type: Int, seq: Int, channels: Int, rate: Int, monoUs: Long, wallUs: Long, payloadLen: Int) {
        bb.putInt(0, MAGIC); bb.put(4, VERSION); bb.put(5, type.toByte()); bb.put(6, channels.toByte())
        bb.put(7, ENC_PCM16.toByte()); bb.putInt(8, seq); bb.putInt(12, rate)
        bb.putLong(16, monoUs); bb.putLong(24, wallUs); bb.putInt(32, payloadLen)
    }
    class Head {
        var type = 0; var channels = 1; var enc = ENC_PCM16; var seq = 0
        var rate = DEFAULT_RATE; var monoUs = 0L; var wallUs = 0L; var len = 0
    }
    fun readHead(bb: ByteBuffer, limit: Int, out: Head): Boolean {
        if (limit < HEADER) return false
        if (bb.getInt(0) != MAGIC) return false
        if (bb.get(4) != VERSION) return false
        out.type = bb.get(5).toInt() and 0xFF
        val ch = bb.get(6).toInt() and 0xFF
        out.channels = if (ch <= 0) 1 else ch
        out.enc = bb.get(7).toInt() and 0xFF
        out.seq = bb.getInt(8); out.rate = bb.getInt(12)
        out.monoUs = bb.getLong(16); out.wallUs = bb.getLong(24); out.len = bb.getInt(32)
        if (out.len < 0 || HEADER + out.len > limit) return false
        return true
    }
    fun seqDiff(a: Int, b: Int): Int = a - b

    fun safePort(value: Int): Int =
        if (value in 1..65535) value else DEFAULT_PORT
}
