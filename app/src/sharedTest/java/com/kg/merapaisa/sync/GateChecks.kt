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
import com.kg.merapaisa.sync.rules.Agreed
import com.kg.merapaisa.sync.rules.Arrived
import com.kg.merapaisa.sync.rules.By
import com.kg.merapaisa.sync.rules.Mark
import com.kg.merapaisa.sync.rules.Phone
import com.kg.merapaisa.sync.rules.Refusal
import com.kg.merapaisa.sync.rules.Row
import com.kg.merapaisa.sync.rules.Shared
import com.kg.merapaisa.sync.rules.Side
import com.kg.merapaisa.sync.rules.Stage
import com.kg.merapaisa.sync.rules.Surroundings
import com.kg.merapaisa.sync.rules.Version
import com.kg.merapaisa.sync.rules.receive
import com.kg.merapaisa.sync.rules.remove
import com.kg.merapaisa.sync.rules.stamped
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
 * Every way the app writes to a ledger, for someone connected: what counts, and what their phone hears of it.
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
    private fun connect(person: Long, both: List<Row> = emptyList(), here: List<Row> = emptyList(), maker: By = By.Nobody) {
        val channel = channels.getValue(person)
        home.connect(Side(channel, person, inviter = true, rows = (both + here).associateBy { it.uid }))
        step { phone ->
            phone.with(
                phone.sides.getValue(channel).copy(
                    stage = Stage.Active,
                    agreed = Agreed(both.associate { it.uid to Shared(it.uid, it.uid, it.kind, maker, Version(maker, 0, it)) }),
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

    /** What this phone hears from [person], with their amounts, and whatever it then has to say to anyone. */
    private fun theySay(person: Long, op: Op) {
        val number = (theirCount[person] ?: 0) + 1
        theirCount[person] = number
        arrives(channels.getValue(person), Arrived.Theirs(Message(number, null, op)))
        channels.keys.filter { channels.getValue(it) in home.load().sides }.forEach { if (side(it).outbox.isNotEmpty()) send(it) }
    }

    /** Their phone has everything this one has sent. */
    private fun they(person: Long, what: What, vararg lines: Line) {
        send(person)
        theySay(person, Op.Change("x${++made}", what, side(person).cursor, lines.toList()))
    }

    private fun theyRecord(person: Long, uid: String, amount: Long, note: String = "Chai") = they(person, What.Add, Line.Put(uid, amount, clock, note))
    private fun theyDispute(person: Long, uid: String, whole: Boolean = true) = they(person, What.Dispute, Line.Dispute(uid, whole))
    private fun theyAccept(person: Long, uid: String) = they(person, What.Accept, Line.Accept(uid))

    private fun side(person: Long): Side = home.load().sides.getValue(channels.getValue(person))

    /** What waits to be sent to [person] about entries. */
    private fun toSend(person: Long): List<Op.Change> = side(person).outbox.mapNotNull { it.op as? Op.Change }
    private fun last(person: Long) = entries(person).last()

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

    private fun assertRefused(why: Refusal, person: Long, act: suspend PersonRepository.() -> Unit) {
        val before = home.load()
        assertEquals(Outcome.Refused(person, why), does(act))
        assertEquals("nothing was to change", before, home.load())
    }

    private fun assertDone(act: suspend PersonRepository.() -> Unit) = assertEquals(Outcome.Done, does(act))

    // --- Record and split ------------------------------------------------------------------------

    @Test
    fun whatYouRecordCountsAtOnceAndGoesToThem() {
        connect(RONDU)
        assertDone { recordEntries(listOf(entry(RONDU, 500, "Dinner"))) }
        val landed = last(RONDU)
        assertEquals(listOf(500L, "Dinner", clock, false), listOf(landed.amountMinor, landed.note, landed.timestamp, landed.fromShare))
        assertEquals(listOf(Line.Put(landed.uid, 500, clock, "Dinner")), toSend(RONDU).single().lines)
        send(RONDU)
        assertTrue(side(RONDU).outbox.isEmpty())
        assertEquals(500L, balance(RONDU))
    }

    @Test
    fun anAmountTypedOnSomeonesRowGoesToThemAsWell() {
        connect(RONDU)
        assertDone { recordAmount(RONDU, 300, "Auto") }
        assertEquals(300L, balance(RONDU))
        assertEquals(What.Add, toSend(RONDU).single().what)
    }

    @Test
    fun aSplitTellsEachConnectedPersonTheirPartAndADisputeTouchesOnlyThat() {
        connect(RONDU)
        connect(SASTI)
        assertDone { recordEntries(listOf(entry(RONDU, 100), entry(SASTI, 110), entry(FRIEND, 120))) }
        assertEquals(listOf(100L, 110L, 120L), balances())
        assertEquals(listOf(100L, 110L), listOf(RONDU, SASTI).map { (toSend(it).single().lines.single() as Line.Put).amountMinor })
        theyDispute(RONDU, last(RONDU).uid)
        assertEquals(listOf(0L, 110L, 120L), balances())
    }

    @Test
    fun whatTheyRecordLandsHereAndIsYoursToDispute() {
        connect(RONDU, both = listOf(row("a", 200)))
        theyRecord(RONDU, "b", 900)
        assertEquals(listOf("a" to false, "b" to true), entries(RONDU).map { it.uid to it.fromShare })
        assertEquals(-700L, balance(RONDU))
        assertEquals(Outcome.Done, home.run { home.gate.dispute(RONDU, "b", whole = true) })
        assertEquals("only that one entry goes", listOf("a"), entries(RONDU).map { it.uid })
        assertEquals(listOf(Line.Dispute("b", true)), toSend(RONDU).single().lines)
        send(RONDU)
        they(RONDU, What.Edit, Line.Edit("b", 300))
        assertEquals("not before you accept it", 200L, balance(RONDU))
        assertEquals(Outcome.Done, home.run { home.gate.accept(RONDU, "b") })
        assertEquals(-100L, balance(RONDU))
        assertEquals("and no link brings back what was never gone", emptyList<Any>(), home.run { home.people.getRetiredUidsNow(RONDU) })
    }

    // --- Edit and delete -------------------------------------------------------------------------

    @Test
    fun anEntryYouBothHaveChangesAndGoesAtOnce() {
        connect(RONDU, both = listOf(row("a", 500)))
        assertDone { editTransaction(last(RONDU).copy(amountMinor = 450, note = "Late lunch")) }
        assertEquals(listOf(450L to "Late lunch"), entries(RONDU).map { it.amountMinor to it.note })
        assertEquals(listOf(Line.Edit("a", 450, null, "Late lunch")), toSend(RONDU).single().lines)
        send(RONDU)
        assertDone { deleteTransaction(last(RONDU)) }
        assertEquals(emptyList<Transaction>(), entries(RONDU))
        theyDispute(RONDU, "a", whole = false)
        assertEquals("it still counts while they say it should", listOf(450L to "Late lunch"), entries(RONDU).map { it.amountMinor to it.note })
        assertEquals(Outcome.Done, home.run { home.gate.withdraw(RONDU, "a") })
        assertEquals(450L, balance(RONDU))
    }

    @Test
    fun whatHasntGoneYetIsChangedBeforeAnybodySeesIt() {
        connect(RONDU)
        does { recordEntries(listOf(entry(RONDU, 500))) }
        assertDone { editTransaction(last(RONDU).copy(amountMinor = 450)) }
        assertEquals(450L, (toSend(RONDU).single().lines.single() as Line.Put).amountMinor)
        assertDone { deleteTransaction(last(RONDU)) }
        assertTrue(side(RONDU).outbox.isEmpty())
        assertEquals(0L, balance(RONDU))
    }

    @Test
    fun anEntryOnlyYouHaveIsYoursToChange() {
        connect(RONDU, here = listOf(row("a", 500)))
        assertDone { editTransaction(last(RONDU).copy(amountMinor = 450)) }
        assertEquals(450L, balance(RONDU))
        assertDone { deleteTransaction(last(RONDU)) }
        assertEquals(0L, balance(RONDU))
        assertTrue(side(RONDU).outbox.isEmpty())
        assertEquals(
            "a link sent later mustn't bring it back",
            listOf(RETIRED_DELETED), home.run { home.people.getRetiredUidsNow(RONDU) }.map { it.reason }
        )
    }

    @Test
    fun aDisputedChangeHasToBeSettledBeforeTheNextOne() {
        connect(RONDU, both = listOf(row("a", 500)))
        does { editTransaction(last(RONDU).copy(amountMinor = 450)) }
        theyDispute(RONDU, "a", whole = false)
        val before = last(RONDU)
        assertEquals("what was there before it counts", 500L, before.amountMinor)
        assertRefused(Refusal.Disputed, RONDU) { deleteTransaction(before) }
        assertRefused(Refusal.Disputed, RONDU) { editTransaction(before.copy(note = "Other")) }
        assertEquals(Outcome.Done, home.run { home.gate.fix(RONDU, "a", row("a", 480)) })
        assertEquals(500L, balance(RONDU))
        theyAccept(RONDU, "a")
        assertEquals(480L, balance(RONDU))
        assertDone { editTransaction(last(RONDU).copy(note = "Other")) }
    }

    @Test
    fun whileTwoPhonesCompareOnlyNewEntriesCanBeRecorded() {
        connect(RONDU, both = listOf(row("a", 500)))
        step { it.with(it.sides.getValue("r").copy(stage = Stage.Matching)) }
        val before = last(RONDU)
        assertRefused(Refusal.Comparing, RONDU) { editTransaction(before.copy(amountMinor = 450)) }
        assertRefused(Refusal.Comparing, RONDU) { deleteTransaction(before) }
        assertRefused(Refusal.Comparing, RONDU) { settle(RONDU) }
        assertRefused(Refusal.Comparing, RONDU) { rollbackTo(RONDU, before.timestamp) }
        assertDone { recordEntries(listOf(entry(RONDU, 100))) }
        assertTrue(home.run { home.ledger.moveDebt(RONDU, FRIEND, 50, youOwe = false) } is MoveDebtResult.Moved)
        assertEquals("they count here meanwhile", listOf(550L, 0L, 50L), balances())
        step { it.with(it.sides.getValue("r").stamped()) }
        assertTrue("and go out once the two have compared", side(RONDU).outbox.all { it.number == 0L })
    }

    // --- Settle up, and Show QR ------------------------------------------------------------------

    @Test
    fun settleUpClosesWhatBothCountAndWhatOnlyYouDoWithIt() {
        connect(RONDU, both = listOf(row("a", 500)), here = listOf(row("b", 70)))
        assertDone { settle(RONDU) }
        assertEquals(0L, balance(RONDU))
        assertEquals(listOf(-500L, -70L), entries(RONDU).takeLast(2).map { it.amountMinor }.sorted())
        assertEquals(listOf(-500L), toSend(RONDU).flatMap { it.lines }.map { (it as Line.Put).amountMinor })
        val uid = toSend(RONDU).single().lines.single().uid
        assertDone { settle(RONDU) }
        assertEquals("even is even", 1, toSend(RONDU).size)
        theyDispute(RONDU, uid)
        assertEquals("both lines go with a dispute", 570L, balance(RONDU))
    }

    @Test
    fun settleUpTellsNobodyWhenBothPhonesAreEvenAlready() {
        connect(RONDU, here = listOf(row("b", 70)))
        assertDone { settle(RONDU) }
        assertEquals(0L, balance(RONDU))
        assertTrue(side(RONDU).outbox.isEmpty())
    }

    @Test
    fun whatWasPaidThroughYourQRClosesTheBalanceAndOnlyYouSeeThatItWasByUPI() {
        connect(RONDU, both = listOf(row("a", 500)))
        assertDone { recordEntries(listOf(entry(RONDU, -500, "", byUpi = true))) }
        assertEquals(What.Settle, toSend(RONDU).single().what)
        assertFalse(encodesAnywhere("upi"))
        assertEquals(listOf(false, true), entries(RONDU).map { it.paidByUpi })
        send(RONDU)
        assertEquals("still, once the relay has it", listOf(false, true), entries(RONDU).map { it.paidByUpi })
        assertEquals(0L, balance(RONDU))
    }

    private fun encodesAnywhere(word: String) = side(RONDU).outbox.any { word in com.kg.merapaisa.sync.wire.encodeMessage(Message(1, null, it.op)).toString(Charsets.UTF_8).lowercase() }

    @Test
    fun aPaymentThatIsntTheWholeBalanceAnyMoreIsRecordedAsWhatWasPaid() {
        connect(RONDU, both = listOf(row("a", 500), row("b", 200)))
        assertDone { recordEntries(listOf(entry(RONDU, -500, "", byUpi = true))) }
        assertEquals(What.Add, toSend(RONDU).single().what)
        assertEquals(200L, balance(RONDU))
    }

    // --- Reverse ---------------------------------------------------------------------------------

    @Test
    fun reverseIsOneEntryForThemAndSaysWhatItCovers() {
        connect(RONDU, both = listOf(row("a", 500, clock - 3 * DAY), row("b", 200, clock - 2 * DAY)), here = listOf(row("c", 30, clock - DAY)))
        assertDone { rollbackTo(RONDU, clock - 2 * DAY) }
        assertEquals(500L, balance(RONDU))
        val reverse = toSend(RONDU).single()
        assertEquals(What.Reverse, reverse.what)
        assertEquals(listOf(-200L), reverse.lines.map { (it as Line.Put).amountMinor })
        assertEquals("they aren't told of an entry they never had", listOf("b"), reverse.covers)
        theyDispute(RONDU, reverse.lines.single().uid)
        assertEquals(730L, balance(RONDU))
    }

    @Test
    fun aReverseThatComesToNothingInAllStillClosesWhatOnlyYouHave() {
        // ₹200 only here, and the rest of those days come to -₹200 between entries a Settle up closed.
        connect(RONDU, both = listOf(row("a", 300), row("b", -300)), here = listOf(row("c", 200), row("d", -200)))
        step { it.with(it.sides.getValue("r").copy(marks = mapOf("c" to Mark.Kept, "d" to Mark.Closed))) }
        assertDone { rollbackTo(RONDU, clock - DAY) }
        assertEquals(-200L, balance(RONDU))
        assertEquals(Mark.Closed, side(RONDU).marks.getValue("c"))
    }

    // --- Moves -----------------------------------------------------------------------------------

    private fun move(from: Long, to: Long, amount: Long, words: Map<Long, String> = emptyMap()) =
        assertDone { moveDebt(from, to, amount, youOwe = false, words = words) }

    @Test
    fun aMoveCountsAtOnceForEveryoneInItAndOneDisputeStopsAllOfIt() {
        connect(RONDU, both = listOf(row("a", 500)))
        connect(SASTI)
        move(RONDU, SASTI, 100)
        assertEquals(listOf(400L, 100L, 0L), balances())
        assertEquals("the two halves are one move here", last(RONDU).moveId, last(SASTI).moveId)
        val half = last(SASTI).uid
        theyDispute(SASTI, half)
        assertEquals(listOf(500L, 0L, 0L), balances())
        theyAccept(SASTI, half)
        assertEquals(listOf(400L, 100L, 0L), balances())
    }

    @Test
    fun nobodyConnectedReadsWhoTheThirdPersonIs() {
        connect(RONDU, both = listOf(row("a", 500)))
        connect(SASTI)
        move(RONDU, SASTI, 100, mapOf(RONDU to "Moved to someone else", SASTI to "Moved from someone else"))
        assertEquals("Moved to Sasti", last(RONDU).note)
        assertFalse("Sasti" in toSend(RONDU).toString())
        assertFalse("Rondu" in toSend(SASTI).toString())
        listOf(RONDU, SASTI).forEach(::send)
        assertDone { takeBackMove(last(RONDU)) }
        assertFalse("Sasti" in toSend(RONDU).toString())
        assertFalse("Rondu" in toSend(SASTI).toString())
        assertEquals("Taken back: Moved to someone else", (toSend(RONDU).single().lines.single() as Line.Put).note)
        assertEquals("Move to Sasti taken back", last(RONDU).note)
    }

    @Test
    fun aDisputeTakesOutTheHalfOfTheOneWhoIsntConnectedToo() {
        connect(RONDU, both = listOf(row("a", 500)))
        home.run { home.ledger.recordEntries(listOf(entry(FRIEND, 50))) }
        move(RONDU, FRIEND, 100)
        val (half, other) = last(RONDU).uid to last(FRIEND)
        theyDispute(RONDU, half)
        assertEquals(listOf(500L, 0L, 50L), balances())
        theyAccept(RONDU, half)
        assertEquals(listOf(400L, 0L, 150L), balances())
        assertEquals("as it was", other.copy(id = 0), last(FRIEND).copy(id = 0))
        assertTrue(home.load().aside.isEmpty())
    }

    @Test
    fun aMoveIsTakenBackPutBackAndDeletedAtOnce() {
        connect(RONDU, both = listOf(row("a", 500)))
        move(RONDU, FRIEND, 100)

        assertDone { assertTrue(takeBackMove(entries(FRIEND).single())) }
        assertEquals(What.TakeBack, toSend(RONDU).last().what)
        assertEquals(listOf(500L, 0L, 0L), balances())

        clock += DAY
        send(RONDU)
        val takenBack = last(FRIEND)
        assertDone { rollbackTo(FRIEND, takenBack.timestamp) }
        assertEquals(What.PutBack, toSend(RONDU).last().what)
        assertEquals(listOf(400L, 0L, 100L), balances())

        send(RONDU)
        assertDone { deleteTransaction(entries(FRIEND).first()) }
        assertEquals(listOf(500L, 0L, 0L), balances())
        assertEquals("nothing of it is left on either", listOf(1, 0), listOf(entries(RONDU).size, entries(FRIEND).size))
        assertEquals("all three acts go from theirs", 3, toSend(RONDU).single().lines.size)
        val first = toSend(RONDU).single().lines.first().uid
        theyDispute(RONDU, first, whole = false)
        assertEquals("and come back while they say it shouldn't have been deleted", listOf(400L, 0L, 100L), balances())
        assertEquals(listOf(4, 3), listOf(entries(RONDU).size, entries(FRIEND).size))
    }

    @Test
    fun whileAMoveIsDisputedNothingElseCanBeDoneWithIt() {
        connect(RONDU, both = listOf(row("a", 500)))
        move(RONDU, FRIEND, 100)
        assertDone { takeBackMove(entries(FRIEND).single()) }
        val (moved, takenBack) = entries(RONDU).filter { it.moveId.isNotEmpty() }
        theyDispute(RONDU, takenBack.uid)
        assertEquals(listOf(400L, 0L, 100L), balances())
        assertRefused(Refusal.Disputed, RONDU) { takeBackMove(moved) }
        assertRefused(Refusal.Disputed, RONDU) { deleteTransaction(moved) }
        assertRefused(Refusal.Disputed, FRIEND) { clearTransactions(FRIEND) }
        assertEquals(Outcome.Done, home.run { home.gate.withdraw(RONDU, takenBack.uid) })
        assertEquals(listOf(400L, 0L, 100L), balances())
        assertDone { takeBackMove(moved) }
        assertEquals(listOf(500L, 0L, 0L), balances())
    }

    /** A move taken back, and then the other person in it deleted: two halves with no other half. */
    private fun leftOfAMove() {
        connect(RONDU, both = listOf(row("a", 500)))
        move(RONDU, FRIEND, 100)
        clock += DAY
        does { takeBackMove(entries(FRIEND).single()) }
        send(RONDU)
        does { deletePerson(home.people.getPersonNow(FRIEND)!!) }
        assertEquals(2, entries(RONDU).count { it.moveId.isNotEmpty() })
    }

    @Test
    fun whatIsLeftOfAMoveStopsPassingForOneWhenHalfOfItIsDeleted() {
        leftOfAMove()
        assertDone { deleteTransaction(entries(RONDU).first { it.moveId.isNotEmpty() }) }
        assertEquals(listOf("", ""), entries(RONDU).map { it.moveId })
    }

    @Test
    fun andWhenHalfOfItIsReversed() {
        leftOfAMove()
        assertDone { rollbackTo(RONDU, last(RONDU).timestamp) }
        assertEquals(400L, balance(RONDU))
        assertTrue(entries(RONDU).all { it.moveId.isEmpty() })
    }

    @Test
    fun ofHalfAMoveOnlyTheNoteCanBeChanged() {
        connect(RONDU, both = listOf(row("a", 500)))
        move(RONDU, FRIEND, 100)
        send(RONDU)
        val half = last(RONDU)
        assertDone { editTransaction(half.copy(amountMinor = -900, note = "For the auto")) }
        assertEquals(-100L to "For the auto", last(RONDU).let { it.amountMinor to it.note })
        assertEquals(listOf(Line.Edit(half.uid, -100, null, "For the auto")), toSend(RONDU).single().lines)
    }

    @Test
    fun andOfTheHalfThatSomeoneElsesMoveLeftHereOnlyYourOwnWords() {
        connect(RONDU, both = listOf(row("a", 500).copy(kind = Kind.Move, fromPeer = true)), maker = By.Them)
        val half = entries(RONDU).single()
        assertRefused(Refusal.HalfOfMove, RONDU) { editTransaction(half.copy(amountMinor = 900)) }
        assertRefused(Refusal.HalfOfMove, RONDU) { deleteTransaction(half) }
        assertDone { editTransaction(half.copy(note = "For the auto")) }
        assertEquals(500L to "For the auto", last(RONDU).let { it.amountMinor to it.note })
        assertTrue("nobody else hears of it", side(RONDU).outbox.isEmpty())
    }

    @Test
    fun aNoteThatSaysMoreThanTheyWereToldStaysHere() {
        connect(RONDU, both = listOf(row("a", 500)))
        move(RONDU, FRIEND, 100, mapOf(RONDU to "Moved to someone else"))
        send(RONDU)
        val half = last(RONDU)
        assertEquals("Moved to Friend", half.note)
        assertDone { editTransaction(half.copy(note = "Moved to Friend for the auto")) }
        assertEquals("Moved to Friend for the auto", last(RONDU).note)
        assertTrue(side(RONDU).outbox.isEmpty())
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
    fun theGroupIsPaidAndTheEntryCountsAtOnce() {
        connect(RONDU)
        goa()
        val receipt = moveGoa(RONDU, SASTI, FRIEND)!!
        assertEquals(listOf(100L, 100L, 100L), balances())
        assertEquals(mapOf(RONDU to 100L, SASTI to 100L, FRIEND to 100L), paidInGoa())
        assertEquals(listOf(3, 3), listOf(receipt.expenseIds.size, receipt.entryUids.size))
        assertEquals("From Goa", (toSend(RONDU).single().lines.single() as Line.Put).note)
        assertNull("nothing is left to move", moveGoa(RONDU))
    }

    @Test
    fun aGroupsDebtThatCantGoToSomeoneConnectedStaysInTheGroup() {
        connect(RONDU)
        goa()
        // No field takes a name this long, but an old backup can hold one, and then no message can carry the note.
        assertNull(home.run { home.trips.moveToLedger(GOA, "Goa ".repeat(150), listOf(RONDU, SASTI, FRIEND).map { MoveLine(it, 100, 100) }) })
        assertEquals(Outcome.Refused(RONDU, Refusal.TooLong), home.told)
        assertEquals(listOf(0L, 0L, 0L), balances())
        assertEquals("nothing is paid in the group", emptyMap<Long, Long>(), paidInGoa())
    }

    @Test
    fun theDebtIsBackInTheGroupOnceADisputedEntryIsWithdrawn() {
        connect(RONDU)
        goa()
        moveGoa(RONDU, SASTI, FRIEND)
        val entry = last(RONDU).uid
        theyDispute(RONDU, entry)
        assertEquals("until then it is in neither", listOf(0L, 100L), listOf(balance(RONDU), paidInGoa()[RONDU]))
        assertEquals(Outcome.Done, home.run { home.gate.withdraw(RONDU, entry) })
        assertEquals(listOf(0L, null), listOf(balance(RONDU), paidInGoa()[RONDU]))
        assertNotNull("and it can be moved again", moveGoa(RONDU))
        assertEquals(mapOf(RONDU to 100L, SASTI to 100L, FRIEND to 100L), paidInGoa())
    }

    @Test
    fun undoTakesBackWhatWasMovedWhetherItHasGoneOrIsDisputed() {
        for (way in 0..2) {
            everyoneIsInTheLedger()
            connect(RONDU)
            goa()
            val receipt = moveGoa(RONDU, SASTI, FRIEND)!!
            if (way >= 1) send(RONDU)
            if (way == 2) theyDispute(RONDU, last(RONDU).uid)
            home.run { home.trips.undoMove(receipt) }
            assertEquals("way $way", listOf(0L, 0L, 0L), balances())
            assertEquals(emptyMap<Long, Long>(), paidInGoa())
            assertEquals(listOf(emptyList(), listOf(What.Delete), listOf(What.Withdraw))[way], toSend(RONDU).map { it.what })
            theirCount.clear()
        }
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
    fun norForSomeoneWhoseHalfOfAMoveIsDisputed() {
        connect(RONDU, both = listOf(row("a", 500)))
        home.run { home.ledger.recordEntries(listOf(entry(FRIEND, 50))) }
        move(RONDU, FRIEND, 100)
        val half = last(RONDU).uid
        theyDispute(RONDU, half)
        assertRefused(Refusal.Disputed, FRIEND) { clearTransactions(FRIEND) }
        theyAccept(RONDU, half)
        assertDone { clearTransactions(FRIEND) }
        assertEquals(listOf("Opening balance" to 150L), entries(FRIEND).map { it.note to it.amountMinor })
    }

    @Test
    fun aNameIsOnlyYoursSoNobodyHearsOfIt() {
        connect(RONDU)
        assertDone { updatePerson(home.people.getPersonNow(RONDU)!!.copy(name = "Ronnie")) }
        assertEquals("Ronnie", home.run { home.people.getPersonNow(RONDU)!! }.name)
        assertTrue(side(RONDU).outbox.isEmpty())
    }

    // --- Deleting a person, and removing a connection --------------------------------------------------

    private fun delete(person: Long) = assertDone { deletePerson(home.people.getPersonNow(person)!!) }

    @Test
    fun deletingSomeoneEndsTheConnectionAndAsksNobody() {
        connect(RONDU, both = listOf(row("a", 500)))
        does { recordEntries(listOf(entry(RONDU, 100))) }
        delete(RONDU)
        assertEquals("what was recorded first still goes first", Op.Leave, side(RONDU).outbox.last().op)
        assertEquals(emptyList<Transaction>(), entries(RONDU))
        send(RONDU)
        assertEquals(Stage.Left, side(RONDU).stage)
    }

    @Test
    fun whatArrivesForSomeoneWhoWasDeletedIsWrittenNowhere() {
        connect(RONDU, both = listOf(row("a", 500)))
        move(RONDU, FRIEND, 100)
        send(RONDU)
        delete(RONDU)
        theySay(RONDU, Op.Change("late", What.Add, side(RONDU).cursor, listOf(Line.Put("b", 900, clock, "Chai"))))
        assertEquals("and the friend's half stays, as it would without a connection", listOf(0L, 0L, 100L), balances())
        assertEquals(Stage.Left, side(RONDU).stage)
    }

    @Test
    fun theOtherHalfOfAMoveCountsAgainWhenWhoeverDisputedItIsDeleted() {
        connect(RONDU, both = listOf(row("a", 500)))
        move(RONDU, FRIEND, 100)
        theyDispute(RONDU, last(RONDU).uid)
        assertEquals(listOf(500L, 0L, 0L), balances())
        delete(RONDU)
        assertEquals(listOf(0L, 0L, 100L), balances())
    }

    @Test
    fun whatIsStillDisputedAfterTheConnectionWentIsCountedOrDeletedHere() {
        for (count in listOf(true, false)) {
            everyoneIsInTheLedger()
            connect(RONDU, both = listOf(row("a", 500)))
            theyRecord(RONDU, "b", 900)
            home.run { home.gate.dispute(RONDU, "b", whole = true) }
            step { it.remove("r", around) }
            send(RONDU)
            assertEquals(Stage.Left, side(RONDU).stage)
            assertEquals(500L, balance(RONDU))
            assertRefused(Refusal.Disputed, RONDU) { clearTransactions(RONDU) }
            assertEquals(Outcome.Done, home.run { home.gate.settleHere(RONDU, "b", count) })
            assertEquals(if (count) -400L else 500L, balance(RONDU))
            assertDone { clearTransactions(RONDU) }
            theirCount.clear()
        }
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
