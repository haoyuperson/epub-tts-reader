package com.tingshu.reader.epub

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.InputStream
import java.net.URLDecoder
import java.util.zip.ZipFile

/**
 * Parser for EPUB 2 and EPUB 3 publications.
 *
 * container.xml -> OPF (metadata / manifest / spine) -> table of contents (nav.xhtml or toc.ncx)
 * -> chapter XHTML converted to plain-text paragraphs, plus the cover image.
 *
 * @param pullParserFactory creates namespace-aware XML pull parsers. The default uses the
 * platform implementation; JVM unit tests inject a standalone one.
 */
class EpubParser(
    private val pullParserFactory: () -> XmlPullParser = ::platformPullParser,
) {

    fun parse(file: File): ParsedBook {
        val zip = try {
            ZipFile(file)
        } catch (e: Exception) {
            throw BookParseException("Not a valid EPUB (zip) file", e)
        }
        return zip.use { parse(ZipArchive(it)) }
    }

    internal fun parse(archive: ZipArchive): ParsedBook {
        val opfPath = readContainer(archive)
        val opf = readOpf(archive, opfPath)

        val tocByHref: Map<String, String> = linkedMapOf<String, String>().also { map ->
            opf.rawToc.forEach { entry -> map.putIfAbsent(entry.href, entry.title) }
        }

        val chapters = mutableListOf<BookChapter>()
        // Spine index -> chapter index (for TOC entries pointing at dropped documents).
        val spineToChapter = IntArray(opf.spine.size) { -1 }
        opf.spine.forEachIndexed { spineIndex, item ->
            val html = archive.readText(item.href) ?: return@forEachIndexed
            val extracted = HtmlTextExtractor.extract(html)
            if (extracted.paragraphs.isEmpty()) return@forEachIndexed
            val title = tocByHref[item.href] ?: extracted.headings.firstOrNull()
            spineToChapter[spineIndex] = chapters.size
            chapters += BookChapter(
                index = chapters.size,
                href = item.href,
                title = title?.takeIf { it.isNotBlank() },
                paragraphs = extracted.paragraphs,
            )
        }
        if (chapters.isEmpty()) throw BookParseException("The book contains no readable text")

        val spineIndexByHref = opf.spine.withIndex().associate { (i, item) -> item.href to i }
        val toc = opf.rawToc.mapNotNull { entry ->
            val spineIndex = spineIndexByHref[entry.href] ?: return@mapNotNull null
            // Map to the first readable chapter at or after the referenced document.
            val chapterIndex = (spineIndex until spineToChapter.size)
                .map { spineToChapter[it] }
                .firstOrNull { it >= 0 } ?: return@mapNotNull null
            TocEntry(entry.title, chapterIndex, entry.depth)
        }.ifEmpty {
            chapters.map { TocEntry(it.title ?: "", it.index, 0) }.filter { it.title.isNotEmpty() }
        }

        val cover = opf.coverHref?.let { href ->
            archive.readBytes(href)?.let { CoverImage(opf.mediaTypes[href] ?: guessMediaType(href), it) }
        } ?: findCoverInFirstDocument(archive, opf)

        return ParsedBook(opf.metadata, chapters, toc, cover)
    }

    // ---------------------------------------------------------------- container.xml

    private fun readContainer(archive: ZipArchive): String {
        val stream = archive.open(CONTAINER_PATH)
            ?: throw BookParseException("META-INF/container.xml is missing")
        stream.use { input ->
            val parser = newParser(input)
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == XmlPullParser.START_TAG && parser.name == "rootfile") {
                    val mediaType = parser.getAttributeValue(null, "media-type")
                    val path = parser.getAttributeValue(null, "full-path")
                    if (!path.isNullOrBlank() &&
                        (mediaType == null || mediaType == "application/oebps-package+xml")
                    ) {
                        return path.trimStart('/')
                    }
                }
            }
        }
        throw BookParseException("container.xml does not reference a package document")
    }

    // ---------------------------------------------------------------- OPF

    private class ManifestItem(val id: String, val href: String, val mediaType: String, val properties: Set<String>)
    private class RawTocEntry(val title: String, val href: String, val depth: Int)

    private class Opf(
        val metadata: BookMetadata,
        val spine: List<ManifestItem>,
        val rawToc: List<RawTocEntry>,
        val coverHref: String?,
        val mediaTypes: Map<String, String>,
        val manifest: List<ManifestItem>,
    )

    private fun readOpf(archive: ZipArchive, opfPath: String): Opf {
        val stream = archive.open(opfPath) ?: throw BookParseException("Package document $opfPath is missing")
        val baseDir = opfPath.substringBeforeLast('/', "")

        var version = 2
        var title: String? = null
        var author: String? = null
        var language: String? = null
        var identifier: String? = null
        var coverId: String? = null
        var tocId: String? = null
        val manifest = linkedMapOf<String, ManifestItem>()
        val spineIds = mutableListOf<String>()

        stream.use { input ->
            val parser = newParser(input)
            var inMetadata = false
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                when (parser.eventType) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "package" -> version = parser.getAttributeValue(null, "version")
                            ?.substringBefore('.')?.toIntOrNull() ?: 2
                        "metadata" -> inMetadata = true
                        "title" -> if (inMetadata && title == null) title = parser.readText()
                        "creator" -> if (inMetadata && author == null) author = parser.readText()
                        "language" -> if (inMetadata && language == null) language = parser.readText()
                        "identifier" -> if (inMetadata && identifier == null) identifier = parser.readText()
                        "meta" -> if (inMetadata && parser.getAttributeValue(null, "name") == "cover") {
                            coverId = parser.getAttributeValue(null, "content")
                        }
                        "item" -> {
                            val id = parser.getAttributeValue(null, "id")
                            val href = parser.getAttributeValue(null, "href")
                            if (id != null && href != null) {
                                manifest[id] = ManifestItem(
                                    id = id,
                                    href = resolvePath(baseDir, href),
                                    mediaType = parser.getAttributeValue(null, "media-type").orEmpty(),
                                    properties = parser.getAttributeValue(null, "properties")
                                        ?.split(' ')?.filter { it.isNotBlank() }?.toSet().orEmpty(),
                                )
                            }
                        }
                        "spine" -> tocId = parser.getAttributeValue(null, "toc")
                        "itemref" -> {
                            val idref = parser.getAttributeValue(null, "idref")
                            val linear = parser.getAttributeValue(null, "linear")
                            if (idref != null && linear != "no") spineIds += idref
                        }
                    }
                    XmlPullParser.END_TAG -> if (parser.name == "metadata") inMetadata = false
                }
            }
        }

        val spine = spineIds.mapNotNull { manifest[it] }
            .filter { it.mediaType.isEmpty() || it.mediaType.contains("html") || it.mediaType.contains("xml") }
        if (spine.isEmpty()) throw BookParseException("The package document has an empty spine")

        val navItem = manifest.values.firstOrNull { "nav" in it.properties }
        val ncxItem = tocId?.let { manifest[it] }
            ?: manifest.values.firstOrNull { it.mediaType == "application/x-dtbncx+xml" }
        val rawToc = navItem?.let { readNav(archive, it.href) }?.takeIf { it.isNotEmpty() }
            ?: ncxItem?.let { readNcx(archive, it.href) }
            ?: emptyList()

        val coverItem = manifest.values.firstOrNull { "cover-image" in it.properties }
            ?: coverId?.let { manifest[it] }?.takeIf { it.mediaType.startsWith("image/") }
            ?: manifest.values.firstOrNull {
                it.mediaType.startsWith("image/") && it.id.contains("cover", ignoreCase = true)
            }
            ?: manifest.values.firstOrNull {
                it.mediaType.startsWith("image/") &&
                    it.href.substringAfterLast('/').contains("cover", ignoreCase = true)
            }

        return Opf(
            metadata = BookMetadata(
                title = title?.takeIf { it.isNotBlank() },
                author = author?.takeIf { it.isNotBlank() },
                language = language,
                identifier = identifier,
                version = version,
            ),
            spine = spine,
            rawToc = rawToc,
            coverHref = coverItem?.href,
            mediaTypes = manifest.values.associate { it.href to it.mediaType },
            manifest = manifest.values.toList(),
        )
    }

    // ---------------------------------------------------------------- EPUB 3 nav document

    private fun readNav(archive: ZipArchive, navPath: String): List<RawTocEntry> {
        val html = archive.readText(navPath) ?: return emptyList()
        val document = Jsoup.parse(html, "", Parser.htmlParser())
        val navs = document.getElementsByTag("nav")
        val tocNav = navs.firstOrNull { nav ->
            nav.attributes().any { it.key.endsWith("type") && it.value.split(' ').contains("toc") }
        } ?: navs.firstOrNull() ?: return emptyList()
        val list = tocNav.children().firstOrNull { it.normalName() == "ol" || it.normalName() == "ul" }
            ?: return emptyList()
        val baseDir = navPath.substringBeforeLast('/', "")
        val result = mutableListOf<RawTocEntry>()
        fun walk(ol: Element, depth: Int) {
            for (li in ol.children()) {
                if (li.normalName() != "li") continue
                val label = li.children().firstOrNull { it.normalName() == "a" || it.normalName() == "span" }
                val title = label?.text()?.trim().orEmpty()
                val href = label?.takeIf { it.normalName() == "a" }?.attr("href").orEmpty()
                if (title.isNotEmpty() && href.isNotEmpty()) {
                    result += RawTocEntry(title, resolvePath(baseDir, href), depth)
                }
                li.children().filter { it.normalName() == "ol" || it.normalName() == "ul" }
                    .forEach { walk(it, depth + 1) }
            }
        }
        walk(list, 0)
        return result
    }

    // ---------------------------------------------------------------- EPUB 2 NCX

    private fun readNcx(archive: ZipArchive, ncxPath: String): List<RawTocEntry> {
        val stream = archive.open(ncxPath) ?: return emptyList()
        val baseDir = ncxPath.substringBeforeLast('/', "")
        val result = mutableListOf<RawTocEntry>()
        stream.use { input ->
            val parser = newParser(input)
            var depth = -1
            var inNavMap = false
            // Pending entry per depth: a navPoint's label and src may come in any order.
            val pendingTitle = mutableListOf<String?>()
            val pendingIndex = mutableListOf<Int>()
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                when (parser.eventType) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "navMap" -> inNavMap = true
                        "navPoint" -> if (inNavMap) {
                            depth++
                            pendingTitle += null
                            // Reserve the slot so that parents precede their children.
                            pendingIndex += result.size
                            result += RawTocEntry("", "", depth)
                        }
                        "text" -> if (inNavMap && depth >= 0 && pendingTitle[depth] == null) {
                            pendingTitle[depth] = parser.readText()
                        }
                        "content" -> if (inNavMap && depth >= 0) {
                            val src = parser.getAttributeValue(null, "src")
                            val slot = pendingIndex[depth]
                            if (src != null && result[slot].href.isEmpty()) {
                                result[slot] = RawTocEntry(
                                    pendingTitle[depth] ?: "",
                                    resolvePath(baseDir, src),
                                    depth,
                                )
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> when (parser.name) {
                        "navMap" -> inNavMap = false
                        "navPoint" -> if (inNavMap && depth >= 0) {
                            val slot = pendingIndex.removeAt(depth)
                            val title = pendingTitle.removeAt(depth)
                            val entry = result[slot]
                            result[slot] = RawTocEntry(title ?: entry.title, entry.href, entry.depth)
                            depth--
                        }
                    }
                }
            }
        }
        return result.filter { it.href.isNotEmpty() && it.title.isNotBlank() }
            .map { RawTocEntry(it.title.trim(), it.href, it.depth) }
    }

    // ---------------------------------------------------------------- cover fallback

    private fun findCoverInFirstDocument(archive: ZipArchive, opf: Opf): CoverImage? {
        val first = opf.spine.firstOrNull() ?: return null
        val html = archive.readText(first.href) ?: return null
        val document = Jsoup.parse(html, "", Parser.htmlParser())
        val src = document.selectFirst("img[src]")?.attr("src")
            ?: document.getElementsByTag("image").firstOrNull()?.let { image ->
                image.attributes().firstOrNull { it.key.endsWith("href") }?.value
            }
            ?: return null
        val path = resolvePath(first.href.substringBeforeLast('/', ""), src)
        val bytes = archive.readBytes(path) ?: return null
        return CoverImage(opf.mediaTypes[path] ?: guessMediaType(path), bytes)
    }

    // ---------------------------------------------------------------- helpers

    private fun newParser(input: InputStream): XmlPullParser = pullParserFactory().apply {
        setInput(input, null)
    }

    private fun XmlPullParser.readText(): String? {
        val text = StringBuilder()
        var level = 1
        while (level > 0) {
            when (next()) {
                XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> text.append(this.text ?: "")
                XmlPullParser.START_TAG -> level++
                XmlPullParser.END_TAG -> level--
                XmlPullParser.END_DOCUMENT -> level = 0
            }
        }
        return text.toString().replace(Regex("\\s+"), " ").trim().takeIf { it.isNotEmpty() }
    }

    companion object {
        private const val CONTAINER_PATH = "META-INF/container.xml"

        fun platformPullParser(): XmlPullParser =
            XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()

        /** Resolves [href] (relative, possibly URL-encoded, possibly with a fragment) against [baseDir]. */
        fun resolvePath(baseDir: String, href: String): String {
            val clean = decode(href.substringBefore('#').substringBefore('?'))
            val parts = ArrayDeque<String>()
            if (!clean.startsWith("/")) {
                baseDir.split('/').filter { it.isNotEmpty() }.forEach { parts.addLast(it) }
            }
            for (segment in clean.split('/')) {
                when (segment) {
                    "", "." -> Unit
                    ".." -> parts.removeLastOrNull()
                    else -> parts.addLast(segment)
                }
            }
            return parts.joinToString("/")
        }

        private fun decode(value: String): String =
            if ('%' in value) {
                try {
                    URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
                } catch (_: IllegalArgumentException) {
                    value
                }
            } else {
                value
            }

        private fun guessMediaType(path: String): String = when (path.substringAfterLast('.').lowercase()) {
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "svg" -> "image/svg+xml"
            else -> "image/jpeg"
        }
    }
}

