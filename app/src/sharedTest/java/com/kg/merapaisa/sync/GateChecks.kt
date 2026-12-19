package com.kg.merapaisa.sync

import com.kg.merapaisa.data.Expense
import com.kg.merapaisa.data.Group
import com.kg.merapaisa.data.GroupMember
import com.kg.merapaisa.data.MoveDebtResult
import com.kg.merapaisa.data.MoveLine
import com.kg.merapaisa.data.MoveReceipt
import com.kg.merapaisa.data.Person
import com.kg.merapaisa.data.RETIRED_DELETED
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.data.evenShares
import com.kg.merapaisa.repository.PersonRepository
import com.kg.merapaisa.sync.rules.Arrived
import com.kg.merapaisa.sync.rules.Change
import com.kg.merapaisa.sync.rules.ChangeState
import com.kg.merapaisa.sync.rules.Mark
import com.kg.merapaisa.sync.rules.Phone
import com.kg.merapaisa.sync.rules.Refusal
import com.kg.merapaisa.sync.rules.Row
import com.kg.merapaisa.sync.rules.Shared
import com.kg.merapaisa.sync.rules.Side
import com.kg.merapaisa.sync.rules.Stage
import com.kg.merapaisa.sync.rules.Surroundings
import com.kg.merapaisa.sync.rules.keepLeftWaiting
import com.kg.merapaisa.sync.rules.leftWaiting
import com.kg.merapaisa.sync.rules.receive
import com.kg.merapaisa.sync.rules.remove
import com.kg.merapaisa.sync.rules.sayTheSame
import com.kg.merapaisa.sync.rules.stamped
import com.kg.merapaisa.sync.wire.Cover
import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.Line
import com.kg.merapaisa.sync.wire.Message
import com.kg.merapaisa.sync.wire.Op
import com.kg.merapaisa.sync.wire.What
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Every way the app writes to a ledger, for someone connected: what counts at once, and what waits.
 *
 * This is one phone. Rondu and Sasti are connected with it and the friend isn't, and what their phones
 * would send is written out here. It runs over a ledger in memory, and over the real database on a device.
 */
abstract class GateChecks {

    abstract fun home(around: Surroundings): Home

    /** Today, so that what the app itself writes comes after what was there. */
    open val today: Long = System.currentTimeMillis()

    private var made = 0
    private var clock = 0L
    private val around = object : Surroundings {
        override val now get() = clock
        override fun newId() = "c${++made}"
        override fun newUid() = "u${++made}"
    }

    private lateinit var home: Home

    @Before
    fun everyoneIsInTheLedger() {
        clock = today
        home = home(around)
        home.run {
            listOf(RONDU to "Rondu", SASTI to "Sasti", FRIEND to "Friend", SELF to "You").forEach { (id, name) ->
                home.people.insertPerson(Person(id = id, name = name, isSelf = id == SELF))
            }
        }
    }

    // --- The other phones ------------------------------------------------------------------------

    private val channels = mapOf(RONDU to "r", SASTI to "s")
    private val theirCount = HashMap<Long, Long>()

    /** Connected, with [both] on both phones and [here] on this one alone, which they declined. */
    private fun connect(person: Long, both: List<Row> = emptyList(), here: List<Row> = emptyList()) {
        val channel = channels.getValue(person)
        home.connect(Side(channel, person, inviter = true, rows = (both + here).associateBy { it.uid }))
        step { phone ->
            phone.with(
                phone.sides.getValue(channel).copy(
                    stage = Stage.Active,
                    entries = both.associate { it.uid to Shared(it.uid, it.uid, 1, it.amountMinor, it.note, it.kind, hub = false) },
                    marks = here.associate { it.uid to Mark.Kept }
                )
            )
        }
    }

    private fun Phone.with(side: Side) = copy(sides = sides + (side.channelId to side))

    private fun step(rule: (Phone) -> Phone) = home.run {
        home.book.transaction {
            val before = home.book.load()
            home.book.save(before, rule(before))
        }
    }

    /** The relay takes what this phone has to say, in order. */
    private fun send(person: Long) {
        val channel = channels.getValue(person)
        step { it.with(it.sides.getValue(channel).stamped()) }
        side(person).outbox.forEach { out -> arrives(channel, Arrived.Own(out.envelopeId)) }
    }

