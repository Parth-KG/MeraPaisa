package com.kg.merapaisa.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kg.merapaisa.repository.BackupRepository
import com.kg.merapaisa.repository.PersonRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Taking a move back, reversing over one and deleting one, against the real database.
 *
 * What each writes is worked out by `LinkedMoves` and tested there. This is that the DAO reads the
 * rows it needs, writes all of it or none, and that the other person is never touched beyond the move.
 */
@RunWith(AndroidJUnit4::class)
class TakeBackMoveTest {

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

    private suspend fun person(name: String, owes: Long = 0, currency: String = "INR"): Long {
        val id = dao.insertPerson(Person(name = name, currency = currency))
        if (owes != 0L) dao.recordEntry(Transaction(personId = id, amountMinor = owes, timestamp = 1_000, note = "seed"))
        return id
    }

    /** Entries are told apart by the millisecond, as they are when a person makes them. */
    private suspend fun entry(person: Long, amount: Long) {
        delay(3)
        dao.recordEntry(Transaction(personId = person, amountMinor = amount, note = "later"))
    }

    private suspend fun move(from: Long, to: Long, amount: Long): Transaction {
        delay(3)
        val result = repo.moveDebt(from, to, amount, youOwe = dao.getBalanceNow(from) < 0L)
        assertTrue("expected Moved, got $result", result is MoveDebtResult.Moved)
        delay(3)
        return own(from).last { it.uid == it.moveId }
    }

    private suspend fun own(person: Long) = dao.getTransactionsForPersonNow(person)
    private suspend fun half(of: Transaction, on: Long) = own(on).first { it.moveId == of.moveId }
    private suspend fun balances(vararg people: Long) = people.map { dao.getBalanceNow(it) }
    private suspend fun total() = dao.getAllTransactionsNow().sumOf { it.amountMinor }

    @Test
    fun justTheMoveFromEitherSideLeavesNewerEntriesOnBoth() = runBlocking {
        for (fromTheOtherSide in listOf(false, true)) {
            val rondu = person("Rondu", 62_400)
            val sasti = person("Sasti")
            val move = move(rondu, sasti, 10_000)
            entry(rondu, 500)
            entry(sasti, 700)
            val before = total()

            assertTrue(repo.takeBackMove(if (fromTheOtherSide) half(move, sasti) else move))

            assertEquals(listOf(62_900L, 700L), balances(rondu, sasti))
            assertEquals("the total between you and everyone stays", before, total())
            assertEquals("Move to Sasti taken back", own(rondu).last().note)
            assertEquals("Move from Rondu taken back", own(sasti).last().note)
            assertEquals(own(rondu).last().timestamp, own(sasti).last().timestamp)
        }
    }

    @Test
    fun aSecondTakeBackIsRefusedAndWritesNothing() = runBlocking {
        val rondu = person("Rondu", 62_400)
        val sasti = person("Sasti")
        val move = move(rondu, sasti, 10_000)
        assertTrue(repo.takeBackMove(move))
        val rows = dao.getAllTransactionsNow()
        assertFalse(repo.takeBackMove(move))
        assertFalse(repo.takeBackMove(half(move, sasti)))
        assertEquals(rows, dao.getAllTransactionsNow())
    }

    @Test
    fun thisAndEverythingAfterTouchesTheOtherPersonOnlyForTheMove() = runBlocking {
        val rondu = person("Rondu", 62_400)
        val sasti = person("Sasti", 300)
        val move = move(rondu, sasti, 10_000)
        entry(rondu, 500)
        entry(sasti, 700)

        repo.rollbackTo(rondu, move.timestamp)

        assertEquals(listOf(62_400L, 1_000L), balances(rondu, sasti))
        assertEquals(setOf("Reversed", "Move to Sasti taken back"), own(rondu).takeLast(2).map { it.note }.toSet())
    }

    @Test
    fun aRangeHoldingAMoveAndItsTakeBackLeavesTheOtherPersonAlone() = runBlocking {
        val rondu = person("Rondu", 62_400)
        val sasti = person("Sasti")
        val move = move(rondu, sasti, 10_000)
        repo.takeBackMove(move)
        val theirs = own(sasti)

        repo.rollbackTo(rondu, 1_000)

        assertEquals(theirs, own(sasti))
        assertEquals(listOf(0L, 0L), balances(rondu, sasti))
    }

    @Test
    fun reversingATakeBackPutsTheMoveBackOnBoth() = runBlocking {
        val rondu = person("Rondu", 62_400)
        val sasti = person("Sasti")
        repo.takeBackMove(move(rondu, sasti, 10_000))
        delay(3)

        repo.rollbackTo(sasti, own(sasti).last().timestamp)

        assertEquals(listOf(52_400L, 10_000L), balances(rondu, sasti))
        assertEquals("Move to Sasti put back", own(rondu).last().note)
        assertTrue("and it can be taken back again", repo.takeBackMove(own(rondu).last()))
    }

    @Test
    fun aDebtMovedOnIsNotFollowed() = runBlocking {
        val rondu = person("Rondu", 62_400)
        val sasti = person("Sasti")
        val kamal = person("Kamal")
        val move = move(rondu, sasti, 10_000)
        move(sasti, kamal, 10_000)
        repo.takeBackMove(move)
        assertEquals(listOf(62_400L, -10_000L, 10_000L), balances(rondu, sasti, kamal))
    }

