package com.battleroyale.wordgrid.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.battleroyale.wordgrid.engine.GameConfig
import com.battleroyale.wordgrid.engine.GameEngine
import com.battleroyale.wordgrid.engine.GameMode
import com.battleroyale.wordgrid.engine.GamePhase
import com.battleroyale.wordgrid.engine.GameState
import com.battleroyale.wordgrid.engine.GameStyle
import com.battleroyale.wordgrid.engine.GridGenerator
import com.battleroyale.wordgrid.engine.MatchResult
import com.battleroyale.wordgrid.engine.PlacedWord
import com.battleroyale.wordgrid.engine.NetworkPacket
import com.battleroyale.wordgrid.engine.Player
import com.battleroyale.wordgrid.engine.PlayerPalette
import com.battleroyale.wordgrid.engine.ScoringEngine
import com.battleroyale.wordgrid.engine.quad.QuadBoardGenerator
import com.battleroyale.wordgrid.engine.quad.QuadWordBank
import com.battleroyale.wordgrid.network.DiscoveredHost
import com.battleroyale.wordgrid.network.HotspotClient
import com.battleroyale.wordgrid.network.HotspotHostServer
import com.battleroyale.wordgrid.network.LocalBotSimulator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

enum class Screen { SETUP, LOBBY, GAME, OVER }

enum class PlayMode { SOLO, SIMULATED, HOST, JOIN }

/** [cells]: optional cells to flash with the message (a rejected claim). */
data class Feedback(val id: Long, val text: String, val colorHex: Long, val cells: List<Int> = emptyList())

data class UiState(
    val screen: Screen = Screen.SETUP,
    val playMode: PlayMode = PlayMode.SOLO,
    val localPlayerId: String = "p0",
    val hostIp: String? = null,
    val lobbyPlayers: List<Player> = emptyList(),
    val discovered: List<DiscoveredHost> = emptyList(),
    val loading: Boolean = false,
    val message: String? = null,
    val feedback: Feedback? = null
)

private const val WARN_COLOR = 0xFFFF9A86L
private const val WORDS_ERROR = "Could not load the word list"

class GameViewModel(app: Application) : AndroidViewModel(app) {

    val engine = GameEngine()
    val gameState: StateFlow<GameState> = engine.state

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    private var dictionary: GridGenerator.Dictionary? = null
    private var quadBank: QuadWordBank? = null
    private var host: HotspotHostServer? = null
    private var client: HotspotClient? = null
    private var bots: LocalBotSimulator? = null
    private var lobbyJob: Job? = null
    private var discoveryJob: Job? = null
    private var pendingConfig: GameConfig? = null

    private val clientInbox = Channel<NetworkPacket>(Channel.UNLIMITED)
    private var lastTickSent = -1
    private val feedbackCounter = AtomicLong()

    // Host side. Claims, their STATE_PATCH (with its seq) and GAME_OVER are queued under [patchLock], so
    // the order they are applied in is the order they are queued in; ONE consumer coroutine sends them.
    private class Outgoing(val to: String?, val packet: NetworkPacket)
    private val outbox = Channel<Outgoing>(Channel.UNLIMITED)
    private val patchLock = Any()
    private var patchSeq = 0               // guarded by patchLock
    private var gameOverBroadcast = false  // guarded by patchLock
    // Client side: newest STATE_PATCH seq applied (only touched by the inbox consumer).
    private var lastPatchSeq = 0

    init {
        viewModelScope.launch { engine.state.collect { onEngineState(it) } }
        viewModelScope.launch(Dispatchers.IO) {
            for (o in outbox) {
                val h = host ?: continue
                if (o.to == null) h.broadcast(o.packet) else h.sendTo(o.to, o.packet)
            }
        }
        // Client packets are handled strictly in order (START must finish before the first patch).
        viewModelScope.launch { for (p in clientInbox) handleClientPacket(p) }
    }

    // ------------------------------------------------------------------ helpers

    /** targets.json picks the hidden words, valid.json scores. Host and clients ship the same two files. */
    private suspend fun dict(): GridGenerator.Dictionary = withContext(Dispatchers.IO) {
        dictionary ?: run {
            val d = GridGenerator.buildDictionary(readWordList("targets.json"), readWordList("valid.json"))
            dictionary = d
            d
        }
    }

    private fun readWordList(asset: String): List<String> {
        val text = getApplication<Application>().assets.open(asset)
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        val arr = JSONArray(text)
        return (0 until arr.length()).map { arr.getString(it) }
    }

