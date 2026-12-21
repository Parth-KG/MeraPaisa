package com.kg.merapaisa.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** What undoing one half of a move does to the other, over a small ledger kept in memory. */
class LinkedMovesTest {

    private val rondu = 2L
    private val sasti = 3L
    private val kamal = 4L
    private val names = mapOf(rondu to "Rondu", sasti to "Sasti", kamal to "Kamal")

    @Test
    fun `a reversal comes after the newest entry it reverses, so a second tap reverses nothing`() {
        val l = Ledger()
        val first = l.entry(rondu, 500)
        // From a phone whose clock is ahead, or from a file.
        l.add(listOf(Transaction(personId = rondu, amountMinor = 300, timestamp = l.clock + 60_000, note = "Ahead")))
        val ahead = l.rows.last()
        l.reverse(first)
        assertEquals(0L, l.balance(rondu))
        assertTrue("after what it reverses", l.rows.last().timestamp > ahead.timestamp)
        assertTrue("a second tap", l.reverse(first).writesNothing)

        // Reversing from the entry dated ahead itself, twice.
        l.reverse(ahead)
        assertEquals("back to where it stood before that entry", 500L, l.balance(rondu))
        assertTrue("a second tap", l.reverse(ahead).writesNothing)
        assertEquals(500L, l.balance(rondu))
    }

    /** Writes plans the way `PersonDao` does, with a clock that only goes forward. */
    private inner class Ledger {
        var rows = listOf<Transaction>()
        private var nextId = 1
        var clock = 1_000L

        fun add(new: List<Transaction>) { rows = rows + new.map { it.copy(id = nextId++) } }
        fun own(person: Long) = rows.filter { it.personId == person }
        fun linked() = rows.filter { it.moveId.isNotEmpty() }
        fun balance(person: Long) = own(person).sumOf { it.amountMinor }
        fun total() = rows.sumOf { it.amountMinor }

        fun entry(person: Long, amount: Long, note: String = ""): Transaction {
            clock += 10
            add(listOf(Transaction(personId = person, amountMinor = amount, timestamp = clock, note = note)))
            return rows.last()
        }

        /** [from]'s half; a negative [amount] moves what you owe. */
        fun move(from: Long, to: Long, amount: Long, toAmount: Long = amount): Transaction {
            clock += 10
            val id = newEntryUid()
            add(
                listOf(
                    Transaction(personId = from, amountMinor = -amount, timestamp = clock, uid = id, moveId = id),
                    Transaction(personId = to, amountMinor = toAmount, timestamp = clock, moveId = id)
                )
            )
            return rows[rows.size - 2]
        }

        fun otherHalf(half: Transaction) = rows.first { it.moveId == half.moveId && it.personId != half.personId }

        fun reverse(target: Transaction): ReversePlan {
            clock += 10
            val plan = planReverse(target.personId, target.timestamp, own(target.personId), linked())
            unlink(plan.unlinkIds)
            add(plan.entriesAt(target.personId, clock) { names.getValue(it) })
            return plan
        }

        fun takeBack(target: Transaction): MoveUndoing? {
            clock += 10
            val undoing = planTakeBack(target, linked()) ?: return null
            add(undoing.entriesAt(clock) { names.getValue(it) })
            return undoing
        }

        fun delete(target: Transaction): DeletePlan {
            val plan = planDelete(target, own(target.personId), linked())
            unlink(plan.unlinkIds)
            val gone = plan.rows.map { it.id }.toSet()
            rows = rows.filterNot { it.id in gone }
            return plan
        }

        private fun unlink(ids: List<Int>) { rows = rows.map { if (it.id in ids) it.copy(moveId = "") else it } }
        fun drop(row: Transaction) { rows = rows.filterNot { it.id == row.id } }
        fun last(person: Long) = own(person).last()
    }

    private val book = Ledger()

    // --- just the move ---

