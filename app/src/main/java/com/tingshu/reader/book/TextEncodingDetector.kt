package com.tingshu.reader.book

import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.BitSet

/**
 * Detects the character encoding of plain-text books without any third-party dependency.
 *
 * Order of checks:
 * 1. Byte order mark (UTF-8, UTF-16 LE/BE, GB18030).
 * 2. UTF-16 without BOM, recognised by NUL bytes and confirmed by decoding both byte orders.
 * 3. Strict UTF-8 validation of the whole file (streamed, no allocation): legacy Chinese
 *    encodings practically never form valid multi-byte UTF-8.
 * 4. GB18030 (a superset of GBK / GB2312) versus Big5: both are decoded on a sample, and the one
 *    that yields more of the most frequent Chinese characters (simplified and traditional forms)
 *    and fewer invalid sequences wins. Misdecoded text produces rare characters instead.
 * 5. If neither produces any common Chinese character the text is treated as Windows-1252.
 */
object TextEncodingDetector {

    class Detection(val charset: Charset, val bomLength: Int) {
        override fun toString() = "${charset.name()} (BOM $bomLength)"
    }

    private const val SAMPLE_SIZE = 256 * 1024

    val GB18030: Charset = Charset.forName("GB18030")
    val BIG5: Charset = Charset.forName("Big5")
    val WINDOWS_1252: Charset = Charset.forName("windows-1252")

    fun detect(file: File): Detection {
        val sample = file.inputStream().use { readUpTo(it, SAMPLE_SIZE) }
        bom(sample)?.let { return it }
        utf16WithoutBom(sample)?.let { return Detection(it, 0) }
        val utf8 = file.inputStream().buffered(64 * 1024).use { isValidUtf8(it) }
        return if (utf8) Detection(Charsets.UTF_8, 0) else Detection(guessLegacy(sample), 0)
    }

    /** Same as [detect] for data already in memory. */
    fun detect(bytes: ByteArray): Detection {
        bom(bytes)?.let { return it }
        utf16WithoutBom(bytes)?.let { return Detection(it, 0) }
        if (isValidUtf8(bytes.inputStream())) return Detection(Charsets.UTF_8, 0)
        return Detection(guessLegacy(bytes.copyOf(minOf(bytes.size, SAMPLE_SIZE))), 0)
    }

    /** Whether the start of a file looks like text in some encoding rather than binary data. */
    fun looksLikeText(head: ByteArray): Boolean {
        if (head.isEmpty() || bom(head) != null) return true
        if (head.any { it == 0.toByte() }) return utf16WithoutBom(head) != null
        val control = head.count { b ->
            val v = b.toInt() and 0xFF
            v < 0x20 && v != 0x09 && v != 0x0A && v != 0x0D && v != 0x0C && v != 0x1A && v != 0x1B
        }
        return control * 100 <= head.size
    }

    private fun bom(bytes: ByteArray): Detection? {
        fun at(i: Int) = if (i < bytes.size) bytes[i].toInt() and 0xFF else -1
        return when {
            at(0) == 0xEF && at(1) == 0xBB && at(2) == 0xBF -> Detection(Charsets.UTF_8, 3)
            at(0) == 0xFF && at(1) == 0xFE -> Detection(Charsets.UTF_16LE, 2)
            at(0) == 0xFE && at(1) == 0xFF -> Detection(Charsets.UTF_16BE, 2)
            at(0) == 0x84 && at(1) == 0x31 && at(2) == 0x95 && at(3) == 0x33 -> Detection(GB18030, 4)
            else -> null
        }
    }

    /**
     * Text in legacy encodings and UTF-8 never contains NUL bytes, UTF-16 text almost always does
     * (every ASCII character, line breaks included). Both byte orders are decoded and the one
     * that yields mostly ASCII, CJK punctuation and common Chinese characters wins.
     */
    private fun utf16WithoutBom(sample: ByteArray): Charset? {
        val length = sample.size and 1.inv()
        if (length < 4) return null
        val zeros = (0 until length).count { sample[it] == 0.toByte() }
        if (zeros < 2) return null
        val even = sample.copyOf(length)
        return listOf(Charsets.UTF_16LE, Charsets.UTF_16BE)
            .map { it to decodeStats(even, it) }
            .filter { (_, stats) -> stats.errors == 0 && stats.plausible * 2 >= stats.total }
            .maxByOrNull { (_, stats) -> stats.plausible }
            ?.first
    }

