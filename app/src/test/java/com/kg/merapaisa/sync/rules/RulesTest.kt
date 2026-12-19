package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.sync.wire.Cover
import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.Line
import com.kg.merapaisa.sync.wire.Message
import com.kg.merapaisa.sync.wire.Op
import com.kg.merapaisa.sync.wire.What
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The promises, one at a time. The simulator looks for what nobody thought of. */
class RulesTest {

    private var made = 0
    private var clock = 1_800_000_000_000L
    private val around = object : Surroundings {
        override val now get() = clock
        override fun newId() = "c${++made}"
        override fun newUid() = "u${++made}"
    }

    /** Phones that always reach each other, in order. Parth is connected with Rondu on "r" and Sasti on "s". */
    private val phones = mutableMapOf("parth" to Phone(), "rondu" to Phone(), "sasti" to Phone())
    private val members = mapOf("r" to listOf("parth", "rondu"), "s" to listOf("parth", "sasti"))
    private val log = mapOf("r" to ArrayList<Triple<String, String, Message>>(), "s" to ArrayList())

    private fun row(uid: String, amount: Long, note: String = "Lunch", at: Long = clock, kind: Kind = Kind.Plain, moveId: String = "") =
        Row(uid, amount, at, note, kind, moveId)

    private fun connect(channel: String, mine: List<Row> = emptyList(), theirs: List<Row> = emptyList(), cleared: Set<String> = emptySet()) {
        val them = members.getValue(channel)[1]
        phones["parth"] = phones.getValue("parth").with(
            channel, Side(channel, if (channel == "r") 1 else 2, inviter = true, rows = mine.associateBy { it.uid }).greet("Parth", "INR", around)
        )
        phones[them] = Phone(mapOf(channel to Side(channel, 1, inviter = false, rows = theirs.associateBy { it.uid }, cleared = cleared)))
        talk()
    }

    private fun side(who: String, channel: String) = phones.getValue(who).sides.getValue(channel)
    private fun act(who: String, step: Phone.() -> Phone) { phones[who] = phones.getValue(who).step() }
    private fun act(who: String, channel: String, step: Side.() -> Side) = act(who) { with(channel, sides.getValue(channel).step()) }

    private fun post(who: String, channel: String) {
        act(who, channel) { stamped() }
        side(who, channel).outbox.filter { out -> log.getValue(channel).none { it.second == out.envelopeId } }
            .forEach { log.getValue(channel) += Triple(who, it.envelopeId, Message(it.number, it.tally, it.op)) }
    }

    private fun read(who: String, channel: String) {
        val all = log.getValue(channel)
        while (side(who, channel).cursor < all.size && !side(who, channel).newer) {
            val seq = side(who, channel).cursor + 1
            val (from, id, message) = all[seq.toInt() - 1]
            act(who) { receive(channel, seq, if (from == who) Arrived.Own(id) else Arrived.Theirs(message), around) }
        }
    }

    private fun talk() = repeat(8) {
        for ((channel, who) in members) who.filter { channel in phones.getValue(it).sides }.forEach { post(it, channel); read(it, channel) }
    }

    private fun propose(who: String, vararg parts: Part, loose: List<Loose> = emptyList()): String {
        val before = phones.getValue(who).sides.values.flatMap { it.changes.keys }.toSet()
        val result = phones.getValue(who).propose(parts.toList(), loose, around)
        phones[who] = (result as Proposed.Ok).phone
        return (result.phone.sides.values.flatMap { it.changes.keys } - before).first()
    }

    private fun refused(who: String, vararg parts: Part) =
        (phones.getValue(who).propose(parts.toList(), emptyList(), around) as Proposed.No).why

    private fun add(channel: String, row: Row) = Part(channel, What.Add, listOf(row.asNewLine()))
    private fun yes(who: String, channel: String, vararg ids: String) = act(who) { answer(channel, ids.toSet(), emptySet(), around) }
    private fun no(who: String, channel: String, vararg ids: String) = act(who) { answer(channel, emptySet(), ids.toSet(), around) }
    private fun state(who: String, channel: String, id: String) = side(who, channel).changes[id]?.state
    private fun balances(channel: String) = members.getValue(channel).map { side(it, channel).balanceMinor }

    /** An entry both have, recorded by Parth and approved. */
    private fun shared(channel: String, row: Row) {
        val them = members.getValue(channel)[1]
        val id = propose("parth", add(channel, row))
        talk()
        yes(them, channel, id)
        talk()
        assertEquals(ChangeState.Applied, state("parth", channel, id))
    }

    // --- Approval ------------------------------------------------------------------------------

    @Test
    fun `an entry counts for nobody until the other person approves it, and then for both`() {
        connect("r")
        val id = propose("parth", add("r", row("a", 500)))
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
        assertEquals(ChangeState.Waiting, state("rondu", "r", id))
        yes("rondu", "r", id)
        talk()
        assertEquals(listOf(500L, -500L), balances("r"))
        assertTrue("it came from the other person", side("rondu", "r").rows.getValue("a").fromPeer)
        assertFalse(side("parth", "r").rows.getValue("a").fromPeer)
    }

