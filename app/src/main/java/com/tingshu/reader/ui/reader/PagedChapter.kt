package com.tingshu.reader.ui.reader

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.tingshu.reader.R
import com.tingshu.reader.epub.ChapterContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

/** Where a chapter opens when it is shown. */
sealed interface PageAnchor {
    data object Start : PageAnchor
    data object End : PageAnchor
    data class Sentence(val index: Int) : PageAnchor
}

/** A chapter's sentences laid out as one text, with each sentence's character range. */
private class ChapterText(chapter: ChapterContent) {
    val sentences = chapter.sentences
    /** sentenceStart[i] is where sentence i begins; the last entry is the text length. */
    val sentenceStart = IntArray(sentences.size + 1)
    val length: Int
    /** The first sentence is the chapter heading. */
    val hasHeading: Boolean

    init {
        var offset = 0
        sentences.forEachIndexed { i, s ->
            sentenceStart[i] = offset
            offset += s.text.length
        }
        sentenceStart[sentences.size] = offset
        length = offset
        hasHeading = sentences.isNotEmpty() && sentences[0].text == chapter.title &&
            sentences.getOrNull(1)?.paragraphIndex != sentences[0].paragraphIndex
    }

    /** The sentence that contains character [offset]. */
    fun sentenceAt(offset: Int): Int {
        var lo = 0
        var hi = sentences.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (sentenceStart[mid] <= offset) lo = mid else hi = mid - 1
        }
        return lo
    }
}

private class Pagination(val text: ChapterText, val pageStarts: IntArray) {
    val pageCount get() = pageStarts.size
    fun pageEnd(page: Int) = if (page + 1 < pageStarts.size) pageStarts[page + 1] else text.length

    fun pageOfSentence(sentence: Int): Int {
        val offset = text.sentenceStart[sentence.coerceIn(0, text.sentences.size - 1)]
        var lo = 0
        var hi = pageStarts.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (pageStarts[mid] <= offset) lo = mid else hi = mid - 1
        }
        return lo
    }

    /**
     * The first sentence that begins on [page] (or the one running through it), so that
     * [pageOfSentence] of the result is [page] again.
     */
    fun firstSentenceOf(page: Int): Int {
        val p = page.coerceIn(0, pageStarts.size - 1)
        val s = text.sentenceAt(pageStarts[p])
        val next = s + 1
        return if (text.sentenceStart[s] < pageStarts[p] && next < text.sentences.size && text.sentenceStart[next] < pageEnd(p)) {
            next
        } else {
            s
        }
    }
}

private class Styles(
    val body: TextStyle,
    val current: SpanStyle,
    val selected: SpanStyle,
)

private val BodyParagraph = ParagraphStyle(textIndent = TextIndent(firstLine = 2.em), lineBreak = LineBreak.Simple)
private val ContinuedParagraph = ParagraphStyle(lineBreak = LineBreak.Simple)
private val HeadingParagraph = ParagraphStyle(lineHeight = 40.sp, lineBreak = LineBreak.Simple)
private val HeadingSpan = SpanStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold)

/**
 * The characters [start, end) of a chapter as styled text. Line breaking is greedy
 * ([LineBreak.Simple]), so a page cut at a line start wraps exactly as the whole chapter did.
 */
