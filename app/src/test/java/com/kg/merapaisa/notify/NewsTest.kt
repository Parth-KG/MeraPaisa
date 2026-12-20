package com.kg.merapaisa.notify

import com.kg.merapaisa.sync.Ending
import com.kg.merapaisa.sync.Handset
import com.kg.merapaisa.sync.Outcome
import com.kg.merapaisa.sync.connect
import com.kg.merapaisa.sync.everyoneCatchesUp
import com.kg.merapaisa.sync.memoryHandset
import com.kg.merapaisa.sync.relay.FakeRelay
import com.kg.merapaisa.sync.relay.PretendNetwork
import com.kg.merapaisa.sync.rules.Dispute
import com.kg.merapaisa.sync.rules.News
import com.kg.merapaisa.sync.rules.Told
import com.kg.merapaisa.sync.store.toRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** What each thing somebody does makes the other phone say, from the tap to the words. */
class NewsTest {
    private val relay = FakeRelay(System.currentTimeMillis())
    private val network = PretendNetwork(relay)
    private val asha = memoryHandset("Asha", network)
    private val you = memoryHandset("Parth", network)
    private var ashaHere = 0L
    private var youThere = 0L

    @Before
    fun connected() {
        ashaHere = you.add("Asha")
        youThere = asha.add("Parth")
        connect(asha, youThere, you, ashaHere, network)
        everyoneCatchesUp(asha, you)
        assertEquals("You're connected. What either of you records now shows on both phones.", you.said())
        assertEquals("one for each", listOf(Told.Connected), asha.news.map { it.what })
        asha.news.clear()
    }

    private fun Handset.said(): String = news.joinToString(" | ") { NewsWords(if (this === you) "Asha" else "Parth", "INR").of(it) }.also { news.clear() }

    private fun sync() {
        relay.now += 60_000
        everyoneCatchesUp(asha, you)
    }

    private fun Handset.theirs() = if (this === you) ashaHere else youThere
    private fun Handset.uid(note: String) = side(theirs()).shown.entries.values.single { (it.now.row ?: it.before?.row)?.note == note }.uid
    private fun Handset.row(note: String) = home.run { home.people.getTransactionsForPersonNow(theirs()) }.single { it.note == note }
    private fun Handset.edits(note: String, minor: Long, to: String = note) = home.run { home.ledger.editTransaction(row(note).copy(amountMinor = minor, note = to)) }
    private fun Handset.deletes(note: String) = home.run { home.ledger.deleteTransaction(row(note)) }
    private fun Handset.disputes(note: String, whole: Boolean = true) = assertEquals(Outcome.Done, home.run { home.gate.dispute(theirs(), uid(note), whole) })

    /** Asha's lunch, which this phone has been told of. */
    private fun lunch() {
        asha.records(youThere, 20_000, "lunch")
        sync()
        you.news.clear()
    }

    /** This phone's own, which Asha has. */
    private fun cab() {
        you.records(ashaHere, 20_000, "cab")
        sync()
        asha.news.clear()
    }

    @Test
    fun `an entry says which way it goes`() {
        asha.records(youThere, 20_000, "lunch")
        sync()
        assertEquals(Dispute.Entry, you.news.single().disputes)
        assertEquals("Asha recorded ₹200 you owe them: lunch", you.said())
        asha.records(youThere, -5_000, "half of it")
        sync()
        assertEquals("a payment isn't a debt", "Asha recorded ₹50 you paid them: half of it", you.said())
        asha.records(youThere, -50_000)
        sync()
        asha.records(youThere, -1_000)
        sync()
        asha.records(youThere, 10_000, "back")
        sync()
        assertEquals("Asha recorded ₹500 they owe you. | Asha recorded ₹10 they owe you. | Asha recorded ₹100 they paid you: back", you.said())
        assertEquals("nobody is told of what they did themselves", "", asha.said())
    }

    @Test
    fun `a change says what it was`() {
        lunch()
        asha.edits("lunch", 25_000)
        sync()
        assertEquals(Dispute.Change, you.news.single().disputes)
        assertEquals("Asha changed lunch from ₹200 to ₹250.", you.said())
        asha.edits("lunch", 25_000, "dinner")
        sync()
        assertEquals("Asha changed the note on ₹250 from lunch to dinner.", you.said())
        asha.edits("dinner", -25_000)
        sync()
        assertEquals("Asha turned ₹250 for dinner the other way round.", you.said())
        asha.edits("dinner", -25_000, "")
        sync()
        asha.edits("", -30_000)
        sync()
        assertEquals("Asha removed the note from ₹250 for dinner. | Asha changed ₹250 to ₹300.", you.said())
    }

    @Test
    fun `they can change what this phone recorded`() {
        cab()
        asha.edits("cab", -15_000)
        sync()
        assertEquals(Dispute.Change, you.news.single().disputes)
        assertEquals("Asha changed cab from ₹200 to ₹150.", you.said())
    }

    @Test
    fun `a delete`() {
        lunch()
        asha.deletes("lunch")
        sync()
        assertEquals(Dispute.Change, you.news.single().disputes)
        assertEquals("Asha deleted ₹200 for lunch.", you.said())
    }

