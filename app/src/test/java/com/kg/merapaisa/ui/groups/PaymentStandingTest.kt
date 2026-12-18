package com.kg.merapaisa.ui.groups

import com.kg.merapaisa.data.Expense
import com.kg.merapaisa.data.ExpenseShare
import com.kg.merapaisa.data.MemberBalance
import com.kg.merapaisa.data.PaymentStanding
import com.kg.merapaisa.data.Person
import com.kg.merapaisa.data.settlePlan
import com.kg.merapaisa.data.standingAfter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The line under a payment: where it leaves the payer and the receiver (v3.9.0). */
class PaymentStandingTest {

    private val you = 1L
    private val asha = 2L
    private val bilal = 3L
    private val chaitanya = 4L
    private val dev = 5L
    private val names = MemberNames(
        listOf(
            Person(id = you, name = "You", isSelf = true),
            Person(id = asha, name = "Asha"),
            Person(id = bilal, name = "Bilal"),
            Person(id = chaitanya, name = "Chaitanya"),
            Person(id = dev, name = "Dev")
        )
    )

    private fun balances(vararg at: Pair<Long, Long>) = at.map { (id, amount) -> MemberBalance(id, amount) }

    private fun line(balances: List<MemberBalance>, from: Long, to: Long, amount: Long, currency: String = "INR") =
        paymentStandingLine(names, from, to, standingAfter(balances, from, to, amount), currency)

    private val trip = balances(asha to 500_00, bilal to -300_00, chaitanya to -200_00)

    @Test
    fun `a part payment leaves the rest`() {
        assertEquals("Bilal will then owe ₹200. Asha will then be owed ₹400.", line(trip, bilal, asha, 100_00))
    }

    @Test
    fun `an exact payment leaves the payer even`() {
        assertEquals("Bilal will then be even. Asha will then be owed ₹200.", line(trip, bilal, asha, 300_00))
    }

    @Test
    fun `paying more than is owed turns the payer's position`() {
        assertEquals("Bilal will then be owed ₹50. Asha will then be owed ₹150.", line(trip, bilal, asha, 350_00))
    }

    @Test
    fun `the last payment leaves both even`() {
        val two = balances(asha to 300_00, bilal to -300_00)
        assertEquals("Bilal and Asha will then both be even.", line(two, bilal, asha, 300_00))
    }

    @Test
    fun `an even group leaves the receiver owing`() {
        val even = balances(you to 0, asha to 0, bilal to 0)
        assertEquals("Bilal will then be owed ₹300. Asha will then owe ₹300.", line(even, bilal, asha, 300_00))
    }

    @Test
    fun `a payment the plan never had`() {
        assertEquals("Chaitanya will then owe ₹50. Bilal will then owe ₹450.", line(trip, chaitanya, bilal, 150_00))
    }

    @Test
    fun `you, on either side`() {
        val mine = balances(you to -300_00, asha to 300_00)
        assertEquals("You'll then be owed ₹50. Asha will then owe ₹50.", line(mine, you, asha, 350_00))
        assertEquals("You and Asha will then both be even.", line(mine, you, asha, 300_00))
        val owed = balances(you to 300_00, asha to -300_00)
        assertEquals("Asha will then owe ₹200. You'll then be owed ₹200.", line(owed, asha, you, 100_00))
        assertEquals("You and Asha will then both be even.", line(owed, asha, you, 300_00))
    }

    @Test
    fun `figures are grouped, with paise only where there are any, and yen whole`() {
        val big = balances(asha to 1_50_000_00, bilal to -1_50_000_00)
        assertEquals("Bilal will then owe ₹1,49,999.50. Asha will then be owed ₹1,49,999.50.", line(big, bilal, asha, 50))
        val yen = balances(asha to 1_200_00, bilal to -1_200_00)
        assertEquals("Bilal will then owe ¥200. Asha will then be owed ¥200.", line(yen, bilal, asha, 1_000_00, "JPY"))
    }

    // Both cases where who-then-owes-whom would be wrong with fewest payments on: the overpayment
    // comes back from a third person, and a part payment sends the rest to one.
    private class Trip(val members: List<Long>) {
        val expenses = mutableListOf<Expense>()
        val shares = mutableListOf<ExpenseShare>()
        private var id = 1L

        fun add(payer: Long, settlement: Boolean, shared: Map<Long, Long>) {
            val amount = shared.values.sum()
            expenses += Expense(
                id = id, groupId = 1, description = "x", amountMinor = amount,
                paidByPersonId = payer, isSettlement = settlement
            )
            shared.forEach { (person, share) -> shares += ExpenseShare(id, person, share) }
            id++
        }

        fun plan(simplify: Boolean) = settlePlan(members, expenses, shares, simplify)
    }

    private fun agreesWithTheGroup(trip: Trip, from: Long, to: Long, amount: Long) {
        val said = standingAfter(trip.plan(true).balances, from, to, amount)
        trip.add(from, true, mapOf(to to amount))
        listOf(true, false).forEach { simplify ->
            val after = trip.plan(simplify).balances.associate { it.personId to it.amountMinor }
            assertEquals("fewest payments: $simplify", said, PaymentStanding(after.getValue(from), after.getValue(to)))
        }
    }

    @Test
    fun `an overpayment says what the group then shows, whichever way it is set`() {
        val t = Trip(listOf(asha, bilal, chaitanya))
        t.add(asha, false, mapOf(bilal to 300_00, chaitanya to 200_00))
        agreesWithTheGroup(t, bilal, asha, 350_00)
        assertTrue(
            "Asha pays Bilal nothing, so the line may not say so",
            t.plan(true).transfers.none { it.fromPersonId == asha }
        )
    }

    @Test
    fun `a part payment says what the group then shows, whichever way it is set`() {
        val t = Trip(listOf(asha, bilal, chaitanya, dev))
        t.add(asha, false, mapOf(bilal to 300_00, dev to 100_00))
        t.add(chaitanya, false, mapOf(dev to 100_00))
        agreesWithTheGroup(t, bilal, asha, 200_00)
        assertTrue(
            "what Bilal still owes goes to Chaitanya",
            t.plan(true).transfers.any { it.fromPersonId == bilal && it.toPersonId == chaitanya }
        )
    }
}
