package com.mardous.booming.ui.screen.lyrics

import android.content.ClipData
import android.os.Build
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.verticalScrollAxisRange
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.util.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mardous.booming.R
import com.mardous.booming.core.model.lyrics.LyricsViewSettings
import com.mardous.booming.data.model.lyrics.LyricsLineEdit
import com.mardous.booming.data.model.lyrics.LyricsSource
import com.mardous.booming.data.model.lyrics.LyricsTextKind
import com.mardous.booming.data.model.lyrics.SyncedLyrics
import com.mardous.booming.extensions.media.asReadableDuration
import com.mardous.booming.extensions.showToast
import com.mardous.booming.ui.component.compose.AnimatedEqBars
import com.mardous.booming.ui.component.compose.decoration.FadingEdges
import com.mardous.booming.ui.component.compose.decoration.fadingEdges
import com.mardous.booming.ui.screen.player.PlayerViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** How the synced sheet follows playback. Both are pure functions of the playback position. */
enum class LyricsScrollMode {
    /** Moves at a steady pace so that each line reaches the anchor exactly when it starts. */
    Smooth,

    /** Holds still, then slides to the next line during the last moments before it starts. */
    Line
}

private const val LINE_SLIDE_MS = 400L
private const val SETTLE_MS = 350
private const val SEEK_LAND_TIMEOUT_MS = 1500L
private const val INACTIVE_ALPHA = 0.45f
private const val SUB_TEXT_SCALE = 1.4f

