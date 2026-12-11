@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.battleroyale.wordgrid.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.battleroyale.wordgrid.R
import com.battleroyale.wordgrid.engine.GameConfig
import com.battleroyale.wordgrid.engine.GameMode
import com.battleroyale.wordgrid.engine.GameStyle
import com.battleroyale.wordgrid.engine.Player
import com.battleroyale.wordgrid.engine.PlayerPalette
import com.battleroyale.wordgrid.engine.quad.QuadBoardGenerator
import com.battleroyale.wordgrid.network.HotspotHostServer

private const val MIN_SIDE = 6
private const val MAX_SIDE = 100
private val PRESETS = listOf(6, 7, 8, 9, 10, 12, 14, 15, 25, 50, 100)
private val DURATIONS = listOf(60, 120, 180, 300)

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(selected = selected, onClick = onClick, label = { Text(label) })
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        content()
    }
}

@Composable
fun SetupScreen(
    ui: UiState,
    onStartLocal: (name: String, config: GameConfig, playerCount: Int) -> Unit,
    onOpenLobby: (name: String, config: GameConfig) -> Unit,
    onJoin: (name: String, address: String) -> Unit,
    onStartDiscovery: () -> Unit,
    onStopDiscovery: () -> Unit
) {
    val prefs = LocalContext.current.getSharedPreferences("word_royale", android.content.Context.MODE_PRIVATE)
    var name by rememberSaveable { mutableStateOf(prefs.getString("name", "") ?: "") }
    // The name is asked once, saved, and reused for every game. "Change" re-opens the prompt.
    var pendingStart by remember { mutableStateOf<((String) -> Unit)?>(null) }
    var editingName by remember { mutableStateOf(false) }
    fun begin(action: (String) -> Unit) {
        if (name.isBlank()) {
            pendingStart = action
            editingName = true
        } else {
            action(name.trim())
        }
    }
    var styleIdx by rememberSaveable { mutableStateOf(0) } // index into GameStyle.entries (Word Royale / Royal Twist)
    val style = GameStyle.entries[styleIdx]
    val quad = style == GameStyle.QUAD
    var modeIdx by rememberSaveable { mutableStateOf(0) } // index into PlayMode.entries
    val playMode = PlayMode.entries[modeIdx]
    var simPlayers by rememberSaveable { mutableStateOf(2) }
    var sizeSel by rememberSaveable { mutableStateOf(12) } // preset side, or 0 = custom
    var customRows by rememberSaveable { mutableStateOf("12") }
    var customCols by rememberSaveable { mutableStateOf("12") }
    var timed by rememberSaveable { mutableStateOf(true) }
    var duration by rememberSaveable { mutableStateOf(120) }
    var address by rememberSaveable { mutableStateOf("") }

    // NSD discovery only runs while the Join tab is showing.
    DisposableEffect(playMode) {
        if (playMode == PlayMode.JOIN) onStartDiscovery()
        onDispose { if (playMode == PlayMode.JOIN) onStopDiscovery() }
    }

    // Royal Twist always plays four fixed 5x5 boards, so the grid size picker does not apply to it.
    val rows = if (quad) QuadBoardGenerator.SIDE else if (sizeSel != 0) sizeSel else customRows.toIntOrNull() ?: 0
    val cols = if (quad) QuadBoardGenerator.SIDE else if (sizeSel != 0) sizeSel else customCols.toIntOrNull() ?: 0
    val sizeValid = quad || (rows in MIN_SIDE..MAX_SIDE && cols in MIN_SIDE..MAX_SIDE)
    val config = GameConfig(rows, cols, if (timed) GameMode.TIMED else GameMode.ENDLESS, if (timed) duration else 0, style)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Image(
                painter = painterResource(R.drawable.logo),
                contentDescription = null,
                modifier = Modifier.size(84.dp).clip(RoundedCornerShape(22.dp))
            )
            Column {
                Text("WORD", fontSize = 38.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                Text(
                    "ROYALE", fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    letterSpacing = 6.sp, color = MaterialTheme.colorScheme.primary
                )
            }
        }
        Text(
            if (quad && playMode != PlayMode.JOIN) {
                "Four 5x5 boards, one after another. Every letter belongs to one of the board's five words, " +
                    "each winding through the grid. Trace each word forward along its own path (left, right, up, down)."
            } else {
                "Trace words through neighbouring letters (left, right, up, down), always forward. " +
                    "Any dictionary word of 4+ letters scores, and some hidden words wind through the board."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // A joining player plays whatever the host picked, so the choice only shows for solo / bots / host.
        if (playMode != PlayMode.JOIN) {
            Section("Game") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("Word Royale", !quad) { styleIdx = GameStyle.ROYALE.ordinal }
                    Chip("Royal Twist (Quad 5x5)", quad) { styleIdx = GameStyle.QUAD.ordinal }
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                if (name.isBlank()) "No name yet" else "Playing as  $name",
                fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1
            )
            TextButton(onClick = { pendingStart = null; editingName = true }) {
                Text(if (name.isBlank()) "Set name" else "Change")
            }
        }

        Section("Players") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("Solo", playMode == PlayMode.SOLO) { modeIdx = PlayMode.SOLO.ordinal }
                Chip("Simulated (bots)", playMode == PlayMode.SIMULATED) { modeIdx = PlayMode.SIMULATED.ordinal }
                Chip("Host", playMode == PlayMode.HOST) { modeIdx = PlayMode.HOST.ordinal }
                Chip("Join", playMode == PlayMode.JOIN) { modeIdx = PlayMode.JOIN.ordinal }
            }
            if (playMode == PlayMode.SIMULATED) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Total players:")
                    (2..PlayerPalette.MAX_PLAYERS).forEach { n -> Chip("$n", simPlayers == n) { simPlayers = n } }
                }
            }
            if (playMode == PlayMode.HOST) {
                Text("Turn on your Hotspot (or join the same Wi-Fi), then open the lobby. Up to ${PlayerPalette.MAX_PLAYERS - 1} friends can join.", style = MaterialTheme.typography.bodySmall)
            }
        }

        if (playMode != PlayMode.JOIN) {
            if (!quad) Section("Grid size") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PRESETS.forEach { p -> Chip("${p}x$p", sizeSel == p) { sizeSel = p } }
                    Chip("Custom", sizeSel == 0) { sizeSel = 0 }
                }
                if (sizeSel == 0) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = customRows,
                            onValueChange = { customRows = it.filter(Char::isDigit).take(3) },
                            label = { Text("Rows ($MIN_SIDE+)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = customCols,
                            onValueChange = { customCols = it.filter(Char::isDigit).take(3) },
                            label = { Text("Columns ($MIN_SIDE+)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                if (!sizeValid) {
                    Text("Rows and columns must each be between $MIN_SIDE and $MAX_SIDE.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }

            Section("Mode") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("Timed", timed) { timed = true }
                    Chip("Endless", !timed) { timed = false }
                }
                if (timed) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DURATIONS.forEach { d -> Chip("${d}s", duration == d) { duration = d } }
                    }
                }
            }
        }

        if (playMode == PlayMode.JOIN) {
            Section("Hosts on this network") {
                if (ui.discovered.isEmpty()) {
                    Text("Searching…", style = MaterialTheme.typography.bodySmall)
                }
                ui.discovered.forEach { h ->
                    OutlinedButton(onClick = { begin { n -> onJoin(n, "${h.host}:${h.port}") } }, modifier = Modifier.fillMaxWidth()) {
                        Text("${h.name}  (${h.host})")
                    }
                }
            }
            Section("Or enter the host IP") {
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it.filter { c -> c.isDigit() || c == '.' || c == ':' }.take(21) },
                    label = { Text("e.g. 192.168.43.1") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
                Button(onClick = { begin { n -> onJoin(n, address) } }, enabled = address.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                    Text("Connect")
                }
            }
        } else {
            val label = when (playMode) {
                PlayMode.HOST -> "Open lobby"
                else -> "Start game"
            }
            Button(
                onClick = {
                    begin { n ->
                        when (playMode) {
                            PlayMode.SOLO -> onStartLocal(n, config, 1)
                            PlayMode.SIMULATED -> onStartLocal(n, config, simPlayers)
                            else -> onOpenLobby(n, config)
                        }
                    }
                },
                enabled = sizeValid && !ui.loading,
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) { Text(label, fontSize = 18.sp) }
        }

        ui.message?.let {
            Text(it, color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(24.dp))
    }

    if (editingName) {
        AlertDialog(
            onDismissRequest = { editingName = false; pendingStart = null; name = prefs.getString("name", "") ?: "" },
            title = { Text("Your name") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(14) },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank(),
                    onClick = {
                        val n = name.trim()
                        name = n
                        prefs.edit().putString("name", n).apply()
                        editingName = false
                        val action = pendingStart
                        pendingStart = null
                        action?.invoke(n)
                    }
                ) { Text(if (pendingStart != null) "Play" else "Save") }
            },
            dismissButton = {
                TextButton(onClick = { editingName = false; pendingStart = null; name = prefs.getString("name", "") ?: "" }) { Text("Cancel") }
            }
        )
    }
}