    @Test
    fun `taking back just the move leaves newer entries on both sides`() {
        book.entry(rondu, 62_400)
        val half = book.move(rondu, sasti, 10_000)
        book.entry(rondu, 500)
        book.entry(sasti, 700)
        book.takeBack(half)
        assertEquals(62_900L, book.balance(rondu))
        assertEquals(700L, book.balance(sasti))
        assertEquals("Move to Sasti taken back", book.last(rondu).note)
        assertEquals("Move from Rondu taken back", book.last(sasti).note)
    }

    @Test
    fun `it is the same from the other side`() {
        book.entry(rondu, 62_400)
        val half = book.otherHalf(book.move(rondu, sasti, 10_000))
        book.takeBack(half)
        assertEquals(62_400L, book.balance(rondu))
        assertEquals(0L, book.balance(sasti))
        assertEquals("Move to Sasti taken back", book.last(rondu).note)
    }

    @Test
    fun `a move already taken back can't be taken back again, from either side or either entry`() {
        val half = book.move(rondu, sasti, 10_000)
        book.takeBack(half)
        assertNull(book.takeBack(half))
        assertNull(book.takeBack(book.otherHalf(half)))
        assertNull(book.takeBack(book.last(rondu)))
        assertEquals(4, book.rows.size)
    }

    @Test
    fun `a converted move comes back at the amount recorded on each side`() {
        val half = book.move(rondu, sasti, 85_000, toAmount = 921)
        val undoing = book.takeBack(half)!!
        assertEquals(85_000L to -921L, undoing.hereMinor to undoing.thereMinor)
        assertEquals(0L, book.balance(sasti))
    }

    /** Rondu owed 624 and moved 1,000, so he ended up owed 376. Signs on the entries decide, not his balance. */
    @Test
    fun `a move past the debt comes back whole, in both directions`() {
        book.entry(rondu, 62_400)
        book.takeBack(book.move(rondu, sasti, 100_000))
        assertEquals(62_400L, book.balance(rondu))
        assertEquals(0L, book.balance(sasti))

        book.entry(kamal, -20_000)
        book.takeBack(book.otherHalf(book.move(kamal, sasti, -50_000)))
        assertEquals(-20_000L, book.balance(kamal))
        assertEquals(0L, book.balance(sasti))
    }

    // --- this and everything after ---

    @Test
    fun `everything after goes here, and only the move there`() {
        book.entry(rondu, 62_400)
        val half = book.move(rondu, sasti, 10_000)
        book.entry(rondu, 500)
        book.entry(sasti, 700)
        val plan = book.reverse(half)
        assertEquals(-500L, plan.ordinaryMinor)
        assertEquals(62_400L, book.balance(rondu))
        assertEquals(700L, book.balance(sasti))
        assertEquals(listOf("Reversed", "Move to Sasti taken back"), book.own(rondu).takeLast(2).map { it.note })
    }

    @Test
    fun `a move alone in the range writes no empty Reversed entry`() {
        val plan = book.reverse(book.move(rondu, sasti, 10_000))
        assertEquals(0L, plan.ordinaryMinor)
        assertEquals(4, book.rows.size)
    }

    @Test
    fun `ordinary entries that cancel the move still take it back`() {
        val from = book.entry(rondu, 10_000)
        book.move(rondu, sasti, 10_000)
        val plan = book.reverse(from)
        assertEquals("the range sums to zero, and both lines are written", 0L, plan.hereMinor)
        assertFalse(plan.writesNothing)
        assertEquals(0L, book.balance(rondu))
        assertEquals(0L, book.balance(sasti))
    }

    @Test
    fun `a range holding a move and its take-back leaves the other person alone`() {
        val from = book.entry(rondu, 500)
        val half = book.move(rondu, sasti, 10_000)
        book.takeBack(half)
        val before = book.own(sasti)
        val plan = book.reverse(from)
        assertTrue(plan.moves.isEmpty())
        assertEquals(before, book.own(sasti))
        assertEquals(0L, book.balance(rondu))
    }

