package com.kg.merapaisa.sync

import com.kg.merapaisa.data.Group
import com.kg.merapaisa.data.GroupMember
import com.kg.merapaisa.data.MoveLine
import com.kg.merapaisa.data.Person
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.repository.GroupRepository
import com.kg.merapaisa.repository.PersonRepository
import com.kg.merapaisa.sync.rules.Phone
import com.kg.merapaisa.sync.rules.Surroundings
import com.kg.merapaisa.sync.store.Book
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The gate over a ledger in memory. */
class GateTest : GateChecks() {
    override fun home(around: Surroundings) = memoryHome(around)

    /** Later than the app's own clock, which a ledger in memory is never behind. */
    override val today = 2_000_000_000_000L
}

/** The gate on a phone that is connected with nobody, which is every phone until its owner connects one. */
class NobodyConnectedTest {

    /** Fails if anything about connections is so much as read. */
    private class NobodyYet : Book {
        var asked = 0
        override suspend fun <T> transaction(step: suspend () -> T): T = step()
        override suspend fun hasAnyone(): Boolean = false.also { asked++ }
        override suspend fun load(): Phone = error("there is nobody to load")
        override suspend fun save(before: Phone, after: Phone) = error("there is nobody to save")
        override suspend fun forgetFinished() = error("there is nobody to forget")
    }

    private class Ledger(val rows: MemoryLedger, val people: PersonRepository, val groups: GroupRepository)

    @Test
    fun `with nobody connected the app writes what it always did, and reads nothing about connections`() {
        val before = MemoryLedger().let { Ledger(it, PersonRepository(it), GroupRepository(it.groups, it)) }
        val nobody = NobodyYet()
        var told = 0
        val after = MemoryLedger().let { rows ->
            val gate = Gate(rows, rows.groups, nobody) { told++ }
            Ledger(rows, PersonRepository(rows, gate = gate), GroupRepository(rows.groups, rows, gate = gate))
        }
        val script = listOf<suspend Ledger.() -> Any?>(
            { listOf(RONDU to "Rondu", SASTI to "Sasti", FRIEND to "Friend", SELF to "You").map { (id, name) -> people.addPerson(Person(id = id, name = name, isSelf = id == SELF)) } },
            { people.recordEntries(listOf(typed(RONDU, 500), typed(SASTI, 200), typed(FRIEND, -100))) },
            { people.recordAmount(RONDU, 120, "Auto") },
            { people.editTransaction(last(RONDU).copy(amountMinor = 90, note = "Cab")) },
            { people.moveDebt(RONDU, SASTI, 300, youOwe = false, note = "Ok") },
            { people.moveDebt(RONDU, SASTI, 300, youOwe = true) },
            { people.takeBackMove(last(SASTI)) },
            { people.takeBackMove(last(SASTI)) },
            { people.rollbackTo(SASTI, last(SASTI).timestamp) },
            { people.deleteTransaction(last(SASTI)) },
            { people.settle(RONDU) },
            { people.recordEntries(listOf(typed(FRIEND, 800))); people.recordEntries(listOf(typed(FRIEND, -700).copy(paidByUpi = true))) },
            { people.clearTransactions(SASTI) },
            { people.updatePerson(rows.getPersonNow(SASTI)!!.copy(name = "Sasti K", currency = "USD")) },
            { people.convertCurrency(FRIEND, "USD", 0.01, "INR") },
            { groups.run { rows.groups.insertGroup(Group(id = GOA, name = "Goa")) } },
            { rows.groups.addMembers(listOf(RONDU, SELF).map { GroupMember(GOA, it) }) },
            { groups.addExpense(GOA, "Hotel", 300, SELF, listOf(RONDU, SELF)) },
            { groups.moveToLedger(GOA, "Goa", listOf(MoveLine(RONDU, 150, 150)))?.entryUids?.size },
            { groups.moveToLedger(GOA, "Goa", listOf(MoveLine(RONDU, 150, 150))) },
            { people.deletePerson(rows.getPersonNow(RONDU)!!) }
        )
        script.forEachIndexed { i, act ->
            val was = before.rows.now
            assertEquals("step $i answers alike", AtOnce.run { before.act() }, AtOnce.run { after.act() })
            assertEquals("step $i writes alike", before.told(), after.told())
            assertTrue("step $i did something, or was refused", i in REFUSED || was != before.rows.now)
        }
        assertEquals("nobody is told of anything", 0, told)
        assertTrue("every write asked whether there is anyone", nobody.asked >= 18)
    }

    private suspend fun Ledger.last(person: Long) = rows.getTransactionsForPersonNow(person).last()

    /** The tables, without the names and times the app makes up as it goes. */
    private fun Ledger.told(): List<Any> = rows.now.let { t ->
        listOf(
            t.persons.values.map { listOf(it.id, it.name, it.currency, it.lastSharedAt) },
            t.entries.values.sortedBy { it.id }.map { listOf(it.id, it.personId, it.amountMinor, it.note, it.fromShare, it.paidByUpi, it.moveId.isEmpty()) },
            t.retired.values.groupingBy { it.personId to it.reason }.eachCount(),
            t.expenses.values.map { listOf(it.id, it.amountMinor, it.paidByPersonId, it.isSettlement, it.description) },
            t.shares.values.map { listOf(it.expenseId, it.personId, it.shareMinor) }
        )
    }

    /** Typed years ago, so that what the app writes now comes after it. */
    private fun typed(person: Long, amount: Long, note: String = "Lunch") =
        Transaction(personId = person, amountMinor = amount, timestamp = 1_700_000_000_000L, note = note)

    private companion object {
        const val RONDU = 1L
        const val SASTI = 2L
        const val FRIEND = 3L
        const val SELF = 9L
        const val GOA = 5L

        /** Steps of the script that write nothing, and are there for that. */
        val REFUSED = setOf(5, 7, 19)
    }
}
