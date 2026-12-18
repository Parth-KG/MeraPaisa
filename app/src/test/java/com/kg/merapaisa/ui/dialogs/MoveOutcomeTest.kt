package com.kg.merapaisa.ui.dialogs

import com.kg.merapaisa.data.moveOutcome
import com.kg.merapaisa.ui.MoveDebtFlowState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where a move leaves both people, and the rate the sheet holds while it says so (v3.9.0). */
class MoveOutcomeTest {

    private fun line(from: Long, to: Long, amount: Long, converted: Long = amount, toCurrency: String = "INR"): String {
        val after = moveOutcome(from, to, youOwe = from < 0, amountMinor = amount, convertedMinor = converted)
        return owesLine("Rondu", after.fromMinor, "INR") + " " + owesLine("Sasti", after.toMinor, toCurrency)
    }

    @Test
    fun `part of a debt`() {
        assertEquals("Rondu will then owe you ₹524. Sasti will then owe you ₹100.", line(624_00, 0, 100_00))
    }

    @Test
    fun `all of it leaves you even`() {
        assertEquals("You and Rondu will then be even. Sasti will then owe you ₹624.", line(624_00, 0, 624_00))
    }

    @Test
    fun `more than the debt turns the rest`() {
        assertEquals("You'll then owe Rondu ₹376. Sasti will then owe you ₹1,000.", line(624_00, 0, 1_000_00))
    }

    @Test
    fun `what you owe, part, all and more`() {
        assertEquals("You'll then owe Rondu ₹300. You'll then owe Sasti ₹200.", line(-500_00, 0, 200_00))
        assertEquals("You and Rondu will then be even. You'll then owe Sasti ₹500.", line(-500_00, 0, 500_00))
        assertEquals("Rondu will then owe you ₹200. You'll then owe Sasti ₹700.", line(-500_00, 0, 700_00))
    }

    @Test
    fun `what you owe, onto someone who owes you`() {
        assertEquals("You and Rondu will then be even. Sasti will then owe you ₹300.", line(-500_00, 800_00, 500_00))
        assertEquals("You and Rondu will then be even. You and Sasti will then be even.", line(-500_00, 500_00, 500_00))
        assertEquals("You and Rondu will then be even. You'll then owe Sasti ₹200.", line(-500_00, 300_00, 500_00))
    }

    @Test
    fun `a debt, onto someone you owe`() {
        assertEquals("You and Rondu will then be even. Sasti will then owe you ₹200.", line(500_00, -300_00, 500_00))
        assertEquals("Rondu will then owe you ₹400. You'll then owe Sasti ₹200.", line(500_00, -300_00, 100_00))
    }

    @Test
    fun `each in their own currency`() {
        assertEquals("You'll then owe Rondu ₹376. Sasti will then owe you $61.70.", line(624_00, 50_00, 1_000_00, 11_70, "USD"))
    }

    // -- the sheet's state ---------------------------------------------------------------------

    private val sheet = MoveDebtFlowState(1, "Rondu", "INR", 624_00, amount = "1000")

    @Test
    fun `any amount can move once somebody is picked`() {
        assertFalse(sheet.canMove)
        assertTrue(sheet.picking(2, "INR").canMove)
        assertFalse(sheet.picking(2, "INR").copy(amount = "0").canMove)
        assertFalse(sheet.picking(2, "INR").copy(busy = true).canMove)
    }

    @Test
    fun `the move waits for the rate and saves what it showed`() {
        val asking = sheet.picking(2, "USD")
        assertEquals("USD", asking.askingRateFor)
        assertTrue(asking.gettingRate)
        assertNull(asking.convertedMinor)
        assertFalse(asking.canMove)

        val ready = asking.withRate("USD", 0.0117)
        assertFalse(ready.gettingRate)
        assertEquals(11_70L, ready.convertedMinor)
        assertTrue(ready.canMove)
        // A new amount goes by the rate already held, and a later answer never replaces it.
        assertEquals(23_40L, ready.copy(amount = "2000").convertedMinor)
        assertNull(ready.copy(amount = "2000").askingRateFor)
        assertEquals(11_70L, ready.withRate("USD", 0.02).convertedMinor)
    }

    @Test
    fun `a rate is asked for once, however often people are picked`() {
        val ready = sheet.picking(2, "USD").withRate("USD", 0.0117)
        val back = ready.picking(3, "INR").picking(4, "USD")
        assertNull(back.askingRateFor)
        assertEquals(11_70L, back.convertedMinor)
        assertEquals("another currency asks for its own", "JPY", back.picking(5, "JPY").askingRateFor)
    }

    @Test
    fun `no rate holds the move until Try again`() {
        val none = sheet.picking(2, "USD").withRate("USD", null)
        assertTrue(none.rateMissing)
        assertFalse(none.canMove)
        assertNull("picking again doesn't ask by itself", none.picking(2, "USD").askingRateFor)
        val again = none.askingAgain()
        assertTrue(again.gettingRate)
        assertFalse(again.rateMissing)
        assertTrue(again.withRate("USD", 0.0117).canMove)
        assertTrue("someone in rupees never needed it", none.picking(3, "INR").canMove)
    }

    @Test
    fun `a rate for somebody no longer picked is kept, not shown`() {
        val moved = sheet.picking(2, "USD").picking(3, "INR").withRate("USD", 0.0117)
        assertEquals(1_000_00L, moved.convertedMinor)
        assertEquals(11_70L, moved.picking(2, "USD").convertedMinor)
    }

    @Test
    fun `an amount too small for their currency can't move`() {
        val tiny = sheet.copy(amount = "0.25").picking(2, "JPY").withRate("JPY", 1.7)
        assertEquals(0L, tiny.convertedMinor)
        assertFalse(tiny.canMove)
        assertEquals("whole yen", 1_700_00L, sheet.picking(2, "JPY").withRate("JPY", 1.7).convertedMinor)
    }
}
