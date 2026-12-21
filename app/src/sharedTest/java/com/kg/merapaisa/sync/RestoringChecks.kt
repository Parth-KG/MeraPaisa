package com.kg.merapaisa.sync

import com.kg.merapaisa.data.BackupResult
import com.kg.merapaisa.data.BackupSnapshot
import com.kg.merapaisa.data.Expense
import com.kg.merapaisa.data.Group
import com.kg.merapaisa.data.GroupMember
import com.kg.merapaisa.data.MoveLine
import com.kg.merapaisa.data.RestoreMode
import com.kg.merapaisa.data.SharePayload
import com.kg.merapaisa.data.SharedEntry
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.data.decodeBackup
import com.kg.merapaisa.data.evenShares
import com.kg.merapaisa.data.newEntryUid
import com.kg.merapaisa.sync.relay.FakeRelay
import com.kg.merapaisa.sync.relay.PretendNetwork
import com.kg.merapaisa.sync.rules.By
import com.kg.merapaisa.sync.rules.Compared
import com.kg.merapaisa.sync.rules.Refusal
import com.kg.merapaisa.sync.rules.Stage
import com.kg.merapaisa.sync.wire.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Saving a backup, and restoring one, on a phone that is connected with somebody. */
abstract class RestoringChecks {

    protected val network = PretendNetwork(FakeRelay(System.currentTimeMillis()))

    abstract fun handset(name: String): Handset

    private val you by lazy { handset("Parth") }
    private val rondu by lazy { handset("Rondu") }
    private var ronduHere = 0L
    private var youThere = 0L

    private fun connected(): String {
        ronduHere = you.add("Rondu")
        youThere = rondu.add("Parth")
        return connect(you, ronduHere, rondu, youThere, network).also { everyoneCatchesUp(you, rondu) }
    }

    private fun Handset.saves(): String = home.run { backups.exportJson(network.relay.now, "4.0.0") }

    private fun Handset.restores(file: String, mode: RestoreMode, asItWas: (BackupSnapshot) -> BackupSnapshot = { it }): List<String> = home.run {
        backups.apply(backups.plan(asItWas((decodeBackup(file) as BackupResult.Ok).snapshot), mode))
    }

    private fun Handset.deletes(personId: Long, note: String) = home.run {
        home.ledger.deleteTransaction(home.people.getTransactionsForPersonNow(personId).single { it.note == note })
    }

    private fun Handset.disputes(personId: Long, note: String) = home.run {
        home.gate.dispute(personId, side(personId).shown.entries.values.single { it.counting?.note == note }.uid, whole = true)
    }.also { assertEquals(Outcome.Done, it) }

    private fun Handset.withdraws(personId: Long) = home.run { home.gate.withdraw(personId, side(personId).shown.entries.values.single { it.open }.uid) }
        .also { assertEquals(Outcome.Done, it) }

    private fun Handset.notes(personId: Long) = home.run { home.people.getTransactionsForPersonNow(personId) }.map { it.note }.sorted()

    private fun bothAgree(minor: Long) {
        assertEquals("on yours", minor, you.balance(ronduHere))
        assertEquals("on Rondu's", -minor, rondu.balance(youThere))
        assertEquals(listOf(Stage.Active, Stage.Active), listOf(you.side(ronduHere).stage, rondu.side(youThere).stage))
        assertFalse(you.side(ronduHere).wantsCompare || rondu.side(youThere).wantsCompare)
    }

    /** Someone else with the same ids as before, in a file that was written on another phone. */
    private fun BackupSnapshot.elsewhere(by: Long = 1_000) = copy(
        persons = persons.map { it.copy(id = it.id + by) },
        transactions = transactions.map { it.copy(personId = it.personId + by) },
        groups = groups.map { it.copy(id = it.id + by) },
        groupMembers = groupMembers.map { GroupMember(it.groupId + by, it.personId + by) },
        expenses = expenses.map { it.copy(id = it.id + by, groupId = it.groupId + by, paidByPersonId = it.paidByPersonId + by) },
        expenseShares = expenseShares.map { it.copy(expenseId = it.expenseId + by, personId = it.personId + by) },
        retiredUids = retiredUids.map { it.copy(personId = it.personId + by) }
    )