    @Test
    fun `a No leaves both ledgers as they were`() {
        connect("r")
        val id = propose("parth", add("r", row("a", 500)))
        talk()
        no("rondu", "r", id)
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
        assertEquals(ChangeState.Declined, state("parth", "r", id))
        assertEquals(ChangeState.Declined, state("rondu", "r", id))
    }

    @Test
    fun `of an answer and a withdrawal, the one the relay numbered first counts`() {
        for (withdrawnFirst in listOf(true, false)) {
            val test = RulesTest()
            with(test) {
                connect("r")
                val id = propose("parth", add("r", row("a", 500)))
                talk()
                act("parth") { withdraw("r", id, around) }
                yes("rondu", "r", id)
                (if (withdrawnFirst) listOf("parth", "rondu") else listOf("rondu", "parth")).forEach { post(it, "r") }
                talk()
                val expected = if (withdrawnFirst) ChangeState.Withdrawn else ChangeState.Applied
                assertEquals(listOf(expected, expected), listOf(state("parth", "r", id), state("rondu", "r", id)))
                assertEquals(if (withdrawnFirst) listOf(0L, 0L) else listOf(500L, -500L), balances("r"))
            }
        }
    }

    /** The app never does this, but an altered one could. */
    @Test
    fun `nobody can approve their own`() {
        connect("r")
        val id = propose("parth", add("r", row("a", 500)))
        act("parth", "r") { send(Op.Answer(yes = listOf(id)), around) }
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
        assertEquals(ChangeState.Waiting, state("rondu", "r", id))
    }

    @Test
    fun `nobody can have the last word on their own move's other half, or withdraw what isn't theirs`() {
        connect("r")
        val id = propose("parth", add("r", row("a", 500)))
        talk()
        act("rondu", "r") { send(Op.Withdraw(id), around).send(Op.Decide(id, apply = true), around) }
        talk()
        assertEquals(ChangeState.Waiting, state("parth", "r", id))
        assertEquals(listOf(0L, 0L), balances("r"))
    }

    @Test
    fun `something never sent is taken back without a word`() {
        connect("r")
        val before = log.getValue("r").size
        val id = propose("parth", add("r", row("a", 500)))
        act("parth") { withdraw("r", id, around) }
        talk()
        assertEquals(before, log.getValue("r").size)
        assertEquals(ChangeState.Withdrawn, state("parth", "r", id))
        assertNull(state("rondu", "r", id))
    }

    // --- Entries both have ---------------------------------------------------------------------

    @Test
    fun `of two changes to one entry at once, the first waits and the second is void on both phones`() {
        connect("r")
        shared("r", row("a", 500))
        val first = propose("parth", Part("r", What.Edit, listOf(side("parth", "r").editLine(row("a", 600))!!)))
        val second = propose("rondu", Part("r", What.Delete, listOf(side("rondu", "r").removeLine("a")!!)))
        post("parth", "r")
        post("rondu", "r")
        talk()
        assertEquals(ChangeState.Waiting, state("rondu", "r", first))
        assertEquals(ChangeState.Void, state("rondu", "r", second))
        assertNull("a void change is never shown", state("parth", "r", second))
        assertEquals(Refusal.EntryWaits, refused("rondu", Part("r", What.Delete, listOf(side("rondu", "r").removeLine("a")!!))))
    }

    @Test
    fun `a change to an amount that isn't the latest one does nothing`() {
        connect("r")
        shared("r", row("a", 500))
        val edit = propose("parth", Part("r", What.Edit, listOf(side("parth", "r").editLine(row("a", 600))!!)))
        talk()
        yes("rondu", "r", edit)
        talk()
        // The app never sends this. It would mean that the two phones had stopped agreeing.
        val late = Op.Change("late", What.Edit, listOf(Line.Put("a", base = 1, amountMinor = 900, timestamp = null, note = null)))
        val before = side("rondu", "r")
        act("rondu") { receive("r", before.cursor + 1, Arrived.Theirs(Message(before.heard + 1, null, late)), around) }
        assertNull(state("rondu", "r", "late"))
        assertEquals(-600L, side("rondu", "r").balanceMinor)
    }

    @Test
    fun `changing an amount leaves the other person's own words alone`() {
        val at = clock
        connect("r", mine = listOf(row("a", 500, "Dinner at Toit")), theirs = listOf(row("b", -500, "toit", at + 1000)))
        assertEquals("one debt, counted once", listOf(500L, -500L), balances("r"))
        val id = propose("rondu", Part("r", What.Edit, listOf(side("rondu", "r").editLine(side("rondu", "r").rows.getValue("b").copy(amountMinor = -600))!!)))
        talk()
        yes("parth", "r", id)
        talk()
        assertEquals(Row("a", 600, at, "Dinner at Toit"), side("parth", "r").rows.getValue("a"))
        assertEquals(Row("b", -600, at + 1000, "toit"), side("rondu", "r").rows.getValue("b"))
    }