    private fun arrives(channel: String, what: Arrived) =
        step { it.receive(channel, it.sides.getValue(channel).cursor + 1, what, around) }

    private fun theySayOnly(person: Long, op: Op) {
        val number = (theirCount[person] ?: 0) + 1
        theirCount[person] = number
        arrives(channels.getValue(person), Arrived.Theirs(Message(number, null, op)))
    }

    private fun theySay(person: Long, op: Op) {
        theySayOnly(person, op)
        channels.keys.filter { channels.getValue(it) in home.load().sides }.forEach { if (side(it).outbox.isNotEmpty()) send(it) }
    }

    private fun sayYes(person: Long) {
        send(person)
        theySay(person, Op.Answer(yes = waiting(person).map { it.id }))
    }

    private fun sayNo(person: Long) {
        send(person)
        theySay(person, Op.Answer(no = waiting(person).map { it.id }))
    }

    private fun side(person: Long): Side = home.load().sides.getValue(channels.getValue(person))
    private fun waiting(person: Long): List<Change> = side(person).changes.values.filter { it.open }
    private fun onlyChange(person: Long): Change = waiting(person).single()

    // --- The ledger ------------------------------------------------------------------------------

    private fun entries(person: Long): List<Transaction> = home.run { home.people.getTransactionsForPersonNow(person) }
    private fun balance(person: Long): Long = entries(person).sumOf { it.amountMinor }
    private fun balances() = listOf(RONDU, SASTI, FRIEND).map(::balance)

    private fun row(uid: String, amount: Long, at: Long = clock - DAY, note: String = "Lunch", moveId: String = "") =
        Row(uid, amount, at, note, if (moveId.isEmpty()) Kind.Plain else Kind.Move, moveId)

    private fun entry(person: Long, amount: Long, note: String = "Lunch", byUpi: Boolean = false) =
        Transaction(personId = person, amountMinor = amount, timestamp = clock, note = note, paidByUpi = byUpi)

    private fun does(act: suspend PersonRepository.() -> Unit): Outcome {
        home.told = Outcome.Done
        home.run { home.ledger.act() }
        return home.told
    }

    private fun assertWaits(outcome: Outcome, vararg people: Long) {
        assertTrue("$outcome", outcome is Outcome.Waits)
        (outcome as Outcome.Waits).changes.forEach { id ->
            assertTrue("nobody is asked about $id", people.any { p -> side(p).changes[id]?.open == true })
        }
        people.forEach { assertTrue("$it isn't asked", waiting(it).any { c -> c.id in outcome.changes }) }
    }

    private fun assertRefused(why: Refusal, person: Long, act: suspend PersonRepository.() -> Unit) {
        val before = home.load()
        assertEquals(Outcome.Refused(person, why), does(act))
        assertEquals("nothing was to change", before, home.load())
    }

    // --- Record and split ------------------------------------------------------------------------

    @Test
    fun whatYouRecordWaitsAndCountsOnceTheyApprove() {
        connect(RONDU)
        assertWaits(does { recordEntries(listOf(entry(RONDU, 500, "Dinner"))) }, RONDU)
        assertEquals(emptyList<Transaction>(), entries(RONDU))
        assertEquals(What.Add, onlyChange(RONDU).what)
        sayYes(RONDU)
        val landed = entries(RONDU).single()
        assertEquals(listOf(500L, "Dinner", clock, false), listOf(landed.amountMinor, landed.note, landed.timestamp, landed.fromShare))
    }

    @Test
    fun anAmountTypedOnSomeonesRowWaitsAsWell() {
        connect(RONDU)
        assertWaits(does { recordAmount(RONDU, 300, "Auto") }, RONDU)
        assertEquals(0L, balance(RONDU))
    }

    @Test
    fun aNoLeavesNothingBehind() {
        connect(RONDU, both = listOf(row("a", 200)))
        does { recordEntries(listOf(entry(RONDU, 500))) }
        sayNo(RONDU)
        assertEquals(listOf("a"), entries(RONDU).map { it.uid })
        assertEquals(0, waiting(RONDU).size)
    }

    @Test
    fun aSplitAsksEachConnectedPersonApartAndCountsAtOnceForTheRest() {
        connect(RONDU)
        connect(SASTI)
        val outcome = does { recordEntries(listOf(entry(RONDU, 100), entry(SASTI, 100), entry(FRIEND, 100))) }
        assertWaits(outcome, RONDU, SASTI)
        assertEquals(2, (outcome as Outcome.Waits).changes.size)
        assertEquals(listOf(0L, 0L, 100L), balances())
        sayNo(RONDU)
        sayYes(SASTI)
        assertEquals(listOf(0L, 100L, 100L), balances())
    }