    /** Strict UTF-8 validation: rejects overlong forms, surrogates and code points above U+10FFFF. */
    fun isValidUtf8(input: InputStream): Boolean {
        val buffer = ByteArray(64 * 1024)
        var pending = 0 // continuation bytes still expected
        var lo = 0x80
        var hi = 0xBF
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            for (i in 0 until read) {
                val b = buffer[i].toInt() and 0xFF
                if (pending > 0) {
                    if (b < lo || b > hi) return false
                    pending--
                    lo = 0x80
                    hi = 0xBF
                    continue
                }
                when (b) {
                    in 0x00..0x7F -> Unit
                    in 0xC2..0xDF -> pending = 1
                    0xE0 -> { pending = 2; lo = 0xA0 }
                    in 0xE1..0xEC, 0xEE, 0xEF -> pending = 2
                    0xED -> { pending = 2; hi = 0x9F }
                    0xF0 -> { pending = 3; lo = 0x90 }
                    in 0xF1..0xF3 -> pending = 3
                    0xF4 -> { pending = 3; hi = 0x8F }
                    else -> return false
                }
            }
        }
        // A sequence cut off by the end of the file is tolerated (truncated downloads).
        return true
    }

    private fun guessLegacy(sample: ByteArray): Charset {
        val gb = decodeStats(sample, GB18030)
        val big5 = decodeStats(sample, BIG5)
        if (gb.common == 0 && big5.common == 0) return WINDOWS_1252
        val gbScore = gb.common - 4 * gb.errors
        val big5Score = big5.common - 4 * big5.errors
        return if (big5Score > gbScore) BIG5 else GB18030
    }

    private class Stats(val common: Int, val plausible: Int, val total: Int, val errors: Int)

    private fun decodeStats(sample: ByteArray, charset: Charset): Stats {
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val input = ByteBuffer.wrap(sample)
        val output = CharBuffer.allocate(8 * 1024)
        var common = 0
        var plausible = 0
        var total = 0
        var errors = 0
        while (true) {
            // endOfInput = false: a multi-byte sequence cut by the sample boundary is not an error.
            val result = decoder.decode(input, output, false)
            output.flip()
            while (output.hasRemaining()) {
                val c = output.get()
                total++
                if (COMMON_CHINESE.get(c.code)) {
                    common++
                    plausible++
                } else if ((c in ' '..'~') || c == '\n' || c == '\r' || c == '\t' ||
                    c in '\u3000'..'\u303F' || c in '\uFF00'..'\uFFEF'
                ) {
                    plausible++
                }
            }
            output.clear()
            when {
                result.isError -> {
                    errors++
                    input.position(input.position() + result.length())
                }
                result.isUnderflow -> break
            }
        }
        return Stats(common, plausible, total, errors)
    }

    private fun readUpTo(input: InputStream, limit: Int): ByteArray {
        val buffer = ByteArray(limit)
        var total = 0
        while (total < limit) {
            val read = input.read(buffer, total, limit - total)
            if (read < 0) break
            total += read
        }
        return if (total == limit) buffer else buffer.copyOf(total)
    }

    /**
     * About 500 of the most frequent Chinese characters, plus the traditional forms of the
     * simplified ones, plus full-width punctuation. Correctly decoded Chinese text is dense in
     * these; text decoded with the wrong one of GB18030 / Big5 is not.
     */
    private val COMMON_CHINESE: BitSet = BitSet(0x10000).apply {
        val chars = "的一是不了人我在有他这中大来上国个到说们为子和你地出道也时年得就那要下以生会自着去之过" +
            "家学对可她里后小么心多天而能好都然没日于起还发成事只作当想看文无开手十用主行方又如前所本见经" +
            "头面公同三已老从动两长知民样现分将外但身些与高意进把法此实回二理美点月明其种声全工己话儿者向" +
            "情部正名定女问力机给等几很业最间新什打便位因重被走电四第门相次东政海口使教西再平真听世气信北" +
            "少关并内加化由却代军产入先山五太水万市眼体别处总才场师书比住员九笑性通目华报立马命张活难神数" +
            "件安表原车白应路期叫死常提感金何更反合放做系计或司利受光王果亲界及今京务制解各任至清物台象记" +
            "边共风战干接它许八特觉望直服毛林题建南度统色字请交爱让认算论百吃义科怎元社术结六功指思非流每" +
            "青管夫连远资队跟带花快条院变联言权往展该领传近留红治决周保达办运武半候七必城父强步完革深区即" +
            "求品士转量空甚众技轻程告江语英基派满式李息写呢识极令黄德收脸钱党倒未持取设始版双历越史商千片" +
            "容研像找友孩站广改议形委早房音火际则首单据导影失拿网香似斯专石若兵弟谁校读志飞观争究包组造落" +
            "视济喜离虽坐集编宝谈府拉黑且随格尽剑讲布杀微怕母调局根曾准团段终乐切级克精哪官示冷吧啊吗呀" +
            "這個們來國為說時會對發後過裡麼見經頭從動兩長樣現將與點種話兒還沒當學開問業間電總場師書處員報" +
            "車應覺邊戰幹認論義樂實際聽讓無區號東氣門們進體機給頭聲幾愛親關係條師氣錢視讀話飛觀爭變聯權傳" +
            "，。！？、：；“”‘’（）《》…—"
        chars.forEach { set(it.code) }
    }
}
