package com.tingshu.reader.book.mobi

import com.tingshu.reader.epub.BookParseException
import java.io.ByteArrayOutputStream

/** Decompresses one text record of a MOBI / PalmDOC book. */
internal fun interface RecordDecompressor {
    fun decompress(data: ByteArray): ByteArray
}

internal object PalmDocLz77 : RecordDecompressor {
    /**
     * PalmDOC compression (LZ77 variant):
     * - `0x00`, `0x09..0x7F`: literal byte
     * - `0x01..0x08`: copy the next 1–8 bytes literally
     * - `0x80..0xBF`: with the next byte, 14 bits: 11-bit distance and 3-bit length (+3) back-reference
     * - `0xC0..0xFF`: a space followed by the character `byte xor 0x80`
     */
    override fun decompress(data: ByteArray): ByteArray {
        val out = ByteArray(maxOf(data.size * 8, 16))
        var buffer = out
        var o = 0
        fun ensure(extra: Int) {
            if (o + extra > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, o + extra))
        }
        var i = 0
        while (i < data.size) {
            val c = data[i++].toInt() and 0xFF
            when {
                c in 1..8 -> {
                    val n = minOf(c, data.size - i)
                    ensure(n)
                    System.arraycopy(data, i, buffer, o, n)
                    o += n
                    i += n
                }
                c < 0x80 -> {
                    ensure(1)
                    buffer[o++] = c.toByte()
                }
                c >= 0xC0 -> {
                    ensure(2)
                    buffer[o++] = ' '.code.toByte()
                    buffer[o++] = (c xor 0x80).toByte()
                }
                else -> {
                    if (i >= data.size) break
                    val pair = (c shl 8) or (data[i++].toInt() and 0xFF)
                    val distance = (pair shr 3) and 0x7FF
                    val length = (pair and 7) + 3
                    if (distance == 0 || distance > o) throw BookParseException("Corrupt PalmDOC compressed data")
                    ensure(length)
                    // Byte by byte: source and destination may overlap.
                    for (k in 0 until length) {
                        buffer[o] = buffer[o - distance]
                        o++
                    }
                }
            }
        }
        return buffer.copyOf(o)
    }
}

/**
 * Mobipocket HUFF/CDIC decompression (compression type 17480, "DH").
 *
 * The HUFF record holds a 256-entry lookup table indexed by the next 8 bits of input (code length,
 * terminal flag, max code) and min/max code tables for codes longer than 8 bits; the CDIC records
 * hold the phrase dictionary. A phrase whose flag bit is clear is itself compressed and is expanded
 * recursively (and memoised). Follows the format as implemented by calibre and mobiunpack.
 */
internal class HuffCdicDecompressor(huff: ByteArray, cdics: List<ByteArray>) : RecordDecompressor {

    private val dict1Length = IntArray(256)
    private val dict1Terminal = BooleanArray(256)
    private val dict1MaxCode = LongArray(256)
    private val minCode = LongArray(33)
    private val maxCode = LongArray(33)
    private val phrases = ArrayList<ByteArray?>()
    private val phraseLiteral = ArrayList<Boolean>()
    private var depth = 0

    init {
        if (huff.ascii(0, 4) != "HUFF" || huff.size < 24) throw invalid()
        val off1 = huff.u32(8).toInt()
        val off2 = huff.u32(12).toInt()
        if (off1 < 0 || off1 + 256 * 4 > huff.size || off2 < 0 || off2 + 64 * 4 > huff.size) throw invalid()
        for (i in 0 until 256) {
            val v = huff.u32(off1 + i * 4)
            val length = (v and 0x1F).toInt()
            if (length == 0) throw invalid()
            dict1Length[i] = length
            dict1Terminal[i] = v and 0x80 != 0L
            dict1MaxCode[i] = (((v ushr 8) + 1) shl (32 - length)) - 1
        }
        for (length in 1..32) {
            val min = huff.u32(off2 + (length - 1) * 8)
            val max = huff.u32(off2 + (length - 1) * 8 + 4)
            minCode[length] = min shl (32 - length)
            maxCode[length] = ((max + 1) shl (32 - length)) - 1
        }
        for (cdic in cdics) loadCdic(cdic)
    }

    private fun loadCdic(cdic: ByteArray) {
        if (cdic.ascii(0, 4) != "CDIC" || cdic.size < 16) throw invalid()
        val total = cdic.u32(8)
        val bits = cdic.u32(12).toInt()
        if (bits !in 0..31) throw invalid()
        val n = minOf(1L shl bits, total - phrases.size).toInt()
        for (k in 0 until n) {
            val entry = 16 + k * 2
            if (entry + 2 > cdic.size) throw invalid()
            val off = 16 + cdic.u16(entry)
            if (off + 2 > cdic.size) throw invalid()
            val header = cdic.u16(off)
            val length = header and 0x7FFF
            if (off + 2 + length > cdic.size) throw invalid()
            phrases += cdic.copyOfRange(off + 2, off + 2 + length)
            phraseLiteral += header and 0x8000 != 0
        }
    }

    override fun decompress(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size * 3)
        unpack(data, out)
        return out.toByteArray()
    }

    private fun unpack(input: ByteArray, out: ByteArrayOutputStream) {
        if (++depth > 32) throw invalid()
        val data = input.copyOf(input.size + 8)
        var bitsLeft = input.size.toLong() * 8
        var pos = 0
        var x = readLong(data, pos)
        var n = 32
        while (true) {
            if (n <= 0) {
                pos += 4
                x = readLong(data, pos)
                n += 32
            }
            val code = (x ushr n) and 0xFFFFFFFFL
            val top = (code ushr 24).toInt()
            var length = dict1Length[top]
            var max = dict1MaxCode[top]
            if (!dict1Terminal[top]) {
                while (length < 32 && code < minCode[length]) length++
                max = maxCode[length]
            }
            n -= length
            bitsLeft -= length
            if (bitsLeft < 0) break
            val index = ((max - code) ushr (32 - length)).toInt()
            if (index !in phrases.indices) throw invalid()
            val phrase = phrases[index] ?: throw invalid() // null: a phrase that references itself
            if (phraseLiteral[index]) {
                out.write(phrase)
            } else {
                phrases[index] = null
                val expanded = ByteArrayOutputStream(phrase.size * 2)
                unpack(phrase, expanded)
                val bytes = expanded.toByteArray()
                phrases[index] = bytes
                phraseLiteral[index] = true
                out.write(bytes)
            }
        }
        depth--
    }

    private fun readLong(data: ByteArray, pos: Int): Long {
        var v = 0L
        for (k in 0 until 8) v = (v shl 8) or (data.getOrElse(pos + k) { 0 }.toLong() and 0xFF)
        return v
    }

    private fun invalid() = BookParseException("Corrupt HUFF/CDIC compression tables")
}