/**
 * Drop-in alternative to [LyricsSurface] whose synced view follows foobar2000's ESLyric panel:
 *
 * - The current line sits at a fixed anchor (centre, or top when "center current line" is off) and
 *   the whole sheet is positioned as a function of playback time ([LyricsScrollMode]), so seeking,
 *   pausing or changing speed can never leave it out of place.
 * - Karaoke fill: the current line is painted in the highlight colour from its leading edge,
 *   linearly over the line for line-synced lyrics ("progressive coloring") or word by word for
 *   word-synced lyrics ("syllable lyrics"). With neither, the whole current line is highlighted.
 * - Drag to seek: dragging the sheet shows a time marker at the anchor; releasing it on another
 *   line seeks there, then the sheet eases back under playback control.
 * - Translation, transliteration and background vocals are drawn below their line, smaller.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LyricsSurfaceV2(
    playerViewModel: PlayerViewModel,
    lyricsViewModel: LyricsViewModel,
    uiState: LyricsUiState,
    settings: LyricsViewSettings,
    contentPadding: PaddingValues,
    fadingEdges: FadingEdges,
    textAlign: TextAlign?,
    isPlaying: Boolean,
    isPowerSaveMode: Boolean,
    hasBackgroundEffects: Boolean,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier,
    scrollMode: LyricsScrollMode = LyricsScrollMode.Smooth
) {
    val colorScheme = MaterialTheme.colorScheme
    val contentColor = when {
        hasBackgroundEffects -> Color.White
        settings.mode == LyricsViewSettings.Mode.Player -> colorScheme.onSurface
        else -> colorScheme.secondary
    }

    // Collected here (outside the uiState branches, which are recreated on every song change)
    // so the stale-progress tracking survives the switch
    val song by playerViewModel.currentSongFlow.collectAsStateWithLifecycle()
    val rawPlayerProgress by playerViewModel.progressFlow.collectAsStateWithLifecycle()
    val playerProgress = rememberFreshProgress(song.id, rawPlayerProgress)

    // Line being edited (external file lyrics only); reset when the song changes
    var lineEdit by remember(song.id) { mutableStateOf<LyricsLineEdit?>(null) }
    lineEdit?.let { edit ->
        LyricsLineEditDialog(
            initialText = edit.oldText,
            events = lyricsViewModel.lineEditEvent,
            onSave = { newText -> lyricsViewModel.saveLyricsLine(song, edit.copy(newText = newText)) },
            onFolderAccessResult = { lyricsViewModel.onFolderAccessResult(it) },
            onDismiss = { lineEdit = null }
        )
    }

    Box(modifier) {
        when (uiState) {
            is LyricsUiState.Empty -> NoLyricsText(contentColor, Modifier.align(Alignment.Center))

            is LyricsUiState.Loading -> {
                CircularWavyProgressIndicator(
                    color = contentColor,
                    modifier = Modifier.align(Alignment.Center)
                )
            }

            is LyricsUiState.Instrumental -> {
                AnimatedEqBars(
                    color = contentColor,
                    isPlaying = isPlaying,
                    barCount = 5,
                    modifier = Modifier
                        .size(56.dp)
                        .align(Alignment.Center)
                )
            }

            is LyricsUiState.Plain -> {
                val scrollState = rememberScrollState()

                LaunchedEffect(song) {
                    scrollState.scrollTo(0)
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .nestedScroll(rememberNestedScrollInteropConnection())
                        .fadingEdges(fadingEdges)
                        .verticalScroll(scrollState)
                        .padding(contentPadding)
                ) {
                    // Long-press to select and copy
                    SelectionContainer {
                        Text(
                            text = uiState.lyrics,
                            color = contentColor,
                            textAlign = textAlign,
                            style = settings.unsyncedStyle,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            is LyricsUiState.Synced -> {
                val lyrics = uiState.syncedLyrics
                if (lyrics.lines.isEmpty()) {
                    NoLyricsText(contentColor, Modifier.align(Alignment.Center))
                } else {
                    val playbackSpeed by playerViewModel.playbackSpeed.collectAsStateWithLifecycle()

                    // Per-frame position while playing; otherwise the reported progress, which
                    // also follows seeks made while paused
                    val followFrames = isPlaying && !isPowerSaveMode
                    val smoothProgress = rememberSmoothPlaybackPosition(
                        id = song.id,
                        playerProgress = playerProgress,
                        playbackSpeed = playbackSpeed,
                        isPlaying = followFrames
                    )
                    val reportedProgress = rememberUpdatedState(playerProgress)
                    val useFrames = rememberUpdatedState(followFrames)
                    val position = remember(smoothProgress) {
                        derivedStateOf {
                            if (useFrames.value) smoothProgress.value else reportedProgress.value
                        }
                    }

                    EsLyricsSheet(
                        lyrics = lyrics,
                        position = position,
                        songId = song.id,
                        settings = settings,
                        scrollMode = scrollMode,
                        contentPadding = contentPadding,
                        fadingEdges = fadingEdges,
                        contentColor = contentColor,
                        enableShadow = settings.shadowEffect && hasBackgroundEffects && !isPowerSaveMode,
                        // Tapping a line only seeks while playing
                        onLineClick = { line ->
                            if (isPlaying) onSeekTo((line.start - lyrics.offset).coerceAtLeast(0))
                        },
                        // Releasing a drag on another line is a deliberate seek, playing or not
                        onDragSeek = { line -> onSeekTo((line.start - lyrics.offset).coerceAtLeast(0)) },
                        // Lyrics from an external file: long-press opens the line editor instead of copying
                        onEditText = if (uiState.source == LyricsSource.File) {
                            { line, kind, text -> lineEdit = LyricsLineEdit(line.start, kind, text) }
                        } else null,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }
}

@Composable
private fun NoLyricsText(color: Color, modifier: Modifier = Modifier) {
    Text(
        text = stringResource(R.string.no_lyrics_found),
        color = color,
        style = MaterialTheme.typography.bodyLarge,
        modifier = modifier.padding(horizontal = 16.dp)
    )
}

@Composable
private fun EsLyricsSheet(
    lyrics: SyncedLyrics,
    position: State<Long>,
    songId: Long,
    settings: LyricsViewSettings,
    scrollMode: LyricsScrollMode,
    contentPadding: PaddingValues,
    fadingEdges: FadingEdges,
    contentColor: Color,
    enableShadow: Boolean,
    onLineClick: (SyncedLyrics.Line) -> Unit,
    onDragSeek: (SyncedLyrics.Line) -> Unit,
    onEditText: ((SyncedLyrics.Line, LyricsTextKind, String) -> Unit)?,
    modifier: Modifier = Modifier
) {
    val lines = lyrics.lines
    val timeline = remember(lyrics) { LyricsTimeline(lyrics) }
    // Lyrics time: playback position shifted by the lyrics' own offset
    val time: () -> Long = remember(position, lyrics.offset) { { position.value + lyrics.offset } }
    val currentIndex by remember(timeline, time) { derivedStateOf { timeline.indexAt(time()) } }

    val centerAnchor = settings.isCenterCurrentLine
    val geometryHolder = remember { GeometryHolder() }
    val drag = remember(songId, lyrics) { DragState() }

    fun displayedScroll(geometry: SheetGeometry): Float {
        val auto = timeline.scrollAt(time(), geometry, scrollMode)
        val held = drag.held ?: return auto
        return lerp(held, auto, drag.blend)
    }

    val interactionSource = remember { MutableInteractionSource() }
    val isDragged by interactionSource.collectIsDraggedAsState()
    val scrollableState = rememberScrollableState { delta ->
        val geometry = geometryHolder.geometry ?: return@rememberScrollableState 0f
        val current = displayedScroll(geometry)
        // Finger down (delta > 0) moves the sheet down, i.e. back towards earlier lines
        val target = (current - delta).coerceIn(geometry.minScroll, geometry.maxScroll)
        val consumed = current - target
        // At either end the rest goes to the parent (e.g. the player panel)
        if (consumed != 0f || drag.held != null) {
            drag.held = target
            drag.blend = 0f
        }
        consumed
    }

    // Line under the anchor while dragging
    val dragTarget by remember(drag) {
        derivedStateOf {
            val held = drag.held
            if (isDragged && held != null) geometryHolder.geometry?.nearestLine(held) else null
        }
    }

    val latestOnDragSeek by rememberUpdatedState(onDragSeek)
    LaunchedEffect(isDragged, drag) {
        if (isDragged) return@LaunchedEffect
        val released = drag.held ?: return@LaunchedEffect
        val geometry = geometryHolder.geometry
        if (geometry != null) {
            val target = geometry.nearestLine(released)
            val auto = timeline.scrollAt(time(), geometry, scrollMode)
            val movedAway = abs(released - auto) > geometry.heights[target] / 2f
            if (target != timeline.indexAt(time()) && movedAway) {
                latestOnDragSeek(lines[target])
                // Rest on the chosen line until the player gets there, so the sheet doesn't
                // bounce back to the old position while the seek is in flight
                animate(released, geometry.anchors[target], animationSpec = tween(200)) { value, _ ->
                    drag.held = value
                }
                withTimeoutOrNull(SEEK_LAND_TIMEOUT_MS) {
                    snapshotFlow { timeline.indexAt(time()) }.first { it == target }
                }
            }
        }
        animate(drag.blend, 1f, animationSpec = tween(SETTLE_MS, easing = FastOutSlowInEasing)) { value, _ ->
            drag.blend = value
        }
        drag.held = null
        drag.blend = 0f
    }

    // Long-press: open the editor when the caller supports it (external file lyrics),
    // otherwise copy the pressed text
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val hapticFeedback = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()
    fun onTextLongPress(line: SyncedLyrics.Line, kind: LyricsTextKind, text: String) {
        if (text.isBlank()) return
        hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
        if (onEditText != null) {
            onEditText(line, kind, text)
            return
        }
        coroutineScope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("lyrics", text)))
        }
        // Android 13+ shows its own confirmation when the clipboard changes
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            context.showToast(R.string.lyrics_copied_to_clipboard)
        }
    }

    val highlightColor = contentColor
    val normalColor = contentColor.copy(alpha = INACTIVE_ALPHA)
    val style = remember(settings.syncedStyle, enableShadow) {
        if (enableShadow) {
            settings.syncedStyle.copy(
                shadow = Shadow(Color.Black.copy(alpha = .35f), Offset(0f, 2f), 8f)
            )
        } else settings.syncedStyle
    }
    val subStyle = remember(style) {
        style.copy(fontSize = style.fontSize / SUB_TEXT_SCALE, fontWeight = FontWeight.Normal)
    }
    val textAlign = if (settings.isCenterHorizontally) TextAlign.Center else TextAlign.Start
    val lineGap = settings.lineSpacing.dp

    Layout(
        contents = listOf(
            {
                lines.forEachIndexed { index, line ->
                    key(line.id, index) {
                        EsLyricsLine(
                            line = line,
                            isCurrent = index == currentIndex,
                            isDragTarget = index == dragTarget,
                            time = time,
                            fillEnd = timeline.fillEnd(index),
                            settings = settings,
                            textAlign = textAlign,
                            normalColor = normalColor,
                            highlightColor = highlightColor,
                            style = style,
                            subStyle = subStyle,
                            onClick = { onLineClick(line) },
                            onLongPress = { kind, text -> onTextLongPress(line, kind, text) }
                        )
                    }
                }
            },
            {
                dragTarget?.let { target ->
                    DragSeekIndicator(
                        timeMillis = (lines[target].start - lyrics.offset).coerceAtLeast(0),
                        color = contentColor
                    )
                }
            }
        ),
        modifier = modifier
            .clipToBounds()
            .fadingEdges(fadingEdges)
            // Lets the hosting View (player panel) know whether the sheet can still scroll
            .semantics {
                verticalScrollAxisRange = ScrollAxisRange(
                    value = {
                        geometryHolder.geometry?.let { displayedScroll(it) - it.minScroll } ?: 0f
                    },
                    maxValue = {
                        geometryHolder.geometry?.let { it.maxScroll - it.minScroll } ?: 0f
                    }
                )
            }
            .nestedScroll(rememberNestedScrollInteropConnection())
            .scrollable(
                state = scrollableState,
                orientation = Orientation.Vertical,
                flingBehavior = NoFlingBehavior,
                interactionSource = interactionSource
            )
    ) { (lineMeasurables, indicatorMeasurables), constraints ->
        val width = constraints.maxWidth
        val height = if (constraints.hasBoundedHeight) constraints.maxHeight else constraints.minHeight
        val padLeft = contentPadding.calculateLeftPadding(layoutDirection).roundToPx()
        val padRight = contentPadding.calculateRightPadding(layoutDirection).roundToPx()
        val padTop = contentPadding.calculateTopPadding().roundToPx()
        val padBottom = contentPadding.calculateBottomPadding().roundToPx()
        val gapPx = lineGap.roundToPx()

        val lineWidth = (width - padLeft - padRight).coerceAtLeast(0)
        val placeables = lineMeasurables.map {
            it.measure(Constraints(minWidth = lineWidth, maxWidth = lineWidth))
        }
        val tops = IntArray(placeables.size)
        val heights = IntArray(placeables.size)
        var y = 0
        placeables.forEachIndexed { i, placeable ->
            tops[i] = y
            heights[i] = placeable.height
            y += placeable.height + gapPx
        }
        val anchorY = if (centerAnchor) padTop + (height - padTop - padBottom) / 2f else padTop.toFloat()
        val anchors = FloatArray(placeables.size) {
            if (centerAnchor) tops[it] + heights[it] / 2f else tops[it].toFloat()
        }
        val geometry = SheetGeometry(heights, anchors)
        geometryHolder.geometry = geometry

        val indicator = indicatorMeasurables.firstOrNull()?.measure(Constraints(maxWidth = width))

        layout(width, height) {
            // Reading the position here only re-runs placement on every frame
            val shift = anchorY - displayedScroll(geometry)
            placeables.forEachIndexed { i, placeable ->
                val top = (tops[i] + shift).roundToInt()
                if (top + placeable.height > 0 && top < height) {
                    placeable.place(padLeft, top)
                }
            }
            if (indicator != null) {
                val target = dragTarget
                val center = if (centerAnchor || target == null) anchorY else anchorY + heights[target] / 2f
                indicator.place(0, (center - indicator.height / 2f).roundToInt())
            }
        }
    }
}

@Composable
private fun EsLyricsLine(
    line: SyncedLyrics.Line,
    isCurrent: Boolean,
    isDragTarget: Boolean,
    time: () -> Long,
    fillEnd: Long,
    settings: LyricsViewSettings,
    textAlign: TextAlign,
    normalColor: Color,
    highlightColor: Color,
    style: TextStyle,
    subStyle: TextStyle,
    onClick: () -> Unit,
    onLongPress: (LyricsTextKind, String) -> Unit
) {
    if (line.isEmpty) {
        // Instrumental gap: a short blank keeps the rhythm of the sheet
        val density = LocalDensity.current
        val gapHeight = if (style.fontSize.isSpecified) with(density) { (style.fontSize / 2).toDp() } else 12.dp
        Spacer(
            Modifier
                .fillMaxWidth()
                .height(gapHeight)
        )
        return
    }

    val wordSynced = settings.enableSyllableLyrics && line.isWordSynced
    val fillLine = settings.progressiveColoring
    val lineFraction: () -> Float = remember(line.start, fillEnd, time) {
        { fractionBetween(time(), line.start, fillEnd) }
    }
    val mainTiming = remember(line) {
        WordTiming.of(line.content.mainSyllables, line.content.content)
    }
    val backgroundTiming = remember(line) {
        WordTiming.of(line.content.backgroundSyllables, line.content.backgroundContent.orEmpty())
    }

    // Fill sources of the current line; null paints the text in a single colour
    val mainFill: (() -> Float)? = when {
        !isCurrent -> null
        wordSynced -> ({ mainTiming.charsAt(time()) })
        fillLine -> lineFraction
        else -> null
    }
    val subFill: (() -> Float)? = if (isCurrent && (wordSynced || fillLine)) lineFraction else null

    fun baseColor(fill: (() -> Float)?): Color =
        if (isDragTarget || (isCurrent && fill == null)) highlightColor else normalColor

    Column(
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        val mainText = line.content.content
        KaraokeText(
            text = mainText,
            style = style,
            textAlign = textAlign,
            baseColor = baseColor(mainFill),
            fillColor = highlightColor,
            fill = mainFill,
            fillByChars = wordSynced,
            modifier = Modifier.lineGestures(onClick) { onLongPress(LyricsTextKind.Main, mainText) }
        )

        if (line.hasBackgroundVocals) {
            val backgroundText = line.content.backgroundContent.orEmpty()
            val backgroundFill: (() -> Float)? = when {
                !isCurrent -> null
                wordSynced -> ({ backgroundTiming.charsAt(time()) })
                fillLine -> lineFraction
                else -> null
            }
            KaraokeText(
                text = backgroundText,
                style = subStyle,
                textAlign = textAlign,
                baseColor = baseColor(backgroundFill),
                fillColor = highlightColor,
                fill = backgroundFill,
                fillByChars = wordSynced,
                modifier = Modifier.lineGestures(onClick) {
                    onLongPress(LyricsTextKind.Background, backgroundText)
                }
            )
        }

        val transliteration = line.transliteration
        if (settings.showTransliteration && transliteration != null && !transliteration.isEmpty) {
            val text = transliteration.content
            KaraokeText(
                text = text,
                style = subStyle,
                textAlign = textAlign,
                baseColor = baseColor(subFill),
                fillColor = highlightColor,
                fill = subFill,
                fillByChars = false,
                modifier = Modifier.lineGestures(onClick) {
                    onLongPress(LyricsTextKind.Transliteration, text)
                }
            )
        }

        val translation = line.translation
        if (settings.showTranslation && translation != null && !translation.isEmpty) {
            val text = translation.content
            KaraokeText(
                text = text,
                style = subStyle,
                textAlign = textAlign,
                baseColor = baseColor(subFill),
                fillColor = highlightColor,
                fill = subFill,
                fillByChars = false,
                modifier = Modifier.lineGestures(onClick) {
                    onLongPress(LyricsTextKind.Translation, text)
                }
            )
        }
    }
}

private fun Modifier.lineGestures(onClick: () -> Unit, onLongClick: () -> Unit): Modifier =
    combinedClickable(
        indication = null,
        interactionSource = null,
        onClick = onClick,
        onLongClick = onLongClick
    )

/**
 * Text painted in [baseColor], with the part reached by [fill] painted over in [fillColor].
 * [fill] is a 0..1 fraction of the text width, or a character position when [fillByChars].
 * It is read only while drawing, so progress redraws the text without recomposing it.
 */
