package com.battleroyale.wordgrid.engine

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class ClaimSnapshotTest {

    private val dictionary: GridGenerator.Dictionary by lazy {
        val rnd = Random(321)
        val words = List(3000) { String(CharArray(4 + rnd.nextInt(5)) { 'A' + rnd.nextInt(26) }) }
        GridGenerator.buildDictionary(words, words)
    }

    private val players = listOf(
        Player("p0", "A", 0xFF000001L), Player("p1", "B", 0xFF000002L),
        Player("p2", "C", 0xFF000003L), Player("p3", "D", 0xFF000004L)
    )

    private fun newEngine(): GameEngine = GameEngine().also {
        runBlocking { it.startGame(dictionary, GameConfig(12, 12, GameMode.ENDLESS, 0), players, 4242L) }
    }

    private fun pointsOf(words: List<PlacedWord>) = words.filter { it.foundBy != null }.sumOf { ScoringEngine.scoreForLength(it.length) }

    @Test fun claimPathReturnsTheStateRightAfterThatClaim() {
        val e = newEngine()
        val planted = e.state.value.words
        val first = e.claimPath("p0", planted[0].cells)!!
        val second = e.claimPath("p1", planted[1].cells)!!
        // the first snapshot must not contain the second claim (what the old "read engine.state afterwards" leaked)
        assertEquals(planted[0].id, first.word.id)
        assertNull(first.state.words[1].foundBy)
        assertEquals(0, first.state.players.first { it.id == "p1" }.score)
        assertEquals(ScoringEngine.scoreForLength(planted[0].length), first.state.players.first { it.id == "p0" }.score)
        // the second one includes both
        assertEquals("p0", second.state.words[0].foundBy)
        assertEquals("p1", second.state.words[1].foundBy)
        assertEquals(second.state, e.state.value)
    }

    @Test fun concurrentClaimsEachGetAConsistentSnapshot() {
        val e = newEngine()
        val planted = e.state.value.words
        val n = minOf(planted.size, 12)
        val pool = Executors.newFixedThreadPool(n)
        val start = CountDownLatch(1)
        val snapshots = java.util.concurrent.ConcurrentLinkedQueue<GameState>()
        repeat(n) { i ->
            pool.execute {
                start.await()
                e.claimPath("p${i % 4}", planted[i].cells)?.let { snapshots.add(it.state) }
            }
        }
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))

        assertEquals(n, snapshots.size)
        // every snapshot is one step of a single linear history: 1, 2, ..., n words found, each exactly once
        val foundCounts = snapshots.map { s -> s.words.count { it.foundBy != null } }.sorted()
        assertEquals((1..n).toList(), foundCounts)
        // and inside each snapshot the scores add up to exactly the words found in that snapshot
        for (s in snapshots) assertEquals(pointsOf(s.words), s.players.sumOf { it.score })
    }

    @Test fun finishedRoundRejectsClaimsUnlessAPatchIsApplied() {
        val e = newEngine()
        val w = e.state.value.words[0]
        e.finish()
        assertNull("a locally finished round must not accept a normal claim", e.claimPath("p0", w.cells))

        val applied = e.claimPath("p0", w.cells, allowFinished = true)
        assertNotNull(applied)
        assertEquals("p0", applied!!.word.foundBy)
        assertEquals(GamePhase.FINISHED, applied.state.phase)
        assertEquals(ScoringEngine.scoreForLength(w.length), applied.state.players.first { it.id == "p0" }.score)
        // still can't claim the same word twice
        assertNull(e.claimPath("p1", w.cells, allowFinished = true))
    }

    @Test fun allowFinishedDoesNotRevivePlainResetState() {
        val e = newEngine()
        val w = e.state.value.words[0]
        e.reset()
        assertNull(e.claimPath("p0", w.cells, allowFinished = true))
    }
}