private fun buildText(
    text: ChapterText,
    start: Int,
    end: Int,
    current: Int,
    selected: Int,
    styles: Styles?,
    onTap: (Int) -> Unit,
): AnnotatedString = buildAnnotatedString {
    if (start >= end) return@buildAnnotatedString
    var i = text.sentenceAt(start)
    while (i < text.sentences.size && text.sentenceStart[i] < end) {
        val paragraph = text.sentences[i].paragraphIndex
        var last = i
        while (last + 1 < text.sentences.size && text.sentences[last + 1].paragraphIndex == paragraph &&
            text.sentenceStart[last + 1] < end
        ) {
            last++
        }
        val paragraphStart = text.sentenceStart[i]
        val startsHere = paragraphStart >= start &&
            (i == 0 || text.sentences[i - 1].paragraphIndex != paragraph)
        val heading = i == 0 && text.hasHeading
        val firstChar = text.sentences[i].text.firstOrNull()
        val paragraphStyle = when {
            heading -> HeadingParagraph
            startsHere && firstChar != null && !firstChar.isWhitespace() -> BodyParagraph
            else -> ContinuedParagraph
        }
        withStyle(paragraphStyle) {
            for (s in i..last) {
                val from = maxOf(text.sentenceStart[s], start) - text.sentenceStart[s]
                val to = minOf(text.sentenceStart[s + 1], end) - text.sentenceStart[s]
                val piece = text.sentences[s].text.substring(from, to)
                val span = when {
                    styles == null -> SpanStyle()
                    s == selected -> styles.selected
                    s == current -> styles.current
                    else -> SpanStyle()
                }
                val styled = if (heading) HeadingSpan.merge(span) else span
                withLink(LinkAnnotation.Clickable("s$s", TextLinkStyles(style = styled)) { onTap(s) }) {
                    append(piece)
                }
            }
        }
        i = last + 1
    }
}

/** Splits the chapter into pages that fit [width] x [height] pixels. */
private fun paginate(text: ChapterText, measurer: TextMeasurer, style: TextStyle, width: Int, height: Int): IntArray {
    if (text.length == 0) return intArrayOf(0)
    val layout = measurer.measure(
        buildText(text, 0, text.length, -1, -1, null) {},
        style = style,
        constraints = Constraints(maxWidth = width),
    )
    val starts = ArrayList<Int>()
    starts += 0
    var pageStart = 0
    var pageTop = 0f
    for (line in 0 until layout.lineCount) {
        val lineStart = layout.getLineStart(line)
        if (layout.getLineBottom(line) - pageTop > height && lineStart > pageStart) {
            starts += lineStart
            pageStart = lineStart
            pageTop = layout.getLineTop(line)
        }
    }
    return starts.toIntArray()
}

/**
 * One chapter as swipeable pages. Swiping past the first or last page asks for the neighbouring
 * chapter. Tapping a sentence reports it through [onSentenceTap].
 */
@Composable
fun PagedChapter(
    chapterIndex: Int,
    chapter: ChapterContent,
    previousTitle: String?,
    nextTitle: String?,
    anchor: PageAnchor,
    /** The sentence being read aloud in this chapter, or -1. */
    currentSentence: Int,
    selectedSentence: Int,
    /** Turn pages along with the voice. */
    follow: Boolean,
    onSentenceTap: (Int) -> Unit,
    onUserPaged: () -> Unit,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
    /** Reports the first sentence on the page being shown. */
    onPageShown: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val text = remember(chapter) { ChapterText(chapter) }
    val colors = MaterialTheme.colorScheme
    val body = MaterialTheme.typography.bodyLarge.copy(
        fontSize = 19.sp,
        lineHeight = 32.sp,
        color = colors.onSurface,
    )
    val styles = Styles(
        body = body,
        current = SpanStyle(background = colors.primaryContainer, color = colors.onPrimaryContainer),
        selected = SpanStyle(
            background = colors.tertiaryContainer,
            color = colors.onTertiaryContainer,
            textDecoration = TextDecoration.Underline,
        ),
    )
    val density = LocalDensity.current
    val fonts = LocalFontFamilyResolver.current
    val direction = LocalLayoutDirection.current

    BoxWithConstraints(modifier.fillMaxSize()) {
        val horizontal = with(density) { 22.dp.roundToPx() }
        val top = with(density) { 12.dp.roundToPx() }
        val footer = with(density) { 28.dp.roundToPx() }
        val width = constraints.maxWidth - 2 * horizontal
        val height = constraints.maxHeight - top - footer
        var pagination by remember(chapter) { mutableStateOf<Pagination?>(null) }
        LaunchedEffect(text, width, height, body, density) {
            if (width <= 0 || height <= 0) return@LaunchedEffect
            pagination = withContext(Dispatchers.Default) {
                // A private measurer without cache: TextMeasurer's cache is not thread-safe.
                val measurer = TextMeasurer(fonts, density, direction, cacheSize = 0)
                Pagination(text, paginate(text, measurer, body, width, height))
            }
        }
        val pages = pagination
        if (pages == null) {
            CircularProgressIndicator(Modifier.align(Alignment.Center))
            return@BoxWithConstraints
        }
        val lead = if (previousTitle != null) 1 else 0
        val trail = if (nextTitle != null) 1 else 0
        val initial = remember(pages) {
            lead + when (anchor) {
                PageAnchor.Start -> 0
                PageAnchor.End -> pages.pageCount - 1
                is PageAnchor.Sentence -> pages.pageOfSentence(anchor.index)
            }
        }
        key(pages) {
            val pager = rememberPagerState(initialPage = initial) { lead + pages.pageCount + trail }
            ChapterPager(
                pager, pages, lead, styles, previousTitle, nextTitle, currentSentence, selectedSentence, follow,
                horizontal, top, onSentenceTap, onUserPaged, onPreviousChapter, onNextChapter, onPageShown,
            )
        }
    }
}