    /** quad_words.json (Royal Twist): the only word source of that mode. Throws if the file is missing or invalid. */
    private suspend fun quadWords(): QuadWordBank = withContext(Dispatchers.IO) {
        quadBank ?: run {
            val text = getApplication<Application>().assets.open("quad_words.json")
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
            val o = JSONObject(text)
            fun list(key: String): List<String> {
                val a = o.optJSONArray(key) ?: return emptyList()
                return (0 until a.length()).map { a.getString(it) }
            }
            val bank = QuadWordBank.of(list("words4"), list("words5"), list("words6"))
            quadBank = bank
            bank
        }
    }

    /**
     * Builds the board(s) for [config] with the engine: one big board for Word Royale, a four-board round for
     * Royal Twist. False if a word list could not be loaded (the caller shows [WORDS_ERROR]).
     */
    private suspend fun startEngine(config: GameConfig, players: List<Player>, seed: Long): Boolean {
        return try {
            if (config.style == GameStyle.QUAD) engine.startQuadGame(quadWords(), config, players, seed)
            else engine.startGame(dict(), config, players, seed)
            true
        } catch (e: IllegalArgumentException) {
            false
        } catch (e: IOException) {
            false
        } catch (e: JSONException) {
            false
        }
    }

    /** The board fingerprint carried by START: the whole round for Royal Twist, the single board otherwise. */
    private fun boardHashOf(s: GameState): Long =
        if (s.style == GameStyle.QUAD) QuadBoardGenerator.roundHash(s.boards)
        else GridGenerator.boardHash(s.rows, s.cols, s.cells, s.words)

    private fun cleanName(raw: String, fallback: String): String {
        val n = raw.trim().take(14)
        return if (n.isEmpty()) fallback else n
    }

    private fun newSeed(): Long = System.nanoTime() xor System.currentTimeMillis()

    private fun resetRound() {
        synchronized(patchLock) {
            gameOverBroadcast = false
            patchSeq = 0
        }
        lastPatchSeq = 0
        lastTickSent = -1
    }

    fun clearMessage() = _ui.update { it.copy(message = null) }

    // ------------------------------------------------------------------ engine observer

    private fun onEngineState(s: GameState) {
        val cur = _ui.value
        if (cur.screen == Screen.GAME && s.phase == GamePhase.FINISHED) {
            bots?.stop()
            // Same ordered queue as the patches: a claim that is still being queued goes out BEFORE this.
            synchronized(patchLock) { queueGameOver(s.players) }
            _ui.update { it.copy(screen = Screen.OVER) }
        }
        if (host != null && cur.screen == Screen.GAME && s.phase == GamePhase.PLAYING &&
            s.mode == GameMode.TIMED && s.remainingSec != lastTickSent
        ) {
            lastTickSent = s.remainingSec
            host?.broadcast(NetworkPacket(NetworkPacket.TICK, remainingSec = s.remainingSec))
        }
    }

    // ------------------------------------------------------------------ solo / simulated

    /** [playerCount] = 1 for solo, 2..4 for the simulated (bots) mode. */
    fun startLocal(name: String, config: GameConfig, playerCount: Int) {
        viewModelScope.launch {
            teardownNetwork()
            resetRound()
            _ui.update {
                it.copy(
                    loading = true, message = null, feedback = null, localPlayerId = "p0",
                    playMode = if (playerCount > 1) PlayMode.SIMULATED else PlayMode.SOLO
                )
            }
            val botNames = listOf("Bot Alpha", "Bot Bravo", "Bot Charlie", "Bot Delta", "Bot Echo")
            val players = (0 until playerCount.coerceIn(1, PlayerPalette.MAX_PLAYERS)).map { i ->
                Player(
                    id = "p$i",
                    name = if (i == 0) cleanName(name, "You") else botNames[i - 1],
                    colorHex = PlayerPalette.colors[i]
                )
            }
            val seed = newSeed()
            if (!startEngine(config, players, seed)) {
                _ui.update { it.copy(loading = false, message = WORDS_ERROR) }
                return@launch
            }
            if (players.size > 1) {
                bots = LocalBotSimulator(viewModelScope, engine) { w, p -> applyAuthoritativeClaim(w, p, null) }
                    .also { it.start(players.drop(1).map { b -> b.id }, seed) }
            }
            engine.startTimer(viewModelScope)
            _ui.update { it.copy(screen = Screen.GAME, loading = false) }
        }
    }

    // ------------------------------------------------------------------ host

