package com.kg.merapaisa.ui.connect

import com.kg.merapaisa.data.Person
import com.kg.merapaisa.data.PersonWithBalance
import com.kg.merapaisa.sync.rules.Compared
import com.kg.merapaisa.sync.rules.Refusal
import com.kg.merapaisa.ui.share.heldBack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** What connecting two people says it did, and what is said about a connection afterwards. */
class ConnectionSentencesTest {

    @Test
    fun `Compare again has a line only when it would drop a disputed change`() {
        assertEquals(null, ConnectWords.comparesAgain(changeDisputed = false))
        assertEquals("Where a change is disputed, it's dropped and what counts now stays.", ConnectWords.comparesAgain(changeDisputed = true))
    }

    @Test
    fun `what comparing did is said by its numbers`() {
        fun says(it: Compared) = ConnectWords.compared("Asha", it)
        assertEquals("1 entry matches, so it counts once.", says(Compared(matched = 1)))
        assertEquals(
            "12 entries match, so they count once. 3 entries that only Asha had now count on both phones, and so do 2 of yours. " +
                "If one is wrong or here twice, you can dispute it.",
            says(Compared(matched = 12, theirs = 3, mine = 2))
        )
        assertEquals(
            "1 entry that only Asha had now counts on both phones, and so does 1 of yours. If it's wrong or here twice, you can dispute it.",
            says(Compared(theirs = 1, mine = 1))
        )
        assertEquals("1 entry that only you had now counts on both phones.", says(Compared(mine = 1)))
        assertEquals("2 entries that only you had now count on both phones.", says(Compared(mine = 2)))
        assertEquals("1 that Asha had deleted is gone here too.", says(Compared(gone = 1)))
        assertEquals("4 that Asha had deleted are gone here too.", says(Compared(gone = 4)))
    }

    @Test
    fun `where the balances agreed already it says that nothing was added, and what stays where`() {
        fun says(it: Compared) = ConnectWords.compared("Asha", it)
        assertEquals(
            "1 entry matches, so it counts once. Your balances agree already, so nothing else was added: 2 entries stay only on your phone, and 1 only on Asha's.",
            says(Compared(matched = 1, keptHere = 2, keptThere = 1))
        )
        assertEquals("Your balances agree already, so 2 entries stay only on your phone.", says(Compared(keptHere = 2)))
        assertEquals("Your balances agree already, so 1 entry stays only on Asha's phone.", says(Compared(keptThere = 1)))
    }

    @Test
    fun `the sheet says where connecting has got to, and asks nothing`() {
        assertTrue(ConnectWords.connected("Asha", ConnectStep.Connected(comparing = true)).startsWith("The two phones are comparing"))
        assertEquals(
            "12 entries match, so they count once. What either of you records about the other now shows on both phones.",
            ConnectWords.connected("Asha", ConnectStep.Connected(matched = 12, compared = Compared(matched = 12)))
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
        assertEquals(
            "You're connecting with Asha, and both phones will count in INR. To change it, stop connecting first in Connect with Asha.",
            whyNotCurrencyWhileConnecting("Asha", "INR")
        )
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