/** Case-tolerant read access to the entries of an EPUB zip archive. */
internal class ZipArchive(private val zip: ZipFile) {
    private val entriesByLowerName = zip.entries().asSequence()
        .filterNot { it.isDirectory }
        .associateBy { it.name.lowercase() }

    private fun entry(path: String) = zip.getEntry(path) ?: entriesByLowerName[path.lowercase()]

    fun open(path: String): InputStream? = entry(path)?.let { zip.getInputStream(it) }

    fun readBytes(path: String): ByteArray? = open(path)?.use { it.readBytes() }

    fun readText(path: String): String? = readBytes(path)?.let { decodeText(it) }

    private fun decodeText(bytes: ByteArray): String {
        // XHTML in EPUB is UTF-8 or UTF-16; honour a BOM and an explicit XML encoding declaration.
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, Charsets.UTF_16BE).removePrefix("\uFEFF")
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, Charsets.UTF_16LE).removePrefix("\uFEFF")
        }
        val head = String(bytes, 0, minOf(bytes.size, 200), Charsets.ISO_8859_1)
        val declared = Regex("encoding\\s*=\\s*[\"']([A-Za-z0-9._-]+)[\"']").find(head)?.groupValues?.get(1)
        val charset = declared?.let { runCatching { charset(it) }.getOrNull() } ?: Charsets.UTF_8
        return String(bytes, charset).removePrefix("\uFEFF")
    }
}
