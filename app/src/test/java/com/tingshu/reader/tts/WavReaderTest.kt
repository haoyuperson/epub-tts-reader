package com.tingshu.reader.tts

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavReaderTest {

    private fun wav(
        format: Int,
        channels: Int,
        rate: Int,
        bits: Int,
        data: ByteArray,
        declaredDataSize: Int = data.size,
        extraChunk: Boolean = false,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        fun le32(v: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
        fun le16(v: Int) = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(v.toShort()).array()
        out.write("RIFF".toByteArray()); out.write(le32(36 + data.size)); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); out.write(le32(16))
        out.write(le16(format)); out.write(le16(channels)); out.write(le32(rate))
        out.write(le32(rate * channels * bits / 8)); out.write(le16(channels * bits / 8)); out.write(le16(bits))
        if (extraChunk) {
            out.write("LIST".toByteArray()); out.write(le32(3)); out.write(byteArrayOf(1, 2, 3, 0))
        }
        out.write("data".toByteArray()); out.write(le32(declaredDataSize)); out.write(data)
        return out.toByteArray()
    }

    private fun shorts(vararg v: Int): ByteArray {
        val b = ByteBuffer.allocate(v.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        v.forEach { b.putShort(it.toShort()) }
        return b.array()
    }

    @Test
    fun reads16BitMono() {
        val audio = WavReader.read(ByteArrayInputStream(wav(1, 1, 22050, 16, shorts(0, 16384, -32768))))
        assertEquals(22050, audio.sampleRate)
        assertArrayEquals(floatArrayOf(0f, 0.5f, -1f), audio.samples, 1e-6f)
    }

    @Test
    fun mixesStereoDownAndSkipsUnknownChunks() {
        val data = shorts(16384, -16384, 32767, 32767)
        val audio = WavReader.read(ByteArrayInputStream(wav(1, 2, 16000, 16, data, extraChunk = true)))
        assertEquals(2, audio.samples.size)
        assertEquals(0f, audio.samples[0], 1e-6f)
        assertEquals(32767 / 32768f, audio.samples[1], 1e-6f)
    }

    @Test
    fun readsStreamedFileWithUnknownLength() {
        val audio = WavReader.read(ByteArrayInputStream(wav(1, 1, 24000, 16, shorts(1, 2, 3, 4), declaredDataSize = 0)))
        assertEquals(4, audio.samples.size)
        assertEquals(4 * 1000L / 24000, audio.durationMs)
    }

    @Test
    fun readsFloatAnd8Bit() {
        val floats = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putFloat(0.25f).putFloat(-0.75f).array()
        assertArrayEquals(
            floatArrayOf(0.25f, -0.75f),
            WavReader.read(ByteArrayInputStream(wav(3, 1, 8000, 32, floats))).samples,
            1e-6f,
        )
        assertArrayEquals(
            floatArrayOf(0f, -1f),
            WavReader.read(ByteArrayInputStream(wav(1, 1, 8000, 8, byteArrayOf(128.toByte(), 0)))).samples,
            1e-6f,
        )
    }

    @Test
    fun rejectsNonWave() {
        try {
            WavReader.read(ByteArrayInputStream("not a wave file at all".toByteArray()))
            fail()
        } catch (_: TtsException) {
        }
    }
}