@Composable
private fun KaraokeText(
    text: String,
    style: TextStyle,
    textAlign: TextAlign,
    baseColor: Color,
    fillColor: Color,
    fill: (() -> Float)?,
    fillByChars: Boolean,
    modifier: Modifier = Modifier
) {
    val layoutHolder = remember { TextLayoutHolder() }
    Text(
        text = text,
        color = baseColor,
        style = style,
        textAlign = textAlign,
        onTextLayout = { layoutHolder.layout = it },
        modifier = modifier
            .fillMaxWidth()
            .drawWithContent {
                drawContent()
                val amount = fill?.invoke() ?: return@drawWithContent
                val layout = layoutHolder.layout ?: return@drawWithContent
                drawKaraokeFill(layout, amount, fillByChars, fillColor)
            }
    )
}

/** Paints the filled part of each visual line, following the text direction of that line. */
private fun DrawScope.drawKaraokeFill(
    layout: TextLayoutResult,
    amount: Float,
    byChars: Boolean,
    color: Color
) {
    if (amount <= 0f) return
    val lineCount = layout.lineCount

    // Width-based fill flows across wrapped lines as if they were one
    var remainingPx = 0f
    if (!byChars) {
        var total = 0f
        for (i in 0 until lineCount) total += layout.getLineRight(i) - layout.getLineLeft(i)
        remainingPx = amount.coerceAtMost(1f) * total
    }

    for (i in 0 until lineCount) {
        val left = layout.getLineLeft(i)
        val right = layout.getLineRight(i)
        val lineWidth = right - left
        val rtl = layout.getParagraphDirection(layout.getLineStart(i)) == ResolvedTextDirection.Rtl

        val filled = if (byChars) {
            val start = layout.getLineStart(i)
            val end = layout.getLineEnd(i, visibleEnd = true)
            when {
                amount >= end -> lineWidth
                amount <= start -> 0f
                else -> {
                    val char = amount.toInt().coerceIn(start, end - 1)
                    val box = layout.getBoundingBox(char)
                    val partial = (amount - char) * box.width
                    val edge = if (rtl) box.right - partial else box.left + partial
                    (if (rtl) right - edge else edge - left).coerceIn(0f, lineWidth)
                }
            }
        } else {
            val take = remainingPx.coerceAtMost(lineWidth)
            remainingPx -= take
            take
        }
        if (filled <= 0f) break

        // A fully filled line is not clipped horizontally, so glyph overhangs stay intact
        val full = filled >= lineWidth
        clipRect(
            left = if (full) 0f else if (rtl) right - filled else left,
            top = layout.getLineTop(i),
            right = if (full) size.width else if (rtl) right else left + filled,
            bottom = layout.getLineBottom(i)
        ) {
            drawText(layout, color = color, shadow = Shadow.None)
        }
    }
}

