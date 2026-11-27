package com.tingshu.reader.tts

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Minimal RIFF/WAVE reader for the files written by `TextToSpeech.synthesizeToFile`.
 * Supports 8/16/24/32-bit integer PCM and 32-bit float, any channel count (mixed down to mono).
 * Streamed files with a zero or bogus data chunk length are read to the end.
 */
object WavReader {

    private const val FORMAT_PCM = 1
    private const val FORMAT_FLOAT = 3
    private const val FORMAT_EXTENSIBLE = 0xFFFE

    fun read(file: File): PcmAudio = file.inputStream().buffered().use { read(it) }

    fun read(stream: InputStream): PcmAudio {
        val input = DataInputStream(stream)
        val riff = ByteArray(12)
        input.readFully(riff)
        if (String(riff, 0, 4, Charsets.US_ASCII) != "RIFF" || String(riff, 8, 4, Charsets.US_ASCII) != "WAVE") {
            throw TtsException("Not a WAVE file")
        }
        var format = -1
        var channels = 1
        var sampleRate = 0
        var bitsPerSample = 16
        while (true) {
            val header = ByteArray(8)
            try {
                input.readFully(header)
            } catch (_: EOFException) {
                throw TtsException("WAVE file has no data chunk")
            }
            val id = String(header, 0, 4, Charsets.US_ASCII)
            val size = ByteBuffer.wrap(header, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
            when (id) {
                "fmt " -> {
                    val fmt = ByteArray(size.toInt())
                    input.readFully(fmt)
                    val b = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
                    format = b.getShort(0).toInt() and 0xFFFF
                    channels = (b.getShort(2).toInt() and 0xFFFF).coerceAtLeast(1)
                    sampleRate = b.getInt(4)
                    bitsPerSample = b.getShort(14).toInt() and 0xFFFF
                    if (format == FORMAT_EXTENSIBLE && fmt.size >= 26) {
                        format = b.getShort(24).toInt() and 0xFFFF
                    }
                    if (size % 2 == 1L) input.skipBytes(1)
                }
                "data" -> {
                    if (format < 0) throw TtsException("WAVE data before fmt chunk")
                    val bytes = readData(input, size)
                    return PcmAudio(decode(bytes, format, channels, bitsPerSample), sampleRate)
                }
                else -> {
                    var remaining = size + (size and 1L)
                    while (remaining > 0) {
                        val skipped = input.skip(remaining)
                        if (skipped <= 0) throw TtsException("Truncated WAVE chunk $id")
                        remaining -= skipped
                    }
                }
            }
        }
    }

    private fun readData(input: InputStream, declared: Long): ByteArray {
        val out = ByteArrayOutputStream(if (declared in 1..64_000_000) declared.toInt() else 64 * 1024)
        val buffer = ByteArray(16 * 1024)
        // Treat 0 and 0xFFFFFFFF as "unknown length": read until EOF.
        val limit = if (declared == 0L || declared == 0xFFFFFFFFL) Long.MAX_VALUE else declared
        var total = 0L
        while (total < limit) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), limit - total).toInt())
            if (read < 0) break
            out.write(buffer, 0, read)
            total += read
        }
        return out.toByteArray()
    }

    internal fun decode(bytes: ByteArray, format: Int, channels: Int, bits: Int): FloatArray {
        val bytesPerSample = bits / 8
        if (bytesPerSample == 0) throw TtsException("Unsupported bit depth $bits")
        val frameSize = bytesPerSample * channels
        val frames = bytes.size / frameSize
        val out = FloatArray(frames)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (frame in 0 until frames) {
            var sum = 0f
            for (ch in 0 until channels) {
                val offset = frame * frameSize + ch * bytesPerSample
                sum += when {
                    format == FORMAT_FLOAT && bits == 32 -> buf.getFloat(offset)
                    format == FORMAT_FLOAT && bits == 64 -> buf.getDouble(offset).toFloat()
                    format != FORMAT_PCM -> throw TtsException("Unsupported WAVE format $format")
                    bits == 8 -> ((bytes[offset].toInt() and 0xFF) - 128) / 128f
                    bits == 16 -> buf.getShort(offset) / 32768f
                    bits == 24 -> {
                        val v = (bytes[offset].toInt() and 0xFF) or
                            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                            (bytes[offset + 2].toInt() shl 16)
                        v / 8388608f
                    }
                    bits == 32 -> buf.getInt(offset) / 2147483648f
                    else -> throw TtsException("Unsupported bit depth $bits")
                }
            }
            out[frame] = sum / channels
        }
        return out
    }
}
