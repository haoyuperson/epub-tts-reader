package com.tingshu.reader.book.mobi

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset

/**
 * Writes small but structurally valid MOBI / PalmDB files for tests: PalmDB header and record
 * list, record 0 with PalmDOC + MOBI + EXTH headers and the full name, text records (optionally
 * PalmDOC- or HUFF/CDIC-compressed, optionally with trailing entries), a cover image record and,
 * for KF8, an FDST record.
 */
object MobiFixtures {

    const val NONE = 1
    const val PALMDOC = 2
    const val HUFF_CDIC = 17480

    /** A tiny valid-looking JPEG header; the parser only checks the magic bytes. */
    val JPEG_BYTES = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0x10, 'J'.code.toByte(), 'F'.code.toByte())

    class Options(
        val html: String,
        val compression: Int = NONE,
        val encoding: Int = 65001,
        val title: String? = null,
        val fullName: String = "Test Book",
        val author: String? = null,
        val encryption: Int = 0,
        val cover: ByteArray? = null,
        /** MOBI extra data flags; bit 0 (multibyte) and bit 1 (one extra entry) are written. */
        val extraFlags: Int = 0,
        val version: Int = 6,
        /** KF8 only: byte length of the first (text) flow; the rest of [html] becomes a second flow. */
        val firstFlowLength: Int? = null,
        val recordSize: Int = 4096,
        val palmName: String = "Test_Book",
    )

    fun write(dir: File, name: String, options: Options): File =
        File(dir, name).apply { writeBytes(build(options)) }

    fun build(o: Options): ByteArray {
        val charset = if (o.encoding == 1252) Charset.forName("windows-1252") else Charsets.UTF_8
        val text = o.html.toByteArray(charset)
        val chunks = text.toList().chunked(o.recordSize).map { it.toByteArray() }

        val huffRecords = if (o.compression == HUFF_CDIC) listOf(huffRecord(), cdicRecord()) else emptyList()
        val textRecords = chunks.map { chunk ->
            val compressed = when (o.compression) {
                PALMDOC -> palmDocCompress(chunk)
                HUFF_CDIC -> huffEncode(chunk)
                else -> chunk
            }
            compressed + trailingEntries(o.extraFlags)
        }

        val firstImage = 1 + textRecords.size
        val imageRecords = listOfNotNull(o.cover)
        val huffIndex = firstImage + imageRecords.size
        val fdstIndex = huffIndex + huffRecords.size
        val fdst = o.firstFlowLength?.let { fdstRecord(it, text.size) }

        val record0 = record0(o, charset, text.size, textRecords.size, firstImage.takeIf { imageRecords.isNotEmpty() },
            huffIndex.takeIf { huffRecords.isNotEmpty() }, huffRecords.size, fdstIndex.takeIf { fdst != null })
        val records = listOf(record0) + textRecords + imageRecords + huffRecords + listOfNotNull(fdst)
        return palmDb(o.palmName, records)
    }

    // ---------------------------------------------------------------- containers

    private fun palmDb(name: String, records: List<ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        val nameBytes = name.toByteArray(Charsets.ISO_8859_1).copyOf(32)
        out.write(nameBytes)
        out.u16(0); out.u16(0) // attributes, version
        out.u32(0); out.u32(0); out.u32(0) // dates
        out.u32(0); out.u32(0); out.u32(0) // modification number, app info, sort info
        out.write("BOOKMOBI".toByteArray(Charsets.ISO_8859_1))
        out.u32(records.size * 2L - 1) // unique id seed
        out.u32(0) // next record list
        out.u16(records.size)
        var offset = 78L + records.size * 8 + 2
        records.forEachIndexed { i, record ->
            out.u32(offset)
            out.u32(i * 2L) // attributes + unique id
            offset += record.size
        }
        out.u16(0) // gap to data
        records.forEach { out.write(it) }
        return out.toByteArray()
    }

    private fun record0(
        o: Options,
        charset: Charset,
        textLength: Int,
        textRecordCount: Int,
        firstImage: Int?,
        huffIndex: Int?,
        huffCount: Int,
        fdstIndex: Int?,
    ): ByteArray {
        val exth = exth(o, charset)
        val fullName = o.fullName.toByteArray(charset)
        val headerLength = 0xE8
        val fullNameOffset = 16 + headerLength + exth.size

        val out = ByteArrayOutputStream()
        // PalmDOC header
        out.u16(o.compression)
        out.u16(0)
        out.u32(textLength.toLong())
        out.u16(textRecordCount)
        out.u16(o.recordSize)
        out.u16(o.encryption)
        out.u16(0)
        // MOBI header (offsets below are relative to the start of record 0)
        val mobi = ByteArray(headerLength)
        fun put(offset: Int, value: Long) {
            val i = offset - 16
            mobi[i] = (value ushr 24).toByte(); mobi[i + 1] = (value ushr 16).toByte()
            mobi[i + 2] = (value ushr 8).toByte(); mobi[i + 3] = value.toByte()
        }
        "MOBI".toByteArray(Charsets.ISO_8859_1).copyInto(mobi, 0)
        put(20, headerLength.toLong())
        put(24, 2) // mobi book
        put(28, o.encoding.toLong())
        put(32, 0x12345678)
        put(36, o.version.toLong())
        for (offset in 40 until 80 step 4) put(offset, 0xFFFFFFFFL)
        put(80, (textRecordCount + 1).toLong())
        put(84, fullNameOffset.toLong())
        put(88, fullName.size.toLong())
        put(92, 4) // locale
        put(104, o.version.toLong())
        put(108, firstImage?.toLong() ?: 0xFFFFFFFFL)
        put(112, huffIndex?.toLong() ?: 0)
        put(116, huffCount.toLong())
        put(128, if (exth.isNotEmpty()) 0x50 else 0)
        put(164, 0xFFFFFFFFL)
        put(168, 0xFFFFFFFFL) // DRM offset
        put(172, 0) // DRM count
        if (o.version >= 8) {
            put(192, fdstIndex?.toLong() ?: 0xFFFFFFFFL)
            put(196, if (fdstIndex != null) 2 else 1)
        } else {
            put(192, (1L shl 16) or textRecordCount.toLong()) // first / last content record
            put(196, 1)
        }
        put(200, 0xFFFFFFFFL)
        put(204, 1)
        put(208, 0xFFFFFFFFL)
        put(212, 1)
        put(224, 0xFFFFFFFFL)
        put(232, 0xFFFFFFFFL)
        put(236, 0xFFFFFFFFL)
        put(240, o.extraFlags.toLong())
        out.write(mobi)
        out.write(exth)
        out.write(fullName)
        out.write(ByteArray(4 - (out.size() % 4) + 4)) // padding, at least two zero bytes
        return out.toByteArray()
    }

    private fun exth(o: Options, charset: Charset): ByteArray {
        val entries = mutableListOf<Pair<Int, ByteArray>>()
        o.author?.let { entries += 100 to it.toByteArray(charset) }
        o.title?.let { entries += 503 to it.toByteArray(charset) }
        if (o.cover != null) entries += 201 to byteArrayOf(0, 0, 0, 0)
        entries += 524 to "zh".toByteArray(charset)
        val body = ByteArrayOutputStream()
        entries.forEach { (type, data) ->
            body.u32(type.toLong())
            body.u32(8L + data.size)
            body.write(data)
        }
        val unpadded = 12 + body.size()
        val padding = (4 - unpadded % 4) % 4
        val out = ByteArrayOutputStream()
        out.write("EXTH".toByteArray(Charsets.ISO_8859_1))
        out.u32(unpadded.toLong())
        out.u32(entries.size.toLong())
        out.write(body.toByteArray())
        out.write(ByteArray(padding))
        return out.toByteArray()
    }

    private fun trailingEntries(flags: Int): ByteArray {
        val out = ByteArrayOutputStream()
        // Multibyte overlap (bit 0) sits directly after the text: one byte whose low 2 bits + 1 = its size.
        if (flags and 1 != 0) out.write(0x00)
        // Entry for bit 1: two junk bytes plus the backward-encoded size byte (0x80 | 3).
        if (flags and 2 != 0) out.write(byteArrayOf(0x55, 0x66, 0x83.toByte()))
        return out.toByteArray()
    }

    private fun fdstRecord(firstFlowLength: Int, total: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("FDST".toByteArray(Charsets.ISO_8859_1))
        out.u32(12)
        out.u32(2)
        out.u32(0); out.u32(firstFlowLength.toLong())
        out.u32(firstFlowLength.toLong()); out.u32(total.toLong())
        return out.toByteArray()
    }

    // ---------------------------------------------------------------- PalmDOC compression

    /** A straightforward PalmDOC (LZ77) compressor producing every token type the format has. */
    fun palmDocCompress(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 0
        val n = input.size
        while (i < n) {
            // Back-reference: longest match of 3..10 bytes within the last 2047 bytes.
            var bestLength = 0
            var bestDistance = 0
            if (i + 3 <= n) {
                for (distance in 1..minOf(i, 2047)) {
                    var length = 0
                    while (length < 10 && i + length < n && input[i + length] == input[i - distance + length]) length++
                    if (length > bestLength) {
                        bestLength = length
                        bestDistance = distance
                    }
                }
            }
            if (bestLength >= 3) {
                val token = 0x8000 or (bestDistance shl 3) or (bestLength - 3)
                out.write(token ushr 8)
                out.write(token and 0xFF)
                i += bestLength
                continue
            }
            val c = input[i].toInt() and 0xFF
            if (c == 0x20 && i + 1 < n && (input[i + 1].toInt() and 0xFF) in 0x40..0x7F) {
                out.write((input[i + 1].toInt() and 0xFF) xor 0x80)
                i += 2
                continue
            }
            if (c in 1..8 || c >= 0x80) {
                var run = 0
                while (run < 8 && i + run < n && (input[i + run].toInt() and 0xFF).let { it in 1..8 || it >= 0x80 }) run++
                out.write(run)
                out.write(input, i, run)
                i += run
                continue
            }
            out.write(c)
            i++
        }
        return out.toByteArray()
    }

    // ---------------------------------------------------------------- HUFF/CDIC

    /**
     * A minimal HUFF/CDIC dictionary: every code is 8 bits; code `c` selects phrase `255 - c`.
     * Phrase `b` (1..255) is the literal byte `b`; phrase 0 is a *compressed* phrase expanding to
     * [HUFF_PHRASE], which exercises the recursive expansion.
     */
    val HUFF_PHRASE: ByteArray = "的".toByteArray(Charsets.UTF_8)

    private fun huffRecord(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("HUFF".toByteArray(Charsets.ISO_8859_1))
        out.u32(24)
        out.u32(24) // table 1 offset
        out.u32(24 + 1024L) // table 2 offset
        out.u32(0); out.u32(0)
        repeat(256) { out.u32((255L shl 8) or 0x80 or 8) } // length 8, terminal, max code 255
        repeat(64) { out.u32(0) }
        return out.toByteArray()
    }

    private fun cdicRecord(): ByteArray {
        val phrases = (0 until 256).map { index ->
            if (index == 0) {
                val compressed = ByteArray(HUFF_PHRASE.size) { (255 - (HUFF_PHRASE[it].toInt() and 0xFF)).toByte() }
                compressed to false
            } else {
                byteArrayOf(index.toByte()) to true
            }
        }
        val offsets = ByteArrayOutputStream()
        val data = ByteArrayOutputStream()
        val base = 256 * 2
        phrases.forEach { (bytes, literal) ->
            offsets.u16(base + data.size())
            data.u16((if (literal) 0x8000 else 0) or bytes.size)
            data.write(bytes)
        }
        val out = ByteArrayOutputStream()
        out.write("CDIC".toByteArray(Charsets.ISO_8859_1))
        out.u32(16)
        out.u32(256)
        out.u32(8)
        out.write(offsets.toByteArray())
        out.write(data.toByteArray())
        return out.toByteArray()
    }

    private fun huffEncode(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < input.size) {
            if (i + HUFF_PHRASE.size <= input.size && HUFF_PHRASE.indices.all { input[i + it] == HUFF_PHRASE[it] }) {
                out.write(255) // phrase 0
                i += HUFF_PHRASE.size
            } else {
                val b = input[i].toInt() and 0xFF
                require(b != 0) { "NUL cannot be encoded by this test dictionary" }
                out.write(255 - b)
                i++
            }
        }
        return out.toByteArray()
    }

    // ---------------------------------------------------------------- helpers

    private fun ByteArrayOutputStream.u16(value: Int) {
        write(value ushr 8 and 0xFF)
        write(value and 0xFF)
    }

    private fun ByteArrayOutputStream.u32(value: Long) {
        write((value ushr 24).toInt() and 0xFF)
        write((value ushr 16).toInt() and 0xFF)
        write((value ushr 8).toInt() and 0xFF)
        write(value.toInt() and 0xFF)
    }
}