    @Test
    fun `a deleted entry goes from both, and a late change to it does nothing`() {
        connect("r")
        shared("r", row("a", 500))
        val id = propose("rondu", Part("r", What.Delete, listOf(side("rondu", "r").removeLine("a")!!)))
        talk()
        yes("parth", "r", id)
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
        act("rondu", "r") { send(Op.Change("late", What.Delete, listOf(com.kg.merapaisa.sync.wire.Line.Remove("a", 1))), around) }
        talk()
        assertNull(state("parth", "r", "late"))
    }

    // --- The first connection ------------------------------------------------------------------

    @Test
    fun `entries only one person has are offered, and stay where they are after a No`() {
        connect("r", mine = listOf(row("a", 500)), theirs = listOf(row("b", -900, at = clock + 1)))
        assertEquals("each keeps counting its own", listOf(500L, -900L), balances("r"))
        val (theirs) = side("parth", "r").toAnswer()
        val (mine) = side("rondu", "r").toAnswer()
        yes("parth", "r", theirs.id)
        no("rondu", "r", mine.id)
        talk()
        assertEquals(listOf(1_400L, -900L), balances("r"))
        assertEquals(mapOf("a" to Mark.Kept), side("parth", "r").marks)
        // It can be offered again, and they can change their mind.
        val again = propose("parth", side("parth", "r").offerPart("a", around)!!)
        talk()
        yes("rondu", "r", again)
        talk()
        assertEquals(listOf(1_400L, -1_400L), balances("r"))
        assertTrue(side("parth", "r").marks.isEmpty())
    }

    @Test
    fun `an entry with two amounts takes whichever is approved, on one row each`() {
        connect("r", mine = listOf(row("a", 500)), theirs = listOf(row("a", -700)))
        assertEquals(1, side("parth", "r").toAnswer().size)
        yes("parth", "r", side("parth", "r").toAnswer().single().id)
        talk()
        assertEquals(listOf(700L, -700L), balances("r"))
        assertTrue("the other amount isn't asked about any more", side("rondu", "r").toAnswer().isEmpty())
    }

    @Test
    fun `what they folded into an opening balance can't be offered to them`() {
        connect("r", mine = listOf(row("a", 500)), theirs = listOf(row("o", -500, kind = Kind.Opening)), cleared = setOf("a"))
        assertEquals(mapOf("a" to Mark.CountedThere), side("parth", "r").marks)
        assertEquals(Refusal.Nothing, refused("parth", side("parth", "r").offerPart("a", around)!!))
    }

    @Test
    fun `recorded while the two phones compare, an entry goes out right after`() {
        connect("r")
        act("parth", "r") { askToCompare(around) }
        post("parth", "r")
        read("parth", "r")
        assertEquals(Stage.Matching, side("parth", "r").stage)
        propose("parth", add("r", row("a", 500)))
        assertEquals(Refusal.Comparing, refused("parth", Part("r", What.Settle, listOf(row("x", 1).asNewLine()))))
        talk()
        assertEquals(listOf("a"), side("rondu", "r").toAnswer().flatMap { c -> c.lines.map { it.uid } })
    }

    @Test
    fun `a long history goes in parts and is put together again`() {
        val rows = (1..1_500).map { row("a$it", it.toLong(), "Lunch number $it at the usual place", clock + it) }
        connect("r", mine = rows, theirs = rows.map { it.copy(amountMinor = -it.amountMinor) })
        assertTrue(log.getValue("r").count { it.third.op is Op.History && it.first == "parth" } > 5)
        assertEquals(1_500, side("rondu", "r").entries.size)
        assertEquals(Stage.Active, side("rondu", "r").stage)
        assertTrue(side("parth", "r").toAnswer().isEmpty())
    }

    @Test
    fun `an entry no message may carry stays here and holds nothing up`() {
        connect("r", mine = listOf(row("long", 500, "x".repeat(501)), row("a", 300)))
        assertEquals(listOf("a"), side("rondu", "r").toAnswer().flatMap { c -> c.lines.map { it.uid } })
        assertEquals(Refusal.TooLong, refused("parth", side("parth", "r").offerPart("long", around)!!))
        assertEquals(Refusal.TooLong, refused("parth", add("r", row("b", 100, "x".repeat(501)))))
    }