@Composable
private fun DragSeekIndicator(timeMillis: Long, color: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
    ) {
        Text(
            text = timeMillis.asReadableDuration(),
            color = color,
            style = MaterialTheme.typography.labelMedium
        )
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier
                .weight(1f)
                .height(1.dp)
                .background(color.copy(alpha = .35f))
        )
    }
}

private fun fractionBetween(time: Long, start: Long, end: Long): Float = when {
    end <= start -> if (time >= start) 1f else 0f
    else -> ((time - start).toFloat() / (end - start)).coerceIn(0f, 1f)
}

private class LyricsTimeline(lyrics: SyncedLyrics) {
    private val lines = lyrics.lines
    private val starts = LongArray(lines.size) { lines[it].start }

    /** Index of the last line starting at or before [time], or -1 before the first line. */
    fun indexAt(time: Long): Int {
        var low = 0
        var high = starts.lastIndex
        var result = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (starts[mid] <= time) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return result
    }

    /** When the karaoke fill of a line completes: its own end, else when the next line starts. */
    fun fillEnd(index: Int): Long {
        val line = lines[index]
        if (line.end > line.start) return line.end
        return starts.getOrNull(index + 1) ?: line.start
    }

    /** Content y that sits at the anchor at [time]. */
    fun scrollAt(time: Long, geometry: SheetGeometry, mode: LyricsScrollMode): Float {
        val anchors = geometry.anchors
        if (anchors.isEmpty()) return 0f
        val index = indexAt(time)
        if (index < 0) return anchors[0]
        if (index >= anchors.lastIndex) return anchors[anchors.lastIndex]

        val span = starts[index + 1] - starts[index]
        if (span <= 0) return anchors[index]
        val elapsed = time - starts[index]
        val fraction = when (mode) {
            LyricsScrollMode.Smooth -> elapsed.toFloat() / span
            LyricsScrollMode.Line -> {
                val slide = max(1L, min(LINE_SLIDE_MS, span / 2))
                FastOutSlowInEasing.transform(
                    ((elapsed - (span - slide)).toFloat() / slide).coerceIn(0f, 1f)
                )
            }
        }.coerceIn(0f, 1f)
        return lerp(anchors[index], anchors[index + 1], fraction)
    }
}