    // --- Edit and delete -------------------------------------------------------------------------

    @Test
    fun anEntryYouBothHaveChangesOnlyWithTheirYes() {
        connect(RONDU, both = listOf(row("a", 500)))
        assertWaits(does { editTransaction(entries(RONDU).single().copy(amountMinor = 450, note = "Late lunch")) }, RONDU)
        assertEquals(500L, balance(RONDU))
        sayYes(RONDU)
        assertEquals(listOf(450L to "Late lunch"), entries(RONDU).map { it.amountMinor to it.note })
        assertWaits(does { deleteTransaction(entries(RONDU).single()) }, RONDU)
        assertEquals(450L, balance(RONDU))
        sayYes(RONDU)
        assertEquals(emptyList<Transaction>(), entries(RONDU))
    }

    @Test
    fun anEntryOnlyYouHaveIsYoursToChange() {
        connect(RONDU, here = listOf(row("a", 500)))
        assertEquals(Outcome.Done, does { editTransaction(entries(RONDU).single().copy(amountMinor = 450)) })
        assertEquals(450L, balance(RONDU))
        assertEquals(Outcome.Done, does { deleteTransaction(entries(RONDU).single()) })
        assertEquals(0L, balance(RONDU))
        assertEquals(
            "a link sent later mustn't bring it back",
            listOf(RETIRED_DELETED), home.run { home.people.getRetiredUidsNow(RONDU) }.map { it.reason }
        )
    }

    @Test
    fun anEntryThatWaitsForAnAnswerCantBeChangedMeanwhile() {
        connect(RONDU, both = listOf(row("a", 500)))
        val before = entries(RONDU).single()
        does { editTransaction(before.copy(amountMinor = 450)) }
        assertRefused(Refusal.EntryWaits, RONDU) { deleteTransaction(before) }
        assertRefused(Refusal.EntryWaits, RONDU) { editTransaction(before.copy(note = "Other")) }
        assertRefused(Refusal.EntryWaits, RONDU) { rollbackTo(RONDU, before.timestamp) }
    }

    @Test
    fun whileTwoPhonesCompareOnlyNewEntriesCanBeRecorded() {
        connect(RONDU, both = listOf(row("a", 500)))
        step { it.with(it.sides.getValue("r").copy(stage = Stage.Matching)) }
        val before = entries(RONDU).single()
        assertRefused(Refusal.Comparing, RONDU) { editTransaction(before.copy(amountMinor = 450)) }
        assertRefused(Refusal.Comparing, RONDU) { deleteTransaction(before) }
        assertRefused(Refusal.Comparing, RONDU) { settle(RONDU) }
        assertEquals(MoveDebtResult.NotNow(RONDU), home.run { home.ledger.moveDebt(RONDU, FRIEND, 100, youOwe = false) })
        assertEquals(listOf(500L, 0L, 0L), balances())
        assertWaits(does { recordEntries(listOf(entry(RONDU, 100))) }, RONDU)
        assertTrue("it goes out once they have compared", side(RONDU).outbox.isEmpty())
    }

    // --- Settle up, and Show QR ------------------------------------------------------------------

    @Test
    fun settleUpAsksForWhatBothCountAndClosesTheRestWithIt() {
        connect(RONDU, both = listOf(row("a", 500)), here = listOf(row("b", 70)))
        assertWaits(does { settle(RONDU) }, RONDU)
        assertEquals(570L, balance(RONDU))
        assertEquals(listOf(-500L), onlyChange(RONDU).lines.map { it.amountMinor })
        assertRefused(Refusal.SettleUpWaits, RONDU) { settle(RONDU) }
        sayYes(RONDU)
        assertEquals(0L, balance(RONDU))
        assertEquals(listOf(-500L, -70L), entries(RONDU).takeLast(2).map { it.amountMinor }.sorted())
    }

    @Test
    fun settleUpAsksNobodyWhenBothPhonesAreEvenAlready() {
        connect(RONDU, here = listOf(row("b", 70)))
        assertEquals(Outcome.Done, does { settle(RONDU) })
        assertEquals(0L, balance(RONDU))
        assertTrue(side(RONDU).outbox.isEmpty())
    }