    @Test
    fun `settle up and reverse`() {
        lunch()
        asha.home.run { asha.home.ledger.settle(youThere) }
        sync()
        assertEquals(Dispute.Entry, you.news.single().disputes)
        assertEquals("Asha settled up, so you're even.", you.said())
        asha.home.run { asha.home.ledger.rollbackTo(youThere, 0) }
        sync()
        assertEquals("nothing is owed either way", "", you.said())
        asha.records(youThere, 20_000, "tea")
        asha.records(youThere, 5_000, "biscuits")
        sync()
        you.news.clear()
        asha.home.run { asha.home.ledger.rollbackTo(youThere, asha.row("tea").timestamp) }
        sync()
        assertEquals(Dispute.Entry, you.news.single().disputes)
        assertEquals("Asha reversed 2 entries. You're even now.", you.said())
    }

    @Test
    fun `a dispute, and how it ends`() {
        cab()
        asha.disputes("cab")
        sync()
        assertNull("it isn't disputed back", you.news.single().disputes)
        assertEquals("Asha disputes ₹200 for cab, so it doesn't count now.", you.said())
        val fixed = you.side(ashaHere).shown.entries.getValue(you.uid("cab")).now.row!!
        you.home.run { you.home.gate.fix(ashaHere, you.uid("cab"), fixed.copy(amountMinor = 15_000)) }
        sync()
        assertEquals("Parth changed ₹200 for cab to ₹150 for you to accept.", asha.said())
        asha.home.run { asha.home.gate.accept(youThere, asha.uid("cab")) }
        sync()
        assertEquals("Asha accepts ₹150 for cab, so it counts now.", you.said())
    }

    @Test
    fun `a dispute that is let go of`() {
        cab()
        asha.disputes("cab")
        sync()
        you.news.clear()
        asha.home.run { asha.home.gate.accept(youThere, asha.uid("cab")) }
        sync()
        assertEquals("Asha no longer disputes ₹200 for cab.", you.said())
        asha.disputes("cab")
        sync()
        you.news.clear()
        you.home.run { you.home.gate.withdraw(ashaHere, you.uid("cab")) }
        sync()
        assertEquals("Parth withdrew ₹200 for cab, so it's gone.", asha.said())
    }

    @Test
    fun `a disputed change`() {
        lunch()
        asha.edits("lunch", 25_000)
        sync()
        you.news.clear()
        you.disputes("lunch", whole = false)
        sync()
        assertEquals("Parth disputes your change to lunch, so ₹200 counts.", asha.said())
        asha.home.run { asha.home.gate.withdraw(youThere, asha.uid("lunch")) }
        sync()
        assertNull("an answer to a dispute is looked at first", you.news.single().disputes)
        assertEquals("Asha withdrew their change to lunch, so ₹200 counts.", you.said())
    }

    @Test
    fun `a disputed delete`() {
        lunch()
        asha.deletes("lunch")
        sync()
        you.news.clear()
        you.disputes("lunch", whole = false)
        sync()
        assertEquals("Parth disputes that you deleted ₹200 for lunch, so it still counts.", asha.said())
        you.home.run { you.home.gate.accept(ashaHere, you.uid("lunch")) }
        sync()
        assertEquals("Parth accepts that you deleted ₹200 for lunch.", asha.said())
        assertEquals(0, you.balance(ashaHere))
    }

    @Test
    fun `a move, taken back, and deleted`() {
        lunch()
        val bilal = asha.add("Bilal")
        asha.home.run { asha.home.ledger.moveDebt(youThere, bilal, 20_000, youOwe = false, words = mapOf(youThere to "Moved")) }
        sync()
        val moved = you.news.single()
        assertEquals(Told.Moved to Dispute.Entry, moved.what to moved.disputes)
        assertEquals("Asha moved a debt of ₹200. You're even now.", you.said())
        fun half() = asha.home.run { asha.home.people.getTransactionsForPersonNow(youThere) }.filter { it.moveId.isNotEmpty() }.maxBy { it.timestamp }
        asha.home.run { asha.home.ledger.takeBackMove(half()) }
        sync()
        assertEquals("Asha took back a move of ₹200. You now owe them ₹200.", you.said())
        asha.home.run { asha.home.ledger.rollbackTo(youThere, half().timestamp) }
        sync()
        assertEquals("Asha put back a move of ₹200. You're even now.", you.said())
        asha.home.run { asha.home.ledger.deleteTransaction(asha.home.people.getTransactionsForPersonNow(youThere).filter { it.moveId.isNotEmpty() }.minBy { it.timestamp }) }
        sync()
        assertEquals("Asha deleted 3 entries. You now owe them ₹200.", you.said())
    }

