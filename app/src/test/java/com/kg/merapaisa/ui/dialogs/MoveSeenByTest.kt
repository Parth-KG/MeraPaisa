package com.kg.merapaisa.ui.dialogs

import com.kg.merapaisa.ui.MoveDebtFlowState
import org.junit.Assert.assertEquals
import org.junit.Test

/** What each person in a move reads about it on their own phone, and what becomes of words typed for them. */
class MoveSeenByTest {

    private val both = setOf(1L, 2L, 3L)
    private val move = MoveDebtFlowState(1, "Rondu", "INR", 624_00, amount = "100").picking(2, "INR", "Sasti")
    private val toDiego = move.withAmount("1000").picking(3, "USD", "Diego").withRate("USD", 0.0119)

    @Test
    fun `it starts as what your own history says`() {
        assertEquals(mapOf(1L to "Moved to Sasti", 2L to "Moved from Rondu"), move.seen(both))
        assertEquals(mapOf(2L to "Moved from Rondu: Cab"), move.copy(note = " Cab ").seen(setOf(2L)))
        assertEquals("Moved from Rondu, ₹1,000 as $ 11.90 at the day's rate".replace(" ", ""), toDiego.seen(setOf(3L)).getValue(3).replace(" ", ""))
    }

    @Test
    fun `nobody who isn't connected, and nothing before there is someone and a rate`() {
        assertEquals(emptyMap<Long, String>(), move.seen(emptySet()))
        assertEquals(emptyMap<Long, String>(), MoveDebtFlowState(1, "Rondu", "INR", 624_00).seen(both))
        assertEquals(emptyMap<Long, String>(), move.picking(3, "USD", "Diego").seen(both))
        assertEquals(emptyMap<Long, String>(), toDiego.withAmount("").seen(both))
    }

    @Test
    fun `what was typed stays through a new reason and a new amount`() {
        val typed = move.copy(says = mapOf(2L to "For the cab"))
        assertEquals("For the cab", typed.copy(note = "Other").withAmount("250").seen(both).getValue(2))
    }

    @Test
    fun `words that give a figure or a name that has changed go back to what is right`() {
        val typed = toDiego.copy(says = toDiego.seen(both).mapValues { it.value + ", thanks" })
        val more = typed.withAmount("2000")
        assertEquals("the figures are the new ones", more.copy(says = emptyMap()).seen(both), more.seen(both))

        val named = move.copy(says = mapOf(1L to "Sasti has this now", 2L to "From me"))
        assertEquals(mapOf(1L to "Moved to Asha", 4L to "Moved from Rondu"), named.picking(4, "INR", "Asha").seen(both + 4L))
        val unnamed = move.copy(says = mapOf(1L to "Someone else has this now", 2L to "From me"))
        assertEquals("Someone else has this now", unnamed.picking(4, "INR", "Asha").seen(both).getValue(1))
        assertEquals("the same one again changes nothing", named, named.picking(2, "INR", "Sasti"))
    }

    @Test
    fun `cleared words never come back as the ones that were cleared`() {
        val cleared = move.copy(says = mapOf(2L to "  "))
        assertEquals("  ", cleared.seen(both).getValue(2))
        assertEquals("Moved", cleared.told(both).getValue(2))
    }
}