    @Test
    fun aConvertedMoveComesBackAtTheAmountRecordedThere() = runBlocking {
        val sasti = person("Sasti", 100_000)
        val diego = person("Diego", 500, "USD")
        repo.moveDebtConverted(sasti, diego, 85_000, 921, youOwe = false)
        delay(3)
        assertTrue(repo.takeBackMove(own(diego).last()))
        assertEquals(listOf(100_000L, 500L), balances(sasti, diego))
        assertEquals(-921L, own(diego).last().amountMinor)
    }

    @Test
    fun aMovePastTheDebtComesBackWhole() = runBlocking {
        val rondu = person("Rondu", 62_400)
        val sasti = person("Sasti")
        val move = move(rondu, sasti, 100_000)
        assertEquals(listOf(-37_600L, 100_000L), balances(rondu, sasti))
        repo.takeBackMove(move)
        assertEquals(listOf(62_400L, 0L), balances(rondu, sasti))
    }

    @Test
    fun withTheOtherHistoryClearedOnlyThisSideChanges() = runBlocking {
        val rondu = person("Rondu", 62_400)
        val sasti = person("Sasti")
        val move = move(rondu, sasti, 10_000)
        repo.clearTransactions(sasti)

        assertFalse("there is no move to take back any more", repo.takeBackMove(move))
        repo.rollbackTo(rondu, move.timestamp)

        assertEquals(listOf(62_400L, 10_000L), balances(rondu, sasti))
        assertTrue("acting alone ends the link", own(rondu).all { it.moveId.isEmpty() })
    }

    @Test
    fun withTheOtherPersonDeletedOnlyThisSideChanges() = runBlocking {
        val rondu = person("Rondu", 62_400)
        val sasti = person("Sasti")
        val move = move(rondu, sasti, 10_000)
        repo.deletePerson(dao.getPersonNow(sasti)!!)
        repo.rollbackTo(rondu, move.timestamp)
        assertEquals(62_400L, dao.getBalanceNow(rondu))
        repo.deleteTransaction(move)
        assertEquals(72_400L, dao.getBalanceNow(rondu))
    }

    @Test
    fun deletingAMoveRemovesItFromBothAndRetiresBoth() = runBlocking {
        val rondu = person("Rondu", 62_400)
        val sasti = person("Sasti", 300)
        val move = move(rondu, sasti, 10_000)
        val theirs = half(move, sasti)
        repo.takeBackMove(move)
        repo.deleteTransaction(theirs)
        assertEquals(listOf("seed"), own(rondu).map { it.note })
        assertEquals(listOf("seed"), own(sasti).map { it.note })
        assertTrue(dao.getRetiredUidsNow(rondu).any { it.uid == move.uid && it.reason == RETIRED_DELETED })
        assertTrue(dao.getRetiredUidsNow(sasti).any { it.uid == theirs.uid && it.reason == RETIRED_DELETED })
    }

    @Test
    fun deletingATakeBackMakesTheMoveCountAgain() = runBlocking {
        val rondu = person("Rondu", 62_400)
        val sasti = person("Sasti")
        repo.takeBackMove(move(rondu, sasti, 10_000))
        repo.deleteTransaction(own(rondu).last())
        assertEquals(listOf(52_400L, 10_000L), balances(rondu, sasti))
        assertEquals(1, own(sasti).size)
    }

    @Test
    fun onlyTheNoteOfAMoveChanges() = runBlocking {
        val rondu = person("Rondu", 62_400)
        val sasti = person("Sasti")
        val move = move(rondu, sasti, 10_000)
        repo.editTransaction(move.copy(amountMinor = -1, note = "Cab", moveId = ""))
        val stored = own(rondu).last()
        assertEquals(Triple(-10_000L, "Cab", move.moveId), Triple(stored.amountMinor, stored.note, stored.moveId))
        assertTrue("and it can still be taken back", repo.takeBackMove(stored))

        // With the other half gone it is an entry like any other, and its amount can change.
        val alone = move(rondu, sasti, 2_000)
        repo.clearTransactions(sasti)
        repo.editTransaction(alone.copy(amountMinor = -3_000))
        val edited = own(rondu).last()
        assertEquals(-3_000L to "", edited.amountMinor to edited.moveId)
    }

    /** The other half comes back from a backup after this side was reversed alone. It must stay out of it. */
    @Test
    fun aHalfRestoredAfterThisSideActedAloneStaysUnlinked() = runBlocking {
        dao.ensureSelf()
        val backups = BackupRepository(db, dao, db.groupDao())
        val rondu = person("Rondu", 62_400)
        val sasti = person("Sasti")
        val move = move(rondu, sasti, 10_000)
        val backup = backups.snapshot()

        repo.deletePerson(dao.getPersonNow(sasti)!!)
        repo.rollbackTo(rondu, move.timestamp)
        backups.apply(backups.plan(backup, RestoreMode.Merge))

        val sastiAgain = dao.getPersonsWithBalancesNow().single { it.name == "Sasti" }
        assertEquals("her half is back", 10_000L, sastiAgain.balanceMinor)
        assertTrue(dao.getLinkedEntries().first().isEmpty())
        repo.rollbackTo(sastiAgain.id, own(sastiAgain.id).last().timestamp)
        assertEquals("and reversing it leaves Rondu alone", 62_400L, dao.getBalanceNow(rondu))
    }
}