    // --- Replace ---------------------------------------------------------------------------------

    @Test
    fun afterAReplaceThePhonesCompareAndWhatOnlyTheOtherHasComesBack() {
        connected()
        you.records(ronduHere, 500, "Lunch")
        everyoneCatchesUp(you, rondu)
        val file = you.saves()
        you.records(ronduHere, 300, "Cab")
        rondu.records(youThere, -50, "Tea")
        everyoneCatchesUp(you, rondu)
        bothAgree(850)

        assertEquals(emptyList<String>(), you.restores(file, RestoreMode.Replace))
        assertEquals("what is in the file, and nothing else", 500, you.balance(ronduHere))
        assertTrue(you.side(ronduHere).comparing)
        everyoneCatchesUp(you, rondu)
        bothAgree(850)
        assertEquals(Compared(theirs = 2), you.side(ronduHere).compared)
    }

    @Test
    fun whatOnlyTheFileHasCountsOnTheOtherPhoneToo() {
        val before = you.add("Rondu")
        you.records(before, 300, "Cab")
        val file = you.saves()
        you.deletes(before, "Cab")
        ronduHere = before
        youThere = rondu.add("Parth")
        connect(you, ronduHere, rondu, youThere, network)
        everyoneCatchesUp(you, rondu)
        you.records(ronduHere, 500, "Lunch")
        everyoneCatchesUp(you, rondu)
        bothAgree(500)
        you.restores(file, RestoreMode.Replace)
        everyoneCatchesUp(you, rondu)
        bothAgree(800)
        assertEquals(Compared(theirs = 1, mine = 1), rondu.side(youThere).compared)
    }

    @Test
    fun whatTheOtherPersonDeletedStaysDeletedWhateverAFileSays() {
        connected()
        you.records(ronduHere, 500, "Lunch")
        you.records(ronduHere, 300, "Cab")
        everyoneCatchesUp(you, rondu)
        val file = you.saves()
        rondu.deletes(youThere, "Cab")
        everyoneCatchesUp(rondu, you)
        you.restores(file, RestoreMode.Replace)
        everyoneCatchesUp(you, rondu)
        bothAgree(500)
        assertEquals(Compared(gone = 1), you.side(ronduHere).compared)
    }

    @Test
    fun aFileFromBeforeThereWereLastingIdsFindsThemByTheirEntries() {
        connected()
        you.add("Rondu")
        you.records(ronduHere, 500, "Lunch")
        everyoneCatchesUp(you, rondu)
        val alone = you.restores(you.saves(), RestoreMode.Replace) { file ->
            file.elsewhere().let { it.copy(persons = it.persons.map { person -> person.copy(uid = newEntryUid()) }) }
        }
        assertEquals(emptyList<String>(), alone)
        ronduHere += 1_000
        assertEquals("and not the other one of that name", ronduHere, you.home.load().sides.values.single().personId)
        everyoneCatchesUp(you, rondu)
        bothAgree(500)
    }

    @Test
    fun withNobodyInTheFileAConnectionWaitsUntilYouSayWhoTheyAre() {
        you.add("Friend")
        val file = you.saves()
        val channel = connected()
        you.records(ronduHere, 500, "Lunch")
        everyoneCatchesUp(you, rondu)

        assertEquals(listOf("Rondu"), you.restores(file, RestoreMode.Replace))
        val before = you.home.load().sides.getValue(channel).cursor
        rondu.records(youThere, -50, "Tea")
        everyoneCatchesUp(rondu, you)
        assertEquals("nothing is fetched that nobody here could have", before, you.home.load().sides.getValue(channel).cursor)
        assertEquals(Stage.Active, you.home.load().sides.getValue(channel).stage)
        assertEquals("nor is it over for Rondu", Stage.Active, rondu.side(youThere).stage)
        assertTrue(you.keys.hasKeys())

        val dollars = you.add("Rondu", currency = "USD")
        ronduHere = you.add("Rondu")
        fun links(personId: Long) = you.home.run { you.restoring.link(channel, personId) }
        assertFalse("kept in another currency", links(dollars))
        assertTrue(links(ronduHere))
        assertFalse("only once", links(you.add("Someone")))
        everyoneCatchesUp(you, rondu)
        bothAgree(550)
    }

