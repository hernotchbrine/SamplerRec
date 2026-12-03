package com.sampler.rec

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Écrit un WAV PCM 16 bits (compatible MPC). L'en-tête est corrigé à la fermeture. */
class WavWriter(file: File, private val rate: Int, private val channels: Int) {
    private val raf = RandomAccessFile(file, "rw")
    private var bytes = 0L

    init {
        raf.setLength(0)
        raf.write(ByteArray(44))
    }

    fun write(b: ByteArray, n: Int) {
        raf.write(b, 0, n)
        bytes += n
    }

    fun close() {
        val bb = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()); bb.putInt((36 + bytes).toInt())
        bb.put("WAVE".toByteArray()); bb.put("fmt ".toByteArray())
        bb.putInt(16); bb.putShort(1); bb.putShort(channels.toShort())
        bb.putInt(rate); bb.putInt(rate * channels * 2)
        bb.putShort((channels * 2).toShort()); bb.putShort(16)
        bb.put("data".toByteArray()); bb.putInt(bytes.toInt())
        raf.seek(0); raf.write(bb.array()); raf.close()
    }
}
