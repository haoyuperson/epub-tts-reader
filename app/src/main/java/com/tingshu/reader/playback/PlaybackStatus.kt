package com.tingshu.reader.playback

import android.os.Bundle
import androidx.media3.session.SessionCommand
import com.tingshu.reader.data.ReadingPosition
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Sleep timer: either a deadline ([endsAtElapsedMs]) or the end of the current chapter. */
data class SleepTimer(val endsAtElapsedMs: Long?, val endOfChapter: Int?)

/** Something worth telling the user once, e.g. that the app fell back to the system voice. */
data class PlaybackNotice(val id: Long, val kind: Kind, val detail: String? = null) {
    enum class Kind { MODEL_NOT_INSTALLED, MODEL_FAILED, ENGINE_ERROR, BOOK_ERROR }
}

/**
 * Reading state that the media3 Player API cannot express (sentence index, sleep timer, ...),
 * published by the player in the playback service and observed by the UI in the same process.
 */
data class PlaybackStatus(
    val bookId: Long? = null,
    val position: ReadingPosition = ReadingPosition.START,
    val playWhenReady: Boolean = false,
    val isBuffering: Boolean = false,
    val isLoading: Boolean = false,
    val finished: Boolean = false,
    val speed: Float = 1f,
    val sleepTimer: SleepTimer? = null,
    val engineLabel: String? = null,
    val notice: PlaybackNotice? = null,
)

class PlaybackStatusHolder {
    private val _status = MutableStateFlow(PlaybackStatus())
    val status: StateFlow<PlaybackStatus> = _status.asStateFlow()

    fun update(transform: (PlaybackStatus) -> PlaybackStatus) = _status.update(transform)
}

/** Custom session commands understood by the playback service. */
object ReaderCommands {
    const val SEEK_SENTENCE = "com.tingshu.reader.SEEK_SENTENCE"
    const val NEXT_SENTENCE = "com.tingshu.reader.NEXT_SENTENCE"
    const val PREVIOUS_SENTENCE = "com.tingshu.reader.PREVIOUS_SENTENCE"
    const val NEXT_CHAPTER = "com.tingshu.reader.NEXT_CHAPTER"
    const val PREVIOUS_CHAPTER = "com.tingshu.reader.PREVIOUS_CHAPTER"
    const val SET_SLEEP_TIMER = "com.tingshu.reader.SET_SLEEP_TIMER"
    const val RELOAD_ENGINE = "com.tingshu.reader.RELOAD_ENGINE"

    const val ARG_CHAPTER = "chapter"
    const val ARG_SENTENCE = "sentence"
    const val ARG_PLAY = "play"
    const val ARG_MINUTES = "minutes"

    val all = listOf(
        SEEK_SENTENCE, NEXT_SENTENCE, PREVIOUS_SENTENCE, NEXT_CHAPTER, PREVIOUS_CHAPTER,
        SET_SLEEP_TIMER, RELOAD_ENGINE,
    )

    fun command(action: String) = SessionCommand(action, Bundle.EMPTY)

    /** Media id of a book in the player's playlist: `book:<id>` or `book:<id>:<chapter>`. */
    fun mediaId(bookId: Long, chapter: Int? = null) =
        if (chapter == null) "book:$bookId" else "book:$bookId:$chapter"

    fun parseMediaId(mediaId: String): Pair<Long, Int?>? {
        val parts = mediaId.split(':')
        if (parts.size < 2 || parts[0] != "book") return null
        val id = parts[1].toLongOrNull() ?: return null
        return id to parts.getOrNull(2)?.toIntOrNull()
    }
}