    @Test
    fun aConnectionWithNobodyInTheFileCanBeRemovedWithoutSayingWhoTheyAre() {
        val file = you.saves()
        val channel = connected()
        you.records(ronduHere, 500, "Lunch")
        everyoneCatchesUp(you, rondu)
        rondu.disputes(youThere, "Lunch")
        everyoneCatchesUp(rondu, you)
        assertEquals(listOf("Rondu"), you.restores(file, RestoreMode.Replace))
        rondu.records(youThere, -50, "Tea")
        you.home.run { you.restoring.remove(channel) }
        everyoneCatchesUp(rondu, you)
        assertNull("nothing of it is left here", you.home.load().sides[channel])
        assertTrue("and Rondu is told", rondu.side(youThere).endUnread)
    }

    @Test
    fun someoneKeptInAnotherCurrencyInTheFileIsntThem() {
        connected()
        you.records(ronduHere, 500, "Lunch")
        everyoneCatchesUp(you, rondu)
        val alone = you.restores(you.saves(), RestoreMode.Replace) { file -> file.copy(persons = file.persons.map { it.copy(currency = "USD") }) }
        assertEquals(listOf("Rondu"), alone)
    }

    @Test
    fun aConnectionThatIsOverAndHasNobodyLeftIsForgotten() {
        you.add("Friend")
        val file = you.saves()
        val channel = connected()
        you.records(ronduHere, 500, "Lunch")
        everyoneCatchesUp(you, rondu)
        rondu.disputes(youThere, "Lunch")
        rondu.home.run { rondu.home.gate.remove(youThere) }
        everyoneCatchesUp(rondu, you)
        assertTrue(you.side(ronduHere).endUnread)
        assertEquals("there is nothing to say who it is for", emptyList<String>(), you.restores(file, RestoreMode.Replace))
        assertNull(you.home.load().sides[channel])
    }

    // --- Disputed entries ------------------------------------------------------------------------

    @Test
    fun noFileBringsBackWhatIsDisputed() {
        connected()
        you.records(ronduHere, 500, "Lunch")
        you.records(ronduHere, 300, "Cab")
        everyoneCatchesUp(you, rondu)
        val file = you.saves()
        rondu.disputes(youThere, "Cab")
        everyoneCatchesUp(rondu, you)
        assertEquals(500, you.balance(ronduHere))
        assertEquals(1, you.home.run { you.backups.disputedCount() })
        assertEquals("a backup has what counts", false, "Cab" in you.saves())

        for (mode in listOf(RestoreMode.Merge, RestoreMode.Replace)) {
            you.restores(file, mode)
            assertEquals("$mode", listOf("Lunch"), you.notes(ronduHere))
            everyoneCatchesUp(you, rondu)
            bothAgree(500)
            assertTrue("$mode", you.side(ronduHere).shown.entries.values.single { it.open }.fixer == By.Me)
        }
        // A CSV knows no uids, so there it is told by what it says.
        you.restores(file, RestoreMode.Merge) { csv -> csv.transactions.map { it.copy(uid = newEntryUid()) }.let { csv.copy(transactions = it, mintedUids = it.map { one -> one.uid }.toSet()) } }
        assertEquals(listOf("Lunch"), you.notes(ronduHere))
        you.withdraws(ronduHere)
        everyoneCatchesUp(you, rondu)
        bothAgree(500)
        assertEquals(0, you.home.run { you.backups.disputedCount() })
    }