    @Test
    fun `an entry they call what you call one of your own gets a row beside it`() {
        val ways = listOf(false, true).flatMap { kept -> listOf(false, true).map { counted -> kept to counted } }
        for ((keptByParth, countedByParth) in ways) with(RulesTest()) {
            // Both call it "a", and it is "b" in Rondu's own ledger.
            connect("r", mine = listOf(row("a", 500)), theirs = listOf(row("b", -500)))
            assertEquals("b", side("rondu", "r").entries.getValue("a").localUid)
            // An old backup on Parth's phone has some other entry under that name.
            act("parth", "r") {
                replaced(mapOf("b" to row("b", 300, "Chai", at = clock + 1)), if (countedByParth) setOf("a") else emptySet(), around)
                    .let { if (keptByParth) it.copy(marks = mapOf("b" to Mark.Kept)) else it }
            }
            talk()
            // Offered by the comparing and declined, or not offered by it at all. Then Parth asks.
            side("rondu", "r").toAnswer().forEach { no("rondu", "r", it.id) }
            talk()
            propose("parth", side("parth", "r").offerPart("b", around)!!)
            talk()
            yes("rondu", "r", side("rondu", "r").toAnswer().single().id)
            talk()
            assertEquals("Rondu's own 500 is still there", listOf(300L, -800L), balances("r"))
            if (countedByParth) return@with
            yes("parth", "r", side("parth", "r").toAnswer().single().id)
            talk()
            assertEquals(listOf(800L, -800L), balances("r"))
            assertEquals(setOf("a", "b"), side("rondu", "r").entries.keys)
            assertTrue("a name is kept only while it is needed", side("rondu", "r").names.isEmpty())
        }
    }

    @Test
    fun `an entry they declined is offered again under the name both know it by`() {
        connect("r", mine = listOf(row("a", 500)), theirs = listOf(row("b", -500)))
        act("parth", "r") { replaced(emptyMap(), emptySet(), around) }
        talk()
        no("parth", "r", side("parth", "r").toAnswer().single().id)
        talk()
        assertEquals(mapOf("b" to "a"), side("rondu", "r").names)
        val again = propose("rondu", side("rondu", "r").offerPart("b", around)!!)
        talk()
        assertEquals("a", side("parth", "r").changes.getValue(again).lines.single().uid)
        yes("parth", "r", again)
        talk()
        assertEquals(listOf(500L, -500L), balances("r"))
        assertEquals(setOf("b"), side("rondu", "r").rows.keys)
    }

    // --- The same thing typed twice ------------------------------------------------------------

    @Test
    fun `two entries for one dinner become one, whoever says so`() {
        connect("r")
        val mine = propose("parth", add("r", row("a", 200, "Lunch")))
        val theirs = propose("rondu", add("r", row("b", -200, "lunch!")))
        talk()
        act("parth") { sayTheSame("r", theirs, mine, around) }
        act("rondu") { sayTheSame("r", mine, theirs, around) }
        talk()
        assertEquals(listOf(200L, -200L), balances("r"))
        assertEquals(1, side("parth", "r").rows.size)
        assertEquals("the first in the relay's order is the one kept", setOf("b"), side("rondu", "r").entries.keys)
    }

    @Test
    fun `an entry they had before is the same one you record now, and stays one row`() {
        connect("r", theirs = listOf(row("b", -200)))
        val id = propose("parth", add("r", row("a", 200)))
        talk()
        val offer = side("rondu", "r").changes.values.single { it.mine }.id
        act("rondu") { sayTheSame("r", id, offer, around) }
        talk()
        assertEquals(listOf(200L, -200L), balances("r"))
        assertEquals("Rondu's own row stands for it", setOf("b"), side("rondu", "r").rows.keys)
        assertEquals(ChangeState.Dropped, state("parth", "r", offer))
    }

    // --- Settle up and Reverse -----------------------------------------------------------------

    @Test
    fun `Settle up ends at zero on both phones, with what only one of them counts`() {
        connect("r", mine = listOf(row("a", 500), row("b", 300, at = clock + 1)))
        val ids = side("rondu", "r").toAnswer().associate { it.lines.single().uid to it.id }
        assertEquals(Refusal.OffersWait, refused("parth", Part("r", What.Settle, listOf(row("x", -1).asNewLine()))))
        yes("rondu", "r", ids.getValue("a"))
        no("rondu", "r", ids.getValue("b"))
        talk()
        assertEquals(listOf(800L, -500L), balances("r"))
        val settle = propose("parth", side("parth", "r").settlePart(row("z", 0, "Settled"))!!)
        assertEquals(Refusal.SettleUpWaits, refused("parth", Part("r", What.Settle, listOf(row("x", -1).asNewLine()))))
        talk()
        assertEquals("only what both count is asked about", 500L, side("rondu", "r").changes.getValue(settle).lines.single().amountMinor)
        yes("rondu", "r", settle)
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
        assertEquals("closed here, so it can never count there", Mark.Closed, side("parth", "r").marks["b"])
        assertEquals(Refusal.Nothing, refused("parth", side("parth", "r").offerPart("b", around)!!))
    }

