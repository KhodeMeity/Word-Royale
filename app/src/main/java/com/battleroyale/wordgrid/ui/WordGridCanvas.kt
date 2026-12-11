@file:OptIn(ExperimentalComposeUiApi::class)

package com.battleroyale.wordgrid.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import com.battleroyale.wordgrid.engine.GameState
import com.battleroyale.wordgrid.engine.SelectionTracker
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** World units per cell. Screen position = world * scale + offset. */
private const val CELL = 64f

@Stable
class CameraState {
    var scale by mutableFloatStateOf(1f)
    var offset by mutableStateOf(Offset.Zero)
    var viewSize by mutableStateOf(IntSize.Zero)

    private var minScale = 0.05f
    private var maxScale = 4f
    private var worldW = 0f
    private var worldH = 0f
    private var boardRows = 0
    private var boardCols = 0
    private var needsFit = true

    /** A new board arrived: fit it as soon as the view has a size (now, if it already has one). */
    fun newBoard(rows: Int, cols: Int) {
        boardRows = rows
        boardCols = cols
        needsFit = true
        fit(rows, cols)
    }

    /** The view was measured or resized: keep the player's zoom and pan, just keep the board reachable. */
    fun resize(size: IntSize) {
        viewSize = size
        if (needsFit) fit(boardRows, boardCols) else transform(Offset.Zero, Offset.Zero, 1f)
    }

    /** "Reset View": fit the whole grid on screen, centred. */
    fun fit(rows: Int, cols: Int) {
        if (viewSize.width == 0 || viewSize.height == 0 || rows == 0 || cols == 0) return
        needsFit = false
        worldW = cols * CELL
        worldH = rows * CELL
        val inset = min(viewSize.width, viewSize.height) * 0.04f // breathing room around the board
        val s = min((viewSize.width - 2 * inset) / worldW, (viewSize.height - 2 * inset) / worldH)
        scale = s
        minScale = s * 0.8f
        maxScale = max(4f, s * 3f)
        offset = Offset((viewSize.width - worldW * s) / 2f, (viewSize.height - worldH * s) / 2f)
    }

    /** Zoom about [centroid] and pan, keeping part of the grid on screen. */
    fun transform(centroid: Offset, pan: Offset, zoom: Float) {
        val newScale = (scale * zoom).coerceIn(minScale, maxScale)
        val ratio = newScale / scale
        var o = centroid - (centroid - offset) * ratio + pan
        val w = worldW * newScale
        val h = worldH * newScale
        val margin = min(viewSize.width, viewSize.height) * 0.25f
        o = Offset(
            o.x.coerceIn(margin - w, viewSize.width - margin),
            o.y.coerceIn(margin - h, viewSize.height - margin)
        )
        scale = newScale
        offset = o
    }
}

private val BG = Color(0xFF0B0E1D)
private val TILE = Color(0xFF161C34)
private val TILE_EDGE = Color(0xFF252E58)
private val WARN = Color(0xFFFF9A86)
private val HINT = Color(0xFFE6BD5C)
private const val LETTER_ARGB = 0xFFE9ECFF.toInt()
private const val LETTER_ON_HIGHLIGHT = 0xFF1A1405.toInt()

