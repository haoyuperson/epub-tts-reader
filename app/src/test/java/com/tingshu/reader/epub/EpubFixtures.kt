package com.tingshu.reader.epub

import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Builds small EPUB files with Chinese content in code, so no binary fixtures are checked in. */
object EpubFixtures {

    /** A 1x1 transparent PNG. */
    val PNG_BYTES: ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48,
        0x44, 0x52, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x06, 0x00, 0x00, 0x00, 0x1F,
        0x15, 0xC4.toByte(), 0x89.toByte(), 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41, 0x54, 0x78,
        0x9C.toByte(), 0x63, 0x00, 0x01, 0x00, 0x00, 0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte(),
        0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
    )

    private const val CONTAINER = """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>"""

    private fun xhtml(title: String, body: String) = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="zh-CN">
<head><title>$title</title><style>p { text-indent: 2em; }</style></head>
<body>
$body
</body>
</html>"""

    val CHAPTER_1 = xhtml(
        "第一章",
        """<h1>第一章 春天</h1>
<p>春天来了，万物复苏。小草从地下探出头来！</p>
<p>“你好吗？”他问道。<ruby>我<rt>wǒ</rt></ruby>很好。</p>""",
    )

    val CHAPTER_2 = xhtml(
        "第二章",
        """<h2>第二章 夏天</h2>
<div><p>夏天的雨说来就来……</p>
<p>我们在树下躲雨；雨停了，又继续赶路。</p></div>
<script>var ignored = "不应读出";</script>""",
    )

    /** Spine document with only an image: should be dropped as a chapter. */
    val COVER_PAGE = xhtml("封面", """<div><img src="../images/cover.png" alt="封面"/></div>""")

    fun epub2(dir: File, name: String = "book2.epub"): File = writeZip(
        File(dir, name),
        linkedMapOf(
            "META-INF/container.xml" to CONTAINER.toByteArray(),
            "OEBPS/content.opf" to """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="bookid">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:opf="http://www.idpf.org/2007/opf">
    <dc:title>四季随笔</dc:title>
    <dc:creator opf:role="aut">张三</dc:creator>
    <dc:language>zh-CN</dc:language>
    <dc:identifier id="bookid">urn:uuid:11111111-2222-3333-4444-555555555555</dc:identifier>
    <meta name="cover" content="cover-img"/>
  </metadata>
  <manifest>
    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
    <item id="cover" href="text/cover.xhtml" media-type="application/xhtml+xml"/>
    <item id="ch1" href="text/chapter%201.xhtml" media-type="application/xhtml+xml"/>
    <item id="ch2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>
    <item id="cover-img" href="images/cover.png" media-type="image/png"/>
  </manifest>
  <spine toc="ncx">
    <itemref idref="cover"/>
    <itemref idref="ch1"/>
    <itemref idref="ch2"/>
  </spine>
</package>""".toByteArray(),
            "OEBPS/toc.ncx" to """<?xml version="1.0" encoding="UTF-8"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
  <head><meta name="dtb:uid" content="urn:uuid:11111111-2222-3333-4444-555555555555"/></head>
  <docTitle><text>四季随笔</text></docTitle>
  <navMap>
    <navPoint id="np0" playOrder="1">
      <navLabel><text>封面</text></navLabel>
      <content src="text/cover.xhtml"/>
    </navPoint>
    <navPoint id="np1" playOrder="2">
      <navLabel><text>第一章 春天</text></navLabel>
      <content src="text/chapter%201.xhtml"/>
      <navPoint id="np1-1" playOrder="3">
        <navLabel><text>第一节 小草</text></navLabel>
        <content src="text/chapter%201.xhtml#s1"/>
      </navPoint>
    </navPoint>
    <navPoint id="np2" playOrder="4">
      <navLabel><text>第二章 夏天</text></navLabel>
      <content src="text/ch2.xhtml"/>
    </navPoint>
  </navMap>
</ncx>""".toByteArray(),
            "OEBPS/text/cover.xhtml" to COVER_PAGE.toByteArray(),
            "OEBPS/text/chapter 1.xhtml" to CHAPTER_1.toByteArray(),
            "OEBPS/text/ch2.xhtml" to CHAPTER_2.toByteArray(),
            "OEBPS/images/cover.png" to PNG_BYTES,
        ),
    )

    fun epub3(dir: File, name: String = "book3.epub"): File = writeZip(
        File(dir, name),
        linkedMapOf(
            "META-INF/container.xml" to CONTAINER.toByteArray(),
            "OEBPS/content.opf" to """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="uid">urn:isbn:9787000000000</dc:identifier>
    <dc:title>夏夜故事集</dc:title>
    <dc:creator>李四</dc:creator>
    <dc:language>zh</dc:language>
    <meta property="dcterms:modified">2024-01-01T00:00:00Z</meta>
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="c1" href="xhtml/c1.xhtml" media-type="application/xhtml+xml"/>
    <item id="c2" href="xhtml/c2.xhtml" media-type="application/xhtml+xml"/>
    <item id="notes" href="xhtml/notes.xhtml" media-type="application/xhtml+xml"/>
    <item id="img" href="img/front.png" media-type="image/png" properties="cover-image"/>
  </manifest>
  <spine>
    <itemref idref="c1"/>
    <itemref idref="c2"/>
    <itemref idref="notes" linear="no"/>
  </spine>
</package>""".toByteArray(),
            "OEBPS/nav.xhtml" to xhtml(
                "目录",
                """<nav epub:type="toc" id="toc"><h1>目录</h1>
<ol>
  <li><a href="xhtml/c1.xhtml">第一章 春天</a>
    <ol><li><a href="xhtml/c1.xhtml#p2">对话</a></li></ol>
  </li>
  <li><a href="xhtml/c2.xhtml">第二章 夏天</a></li>
</ol></nav>
<nav epub:type="landmarks"><ol><li><a href="xhtml/c2.xhtml">不应使用</a></li></ol></nav>""",
            ).toByteArray(),
            "OEBPS/xhtml/c1.xhtml" to CHAPTER_1.toByteArray(),
            "OEBPS/xhtml/c2.xhtml" to CHAPTER_2.toByteArray(),
            "OEBPS/xhtml/notes.xhtml" to xhtml("注释", "<p>这是不在线性阅读顺序中的注释。</p>").toByteArray(),
            "OEBPS/img/front.png" to PNG_BYTES,
        ),
    )

    fun writeZip(file: File, entries: Map<String, ByteArray>): File {
        ZipOutputStream(file.outputStream()).use { zip ->
            // The mimetype entry must come first and be stored uncompressed.
            val mimetype = "application/epub+zip".toByteArray()
            val entry = ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mimetype.size.toLong()
                compressedSize = mimetype.size.toLong()
                crc = CRC32().apply { update(mimetype) }.value
            }
            zip.putNextEntry(entry)
            zip.write(mimetype)
            zip.closeEntry()
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }
}
