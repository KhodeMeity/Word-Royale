package com.battleroyale.wordgrid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.battleroyale.wordgrid.engine.GameMode
import com.battleroyale.wordgrid.engine.GameState
import com.battleroyale.wordgrid.engine.GameStyle
import com.battleroyale.wordgrid.engine.MatchResult
import com.battleroyale.wordgrid.engine.Player
import com.battleroyale.wordgrid.engine.ScoringEngine
import kotlinx.coroutines.delay

private val OVERLAY = Color(0xCC0B0E1D)

@Composable
fun GameScreen(
    state: GameState,
    ui: UiState,
    onSubmitSelection: (List<Int>) -> MatchResult,
    onFinish: () -> Unit
) {
    val camera = remember { CameraState() }
    var selected by remember { mutableStateOf<List<Int>>(emptyList()) }

    // Cells of a rejected attempt flash red briefly (backwards or not a word).
    var flash by remember { mutableStateOf<Set<Int>>(emptySet()) }
    LaunchedEffect(flash) {
        if (flash.isNotEmpty()) {
            delay(450)
            flash = emptySet()
        }
    }
    // Hint: shows the whole path of one unfound word for a few seconds (3 per game).
    var hintCells by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var hintsLeft by remember { mutableStateOf(3) }
    LaunchedEffect(hintCells) {
        if (hintCells.isNotEmpty()) {
            delay(3000)
            hintCells = emptySet()
        }
    }
    val lengths = remember(state.words) { state.words.filter { it.foundBy == null }.map { it.length }.sortedDescending() }

    // Royal Twist: a new board replaced the old one. Drop leftovers of the old board and show "Board n of 4" briefly.
    var boardBanner by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(state.boardIndex) {
        hintCells = emptySet()
        flash = emptySet()
        if (state.style == GameStyle.QUAD && state.boardIndex > 0) {
            boardBanner = state.boardIndex
            delay(1400)
            boardBanner = null
        }
    }

    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    val me = state.players.firstOrNull { it.id == ui.localPlayerId }
    val myColor = Color(me?.colorHex ?: 0xFFE6BD5CL)

    var visibleFeedback by remember { mutableStateOf<Feedback?>(null) }
    LaunchedEffect(ui.feedback?.id) {
        visibleFeedback = ui.feedback
        ui.feedback?.cells?.takeIf { it.isNotEmpty() }?.let { flash = it.toSet() }   // e.g. a claim the host rejected
        if (ui.feedback != null) {
            delay(1800)
            visibleFeedback = null
        }
    }

    Column(Modifier.fillMaxSize()) {
        // Top bar: mode / timer + words left on the left, live scores on the right.
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (state.mode == GameMode.TIMED) {
                    Text(formatTime(state.remainingSec), fontSize = 28.sp, fontWeight = FontWeight.Bold,
                        color = if (state.remainingSec <= 10) Color(0xFFFF5252) else Color.White)
                } else {
                    Text("ENDLESS", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
                if (state.style == GameStyle.QUAD) {
                    Text(
                        "Board ${state.boardIndex + 1}/${state.boardCount}  ·  ${state.remainingWordCount} words left",
                        fontSize = 14.sp, color = Color(0xFFB8C0E0)
                    )
                } else {
                    Text("${state.remainingWordCount} hidden words left", fontSize = 14.sp, color = Color(0xFFB8C0E0))
                }
                if (lengths.isNotEmpty()) {
                    Text(
                        "Hidden: " + lengths.take(12).joinToString(" ") + if (lengths.size > 12) " …" else "",
                        fontSize = 12.sp, color = Color(0xFF8C95C0),
                        maxLines = 1
                    )
                }
            }
            LiveLeaderboard(players = state.players, localId = ui.localPlayerId)
        }

        // Board area (between the top bar and the buttons).
        Box(Modifier.weight(1f).fillMaxWidth()) {
            WordGridCanvas(
                state = state,
                selectedCells = selected,
                camera = camera,
                highlight = myColor,
                onSelectionChange = { selected = it },
                onDragEnd = { path ->
                    val r = onSubmitSelection(path)
                    if (r is MatchResult.Backwards || r is MatchResult.AlreadyFound || r is MatchResult.NotAWord) flash = path.toSet()
                },
                flashCells = flash,
                hintCells = hintCells
            )

            // Current selection preview
            if (selected.isNotEmpty()) {
                val letters = selected.joinToString("") { (state.cells.getOrNull(it)?.char ?: ' ').toString() }
                Text(
                    letters, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color.White,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)
                        .clip(RoundedCornerShape(12.dp)).background(OVERLAY).padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }

            // Royal Twist: the next board has just appeared
            boardBanner?.let { i ->
                Text(
                    "Board ${i + 1} of ${state.boardCount}", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp)
                        .clip(RoundedCornerShape(14.dp)).background(OVERLAY).padding(horizontal = 18.dp, vertical = 8.dp)
                )
            }

            // Claim / event toast
            visibleFeedback?.let { f ->
                Text(
                    f.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color(f.colorHex),
                    modifier = Modifier.align(Alignment.Center)
                        .clip(RoundedCornerShape(14.dp)).background(OVERLAY).padding(horizontal = 18.dp, vertical = 10.dp)
                )
            }
        }

        // Bottom controls
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            OutlinedButton(onClick = { camera.fit(state.rows, state.cols) }) { Text("Reset View") }
            OutlinedButton(
                enabled = hintsLeft > 0 && state.remainingWordCount > 0 && hintCells.isEmpty(),
                onClick = {
                    val w = state.words.filter { it.foundBy == null }.randomOrNull()
                    if (w != null) {
                        hintCells = w.cells.toSet()
                        hintsLeft -= 1
                    }
                }
            ) { Text("Hint ($hintsLeft)") }
            if (state.mode == GameMode.ENDLESS) {
                Button(onClick = onFinish) { Text("Finish") }
            } else {
                Spacer(Modifier.width(1.dp))
            }
        }
    }
}

@Composable
fun LiveLeaderboard(players: List<Player>, localId: String, modifier: Modifier = Modifier) {
    val ranked = ScoringEngine.ranking(players)
    Column(
        modifier = modifier.clip(RoundedCornerShape(12.dp)).background(OVERLAY).padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        ranked.forEachIndexed { i, p ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("${i + 1}", color = Color(0xFFB8C0E0), fontSize = 12.sp, modifier = Modifier.width(12.dp))
                Box(Modifier.size(10.dp).clip(CircleShape).background(Color(p.colorHex)))
                Text(
                    p.name, color = Color.White, fontSize = 13.sp,
                    fontWeight = if (p.id == localId) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1, modifier = Modifier.width(64.dp)
                )
                Text("${p.score}", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(36.dp))
                Text("${p.wordsFound}w", color = Color(0xFFB8C0E0), fontSize = 11.sp)
            }
        }
    }
}

private fun formatTime(sec: Int): String = "%d:%02d".format(sec / 60, sec % 60)
