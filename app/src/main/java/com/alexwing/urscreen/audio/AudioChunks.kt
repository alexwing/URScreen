package com.alexwing.urscreen.audio

/** Un trozo de audio PCM de 16 bits intercalado (L,R,L,R...) con su número de secuencia. */
class AudioChunk(val seq: Long, val pcm: ByteArray)

object AudioChunks {
    /** Cabecera de cada registro: seq (u32) + longitud (u16). */
    private const val HEADER_SIZE = 6

    /** Registros seguidos [seq: u32 little-endian][bytes: u16 little-endian][pcm: `bytes` bytes]. Devuelve los registros completos y válidos, en orden; se detiene en el primero incompleto o con bytes == 0 o impar (el resto se ignora). */
    fun parse(data: ByteArray): List<AudioChunk> {
        val out = ArrayList<AudioChunk>()
        var pos = 0
        while (pos + HEADER_SIZE <= data.size) {
            val seq = readU32(data, pos)
            val bytes = readU16(data, pos + 4)
            if (bytes == 0 || bytes % 2 != 0) break
            val start = pos + HEADER_SIZE
            if (start + bytes > data.size) break
            out.add(AudioChunk(seq, data.copyOfRange(start, start + bytes)))
            pos = start + bytes
        }
        return out
    }

    private fun readU16(d: ByteArray, o: Int): Int =
        (d[o].toInt() and 0xFF) or ((d[o + 1].toInt() and 0xFF) shl 8)

    private fun readU32(d: ByteArray, o: Int): Long =
        readU16(d, o).toLong() or (readU16(d, o + 2).toLong() shl 16)
}
