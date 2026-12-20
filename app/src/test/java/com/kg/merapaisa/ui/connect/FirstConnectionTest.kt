package com.kg.merapaisa.ui.connect

import com.kg.merapaisa.data.Person
import com.kg.merapaisa.data.PersonWithBalance
import com.kg.merapaisa.sync.rules.Agreed
import com.kg.merapaisa.sync.rules.By
import com.kg.merapaisa.sync.rules.Offer
import com.kg.merapaisa.sync.rules.OfferState
import com.kg.merapaisa.sync.rules.Refusal
import com.kg.merapaisa.sync.rules.Row
import com.kg.merapaisa.sync.rules.Shared
import com.kg.merapaisa.sync.rules.Side
import com.kg.merapaisa.sync.rules.Stage
import com.kg.merapaisa.sync.rules.Version
import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.ui.share.heldBack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.Locale

/** What the one-time review counts up, and what it says. */
class FirstConnectionTest {

    private fun row(uid: String, amount: Long, at: Long = 1_800_000_000_000, note: String = "Lunch") = Row(uid, amount, at, note)

    private fun both(row: Row) = Shared(row.uid, row.uid, Kind.Plain, By.Nobody, Version(By.Nobody, 1, row))

    private fun state(matched: List<Row> = emptyList(), theirs: List<Row> = emptyList(), yours: List<Row> = emptyList(), answered: List<Row> = emptyList()): FirstConnectionState {
        val offers = theirs.map { Offer("t-${it.uid}", mine = false, uid = it.uid, row = it) } +
            yours.map { Offer("y-${it.uid}", mine = true, uid = it.uid, row = it) } +
            answered.map { Offer("a-${it.uid}", mine = false, uid = it.uid, row = it, state = OfferState.Declined) }
        val side = Side(
            "c", 1, inviter = true, stage = Stage.Active, rows = (matched + yours).associateBy { it.uid },
            agreed = Agreed(matched.associate { it.uid to both(it) }, offers.associateBy { it.id })
        )
        return firstConnectionOf(side, "Asha", "INR")
    }

    @Test
    fun `the balance is what counts now, and then with all of theirs`() {
        val state = state(matched = listOf(row("m", 1_000_00)), theirs = listOf(row("a", 450_00), row("b", -200_00)), yours = listOf(row("c", 200_00)))
        assertEquals(1, state.matched)
        assertEquals(1_200_00L, state.balanceMinor)
        assertEquals(1_450_00L, state.balanceAfterMinor)
        assertEquals("Now Asha owes you ₹1,200. With these 2, Asha owes you ₹1,450.", ReviewWords.balances(state))
        assertEquals("Approve both", ReviewWords.approveAll(state.theirs.size))
        assertEquals("Approve all 3", ReviewWords.approveAll(3))
    }

    @Test
    fun `both lists run from the newest, and what was answered is gone from them`() {
        val state = state(theirs = listOf(row("old", 1_00, at = 1), row("new", 2_00, at = 2)), answered = listOf(row("no", 5_00, at = 3)))
        assertEquals(listOf("new", "old"), state.theirs.map { it.row.uid })
        assertTrue(state.yours.isEmpty())
    }

    @Test
    fun `one entry with two amounts is one line, and approving it uses theirs`() {
        val state = state(theirs = listOf(row("cab", 300_00)), yours = listOf(row("cab", 250_00), row("chai", 20_00)))
        assertEquals(listOf("chai"), state.yours.map { it.uid })
        assertEquals("You have ₹250 for this. Approving it uses Asha's ₹300.", ReviewWords.otherAmount("Asha", state.theirs.single(), "INR"))
        assertEquals(270_00L, state.balanceMinor)
        assertEquals(320_00L, state.balanceAfterMinor)
    }

    @Test
    fun `two lists that come to the same are said to be maybe the same debts`() {
        assertTrue(state(theirs = listOf(row("a", 700_00)), yours = listOf(row("b", 400_00), row("c", 300_00))).mayBeTheSame)
        assertFalse(state(theirs = listOf(row("a", 700_00)), yours = listOf(row("b", 400_00))).mayBeTheSame)
        assertFalse(state(theirs = listOf(row("a", 700_00))).mayBeTheSame)
        assertFalse(state(theirs = listOf(row("a", 300_00)), yours = listOf(row("a", 250_00), row("b", 300_00))).mayBeTheSame)
    }

    @Test
    fun `every way a balance can run is said in words`() {
        assertEquals("Asha owes you ₹75.50", ReviewWords.standing("Asha", 75_50, "INR"))
        assertEquals("you owe Asha $40", ReviewWords.standing("Asha", -40_00, "USD"))
        assertEquals("you and Asha are even", ReviewWords.standing("Asha", 0, "INR"))
        assertEquals("You owe Asha ₹40.", ReviewWords.balances(state(matched = listOf(row("m", -40_00)))))
        assertEquals("Now you and Asha are even. With this one, Asha owes you ₹5.", ReviewWords.balances(state(theirs = listOf(row("a", 5_00)))))
        assertEquals(
            "Now you and Asha are even. With these 2, that stays the same.",
            ReviewWords.balances(state(theirs = listOf(row("a", 5_00), row("b", -5_00))))
        )
    }