    @Test
    fun whatWasPaidThroughYourQRClosesTheBalanceAndOnlyYouSeeThatItWasByUPI() {
        connect(RONDU, both = listOf(row("a", 500)))
        assertWaits(does { recordEntries(listOf(entry(RONDU, -500, "", byUpi = true))) }, RONDU)
        assertEquals(What.Settle, onlyChange(RONDU).what)
        assertFalse(side(RONDU).outbox.joinToString { it.op.toString() }.contains("upi", ignoreCase = true))
        sayYes(RONDU)
        assertEquals(listOf(false, true), entries(RONDU).map { it.paidByUpi })
        assertEquals(0L, balance(RONDU))
    }

    @Test
    fun aPaymentThatIsntTheWholeBalanceAnyMoreIsRecordedAsWhatWasPaid() {
        connect(RONDU, both = listOf(row("a", 500), row("b", 200)))
        assertWaits(does { recordEntries(listOf(entry(RONDU, -500, "", byUpi = true))) }, RONDU)
        assertEquals(What.Add, onlyChange(RONDU).what)
        sayYes(RONDU)
        assertEquals(200L, balance(RONDU))
    }

    // --- Reverse ---------------------------------------------------------------------------------

    @Test
    fun reverseIsOneQuestionAndSaysWhichEntriesItCovers() {
        connect(RONDU, both = listOf(row("a", 500, clock - 3 * DAY), row("b", 200, clock - 2 * DAY)), here = listOf(row("c", 30, clock - DAY)))
        assertWaits(does { rollbackTo(RONDU, clock - 2 * DAY) }, RONDU)
        val reverse = onlyChange(RONDU)
        assertEquals(What.Reverse, reverse.what)
        assertEquals(listOf(-200L), reverse.lines.map { it.amountMinor })
        assertEquals(setOf(Cover("b", 1), Cover("c", 0)), reverse.covers.toSet())
        assertEquals("they aren't told of an entry they never had", listOf(Cover("b", 1)), sent(RONDU).last().covers)
        assertEquals(730L, balance(RONDU))
        sayYes(RONDU)
        assertEquals(500L, balance(RONDU))
    }

    private fun sent(person: Long) = side(person).outbox.mapNotNull { it.op as? Op.Change }

    @Test
    fun aReverseThatComesToNothingInAllStillClosesWhatOnlyYouHave() {
        // ₹300 only here, and the rest of those days come to -₹300 between entries a Settle up closed.
        connect(RONDU, both = listOf(row("a", 300), row("b", -300)), here = listOf(row("c", 200), row("d", -200)))
        step { it.with(it.sides.getValue("r").copy(marks = mapOf("c" to Mark.Kept, "d" to Mark.Closed))) }
        assertEquals(Outcome.Done, does { rollbackTo(RONDU, clock - DAY) })
        assertEquals(-200L, balance(RONDU))
        assertEquals(Mark.Closed, side(RONDU).marks.getValue("c"))
    }

    // --- Moves -----------------------------------------------------------------------------------

    private fun move(from: Long, to: Long, amount: Long, words: Map<Long, String> = emptyMap()): Outcome =
        does { moveDebt(from, to, amount, youOwe = false, words = words) }

    @Test
    fun aMoveCountsForNobodyUntilEveryoneInItHasApproved() {
        connect(RONDU, both = listOf(row("a", 500)))
        connect(SASTI)
        val outcome = move(RONDU, SASTI, 100, mapOf(RONDU to "₹100 moved to someone else", SASTI to "₹100 moved from someone else"))
        assertWaits(outcome, RONDU, SASTI)
        assertEquals("one move is one change", 1, (outcome as Outcome.Waits).changes.size)
        sayYes(RONDU)
        assertEquals(listOf(500L, 0L, 0L), balances())
        sayYes(SASTI)
        assertEquals(listOf(400L, 100L, 0L), balances())
        assertEquals("Moved to Sasti", entries(RONDU).last().note)
        assertEquals("the two halves are still one move here", entries(RONDU).last().moveId, entries(SASTI).last().moveId)
    }

