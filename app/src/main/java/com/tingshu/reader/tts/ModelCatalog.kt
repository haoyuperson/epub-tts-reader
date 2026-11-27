package com.tingshu.reader.tts

import androidx.annotation.StringRes
import com.tingshu.reader.R

/** How an offline model is wired into sherpa-onnx. */
enum class ModelArchitecture { KOKORO, MATCHA, VITS }

/** One file to download for a model. */
data class ModelFile(
    val url: String,
    /** Exact size in bytes, used to validate the download and to report progress. */
    val sizeBytes: Long,
    /** `.tar.bz2` archives are extracted into the model directory; other files are stored as-is. */
    val isArchive: Boolean,
) {
    val fileName: String get() = url.substringAfterLast('/')
}

/**
 * A downloadable sherpa-onnx TTS model.
 *
 * All paths are relative to the model's install directory. Archives from the sherpa-onnx
 * `tts-models` release contain a single top-level directory ([archiveDir]).
 */
data class TtsModel(
    val id: String,
    @param:StringRes val nameRes: Int,
    @param:StringRes val descriptionRes: Int,
    val architecture: ModelArchitecture,
    val files: List<ModelFile>,
    val archiveDir: String,
    /** Acoustic model (or the whole model for VITS / Kokoro), relative to [archiveDir]. */
    val modelFile: String,
    val tokensFile: String = "tokens.txt",
    /** Comma separated lexicons relative to [archiveDir]. */
    val lexicons: List<String> = emptyList(),
    /** Kokoro voices file. */
    val voicesFile: String? = null,
    /** espeak-ng data directory, for models that need it. */
    val espeakDataDir: String? = null,
    /** jieba dictionary directory for Chinese word segmentation. */
    val dictDir: String? = null,
    /** Text normalisation FSTs (numbers, dates, phone numbers). */
    val ruleFsts: List<String> = emptyList(),
    /** Separately downloaded vocoder file name (Matcha), stored next to [archiveDir]. */
    val vocoderFile: String? = null,
    val numSpeakers: Int = 1,
    val defaultSpeaker: Int = 0,
    /** Speakers below this index are not Chinese voices (Kokoro's first voices are English). */
    val firstChineseSpeaker: Int = 0,
) {
    val downloadBytes: Long get() = files.sumOf { it.sizeBytes }

    /** Files that must exist after installation, relative to the install directory. */
    val requiredPaths: List<String>
        get() = buildList {
            add("$archiveDir/$modelFile")
            add("$archiveDir/$tokensFile")
            lexicons.forEach { add("$archiveDir/$it") }
            voicesFile?.let { add("$archiveDir/$it") }
            espeakDataDir?.let { add("$archiveDir/$it") }
            dictDir?.let { add("$archiveDir/$it") }
            ruleFsts.forEach { add("$archiveDir/$it") }
            vocoderFile?.let { add(it) }
        }
}

/**
 * The models the app offers. To add one, append an entry: the download, extraction, validation
 * and engine configuration are all driven by these fields.
 *
 * URLs and sizes were checked against the sherpa-onnx GitHub releases (`tts-models` and
 * `vocoder-models` tags); the file layout comes from listing each archive.
 */
object ModelCatalog {
    private const val TTS_MODELS = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models"
    private const val VOCODERS = "https://github.com/k2-fsa/sherpa-onnx/releases/download/vocoder-models"

    private val kokoroCommon = TtsModel(
        id = "",
        nameRes = 0,
        descriptionRes = 0,
        architecture = ModelArchitecture.KOKORO,
        files = emptyList(),
        archiveDir = "",
        modelFile = "",
        lexicons = listOf("lexicon-us-en.txt", "lexicon-zh.txt"),
        voicesFile = "voices.bin",
        espeakDataDir = "espeak-ng-data",
        dictDir = "dict",
        ruleFsts = listOf("phone-zh.fst", "date-zh.fst", "number-zh.fst"),
        numSpeakers = 103,
        defaultSpeaker = 3,
        firstChineseSpeaker = 3,
    )

    val KOKORO_INT8 = kokoroCommon.copy(
        id = "kokoro-int8-multi-lang-v1_1",
        nameRes = R.string.model_kokoro_int8_name,
        descriptionRes = R.string.model_kokoro_int8_description,
        files = listOf(ModelFile("$TTS_MODELS/kokoro-int8-multi-lang-v1_1.tar.bz2", 147_052_523L, isArchive = true)),
        archiveDir = "kokoro-int8-multi-lang-v1_1",
        modelFile = "model.int8.onnx",
    )

    val KOKORO = kokoroCommon.copy(
        id = "kokoro-multi-lang-v1_1",
        nameRes = R.string.model_kokoro_name,
        descriptionRes = R.string.model_kokoro_description,
        files = listOf(ModelFile("$TTS_MODELS/kokoro-multi-lang-v1_1.tar.bz2", 364_855_331L, isArchive = true)),
        archiveDir = "kokoro-multi-lang-v1_1",
        modelFile = "model.onnx",
    )

    val MATCHA_BAKER = TtsModel(
        id = "matcha-icefall-zh-baker",
        nameRes = R.string.model_matcha_name,
        descriptionRes = R.string.model_matcha_description,
        architecture = ModelArchitecture.MATCHA,
        files = listOf(
            ModelFile("$TTS_MODELS/matcha-icefall-zh-baker.tar.bz2", 75_455_267L, isArchive = true),
            ModelFile("$VOCODERS/hifigan_v2.onnx", 3_749_714L, isArchive = false),
        ),
        archiveDir = "matcha-icefall-zh-baker",
        modelFile = "model-steps-3.onnx",
        lexicons = listOf("lexicon.txt"),
        dictDir = "dict",
        ruleFsts = listOf("phone.fst", "date.fst", "number.fst"),
        vocoderFile = "hifigan_v2.onnx",
    )

    val MELO = TtsModel(
        id = "vits-melo-tts-zh_en",
        nameRes = R.string.model_melo_name,
        descriptionRes = R.string.model_melo_description,
        architecture = ModelArchitecture.VITS,
        files = listOf(ModelFile("$TTS_MODELS/vits-melo-tts-zh_en.tar.bz2", 167_006_755L, isArchive = true)),
        archiveDir = "vits-melo-tts-zh_en",
        modelFile = "model.onnx",
        lexicons = listOf("lexicon.txt"),
        dictDir = "dict",
        ruleFsts = listOf("date.fst", "phone.fst", "number.fst", "new_heteronym.fst"),
    )

    /** Best Chinese quality for its size, and handles mixed Chinese / English text. */
    val DEFAULT: TtsModel = KOKORO_INT8

    val all: List<TtsModel> = listOf(KOKORO_INT8, MATCHA_BAKER, MELO, KOKORO)

    fun byId(id: String): TtsModel? = all.firstOrNull { it.id == id }
}
