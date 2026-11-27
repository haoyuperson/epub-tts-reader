package com.tingshu.reader.tts

import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

class ModelInstallerTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun tarBz2(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        TarArchiveOutputStream(BZip2CompressorOutputStream(out)).use { tar ->
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            for ((name, bytes) in entries) {
                val entry = TarArchiveEntry(name)
                if (name.endsWith("/")) {
                    tar.putArchiveEntry(entry)
                } else {
                    entry.size = bytes.size.toLong()
                    tar.putArchiveEntry(entry)
                    tar.write(bytes)
                }
                tar.closeArchiveEntry()
            }
        }
        return out.toByteArray()
    }

    private val archive = tarBz2(
        linkedMapOf(
            "test-model/" to ByteArray(0),
            "test-model/model.onnx" to ByteArray(5000) { it.toByte() },
            "test-model/tokens.txt" to "a 1\n".toByteArray(),
            "test-model/lexicon.txt" to "你好 n i3 h ao3\n".toByteArray(),
            "test-model/dict/jieba.dict.utf8" to "词 1\n".toByteArray(),
            "../escape.txt" to "nope".toByteArray(),
        ),
    )
    private val vocoder = ByteArray(1234) { 7 }

    private fun model() = TtsModel(
        id = "test",
        nameRes = 0,
        descriptionRes = 0,
        architecture = ModelArchitecture.MATCHA,
        files = listOf(
            ModelFile("https://example.invalid/test-model.tar.bz2", archive.size.toLong(), isArchive = true),
            ModelFile("https://example.invalid/vocoder.onnx", vocoder.size.toLong(), isArchive = false),
        ),
        archiveDir = "test-model",
        modelFile = "model.onnx",
        lexicons = listOf("lexicon.txt"),
        dictDir = "dict",
        vocoderFile = "vocoder.onnx",
    )

    /** Serves the fixtures, honouring ranges; can be told to cut a response short. */
    private class FakeServer(private val files: Map<String, ByteArray>) : HttpSource {
        var cutAfter: Int? = null
        var ignoreRange = false
        val requests = mutableListOf<Pair<String, Long>>()

        override fun open(url: String, offset: Long): HttpResponse {
            requests += url.substringAfterLast('/') to offset
            val data = files.getValue(url.substringAfterLast('/'))
            if (offset >= data.size && !ignoreRange) return HttpResponse(416, null)
            val start = if (ignoreRange) 0 else offset.toInt()
            var body = data.copyOfRange(start, data.size)
            cutAfter?.let { limit -> if (body.size > limit) body = body.copyOf(limit) }
            return HttpResponse(if (ignoreRange || offset == 0L) 200 else 206, ByteArrayInputStream(body))
        }
    }

    @Test
    fun installsExtractsAndValidates() = runBlocking {
        val server = FakeServer(mapOf("test-model.tar.bz2" to archive, "vocoder.onnx" to vocoder))
        val root = temp.newFolder("models")
        val installer = ModelInstaller(root, server)
        val model = model()
        val phases = mutableListOf<InstallProgress>()

        installer.install(model) { phases += it }

        assertTrue(installer.isInstalled(model))
        val dir = installer.installDir(model)
        assertEquals(5000L, File(dir, "test-model/model.onnx").length())
        assertTrue(File(dir, "vocoder.onnx").readBytes().contentEquals(vocoder))
        assertFalse("partial downloads are cleaned up", File(dir, ".download").exists())
        assertFalse("path traversal entries are skipped", File(root, "escape.txt").exists())
        assertTrue(phases.any { it is InstallProgress.Downloading })
        assertEquals(1f, (phases.last { it is InstallProgress.Extracting } as InstallProgress.Extracting).fraction)

        installer.delete(model)
        assertFalse(installer.isInstalled(model))
        assertFalse(dir.exists())
    }

    @Test
    fun resumesAnInterruptedDownloadWithARangeRequest() = runBlocking {
        val server = FakeServer(mapOf("test-model.tar.bz2" to archive, "vocoder.onnx" to vocoder))
        val installer = ModelInstaller(temp.newFolder("models"), server)
        val model = model()

        server.cutAfter = 100
        try {
            installer.install(model) {}
            fail("expected an incomplete download")
        } catch (_: IOException) {
        }
        assertEquals(100L, installer.downloadedBytes(model))
        assertFalse(installer.isInstalled(model))

        server.cutAfter = null
        installer.install(model) {}
        assertTrue(installer.isInstalled(model))
        assertEquals("test-model.tar.bz2" to 100L, server.requests[1])
    }

    @Test
    fun restartsWhenTheServerIgnoresTheRange() = runBlocking {
        val server = FakeServer(mapOf("test-model.tar.bz2" to archive, "vocoder.onnx" to vocoder))
        val installer = ModelInstaller(temp.newFolder("models"), server)
        val model = model()
        val part = installer.partFile(model, model.files[0])
        part.parentFile!!.mkdirs()
        part.writeBytes(ByteArray(50) { 99 }) // garbage from an older attempt
        server.ignoreRange = true

        installer.install(model) {}
        assertTrue(installer.isInstalled(model))
        assertEquals(5000L, File(installer.installDir(model), "test-model/model.onnx").length())
    }

    @Test
    fun failsWhenRequiredFilesAreMissing() = runBlocking {
        val incomplete = tarBz2(mapOf("test-model/model.onnx" to ByteArray(10)))
        val model = model().copy(
            files = listOf(ModelFile("https://example.invalid/test-model.tar.bz2", incomplete.size.toLong(), true)),
            vocoderFile = null,
        )
        val installer = ModelInstaller(temp.newFolder("models"), FakeServer(mapOf("test-model.tar.bz2" to incomplete)))
        try {
            installer.install(model) {}
            fail("expected validation failure")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("tokens.txt"))
        }
        assertFalse(installer.isInstalled(model))
    }

    @Test
    fun catalogIsConsistent() {
        val ids = ModelCatalog.all.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(ModelCatalog.DEFAULT in ModelCatalog.all)
        for (model in ModelCatalog.all) {
            assertTrue(model.files.isNotEmpty())
            assertTrue(model.files.all { it.url.startsWith("https://github.com/k2-fsa/sherpa-onnx/releases/download/") })
            assertTrue(model.files.all { it.sizeBytes > 0 })
            assertTrue(model.files.any { it.isArchive && it.fileName == "${model.archiveDir}.tar.bz2" })
            assertTrue(model.defaultSpeaker in 0 until model.numSpeakers)
            model.vocoderFile?.let { vocoder -> assertTrue(model.files.any { it.fileName == vocoder }) }
            if (model.architecture == ModelArchitecture.KOKORO) assertTrue(model.voicesFile != null)
        }
    }
}