    @Test
    fun nobodyConnectedReadsWhoTheThirdPersonIs() {
        connect(RONDU, both = listOf(row("a", 500)))
        connect(SASTI)
        move(RONDU, SASTI, 100, mapOf(RONDU to "Moved to someone else", SASTI to "Moved from someone else"))
        assertFalse("Sasti" in side(RONDU).outbox.toString())
        assertFalse("Rondu" in side(SASTI).outbox.toString())
        sayYes(RONDU)
        sayYes(SASTI)
        does { takeBackMove(entries(RONDU).last()) }
        assertFalse("Sasti" in side(RONDU).outbox.toString())
        assertFalse("Rondu" in side(SASTI).outbox.toString())
        assertEquals("Taken back: Moved to someone else", onlyChange(RONDU).lines.single().sentNote)
        assertEquals("Move to Sasti taken back", onlyChange(RONDU).lines.single().note)
    }

    @Test
    fun oneNoStopsAMoveForEveryoneTheOneWhoIsntConnectedToo() {
        connect(RONDU, both = listOf(row("a", 500)))
        move(RONDU, FRIEND, 100)
        assertEquals(listOf(500L, 0L, 0L), balances())
        sayNo(RONDU)
        assertEquals(listOf(500L, 0L, 0L), balances())
        assertTrue(home.load().loose.isEmpty())
        move(RONDU, FRIEND, 100)
        sayYes(RONDU)
        assertEquals(listOf(400L, 0L, 100L), balances())
    }

    @Test
    fun aMoveIsTakenBackPutBackAndDeletedWithTheSamePeoplesYes() {
        connect(RONDU, both = listOf(row("a", 500)))
        move(RONDU, FRIEND, 100)
        sayYes(RONDU)

        assertWaits(does { assertTrue(takeBackMove(entries(FRIEND).single())) }, RONDU)
        assertEquals(What.TakeBack, onlyChange(RONDU).what)
        assertEquals(listOf(400L, 0L, 100L), balances())
        sayYes(RONDU)
        assertEquals(listOf(500L, 0L, 0L), balances())

        clock += DAY
        val takenBack = entries(FRIEND).last()
        assertWaits(does { rollbackTo(FRIEND, takenBack.timestamp) }, RONDU)
        assertEquals(What.PutBack, onlyChange(RONDU).what)
        sayYes(RONDU)
        assertEquals(listOf(400L, 0L, 100L), balances())

        assertWaits(does { deleteTransaction(entries(FRIEND).first()) }, RONDU)
        assertEquals(listOf(400L, 0L, 100L), balances())
        sayYes(RONDU)
        assertEquals(listOf(500L, 0L, 0L), balances())
        assertEquals("nothing of it is left on either", listOf(1, 0), listOf(entries(RONDU).size, entries(FRIEND).size))
    }

    /** A move taken back, and then the other person in it deleted: two halves with no other half. */
    private fun leftOfAMove() {
        connect(RONDU, both = listOf(row("a", 500)))
        move(RONDU, FRIEND, 100)
        sayYes(RONDU)
        clock += DAY
        does { takeBackMove(entries(FRIEND).single()) }
        sayYes(RONDU)
        does { deletePerson(home.people.getPersonNow(FRIEND)!!) }
        assertEquals(2, entries(RONDU).count { it.moveId.isNotEmpty() })
    }

    @Test
    fun whatIsLeftOfAMoveStopsPassingForOneWhenHalfOfItIsDeleted() {
        leftOfAMove()
        assertWaits(does { deleteTransaction(entries(RONDU).first { it.moveId.isNotEmpty() }) }, RONDU)
        sayYes(RONDU)
        assertEquals(listOf("", ""), entries(RONDU).map { it.moveId })
    }

    @Test
    fun andWhenHalfOfItIsReversed() {
        leftOfAMove()
        assertWaits(does { rollbackTo(RONDU, entries(RONDU).last().timestamp) }, RONDU)
        sayYes(RONDU)
        assertEquals(400L, balance(RONDU))
        assertTrue(entries(RONDU).all { it.moveId.isEmpty() })
    }

    @Test
    fun ofHalfAMoveOnlyTheNoteCanBeChanged() {
        connect(RONDU, both = listOf(row("a", 500)))
        move(RONDU, FRIEND, 100)
        sayYes(RONDU)
        val half = entries(RONDU).last()
        does { editTransaction(half.copy(amountMinor = -900, note = "For the auto")) }
        sayYes(RONDU)
        assertEquals(-100L to "For the auto", entries(RONDU).last().let { it.amountMinor to it.note })
    }

