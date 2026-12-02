package com.tingshu.reader.ui.reader

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.key
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Button
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.selection.selectable
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tingshu.reader.R
import com.tingshu.reader.data.AppSettings
import com.tingshu.reader.data.ReadingPosition
import com.tingshu.reader.epub.ChapterContent
import com.tingshu.reader.playback.PlaybackNotice
import com.tingshu.reader.playback.ReaderCommands
import com.tingshu.reader.playback.SleepTimer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    viewModel: ReaderViewModel = viewModel(),
) {
    val context = LocalContext.current
    val book by viewModel.book.collectAsStateWithLifecycle()
    val content by viewModel.content.collectAsStateWithLifecycle()
    val loadError by viewModel.loadError.collectAsStateWithLifecycle()
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val lastSleepChoice by viewModel.lastSleepChoice.collectAsStateWithLifecycle()

    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var showSpeed by rememberSaveable { mutableStateOf(false) }
    var showSleep by rememberSaveable { mutableStateOf(false) }
    var askedNotificationPermission by rememberSaveable { mutableStateOf(false) }

    // What the page shows; it can differ from the playback position while the user browses.
    var viewChapter by rememberSaveable { mutableIntStateOf(-1) }
    var anchor by remember { mutableStateOf<PageAnchor?>(null) }
    // Pages turn with the voice until the user turns them by hand.
    var follow by rememberSaveable { mutableStateOf(true) }
    var selected by rememberSaveable { mutableIntStateOf(-1) }
    var firstOnPage by rememberSaveable { mutableIntStateOf(-1) }
    var pendingStart by remember { mutableStateOf<(() -> Unit)?>(null) }

    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        // Playback works either way; the permission only controls the visible notification.
        pendingStart?.invoke()
        pendingStart = null
    }

    /** Runs [start], first asking once for the notification permission when playback begins. */
    fun startPlayback(start: () -> Unit) {
        val needsPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        if (needsPermission && !askedNotificationPermission && !ui.playing) {
            askedNotificationPermission = true
            pendingStart = start
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            start()
        }
    }

    fun readFrom(chapter: Int, sentence: Int) {
        selected = -1
        follow = true
        startPlayback { viewModel.seekTo(ReadingPosition(chapter, sentence), play = true) }
    }

    fun playPause() {
        val browsingElsewhere = !follow && firstOnPage >= 0 && viewChapter >= 0 &&
            (viewChapter != ui.position.chapter || firstOnPage != ui.position.sentence)
        if (!ui.playing && browsingElsewhere) {
            // Paused while looking at another page: read what is on screen.
            readFrom(viewChapter, firstOnPage)
        } else {
            startPlayback { viewModel.playPause() }
        }
    }

    fun showChapter(chapter: Int, at: PageAnchor) {
        if (chapter == viewChapter && at == anchor) return
        selected = -1
        firstOnPage = -1
        anchor = at
        viewChapter = chapter
    }

    // One-off notices from the player (engine fallback, errors).
    val noticeModelMissing = stringResource(R.string.notice_model_not_installed)
    val noticeModelFailed = stringResource(R.string.notice_model_failed)
    val noticeEngineError = stringResource(R.string.notice_engine_error)
    val noticeBookError = stringResource(R.string.notice_book_error)
    val openSettingsLabel = stringResource(R.string.settings_title)
    LaunchedEffect(status.notice) {
        val notice = status.notice ?: return@LaunchedEffect
        if (!viewModel.consumeNotice(notice.id)) return@LaunchedEffect
        val message = when (notice.kind) {
            PlaybackNotice.Kind.MODEL_NOT_INSTALLED -> noticeModelMissing
            PlaybackNotice.Kind.MODEL_FAILED -> noticeModelFailed.format(notice.detail.orEmpty())
            PlaybackNotice.Kind.ENGINE_ERROR -> noticeEngineError.format(notice.detail.orEmpty())
            PlaybackNotice.Kind.BOOK_ERROR -> noticeBookError.format(notice.detail.orEmpty())
        }
        val withAction = notice.kind == PlaybackNotice.Kind.MODEL_NOT_INSTALLED ||
            notice.kind == PlaybackNotice.Kind.MODEL_FAILED
        val result = snackbar.showSnackbar(
            message,
            actionLabel = if (withAction) openSettingsLabel else null,
            duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed) onOpenSettings()
    }

    val loaded = content
    val chapterIndex = ui.position.chapter
    // Follow the voice into a new chapter; open the book at the saved position.
    LaunchedEffect(loaded, book != null, chapterIndex, follow) {
        // Wait for the saved position as well as the text, or the book would open at the start.
        if (loaded == null || book == null) return@LaunchedEffect
        if (viewChapter < 0 || (follow && viewChapter != chapterIndex)) {
            showChapter(chapterIndex, PageAnchor.Sentence(ui.position.sentence))
        }
    }
    val shownChapter = if (viewChapter >= 0) viewChapter else chapterIndex
    val positionOnPage = shownChapter == chapterIndex && firstOnPage == ui.position.sentence
    // Playback started elsewhere (notification, headset) on the page shown: turn pages with it again.
    LaunchedEffect(ui.playing) { if (ui.playing && positionOnPage) follow = true }
    val chapter = loaded?.chapters?.getOrNull(shownChapter)

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet {
                Text(
                    stringResource(R.string.table_of_contents),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(16.dp),
                )
                HorizontalDivider()
                LazyColumn {
                    itemsIndexed(loaded?.toc.orEmpty()) { _, entry ->
                        NavigationDrawerItem(
                            label = {
                                Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            },
                            selected = entry.chapterIndex == shownChapter,
                            onClick = {
                                // Only opens the chapter; reading starts from a sentence the user taps.
                                follow = false
                                showChapter(entry.chapterIndex, PageAnchor.Start)
                                scope.launch { drawerState.close() }
                            },
                            modifier = Modifier.padding(start = (12 + entry.depth * 16).dp, end = 12.dp),
                        )
                    }
                }
            }
        },
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                book?.book?.title.orEmpty(),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium,
                            )
                            if (chapter != null) {
                                Text(
                                    chapter.title,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                        }
                    },
                    actions = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Icon(Icons.AutoMirrored.Filled.List, stringResource(R.string.table_of_contents))
                        }
                    },
                )
            },
            bottomBar = {
                ControlBar(
                    ui = ui,
                    sleepTimer = if (ui.active) status.sleepTimer else null,
                    fraction = loaded?.progress?.fraction(ui.position) ?: 0f,
                    onPlayPause = ::playPause,
                    onCommand = viewModel::command,
                    onSpeed = { showSpeed = true },
                    onSleep = { showSleep = true },
                    onBackToPosition = if (follow || loaded == null || (!ui.playing && positionOnPage)) {
                        null
                    } else {
                        {
                            follow = true
                            showChapter(chapterIndex, PageAnchor.Sentence(ui.position.sentence))
                        }
                    },
                )
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                when {
                    loadError != null -> Text(
                        stringResource(R.string.notice_book_error, loadError.orEmpty()),
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    )
                    chapter == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                    else -> {
                        val chapters = loaded.chapters
                        key(shownChapter) {
                            PagedChapter(
                                chapterIndex = shownChapter,
                                chapter = chapter,
                                previousTitle = chapters.getOrNull(shownChapter - 1)?.title,
                                nextTitle = chapters.getOrNull(shownChapter + 1)?.title,
                                anchor = anchor ?: PageAnchor.Sentence(ui.position.sentence),
                                currentSentence = if (shownChapter == chapterIndex) ui.position.sentence else -1,
                                selectedSentence = selected,
                                follow = follow,
                                onSentenceTap = { selected = if (selected == it) -1 else it },
                                onUserPaged = { follow = false },
                                onPreviousChapter = { showChapter(shownChapter - 1, PageAnchor.End) },
                                onNextChapter = { showChapter(shownChapter + 1, PageAnchor.Start) },
                                onPageShown = { first ->
                                    firstOnPage = first
                                    // A page turned by hand while not listening is the new reading position.
                                    if (!follow && !ui.playing) {
                                        viewModel.rememberPosition(ReadingPosition(shownChapter, first))
                                    }
                                },
                            )
                        }
                        val selectedText = chapter.sentences.getOrNull(selected)?.text
                        if (selectedText != null) {
                            SentenceActionBar(
                                sentence = selectedText,
                                onRead = { readFrom(shownChapter, selected) },
                                onDismiss = { selected = -1 },
                                modifier = Modifier.align(Alignment.BottomCenter),
                            )
                        }
                    }
                }
            }
        }
    }

    if (showSpeed) {
        SpeedDialog(
            initial = ui.speed,
            onDismiss = { showSpeed = false },
            onConfirm = {
                viewModel.setSpeed(it)
                showSpeed = false
            },
        )
    }
    if (showSleep) {
        SleepTimerDialog(
            active = status.sleepTimer != null && ui.active,
            initial = lastSleepChoice,
            onDismiss = { showSleep = false },
            onConfirm = {
                viewModel.setSleepTimer(it)
                showSleep = false
            },
        )
    }
}

