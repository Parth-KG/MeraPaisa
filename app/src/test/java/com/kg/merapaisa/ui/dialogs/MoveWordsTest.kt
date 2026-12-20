package com.kg.merapaisa.ui.dialogs

import com.kg.merapaisa.data.Person
import com.kg.merapaisa.data.PersonWithBalance
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.data.planTakeBack
import com.kg.merapaisa.ui.connect.OnPhones
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sentences asked before a move is undone. They name a person and an amount, so they are held to both. */
class MoveWordsTest {

    private fun person(id: Long, name: String, currency: String = "INR") =
        PersonWithBalance(Person(id = id, name = name, currency = currency), 0)

    private val rondu = person(2, "Rondu")
    private val sasti = person(3, "Sasti")
    private val kamal = person(4, "Kamal", "USD")
    private val jo = person(5, "Jo")
    private val people = listOf(rondu, sasti, kamal, jo)

    private var id = 0
    private fun entry(on: PersonWithBalance, amount: Long, at: Long, move: String = "", uid: String = "u${id + 1}") =
        Transaction(id = ++id, personId = on.id, amountMinor = amount, timestamp = at, uid = uid, moveId = move)

    private fun move(from: PersonWithBalance, to: PersonWithBalance, at: Long, amount: Long, toAmount: Long = amount, name: String = "m$at") =
        listOf(entry(from, -amount, at, name, name), entry(to, toAmount, at, name))

    private fun turn(of: List<Transaction>, at: Long) =
        of.map { it.copy(id = ++id, uid = "u$id", amountMinor = -it.amountMinor, timestamp = at) }

    private fun words(on: PersonWithBalance, rows: List<Transaction>, phones: OnPhones = OnPhones()) =
        MoveWords(on, rows.filter { it.personId == on.id }, rows.filter { it.moveId.isNotEmpty() }, people, phones)

    private fun onPhonesOf(rows: List<Transaction>, closedHere: List<Transaction> = emptyList()) =
        OnPhones(rows.map { it.personId to it.uid }.toSet(), closedHere.map { it.uid }.toSet())

    private fun List<Transaction>.of(person: PersonWithBalance) = first { it.personId == person.id }
    private val kept = "Nothing is deleted: the old entries stay in the history."

    @Test
    fun `a move alone names the other person and their amount, from either side`() {
        val rows = move(rondu, sasti, 10, 100_00)
        val here = words(rondu, rows).takeBack(planTakeBack(rows.of(rondu), rows)!!)
        assertEquals("Take back this move?", here.title)
        assertEquals("Adds an entry of ₹100 that cancels it. Sasti's ₹100 from this move is taken back too. $kept", here.body)
        val there = words(sasti, rows).takeBack(planTakeBack(rows.of(sasti), rows)!!)
        assertEquals("Adds an entry of ₹100 that cancels it. Rondu's ₹100 from this move is taken back too. $kept", there.body)
    }

    @Test
    fun `a converted move gives each side its own figure`() {
        val rows = move(rondu, kamal, 10, 850_00, 9_21)
        val words = words(rondu, rows)
        assertEquals("₹850 moved from Rondu to Kamal, as $9.21.", words.moved(words.moveOf(rows.of(rondu))!!))
        assertTrue(words.takeBack(planTakeBack(rows.of(rondu), rows)!!).body.contains("Kamal's $9.21 from this move"))
    }

    @Test
    fun `a debt moved on since is said to stay`() {
        val first = move(rondu, sasti, 10, 100_00)
        val rows = first + move(sasti, jo, 20, 100_00)
        assertEquals(
            "Sasti's ₹100 from this move is taken back too. Sasti has moved debts on since, and those stay.",
            words(rondu, rows).others(listOf(planTakeBack(first.of(rondu), rows)!!), "m10")
        )
    }

    @Test
    fun `today's Reverse reads as it always has when there is no move in it`() {
        val rows = listOf(entry(rondu, 500_00, 5), entry(rondu, -160_00, 6))
        val question = words(rondu, rows).reverse(rows[0])
        assertEquals("Reverse this entry and the newer ones?", question.title)
        assertEquals(
            "Adds one entry of ₹340 in their favour that cancels this entry and the 1 newer one, so " +
                "Rondu's balance goes back to what it was before. $kept",
            question.body
        )
    }

