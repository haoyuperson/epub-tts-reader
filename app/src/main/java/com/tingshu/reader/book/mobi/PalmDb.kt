package com.tingshu.reader.book.mobi

import com.tingshu.reader.epub.BookParseException
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile

/**
 * Random access to the records of a Palm database file (the container of MOBI / AZW / AZW3 and
 * PalmDOC books). Records are read on demand, so large books with many images are never loaded
 * into memory as a whole.
 *
 * Layout: a 78-byte header (name, attributes, dates, type + creator at offset 60, record count at
 * 76), followed by one 8-byte entry per record (4-byte offset, attributes, 3-byte unique id).
 */
internal class PalmDb private constructor(private val file: RandomAccessFile) : Closeable {

    val name: String
    val type: String
    val recordCount: Int
    private val offsets: LongArray

    init {
        val length = file.length()
        if (length < HEADER_SIZE) throw BookParseException("File is too short for a PalmDB header")
        val header = ByteArray(HEADER_SIZE)
        file.seek(0)
        file.readFully(header)
        name = String(header, 0, 32, Charsets.ISO_8859_1).substringBefore('\u0000')
        type = String(header, 60, 8, Charsets.ISO_8859_1)
        recordCount = header.u16(76)
        if (recordCount == 0) throw BookParseException("The PalmDB file has no records")
        if (HEADER_SIZE + recordCount * 8L > length) throw BookParseException("Truncated PalmDB record list")
        val list = ByteArray(recordCount * 8)
        file.readFully(list)
        offsets = LongArray(recordCount + 1) { i ->
            if (i == recordCount) length else list.u32(i * 8)
        }
        for (i in 0 until recordCount) {
            if (offsets[i] > length || offsets[i] > offsets[i + 1] || offsets[i] < HEADER_SIZE) {
                throw BookParseException("Corrupt PalmDB record offsets")
            }
        }
    }

    fun recordSize(index: Int): Int = (offsets[index + 1] - offsets[index]).toInt()

    /** The bytes of record [index]; throws for an index outside the file. */
    fun record(index: Int): ByteArray {
        if (index !in 0 until recordCount) throw BookParseException("Record $index is missing")
        val size = offsets[index + 1] - offsets[index]
        if (size > MAX_RECORD_SIZE) throw BookParseException("Record $index is implausibly large")
        val bytes = ByteArray(size.toInt())
        file.seek(offsets[index])
        file.readFully(bytes)
        return bytes
    }

    fun recordOrNull(index: Int): ByteArray? = if (index in 0 until recordCount) record(index) else null

    override fun close() = file.close()

    companion object {
        private const val HEADER_SIZE = 78
        private const val MAX_RECORD_SIZE = 16L * 1024 * 1024

        fun open(file: File): PalmDb {
            val raf = RandomAccessFile(file, "r")
            return try {
                PalmDb(raf)
            } catch (e: Throwable) {
                raf.close()
                throw e
            }
        }
    }
}

internal fun ByteArray.u8(offset: Int): Int = this[offset].toInt() and 0xFF

internal fun ByteArray.u16(offset: Int): Int = (u8(offset) shl 8) or u8(offset + 1)

internal fun ByteArray.u32(offset: Int): Long =
    (u8(offset).toLong() shl 24) or (u8(offset + 1).toLong() shl 16) or
        (u8(offset + 2).toLong() shl 8) or u8(offset + 3).toLong()

internal fun ByteArray.ascii(offset: Int, length: Int): String =
    if (offset < 0 || offset + length > size) "" else String(this, offset, length, Charsets.ISO_8859_1)