    @Test
    fun `reversing from between a move and its take-back puts the move back for both`() {
        val half = book.move(rondu, sasti, 10_000)
        val dinner = book.entry(rondu, 500)
        book.takeBack(half)
        val plan = book.reverse(dinner)
        assertFalse(plan.moves.single().takesBack)
        assertEquals(-10_000L, book.balance(rondu))
        assertEquals(10_000L, book.balance(sasti))
        assertEquals("Move to Sasti put back", book.last(rondu).note)
        assertEquals("Move from Rondu put back", book.last(sasti).note)
        assertTrue("and it can be taken back again", book.takeBack(half) != null)
        assertEquals(0L, book.balance(sasti))
    }

    @Test
    fun `reversing a reversal that took a move back puts it back`() {
        val half = book.move(rondu, sasti, 10_000)
        book.entry(rondu, 500)
        book.reverse(half)
        book.reverse(book.last(rondu))
        assertEquals(-9_500L, book.balance(rondu))
        assertEquals(10_000L, book.balance(sasti))
    }

    @Test
    fun `three moves in a range come back for each person, both ways between two`() {
        val from = book.entry(rondu, 500)
        book.move(rondu, sasti, 10_000)
        book.move(rondu, kamal, 85_000, toAmount = 1_012)
        book.move(sasti, rondu, 3_000)
        val plan = book.reverse(from)
        assertEquals(3, plan.moves.size)
        listOf(rondu, sasti, kamal).forEach { assertEquals(0L, book.balance(it)) }
    }

    // --- chains ---

    @Test
    fun `a debt moved on stays where it went, and the confirm can say so`() {
        val first = book.move(rondu, sasti, 10_000)
        val second = book.move(sasti, kamal, 10_000)
        val move = wholeMoves(book.linked()).getValue(first.moveId)
        assertTrue(movedOnSince(sasti, move, book.linked()))
        assertFalse("the second move is the last", movedOnSince(kamal, wholeMoves(book.linked()).getValue(second.moveId), book.linked()))
        book.takeBack(first)
        assertEquals(-10_000L, book.balance(sasti))
        assertEquals(10_000L, book.balance(kamal))
    }

    @Test
    fun `a move before this one, or taken back since, is not moving on`() {
        book.move(sasti, kamal, 5_000)
        val half = book.move(rondu, sasti, 10_000)
        val later = book.move(sasti, kamal, 1_000)
        book.takeBack(later)
        assertFalse(movedOnSince(sasti, wholeMoves(book.linked()).getValue(half.moveId), book.linked()))
    }

    // --- delete ---

    @Test
    fun `deleting the move removes both halves and what took it back`() {
        val half = book.move(rondu, sasti, 10_000)
        book.entry(sasti, 700)
        book.takeBack(half)
        assertEquals(4, book.delete(book.otherHalf(half)).rows.size)
        assertEquals(listOf(700L), book.rows.map { it.amountMinor })
    }

    @Test
    fun `deleting a take-back makes the move count again`() {
        val half = book.move(rondu, sasti, 10_000)
        book.takeBack(half)
        book.delete(book.last(sasti))
        assertTrue(wholeMoves(book.linked()).getValue(half.moveId).counts)
        assertEquals(-10_000L, book.balance(rondu))
        assertEquals(10_000L, book.balance(sasti))
    }

    @Test
    fun `deleting an ordinary entry takes only itself`() {
        book.move(rondu, sasti, 10_000)
        val dinner = book.entry(rondu, 500)
        assertEquals(listOf(dinner), book.delete(dinner).rows)
        assertEquals(1, wholeMoves(book.linked()).size)
    }

    // --- halves with no other half ---

    private fun assertLone(half: Transaction) {
        assertTrue(wholeMoves(book.linked()).isEmpty())
        assertNull(book.takeBack(half))
        val others = book.rows.filter { it.personId != half.personId }
        val plan = book.reverse(half)
        assertTrue(plan.moves.isEmpty())
        assertEquals(0L, book.balance(half.personId))
        assertEquals(others, book.rows.filter { it.personId != half.personId })
        assertTrue("acting alone is final", book.own(half.personId).all { it.moveId.isEmpty() })
    }

    @Test
    fun `a half whose other half is gone acts alone`() {
        val half = book.move(rondu, sasti, 10_000)
        book.drop(book.otherHalf(half))
        assertLone(half)
    }