    fun openLobby(name: String, config: GameConfig) {
        viewModelScope.launch {
            teardownNetwork()
            _ui.update {
                it.copy(loading = true, message = null, playMode = PlayMode.HOST, localPlayerId = "p0")
            }
            pendingConfig = config
            val server = HotspotHostServer(getApplication(), viewModelScope) { playerId, path ->
                applyPathClaim(playerId, path)
            }
            if (!server.start(cleanName(name, "Host"))) {
                _ui.update {
                    it.copy(loading = false, message = "Could not open port ${HotspotHostServer.PORT}")
                }
                return@launch
            }
            host = server
            lobbyJob = launch {
                server.players.collect { ps -> _ui.update { it.copy(lobbyPlayers = ps) } }
            }
            val ip = withContext(Dispatchers.IO) { HotspotHostServer.localIpv4() }
            _ui.update { it.copy(screen = Screen.LOBBY, hostIp = ip, loading = false) }
        }
    }

    fun startHostedGame() {
        val server = host ?: return
        val config = pendingConfig ?: return
        // Close the room and take the roster in one atomic step: nobody can join in between.
        val players = server.closeJoins() ?: return
        if (players.size < 2) {
            server.acceptingJoins = true
            _ui.update { it.copy(message = "Wait for at least one more player to join") }
            return
        }
        viewModelScope.launch {
            _ui.update { it.copy(loading = true, message = null, feedback = null) }
            resetRound()
            val seed = newSeed()
            // Generate first: START carries a fingerprint of the host's board for the clients to compare.
            if (!startEngine(config, players, seed)) {
                server.acceptingJoins = true
                _ui.update { it.copy(loading = false, message = WORDS_ERROR) }
                return@launch
            }
            val board = engine.state.value
            server.broadcast(
                NetworkPacket(
                    NetworkPacket.START,
                    seed = seed, rows = config.rows, cols = config.cols,
                    mode = config.mode.name, durationSec = config.durationSec,
                    remainingSec = if (config.mode == GameMode.TIMED) config.durationSec else 0,
                    players = players,
                    boardHash = boardHashOf(board),
                    style = if (config.style == GameStyle.QUAD) GameStyle.QUAD.name else null   // Word Royale packets stay unchanged
                )
            )
            engine.startTimer(viewModelScope)
            _ui.update { it.copy(screen = Screen.GAME, loading = false) }
        }
    }

    // ------------------------------------------------------------------ join

    private fun ensureClient(): HotspotClient {
        client?.let { return it }
        val c = HotspotClient(
            getApplication(), viewModelScope,
            onPacket = { clientInbox.trySend(it) },
            onDisconnected = { handleDisconnected() }
        )
        client = c
        discoveryJob?.cancel()
        discoveryJob = viewModelScope.launch {
            c.discovered.collect { list -> _ui.update { it.copy(discovered = list) } }
        }
        return c
    }

    fun startDiscovery() = ensureClient().startDiscovery()

    fun stopDiscovery() {
        client?.stopDiscovery()
    }

    /** [address] is "a.b.c.d" or "a.b.c.d:port". */
    fun joinHost(name: String, address: String) {
        val hostPart = address.trim().substringBefore(':')
        val port = address.substringAfter(':', "").trim().toIntOrNull() ?: HotspotHostServer.PORT
        if (hostPart.isEmpty()) {
            _ui.update { it.copy(message = "Enter the host IPv4 address") }
            return
        }
        viewModelScope.launch {
            _ui.update {
                it.copy(loading = true, message = null, playMode = PlayMode.JOIN, localPlayerId = "p1")
            }
            val c = ensureClient()
            if (c.connect(hostPart, port, cleanName(name, "Player"))) {
                c.stopDiscovery()
                _ui.update { it.copy(screen = Screen.LOBBY, loading = false, hostIp = hostPart) }
            } else {
                _ui.update { it.copy(loading = false, message = "Could not connect to $hostPart:$port") }
            }
        }
    }