/** Shown after a sentence is tapped: start reading from it. */
@Composable
private fun SentenceActionBar(sentence: String, onRead: () -> Unit, onDismiss: () -> Unit, modifier: Modifier) {
    Card(
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp, end = 4.dp)) {
            Text(
                sentence.trim(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Button(onClick = onRead, modifier = Modifier.padding(start = 8.dp)) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.read_from_here))
            }
            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, stringResource(R.string.cancel)) }
        }
    }
}

@Composable
private fun ControlBar(
    ui: ReaderViewModel.UiState,
    sleepTimer: SleepTimer?,
    fraction: Float,
    onPlayPause: () -> Unit,
    onCommand: (String) -> Unit,
    onSpeed: () -> Unit,
    onSleep: () -> Unit,
    /** Shown while the user browses away from the reading position. */
    onBackToPosition: (() -> Unit)?,
) {
    BottomAppBar(contentPadding = PaddingValues(horizontal = 8.dp)) {
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onSpeed) {
                    Text(stringResource(R.string.speed_value, String.format(Locale.ROOT, "%.1f", ui.speed)))
                }
                TextButton(onClick = onSleep) {
                    Icon(Icons.Default.Bedtime, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(sleepTimerLabel(sleepTimer))
                }
                Spacer(Modifier.weight(1f))
                if (onBackToPosition != null) {
                    TextButton(onClick = onBackToPosition) {
                        Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.back_to_reading_position_short))
                    }
                }
                Text(
                    stringResource(R.string.progress_percent, (fraction * 100).roundToInt()),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(end = 12.dp),
                )
            }
            Row(
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                IconButton(onClick = { onCommand(ReaderCommands.PREVIOUS_CHAPTER) }) {
                    Icon(Icons.Default.SkipPrevious, stringResource(R.string.previous_chapter))
                }
                IconButton(onClick = { onCommand(ReaderCommands.PREVIOUS_SENTENCE) }) {
                    Icon(Icons.Default.FastRewind, stringResource(R.string.previous_sentence))
                }
                FilledIconButton(onClick = onPlayPause, modifier = Modifier.size(56.dp)) {
                    when {
                        ui.buffering -> CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        ui.playing -> Icon(Icons.Default.Pause, stringResource(R.string.pause))
                        else -> Icon(Icons.Default.PlayArrow, stringResource(R.string.play))
                    }
                }
                IconButton(onClick = { onCommand(ReaderCommands.NEXT_SENTENCE) }) {
                    Icon(Icons.Default.FastForward, stringResource(R.string.next_sentence))
                }
                IconButton(onClick = { onCommand(ReaderCommands.NEXT_CHAPTER) }) {
                    Icon(Icons.Default.SkipNext, stringResource(R.string.next_chapter))
                }
            }
        }
    }
}