    @Test
    fun `Settle up closes a move that everyone has approved, before the relay has numbered it`() {
        connect("r")
        connect("s")
        shared("r", row("a", 500))
        val id = move()
        talk()
        yes("rondu", "r", id)
        yes("sasti", "s", id)
        listOf("r" to "rondu", "s" to "sasti").forEach { (channel, who) -> post(who, channel); read("parth", channel) }
        assertEquals(ChangeState.Decided, state("parth", "r", id))
        assertEquals(400L, side("parth", "r").balanceMinor)
        val settle = propose("parth", side("parth", "r").settlePart(row("z", 0))!!)
        talk()
        yes("rondu", "r", settle)
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
    }

    @Test
    fun `two Settle ups at once can't push a balance past zero`() {
        connect("r")
        shared("r", row("a", 500))
        val first = propose("parth", side("parth", "r").settlePart(row("z1", 0))!!)
        val second = propose("rondu", side("rondu", "r").settlePart(row("z2", 0))!!)
        talk()
        assertEquals(ChangeState.Void, state("rondu", "r", second))
        yes("rondu", "r", first)
        yes("parth", "r", second)
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
    }

    @Test
    fun `a Reverse holds what it covers, and closes what only this phone has`() {
        connect("r", mine = listOf(row("k", 70)))
        no("rondu", "r", side("rondu", "r").toAnswer().single().id)
        talk()
        shared("r", row("a", 500, at = clock + 1))
        val here = side("parth", "r")
        val part = here.reversePart(here.rows.values.toList(), row("z", 0, "Reversed"), "z2")!!
        assertEquals(setOf(Cover("a", 1), Cover("k", 0)), part.covers.toSet())
        val id = propose("parth", part)
        assertEquals(setOf("a", "k"), phones.getValue("parth").heldRows(1))
        talk()
        assertEquals("what only Parth has isn't Rondu's business", listOf(Cover("a", 1)), side("rondu", "r").changes.getValue(id).covers)
        assertEquals(Refusal.EntryWaits, refused("rondu", Part("r", What.Delete, listOf(side("rondu", "r").removeLine("a")!!))))
        yes("rondu", "r", id)
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
        assertEquals(-70L, side("parth", "r").rows.getValue("z2").amountMinor)
    }

    /** Both have typed the same entry with two amounts, and neither took the other's. */
    private fun twoAmounts() {
        connect("r", mine = listOf(row("a", 500)), theirs = listOf(row("a", -700, at = clock + 2)))
        no("parth", "r", side("parth", "r").toAnswer().single().id)
        no("rondu", "r", side("rondu", "r").toAnswer().single().id)
        talk()
        shared("r", row("b", 100, "Chai", at = clock + 1))
        assertEquals(listOf(600L, -800L), balances("r"))
    }

    @Test
    fun `their amount for an entry that a Reverse is about to close gets a row of its own`() {
        twoAmounts()
        val here = side("parth", "r")
        val reverse = propose("parth", here.reversePart(here.rows.values.toList(), row("z", 0), "z2")!!)
        val again = propose("rondu", side("rondu", "r").offerPart("a", around)!!)
        talk()
        yes("parth", "r", again)
        talk()
        assertEquals("his own 500 is still there, beside Rondu's 700", listOf(1_300L, -800L), balances("r"))
        yes("rondu", "r", reverse)
        talk()
        assertEquals("the 500 is closed, and what both count is left", listOf(700L, -700L), balances("r"))
    }

    @Test
    fun `Settle up closes your amount for an entry they are offering you another one for`() {
        twoAmounts()
        val settle = propose("rondu", side("rondu", "r").settlePart(row("z", 0))!!)
        talk()
        val again = propose("parth", side("parth", "r").offerPart("a", around)!!)
        talk()
        yes("parth", "r", settle)
        talk()
        assertEquals(0L, side("rondu", "r").balanceMinor)
        yes("rondu", "r", again)
        talk()
        assertEquals(listOf(500L, -500L), balances("r"))
    }

    @Test
    fun `a Reverse doesn't close again what a Settle up closed while it waited`() {
        connect("r", mine = listOf(row("k", 70)))
        no("rondu", "r", side("rondu", "r").toAnswer().single().id)
        talk()
        shared("r", row("a", 500, at = clock + 1))
        shared("r", row("b", 50, "Chai", at = clock + 2))
        val here = side("parth", "r")
        val reverse = propose("parth", here.reversePart(listOf("a", "k").map { here.rows.getValue(it) }, row("z", 0), "z2")!!)
        val settle = propose("rondu", side("rondu", "r").settlePart(row("y", 0))!!)
        talk()
        yes("parth", "r", settle)
        yes("rondu", "r", reverse)
        talk()
        assertEquals(listOf(-500L, 500L), balances("r"))
    }