    private suspend fun handleClientPacket(p: NetworkPacket) {
        when (p.type) {
            NetworkPacket.WELCOME -> _ui.update {
                it.copy(localPlayerId = p.playerId ?: it.localPlayerId, lobbyPlayers = p.players ?: it.lobbyPlayers)
            }
            NetworkPacket.LOBBY -> _ui.update { it.copy(lobbyPlayers = p.players ?: it.lobbyPlayers) }
            NetworkPacket.START -> {
                val rows = p.rows ?: return
                val cols = p.cols ?: return
                val seed = p.seed ?: return
                val players = p.players ?: return
                val mode = runCatching { GameMode.valueOf(p.mode ?: "ENDLESS") }.getOrDefault(GameMode.ENDLESS)
                val style = runCatching { GameStyle.valueOf(p.style ?: "ROYALE") }.getOrDefault(GameStyle.ROYALE)
                resetRound()
                _ui.update { it.copy(loading = true, feedback = null) }
                if (!startEngine(GameConfig(rows, cols, mode, p.durationSec ?: 0, style), players, seed)) {
                    teardownNetwork()
                    engine.reset()
                    _ui.value = UiState(message = WORDS_ERROR)
                    return
                }
                val board = engine.state.value
                val expected = p.boardHash   // absent when the host is an older version: nothing to compare
                if (expected != null && expected != boardHashOf(board)) {
                    teardownNetwork()
                    engine.reset()
                    _ui.value = UiState(message = "App version mismatch")
                    return
                }
                _ui.update { it.copy(screen = Screen.GAME, loading = false) }
            }
            NetworkPacket.STATE_PATCH -> {
                val seq = p.seq
                if (seq != null) {
                    if (seq <= lastPatchSeq) return   // stale or duplicate: a newer patch was already applied
                    lastPatchSeq = seq
                }
                val w = p.wordId
                val pid = p.playerId
                if (pid != null) {
                    val path = p.path
                    // allowFinished: a patch newer than anything applied still counts if this round already ended here
                    val claimed = when {
                        path != null -> engine.claimPath(pid, path, allowFinished = true)?.word
                        w != null && engine.claim(w, pid, null, allowFinished = true) -> engine.state.value.wordById(w)
                        else -> null
                    }
                    claimed?.let { announce(it, pid) }
                }
                p.players?.let { engine.applyPlayers(it) }
                p.remainingSec?.let { engine.setRemaining(it) }
            }
            NetworkPacket.TICK -> p.remainingSec?.let { engine.setRemaining(it) }
            NetworkPacket.GAME_OVER -> {
                p.players?.let { engine.applyPlayers(it) }
                engine.finish()
            }
            NetworkPacket.CLAIM_REJECTED -> {
                val winner = p.playerId?.let { id -> engine.state.value.players.firstOrNull { it.id == id } }
                postFeedback(p.message ?: "Claim rejected", winner?.colorHex ?: WARN_COLOR, p.path.orEmpty())
            }
            NetworkPacket.ERROR -> {
                val msg = p.message ?: "Connection refused"
                teardownNetwork()
                engine.reset()
                _ui.value = UiState(message = msg)
            }
        }
    }

    private fun handleDisconnected() {
        val cur = _ui.value
        when (cur.screen) {
            Screen.GAME -> {
                engine.finish()
                _ui.update { it.copy(message = "Host disconnected") }
            }
            Screen.LOBBY -> {
                teardownNetwork()
                engine.reset()
                _ui.value = UiState(message = "Host disconnected")
            }
            else -> client = null // connection lost on the results screen: Play Again returns to the menu
        }
    }

    // ------------------------------------------------------------------ claims

    /**
     * Called when a finger lifts. A forward spelling of a hidden word or of any unclaimed dictionary
     * word is claimed (clients ask the host, everyone else applies it directly); a backwards spelling
     * never scores.
     */
    fun submitSelection(selected: List<Int>): MatchResult {
        val result = engine.evaluate(selected)
        when (result) {
            is MatchResult.Found, is MatchResult.FoundExtra -> {
                val cur = _ui.value
                if (cur.playMode == PlayMode.JOIN) {
                    client?.send(
                        NetworkPacket(
                            NetworkPacket.CLAIM_WORD,
                            playerId = cur.localPlayerId, path = selected
                        )
                    )
                } else {
                    applyPathClaim(cur.localPlayerId, selected)
                }
            }
            is MatchResult.AlreadyFound -> postFeedback("Already found: ${result.text}", WARN_COLOR)
            is MatchResult.Backwards -> postFeedback("Backwards doesn't count", WARN_COLOR)
            is MatchResult.NotAWord -> postFeedback("Not a word", WARN_COLOR)
            MatchResult.None -> Unit
        }
        return result
    }