/** Measured line heights and the content y of each line's anchor point. */
private class SheetGeometry(val heights: IntArray, val anchors: FloatArray) {
    val minScroll get() = anchors.firstOrNull() ?: 0f
    val maxScroll get() = anchors.lastOrNull() ?: 0f

    fun nearestLine(scroll: Float): Int {
        var best = 0
        var bestDistance = Float.MAX_VALUE
        for (i in anchors.indices) {
            val distance = abs(anchors[i] - scroll)
            if (distance < bestDistance) {
                best = i
                bestDistance = distance
            }
        }
        return best
    }
}

/** Written during measurement; read by gestures and placement, so deliberately not state. */
private class GeometryHolder {
    var geometry: SheetGeometry? = null
}

private class TextLayoutHolder {
    var layout: TextLayoutResult? = null
}

@Stable
private class DragState {
    /** Content y held at the anchor by the user, or null under playback control. */
    var held by mutableStateOf<Float?>(null)

    /** 0 = at [held], 1 = back at the playback position; animated after release. */
    var blend by mutableFloatStateOf(0f)
}

/** Character position reached by word-synced karaoke at a given time. */
private class WordTiming(
    private val starts: LongArray,
    private val ends: LongArray,
    private val charStarts: IntArray,
    private val charEnds: IntArray
) {
    fun charsAt(time: Long): Float {
        if (starts.isEmpty() || time < starts[0]) return 0f
        var k = 0
        while (k + 1 < starts.size && starts[k + 1] <= time) k++
        if (time >= ends[k] || ends[k] <= starts[k]) return charEnds[k].toFloat()
        val fraction = (time - starts[k]).toFloat() / (ends[k] - starts[k])
        return charStarts[k] + fraction * (charEnds[k] - charStarts[k])
    }

    companion object {
        /**
         * Locates each word in [text] by searching forward, rather than trusting the parsers'
         * indices: those count main and background words together and ignore the final trim.
         */
        fun of(words: List<SyncedLyrics.Word>, text: String): WordTiming {
            val size = words.size
            val charStarts = IntArray(size)
            val charEnds = IntArray(size)
            var cursor = 0
            words.forEachIndexed { i, word ->
                val token = word.content.trim()
                val found = if (token.isEmpty()) -1 else text.indexOf(token, cursor)
                val start = if (found >= 0) found else cursor
                charStarts[i] = start
                charEnds[i] = (start + token.length).coerceAtMost(text.length)
                cursor = charEnds[i]
            }
            return WordTiming(
                starts = LongArray(size) { words[it].start },
                ends = LongArray(size) { words[it].end },
                charStarts = charStarts,
                charEnds = charEnds
            )
        }
    }
}

private object NoFlingBehavior : FlingBehavior {
    override suspend fun ScrollScope.performFling(initialVelocity: Float): Float = 0f
}