    @Test
    fun `what was closed here isn't matched when the histories are compared again`() {
        connect("r", mine = listOf(row("a", 500)), theirs = listOf(row("a", -700)))
        no("parth", "r", side("parth", "r").toAnswer().single().id)
        no("rondu", "r", side("rondu", "r").toAnswer().single().id)
        talk()
        act("parth", "r") { closeAlone(rows.values.toList(), row("z", 0, "Settled")) }
        // Rondu changes theirs to what Parth had. It is the same entry with the same amount now.
        act("rondu", "r") { copy(rows = rows.mapValues { it.value.copy(amountMinor = -500) }) }
        act("rondu", "r") { askToCompare(around) }
        talk()
        assertEquals(listOf(0L, -500L), balances("r"))
        assertEquals(Mark.Closed, side("parth", "r").marks["a"])
        assertTrue(side("parth", "r").entries.isEmpty())
    }

    @Test
    fun `an entry held on two rows is still told apart when the histories are compared again`() {
        twoAmounts()
        val here = side("rondu", "r")
        propose("rondu", here.reversePart(here.rows.values.toList(), row("z", 0), "z2")!!)
        val again = propose("parth", side("parth", "r").offerPart("a", around)!!)
        talk()
        yes("rondu", "r", again)
        talk()
        act("parth", "r") { askToCompare(around) }
        talk()
        assertEquals(listOf(600L, -1_300L), balances("r"))
        assertEquals(mapOf("a" to 500L, "b" to 100L), side("parth", "r").entries.mapValues { it.value.amountMinor })
        assertEquals(mapOf("a" to -500L, "b" to -100L), side("rondu", "r").entries.mapValues { it.value.amountMinor })
        assertTrue(members.getValue("r").all { side(it, "r").toAnswer().isEmpty() })
    }

    // --- Moves ---------------------------------------------------------------------------------

    private fun move(amount: Long = 100): String = propose(
        "parth",
        Part("r", What.Move, listOf(row("m1", -amount, "Moved to Sasti", kind = Kind.Move, moveId = "m").asNewLine())),
        Part("s", What.Move, listOf(row("m2", amount, "Moved from Rondu", kind = Kind.Move, moveId = "m").asNewLine(sentNote = "From a friend")))
    )

    @Test
    fun `a move counts for nobody until both have approved it`() {
        connect("r")
        connect("s")
        val id = move()
        talk()
        yes("rondu", "r", id)
        talk()
        assertEquals(listOf(0L, 0L, 0L, 0L), balances("r") + balances("s"))
        assertEquals("Rondu sees that someone else still has to answer", ChangeState.Approved, state("rondu", "r", id))
        yes("sasti", "s", id)
        talk()
        assertEquals(listOf(-100L, 100L, 100L, -100L), balances("r") + balances("s"))
        assertEquals("Sasti reads what Parth chose to say", "From a friend", side("sasti", "s").rows.getValue("m2").note)
        assertEquals("Moved from Rondu", side("parth", "s").rows.getValue("m2").note)
        assertEquals("and never the move's own id", "", side("sasti", "s").rows.getValue("m2").moveId)
    }

    @Test
    fun `one No, or a change of mind, and no part of a move happens`() {
        for (declined in listOf(true, false)) with(RulesTest()) {
            connect("r")
            connect("s")
            val id = move()
            talk()
            yes("rondu", "r", id)
            talk()
            if (declined) no("sasti", "s", id) else act("parth") { withdraw("s", id, around) }
            talk()
            assertEquals(listOf(0L, 0L, 0L, 0L), balances("r") + balances("s"))
            assertEquals(ChangeState.Dropped, state("rondu", "r", id))
            assertTrue(phones.values.all { p -> p.sides.values.all { it.heldRows().isEmpty() } })
        }
    }

    @Test
    fun `that a move won't happen is said once, whatever arrives meanwhile`() {
        connect("r")
        connect("s")
        val id = move()
        talk()
        yes("rondu", "r", id)
        no("sasti", "s", id)
        propose("rondu", add("r", row("b", 50)))
        listOf("r" to "rondu", "s" to "sasti").forEach { (channel, who) -> post(who, channel) }
        read("parth", "s")
        read("parth", "r")
        assertEquals(1, side("parth", "r").outbox.count { it.op is Op.Decide })
        talk()
        assertEquals(ChangeState.Dropped, state("rondu", "r", id))
    }

    @Test
    fun `someone who isn't connected needs no yes, and their half waits with the rest`() {
        connect("r")
        act("parth") { copy(ledgers = mapOf(3L to mapOf("x" to row("x", 50)))) }
        val id = propose(
            "parth",
            Part("r", What.Move, listOf(row("m1", -100, kind = Kind.Move, moveId = "m").asNewLine())),
            loose = listOf(Loose(3, row("m2", 100, kind = Kind.Move, moveId = "m").asNewLine()))
        )
        talk()
        assertEquals(setOf("x"), phones.getValue("parth").ledgers.getValue(3).keys)
        assertEquals(setOf("m2"), phones.getValue("parth").heldRows(3))
        yes("rondu", "r", id)
        talk()
        assertEquals(setOf("x", "m2"), phones.getValue("parth").ledgers.getValue(3).keys)
        assertEquals(listOf(-100L, 100L), balances("r"))
        assertTrue(phones.getValue("parth").loose.isEmpty())
    }