    /**
     * Runs on the authority (solo, simulated or host): claims whatever [path] spells. Thread-safe.
     * The claim, its seq and the STATE_PATCH built from the post-claim snapshot are queued as one step
     * under [patchLock]; so patches leave in claim order and never carry a later claim's scores.
     */
    private fun applyPathClaim(playerId: String, path: List<Int>) {
        var claimed: GameEngine.Claimed? = null
        var rejection: NetworkPacket? = null
        synchronized(patchLock) {
            val c = engine.claimPath(playerId, path)
            if (c != null) {
                claimed = c
                outbox.trySend(
                    Outgoing(
                        null,
                        NetworkPacket(
                            NetworkPacket.STATE_PATCH,
                            wordId = c.word.id, playerId = playerId, path = c.word.foundCells,
                            players = c.state.players, remainingSec = c.state.remainingSec, seq = ++patchSeq
                        )
                    )
                )
                if (c.state.phase == GamePhase.FINISHED) queueGameOver(c.state.players)   // after the last patch
            } else {
                rejection = rejectionFor(path)
            }
        }
        claimed?.let { announce(it.word, playerId) }
        rejection?.let { r ->
            if (playerId == _ui.value.localPlayerId) {
                postFeedback(r.message ?: "Claim rejected", WARN_COLOR, path)
            } else {
                outbox.trySend(Outgoing(playerId, r))   // tell that client; it was dropped silently before
            }
        }
    }

    /** Why [path] could not be claimed. Call with [patchLock] held so the state cannot change under us. */
    private fun rejectionFor(path: List<Int>): NetworkPacket {
        val s = engine.state.value
        var by: Player? = null
        val message = when {
            s.phase == GamePhase.FINISHED -> "Round is over"
            s.phase != GamePhase.PLAYING -> "Host not ready yet"
            else -> {
                val r = engine.evaluate(path)
                val taken = (r as? MatchResult.AlreadyFound)?.text
                    ?.let { t -> s.words.firstOrNull { it.foundBy != null && it.text == t } }
                by = taken?.let { w -> s.players.firstOrNull { it.id == w.foundBy } }
                if (by != null) "Too late: ${by.name} found it" else "Claim rejected"
            }
        }
        return NetworkPacket(NetworkPacket.CLAIM_REJECTED, playerId = by?.id, path = path, message = message)
    }

    /** Queues GAME_OVER once per round. Call with [patchLock] held. */
    private fun queueGameOver(players: List<Player>) {
        if (host == null || gameOverBroadcast) return
        gameOverBroadcast = true
        outbox.trySend(Outgoing(null, NetworkPacket(NetworkPacket.GAME_OVER, players = players)))
    }

    /** Bots claim a hidden word by id. They only run without a host (simulated mode), so nothing is sent. */
    private fun applyAuthoritativeClaim(wordId: String, playerId: String, path: List<Int>?) {
        // claimWord hands back the claimed word itself: a claim that clears a Royal Twist board has already swapped in the next one.
        val claimed = engine.claimWord(wordId, playerId, path) ?: return
        announce(claimed.word, playerId)
    }

    private fun postFeedback(text: String, colorHex: Long, cells: List<Int> = emptyList()) {
        _ui.update { it.copy(feedback = Feedback(feedbackCounter.incrementAndGet(), text, colorHex, cells)) }
    }

    private fun announce(w: PlacedWord, playerId: String) {
        val s = engine.state.value
        val p = s.players.firstOrNull { it.id == playerId } ?: return
        val text = if (playerId == _ui.value.localPlayerId) {
            "+${ScoringEngine.scoreForLength(w.length)}  ${w.text}"
        } else {
            "${p.name}: ${w.text}"
        }
        postFeedback(text, p.colorHex)
    }

    fun finishGame() = engine.finish()

    // ------------------------------------------------------------------ navigation

    fun playAgain() {
        bots?.stop()
        val cur = _ui.value
        engine.reset()
        resetRound()
        when (cur.playMode) {
            PlayMode.HOST -> {
                host?.acceptingJoins = true
                _ui.update { it.copy(screen = Screen.LOBBY, feedback = null) }
            }
            PlayMode.JOIN ->
                if (client != null) _ui.update { it.copy(screen = Screen.LOBBY, feedback = null) }
                else _ui.value = UiState(message = "Disconnected from host")
            else -> _ui.update { it.copy(screen = Screen.SETUP, feedback = null) }
        }
    }

    fun quitToMenu() {
        teardownNetwork()
        engine.reset()
        resetRound()
        _ui.value = UiState()
    }

    private fun teardownNetwork() {
        bots?.stop()
        bots = null
        lobbyJob?.cancel()
        lobbyJob = null
        discoveryJob?.cancel()
        discoveryJob = null
        host?.stop()
        host = null
        client?.stopDiscovery()
        client?.disconnect()
        client = null
    }

    override fun onCleared() {
        teardownNetwork()
        clientInbox.close()
        super.onCleared()
    }
}