@Composable
private fun sleepTimerLabel(timer: SleepTimer?): String {
    if (timer == null) return stringResource(R.string.sleep_timer)
    if (timer.endOfChapter != null) return stringResource(R.string.sleep_end_of_chapter_short)
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(timer) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(1_000)
        }
    }
    val remaining = ((timer.endsAtElapsedMs ?: now) - now).coerceAtLeast(0) / 1000
    return String.format(Locale.ROOT, "%d:%02d", remaining / 60, remaining % 60)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpeedDialog(initial: Float, onDismiss: () -> Unit, onConfirm: (Float) -> Unit) {
    val state = remember {
        SliderState(
            initial,
            ((AppSettings.MAX_SPEED - AppSettings.MIN_SPEED) * 10).roundToInt() - 1,
            AppSettings.MIN_SPEED..AppSettings.MAX_SPEED,
        )
    }
    val value = (state.value * 10).roundToInt() / 10f
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.speed_title)) },
        text = {
            Column {
                Text(
                    stringResource(R.string.speed_value, String.format(Locale.ROOT, "%.1f", value)),
                    style = MaterialTheme.typography.headlineSmall,
                )
                Slider(state = state, onValueChange = { state.value = it })
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(0.8f, 1.0f, 1.2f, 1.5f, 2.0f).forEach { preset ->
                        TextButton(onClick = { state.value = preset }) {
                            Text(preset.toString())
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(value) }) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun SleepTimerDialog(active: Boolean, initial: Int, onDismiss: () -> Unit, onConfirm: (Int) -> Unit) {
    val options = listOf(15, 30, 45, 60, 90, AppSettings.SLEEP_END_OF_CHAPTER)
    var selected by remember { mutableIntStateOf(if (initial in options) initial else 30) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sleep_timer)) },
        text = {
            Column {
                options.forEach { option ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = selected == option, role = Role.RadioButton) { selected = option }
                            .padding(vertical = 4.dp),
                    ) {
                        RadioButton(selected = selected == option, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            if (option == AppSettings.SLEEP_END_OF_CHAPTER) {
                                stringResource(R.string.sleep_end_of_chapter)
                            } else {
                                pluralStringResource(R.plurals.sleep_minutes, option, option)
                            },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(selected) }) { Text(stringResource(R.string.start)) } },
        dismissButton = {
            Row {
                if (active) {
                    TextButton(onClick = { onConfirm(0) }) { Text(stringResource(R.string.sleep_cancel)) }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}