    @Test
    fun `deleting your half of someone else's move asks the third person too`() {
        connect("r")
        connect("s")
        val id = move()
        talk()
        yes("rondu", "r", id)
        yes("sasti", "s", id)
        talk()
        val delete = propose("rondu", Part("r", What.Delete, listOf(side("rondu", "r").removeLine("m1")!!)))
        talk()
        assertEquals(Decider.Me, side("parth", "r").changes.getValue(delete).decider)
        yes("parth", "r", delete)
        assertTrue("a plain yes would leave the other half behind", side("parth", "r").outbox.isEmpty())
        val rest = Part("s", What.Delete, listOf(side("parth", "s").removeLine("m2")!!))
        act("parth") { (approveAndAsk("r", delete, listOf(rest), emptyList(), around) as Proposed.Ok).phone }
        assertTrue("Sasti is asked only once Rondu can't take it back", side("parth", "s").outbox.isEmpty())
        talk()
        assertEquals(listOf(-100L, 100L, 100L, -100L), balances("r") + balances("s"))
        yes("sasti", "s", delete)
        talk()
        assertEquals(listOf(0L, 0L, 0L, 0L), balances("r") + balances("s"))
    }

    /** Whoever made it asks the other people in it, so both phones have to think the same of that. */
    @Test
    fun `after comparing again the two phones still know who made a move`() {
        connect("r")
        val id = propose(
            "rondu",
            Part("r", What.Move, listOf(row("q1", -100, kind = Kind.Move, moveId = "q").asNewLine())),
            loose = listOf(Loose(3, row("q2", 100, kind = Kind.Move, moveId = "q").asNewLine()))
        )
        talk()
        yes("parth", "r", id)
        talk()
        repeat(2) {
            assertTrue(side("rondu", "r").entries.getValue("q1").hub)
            assertFalse("the inviter didn't make it", side("parth", "r").entries.getValue("q1").hub)
            clock += 2 * 24 * 60 * 60 * 1000L
            act("parth", "r") { askToCompare(around) }
            talk()
        }
        val delete = propose("parth", Part("r", What.Delete, listOf(side("parth", "r").removeLine("q1")!!)))
        talk()
        assertEquals(Decider.Me, side("rondu", "r").changes.getValue(delete).decider)
    }

    // --- Remove connection ---------------------------------------------------------------------

    @Test
    fun `after Remove connection nothing more counts, and what you recorded can be kept`() {
        connect("r")
        shared("r", row("a", 500))
        val waiting = propose("rondu", add("r", row("b", -200)))
        talk()
        act("parth") { remove("r", around) }
        yes("parth", "r", waiting)
        propose("rondu", add("r", row("c", -300)))
        talk()
        assertEquals(listOf(Stage.Left, Stage.PeerLeft), members.getValue("r").map { side(it, "r").stage })
        assertEquals(listOf(500L, -500L), balances("r"))
        assertEquals("only Rondu is asked, about Rondu's own", 0, side("parth", "r").leftWaiting().size)
        val left = side("rondu", "r").leftWaiting()
        assertEquals(listOf(-200L, -300L), left.map { it.lines.single().amountMinor })
        act("rondu", "r") { keepLeftWaiting(setOf(left.first().id)) }
        assertEquals(listOf(500L, -700L), balances("r"))
        assertTrue(side("rondu", "r").leftWaiting().isEmpty())
    }

    @Test
    fun `an approval the relay had numbered before the connection went still counts on both`() {
        connect("r")
        val id = propose("parth", add("r", row("a", 500)))
        talk()
        yes("rondu", "r", id)
        post("rondu", "r")
        act("parth") { remove("r", around) }
        talk()
        assertEquals(listOf(500L, -500L), balances("r"))
    }

    @Test
    fun `taken back before the connection went, it is taken back on both phones`() {
        connect("r")
        connect("s")
        val id = move()
        talk()
        yes("rondu", "r", id)
        yes("sasti", "s", id)
        talk()
        val delete = propose("rondu", Part("r", What.Delete, listOf(side("rondu", "r").removeLine("m1")!!)))
        talk()
        val rest = Part("s", What.Delete, listOf(side("parth", "s").removeLine("m2")!!))
        act("parth") { (approveAndAsk("r", delete, listOf(rest), emptyList(), around) as Proposed.Ok).phone }
        act("rondu") { withdraw("r", delete, around) }
        post("rondu", "r")
        act("parth") { remove("r", around) }
        talk()
        assertEquals(ChangeState.Withdrawn, state("rondu", "r", delete))
        assertEquals(ChangeState.Withdrawn, state("parth", "r", delete))
        assertEquals("the move stands", listOf(-100L, 100L, 100L, -100L), balances("r") + balances("s"))
        assertTrue(side("parth", "s").heldRows().isEmpty())
    }

