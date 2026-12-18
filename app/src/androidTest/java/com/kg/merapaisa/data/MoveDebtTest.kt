package com.kg.merapaisa.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kg.merapaisa.repository.PersonRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Moving part of one person's debt onto another, whichever way it runs.
 *
 * The invariant worth protecting: **the total between you and everyone must not change.** Only who
 * it is with. A move that quietly created or destroyed money would be the worst possible bug in a
 * ledger, and it would be invisible: every individual balance would still look plausible.
 */
@RunWith(AndroidJUnit4::class)
class MoveDebtTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: PersonDao
    private lateinit var repo: PersonRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppDatabase::class.java
        ).build()
        dao = db.personDao()
        repo = PersonRepository(dao)
    }

    @After
    fun tearDown() = db.close()

    private suspend fun person(name: String, owes: Long, currency: String = "INR"): Long {
        val id = dao.insertPerson(Person(name = name, currency = currency))
        if (owes != 0L) {
            dao.recordEntry(Transaction(personId = id, amountMinor = owes, timestamp = 1_000, note = "seed"))
        }
        return id
    }

    /** A move asked for in the direction the debt runs, as the sheet asks. */
    private suspend fun move(from: Long, to: Long, amountMinor: Long, note: String = "") =
        repo.moveDebt(from, to, amountMinor, youOwe = dao.getBalanceNow(from) < 0L, note = note)

    private suspend fun totalOwed(): Long =
        dao.getAllTransactionsNow().sumOf { it.amountMinor }

    // -----------------------------------------------------------------------------------------
    // The invariant
    // -----------------------------------------------------------------------------------------

    @Test
    fun movingChangesWhoOwesButNotTheTotal() = runBlocking {
        val rondu = person("Rondu", 62_400)
        val sasti = person("Sasti", 0)
        val before = totalOwed()

        val result = move(rondu, sasti, 10_000)

        assertTrue("expected Moved, got $result", result is MoveDebtResult.Moved)
        assertEquals(52_400L, dao.getBalanceNow(rondu))
        assertEquals(10_000L, dao.getBalanceNow(sasti))
        assertEquals("the total owed to you must not move", before, totalOwed())
    }

    @Test
    fun theTwoEntriesCarryOneLink() = runBlocking {
        val rondu = person("Rondu", 62_400)
        val sasti = person("Sasti", 500)
        move(rondu, sasti, 10_000)
        move(rondu, sasti, 2_000)

        val linked = dao.getAllTransactionsNow().filter { it.moveId.isNotEmpty() }.groupBy { it.moveId }
        assertEquals("two moves, two links", 2, linked.size)
        linked.forEach { (id, halves) ->
            assertEquals(setOf(rondu, sasti), halves.map { it.personId }.toSet())
            assertEquals("the link is the giving half's uid", rondu, halves.single { it.uid == id }.personId)
        }
        assertTrue("an ordinary entry carries none", dao.getAllTransactionsNow().filter { it.note == "seed" }.all { it.moveId.isEmpty() })
    }

    @Test
    fun theTwoEntriesShareATimestampAndNameEachOther() = runBlocking {
        val rondu = person("Rondu", 62_400)
        val sasti = person("Sasti", 0)
        move(rondu, sasti, 10_000)

        val out = dao.getTransactionsForPersonNow(rondu).last()
        val into = dao.getTransactionsForPersonNow(sasti).single()

        assertEquals("they are one event", out.timestamp, into.timestamp)
        assertEquals(-10_000L, out.amountMinor)
        assertEquals(10_000L, into.amountMinor)
        assertTrue("each side should name the other", out.note.contains("Sasti"))
        assertTrue(into.note.contains("Rondu"))
    }

    @Test
    fun anOptionalNoteReachesBothEntries() = runBlocking {
        val a = person("A", 20_000)
        val b = person("B", 0)
        move(a, b, 5_000, note = "Sasti covered it")

        assertTrue(dao.getTransactionsForPersonNow(a).last().note.contains("Sasti covered it"))
        assertTrue(dao.getTransactionsForPersonNow(b).single().note.contains("Sasti covered it"))
    }

    @Test
    fun movingTheWholeBalanceLeavesTheSourceAtZero() = runBlocking {
        val a = person("A", 30_000)
        val b = person("B", 0)
        val before = totalOwed()

        assertTrue(move(a, b, 30_000) is MoveDebtResult.Moved)
        assertEquals(0L, dao.getBalanceNow(a))
        assertEquals(30_000L, dao.getBalanceNow(b))
        assertEquals(before, totalOwed())
    }

    /** Receiving a debt means they owe something again, so they belong back in the active list. */
    @Test
    fun theReceiverIsReopened() = runBlocking {
        val a = person("A", 30_000)
        val b = person("B", 0)
        dao.settle(b)
        assertTrue((dao.getBalanceNow(b) == 0L))

        move(a, b, 10_000)

        assertFalse((dao.getBalanceNow(b) == 0L))
    }

    // -----------------------------------------------------------------------------------------
    // Refusals: each must write nothing
    // -----------------------------------------------------------------------------------------

    private suspend fun assertWroteNothing(block: suspend () -> MoveDebtResult): MoveDebtResult {
        val before = dao.getAllTransactionsNow().size
        val total = totalOwed()
        val result = block()
        assertEquals("a refusal must write no entries", before, dao.getAllTransactionsNow().size)
        assertEquals(total, totalOwed())
        return result
    }

    /** The debt turned while the sheet was open: what was read before pressing is no longer true. */
    @Test
    fun aDebtThatHasTurnedIsRefused() = runBlocking {
        val a = person("A", -10_000)
        val b = person("B", 0)
        assertTrue(assertWroteNothing { repo.moveDebt(a, b, 5_000, youOwe = false) } is MoveDebtResult.DebtTurned)
        val c = person("C", 10_000)
        assertTrue(assertWroteNothing { repo.moveDebt(c, b, 5_000, youOwe = true) } is MoveDebtResult.DebtTurned)
    }

    /**
     * Refused rather than converted: the amounts are minor units with no rate attached, so moving
     * ₹100 onto a dollar balance would silently claim $100.
     */
    @Test
    fun movingBetweenCurrenciesIsRefused() = runBlocking {
        val a = person("A", 10_000, currency = "INR")
        val b = person("B", 0, currency = "USD")
        val result = assertWroteNothing { move(a, b, 5_000) }

        assertTrue("expected CurrencyMismatch, got $result", result is MoveDebtResult.CurrencyMismatch)
        result as MoveDebtResult.CurrencyMismatch
        assertEquals("INR", result.from)
        assertEquals("USD", result.to)
    }

    /** An older row may store a symbol rather than a code; those are the same currency. */
    @Test
    fun aLegacyCurrencySymbolStillCountsAsAMatch() = runBlocking {
        val a = dao.insertPerson(Person(name = "A", currency = "₹"))
        dao.recordEntry(Transaction(personId = a, amountMinor = 10_000, timestamp = 1, note = "seed"))
        val b = person("B", 0, currency = "INR")

        assertTrue(move(a, b, 5_000) is MoveDebtResult.Moved)
    }

    @Test
    fun movingFromSomeoneWhoOwesNothingIsRefused() = runBlocking {
        val a = person("A", 0)
        val b = person("B", 0)
        assertTrue(assertWroteNothing { move(a, b, 1_000) } is MoveDebtResult.NothingToMove)
    }


    @Test
    fun movingToTheSamePersonIsRefused() = runBlocking {
        val a = person("A", 20_000)
        assertTrue(assertWroteNothing { move(a, a, 1_000) } is MoveDebtResult.SamePerson)
    }

    @Test
    fun zeroAndNegativeAmountsAreRefused() = runBlocking {
        val a = person("A", 20_000)
        val b = person("B", 0)
        assertTrue(assertWroteNothing { move(a, b, 0) } is MoveDebtResult.NotAnAmount)
        assertTrue(assertWroteNothing { move(a, b, -5_000) } is MoveDebtResult.NotAnAmount)
    }

    // -----------------------------------------------------------------------------------------
    // What you owe: the same move, the other way
    // -----------------------------------------------------------------------------------------

    /**
     * You owe Rondu ₹500 and he says to pay ₹200 of it to Sasti. You then owe Rondu ₹300, and Sasti
     * ₹200 more, and what you owe in all has not moved.
     */
    @Test
    fun movingWhatYouOweMovesItTheOtherWay() = runBlocking {
        val rondu = person("Rondu", -50_000)
        val sasti = person("Sasti", 0)
        val before = totalOwed()

        val result = move(rondu, sasti, 20_000)

        assertTrue("expected Moved, got $result", result is MoveDebtResult.Moved)
        assertEquals("you owe Rondu ₹300", -30_000L, dao.getBalanceNow(rondu))
        assertEquals("you owe Sasti ₹200", -20_000L, dao.getBalanceNow(sasti))
        assertEquals("what you owe in all must not move", before, totalOwed())
    }

    @Test
    fun whatYouOweMovesOntoSomeoneWhoOwesYou() = runBlocking {
        val rondu = person("Rondu", -50_000)
        val sasti = person("Sasti", 30_000)

        move(rondu, sasti, 20_000)

        assertEquals("Sasti now owes you ₹200 less", 10_000L, dao.getBalanceNow(sasti))
    }

    @Test
    fun theEntriesForWhatYouOweStillNameEachOther() = runBlocking {
        val rondu = person("Rondu", -50_000)
        val sasti = person("Sasti", 0)
        move(rondu, sasti, 20_000)

        val out = dao.getTransactionsForPersonNow(rondu).last()
        val into = dao.getTransactionsForPersonNow(sasti).single()
        assertEquals(out.timestamp, into.timestamp)
        assertEquals("Moved to Sasti", out.note)
        assertEquals(20_000L, out.amountMinor)
        assertEquals("Moved from Rondu", into.note)
        assertEquals(-20_000L, into.amountMinor)
    }

    @Test
    fun movingAllYouOweLeavesYouEven() = runBlocking {
        val a = person("A", -20_000)
        val b = person("B", 0)

        move(a, b, 20_000)

        assertEquals(0L, dao.getBalanceNow(a))
        assertEquals(-20_000L, dao.getBalanceNow(b))
    }

    // -----------------------------------------------------------------------------------------
    // More than the debt (v3.9.0): the rest runs the other way
    // -----------------------------------------------------------------------------------------

    /** Rondu owes you ₹624 and pays Sasti ₹1,000 for you. */
    @Test
    fun movingMoreThanIsOwedTurnsTheRestTheOtherWay() = runBlocking {
        val rondu = person("Rondu", 62_400)
        val sasti = person("Sasti", 0)
        val before = totalOwed()

        assertTrue(move(rondu, sasti, 100_000) is MoveDebtResult.Moved)

        assertEquals("you owe Rondu ₹376", -37_600L, dao.getBalanceNow(rondu))
        assertEquals("Sasti owes you ₹1,000", 100_000L, dao.getBalanceNow(sasti))
        assertEquals(before, totalOwed())
        val out = dao.getTransactionsForPersonNow(rondu).last()
        val into = dao.getTransactionsForPersonNow(sasti).single()
        assertEquals("still one event, equal and opposite", out.timestamp, into.timestamp)
        assertEquals(0L, out.amountMinor + into.amountMinor)
        assertEquals("Moved to Sasti", out.note)
        assertEquals("Moved from Rondu", into.note)
    }

    @Test
    fun movingMoreThanYouOweLeavesThemOwingYou() = runBlocking {
        val rondu = person("Rondu", -50_000)
        val sasti = person("Sasti", 0)
        val before = totalOwed()

        assertTrue(move(rondu, sasti, 70_000) is MoveDebtResult.Moved)

        assertEquals("Rondu owes you ₹200", 20_000L, dao.getBalanceNow(rondu))
        assertEquals("you owe Sasti ₹700", -70_000L, dao.getBalanceNow(sasti))
        assertEquals(before, totalOwed())
    }

    /** Sasti owes you ₹800 and clears ₹500 of it by paying Rondu, whom you owe. */
    @Test
    fun someoneWhoOwesYouCanTakeWhatYouOwe() = runBlocking {
        val rondu = person("Rondu", -50_000)
        val sasti = person("Sasti", 80_000)
        move(rondu, sasti, 50_000)
        assertEquals(0L, dao.getBalanceNow(rondu))
        assertEquals(30_000L, dao.getBalanceNow(sasti))
    }

    /** Sasti owed you only ₹300, so now you owe Sasti ₹200. */
    @Test
    fun someoneWhoOwedYouLessTurnsToo() = runBlocking {
        val rondu = person("Rondu", -50_000)
        val sasti = person("Sasti", 30_000)
        move(rondu, sasti, 50_000)
        assertEquals(0L, dao.getBalanceNow(rondu))
        assertEquals(-20_000L, dao.getBalanceNow(sasti))
    }

    @Test
    fun aDebtMovesOntoSomeoneYouOwe() = runBlocking {
        val rondu = person("Rondu", 50_000)
        val sasti = person("Sasti", -30_000)
        move(rondu, sasti, 50_000)
        assertEquals(0L, dao.getBalanceNow(rondu))
        assertEquals(20_000L, dao.getBalanceNow(sasti))
    }

    // -----------------------------------------------------------------------------------------
    // Repeated moves
    // -----------------------------------------------------------------------------------------

    @Test
    fun movingTwiceAccumulatesWithoutDrift() = runBlocking {
        val a = person("A", 30_000)
        val b = person("B", 0)
        val before = totalOwed()

        move(a, b, 10_000)
        move(a, b, 5_000)

        assertEquals(15_000L, dao.getBalanceNow(a))
        assertEquals(15_000L, dao.getBalanceNow(b))
        assertEquals(before, totalOwed())
    }

    @Test
    fun aDebtCanBeMovedOnAgain() = runBlocking {
        val a = person("A", 30_000)
        val b = person("B", 0)
        val c = person("C", 0)
        val before = totalOwed()

        move(a, b, 20_000)
        move(b, c, 20_000)

        assertEquals(10_000L, dao.getBalanceNow(a))
        assertEquals(0L, dao.getBalanceNow(b))
        assertEquals(20_000L, dao.getBalanceNow(c))
        assertEquals(before, totalOwed())
    }
}