    @Test
    fun norOfTheHalfThatSomeoneElsesMoveLeftHere() {
        connect(RONDU, both = listOf(row("a", 500).copy(kind = Kind.Move, fromPeer = true)))
        val half = entries(RONDU).single()
        assertEquals("the amount stays theirs", Outcome.Done, does { editTransaction(half.copy(amountMinor = 900)) })
        assertEquals(500L, balance(RONDU))
        assertWaits(does { editTransaction(half.copy(amountMinor = 900, note = "For the auto")) }, RONDU)
        assertEquals(500L, onlyChange(RONDU).lines.single().amountMinor)
    }

    @Test
    fun aNoteThatSaysMoreThanTheyWereToldStaysHere() {
        connect(RONDU, both = listOf(row("a", 500)))
        move(RONDU, FRIEND, 100, mapOf(RONDU to "Moved to someone else"))
        sayYes(RONDU)
        val half = entries(RONDU).last()
        assertEquals("Moved to Friend", half.note)
        assertEquals(Outcome.Done, does { editTransaction(half.copy(note = "Moved to Friend for the auto")) })
        assertEquals("Moved to Friend for the auto", entries(RONDU).last().note)
        assertTrue(side(RONDU).outbox.isEmpty())
    }

    @Test
    fun aSecondMoveCanBeMadeWhileTheFirstOneWaits() {
        connect(RONDU, both = listOf(row("a", 500)))
        move(RONDU, FRIEND, 400)
        assertWaits(move(RONDU, FRIEND, 300), RONDU)
        sayYes(RONDU)
        assertEquals("the amounts are what was typed", listOf(-200L, 0L, 700L), balances())
    }

    @Test
    fun theirHalfOfAMoveYouMadeGoesWithTheOthersYesToo() {
        connect(RONDU, both = listOf(row("a", 500)))
        connect(SASTI)
        move(RONDU, SASTI, 100)
        sayYes(RONDU)
        sayYes(SASTI)
        val half = side(RONDU).entries.values.single { it.kind == Kind.Move }
        theySay(RONDU, Op.Change("x1", What.Delete, listOf(Line.Remove(half.uid, half.version))))
        assertEquals(Outcome.Done, home.run { home.gate.approve(RONDU, setOf("x1")) })
        assertEquals(listOf(400L, 100L, 0L), balances())
        send(RONDU)
        sayYes(SASTI)
        assertEquals(listOf(500L, 0L, 0L), balances())
    }

    // --- Move to your ledger ---------------------------------------------------------------------

    /** You paid [amount] for everyone in Goa, so each of them owes you their share there. */
    private fun goa(amount: Long = 400) = home.run {
        val everyone = listOf(RONDU, SASTI, FRIEND, SELF)
        home.groups.insertGroup(Group(id = GOA, name = "Goa"))
        home.groups.addMembers(everyone.map { GroupMember(GOA, it) })
        home.groups.recordExpense(Expense(groupId = GOA, description = "Hotel", amountMinor = amount, paidByPersonId = SELF), evenShares(amount, everyone))
    }

    private fun moveGoa(vararg people: Long): MoveReceipt? =
        home.run { home.trips.moveToLedger(GOA, "Goa", people.map { MoveLine(it, 100, 100) }) }

    private fun paidInGoa() = home.run { home.groups.expensesNow(GOA) }.filter { it.isSettlement }.associate { it.paidByPersonId to it.amountMinor }

    @Test
    fun theGroupIsPaidWhenTheEntryLandsNotBefore() {
        connect(RONDU)
        goa()
        val receipt = moveGoa(RONDU, SASTI, FRIEND)!!
        assertEquals(listOf(0L, 100L, 100L), balances())
        assertEquals(mapOf(SASTI to 100L, FRIEND to 100L), paidInGoa())
        assertEquals(listOf(2, 2, 1), listOf(receipt.expenseIds.size, receipt.entryUids.size, receipt.waiting.size))
        assertNull("his part waits already, so it can't go twice", moveGoa(RONDU))
        sayYes(RONDU)
        assertEquals(listOf(100L, 100L, 100L), balances())
        assertEquals("From Goa", entries(RONDU).single().note)
        assertEquals(mapOf(RONDU to 100L, SASTI to 100L, FRIEND to 100L), paidInGoa())
    }

