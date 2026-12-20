package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.sync.memoryHome
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentSkipListMap
import java.util.stream.LongStream

/**
 * Three phones, thousands of times over. Each run is told by its number, and a failure names it: run
 * that one alone with SIMULATOR_SEEDS, which takes several with commas between them, and
 * SIMULATOR_STORY=1000 for what happened.
 */
class SimulatorTest {

    private val runs = System.getenv("SIMULATOR_RUNS")?.toLong() ?: 10_000L
    private val first = System.getenv("SIMULATOR_SEED")?.toLong() ?: 0L
    private val only = System.getenv("SIMULATOR_SEEDS")?.split(",")?.map { it.toLong() }

    /** Goes on after a failure, since the next one is often something else, and then fails with all of them. */
    private fun simulate(trouble: Boolean): Map<String, Int> {
        val seen = ConcurrentHashMap<String, Int>()
        val failed = ConcurrentSkipListMap<Long, Throwable>()
        (only?.let { LongStream.of(*it.toLongArray()) } ?: LongStream.range(first, first + runs)).parallel().forEach { seed ->
            if (failed.size >= ENOUGH) return@forEach
            try {
                val run = Simulator(seed, trouble) { _, around -> memoryHome(around) }
                run.run()
                run.seen.forEach { (what, times) -> seen.merge(what, times, Int::plus) }
            } catch (e: AssertionError) {
                failed[seed] = e
            }
        }
        failed.values.forEach { println(if (only != null) it.stackTraceToString() else it.message.orEmpty().lineSequence().first().take(400)) }
        failed.values.firstOrNull()?.let { throw it }
        return seen
    }

    /** A run in which nothing happened passes too, so each kind of thing has to have come up. */
    private fun assertSeen(seen: Map<String, Int>, what: List<String>) {
        if (runs < 2_000 || only != null) return
        val never = what.filter { (seen[it] ?: 0) == 0 }
        assertTrue("never came up: $never, in ${seen.toSortedMap()}", never.isEmpty())
    }

    @Test
    fun `three phones agree, whatever people tap and the network does`() = assertSeen(simulate(trouble = false), COMMON)

    @Test
    fun `they still agree after a month away, an old backup or a comparing`() =
        assertSeen(simulate(trouble = true), COMMON + "restored" + "merged" + "refused Comparing")

    private companion object {
        const val ENOUGH = 20
        val COMMON = listOf("records", "edits", "deletes", "settles up", "reverses", "moves", "takes back", "puts back", "is paid") +
            listOf("disputes an entry", "disputes a change", "disputes a move", "accepts", "fixes", "withdraws", "says the same") +
            listOf("approves", "declines", "takes an offer back", "offers again", "counts it here", "deletes it here") +
            listOf("EntryWaits", "OffersWait", "Disputed", "HalfOfMove").map { "refused $it" } +
            listOf("removed", "deleted a person", "connected again", "connected another phone", "moved from the group", "undone in the group", "died halfway", "both the same", "ended alike")
    }
}