    @Test
    fun `one and many read differently`() {
        assertEquals(null, ReviewWords.matched(0))
        assertEquals("1 entry matches, so it counts once.", ReviewWords.matched(1))
        assertEquals("12 entries match, so they count once.", ReviewWords.matched(12))
        assertEquals("Approve it", ReviewWords.approveAll(1))
        assertEquals("Asha is asked about it. It counts here meanwhile.", ReviewWords.asked("Asha", 1))
        assertEquals("Asha is asked about them. They count here meanwhile.", ReviewWords.asked("Asha", 2))
    }

    @Test
    fun `the sheet says where connecting has got to`() {
        assertTrue(ConnectWords.connected("Asha", ConnectStep.Connected(comparing = true)).startsWith("The two phones are comparing"))
        assertEquals(
            "12 entries match, so they count once. Asha has 3 you don't. You have 1 Asha doesn't, and Asha is asked about it. " +
                "What either of you records about the other now shows on both phones.",
            ConnectWords.connected("Asha", ConnectStep.Connected(matched = 12, toAnswer = 3, asked = 1))
        )
        assertEquals(
            "What either of you records about the other now shows on both phones.", ConnectWords.connected("Asha", ConnectStep.Connected())
        )
    }

    @Test
    fun `a connection that has been there for a while says what both have and when something last came`() {
        val now = Calendar.getInstance().apply { clear(); set(2026, Calendar.DECEMBER, 20, 16, 17) }.timeInMillis
        fun says(step: ConnectStep.Connected) = ConnectWords.connected("Asha", step.copy(steady = true), now)
        assertEquals("The two of you have no entries together yet.", says(ConnectStep.Connected()))
        assertEquals("You both have the same entry. 1 counts only on your phone.", says(ConnectStep.Connected(matched = 1, onlyHere = 1)))
        val before = Calendar.getInstance().apply { timeInMillis = now; add(Calendar.DAY_OF_YEAR, -1) }.timeInMillis
        assertEquals(
            "You both have the same 14 entries. 2 are disputed. 3 count only on your phone. Last heard from Asha's phone at ${ConnectWords.time(before, now)}.",
            says(ConnectStep.Connected(matched = 14, disputed = 2, onlyHere = 3, heardAt = before))
        )
        assertTrue(says(ConnectStep.Connected(comparing = true)).startsWith("The two phones are comparing"))
    }

    @Test
    fun `removing a connection says what becomes of both ledgers, and of what is disputed`() {
        val plain = "Nothing new reaches either phone after this. You both keep your ledgers as they are. Asha is told. To connect again you'll need a new QR or link."
        assertEquals(plain, ConnectWords.removing("Asha", 0))
        assertTrue("The disputed entry stays marked" in ConnectWords.removing("Asha", 1))
        assertTrue("The 2 disputed entries stay marked" in ConnectWords.removing("Asha", 2))
    }

    @Test
    fun `an entry with no note says which way it went, and its time has the year only when that isn't this one`() {
        assertEquals("You paid for them", ReviewWords.title(row("a", 5_00, note = " ")))
        assertEquals("They paid for you", ReviewWords.title(row("a", -5_00, note = "")))
        fun at(year: Int) = Calendar.getInstance().apply { clear(); set(year, Calendar.DECEMBER, 12, 16, 17) }.timeInMillis
        assertEquals("12 Dec, 4:17 pm", ReviewWords.time(at(2026), at(2026), Locale.ENGLISH))
        assertEquals("12 Dec 2025, 4:17 pm", ReviewWords.time(at(2025), at(2026), Locale.ENGLISH))
    }

    @Test
    fun `every refusal says why, and that nothing has changed`() {
        for (why in Refusal.entries) {
            val (title, body) = whyNot(why, "Asha")
            assertTrue(title.isNotBlank() && !title.endsWith("."))
            assertTrue("$why: $body", "Nothing has changed" in body || why == Refusal.Nothing || why == Refusal.NotWhileConnected)
        }
    }

    @Test
    fun `clearing a history and changing a currency say why not`() {
        assertEquals("Clearing would change only your side. Remove the connection with Asha first.", whyNotClear(Refusal.NotWhileConnected, "Asha").second)
        assertEquals("Something here is disputed", whyNotClear(Refusal.Disputed, "Asha").first)
        assertEquals("You and Asha are connected, and both phones count in INR. To change it, remove the connection first.", whyNotCurrency(Refusal.NotWhileConnected, "Asha", "INR"))
        assertTrue("disputed" in whyNotCurrency(Refusal.Disputed, "Asha", "INR"))
    }

    @Test
    fun `an update link says why somebody isn't in the list`() {
        val why = mapOf(1L to Refusal.NotWhileConnected, 2L to Refusal.NotWhileConnected, 3L to Refusal.Disputed)
        fun people(vararg ids: Pair<Long, String>) = ids.map { (id, name) -> PersonWithBalance(Person(id = id, name = name), 0) }
        assertEquals(emptyList<String>(), heldBack(emptyList(), why))
        assertEquals(listOf("Asha isn't here because you're connected, so what they record reaches you by itself."), heldBack(people(1L to "Asha"), why))
        assertEquals(
            listOf(
                "Asha and Bilal aren't here because you're connected, so what they record reaches you by itself.",
                "Sasti isn't here because something between you is disputed. Settle that first, in their history."
            ),
            heldBack(people(1L to "Asha", 2L to "Bilal", 3L to "Sasti"), why)
        )
    }
}