    @Test
    fun afterANoTheDebtIsStillInTheGroup() {
        connect(RONDU)
        goa()
        moveGoa(RONDU, SASTI, FRIEND)
        sayNo(RONDU)
        assertEquals(0L, balance(RONDU))
        assertEquals(null, paidInGoa()[RONDU])
        assertNotNull("and it can be moved again", moveGoa(RONDU))
    }

    @Test
    fun undoTakesBackWhatCountsAndWithdrawsWhatWaits() {
        connect(RONDU)
        goa()
        val receipt = moveGoa(RONDU, SASTI, FRIEND)!!
        home.run { home.trips.undoMove(receipt) }
        assertEquals(listOf(0L, 0L, 0L), balances())
        assertEquals(emptyMap<Long, Long>(), paidInGoa())
        assertEquals(0, waiting(RONDU).size)
        assertTrue("it was never sent, so there is nothing to say", side(RONDU).outbox.isEmpty())
    }

    @Test
    fun theGroupIsPaidWhenTheirOwnEntryTurnsOutToBeTheSameOne() {
        for (known in listOf(false, true)) {
            connect(if (known) SASTI else RONDU)
            if (!known) goa()
            val person = if (known) SASTI else RONDU
            moveGoa(*(if (known) longArrayOf(SASTI, FRIEND) else longArrayOf(RONDU, SASTI, FRIEND)))
            // Whether or not they have heard of this phone's entry by the time it is dropped for theirs.
            if (known) send(person)
            val mine = onlyChange(person).id
            theySayOnly(person, Op.Change("x$person", What.Add, listOf(Line.Put("theirs", 0, -100, clock, "Goa hotel"))))
            step { it.sayTheSame(channels.getValue(person), keep = "x$person", drop = mine, around) }
            assertNull(paidInGoa()[person])
            send(person)
            assertEquals(listOf("Goa hotel" to 100L), entries(person).map { it.note to it.amountMinor })
            assertEquals(100L, paidInGoa()[person])
            if (!known) home.run { undoTheRest() }
        }
    }

    /** Puts Sasti's and the friend's part back in the group, for the second half of the test. */
    private suspend fun undoTheRest() {
        home.groups.deleteExpenses(home.groups.expensesNow(GOA).filter { it.isSettlement && it.paidByPersonId != RONDU }.map { it.id })
        home.people.deleteTransactionsForPerson(SASTI)
        home.people.deleteTransactionsForPerson(FRIEND)
    }

    @Test
    fun theGroupIsPaidWhenYouKeepWhatWasWaitingAfterTheConnectionWent() {
        connect(RONDU)
        goa()
        moveGoa(RONDU, SASTI, FRIEND)
        send(RONDU)
        step { it.remove("r", around) }
        send(RONDU)
        assertEquals(listOf(0L, null), listOf(balance(RONDU), paidInGoa()[RONDU]))
        step { phone -> phone.with(phone.sides.getValue("r").let { s -> s.keepLeftWaiting(s.leftWaiting().map { it.id }.toSet()) }) }
        assertEquals(listOf(100L, 100L), listOf(balance(RONDU), paidInGoa()[RONDU]))
    }

    // --- What is blocked, and what is local --------------------------------------------------------

    @Test
    fun aHistoryIsntClearedNorACurrencyChangedWhileSomeoneIsConnected() {
        connect(RONDU, both = listOf(row("a", 500)))
        val rondu = home.run { home.people.getPersonNow(RONDU)!! }
        assertRefused(Refusal.NotWhileConnected, RONDU) { clearTransactions(RONDU) }
        assertRefused(Refusal.NotWhileConnected, RONDU) { assertFalse(convertCurrency(RONDU, "USD", 0.011, "INR")) }
        assertRefused(Refusal.NotWhileConnected, RONDU) { updatePerson(rondu.copy(currency = "USD")) }
        assertEquals("INR", home.run { home.people.getPersonNow(RONDU)!! }.currency)
    }

    @Test
    fun norForSomeoneWhoseHalfOfAMoveIsWaiting() {
        connect(RONDU, both = listOf(row("a", 500)))
        home.run { home.ledger.recordEntries(listOf(entry(FRIEND, 50))) }
        move(RONDU, FRIEND, 100)
        assertRefused(Refusal.NotWhileConnected, FRIEND) { clearTransactions(FRIEND) }
        sayNo(RONDU)
        assertEquals(Outcome.Done, does { clearTransactions(FRIEND) })
        assertEquals("Opening balance", entries(FRIEND).single().note)
    }