    @Test
    fun `a range with one move, and with many`() {
        val dinner = entry(rondu, 500_00, 5)
        val one = listOf(dinner) + move(rondu, sasti, 10, 100_00)
        assertEquals(
            "Cancels this entry and the 1 newer one, ₹400 in their favour, so Rondu's balance goes back to " +
                "what it was before. Sasti's ₹100 from a move among them is taken back too. $kept",
            words(rondu, one).reverse(dinner).body
        )
        val three = one + move(rondu, kamal, 20, 850_00, 9_21) + move(jo, rondu, 30, 5_00)
        assertTrue(
            words(rondu, three).reverse(dinner).body.contains(
                "Moves among them are taken back for the others too: Sasti's ₹100, Kamal's $9.21 and Jo's ₹5."
            )
        )
        val five = three + move(rondu, jo, 40, 1_00) + move(rondu, jo, 50, 2_00)
        assertTrue(words(rondu, five).reverse(dinner).body.contains("Sasti's ₹100, Kamal's $9.21 and 3 more."))
    }

    /** Sasti moved it back, and both are in the range, so nothing of hers stays. */
    @Test
    fun `a move undone in the same go is not said to stay`() {
        val dinner = entry(rondu, 500_00, 5)
        val rows = listOf(dinner) + move(rondu, sasti, 10, 100_00) + move(sasti, rondu, 20, 100_00)
        assertFalse(words(rondu, rows).reverse(dinner).body.contains("stay."))
    }

    @Test
    fun `a move already taken back leaves the other person, and says so`() {
        val move = move(rondu, sasti, 10, 100_00)
        val rows = move + turn(move, 20)
        val words = words(rondu, rows)
        assertFalse(words.canTakeBack(move.of(rondu)))
        assertEquals(
            "No entry is added: this entry and the 1 newer one already come to zero, so Rondu's balance stays " +
                "as it is. This move is already taken back, so Sasti's balance stays as it is. $kept",
            words.reverse(move.of(rondu)).body
        )
    }

    @Test
    fun `reversing a take-back puts the move back, and says so`() {
        val move = move(rondu, sasti, 10, 100_00)
        val back = turn(move, 20)
        val words = words(rondu, move + back)
        assertFalse(words.canTakeBack(back.of(rondu)))
        assertTrue(words.reverse(back.of(rondu)).body.contains("The move counts again: Sasti's ₹100 is put back too."))
        // Put back, it can be taken back again, from the move or from the put-back and not from between.
        val again = turn(back, 30)
        val after = words(rondu, move + back + again)
        assertTrue(after.canTakeBack(move.of(rondu)))
        assertTrue(after.canTakeBack(again.of(rondu)))
        assertFalse(after.canTakeBack(back.of(rondu)))
    }

    @Test
    fun `a move whose other half is gone says only this balance changes`() {
        val half = move(rondu, sasti, 10, 100_00).take(1)
        assertTrue(
            words(rondu, half).reverse(half[0]).body
                .contains("The other half of this move is gone, so only Rondu's balance changes.")
        )
        val dinner = entry(rondu, 500_00, 5)
        assertTrue(
            words(rondu, half + dinner).reverse(dinner).body
                .contains("The other half of a move among them is gone, so only Rondu's side of it changes.")
        )
    }

    @Test
    fun `another move in the range is not denied by what is said of this one`() {
        val half = entry(sasti, -850_00, 20, "m20", "m20")
        val gone = words(sasti, listOf(half) + move(rondu, sasti, 30, 100_00)).reverse(half).body
        assertTrue(gone, gone.contains("Rondu's ₹100 from a move among them is taken back too."))
        assertTrue(gone, gone.contains("The other half of this move is gone, so only Sasti's side of it changes."))

        val first = move(rondu, sasti, 10, 100_00)
        val undone = words(rondu, first + turn(first, 20) + move(rondu, sasti, 30, 50_00)).reverse(first.of(rondu)).body
        assertTrue(undone, undone.contains("Sasti's ₹50 from a move among them is taken back too."))
        assertTrue(undone, undone.contains("This move is already taken back, so it changes nothing for Sasti."))
    }

    @Test
    fun `deleting a move names both histories and both figures`() {
        val move = move(rondu, kamal, 10, 850_00, 9_21)
        assertEquals(
            Question(
                "Delete this move?",
                "₹850 goes from Rondu's history and $9.21 from Kamal's, as if it never happened, and both " +
                    "balances change back. This can't be undone.",
                "Delete from both"
            ),
            words(rondu, move).delete(move.of(rondu))
        )
    }

