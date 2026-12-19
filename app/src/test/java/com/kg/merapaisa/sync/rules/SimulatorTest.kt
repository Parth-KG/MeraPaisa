package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.sync.memoryHome
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.stream.LongStream

/**
 * Three phones, thousands of times over. Each run is told by its number, and a failure names it: run
 * that one alone with SIMULATOR_SEED and SIMULATOR_RUNS=1, and SIMULATOR_STORY=1000 for what happened.
 */
class SimulatorTest {

    private val runs = System.getenv("SIMULATOR_RUNS")?.toLong() ?: 10_000L
    private val first = System.getenv("SIMULATOR_SEED")?.toLong() ?: 0L

    private fun simulate(trouble: Boolean): Map<String, Int> {
        val seen = ConcurrentHashMap<String, Int>()
        LongStream.range(first, first + runs).parallel().forEach { seed ->
            val run = Simulator(seed, trouble) { _, around -> memoryHome(around) }
            run.run()
            run.seen.forEach { (what, times) -> seen.merge(what, times, Int::plus) }
        }
        return seen
    }

    /** A run in which nothing happened passes too, so each kind of thing has to have come up. */
    private fun assertSeen(seen: Map<String, Int>, what: List<String>) {
        if (runs < 2_000) return
        val never = what.filter { (seen[it] ?: 0) == 0 }
        assertTrue("never came up: $never, in ${seen.toSortedMap()}", never.isEmpty())
    }

    @Test
    fun `three phones agree, whatever people tap and the network does`() =
        assertSeen(simulate(trouble = false), COMMON + "approved and asked 1")

    @Test
    fun `they still agree after a month away, an old backup or a comparing`() =
        assertSeen(simulate(trouble = true), COMMON + "restored" + "refused Comparing")

    private companion object {
        val COMMON = listOf("Add", "Edit", "Delete", "Move", "TakeBack", "PutBack", "Settle", "Reverse", "Offer")
            .flatMap { listOf("asked $it", "counted $it") } +
            listOf("yes", "no", "over", "same", "withdrawn").map { "first word $it" } +
            listOf("EntryWaits", "SettleUpWaits", "OffersWait").map { "refused $it" } +
            listOf("approved and asked 0", "moved for everyone", "said the same", "removed", "deleted a person") +
            listOf("moved from the group", "waits in the group", "undone in the group", "died halfway")
    }
}
