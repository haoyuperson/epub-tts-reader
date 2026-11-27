package com.tingshu.reader.tts

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

/** Opens a (possibly ranged) HTTP download. Abstracted so the resume logic can be unit-tested. */
fun interface HttpSource {
    /** Requests [url] starting at byte [offset]. */
    fun open(url: String, offset: Long): HttpResponse
}

class HttpResponse(
    /** 200 (full body), 206 (partial from offset) or 416 (offset beyond end). */
    val code: Int,
    val body: InputStream?,
    private val onClose: () -> Unit = {},
) : AutoCloseable {
    override fun close() {
        runCatching { body?.close() }
        onClose()
    }
}

object UrlConnectionSource : HttpSource {
    override fun open(url: String, offset: Long): HttpResponse {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 30_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "tingshu-reader")
        if (offset > 0) connection.setRequestProperty("Range", "bytes=$offset-")
        val code = connection.responseCode
        val body = if (code in 200..299) connection.inputStream else null
        return HttpResponse(code, body) { connection.disconnect() }
    }
}

/** Phases reported while installing a model. */
sealed interface InstallProgress {
    data class Downloading(val bytes: Long, val total: Long) : InstallProgress
    data class Extracting(val fraction: Float) : InstallProgress
}

/**
 * Downloads, resumes, extracts and validates the files of a [TtsModel] under [modelsRoot].
 *
 * Layout: `<root>/<model id>/` holds the extracted archive directory and plain files,
 * `<root>/<model id>/.download/` the partial downloads and `.installed` marks a complete install.
 */
class ModelInstaller(private val modelsRoot: File, private val http: HttpSource = UrlConnectionSource) {

    fun installDir(model: TtsModel) = File(modelsRoot, model.id)

    private fun downloadDir(model: TtsModel) = File(installDir(model), ".download")

    fun partFile(model: TtsModel, file: ModelFile) = File(downloadDir(model), file.fileName + ".part")

    private fun marker(model: TtsModel) = File(installDir(model), ".installed")

    fun isInstalled(model: TtsModel): Boolean =
        marker(model).exists() && model.requiredPaths.all { File(installDir(model), it).exists() }

    /** Bytes already downloaded (complete files count fully), for showing a paused download. */
    fun downloadedBytes(model: TtsModel): Long = model.files.sumOf { file ->
        val part = partFile(model, file)
        if (part.exists()) part.length().coerceAtMost(file.sizeBytes) else 0L
    }

    fun installedSizeBytes(model: TtsModel): Long =
        installDir(model).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** Disk space still needed: the rest of the download plus room for the extracted files. */
    fun requiredFreeBytes(model: TtsModel): Long =
        (model.downloadBytes - downloadedBytes(model)) + (model.downloadBytes * 1.6).toLong()

    /**
     * Performs (or resumes) the whole installation. Cancelling the coroutine stops between
     * buffer reads and keeps the partial files so a later call resumes them.
     */
    suspend fun install(model: TtsModel, onProgress: (InstallProgress) -> Unit) {
        if (isInstalled(model)) return
        downloadDir(model).mkdirs()
        val total = model.downloadBytes
        var completedBefore = 0L
        for (file in model.files) {
            download(model, file) { done -> onProgress(InstallProgress.Downloading(completedBefore + done, total)) }
            completedBefore += file.sizeBytes
        }

        val dir = installDir(model)
        val archives = model.files.filter { it.isArchive }
        archives.forEachIndexed { index, file ->
            // Remove leftovers of an interrupted extraction before extracting again.
            File(dir, model.archiveDir).takeIf { it.exists() }?.deleteRecursively()
            extractTarBz2(partFile(model, file), dir) { fraction ->
                onProgress(InstallProgress.Extracting((index + fraction) / archives.size))
            }
        }
        model.files.filterNot { it.isArchive }.forEach { file ->
            val target = File(dir, file.fileName)
            target.delete()
            if (!partFile(model, file).renameTo(target)) throw IOException("Cannot move ${file.fileName}")
        }
        val missing = model.requiredPaths.filterNot { File(dir, it).exists() }
        if (missing.isNotEmpty()) throw IOException("Model files missing after extraction: $missing")
        downloadDir(model).deleteRecursively()
        marker(model).writeText(model.id)
    }

    fun delete(model: TtsModel) {
        installDir(model).deleteRecursively()
    }

    internal suspend fun download(model: TtsModel, file: ModelFile, onBytes: (Long) -> Unit) {
        val part = partFile(model, file)
        part.parentFile?.mkdirs()
        var offset = if (part.exists()) part.length() else 0L
        if (offset > file.sizeBytes) {
            part.delete()
            offset = 0
        }
        if (offset == file.sizeBytes) {
            onBytes(offset)
            return
        }
        http.open(file.url, offset).use { response ->
            val body = when (response.code) {
                206 -> response.body
                200 -> {
                    // Server ignored the range: start over.
                    offset = 0
                    response.body
                }
                416 -> if (offset == file.sizeBytes) null else throw IOException("Range not satisfiable for ${file.fileName}")
                else -> throw IOException("HTTP ${response.code} for ${file.fileName}")
            } ?: return
            RandomAccessFile(part, "rw").use { out ->
                out.setLength(offset)
                out.seek(offset)
                val buffer = ByteArray(64 * 1024)
                var written = offset
                var lastReport = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = body.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    written += read
                    if (written > file.sizeBytes) throw IOException("${file.fileName} is larger than expected")
                    if (written - lastReport >= 256 * 1024) {
                        lastReport = written
                        onBytes(written)
                    }
                }
                onBytes(written)
                if (written != file.sizeBytes) {
                    throw IOException("Download of ${file.fileName} incomplete ($written of ${file.sizeBytes} bytes)")
                }
            }
        }
    }

    companion object {
        /**
         * Extracts a `.tar.bz2` archive into [destination]. Entries escaping the destination and
         * links are skipped. [onProgress] receives the fraction of the compressed input consumed.
         */
        suspend fun extractTarBz2(archive: File, destination: File, onProgress: (Float) -> Unit = {}) {
            val root = destination.canonicalFile
            val total = archive.length().coerceAtLeast(1)
            val counting = CountingInputStream(archive.inputStream().buffered(256 * 1024))
            TarArchiveInputStream(BZip2CompressorInputStream(counting)).use { tar ->
                var lastReported = -1
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val entry = tar.nextEntry ?: break
                    if (entry.isSymbolicLink || entry.isLink) continue
                    val target = File(root, entry.name).canonicalFile
                    if (target != root && !target.path.startsWith(root.path + File.separator)) continue
                    if (entry.isDirectory) {
                        target.mkdirs()
                        continue
                    }
                    target.parentFile?.mkdirs()
                    target.outputStream().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = tar.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                        }
                    }
                    val percent = (counting.count * 100 / total).toInt()
                    if (percent != lastReported) {
                        lastReported = percent
                        onProgress(percent / 100f)
                    }
                }
            }
            onProgress(1f)
        }
    }
}

private class CountingInputStream(input: InputStream) : FilterInputStream(input) {
    var count = 0L
        private set

    override fun read(): Int = super.read().also { if (it >= 0) count++ }

    override fun read(b: ByteArray, off: Int, len: Int): Int =
        super.read(b, off, len).also { if (it > 0) count += it }

    override fun skip(n: Long): Long = super.skip(n).also { count += it }
}