    @Test
    fun aNameIsOnlyYoursSoItChangesAtOnce() {
        connect(RONDU)
        assertEquals(Outcome.Done, does { updatePerson(home.people.getPersonNow(RONDU)!!.copy(name = "Ronnie")) })
        assertEquals("Ronnie", home.run { home.people.getPersonNow(RONDU)!! }.name)
        assertTrue(side(RONDU).outbox.isEmpty())
    }

    // --- Deleting a person -------------------------------------------------------------------------

    private fun delete(person: Long) = does { deletePerson(home.people.getPersonNow(person)!!) }

    @Test
    fun deletingSomeoneEndsTheConnectionAndAsksNobody() {
        connect(RONDU, both = listOf(row("a", 500)))
        does { recordEntries(listOf(entry(RONDU, 100))) }
        assertEquals(Outcome.Done, delete(RONDU))
        assertEquals("what was never sent isn't sent now", listOf<Op>(Op.Leave), side(RONDU).outbox.map { it.op })
        assertEquals(emptyList<Transaction>(), entries(RONDU))
        send(RONDU)
        assertEquals(Stage.Left, side(RONDU).stage)
    }

    @Test
    fun aYesThatWasOnItsWayWhenTheyWereDeletedDoesntLandOnTheOtherPerson() {
        connect(RONDU, both = listOf(row("a", 500)))
        move(RONDU, FRIEND, 100)
        send(RONDU)
        val id = onlyChange(RONDU).id
        delete(RONDU)
        theySay(RONDU, Op.Answer(yes = listOf(id)))
        assertEquals("half a move would be a debt from nowhere", listOf(0L, 0L, 0L), balances())
        assertEquals(Stage.Left, side(RONDU).stage)
    }

    @Test
    fun aMoveWaitingWithSomeoneWhoIsDeletedIsWithdrawnFromTheOthers() {
        connect(RONDU, both = listOf(row("a", 500)))
        move(RONDU, FRIEND, 100)
        send(RONDU)
        delete(FRIEND)
        assertEquals(listOf(Op.Withdraw(onlyChange(RONDU).id)), side(RONDU).outbox.map { it.op })
        send(RONDU)
        assertEquals(ChangeState.Withdrawn, side(RONDU).changes.values.single().state)
        assertEquals(500L, balance(RONDU))
    }

    @Test
    fun twoEntriesWithOneNameAsTwoRestoresCanLeaveAreToldApart() {
        connect(RONDU, both = listOf(row("a", 500)))
        home.run { home.people.insertTransactions(listOf(Transaction(personId = RONDU, amountMinor = 500, timestamp = clock, uid = "a"))) }
        assertEquals(2, side(RONDU).rows.size)
        assertEquals(1000L, side(RONDU).balanceMinor)
        assertEquals("the one they know keeps its name", clock - DAY, side(RONDU).rows.getValue("a").timestamp)
    }

    // --- All of it or nothing ------------------------------------------------------------------------

    @Test
    fun aPhoneThatDiesInTheMiddleHasDoneNothingAtAll() {
        connect(RONDU, both = listOf(row("a", 500)))
        goa()
        val before = home.load()
        val paid = paidInGoa()
        val acts = listOf<suspend () -> Unit>(
            { home.ledger.recordEntries(listOf(entry(RONDU, 100), entry(FRIEND, 100))) },
            { home.ledger.settle(RONDU) },
            { home.ledger.moveDebt(RONDU, FRIEND, 100, youOwe = false) },
            { home.trips.moveToLedger(GOA, "Goa", listOf(RONDU, SASTI, FRIEND).map { MoveLine(it, 100, 100) }) }
        )
        for (act in acts) {
            home.book.dies = true
            val died = runCatching { home.run { act() } }.exceptionOrNull()
            home.book.dies = false
            assertTrue("$died", died is Died)
            assertEquals(before, home.load())
            assertEquals(paid, paidInGoa())
        }
    }

    private companion object {
        const val RONDU = 1L
        const val SASTI = 2L
        const val FRIEND = 3L
        const val SELF = 9L
        const val GOA = 5L
        const val DAY = 24L * 60 * 60 * 1000
    }
}