@Composable
fun WordGridCanvas(
    state: GameState,
    selectedCells: List<Int>,
    camera: CameraState,
    highlight: Color,
    onSelectionChange: (List<Int>) -> Unit,
    onDragEnd: (List<Int>) -> Unit,
    modifier: Modifier = Modifier,
    flashCells: Set<Int> = emptySet(),
    hintCells: Set<Int> = emptySet()
) {
    val currentState by rememberUpdatedState(state)
    val onChange by rememberUpdatedState(onSelectionChange)
    val onEnd by rememberUpdatedState(onDragEnd)
    val selectedSet = remember(selectedCells) { selectedCells.toHashSet() }

    // ARGB of the player who claimed each cell (0 = unclaimed). Locked words keep their claimer's colour;
    // a later word overlapping the cell does not repaint it.
    val claimed = remember(state.words, state.players, state.seed) {
        val out = IntArray(state.cells.size)
        for (w in state.words) {
            val owner = w.foundBy ?: continue
            val argb = state.players.firstOrNull { it.id == owner }?.colorHex?.toInt() ?: continue
            for (c in (w.foundCells ?: w.cells)) if (c in out.indices && out[c] == 0) out[c] = argb   // first claimer keeps the cell
        }
        out
    }

    // Fit only when a different board arrives (or on "Reset View"); a size change must not undo the player's zoom/pan.
    LaunchedEffect(state.seed, state.rows, state.cols) {
        camera.newBoard(state.rows, state.cols)
    }

    val paint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = LETTER_ARGB
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
    }
    val glyph = remember { CharArray(1) }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { camera.resize(it) }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val st0 = currentState
                    val tracker = SelectionTracker(st0.rows, st0.cols)
                    var selecting = true

                    // Screen px -> grid units (1.0 = one cell).
                    fun gx(x: Float) = (x - camera.offset.x) / (CELL * camera.scale)
                    fun gy(y: Float) = (y - camera.offset.y) / (CELL * camera.scale)

                    tracker.down(gx(down.position.x), gy(down.position.y))
                    onChange(tracker.selected)

                    do {
                        val event = awaitPointerEvent()
                        val pressedCount = event.changes.count { it.pressed }
                        if (selecting && pressedCount >= 2 && tracker.selected.size < 2) {
                            // A second finger before a word was started: switch to pan + zoom.
                            selecting = false
                            tracker.clear()
                            onChange(emptyList())
                        }
                        if (!selecting) {
                            if (pressedCount >= 2) {
                                val centroid = event.calculateCentroid()
                                if (centroid.isSpecified) {
                                    camera.transform(centroid, event.calculatePan(), event.calculateZoom())
                                }
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } else {
                            // Keep following the finger that started the word; a resting thumb is ignored.
                            val ch = event.changes.firstOrNull { it.id == down.id && it.pressed }
                            if (ch != null) {
                                val before = tracker.selected
                                // Every sample since the last event, so fast strokes lose no cells.
                                for (h in ch.historical) tracker.move(gx(h.position.x), gy(h.position.y))
                                tracker.move(gx(ch.position.x), gy(ch.position.y))
                                if (tracker.selected != before) onChange(tracker.selected)
                                ch.consume()
                            }
                        }
                        // The finger that started the word lifted: submit now, even if another finger is still down.
                        if (selecting && event.changes.none { it.id == down.id && it.pressed }) break
                    } while (event.changes.any { it.pressed })

                    if (selecting) {
                        val finished = tracker.selected
                        onChange(emptyList())
                        onEnd(finished)
                    }
                }
            }
    ) {
        drawRect(BG)
        val cols = state.cols
        val rows = state.rows
        if (cols == 0 || rows == 0) return@Canvas

        val s = camera.scale
        val off = camera.offset
        val cellS = CELL * s

        // Viewport culling: only cells intersecting the screen are visited.
        val x0 = max(0, floor(-off.x / cellS).toInt())
        val x1 = min(cols - 1, ceil((size.width - off.x) / cellS).toInt())
        val y0 = max(0, floor(-off.y / cellS).toInt())
        val y1 = min(rows - 1, ceil((size.height - off.y) / cellS).toInt())
        if (x1 < x0 || y1 < y0) return@Canvas

        val pad = cellS * 0.05f
        val tileSize = Size(cellS - 2 * pad, cellS - 2 * pad)
        val corner = if (cellS >= 14f) CornerRadius(cellS * 0.18f) else CornerRadius.Zero
        val drawText = cellS >= 12f
        val nc = drawContext.canvas.nativeCanvas
        paint.textSize = cellS * 0.56f
        val baselineShift = -(paint.ascent() + paint.descent()) / 2f
        val hl = highlight

        for (gy in y0..y1) {
            for (gx in x0..x1) {
                val idx = gy * cols + gx
                val cell = state.cells[idx]
                val left = off.x + gx * cellS
                val top = off.y + gy * cellS
                val selected = idx in selectedSet
                val owner = claimed[idx]
                val flash = idx in flashCells
                val tl = Offset(left + pad, top + pad)
                val fill = when {
                    flash -> WARN.copy(alpha = 0.55f)
                    idx in hintCells && !selected -> HINT.copy(alpha = 0.40f)
                    selected -> hl.copy(alpha = 0.9f)
                    owner != 0 -> Color(owner).copy(alpha = 0.22f)
                    else -> TILE
                }
                drawRoundRect(fill, tl, tileSize, corner)
                if (!selected && cellS >= 14f) {
                    val edge = if (idx in hintCells) HINT else if (owner != 0) Color(owner) else TILE_EDGE
                    drawRoundRect(edge, tl, tileSize, corner, style = Stroke(width = max(1f, cellS * (if (owner != 0) 0.035f else 0.02f))))
                }
                if (drawText) {
                    glyph[0] = cell.char
                    paint.color = when {
                        selected -> LETTER_ON_HIGHLIGHT
                        owner != 0 -> owner
                        else -> LETTER_ARGB
                    }
                    nc.drawText(glyph, 0, 1, left + cellS / 2f, top + cellS / 2f + baselineShift, paint)
                }
            }
        }

        // Selection path.
        if (selectedCells.size >= 2) {
            val path = Path()
            selectedCells.forEachIndexed { i, idx ->
                val cx = off.x + (idx % cols) * cellS + cellS / 2f
                val cy = off.y + (idx / cols) * cellS + cellS / 2f
                if (i == 0) path.moveTo(cx, cy) else path.lineTo(cx, cy)
            }
            drawPath(
                path,
                hl.copy(alpha = 0.45f),
                style = Stroke(width = cellS * 0.42f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }
    }
}
