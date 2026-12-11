package com.battleroyale.wordgrid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.battleroyale.wordgrid.engine.GameState
import com.battleroyale.wordgrid.engine.GameStyle
import com.battleroyale.wordgrid.engine.ScoringEngine

@Composable
fun GameOverScreen(
    state: GameState,
    ui: UiState,
    onPlayAgain: () -> Unit,
    onMenu: () -> Unit
) {
    val ranked = ScoringEngine.ranking(state.players)
    val multi = ranked.size > 1
    val topScore = ranked.firstOrNull()?.score ?: 0
    val leaders = ranked.filter { it.score == topScore }
    val headline = when {
        !multi -> "Final score: $topScore"
        leaders.size > 1 -> "Draw: " + leaders.joinToString(" & ") { it.name }
        else -> "Winner: ${leaders.first().name}"
    }
    val roundWords = state.allWords          // the whole round (all four boards in Royal Twist)
    val hidden = roundWords.filter { it.planted }
    val hiddenFound = hidden.count { it.foundBy != null }
    val extras = roundWords.count { !it.planted && it.foundBy != null }

    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Game Over", fontSize = 32.sp, fontWeight = FontWeight.Bold)
        Text(
            headline, fontSize = 24.sp, fontWeight = FontWeight.Bold,
            color = if (multi && leaders.size == 1) Color(leaders.first().colorHex) else MaterialTheme.colorScheme.primary
        )
        Text(
            "$hiddenFound / ${hidden.size} hidden words found" + if (extras > 0) "  +  $extras other words" else "",
            style = MaterialTheme.typography.bodyMedium
        )
        if (state.style == GameStyle.QUAD) {
            Text(
                "${state.boardsCleared} / ${state.boardCount} boards cleared",
                style = MaterialTheme.typography.bodyMedium
            )
        }
        val missed = hidden.filter { it.foundBy == null }.map { it.text }
        if (missed.isNotEmpty()) {
            Text(
                "Missed: " + missed.take(24).joinToString(", ") + if (missed.size > 24) " …" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            ranked.forEachIndexed { i, p ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("${i + 1}", fontSize = 20.sp, modifier = Modifier.width(24.dp))
                    Box(Modifier.size(14.dp).clip(CircleShape).background(Color(p.colorHex)))
                    Text(
                        p.name + if (p.id == ui.localPlayerId) " (you)" else "",
                        fontSize = 18.sp, modifier = Modifier.weight(1f), maxLines = 1
                    )
                    Text("${p.wordsFound} words", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${p.score}", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        ui.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        Button(onClick = onPlayAgain, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Text("Play Again", fontSize = 18.sp)
        }
        OutlinedButton(onClick = onMenu, modifier = Modifier.fillMaxWidth()) { Text("Main Menu") }
    }
}