    // --- When something is wrong ---------------------------------------------------------------

    @Test
    fun `after a message from a later version everything waits for the update`() {
        connect("r")
        val id = propose("parth", add("r", row("a", 500)))
        post("parth", "r")
        act("rondu", "r") { waitForUpdate() }
        val before = side("rondu", "r")
        act("rondu") { receive("r", before.cursor + 1, Arrived.Own("x"), around) }
        assertEquals(before, side("rondu", "r"))
        act("rondu", "r") { updated() }
        talk()
        assertEquals(ChangeState.Waiting, state("rondu", "r", id))
    }

    @Test
    fun `two phones that count differently compare by themselves, at most once a day`() {
        connect("r")
        shared("r", row("a", 500))
        // Nothing the app does can cause this. It is here to be found if something ever does.
        act("rondu", "r") { copy(entries = entries.mapValues { it.value.copy(amountMinor = -400) }, tallies = listOf(tallies.last().copy(sumMinor = -400))) }
        propose("parth", add("r", row("b", 100)))
        talk()
        assertTrue(side("rondu", "r").wantsCompare)
        assertEquals("it has just compared", side("rondu", "r"), side("rondu", "r").compareIfNeeded(around))
        clock += COMPARE_EVERY_MS
        act("rondu", "r") { compareIfNeeded(around) }
        talk()
        assertFalse(side("rondu", "r").wantsCompare)
        assertEquals(500L, side("parth", "r").entries.getValue("a").amountMinor)
        assertEquals(-500L, side("rondu", "r").entries.getValue("a").amountMinor)
    }

    @Test
    fun `a comparing makes good what was missed while it ran`() {
        connect("r")
        shared("r", row("a", 500))
        act("parth", "r") { askToCompare(around) }
        post("parth", "r")
        read("rondu", "r")
        assertEquals(Stage.Matching, side("rondu", "r").stage)
        act("rondu", "r") { copy(wantsCompare = true) }
        talk()
        assertEquals(Stage.Active, side("rondu", "r").stage)
        assertFalse(side("rondu", "r").wantsCompare)
    }

    @Test
    fun `an entry approved just before a phone lost its place isn't asked about again`() {
        connect("r")
        propose("parth", add("r", row("a", 500)))
        talk()
        yes("rondu", "r", side("rondu", "r").toAnswer().single().id)
        post("rondu", "r")
        read("rondu", "r")
        // Parth was away for a month, and the relay no longer has the yes.
        act("parth") { caughtUp("r", log.getValue("r").size.toLong(), closed = false, around) }
        assertEquals(Stage.Lost, side("parth", "r").stage)
        talk()
        assertEquals(listOf(500L, -500L), balances("r"))
        assertTrue(side("parth", "r").toAnswer().isEmpty() && side("rondu", "r").toAnswer().isEmpty())
    }

    @Test
    fun `an entry taken back isn't offered again because the histories were compared`() {
        connect("r")
        val id = propose("parth", add("r", row("a", 500)))
        talk()
        act("parth") { withdraw("r", id, around) }
        // Rondu's request gets its number first.
        act("rondu", "r") { askToCompare(around) }
        post("rondu", "r")
        read("parth", "r")
        talk()
        assertEquals(ChangeState.Withdrawn, state("parth", "r", id))
        assertTrue(side("rondu", "r").toAnswer().isEmpty())
        assertTrue(side("parth", "r").heldRows().isEmpty())
    }

    @Test
    fun `only the inviter's phone says which entries are one debt`() {
        connect("r", mine = listOf(row("a", 500)), theirs = listOf(row("b", -500)))
        assertEquals(listOf("parth"), log.getValue("r").filter { it.third.op is Op.Pairs }.map { it.first })
        assertEquals(setOf("a"), side("rondu", "r").entries.keys)
    }

    @Test
    fun `no two connections call an offer the same`() {
        connect("r", theirs = listOf(row("a", -500)))
        connect("s", theirs = listOf(row("b", -500)))
        val ids = listOf("r", "s").map { side("parth", it).toAnswer().single().id }
        assertEquals(2, ids.toSet().size)
    }

    @Test
    fun `the same message handed over twice counts once`() {
        connect("r")
        act("parth", "r") { askToCompare(around) }
        talk()
        val before = side("rondu", "r")
        assertEquals(Stage.Active, before.stage)
        val again = log.getValue("r").last { it.third.op is Op.Compare }.third
        act("rondu") { receive("r", before.cursor + 1, Arrived.Theirs(again), around) }
        assertEquals(before.copy(cursor = before.cursor + 1), side("rondu", "r"))
    }
}
