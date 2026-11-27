package com.tingshu.reader.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.tingshu.reader.MainActivity
import com.tingshu.reader.R
import com.tingshu.reader.appContainer
import com.tingshu.reader.data.ReadingPosition
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch

/**
 * Foreground media service (type `mediaPlayback`) hosting the [ReaderPlayer]. media3 handles the
 * notification, lock screen controls, headset buttons and the foreground lifecycle.
 */
@UnstableApi
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private lateinit var player: ReaderPlayer
    private val scope = MainScope()

    override fun onCreate() {
        super.onCreate()
        player = ReaderPlayer(this, appContainer)
        val sessionPlayer = SentenceNavigationPlayer(player)

        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setChannelName(R.string.notification_channel_playback)
                .build()
                .apply { setSmallIcon(R.drawable.ic_notification) },
        )

        session = MediaSession.Builder(this, sessionPlayer)
            .setCallback(SessionCallback())
            .setSessionActivity(sessionActivity(null))
            .setMediaButtonPreferences(mediaButtons())
            .build()

        // Keep "tap notification" pointing at the book being read.
        scope.launch {
            appContainer.playbackStatus.status.map { it.bookId }.distinctUntilChanged().collect { id ->
                session?.setSessionActivity(sessionActivity(id))
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep reading in the background while playing; otherwise go away with the task.
        if (!player.playWhenReady || player.mediaItemCount == 0) {
            pauseAllPlayersAndStopSelf()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    private fun sessionActivity(bookId: Long?): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (bookId != null) putExtra(MainActivity.EXTRA_BOOK_ID, bookId)
        }
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun mediaButtons(): List<CommandButton> = listOf(
        CommandButton.Builder(CommandButton.ICON_SKIP_BACK)
            .setDisplayName(getString(R.string.previous_chapter))
            .setSessionCommand(ReaderCommands.command(ReaderCommands.PREVIOUS_CHAPTER))
            .setSlots(CommandButton.SLOT_BACK_SECONDARY, CommandButton.SLOT_OVERFLOW)
            .build(),
        CommandButton.Builder(CommandButton.ICON_PREVIOUS)
            .setDisplayName(getString(R.string.previous_sentence))
            .setPlayerCommand(Player.COMMAND_SEEK_TO_PREVIOUS)
            .setSlots(CommandButton.SLOT_BACK)
            .build(),
        CommandButton.Builder(CommandButton.ICON_NEXT)
            .setDisplayName(getString(R.string.next_sentence))
            .setPlayerCommand(Player.COMMAND_SEEK_TO_NEXT)
            .setSlots(CommandButton.SLOT_FORWARD)
            .build(),
        CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD)
            .setDisplayName(getString(R.string.next_chapter))
            .setSessionCommand(ReaderCommands.command(ReaderCommands.NEXT_CHAPTER))
            .setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW)
            .build(),
    )

    private inner class SessionCallback : MediaSession.Callback {

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
            ReaderCommands.all.forEach { commands.add(ReaderCommands.command(it)) }
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                .setAvailableSessionCommands(commands.build())
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                ReaderCommands.SEEK_SENTENCE -> player.seekTo(
                    ReadingPosition(
                        args.getInt(ReaderCommands.ARG_CHAPTER),
                        args.getInt(ReaderCommands.ARG_SENTENCE),
                    ),
                    startPlaying = args.getBoolean(ReaderCommands.ARG_PLAY, false),
                )
                ReaderCommands.NEXT_SENTENCE -> player.nextSentence()
                ReaderCommands.PREVIOUS_SENTENCE -> player.previousSentence()
                ReaderCommands.NEXT_CHAPTER -> player.nextChapter()
                ReaderCommands.PREVIOUS_CHAPTER -> player.previousChapter()
                ReaderCommands.SET_SLEEP_TIMER -> player.setSleepTimer(args.getInt(ReaderCommands.ARG_MINUTES))
                ReaderCommands.RELOAD_ENGINE -> player.reloadEngine()
                else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> =
            // Items only carry a "book:<id>" media id; the player resolves them itself.
            Futures.immediateFuture(mediaItems)

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val bookId = appContainer.settings.current().lastBookId
                ?: throw UnsupportedOperationException("Nothing to resume")
            val book = appContainer.books.getBook(bookId)
                ?: throw UnsupportedOperationException("Last book was deleted")
            val item = MediaItem.Builder()
                .setMediaId(ReaderCommands.mediaId(bookId))
                .setMediaMetadata(
                    androidx.media3.common.MediaMetadata.Builder()
                        .setTitle(book.book.title)
                        .setArtist(book.book.author)
                        .build(),
                )
                .build()
            MediaSession.MediaItemsWithStartPosition(listOf(item), 0, C.TIME_UNSET)
        }
    }
}

/**
 * Maps the standard previous/next controls (notification, lock screen, headset buttons) to
 * sentence navigation, and previous/next media item to chapter navigation. This bypasses
 * [Player]'s playlist logic, which would ignore "next" in the last chapter.
 */
@UnstableApi
private class SentenceNavigationPlayer(private val reader: ReaderPlayer) : ForwardingPlayer(reader) {
    override fun seekToNext() = reader.nextSentence()
    override fun seekToPrevious() = reader.previousSentence()
    override fun seekToNextMediaItem() = reader.nextChapter()
    override fun seekToPreviousMediaItem() = reader.previousChapter()
    override fun hasNextMediaItem(): Boolean = reader.hasNextSentence()
    override fun hasPreviousMediaItem(): Boolean = reader.hasPreviousSentence()
}