    @Test
    fun `a third person holding the link makes it no link`() {
        val half = book.move(rondu, sasti, 10_000)
        book.add(listOf(half.copy(personId = kamal)))
        assertLone(half)
    }

    @Test
    fun `halves at different instants, or an amount of zero, are no move`() {
        val half = book.move(rondu, sasti, 10_000)
        val rows = book.rows
        assertEquals(1, wholeMoves(rows).size)
        assertTrue(wholeMoves(rows.map { if (it.personId == sasti) it.copy(timestamp = 1) else it }).isEmpty())
        assertTrue(wholeMoves(rows.map { if (it.personId == sasti) it.copy(amountMinor = 0) else it }).isEmpty())
        assertTrue(wholeMoves(rows.map { if (it.personId == sasti) it.copy(amountMinor = -1) else it }).isEmpty())
        assertTrue(wholeMoves(listOf(half)).isEmpty())
    }

    @Test
    fun `deleting a lone half unlinks what is left of it here`() {
        val half = book.move(rondu, sasti, 10_000)
        book.takeBack(half)
        book.own(sasti).forEach { book.drop(it) }
        book.delete(half)
        assertEquals(listOf(""), book.rows.map { it.moveId })
    }

    /** Sasti moved to another currency and each entry was rounded on its own. */
    @Test
    fun `a paisa of rounding never changes whether a move counts`() {
        val half = book.move(rondu, sasti, 10_000)
        book.takeBack(half)
        book.rows = book.rows.map {
            if (it.personId != sasti) it else it.copy(amountMinor = if (it.amountMinor > 0) 119 else -120)
        }
        val move = wholeMoves(book.linked()).getValue(half.moveId)
        assertFalse(move.counts)
        assertNull(book.takeBack(half))
    }

    @Test
    fun `a clock that went back still files the take-back after the move`() {
        val half = book.move(rondu, sasti, 10_000)
        val undoing = planTakeBack(half, book.linked())!!
        assertTrue(undoing.entriesAt(1) { "x" }.all { it.timestamp == half.timestamp + 1 })
    }

    // --- the whole of it ---

    /**
     * The invariant behind all of it, over random histories: moves shift who a debt is with and never
     * the total, so nothing done to one may change the total between you and everyone.
     */
    @Test
    fun `nothing done to a move ever changes the total between you and everyone`() {
        repeat(400) { seed ->
            val random = Random(seed)
            val ledger = Ledger()
            repeat(30) {
                val people = listOf(rondu, sasti, kamal).shuffled(random)
                val target = ledger.rows.randomOrNull(random)
                val before = ledger.rows
                val total = ledger.total()
                when (random.nextInt(6)) {
                    0, 1 -> ledger.entry(people[0], random.nextLong(1, 900) * if (random.nextBoolean()) 1 else -1)
                    2 -> {
                        ledger.move(people[0], people[1], random.nextLong(1, 900) * if (random.nextBoolean()) 1 else -1)
                        assertEquals(total, ledger.total())
                    }
                    3 -> target?.let {
                        ledger.takeBack(it)
                        assertEquals("seed $seed: take back", total, ledger.total())
                    }
                    4 -> target?.let { from ->
                        val range = before.filter { it.personId == from.personId && it.timestamp >= from.timestamp }
                        val earlier = ledger.balance(from.personId) - range.sumOf { it.amountMinor }
                        ledger.reverse(from)
                        assertEquals("seed $seed: here", earlier, ledger.balance(from.personId))
                        val ordinary = range.filter { it.moveId.isEmpty() }.sumOf { it.amountMinor }
                        assertEquals("seed $seed: reverse", total - ordinary, ledger.total())
                    }
                    5 -> target?.let { gone ->
                        ledger.delete(gone)
                        val ordinary = if (gone.moveId.isEmpty()) gone.amountMinor else 0L
                        assertEquals("seed $seed: delete", total - ordinary, ledger.total())
                    }
                }
                val ids = ledger.linked().map { it.moveId }.toSet()
                assertEquals("seed $seed: every move keeps both halves", ids, wholeMoves(ledger.linked()).keys)
            }
        }
    }
}