    @Test
    fun theOtherHalfOfADisputedMoveStaysOutAndComesBackWithIt() {
        connected()
        val friend = you.add("Friend")
        you.records(ronduHere, 500, "Lunch")
        you.home.run { you.home.ledger.moveDebt(ronduHere, friend, 500, youOwe = false) }
        everyoneCatchesUp(you, rondu)
        val file = you.saves()
        assertEquals(0L to 500L, you.balance(ronduHere) to you.balance(friend))
        val half = rondu.side(youThere).shown.entries.values.single { it.kind == Kind.Move }.uid
        rondu.home.run { rondu.home.gate.dispute(youThere, half, whole = true) }
        everyoneCatchesUp(rondu, you)
        assertEquals(500L to 0L, you.balance(ronduHere) to you.balance(friend))

        for (mode in listOf(RestoreMode.Merge, RestoreMode.Replace)) {
            you.restores(file, mode)
            assertEquals("$mode", 500L to 0L, you.balance(ronduHere) to you.balance(friend))
            everyoneCatchesUp(you, rondu)
            assertEquals("$mode", 500L to 0L, you.balance(ronduHere) to you.balance(friend))
        }
        // A file saved while it was disputed hasn't got either half of it. The friend has another id in this one.
        you.restores(you.saves(), RestoreMode.Replace) { it.elsewhere() }
        ronduHere += 1_000
        everyoneCatchesUp(you, rondu)
        rondu.home.run { rondu.home.gate.accept(youThere, half) }
        everyoneCatchesUp(rondu, you)
        assertEquals(0L to 500L, you.balance(ronduHere) to you.balance(friend + 1_000))
        assertEquals(0, rondu.balance(youThere))
    }

    @Test
    fun thePaymentInAGroupIsTakenBackWithItsEntryInTheRestoredGroupToo() {
        connected()
        val goa = you.home.run {
            val self = you.home.people.ensureSelf().id
            you.home.groups.insertGroup(Group(name = "Goa", createdAt = 7)).also { goa ->
                you.home.groups.addMembers(listOf(GroupMember(goa, self), GroupMember(goa, ronduHere)))
                val hotel = Expense(groupId = goa, description = "Hotel", amountMinor = 1_000, paidByPersonId = self, timestamp = network.relay.now)
                you.home.groups.recordExpense(hotel, evenShares(1_000, listOf(self, ronduHere)))
            }
        }
        you.home.run { you.home.trips.moveToLedger(goa, "Goa", listOf(MoveLine(ronduHere, 500, 500))) }
        everyoneCatchesUp(you, rondu)
        fun payments(group: Long) = you.home.run { you.home.groups.expensesNow(group) }.count { it.isSettlement }
        assertEquals(1, payments(goa))
        you.restores(you.saves(), RestoreMode.Replace) { it.elsewhere() }
        ronduHere += 1_000
        everyoneCatchesUp(you, rondu)
        bothAgree(500)
        val entry = rondu.side(youThere).shown.entries.keys.single()
        rondu.home.run { rondu.home.gate.dispute(youThere, entry, whole = true) }
        everyoneCatchesUp(rondu, you)
        assertEquals(1, payments(goa + 1_000))
        you.withdraws(ronduHere)
        assertEquals("the debt is back where it came from", 0, payments(goa + 1_000))
        // Rondu had accepted it before that reached anyone. So it counts, and the group is paid.
        rondu.home.run { rondu.home.gate.accept(youThere, entry) }
        everyoneCatchesUp(rondu, you)
        bothAgree(500)
        assertEquals(1, payments(goa + 1_000))
    }

    // --- Merge -----------------------------------------------------------------------------------

    @Test
    fun whatAMergeBringsGoesToTheOtherPhoneAndTwiceIsOnce() {
        connected()
        you.records(ronduHere, 500, "Lunch")
        you.records(ronduHere, 300, "Cab")
        everyoneCatchesUp(you, rondu)
        val file = you.saves()
        you.deletes(ronduHere, "Cab")
        everyoneCatchesUp(you, rondu)
        repeat(2) {
            you.restores(file, RestoreMode.Merge)
            assertEquals(listOf("Cab", "Lunch"), you.notes(ronduHere))
        }
        everyoneCatchesUp(you, rondu)
        you.restores(file, RestoreMode.Merge)
        assertEquals(listOf("Cab", "Lunch"), you.notes(ronduHere))
        bothAgree(800)
    }