@Composable
fun LobbyScreen(
    ui: UiState,
    isHost: Boolean,
    onStart: () -> Unit,
    onLeave: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(if (isHost) "Lobby (Host)" else "Lobby", fontSize = 26.sp, fontWeight = FontWeight.Bold)

        if (isHost) {
            val ip = ui.hostIp
            Text(
                if (ip != null) "Tell your friends to join:" else "No Wi-Fi / Hotspot address found. Turn on Hotspot or join a Wi-Fi network.",
                style = MaterialTheme.typography.bodyMedium
            )
            if (ip != null) {
                Text("$ip : ${HotspotHostServer.PORT}", fontSize = 34.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            }
        } else {
            Text("Connected to ${ui.hostIp}. Waiting for the host to start…", style = MaterialTheme.typography.bodyMedium)
        }

        Section("Players (${ui.lobbyPlayers.size}/${PlayerPalette.MAX_PLAYERS})") {
            ui.lobbyPlayers.forEach { PlayerRow(it, it.id == ui.localPlayerId) }
        }

        ui.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        if (isHost) {
            Button(
                onClick = onStart,
                enabled = ui.lobbyPlayers.size >= 2 && !ui.loading,
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) { Text("Start game", fontSize = 18.sp) }
        }
        OutlinedButton(onClick = onLeave, modifier = Modifier.fillMaxWidth()) { Text("Leave") }
    }
}

@Composable
private fun PlayerRow(p: Player, isMe: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(14.dp).clip(CircleShape).background(Color(p.colorHex)))
        Text(p.name + if (isMe) " (you)" else "", fontSize = 18.sp)
    }
}