    @Test
    fun `a move that someone else in it disputes`() {
        lunch()
        val bilal = memoryHandset("Bilal", network)
        val bilalThere = asha.add("Bilal")
        val ashaAtBilals = bilal.add("Asha")
        connect(asha, bilalThere, bilal, ashaAtBilals, network)
        everyoneCatchesUp(asha, bilal)
        asha.home.run { asha.home.ledger.moveDebt(youThere, bilalThere, 20_000, youOwe = false) }
        everyoneCatchesUp(asha, bilal, you)
        you.news.clear()
        val half = bilal.side(ashaAtBilals).shown.entries.values.single()
        bilal.home.run { bilal.home.gate.dispute(ashaAtBilals, half.uid, whole = true) }
        everyoneCatchesUp(bilal, asha, you)
        assertEquals("Someone else disputes a move Asha made, so its ₹200 doesn't count now.", you.said())
        bilal.home.run { bilal.home.gate.accept(ashaAtBilals, half.uid) }
        everyoneCatchesUp(bilal, asha, you)
        assertEquals("A move Asha made is no longer disputed, so its ₹200 counts again.", you.said())
    }

    @Test
    fun `nothing is told twice, or of what came to nothing`() {
        lunch()
        // Both change it at once, and the first to reach the relay counts.
        asha.edits("lunch", 25_000)
        you.edits("lunch", -30_000)
        asha.turn()
        you.turn()
        everyoneCatchesUp(asha, you)
        assertEquals("Asha changed lunch from ₹200 to ₹250.", you.said())
        assertEquals("", asha.said())
    }

    @Test
    fun `a dispute from a notification is of what it showed`() {
        asha.records(youThere, 20_000, "lunch")
        sync()
        val shown = you.news.single()
        asha.edits("lunch", 25_000)
        sync()
        assertEquals("changed since", false, you.disputesShown(shown))
        assertEquals(-25_000, you.balance(ashaHere))
        assertEquals("and nobody is told on a screen", Outcome.Done, you.home.told)
        assertEquals(true, you.disputesShown(you.news.last()))
        assertEquals(-20_000, you.balance(ashaHere))
        assertEquals("only once", false, you.disputesShown(you.news.last()))
    }

    private fun Handset.disputesShown(it: News) =
        home.run { home.gate.disputeSeen(it.personId, it.uid, whole = it.disputes == Dispute.Entry, it.seq) } == Outcome.Done

    @Test
    fun `removing the connection`() {
        lunch()
        asha.home.run { asha.home.gate.remove(youThere) }
        sync()
        assertEquals("Asha removed the connection. Your ledger stays as it is.", you.said())
        assertEquals("", asha.said())
    }

    @Test
    fun `it is told once the network has failed too`() {
        asha.records(youThere, 20_000, "lunch")
        asha.turn()
        var syncs = 0
        network.onTheWay = { if (it.path == "/v1/sync" && ++syncs > 1) throw java.io.IOException("no signal") }
        you.records(ashaHere, 100, "tea")
        you.turn()
        assertEquals("Asha recorded ₹200 you owe them: lunch", you.said().substringBefore(" |"))
    }

    @Test
    fun `the relay is told how to wake a phone, and wakes it`() {
        you.wakeId = "parths phone"
        you.turn()
        assertEquals(1, network.asked.count { it == "PUT /v1/devices/me/push" })
        you.turn()
        assertEquals("once is enough", 1, network.asked.count { it == "PUT /v1/devices/me/push" })
        asha.records(youThere, 20_000, "lunch")
        asha.turn()
        assertEquals("for something a person did", "parths phone" to true, relay.woken.last())
        you.turn()
        relay.now += 31 * FakeRelay.DAY
        you.turn()
        assertEquals("and again after a month", 2, network.asked.count { it == "PUT /v1/devices/me/push" })
    }

    @Test
    fun `a relay that won't have a wake id still gets everything else`() {
        you.wakeId = "x".repeat(5_000)
        asha.records(youThere, 20_000, "lunch")
        asha.turn()
        assertEquals(Ending.CaughtUp, you.turn())
        assertEquals("Asha recorded ₹200 you owe them: lunch", you.said())
    }

    @Test
    fun `the words for the button, a lock and a long absence`() {
        val words = NewsWords("Asha", "INR")
        assertEquals("Disputed. It doesn't count now.", words.disputed(Dispute.Entry, deleted = false, sent = true))
        assertEquals("Disputed. It counts as it was before.", words.disputed(Dispute.Change, deleted = false, sent = true))
        assertEquals("Disputed. It still counts.", words.disputed(Dispute.Change, deleted = true, sent = true))
        assertEquals("Disputed. Asha hears of it once you're online.", words.disputed(Dispute.Entry, deleted = false, sent = false))
        assertEquals("1 update, 12 updates", NewsWords.updates(1) + ", " + NewsWords.updates(12))
        assertEquals("Asha recorded or changed 12 entries. You now owe them ₹1,200.50.", words.many(12, -120_050))
    }

    @Test
    fun `a long note is cut, and stays on one line`() {
        asha.records(youThere, 20_000, "tea\nand " + "biscuits ".repeat(30))
        sync()
        val said = you.said()
        assertEquals("Asha recorded ₹200 you owe them: tea and biscuits", said.take(49))
        assertEquals('…', said.last())
        assertEquals(false, '\n' in said)
        assertEquals(true, said.length < 130)
    }
}