    @Test
    fun aMergeBeforeTheDeleteWasHeardOfLeavesOneOnBoth() {
        connected()
        you.records(ronduHere, 300, "Cab")
        everyoneCatchesUp(you, rondu)
        val file = you.saves()
        you.deletes(ronduHere, "Cab")
        you.restores(file, RestoreMode.Merge)
        everyoneCatchesUp(you, rondu)
        // The one that came back is another entry, which goes over after the delete has.
        bothAgree(300)
        assertEquals(Compared(theirs = 1), rondu.side(youThere).compared)
    }

    @Test
    fun whatAMergeBringsWhileThePhonesCompareGoesToTheOtherPhoneToo() {
        connected()
        you.records(ronduHere, 200, "Lunch")
        everyoneCatchesUp(you, rondu)
        rondu.records(youThere, -600, "Cab")
        everyoneCatchesUp(you, rondu)
        val file = rondu.saves()
        rondu.deletes(youThere, "Cab")
        everyoneCatchesUp(rondu, you)
        bothAgree(200)
        // You ask to compare again, and Rondu's phone has sent what it has before his Merge brings Cab back.
        assertEquals(Outcome.Done, you.home.run { you.home.gate.compare(ronduHere) })
        you.turn()
        rondu.turn()
        assertTrue(rondu.side(youThere).comparing)
        rondu.restores(file, RestoreMode.Merge)
        assertEquals(listOf("Cab", "Lunch"), rondu.notes(youThere))
        everyoneCatchesUp(you, rondu)
        bothAgree(800)
    }

    @Test
    fun whatArrivedWhileThePreviewWasOnScreenIsLeftAsItIs() {
        connected()
        you.records(ronduHere, 500, "Lunch")
        everyoneCatchesUp(you, rondu)
        val older = (decodeBackup(you.saves()) as BackupResult.Ok).snapshot
        rondu.records(youThere, -50, "Tea")
        rondu.turn()
        val tea = rondu.side(youThere).rows.values.single { it.note == "Tea" }
        val file = older.copy(transactions = older.transactions + listOf(tea.uid to "Tea", newEntryUid() to "Bus").mapIndexed { i, (uid, note) ->
            Transaction(id = 900 + i, personId = ronduHere, amountMinor = 50, note = note, timestamp = tea.timestamp, uid = uid, fromShare = note == "Tea")
        })
        val plan = you.home.run { you.backups.plan(file, RestoreMode.Merge) }
        assertEquals(listOf("Tea", "Bus"), plan.transactions.map { it.note })
        you.turn()
        you.home.run { you.backups.apply(plan) }
        assertEquals(listOf("Bus", "Lunch", "Tea"), you.notes(ronduHere))
        everyoneCatchesUp(you, rondu)
        assertEquals(listOf("Bus", "Lunch", "Tea"), rondu.notes(youThere))
    }

    @Test
    fun withNobodyConnectedItIsWhatItWas() {
        val friend = you.add("Friend")
        you.records(friend, 500, "Lunch")
        val file = you.saves()
        you.deletes(friend, "Lunch")
        you.restores(file, RestoreMode.Merge)
        assertEquals(500, you.balance(friend))
        you.records(friend, 70, "Tea")
        assertEquals(emptyList<String>(), you.restores(file, RestoreMode.Replace))
        assertEquals(500, you.balance(friend))
        assertEquals(emptyList<String>(), network.asked)
    }

    // --- Update links ----------------------------------------------------------------------------

    @Test
    fun anUpdateLinkIsntRecordedOnSomeoneConnected() {
        connected()
        val friend = you.add("Friend")
        val link = SharePayload("link-1", "Rondu", "INR", listOf(SharedEntry(network.relay.now, -500, "Lunch", newEntryUid())))
        assertEquals(mapOf(ronduHere to Refusal.NotWhileConnected), you.home.run { you.home.ledger.tied() })
        assertNull(you.home.run { you.home.ledger.importPayload(ronduHere, link, network.relay.now) })
        assertEquals(Outcome.Refused(ronduHere, Refusal.NotWhileConnected), you.home.told)
        assertEquals(0L to 0L, you.balance(ronduHere) to you.balance(friend))
    }
}
