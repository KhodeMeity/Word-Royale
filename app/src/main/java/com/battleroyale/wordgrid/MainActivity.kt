package com.battleroyale.wordgrid

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.viewmodel.compose.viewModel
import com.battleroyale.wordgrid.ui.GameOverScreen
import com.battleroyale.wordgrid.ui.GameScreen
import com.battleroyale.wordgrid.ui.GameViewModel
import com.battleroyale.wordgrid.ui.LobbyScreen
import com.battleroyale.wordgrid.ui.PlayMode
import com.battleroyale.wordgrid.ui.Screen
import com.battleroyale.wordgrid.ui.SetupScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFFE6BD5C),
                    onPrimary = Color(0xFF1A1405),
                    secondary = Color(0xFF9B4FBF),
                    secondaryContainer = Color(0xFF212A52),
                    onSecondaryContainer = Color(0xFFE9ECFF),
                    background = Color(0xFF0B0E1D),
                    surface = Color(0xFF0B0E1D),
                    onBackground = Color(0xFFE9ECFF),
                    onSurface = Color(0xFFE9ECFF),
                    surfaceVariant = Color(0xFF161C34),
                    onSurfaceVariant = Color(0xFF8C95C0),
                    outline = Color(0xFF252E58),
                    error = Color(0xFFFF9A86)
                )
            ) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    App()
                }
            }
        }
    }
}

@Composable
private fun App(vm: GameViewModel = viewModel()) {
    val ui by vm.ui.collectAsState()
    val game by vm.gameState.collectAsState()

    BackHandler(enabled = ui.screen != Screen.SETUP) { vm.quitToMenu() }

    Box(Modifier.fillMaxSize()) {
        when (ui.screen) {
            Screen.SETUP -> Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                SetupScreen(
                    ui = ui,
                    onStartLocal = vm::startLocal,
                    onOpenLobby = vm::openLobby,
                    onJoin = vm::joinHost,
                    onStartDiscovery = vm::startDiscovery,
                    onStopDiscovery = vm::stopDiscovery
                )
            }
            Screen.LOBBY -> Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                LobbyScreen(
                    ui = ui,
                    isHost = ui.playMode == PlayMode.HOST,
                    onStart = vm::startHostedGame,
                    onLeave = vm::quitToMenu
                )
            }
            Screen.GAME -> Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                GameScreen(
                    state = game,
                    ui = ui,
                    onSubmitSelection = vm::submitSelection,
                    onFinish = vm::finishGame
                )
            }
            Screen.OVER -> Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                GameOverScreen(state = game, ui = ui, onPlayAgain = vm::playAgain, onMenu = vm::quitToMenu)
            }
        }
        if (ui.loading) {
            Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
    }
}
