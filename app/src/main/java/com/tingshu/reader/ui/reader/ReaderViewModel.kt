package com.tingshu.reader.ui.reader

import android.app.Application
import android.content.ComponentName
import android.os.Bundle
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.tingshu.reader.appContainer
import com.tingshu.reader.data.BookWithProgress
import com.tingshu.reader.data.ReadingPosition
import com.tingshu.reader.epub.BookContent
import com.tingshu.reader.playback.PlaybackService
import com.tingshu.reader.playback.PlaybackStatus
import com.tingshu.reader.playback.ReaderCommands
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@androidx.annotation.OptIn(UnstableApi::class)
class ReaderViewModel(app: Application, savedState: SavedStateHandle) : AndroidViewModel(app) {

    val bookId: Long = savedState.get<Long>("bookId") ?: 0L
    private val container = app.appContainer

    val book: StateFlow<BookWithProgress?> = container.books.observeBook(bookId)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _content = MutableStateFlow<BookContent?>(null)
    val content: StateFlow<BookContent?> = _content.asStateFlow()

    private val _loadError = MutableStateFlow<String?>(null)
    val loadError: StateFlow<String?> = _loadError.asStateFlow()

    val status: StateFlow<PlaybackStatus> = container.playbackStatus.status

    /** What the reader page shows for this book. */
    data class UiState(
        val position: ReadingPosition,
        /** This book is the one loaded in the player. */
        val active: Boolean,
        val playing: Boolean,
        val buffering: Boolean,
        val loading: Boolean,
        val speed: Float,
    )

    val ui: StateFlow<UiState> = combine(book, status, container.settings.settings) { stored, playback, settings ->
        val active = playback.bookId == bookId
        UiState(
            position = if (active) playback.position else stored?.position ?: ReadingPosition.START,
            active = active,
            playing = active && playback.playWhenReady,
            buffering = active && (playback.isBuffering || playback.isLoading),
            loading = playback.isLoading,
            speed = if (active) playback.speed else settings.speed,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        UiState(ReadingPosition.START, active = false, playing = false, buffering = false, loading = false, speed = 1f),
    )

    private var controller: MediaController? = null
    private var lastNoticeId: Long? = container.playbackStatus.status.value.notice?.id

    init {
        viewModelScope.launch {
            val stored = container.books.getBook(bookId)
            if (stored == null) {
                _loadError.value = ""
                return@launch
            }
            try {
                _content.value = container.books.loadContent(stored.book)
            } catch (e: Exception) {
                _loadError.value = e.message ?: e.javaClass.simpleName
            }
        }
    }

    private suspend fun controller(): MediaController {
        controller?.let { return it }
        val context = getApplication<Application>()
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val built = MediaController.Builder(context, token).buildAsync().await()
        controller = built
        return built
    }

    /** Makes sure the player has this book loaded before sending it commands. */
    private suspend fun ensureActive(): MediaController {
        val c = controller()
        if (status.value.bookId != bookId) {
            c.setMediaItem(MediaItem.Builder().setMediaId(ReaderCommands.mediaId(bookId)).build())
            c.prepare()
            withTimeoutOrNull(15_000) {
                status.first { it.bookId == bookId && !it.isLoading }
            }
        }
        return c
    }

    fun playPause() = viewModelScope.launch {
        val c = ensureActive()
        if (status.value.playWhenReady) c.pause() else c.play()
    }

    fun seekTo(position: ReadingPosition, play: Boolean) = viewModelScope.launch {
        val c = ensureActive()
        c.sendCustomCommand(
            ReaderCommands.command(ReaderCommands.SEEK_SENTENCE),
            Bundle().apply {
                putInt(ReaderCommands.ARG_CHAPTER, position.chapter)
                putInt(ReaderCommands.ARG_SENTENCE, position.sentence)
                putBoolean(ReaderCommands.ARG_PLAY, play)
            },
        )
    }

    /**
     * Makes [position] the reading position without starting playback (the user turned to a page
     * while not listening). Does not start the player just for this.
     */
    fun rememberPosition(position: ReadingPosition) = viewModelScope.launch {
        if (status.value.bookId == bookId) {
            controller().sendCustomCommand(
                ReaderCommands.command(ReaderCommands.SEEK_SENTENCE),
                Bundle().apply {
                    putInt(ReaderCommands.ARG_CHAPTER, position.chapter)
                    putInt(ReaderCommands.ARG_SENTENCE, position.sentence)
                    putBoolean(ReaderCommands.ARG_PLAY, false)
                },
            )
        } else {
            val fraction = _content.value?.progress?.fraction(position) ?: return@launch
            container.books.saveProgress(bookId, position, fraction, finished = false)
        }
    }

    fun command(action: String) = viewModelScope.launch {
        ensureActive().sendCustomCommand(ReaderCommands.command(action), Bundle.EMPTY)
    }

    fun setSpeed(speed: Float) = viewModelScope.launch {
        if (status.value.bookId == bookId) {
            controller().setPlaybackSpeed(speed)
        } else {
            container.settings.setSpeed(speed)
        }
    }

    fun setSleepTimer(minutes: Int) = viewModelScope.launch {
        ensureActive().sendCustomCommand(
            ReaderCommands.command(ReaderCommands.SET_SLEEP_TIMER),
            Bundle().apply { putInt(ReaderCommands.ARG_MINUTES, minutes) },
        )
    }

    /** Returns true the first time a given notice is seen, so it is shown only once. */
    fun consumeNotice(id: Long): Boolean {
        if (id == lastNoticeId) return false
        lastNoticeId = id
        return true
    }

    val lastSleepChoice: StateFlow<Int> = container.settings.settings
        .map { it.sleepTimerMinutes }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 30)

    override fun onCleared() {
        controller?.release()
        controller = null
    }
}
