package com.kg.merapaisa.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The lasting ids of people, groups and expenses (v4.0.0): in a backup and nowhere else, carried by
 * Merge without ever deciding who is who.
 */
class LastingIdsTest {

    private val you = Person(id = 1, name = "You", isSelf = true, sortOrder = -1, uid = "you")
    private val asha = Person(id = 2, name = "Asha", currency = "INR", uid = "asha")
    private val goa = Group(id = 5, name = "Goa", createdAt = 100, uid = "goa")
    private val fuel = Expense(id = 9, groupId = 5, description = "Fuel", amountMinor = 100, paidByPersonId = 2, timestamp = 200, uid = "fuel")

    private fun snap(
        persons: List<Person> = listOf(you, asha),
        transactions: List<Transaction> = emptyList(),
        groups: List<Group> = listOf(goa),
        expenses: List<Expense> = listOf(fuel)
    ) = BackupSnapshot(
        persons = persons, transactions = transactions, groups = groups,
        groupMembers = groups.flatMap { g -> persons.map { GroupMember(g.id, it.id) } }, expenses = expenses,
        expenseShares = expenses.map { ExpenseShare(it.id, 1, it.amountMinor) }, appliedPayloads = emptyList()
    )

    private val empty = snap(persons = listOf(you), groups = emptyList(), expenses = emptyList())
    private fun merge(here: BackupSnapshot, file: BackupSnapshot) = planRestore(here, file, RestoreMode.Merge, 1)
    private fun read(text: String) = (decodeBackup(text) as BackupResult.Ok).snapshot

    @Test
    fun `a backup carries them and reads them back`() {
        assertEquals(snap(), read(encodeBackup(snap(), 1, "4.0.0")))
        val replaced = planRestore(empty, snap(), RestoreMode.Replace, 1)
        assertEquals(listOf("you", "asha"), replaced.persons.map { it.uid })
        assertEquals(listOf("goa"), replaced.groups.map { it.uid })
        assertEquals(listOf("fuel"), replaced.expenses.map { it.uid })
    }

    @Test
    fun `a backup from before them still restores, with an id of its own for each`() {
        val old = encodeBackup(snap(), 1, "3.9.1").replace(Regex(",\\s*\"uid\": \"(you|asha|goa|fuel)\""), "")
        assertFalse(old.contains("\"uid\""))
        val read = read(old)
        val uids = read.persons.map { it.uid } + read.groups.map { it.uid } + read.expenses.map { it.uid }
        assertEquals(4, uids.toSet().size)
        assertTrue(uids.all { it.length == 16 })
        assertEquals(snap().persons.map { it.copy(uid = "") }, read.persons.map { it.copy(uid = "") })
    }

    @Test
    fun `an empty one in a damaged file is replaced`() {
        val text = encodeBackup(snap(), 1, "4.0.0").replace("\"uid\": \"asha\"", "\"uid\": \"\"")
        assertEquals(16, read(text).persons.last().uid.length)
    }

    @Test
    fun `Merge brings them with what it adds`() {
        val plan = merge(empty, snap())
        assertEquals(listOf("asha"), plan.persons.map { it.uid })
        assertEquals(listOf("goa"), plan.groups.map { it.uid })
        assertEquals(listOf("fuel"), plan.expenses.map { it.uid })
    }

    @Test
    fun `the same people under other ids are still the same people`() {
        val copied = snap(
            persons = listOf(you.copy(uid = "you2"), asha.copy(uid = "asha2")),
            groups = listOf(goa.copy(uid = "goa2")),
            expenses = listOf(fuel.copy(uid = "fuel2"))
        )
        assertTrue(merge(snap(), copied).changesNothing)
    }

    @Test
    fun `the same id on someone else does not make them the same person`() {
        val bilal = Person(id = 2, name = "Bilal", currency = "INR", uid = "asha")
        val plan = merge(snap(groups = emptyList(), expenses = emptyList()), empty.copy(persons = listOf(you, bilal)))
        assertEquals(listOf("Bilal"), plan.persons.map { it.name })
        assertNotEquals("an id leads to one person", "asha", plan.persons.single().uid)
    }

    @Test
    fun `two people with one id in a damaged file come in apart`() {
        val file = empty.copy(persons = listOf(you, asha, Person(id = 3, name = "Bilal", uid = "asha")))
        assertEquals(2, merge(empty, file).persons.map { it.uid }.toSet().size)
    }

    @Test
    fun `nothing that leaves the phone for someone else carries them`() {
        assertTrue(SharePayload::class.java.declaredFields.none { "person" in it.name.lowercase() && "uid" in it.name.lowercase() })
        val balance = PersonWithBalance(asha.copy(uid = "uidmarker"), 100)
        val entries = listOf(Transaction(personId = 2, amountMinor = 100, timestamp = 1))
        assertFalse(buildLedgerCsv(listOf(PersonLedger(balance, entries))).contains("uidmarker"))
        assertFalse(buildPersonSummary(balance, entries).contains("uidmarker"))
    }
}
