package com.battleroyale.wordgrid.network

import com.battleroyale.wordgrid.engine.GameEngine
import com.battleroyale.wordgrid.engine.GamePhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * Lets one device test the 2-4 player leaderboard and locked-word colours: each bot repeatedly
 * "finds" a random unclaimed word after a think-time that grows with the word's length.
 * Claims go through [claim], the same authoritative path a real player's claim takes.
 */
class LocalBotSimulator(
    private val scope: CoroutineScope,
    private val engine: GameEngine,
    private val claim: (wordId: String, playerId: String) -> Unit
) {
    private val jobs = ArrayList<Job>()

    fun start(botIds: List<String>, seed: Long) {
        stop()
        botIds.forEachIndexed { i, botId ->
            val speed = when (i % 3) {
                0 -> 1.0
                1 -> 0.8
                else -> 1.3
            }
            val rng = Random(seed + 31L * (i + 1))
            jobs += scope.launch {
                delay(2000L + rng.nextLong(2000L))
                while (isActive) {
                    val s = engine.state.value
                    if (s.phase != GamePhase.PLAYING) break
                    val open = s.words.filter { it.foundBy == null }
                    if (open.isEmpty()) break
                    val target = open[rng.nextInt(open.size)]
                    val boardAtPick = s.boardIndex   // Royal Twist: word ids restart on every board
                    val thinkMs = ((3000L + rng.nextLong(4000L) + target.length * 350L) / speed).toLong()
                    delay(thinkMs)
                    if (engine.state.value.phase != GamePhase.PLAYING) break
                    if (engine.state.value.boardIndex != boardAtPick) continue   // that board was cleared meanwhile
                    claim(target.id, botId) // ignored by the engine if someone else got there first
                }
            }
        }
    }

    fun stop() {
        jobs.forEach { it.cancel() }
        jobs.clear()
    }
}