    @Test
    fun `deleting a move already taken back, its take-back, and a put-back`() {
        val move = move(rondu, sasti, 10, 100_00)
        val back = turn(move, 20)
        val words = words(rondu, move + back)
        assertEquals(
            "The move and what took it back go from Rondu's history and Sasti's. Both balances stay as they " +
                "are. This can't be undone.",
            words.delete(move.of(rondu)).body
        )
        val takeBack = words.delete(back.of(rondu))
        assertEquals("Delete this take-back?", takeBack.title)
        assertEquals(
            "It goes from Rondu's history and Sasti's, so the move counts again for both. This can't be undone.",
            takeBack.body
        )
        val again = turn(back, 30)
        val putBack = words(rondu, move + back + again).delete(again.of(rondu))
        assertEquals("Delete this put-back?", putBack.title)
        assertTrue(putBack.body.contains("so the move stays taken back for both."))
    }

    @Test
    fun `deleting an ordinary entry reads as it always has, and a lone half says so`() {
        val dinner = entry(rondu, 500_00, 5)
        assertEquals(
            Question(
                "Delete this entry?",
                "The ₹500 goes from the history, and the balance moves back by that much. This can't be undone.",
                "Delete"
            ),
            words(rondu, listOf(dinner)).delete(dinner)
        )
        val half = move(rondu, sasti, 10, 100_00).take(1)
        val alone = words(rondu, half).delete(half[0])
        assertEquals("Delete", alone.confirm)
        assertTrue(alone.body.contains("The other half of this move is gone, so only this one goes."))
    }

    @Test
    fun `whoever has it on their phone too is named, for a delete, a take-back and a Reverse`() {
        val move = move(rondu, sasti, 10, 100_00)
        val all = words(rondu, move, onPhonesOf(move))
        assertTrue(all.delete(move.of(rondu)).body.endsWith("both balances change back. Both are told, and can dispute that. This can't be undone."))
        val three = move + move(rondu, jo, 20, 50_00) + move(rondu, kamal, 30, 85_00, 1_00)
        fun after(vararg not: PersonWithBalance) =
            words(rondu, three, onPhonesOf(three.filter { row -> not.none { it.id == row.personId } })).reverse(move.of(rondu)).body
        assertTrue(after(), "All 4 are told, and can dispute it." in after())
        assertTrue(after(kamal), "Rondu, Sasti and Jo are told, and can dispute it." in after(kamal))
        val sastis = words(rondu, move, onPhonesOf(listOf(move.of(sasti))))
        assertEquals(
            "Adds an entry of ₹100 that cancels it. Sasti's ₹100 from this move is taken back too. Sasti is told, and can dispute it. $kept",
            sastis.takeBack(planTakeBack(move.of(rondu), move)!!).body
        )
        val dinner = entry(rondu, 500_00, 5)
        val lunch = entry(rondu, 50_00, 6)
        assertEquals(
            "Adds one entry of ₹550 in their favour that cancels this entry and the 1 newer one, so Rondu's balance goes back to what it was " +
                "before. Rondu is told, and can dispute it. $kept",
            words(rondu, listOf(dinner, lunch), onPhonesOf(listOf(dinner, lunch))).reverse(dinner).body
        )
    }

    @Test
    fun `a Reverse that isn't the same on both phones says what each of them gets`() {
        val dinner = entry(rondu, 500_00, 5)
        val lunch = entry(rondu, 50_00, 6)
        val one = words(rondu, listOf(dinner, lunch), onPhonesOf(listOf(dinner))).reverse(dinner).body
        assertTrue(one, one.startsWith("Cancels this entry and the 1 newer one, ₹550 in their favour"))
        assertTrue(one, "On Rondu's phone it cancels only the entries you both have. Rondu is told, and can dispute it." in one)
        // Zero here, and not there: an entry is added on both.
        val against = entry(rondu, -500_00, 7)
        val two = words(rondu, listOf(dinner, against), onPhonesOf(listOf(dinner))).reverse(dinner).body
        assertTrue(two, two.startsWith("Cancels this entry and the 1 newer one. They come to zero, so Rondu's balance stays as it is."))
        val alone = words(rondu, listOf(dinner, lunch)).reverse(dinner).body
        assertFalse(alone, "phone" in alone || "told" in alone)
    }

    @Test
    fun `what a Settle up closed on this phone alone is left out of a Reverse, and said to stay`() {
        val only = entry(rondu, 70_00, 1)
        val dinner = entry(rondu, 500_00, 5)
        val settled = entry(rondu, -500_00, 8)
        val closing = entry(rondu, -70_00, 8)
        val words = words(rondu, listOf(only, dinner, settled, closing), onPhonesOf(listOf(dinner, settled), closedHere = listOf(only, closing)))
        assertEquals(500_00L, words.planFrom(settled).hereMinor)
        assertTrue(words.reverse(settled).body, "What was settled up on this phone alone stays that way. Rondu is told" in words.reverse(settled).body)
        assertFalse("with both in the range nothing is left over", "stays that way" in words.reverse(only).body)
    }
}
