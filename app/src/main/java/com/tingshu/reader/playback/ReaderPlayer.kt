package com.tingshu.reader.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.tingshu.reader.AppContainer
import com.tingshu.reader.R
import com.tingshu.reader.data.AppSettings
import com.tingshu.reader.data.BookEntity
import com.tingshu.reader.data.ReadingPosition
import com.tingshu.reader.epub.BookContent
import com.tingshu.reader.tts.TtsEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * The media3 player of the app: reads the loaded book sentence by sentence through
 * [SpeechPipeline]. Chapters are the playlist items; sentence navigation, sleep timer and
 * reading position are exposed through [PlaybackStatusHolder] and the custom commands.
 *
 * Must be used on the main thread.
 */
@UnstableApi
class ReaderPlayer(
    private val context: Context,
    private val container: AppContainer,
) : SimpleBasePlayer(Looper.getMainLooper()) {

    private val scope = MainScope()
    private val status = container.playbackStatus
    private val engines = EngineManager(context, container.models)
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val wakeLock = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tingshu:reading")
        .apply { setReferenceCounted(false) }
    private val noticeIds = AtomicLong()

    private var book: BookEntity? = null
    private var content: BookContent? = null
    private var playlist: List<MediaItemData> = emptyList()
    private var position = ReadingPosition.START
    private var finished = false

    private var playWhenReady = false
    private var playbackState = Player.STATE_IDLE
    private var suppression = Player.PLAYBACK_SUPPRESSION_REASON_NONE
    private var playerError: PlaybackException? = null
    private var speed = 1f

    /** True while the pipeline holds a session for the current book/position. */
    private var pipelineRunning = false
    private var restartJob: Job? = null
    private var loadJob: Job? = null
    private var bookObserver: Job? = null
    private var sleepJob: Job? = null
    private var sleepTimer: SleepTimer? = null
    private var engine: EngineManager.Acquired? = null
    private var resumeOnFocusGain = false
    private var noisyRegistered = false
    private var playRequestedWhileLoading = false

    private val pipeline = SpeechPipeline(object : SpeechPipeline.Listener {
        override fun onSentenceStarted(position: ReadingPosition) = handleSentenceStarted(position)

        override fun onBuffering(buffering: Boolean) {
            if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) return
            playbackState = if (buffering) Player.STATE_BUFFERING else Player.STATE_READY
            publish()
        }

        override fun onFinished() = handleFinished()

        override fun onError(error: Throwable) = handleError(error)
    })

    init {
        scope.launch {
            // The default speed can also be changed from the settings page.
            container.settings.settings.map { it.speed }.distinctUntilChanged().collect { newSpeed ->
                if (newSpeed != speed) {
                    speed = newSpeed
                    restartPipeline(reloadEngine = false)
                    invalidateAndPublish()
                }
            }
        }
        scope.launch {
            // Engine-relevant settings changed: rebuild the engine and continue where we are.
            combine(container.settings.settings, container.models.installedIds) { settings, installed ->
                EngineSettingsKey.of(settings, settings.modelId in installed)
            }
                .distinctUntilChanged()
                .drop(1)
                .collectLatest { restartPipeline(reloadEngine = true) }
        }
    }

    // ------------------------------------------------------------------ SimpleBasePlayer

    override fun getState(): State {
        val commands = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_PREPARE,
                Player.COMMAND_STOP,
                Player.COMMAND_RELEASE,
                Player.COMMAND_SET_SPEED_AND_PITCH,
                Player.COMMAND_SET_MEDIA_ITEM,
                Player.COMMAND_CHANGE_MEDIA_ITEMS,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_GET_AUDIO_ATTRIBUTES,
            )
        if (content != null) {
            commands.addAll(
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
            )
        }
        val builder = State.Builder()
            .setAvailableCommands(commands.build())
            .setPlayWhenReady(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(if (playlist.isEmpty()) Player.STATE_IDLE else playbackState)
            .setPlaybackSuppressionReason(suppression)
            .setPlaybackParameters(PlaybackParameters(speed))
            .setAudioAttributes(
                androidx.media3.common.AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setPlayerError(playerError)
            .setPlaylist(playlist)
        if (playlist.isNotEmpty()) {
            builder.setCurrentMediaItemIndex(position.chapter.coerceIn(0, playlist.lastIndex))
                .setContentPositionMs(0)
        }
        return builder.build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady) play(fromUser = true) else pause(abandonFocus = true)
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        playerError = null
        if (content != null && playbackState == Player.STATE_IDLE) playbackState = Player.STATE_READY
        if (content == null) {
            // e.g. a controller resuming after process death: reopen the last book.
            return scope.future {
                container.settings.current().lastBookId?.let { loadBook(it, null).join() }
            }
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        pause(abandonFocus = true)
        pipeline.stop()
        pipelineRunning = false
        playbackState = Player.STATE_IDLE
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        pause(abandonFocus = true)
        sleepJob?.cancel()
        unregisterNoisyReceiver()
        scope.launch {
            // Free the engine on the synthesis thread, after any synthesis still running there.
            pipeline.stop()
            runCatching { pipeline.onSynthThread { engines.release() } }
            pipeline.release()
            scope.cancel()
        }
        status.update { PlaybackStatus(speed = speed) }
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        val newSpeed = playbackParameters.speed.coerceIn(AppSettings.MIN_SPEED, AppSettings.MAX_SPEED)
        if (newSpeed != speed) {
            speed = newSpeed
            scope.launch { container.settings.setSpeed(newSpeed) }
            restartPipeline(reloadEngine = false)
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSetMediaItems(
        mediaItems: MutableList<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<*> {
        val item = mediaItems.getOrNull(if (startIndex == C.INDEX_UNSET) 0 else startIndex)
            ?: mediaItems.firstOrNull()
            ?: return Futures.immediateVoidFuture()
        val (bookId, chapter) = ReaderCommands.parseMediaId(item.mediaId) ?: return Futures.immediateVoidFuture()
        val start = chapter?.let { ReadingPosition(it, 0) }
        if (bookId == book?.id && content != null) {
            if (start != null && start.chapter != position.chapter) seekTo(start)
            return Futures.immediateVoidFuture()
        }
        return scope.future { loadBook(bookId, start).join() }
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val progress = content?.progress ?: return Futures.immediateVoidFuture()
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT -> nextSentence()
            Player.COMMAND_SEEK_TO_PREVIOUS -> previousSentence()
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> nextChapter()
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> previousChapter()
            else -> if (mediaItemIndex in 0 until progress.chapterCount) {
                seekTo(ReadingPosition(mediaItemIndex, 0))
            }
        }
        return Futures.immediateVoidFuture()
    }

    // ------------------------------------------------------------------ reading controls

    fun hasNextSentence(): Boolean = content?.progress?.next(position) != null
    fun hasPreviousSentence(): Boolean = content?.progress?.previous(position) != null

    fun nextSentence() {
        content?.progress?.next(position)?.let { seekTo(it) }
    }

    fun previousSentence() {
        content?.progress?.previous(position)?.let { seekTo(it) }
    }

    fun nextChapter() {
        content?.progress?.nextChapter(position)?.let { seekTo(it) }
    }

    fun previousChapter() {
        content?.progress?.previousChapter(position)?.let { seekTo(it) }
    }

    /** Jumps to [target]; keeps playing if we were playing, optionally starts playback. */
    fun seekTo(target: ReadingPosition, startPlaying: Boolean = false) {
        val progress = content?.progress ?: return
        position = progress.clamp(target)
        finished = false
        if (playbackState == Player.STATE_ENDED) playbackState = Player.STATE_READY
        saveProgress()
        if (startPlaying && !playWhenReady) {
            pipelineRunning = false
            play(fromUser = true)
        } else if (playWhenReady) {
            restartPipeline(reloadEngine = false)
        } else if (pipelineRunning) {
            // Paused: drop audio prepared for the old position; play() starts afresh from here.
            pipeline.stop()
            pipelineRunning = false
        }
        invalidateAndPublish()
    }

    /** [minutes] > 0 sets a countdown, [AppSettings.SLEEP_END_OF_CHAPTER] stops after this chapter, 0 cancels. */
    fun setSleepTimer(minutes: Int) {
        sleepJob?.cancel()
        sleepJob = null
        sleepTimer = when {
            minutes > 0 -> {
                val endsAt = SystemClock.elapsedRealtime() + minutes * 60_000L
                sleepJob = scope.launch {
                    delay(minutes * 60_000L)
                    sleepTimer = null
                    pause(abandonFocus = true)
                    invalidateAndPublish()
                }
                SleepTimer(endsAtElapsedMs = endsAt, endOfChapter = null)
            }
            minutes == AppSettings.SLEEP_END_OF_CHAPTER -> SleepTimer(null, position.chapter)
            else -> null
        }
        if (minutes != 0) scope.launch { container.settings.setSleepTimerMinutes(minutes) }
        publish()
    }

    /** Re-creates the engine, e.g. after a model was downloaded or deleted. */
    fun reloadEngine() = restartPipeline(reloadEngine = true)

    // ------------------------------------------------------------------ internals

    private fun loadBook(bookId: Long, start: ReadingPosition?): Job {
        loadJob?.cancel()
        pause(abandonFocus = false)
        pipeline.stop()
        pipelineRunning = false
        playbackState = Player.STATE_BUFFERING
        status.update { it.copy(isLoading = true) }
        val job = scope.launch {
            try {
                val stored = container.books.getBook(bookId)
                if (stored == null) {
                    clearBook()
                    return@launch
                }
                val loaded = container.books.loadContent(stored.book)
                book = stored.book
                content = loaded
                val saved = if (stored.progress?.finished == true) ReadingPosition.START else stored.position
                position = loaded.progress.clamp(start ?: saved)
                finished = false
                playlist = buildPlaylist(stored.book, loaded)
                playbackState = Player.STATE_READY
                playerError = null
                container.settings.setLastBook(bookId)
                observeBookDeletion(bookId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load book $bookId", e)
                clearBook()
                postNotice(PlaybackNotice.Kind.BOOK_ERROR, e.message)
            } finally {
                status.update { it.copy(isLoading = false) }
                invalidateAndPublish()
            }
            if (playRequestedWhileLoading) {
                playRequestedWhileLoading = false
                play(fromUser = true)
            }
        }
        loadJob = job
        return job
    }

    private fun clearBook() {
        pause(abandonFocus = true)
        pipeline.stop()
        pipelineRunning = false
        bookObserver?.cancel()
        book = null
        content = null
        playlist = emptyList()
        position = ReadingPosition.START
        playbackState = Player.STATE_IDLE
        invalidateAndPublish()
    }

    private fun observeBookDeletion(bookId: Long) {
        bookObserver?.cancel()
        bookObserver = scope.launch {
            container.books.observeBook(bookId).collect { if (it == null && book?.id == bookId) clearBook() }
        }
    }

    private fun buildPlaylist(book: BookEntity, content: BookContent): List<MediaItemData> {
        val artwork = book.coverPath?.let { Uri.fromFile(File(it)) }
        return content.chapters.mapIndexed { index, chapter ->
            val metadata = MediaMetadata.Builder()
                .setTitle(chapter.title)
                .setArtist(book.author ?: book.title)
                .setAlbumTitle(book.title)
                .setArtworkUri(artwork)
                .setTrackNumber(index + 1)
                .setTotalTrackCount(content.chapters.size)
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER)
                .build()
            val item = MediaItem.Builder()
                .setMediaId(ReaderCommands.mediaId(book.id, index))
                .setMediaMetadata(metadata)
                .build()
            MediaItemData.Builder("chapter-$index")
                .setMediaItem(item)
                .setIsSeekable(false)
                .setDurationUs(C.TIME_UNSET)
                .build()
        }
    }

    private fun play(fromUser: Boolean) {
        val loaded = content
        if (loaded == null) {
            // A book is still loading (e.g. playback resumption): start once it is ready.
            if (loadJob?.isActive == true) playRequestedWhileLoading = true
            return
        }
        if (!requestAudioFocus()) {
            Log.w(TAG, "Audio focus denied")
            return
        }
        if (finished || playbackState == Player.STATE_ENDED) {
            position = ReadingPosition.START
            finished = false
            pipelineRunning = false
        }
        playerError = null
        playWhenReady = true
        suppression = Player.PLAYBACK_SUPPRESSION_REASON_NONE
        if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
            playbackState = Player.STATE_READY
        }
        registerNoisyReceiver()
        wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS)
        if (pipelineRunning) {
            pipeline.resume()
        } else {
            startPipeline(loaded, reloadEngine = false)
        }
        if (fromUser) resumeOnFocusGain = false
        invalidateAndPublish()
    }

    private fun pause(abandonFocus: Boolean) {
        playRequestedWhileLoading = false
        playWhenReady = false
        suppression = Player.PLAYBACK_SUPPRESSION_REASON_NONE
        pipeline.pause()
        unregisterNoisyReceiver()
        if (wakeLock.isHeld) wakeLock.release()
        if (abandonFocus) abandonAudioFocus()
        saveProgress()
        invalidateAndPublish()
    }

    private fun restartPipeline(reloadEngine: Boolean) {
        val loaded = content ?: return
        if (!pipelineRunning && !playWhenReady) {
            if (reloadEngine) scope.launch { pipeline.onSynthThread { engines.release() } }
            return
        }
        startPipeline(loaded, reloadEngine)
    }

    private fun startPipeline(loaded: BookContent, reloadEngine: Boolean) {
        restartJob?.cancel()
        pipelineRunning = true
        pipeline.stop()
        if (playWhenReady) playbackState = Player.STATE_BUFFERING
        invalidateState()
        restartJob = scope.launch {
            try {
                val settings = container.settings.current()
                val acquired = pipeline.onSynthThread {
                    if (reloadEngine) engines.release()
                    engines.acquire(settings)
                }
                if (engine?.fallbackReason != acquired.fallbackReason || engine?.id != acquired.id) {
                    acquired.fallbackReason?.let { reason ->
                        postNotice(
                            when (reason) {
                                EngineManager.FallbackReason.MODEL_NOT_INSTALLED -> PlaybackNotice.Kind.MODEL_NOT_INSTALLED
                                EngineManager.FallbackReason.MODEL_FAILED_TO_LOAD -> PlaybackNotice.Kind.MODEL_FAILED
                            },
                            acquired.failure,
                        )
                    }
                }
                engine = acquired
                status.update { it.copy(engineLabel = acquired.engine.label) }
                startSession(loaded, acquired.engine, acquired.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Engine failed", e)
                handleError(e)
            }
        }
    }

    private fun startSession(loaded: BookContent, engine: TtsEngine, engineId: Int) {
        if (content !== loaded) return
        pipeline.start(loaded, position, speed, engine, engineId, paused = !playWhenReady || isSuppressed())
        if (playWhenReady && playbackState != Player.STATE_ENDED) playbackState = Player.STATE_BUFFERING
        invalidateAndPublish()
    }

    private fun isSuppressed() = suppression != Player.PLAYBACK_SUPPRESSION_REASON_NONE

    private fun handleSentenceStarted(newPosition: ReadingPosition) {
        val timer = sleepTimer
        if (timer?.endOfChapter != null && newPosition.chapter != timer.endOfChapter) {
            // Sleep timer "end of chapter": stop at the chapter boundary.
            sleepTimer = null
            position = newPosition
            pause(abandonFocus = true)
            pipeline.stop()
            pipelineRunning = false
            return
        }
        position = newPosition
        if (playbackState == Player.STATE_BUFFERING) playbackState = Player.STATE_READY
        if (playWhenReady) wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS)
        saveProgress()
        invalidateAndPublish()
    }

    private fun handleFinished() {
        finished = true
        playWhenReady = false
        pipelineRunning = false
        playbackState = Player.STATE_ENDED
        sleepTimer = null
        sleepJob?.cancel()
        unregisterNoisyReceiver()
        if (wakeLock.isHeld) wakeLock.release()
        abandonAudioFocus()
        saveProgress()
        invalidateAndPublish()
    }

    private fun handleError(error: Throwable) {
        playerError = PlaybackException(
            error.message ?: context.getString(R.string.error_engine),
            error,
            PlaybackException.ERROR_CODE_UNSPECIFIED,
        )
        pipeline.stop()
        pipelineRunning = false
        playWhenReady = false
        playbackState = Player.STATE_IDLE
        unregisterNoisyReceiver()
        if (wakeLock.isHeld) wakeLock.release()
        abandonAudioFocus()
        postNotice(PlaybackNotice.Kind.ENGINE_ERROR, error.message)
        invalidateAndPublish()
    }

    private fun saveProgress() {
        val current = book ?: return
        val loaded = content ?: return
        val pos = position
        val fraction = loaded.progress.fraction(pos, finished)
        val done = finished
        scope.launch { container.books.saveProgress(current.id, pos, fraction, done) }
    }

    private fun postNotice(kind: PlaybackNotice.Kind, detail: String?) {
        status.update { it.copy(notice = PlaybackNotice(noticeIds.incrementAndGet(), kind, detail)) }
    }

    private fun invalidateAndPublish() {
        invalidateState()
        publish()
    }

    private fun publish() {
        status.update {
            it.copy(
                bookId = book?.id,
                position = position,
                playWhenReady = playWhenReady,
                isBuffering = playWhenReady && playbackState == Player.STATE_BUFFERING,
                finished = finished,
                speed = speed,
                sleepTimer = sleepTimer,
            )
        }
    }

    // ------------------------------------------------------------------ audio focus & noisy

    private val focusRequest: AudioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        // Speech should pause rather than be ducked under other audio.
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener({ change -> onAudioFocusChange(change) }, android.os.Handler(Looper.getMainLooper()))
        .build()

    private var hasFocus = false

    private fun requestAudioFocus(): Boolean {
        if (hasFocus) return true
        hasFocus = audioManager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return hasFocus
    }

    private fun abandonAudioFocus() {
        if (!hasFocus) return
        audioManager.abandonAudioFocusRequest(focusRequest)
        hasFocus = false
        resumeOnFocusGain = false
    }

    private fun onAudioFocusChange(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                pipeline.setVolume(1f)
                if (resumeOnFocusGain && playWhenReady) {
                    resumeOnFocusGain = false
                    suppression = Player.PLAYBACK_SUPPRESSION_REASON_NONE
                    pipeline.resume()
                    invalidateAndPublish()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (playWhenReady) {
                    // Keep playWhenReady; playback is only suppressed until focus returns.
                    resumeOnFocusGain = true
                    suppression = Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
                    pipeline.pause()
                    saveProgress()
                    invalidateAndPublish()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasFocus = false
                resumeOnFocusGain = false
                pause(abandonFocus = false)
            }
        }
    }

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && playWhenReady) {
                pause(abandonFocus = true)
            }
        }
    }

    private fun registerNoisyReceiver() {
        if (noisyRegistered) return
        ContextCompat.registerReceiver(
            context,
            noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        noisyRegistered = true
    }

    private fun unregisterNoisyReceiver() {
        if (!noisyRegistered) return
        runCatching { context.unregisterReceiver(noisyReceiver) }
        noisyRegistered = false
    }

    val currentBookId: Long? get() = book?.id

    /** The settings that require rebuilding the engine when changed. */
    private data class EngineSettingsKey(
        val engine: Any,
        val model: String,
        val speaker: Int?,
        val system: String?,
        val modelInstalled: Boolean,
    ) {
        companion object {
            fun of(s: AppSettings, installed: Boolean) =
                EngineSettingsKey(s.engine, s.modelId, s.speakers[s.modelId], s.systemEnginePackage, installed)
        }
    }

    private companion object {
        const val TAG = "ReaderPlayer"
        const val WAKE_LOCK_TIMEOUT_MS = 10 * 60 * 1000L
    }
}