@Composable
private fun ChapterPager(
    pager: PagerState,
    pages: Pagination,
    lead: Int,
    styles: Styles,
    previousTitle: String?,
    nextTitle: String?,
    currentSentence: Int,
    selectedSentence: Int,
    follow: Boolean,
    horizontalPx: Int,
    topPx: Int,
    onSentenceTap: (Int) -> Unit,
    onUserPaged: () -> Unit,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onPageShown: (Int) -> Unit,
) {
    val density = LocalDensity.current
    val userPaged by rememberUpdatedState(onUserPaged)
    val previous by rememberUpdatedState(onPreviousChapter)
    val next by rememberUpdatedState(onNextChapter)
    val shown by rememberUpdatedState(onPageShown)

    LaunchedEffect(pager) {
        pager.interactionSource.interactions.collect { if (it is DragInteraction.Start) userPaged() }
    }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.distinctUntilChanged().collect { page ->
            when {
                page < lead -> previous()
                page >= lead + pages.pageCount -> next()
                else -> shown(pages.firstSentenceOf(page - lead))
            }
        }
    }
    // Turn the page with the voice.
    LaunchedEffect(pager, follow, currentSentence) {
        if (!follow || currentSentence < 0 || pager.isScrollInProgress) return@LaunchedEffect
        val target = lead + pages.pageOfSentence(currentSentence)
        if (pager.currentPage != target) pager.animateScrollToPage(target)
    }

    HorizontalPager(state = pager, beyondViewportPageCount = 1, modifier = Modifier.fillMaxSize()) { index ->
        val page = index - lead
        when {
            page < 0 -> ChapterEdge(stringResource(R.string.previous_chapter_page, previousTitle.orEmpty()))
            page >= pages.pageCount -> ChapterEdge(stringResource(R.string.next_chapter_page, nextTitle.orEmpty()))
            else -> Column(Modifier.fillMaxSize()) {
                val start = pages.pageStarts[page]
                val end = pages.pageEnd(page)
                val content = remember(pages, page, currentSentence, selectedSentence, styles) {
                    buildText(pages.text, start, end, currentSentence, selectedSentence, styles, onSentenceTap)
                }
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clipToBounds()
                        .padding(
                            start = with(density) { horizontalPx.toDp() },
                            end = with(density) { horizontalPx.toDp() },
                            top = with(density) { topPx.toDp() },
                        ),
                ) {
                    Text(content, style = styles.body)
                }
                Text(
                    stringResource(R.string.page_indicator, page + 1, pages.pageCount),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().height(28.dp).padding(top = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun ChapterEdge(label: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(
            label,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
            textAlign = TextAlign.Center,
        )
    }
}
