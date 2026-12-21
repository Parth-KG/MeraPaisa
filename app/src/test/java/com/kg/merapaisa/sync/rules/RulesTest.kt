package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.Line
import com.kg.merapaisa.sync.wire.Message
import com.kg.merapaisa.sync.wire.decodeMessage
import com.kg.merapaisa.sync.wire.encodeMessage
import com.kg.merapaisa.sync.wire.Op
import com.kg.merapaisa.sync.wire.Reading
import com.kg.merapaisa.sync.wire.What
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The promises, one at a time. The simulator looks for what nobody thought of. */
class RulesTest : TalkingPhones() {

    /** What an altered app could send, past every check of the real one. */
    private fun slips(who: String, what: What, line: Line, channel: String = "r") = change(who, channel) {
        send(Op.Change(around.newId(), what, cursor, listOf(line)), around)
    }

    // --- Counting at once ----------------------------------------------------------------------

    @Test
    fun `an entry counts on your phone at once, and on theirs as soon as it arrives`() {
        connect("r")
        records("parth", row("a", 500))
        assertEquals("nobody has been asked", listOf(500L, 0L), balances("r"))
        talk()
        assertEquals(listOf(500L, -500L), balances("r"))
        assertTrue("it came from the other person", side("rondu", "r").rows.getValue("a").fromPeer)
        assertFalse(side("parth", "r").rows.getValue("a").fromPeer)
    }

    @Test
    fun `a change and a delete count at once, whoever recorded the entry`() {
        connect("r")
        records("parth", row("a", 500))
        talk()
        edits("rondu", "a", -600)
        assertEquals(listOf(500L, -600L), balances("r"))
        talk()
        assertEquals(listOf(600L, -600L), balances("r"))
        deletes("rondu", "a")
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
        assertTrue(members.getValue("r").all { side(it, "r").rows.isEmpty() })
    }

    @Test
    fun `of two changes at once the first counts on both phones, and whoever made the second is told`() {
        for (parthFirst in listOf(true, false)) with(RulesTest()) {
            connect("r")
            records("parth", row("a", 500))
            talk()
            edits("parth", "a", 600)
            deletes("rondu", "a")
            assertEquals("each sees their own at first", listOf(600L, 0L), balances("r"))
            if (parthFirst) atOnce("r", "parth", "rondu") else atOnce("r", "rondu", "parth")
            assertEquals(if (parthFirst) listOf(600L, -600L) else listOf(0L, 0L), balances("r"))
            val (told, not) = if (parthFirst) "rondu" to "parth" else "parth" to "rondu"
            val undone = side(told, "r").undone.single()
            assertEquals(if (parthFirst) What.Delete else What.Edit, undone.what)
            assertEquals("a", undone.uid)
            assertTrue(side(not, "r").undone.isEmpty())
            change(told, "r") { heardOf(setOf(undone.id)) }
            assertTrue(side(told, "r").undone.isEmpty())
        }
    }

    @Test
    fun `what hasn't gone yet is changed or taken back without a word`() {
        connect("r")
        val before = log.getValue("r").size
        records("parth", row("a", 500))
        edits("parth", "a", 700)
        records("parth", row("b", 50, at = clock + 1))
        deletes("parth", "b")
        talk()
        assertEquals("only one entry, as it was left", before + 1, log.getValue("r").size)
        assertEquals(listOf(700L, -700L), balances("r"))
        assertNull("so there is nothing to dispute but the entry", entry("rondu", "a")!!.before)
    }

    @Test
    fun `changing an amount leaves the other person's own words alone`() {
        val at = clock
        connect("r", mine = listOf(row("a", 500, "Dinner at Toit")), theirs = listOf(row("b", -500, "toit", at + 1000)))
        assertEquals("one debt, counted once", listOf(500L, -500L), balances("r"))
        edits("rondu", "b", -600)
        talk()
        assertEquals(Row("a", 600, at, "Dinner at Toit"), side("parth", "r").rows.getValue("a"))
        assertEquals(Row("b", -600, at + 1000, "toit"), side("rondu", "r").rows.getValue("b"))
    }

    @Test
    fun `a late change to an entry that is gone does nothing`() {
        connect("r")
        records("parth", row("a", 500))
        talk()
        edits("rondu", "a", -900)
        deletes("parth", "a")
        atOnce("r", "parth", "rondu")
        assertEquals(listOf(0L, 0L), balances("r"))
        slips("rondu", What.Edit, Line.Edit("a", 900))
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
    }

    // --- Disputes ------------------------------------------------------------------------------

    @Test
    fun `a disputed entry stops counting on both phones, until whoever disputed it accepts it`() {
        connect("r")
        records("parth", row("a", 500))
        talk()
        tap("rondu") { dispute(1, "a", true, around) }
        assertEquals("it stops here at once", listOf(500L, 0L), balances("r"))
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
        assertEquals(listOf(Dispute.Entry, Dispute.Entry), members.getValue("r").map { entry(it, "a")!!.dispute })
        tap("rondu") { accept(1, "a", around) }
        talk()
        assertEquals(listOf(500L, -500L), balances("r"))
        assertEquals(listOf(false, false), members.getValue("r").map { entry(it, "a")!!.open })
    }

    @Test
    fun `whoever made a disputed entry can withdraw it, and then it is gone from both`() {
        connect("r")
        records("parth", row("a", 500))
        talk()
        tap("rondu") { dispute(1, "a", true, around) }
        talk()
        tap("parth") { withdraw(1, "a", around) }
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
        assertTrue(members.getValue("r").all { entry(it, "a") == null })
    }

    @Test
    fun `put right, it counts only once the other person accepts it`() {
        connect("r")
        records("parth", row("a", 500))
        talk()
        tap("rondu") { dispute(1, "a", true, around) }
        talk()
        tap("parth") { fix(1, "a", row("a", 300, "Lunch, without the cake"), around) }
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
        assertTrue(entry("rondu", "a")!!.fixed)
        tap("rondu") { accept(1, "a", around) }
        talk()
        assertEquals(listOf(300L, -300L), balances("r"))
        assertEquals("Lunch, without the cake", side("rondu", "r").rows.getValue("a").note)
        assertFalse(entry("parth", "a")!!.fixed)
    }

    @Test
    fun `while a change is disputed, what was there before it counts`() {
        for (withdrawn in listOf(true, false)) with(RulesTest()) {
            connect("r")
            records("parth", row("a", 500))
            talk()
            edits("parth", "a", 800)
            talk()
            tap("rondu") { dispute(1, "a", false, around) }
            talk()
            assertEquals(listOf(500L, -500L), balances("r"))
            assertEquals(Dispute.Change, entry("parth", "a")!!.dispute)
            if (withdrawn) tap("parth") { withdraw(1, "a", around) } else tap("rondu") { accept(1, "a", around) }
            talk()
            assertEquals(if (withdrawn) listOf(500L, -500L) else listOf(800L, -800L), balances("r"))
            assertFalse(entry("rondu", "a")!!.open)
        }
    }

    @Test
    fun `while a delete is disputed the entry still counts`() {
        for (withdrawn in listOf(true, false)) with(RulesTest()) {
            connect("r")
            records("parth", row("a", 500))
            talk()
            deletes("rondu", "a")
            talk()
            tap("parth") { dispute(1, "a", false, around) }
            talk()
            assertEquals(listOf(500L, -500L), balances("r"))
            if (withdrawn) tap("rondu") { withdraw(1, "a", around) } else tap("parth") { accept(1, "a", around) }
            talk()
            assertEquals(if (withdrawn) listOf(500L, -500L) else listOf(0L, 0L), balances("r"))
        }
    }

    @Test
    fun `a dispute touches the one entry and nothing before or after it`() {
        connect("r")
        listOf(row("a", 500), row("b", 70, "Chai", at = clock + 1), row("c", -30, "Auto", at = clock + 2)).forEach { records("parth", it) }
        talk()
        val before = members.getValue("r").map { side(it, "r").rows }
        tap("rondu") { dispute(1, "b", true, around) }
        talk()
        assertEquals(before.map { it - "b" }, members.getValue("r").map { side(it, "r").rows })
    }

    @Test
    fun `only the person who didn't do it can dispute it, and only whoever did can withdraw it`() {
        connect("r")
        records("parth", row("a", 500))
        talk()
        assertEquals(Refusal.Nothing, refused("parth") { dispute(1, "a", true, around) })
        tap("rondu") { dispute(1, "a", true, around) }
        talk()
        assertEquals(Refusal.Nothing, refused("rondu") { withdraw(1, "a", around) })
        assertEquals(Refusal.Nothing, refused("rondu") { fix(1, "a", row("a", -1), around) })
        assertEquals(Refusal.Nothing, refused("parth") { accept(1, "a", around) })
        assertEquals("not twice", Refusal.Disputed, refused("rondu") { dispute(1, "a", true, around) })
        // The app never sends these, but an altered one could.
        slips("parth", What.Accept, Line.Accept("a"))
        slips("rondu", What.Withdraw, Line.Withdraw("a"))
        slips("rondu", What.Edit, Line.Edit("a", -1))
        slips("rondu", What.Delete, Line.Remove("a"))
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
        assertEquals(listOf(500L, -500L), members.getValue("r").map { entry(it, "a")!!.now.row!!.amountMinor })
        records("parth", row("b", 40))
        talk()
        slips("parth", What.Dispute, Line.Dispute("b", true))
        talk()
        assertEquals(listOf(40L, -40L), balances("r"))
    }

    @Test
    fun `a disputed entry can't be changed or deleted by the ordinary way`() {
        connect("r")
        records("parth", row("a", 500))
        talk()
        edits("parth", "a", 800)
        talk()
        tap("rondu") { dispute(1, "a", false, around) }
        talk()
        for (who in members.getValue("r")) {
            assertEquals(Refusal.Disputed, refused(who) { delete(change(1, "a", null), around) })
            assertEquals(Refusal.Disputed, refused(who) { edit(change(1, "a", row("a", 1)), around) })
        }
    }

    @Test
    fun `a dispute of a change is about the one they saw, and does nothing once it was changed again`() {
        connect("r")
        records("parth", row("a", 500))
        talk()
        edits("parth", "a", 800)
        talk()
        edits("parth", "a", 900)
        tap("rondu") { dispute(1, "a", false, around) }
        atOnce("r", "parth", "rondu")
        assertEquals(listOf(900L, -900L), balances("r"))
        assertEquals(What.Dispute, side("rondu", "r").undone.single().what)
    }

    @Test
    fun `a dispute of an entry holds even if it was changed meanwhile`() {
        connect("r")
        records("parth", row("a", 500))
        talk()
        edits("parth", "a", 900)
        tap("rondu") { dispute(1, "a", true, around) }
        atOnce("r", "parth", "rondu")
        assertEquals(listOf(0L, 0L), balances("r"))
        assertTrue(side("rondu", "r").undone.isEmpty())
    }

    @Test
    fun `disputed and deleted at once, it is gone, whichever came first`() {
        for (deletedFirst in listOf(true, false)) with(RulesTest()) {
            connect("r")
            records("parth", row("a", 500))
            talk()
            deletes("parth", "a")
            tap("rondu") { dispute(1, "a", true, around) }
            if (deletedFirst) atOnce("r", "parth", "rondu") else atOnce("r", "rondu", "parth")
            assertEquals(listOf(0L, 0L), balances("r"))
            assertTrue(members.getValue("r").none { entry(it, "a")?.open == true })
        }
    }

    @Test
    fun `a dispute taken back before it was sent was never made`() {
        connect("r")
        records("parth", row("a", 500))
        talk()
        val before = log.getValue("r").size
        tap("rondu") { dispute(1, "a", true, around) }
        tap("rondu") { accept(1, "a", around) }
        talk()
        assertEquals(before, log.getValue("r").size)
        assertEquals(listOf(500L, -500L), balances("r"))
    }

    @Test
    fun `nobody made what matched at the first connection, so only a later change to it can be disputed`() {
        connect("r", mine = listOf(row("a", 500)), theirs = listOf(row("b", -500)))
        for (who in members.getValue("r")) assertEquals(Refusal.Nothing, refused(who) { dispute(1, "a", true, around) })
        edits("parth", "a", 600)
        talk()
        tap("rondu") { dispute(1, "a", false, around) }
        talk()
        assertEquals(listOf(500L, -500L), balances("r"))
    }

    // --- The first connection ------------------------------------------------------------------

    @Test
    fun `entries only one person has count on both phones at once, and the other person can dispute them`() {
        connect("r", mine = listOf(row("a", 500)), theirs = listOf(row("b", -900, at = clock + 1)))
        assertEquals(listOf(1_400L, -1_400L), balances("r"))
        assertTrue(members.getValue("r").all { side(it, "r").marks.isEmpty() && side(it, "r").alone.isEmpty() })
        assertEquals("each is whoever had it's", listOf(By.Me, By.Them), listOf("a", "b").map { entry("parth", it)!!.maker })
        for (who in members.getValue("r")) assertEquals(Refusal.Nothing, refused(who) { dispute(1, if (who == "parth") "a" else "b", true, around) })
        tap("rondu") { dispute(1, "a", true, around) }
        tap("parth") { dispute(1, "b", true, around) }
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
        tap("parth") { withdraw(1, "a", around) }
        tap("rondu") { fix(1, "b", row("b", -700, at = clock + 1), around) }
        talk()
        tap("parth") { accept(1, "b", around) }
        talk()
        assertEquals(listOf(700L, -700L), balances("r"))
        assertEquals(setOf("b"), side("parth", "r").rows.keys)
    }

    @Test
    fun `where the two balances agree as they are, nothing is added to either`() {
        connect("r", mine = listOf(row("a", 500), row("b", 1_200)), theirs = listOf(row("a", -500), row("c", -700, at = later), row("d", -500, at = later)))
        assertEquals(listOf(1_700L, -1_700L), balances("r"))
        assertEquals(listOf(setOf("a", "b"), setOf("a", "c", "d")), members.getValue("r").map { side(it, "r").rows.keys })
        assertEquals(listOf(mapOf("b" to Mark.Kept), mapOf("c" to Mark.Kept, "d" to Mark.Kept)), members.getValue("r").map { side(it, "r").marks })
        change("rondu", "r") { askToCompare(around) }
        talk()
        assertEquals("nor when they compare again", listOf(1_700L, -1_700L), balances("r"))
        // Someone can still have the other count one of them.
        adds("rondu", "d")
        talk()
        assertEquals(listOf(2_200L, -1_700L), balances("r"))
        assertEquals(setOf("c"), side("rondu", "r").marks.keys)
        tap("parth") { dispute(1, "d", true, around) }
        talk()
        assertEquals(listOf(1_700L, -1_200L), balances("r"))
    }

    @Test
    fun `what comparing did is there until it has been read`() {
        connect("r", mine = listOf(row("a", 500)), theirs = listOf(row("a", -500), row("b", -700, at = later)))
        val found = Compared(matched = 1, theirs = 1)
        assertEquals(listOf(found, Compared(matched = 1, mine = 1)), members.getValue("r").map { side(it, "r").compared })
        for (read in listOf(false, true)) {
            if (read) change("parth", "r") { comparedRead() }
            // This one is new. Comparing didn't find it.
            change("rondu", "r") { askToCompare(around) }
            records("rondu", row("c$read", -100, at = later))
            talk()
            assertEquals(if (read) null else found, side("parth", "r").compared)
        }
        assertEquals(listOf(1_400L, -1_400L), balances("r"))
    }

    @Test
    fun `what comes to nothing on the one phone that has it stays there too`() {
        connect("r", mine = listOf(row("a", 500), row("b", -500, "Paid back", at = clock + 1)))
        assertEquals(listOf(0L, 0L), balances("r"))
        assertTrue(side("rondu", "r").rows.isEmpty())
    }

    @Test
    fun `an entry with two amounts is one entry, and whoever had the other amount can dispute it`() {
        connect("r", mine = listOf(row("a", 500)), theirs = listOf(row("a", -700)))
        assertEquals("the inviter's counts", listOf(500L, -500L), balances("r"))
        assertEquals(Refusal.Nothing, refused("parth") { dispute(1, "a", false, around) })
        tap("rondu") { dispute(1, "a", false, around) }
        talk()
        assertEquals(listOf(700L, -700L), balances("r"))
        tap("parth") { withdraw(1, "a", around) }
        talk()
        assertEquals(listOf(700L, -700L), balances("r"))
        assertTrue(members.getValue("r").none { entry(it, "a")!!.open })
        assertEquals(listOf(1, 1), members.getValue("r").map { side(it, "r").rows.size })
    }

    @Test
    fun `what they folded into an opening balance is counted there once, and can't be added by either`() {
        connect("r", mine = listOf(row("a", 500)), theirs = listOf(row("o", -500, kind = Kind.Opening)), cleared = setOf("a"))
        assertEquals(listOf(500L, -500L), balances("r"))
        // Also with something else that isn't the same on both.
        records("parth", row("b", 70))
        change("rondu", "r") { askToCompare(around) }
        talk()
        assertEquals(listOf(570L, -570L), balances("r"))
        assertEquals(listOf(mapOf("a" to Mark.CountedThere), mapOf("o" to Mark.CountedThere)), members.getValue("r").map { side(it, "r").marks })
        assertEquals(Refusal.Nothing, refused("parth") { addForBoth(1, "a", around) })
        assertEquals(Refusal.Nothing, refused("rondu") { addForBoth(1, "o", around) })
    }

    @Test
    fun `an opening balance stays where it is while the other phone has what went into it, whatever else is compared`() {
        connect("r", mine = listOf(row("a", 500), row("b", 70)), theirs = listOf(row("o", -500, kind = Kind.Opening)), cleared = setOf("a"))
        assertEquals(listOf(570L, -570L), balances("r"))
        assertEquals(setOf("o", "b"), side("rondu", "r").rows.keys)
    }

    @Test
    fun `an opening balance whose entries the other phone doesn't have counts on both`() {
        connect("r", theirs = listOf(row("o", -500, kind = Kind.Opening)), cleared = setOf("a"))
        assertEquals(listOf(500L, -500L), balances("r"))
        assertEquals(Kind.Opening, side("parth", "r").rows.getValue("o").kind)
    }

    @Test
    fun `recorded while the two phones compare, an entry counts here at once and goes out right after`() {
        connect("r")
        change("parth", "r") { askToCompare(around) }
        post("parth", "r")
        read("parth", "r")
        assertEquals(Stage.Matching, side("parth", "r").stage)
        records("parth", row("a", 500))
        assertEquals(500L, side("parth", "r").balanceMinor)
        assertEquals(Refusal.Comparing, refused("parth") { settleUp(listOf(Written(1, null, row("z", -500))), around) })
        talk()
        assertEquals(listOf(500L, -500L), balances("r"))
    }

    @Test
    fun `a long history goes in parts and is put together again`() {
        val rows = (1..1_500).map { row("a$it", it.toLong(), "Lunch number $it at the usual place", clock + it) }
        connect("r", mine = rows, theirs = rows.map { it.copy(amountMinor = -it.amountMinor) })
        assertTrue(log.getValue("r").count { it.third.op is Op.History && it.first == "parth" } > 5)
        assertEquals(1_500, side("rondu", "r").shown.entries.size)
        assertEquals(Stage.Active, side("rondu", "r").stage)
        assertTrue(members.getValue("r").all { side(it, "r").alone.isEmpty() })
    }

    @Test
    fun `an entry no message may carry stays here and holds nothing up`() {
        connect("r", mine = listOf(row("long", 500, "x".repeat(501)), row("a", 300)))
        assertEquals(listOf(800L, -300L), balances("r"))
        assertEquals(Refusal.TooLong, refused("parth") { addForBoth(1, "long", around) })
        assertEquals(Refusal.TooLong, refused("parth") { record(listOf(1L to row("b", 100, "x".repeat(501))), around) })
    }

    @Test
    fun `an entry whose uid no message may carry stays here, and every message can be read back`() {
        connect("r", mine = listOf(row("", 500), row("u".repeat(65), 200), row("a", 300)))
        assertEquals(listOf(1_000L, -300L), balances("r"))
        assertTrue(log.getValue("r").all { (_, _, message) -> decodeMessage(encodeMessage(message)) is Reading.Ok })
    }

    @Test
    fun `an entry they call what you call one of your own gets a row beside it`() {
        val ways = listOf(false, true).flatMap { kept -> listOf(false, true).map { counted -> kept to counted } }
        for ((keptByParth, countedByParth) in ways) with(RulesTest()) {
            // Both call it "a", and it is "b" in Rondu's own ledger.
            connect("r", mine = listOf(row("a", 500)), theirs = listOf(row("b", -500)))
            assertEquals("b", entry("rondu", "a")!!.localUid)
            // An old backup on Parth's phone has some other entry under that name.
            change("parth", "r") {
                replaced(mapOf("b" to row("b", 300, "Chai", at = clock + 1)), if (countedByParth) setOf("a") else emptySet(), around)
                    .let { if (keptByParth) it.copy(marks = mapOf("b" to Mark.Kept)) else it }
            }
            talk()
            if (keptByParth) {
                assertEquals(-500L, side("rondu", "r").balanceMinor)
                adds("parth", "b")
                talk()
            }
            assertEquals("Rondu's own 500 is still there", listOf(if (countedByParth) 300L else 800L, -800L), balances("r"))
            if (countedByParth) return@with
            assertEquals(setOf("a", "b"), side("rondu", "r").shown.entries.keys)
            assertTrue("a name is kept only while it is needed", side("rondu", "r").names.isEmpty())
        }
    }

    @Test
    fun `something new they call what you call one of your own leaves yours alone, through a comparing too`() {
        connect("r", mine = listOf(row("q", 300, at = later)), theirs = listOf(row("a", -300, at = clock + 1)))
        deletes("parth", "q")
        records("parth", row("a", 500, "Chai"))
        talk()
        assertEquals("Rondu's own 300 is still there", listOf(500L, -800L), balances("r"))
        change("parth", "r") { askToCompare(around) }
        talk()
        assertEquals(listOf(500L, -800L), balances("r"))
        assertEquals("Chai", side("rondu", "r").rows.getValue(entry("rondu", "a")!!.localUid).note)
        adds("rondu", "a")
        talk()
        assertEquals(listOf(800L, -800L), balances("r"))
    }

    @Test
    fun `an entry is added under a name of its own where theirs has the same one`() {
        connect("r", mine = listOf(row("q", 300, at = later)), theirs = listOf(row("a", -300, at = clock + 1)))
        deletes("parth", "q")
        records("parth", row("a", 500, "Chai"))
        talk()
        adds("rondu", "a")
        talk()
        assertEquals(listOf(800L, -800L), balances("r"))
        assertEquals("Chai", entry("parth", "a")!!.now.row!!.note)
    }

    @Test
    fun `what only one of them has any more is added under the name both know it by`() {
        for (agree in listOf(false, true)) with(RulesTest()) {
            connect("r", mine = listOf(row("a", 500)), theirs = listOf(row("b", -500)))
            change("parth", "r") { replaced(if (agree) mapOf("x" to row("x", 500, at = later)) else emptyMap(), emptySet(), around) }
            talk()
            assertEquals(listOf(500L, -500L), balances("r"))
            if (agree) {
                assertEquals(mapOf("b" to "a"), side("rondu", "r").names)
                adds("rondu", "b")
                talk()
            }
            assertEquals(listOf(if (agree) 1_000L else 500L, -500L), balances("r"))
            assertEquals(setOf("a"), side("parth", "r").shown.entries.keys)
            assertEquals(setOf("b"), side("rondu", "r").rows.keys)
            assertTrue(side("rondu", "r").names.isEmpty())
        }
    }

    @Test
    fun `only the inviter's phone says which entries are one debt`() {
        connect("r", mine = listOf(row("a", 500)), theirs = listOf(row("b", -500)))
        assertEquals(listOf("parth"), log.getValue("r").filter { it.third.op is Op.Pairs }.map { it.first })
        assertEquals(setOf("a"), side("rondu", "r").shown.entries.keys)
    }

    // --- The same thing typed twice ------------------------------------------------------------

    @Test
    fun `two entries for one dinner become one, even if both say so at once`() {
        connect("r")
        records("parth", row("a", 200, "Lunch"))
        records("rondu", row("b", -200, "lunch!"))
        talk()
        assertEquals("both count until somebody notices", listOf(400L, -400L), balances("r"))
        tap("parth") { sayTheSame(1, theirs = "b", mine = "a", around) }
        tap("rondu") { sayTheSame(1, theirs = "a", mine = "b", around) }
        atOnce("r", "parth", "rondu")
        assertEquals(listOf(200L, -200L), balances("r"))
        assertEquals("the first in the relay's order is the one that did something", setOf("b"), side("rondu", "r").shown.entries.filterValues { it.counting != null }.keys)
    }

    @Test
    fun `it's the same one is only for your own entry beside one of theirs that counts`() {
        connect("r")
        records("parth", row("a", 200))
        records("rondu", row("b", -200))
        talk()
        assertEquals(Refusal.Nothing, refused("parth") { sayTheSame(1, theirs = "a", mine = "b", around) })
        tap("parth") { dispute(1, "b", true, around) }
        assertEquals(Refusal.Nothing, refused("parth") { sayTheSame(1, theirs = "b", mine = "a", around) })
    }

    // --- Settle up and Reverse -----------------------------------------------------------------

    /** 500 that both count, and 300 that only Parth does, because Rondu had the same debt as another entry and deleted it. */
    private fun someOnlyHere() {
        connect("r", mine = listOf(row("a", 500), row("b", 300, at = clock + 1)), theirs = listOf(row("a", -500), row("c", -300, at = later)))
        deletes("rondu", "c")
        talk()
        assertEquals(listOf(800L, -500L), balances("r"))
    }

    @Test
    fun `Settle up ends at zero on both phones, with what only one of them counts`() {
        someOnlyHere()
        settles("parth")
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
        assertEquals("only what both count is their business", 500L, side("rondu", "r").rows.getValue("z").amountMinor)
        assertTrue("closed here, so it can never count there", side("parth", "r").isClosed("b"))
        assertEquals(Refusal.Nothing, refused("parth") { addForBoth(1, "b", around) })
    }

    @Test
    fun `theirs ends at zero here too, and a dispute of it opens what it closed here again`() {
        someOnlyHere()
        settles("rondu")
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
        tap("parth") { dispute(1, "z", true, around) }
        talk()
        assertEquals(listOf(800L, -500L), balances("r"))
        assertFalse(side("parth", "r").isClosed("b"))
        tap("parth") { accept(1, "z", around) }
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
    }

    @Test
    fun `an entry added while a Settle up was disputed isn't closed by it when that counts again`() {
        connect("r", mine = listOf(row("a", 500), row("b", 300, at = clock + 1), row("c", -300, at = clock + 2)), theirs = listOf(row("a", -500)))
        settles("rondu")
        talk()
        assertEquals("nothing had to oppose the two that cancel out", 4, side("parth", "r").rows.size)
        tap("parth") { dispute(1, "z", true, around) }
        adds("parth", "b")
        talk()
        tap("parth") { accept(1, "z", around) }
        talk()
        assertEquals(listOf(300L, -300L), balances("r"))
        assertFalse(side("parth", "r").isClosed("b"))
        assertTrue(side("parth", "r").isClosed("c"))
        settles("parth", "y")
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
    }

    @Test
    fun `a closed entry you deleted doesn't lend its name to one of theirs`() {
        someOnlyHere()
        settles("parth")
        deletes("parth", "b")
        assertEquals(-300L, side("parth", "r").balanceMinor)
        records("rondu", row("b", -900))
        atOnce("r", "parth", "rondu")
        assertEquals(listOf(600L, -900L), balances("r"))
        assertEquals(setOf("a", "z"), side("parth", "r").rows.keys.intersect(setOf("a", "b", "z")))
    }

    @Test
    fun `two Settle ups at once can't push a balance past zero`() {
        connect("r")
        records("parth", row("a", 500))
        talk()
        settles("parth", "z1")
        settles("rondu", "z2")
        atOnce("r", "parth", "rondu")
        assertEquals(listOf(0L, 0L), balances("r"))
        assertEquals(What.Settle, side("rondu", "r").undone.single().what)
        assertEquals(setOf("a", "z1"), side("rondu", "r").rows.keys)
    }

    @Test
    fun `paid by your QR while something else was recorded, it is what was paid that counts`() {
        connect("r")
        records("parth", row("a", 500))
        talk()
        records("rondu", row("b", -200, at = clock + 1))
        talk()
        tap("parth") { settleUp(listOf(Written(1, null, row("z", -500).copy(byUpi = true))), around) }
        talk()
        assertEquals(listOf(200L, -200L), balances("r"))
        assertFalse("how it was paid stays on this phone", side("rondu", "r").rows.getValue("z").byUpi)
    }

    @Test
    fun `a Reverse undoes what both count on both phones, and closes what only this one has`() {
        someOnlyHere()
        tap("parth", reversing(clock))
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
        assertEquals(500L, side("rondu", "r").rows.getValue("z").amountMinor)
        tap("rondu") { dispute(1, "z", true, around) }
        talk()
        assertEquals(listOf(800L, -500L), balances("r"))
    }

    @Test
    fun `a Reverse does nothing if something it covers was changed first`() {
        connect("r")
        records("parth", row("a", 500))
        records("parth", row("b", 50, "Chai", at = clock + 1))
        talk()
        edits("rondu", "b", -70)
        tap("parth", reversing(clock))
        atOnce("r", "rondu", "parth")
        assertEquals(listOf(570L, -570L), balances("r"))
        assertEquals(What.Reverse, side("parth", "r").undone.single().what)
    }

    @Test
    fun `a Reverse that says it covers something disputed does nothing`() {
        fun lunch(dispute: Dispute) = Agreed(mapOf("a" to Shared("a", "a", Kind.Plain, By.Me, Version(By.Me, 1, row("a", 500)), dispute = dispute)))
        val reverse = Op.Change("c", What.Reverse, seen = 5, lines = listOf(Line.Put("z", -500, clock, "")), covers = listOf("a"))
        assertNull(lunch(Dispute.Entry).apply(reverse, By.Them, 6, Own()))
        assertEquals(0L, lunch(Dispute.None).apply(reverse, By.Them, 6, Own())!!.sumMinor)
    }

    @Test
    fun `what a file brought and a Settle up closed before they compared can be added once that is deleted`() {
        for (who in listOf("parth", "rondu")) with(RulesTest()) {
            connect("r", listOf(row("a", 500)), listOf(row("a", -500)))
            change("parth") { with("r", sides.getValue("r").let { it.copy(rows = it.rows + ("file" to row("file", 300))) }).added(this, around) }
            settles(who)
            post(who, "r")
            read("parth", "r")
            talk()
            assertEquals(listOf(0L, 0L), balances("r"))
            deletes(who, "z")
            talk()
            assertEquals(listOf(800L, -500L), balances("r"))
            assertEquals(Mark.Kept, side("parth", "r").marks["file"])
            adds("parth", "file")
            talk()
            assertEquals(listOf(800L, -800L), balances("r"))
        }
    }

    @Test
    fun `half of a move is only the mover's to delete`() {
        val half = Agreed(mapOf("m" to Shared("m", "m", Kind.Move, By.Them, Version(By.Them, 1, row("m", 500)))))
        val delete = Op.Change("c", What.Delete, seen = 5, lines = listOf(Line.Remove("m")))
        assertNull(half.apply(delete, By.Me, 6, Own()))
        assertEquals(0L, half.apply(delete, By.Them, 6, Own())!!.sumMinor)
    }

    @Test
    fun `whether a move counts for everyone is only the mover's to say`() {
        val half = Agreed(mapOf("m" to Shared("m", "m", Kind.Move, By.Them, Version(By.Them, 1, row("m", 500)))))
        val stop = Op.Change("c", What.Count, seen = 5, lines = listOf(Line.Count("m", counts = false)))
        assertNull(half.apply(stop, By.Me, 6, Own()))
        assertEquals(0L, half.apply(stop, By.Them, 6, Own())!!.sumMinor)
    }

    @Test
    fun `what was closed here isn't matched when the histories are compared again`() {
        connect("r", mine = listOf(row("a", 500)), theirs = listOf(row("b", -500, at = later)))
        settles("parth")
        assertEquals(Mark.Closed, side("parth", "r").marks["a"])
        // Rondu restores a backup that has it under the same name, with the same amount.
        change("rondu", "r") { replaced(mapOf("a" to row("a", -500)), emptySet(), around) }
        talk()
        assertEquals(Mark.Closed, side("parth", "r").marks["a"])
        assertEquals("it is Rondu's, beside the one that is closed", listOf(500L, -500L), balances("r"))
        assertTrue(entry("parth", "a")!!.localUid != "a")
    }

    // --- Moves ---------------------------------------------------------------------------------


    @Test
    fun `a move counts at once for everyone in it, and each reads what they were meant to`() {
        connect("r")
        connect("s")
        moves()
        talk()
        assertEquals(listOf(-100L, 100L, 100L, -100L), everyone())
        assertEquals("Sasti reads what Parth chose to say", "From a friend", side("sasti", "s").rows.getValue("m2").note)
        assertEquals("Moved from Rondu", side("parth", "s").rows.getValue("m2").note)
        assertEquals("and never the move's own id", "", side("sasti", "s").rows.getValue("m2").moveId)
    }

    @Test
    fun `when one person in a move disputes it, it stops counting for everyone, and counts again when they accept it`() {
        connect("r")
        connect("s")
        records("parth", row("a", 500))
        moves()
        talk()
        tap("sasti") { dispute(1, "m2", true, around) }
        talk()
        assertEquals("the entry beside it isn't touched", listOf(500L, -500L, 0L, 0L), everyone())
        assertEquals("Rondu only learns that somebody does", Dispute.None, entry("rondu", "m1")!!.dispute)
        assertTrue(entry("rondu", "m1")!!.open)
        tap("sasti") { accept(1, "m2", around) }
        talk()
        assertEquals(listOf(400L, -400L, 100L, -100L), everyone())
        assertFalse(entry("rondu", "m1")!!.open)
    }

    @Test
    fun `a disputed move that is withdrawn goes for everyone in it`() {
        connect("r")
        connect("s")
        moves()
        talk()
        tap("sasti") { dispute(1, "m2", true, around) }
        talk()
        // Either half will do: the mover's phone knows which go together.
        tap("parth") { withdraw(1, "m1", around) }
        talk()
        assertEquals(listOf(0L, 0L, 0L, 0L), everyone())
        assertTrue(entry("rondu", "m1") == null && entry("sasti", "m2", "s") == null)
    }

    @Test
    fun `the half of someone who isn't connected is taken out and put back with the rest`() {
        connect("r")
        change("parth") { copy(ledgers = mapOf(3L to mapOf("x" to row("x", 50)))) }
        moves(sasti = 3)
        talk()
        assertEquals(setOf("x", "m2"), phones.getValue("parth").ledgers.getValue(3).keys)
        tap("rondu") { dispute(1, "m1", true, around) }
        talk()
        assertEquals(setOf("x"), phones.getValue("parth").ledgers.getValue(3).keys)
        assertEquals("their history can't be cleared meanwhile", Refusal.Disputed, phones.getValue("parth").tied(3))
        tap("rondu") { accept(1, "m1", around) }
        talk()
        assertEquals(setOf("x", "m2"), phones.getValue("parth").ledgers.getValue(3).keys)
        assertTrue(phones.getValue("parth").aside.isEmpty())
        assertEquals(listOf(-100L, 100L), balances("r"))
    }

    @Test
    fun `a file doesn't bring back the disputed half of someone who isn't connected`() {
        connect("r")
        change("parth") { copy(ledgers = mapOf(3L to mapOf("x" to row("x", 50)))) }
        moves(sasti = 3)
        talk()
        val file = phones.getValue("parth").ledgers.getValue(3)
        tap("rondu") { dispute(1, "m1", true, around) }
        talk()
        change("parth") { copy(ledgers = mapOf(3L to ledgers.getValue(3) + file)).added(this, around) }
        assertEquals(listOf("x"), phones.getValue("parth").ledgers.getValue(3).keys.toList())
        tap("rondu") { accept(1, "m1", around) }
        talk()
        assertEquals("only once when it counts again", 150L, phones.getValue("parth").ledgers.getValue(3).values.sumOf { it.amountMinor })
    }

    @Test
    fun `a deleted move counts again for everyone while somebody disputes that it was deleted`() {
        connect("r")
        change("parth") { copy(ledgers = mapOf(3L to mapOf("x" to row("x", 50)))) }
        moves(sasti = 3)
        talk()
        deletesMove(sasti = 3)
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
        tap("rondu") { dispute(1, "m1", false, around) }
        talk()
        assertEquals(listOf(-100L, 100L), balances("r"))
        assertEquals(setOf("x", "m2"), phones.getValue("parth").ledgers.getValue(3).keys)
        tap("rondu") { accept(1, "m1", around) }
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
        assertEquals(setOf("x"), phones.getValue("parth").ledgers.getValue(3).keys)
    }

    @Test
    fun `a move disputed while it was being deleted is gone, and one disputed after it comes back`() {
        for (seen in listOf(false, true)) with(RulesTest()) {
            connect("r")
            connect("s")
            moves()
            talk()
            if (seen) {
                deletesMove()
                talk()
                tap("rondu") { dispute(1, "m1", false, around) }
            } else {
                tap("rondu") { dispute(1, "m1", true, around) }
                deletesMove()
                post("parth", "r")
            }
            talk()
            assertEquals(if (seen) listOf(-100L, 100L, 100L, -100L) else listOf(0L, 0L, 0L, 0L), everyone())
        }
    }

    @Test
    fun `what was deleted stays deleted once the only one who disputed that doesn't have it any more`() {
        connect("r")
        connect("s")
        records("rondu", row("a", -700))
        moves()
        talk()
        deletesMove()
        deletes("parth", "a")
        talk()
        tap("rondu") { dispute(1, "m1", false, around) }
        tap("rondu") { dispute(1, "a", false, around) }
        talk()
        assertEquals(listOf(600L, -600L, 100L, -100L), everyone())
        // Rondu restores a backup from before any of it.
        change("rondu", "r") { replaced(emptyMap(), emptySet(), around) }
        talk()
        assertEquals(listOf(0L, 0L, 0L, 0L), everyone())
        // Sasti can still say that it should count. Rondu's half comes back on this phone alone then.
        tap("sasti") { dispute(1, "m2", false, around) }
        talk()
        assertEquals(listOf(-100L, 0L, 100L, -100L), everyone())
        assertEquals(Mark.Kept, side("parth", "r").marks["m1"])
    }

    @Test
    fun `a move whose delete was disputed is like any other once the two have compared`() {
        connect("r")
        connect("s")
        moves()
        talk()
        deletesMove()
        talk()
        tap("rondu") { dispute(1, "m1", false, around) }
        talk()
        change("parth", "r") { askToCompare(around) }
        talk()
        assertEquals(listOf(-100L, 100L, 100L, -100L), everyone())
        assertTrue(members.keys.all { channel -> side("parth", channel).shown.entries.values.none { it.open || it.broughtBack } })
        tap("parth") { takeBack(takesBack(clock + 1), around) }
        talk()
        assertEquals(listOf(0L, 0L, 0L, 0L), everyone())
        assertEquals("the move and its taking back are both there", setOf("m2", "t2"), side("sasti", "s").rows.keys)
    }

    @Test
    fun `one person accepts a delete while comparing, and the other still disputes it`() {
        connect("r")
        connect("s")
        moves()
        talk()
        deletesMove()
        talk()
        tap("rondu") { dispute(1, "m1", false, around) }
        tap("sasti") { dispute(1, "m2", false, around) }
        talk()
        change("parth", "s") { askToCompare(around) }
        post("parth", "s")
        tap("sasti") { accept(1, "m2", around) }
        talk()
        assertEquals("both halves count on the phone that made the move", listOf(-100L, 100L, 100L), everyone().take(3))
        tap("rondu") { accept(1, "m1", around) }
        talk()
        assertEquals(listOf(0L, 0L, 0L, 0L), everyone())
    }

    @Test
    fun `a delete that is accepted while someone else in the move connects again stands for everyone`() {
        connect("r")
        connect("s")
        moves()
        tap("parth") { takeBack(takesBack(clock + 1), around) }
        talk()
        connectAgain("s", between = { deletesMove() }, meanwhile = {
            post("parth", "r")
            read("rondu", "r")
            tap("rondu") { dispute(1, "t1", false, around) }
            post("rondu", "r")
            read("parth", "r")
            while (side("parth", "s").outbox.none { it.op is Op.Pairs }) for (who in listOf("parth", "sasti")) { post(who, "s"); read(who, "s") }
            assertEquals(setOf("m2", "t2"), side("parth", "s").rows.keys)
            tap("rondu") { accept(1, "t1", around) }
            post("rondu", "r")
            read("parth", "r")
            assertEquals("the histories Parth and Sasti are comparing still have it", emptySet<String>(), side("parth", "s").rows.keys)
        })
        assertEquals("Sasti hears that it was deleted", emptySet<String>(), side("sasti", "s").rows.keys)
        assertEquals("and it stays so for Rondu", emptySet<String>(), side("rondu", "r").rows.keys + side("parth", "r").rows.keys + side("parth", "s").rows.keys)
        tap("sasti") { dispute(1, "m2", false, around) }
        talk()
        assertEquals("who can still say that it shouldn't have been", 4, listOf("parth" to "r", "parth" to "s", "rondu" to "r", "sasti" to "s").count { (who, on) -> side(who, on).rows.size == 2 })
    }

    @Test
    fun `a delete taken back while the other person accepts it, and the two compare, is taken back`() {
        for (onlySasti in listOf(false, true)) with(RulesTest()) {
            connect("r")
            connect("s")
            moves()
            talk()
            deletesMove()
            talk()
            if (!onlySasti) tap("rondu") { dispute(1, "m1", false, around) }
            tap("sasti") { dispute(1, "m2", false, around) }
            talk()
            change("parth", "s") { askToCompare(around) }
            post("parth", "s")
            tap("sasti") { accept(1, "m2", around) }
            tap("parth") { withdraw(2, "m2", around) }
            talk()
            assertEquals(listOf(-100L, 100L, 100L, -100L), everyone())
        }
    }

    @Test
    fun `a turn of a move that nobody else has goes with the one before it`() {
        val move = half("m1", -100, "Moved to Sasti")
        val back = half("t1", 100, "Move to Sasti taken back", clock + 1)
        val friends = listOf(half("m2", 100, "Moved from Rondu"), half("t2", -100, "Move from Rondu taken back", clock + 1)).associateBy { it.uid }
        for (then in listOf("accepts", "withdraws", "deletes", "deletes the last")) with(RulesTest()) {
            // Rondu has the taking back as something else.
            connect("r", mine = listOf(move, back), theirs = listOf(row("m1", 100), row("x", -100, at = later)))
            change("parth") { copy(ledgers = mapOf(3L to friends)) }
            assertEquals(setOf("t1"), side("parth", "r").alone.keys)
            fun parths() = side("parth", "r").rows.keys + phones.getValue("parth").ledgers.getValue(3).keys
            val all = setOf("m1", "t1", "m2", "t2")
            when (then) {
                "deletes" -> {
                    deletesMove(sasti = 3)
                    talk()
                    assertEquals(emptySet<String>(), parths())
                    tap("rondu") { dispute(1, "m1", false, around) }
                    talk()
                    assertEquals("with what went along with it", all, parths())
                }
                "deletes the last" -> {
                    tap("parth") { delete(listOf(Written(1, back, null), Written(3, friends["t2"], null)), around) }
                    assertEquals("nobody else knew of it", emptyMap<String, Aside>(), phones.getValue("parth").aside)
                    assertEquals(setOf("m1", "m2"), parths())
                }
                else -> {
                    tap("rondu") { dispute(1, "m1", true, around) }
                    talk()
                    assertEquals("what undoes it doesn't count without it", emptySet<String>(), parths())
                    if (then == "accepts") tap("rondu") { accept(1, "m1", around) } else tap("parth") { withdraw(1, "m1", around) }
                    talk()
                    assertEquals(if (then == "accepts") all else emptySet(), parths())
                }
            }
            assertTrue(phones.getValue("parth").aside.isEmpty())
        }
    }

    @Test
    fun `halves let go of right after a delete was taken back are ordinary entries`() {
        connect("r")
        change("parth") { copy(ledgers = mapOf(3L to emptyMap())) }
        fun friend() = phones.getValue("parth").ledgers.getValue(3)
        moves(sasti = 3)
        tap("parth") { takeBack(takesBack(clock + 1).map { if (it.personId == 2L) it.copy(personId = 3) else it }, around) }
        records("parth", row("x", 40, at = clock + 5))
        talk()
        deletesMove(sasti = 3)
        talk()
        tap("rondu") { dispute(1, "t1", false, around) }
        talk()
        assertEquals(setOf("m2", "t2"), friend().keys)
        // Parth takes the delete back. Before the relay has that, the ledger finds half of the move gone.
        tap("parth") { withdraw(1, "t1", around) }
        change("parth") { copy(ledgers = mapOf(3L to friend() - "m2")) }
        val rows = side("parth", "r").rows
        tap("parth") {
            reverse(1, clock + 5, listOf(Written(1, null, row("z", -40, "Reversed", at = clock + 6))) +
                listOf("m1", "t1").map { Written(1, rows.getValue(it), rows.getValue(it).copy(moveId = "")) }, around)
        }
        deletes("parth", "t1")
        assertEquals("nothing of the friend's changes", setOf("t2"), friend().keys)
        talk()
        assertEquals(setOf("t2"), friend().keys)
        assertEquals(listOf(-100L, 100L), balances("r"))
    }

    @Test
    fun `a turn that was added later than the move goes by itself from then on`() {
        // Parth moved it and took that back before the two connected, with someone who isn't connected.
        val friends = listOf(half("m2", 100, "Moved from Rondu"), half("t2", -100, "Move from Rondu taken back", clock + 1))
        connect("r", mine = listOf(half("m1", -100, "Moved to a friend"), half("t1", 100, "Move to a friend taken back", clock + 1)))
        change("parth") { copy(ledgers = mapOf(3L to friends.associateBy { it.uid })) }
        fun friend() = phones.getValue("parth").ledgers.getValue(3).keys

        adds("parth", "m1")
        talk()
        tap("rondu") { dispute(1, "m1", true, around) }
        talk()
        assertEquals("the taking back goes with it, since Rondu hasn't got that", emptySet<String>(), friend())
        assertEquals("nor can it be added alone", Refusal.Nothing, refused("parth") { addForBoth(1, "t1", around) })
        tap("rondu") { accept(1, "m1", around) }
        talk()
        adds("parth", "t1")
        talk()
        tap("rondu") { dispute(1, "t1", true, around) }
        talk()
        assertEquals(setOf("m2"), friend())
        tap("parth") { withdraw(1, "t1", around) }
        talk()
        assertEquals("only the taking back is gone", setOf("m2"), friend())
        assertEquals(listOf(-100L, 100L), balances("r"))
        assertTrue(phones.getValue("parth").aside.isEmpty())
    }

    @Test
    fun `half of a disputed move that they still have isn't taken for something new`() {
        connect("r")
        connect("s")
        moves()
        talk()
        connectAgain("s") {
            tap("rondu") { dispute(1, "m1", true, around) }
            post("rondu", "r")
            read("parth", "r")
            assertEquals(setOf("m2"), phones.getValue("parth").aside.keys)
        }
        assertEquals(listOf(0L, 0L, 0L, 0L), everyone())
        assertEquals(listOf(1, 1), members.getValue("s").map { side(it, "s").shown.entries.size })
        assertTrue(entry("parth", "m2", "s")!!.hub && entry("sasti", "m2", "s")!!.open)
        tap("rondu") { accept(1, "m1", around) }
        talk()
        assertEquals(listOf(-100L, 100L, 100L, -100L), everyone())
        assertTrue(phones.getValue("parth").aside.isEmpty())
    }

    @Test
    fun `a Settle up deleted while a new connection takes the old one's place takes its closing line with it`() {
        // Both balances agree as they are, so Parth's "b" and Rondu's "c" and "d" count on one phone only.
        connect("r", mine = listOf(row("a", 500), row("b", 1_200)), theirs = listOf(row("a", -500), row("c", -700, at = later), row("d", -500, at = later)))
        settles("rondu")
        talk()
        assertEquals("Parth's own 1,200 is closed by a line of his own", 1, (side("parth", "r").rows.keys - setOf("a", "b", "z")).size)
        deletes("rondu", "z")
        talk()
        tap("parth") { dispute(1, "z", false, around) }
        talk()
        // What is disputed goes on to the new connection, Rondu's Settle up with it.
        connectAgain("r", meanwhile = {
            deletes("parth", "z")
            assertEquals("the Settle up goes, and so does the line that closed with it", setOf("a", "b"), side("parth", "r").rows.keys)
        })
    }

    @Test
    fun `a deleted move that someone who connects again disputes counts for nobody until they accept it`() {
        connect("r")
        connect("s")
        moves()
        talk()
        tap("sasti") { dispute(1, "m2", true, around) }
        connectAgain("s") { deletesMove() }
        assertEquals(listOf(0L, 0L, 0L, 0L), everyone())
        tap("rondu") { dispute(1, "m1", false, around) }
        talk()
        assertEquals("Rondu wants it back, and Sasti still disputes it", listOf(0L, 0L, 0L, 0L), everyone())
        tap("sasti") { accept(1, "m2", around) }
        talk()
        assertEquals(listOf(-100L, 100L, 100L, -100L), everyone())
        assertTrue(phones.getValue("parth").aside.isEmpty())
    }

    @Test
    fun `a move that counts again just as someone in it is being compared counts for them too`() {
        connect("r")
        connect("s")
        moves()
        talk()
        deletesMove()
        talk()
        tap("rondu") { dispute(1, "m1", false, around) }
        post("rondu", "r")
        change("sasti", "s") { askToCompare(around) }
        post("sasti", "s")
        // Parth's phone hears of the dispute, and of the comparing before it could tell Sasti.
        read("parth", "r")
        read("parth", "s")
        talk()
        assertEquals(listOf(-100L, 100L, 100L, -100L), everyone())
    }

    @Test
    fun `a disputed delete that is accepted just as the two compare takes the half of someone who isn't connected along`() {
        connect("r")
        change("parth") { copy(ledgers = mapOf(3L to emptyMap())) }
        moves(sasti = 3)
        talk()
        deletesMove(sasti = 3)
        talk()
        tap("rondu") { dispute(1, "m1", false, around) }
        talk()
        assertEquals(setOf("m2"), phones.getValue("parth").ledgers.getValue(3).keys)
        change("parth", "r") { askToCompare(around) }
        post("parth", "r")
        tap("rondu") { accept(1, "m1", around) }
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
        assertTrue(phones.getValue("parth").ledgers.getValue(3).isEmpty())
    }

    @Test
    fun `half of a take-back whose other half goes alone stays, though the move doesn't count`() {
        for (reversed in listOf(false, true)) with(RulesTest()) {
            connect("r")
            change("parth") { copy(ledgers = mapOf(3L to emptyMap())) }
            fun friend() = phones.getValue("parth").ledgers.getValue(3).keys
            moves(sasti = 3)
            talk()
            // Taken back and deleted before Rondu heard of the take-back.
            tap("parth") { takeBack(takesBack(clock + 1).map { if (it.personId == 2L) it.copy(personId = 3) else it }, around) }
            deletesMove(sasti = 3)
            talk()
            tap("rondu") { dispute(1, "m1", false, around) }
            talk()
            assertEquals(setOf("m2", "t2"), friend())
            // The take-back is Rondu's as well now, with a turn of its own. Then Rondu lets the move be deleted.
            adds("parth", "t1")
            talk()
            tap("rondu") { accept(1, "m1", around) }
            talk()
            assertEquals(setOf("t2"), friend())
            // The halves don't match any more, so the ledger lets go of Rondu's half of the take-back alone.
            val t1 = side("parth", "r").rows.getValue("t1")
            if (reversed) tap("parth") {
                reverse(1, t1.timestamp, listOf(Written(1, null, row("z", -t1.amountMinor, "Reversed", at = clock + 6)), Written(1, t1, t1.copy(moveId = ""))), around)
            } else deletes("parth", "t1")
            talk()
            assertEquals("reversed: $reversed, the friend's half stays, as it does without a connection", setOf("t2"), friend())
        }
    }

    @Test
    fun `a disputed delete that is accepted just as the two connect again goes whole, and leaves what was added since`() {
        for (heard in listOf(true, false)) {
            fun friends(written: List<Written>) = written.map { if (it.personId == 2L) it.copy(personId = 3) else it }
            fun friend() = phones.getValue("parth").ledgers.getValue(3).keys
            log.getValue("r").clear()
            connect("r")
            change("parth") { copy(ledgers = mapOf(3L to emptyMap()), aside = emptyMap()) }
            moves(sasti = 3)
            tap("parth") { takeBack(friends(takesBack(clock + 1)), around) }
            talk()
            // Rondu is never told that it was put back, because it was deleted before that could go.
            tap("parth") { takeBack(friends(takesBack(clock + 2, -1, "p1" to "p2")), around) }
            deletesMove(sasti = 3)
            talk()
            tap("rondu") { dispute(1, "t1", false, around) }
            post("rondu", "r")
            read("parth", "r")
            assertEquals(setOf("m2", "t2", "p2"), friend())
            // Whether Rondu hears that the move itself counts again as well.
            if (heard) talk()
            adds("parth", "p1")
            tap("rondu") { accept(1, "t1", around) }
            post("rondu", "r")
            connectAgain("r")
            assertEquals("heard: $heard", setOf("p1"), side("parth", "r").rows.keys)
            assertEquals("heard: $heard", setOf("p2"), friend())
            assertEquals("heard: $heard", listOf(-100L, 100L), balances("r"))
        }
    }

    @Test
    fun `somebody disputes that a move was deleted just as the two compare, and it counts for everyone in it`() {
        connect("r")
        connect("s")
        moves()
        tap("parth") { takeBack(takesBack(clock + 1), around) }
        talk()
        deletesMove()
        talk()
        change("sasti", "s") { askToCompare(around) }
        post("sasti", "s")
        tap("sasti") { dispute(1, "t2", false, around) }
        talk()
        assertEquals(listOf(100L, -100L, -100L, 100L), everyone())
        assertTrue(entry("parth", "t2", "s")!!.hub)
        // What nobody has said anything of stays deleted.
        assertNull(entry("parth", "m2", "s"))
    }

    @Test
    fun `a dispute that crosses with the delete of a move does nothing, with a comparing in between too`() {
        connect("r")
        connect("s")
        moves()
        talk()
        change("parth", "s") { askToCompare(around) }
        post("parth", "s")
        deletesMove()
        post("parth", "r")
        read("rondu", "r")
        tap("rondu") { dispute(1, "m1", false, around) }
        post("rondu", "r")
        read("parth", "r")
        tap("sasti") { dispute(1, "m2", true, around) }
        talk()
        assertEquals("Rondu had it back by then", listOf(-100L, 100L, 100L, -100L), everyone())
        assertEquals(listOf(What.Dispute to "m2"), side("sasti", "s").undone.map { it.what to it.uid })
    }

    @Test
    fun `half of a move that comes back while the two compare stays here, and can be added`() {
        connect("r")
        change("parth") { copy(ledgers = mapOf(2L to emptyMap())) }
        moves()
        talk()
        val half = phones.getValue("parth").ledgers.getValue(2).values.toList()
        change("parth") { copy(ledgers = emptyMap()) }
        connect("s", mine = half, theirs = listOf(row("x", -100, at = later)))
        tap("rondu") { dispute(1, "m1", true, around) }
        talk()
        assertEquals(listOf(0L, 0L, 0L, -100L), everyone())
        change("parth", "s") { askToCompare(around) }
        post("parth", "s")
        read("parth", "s")
        tap("rondu") { accept(1, "m1", around) }
        post("rondu", "r")
        read("parth", "r")
        talk()
        assertEquals(listOf(-100L, 100L, 100L, -100L), everyone())
        assertEquals(Mark.Kept, side("parth", "s").marks["m2"])
        adds("parth", "m2", person = 2)
        talk()
        assertEquals(listOf(-100L, 100L, 100L, -200L), everyone())
    }

    @Test
    fun `while a move is disputed its taking back doesn't count either, and nothing can be added to it`() {
        connect("r")
        connect("s")
        moves()
        tap("parth") { takeBack(takesBack(clock + 1), around) }
        talk()
        assertEquals(listOf(0L, 0L, 0L, 0L), everyone())
        assertEquals("the words Sasti had, and not Rondu's name", "Taken back: From a friend", side("sasti", "s").rows.getValue("t2").note)
        tap("rondu") { dispute(1, "m1", true, around) }
        talk()
        assertEquals("not 100 the other way", listOf(0L, 0L, 0L, 0L), everyone())
        assertTrue(phones.values.all { phone -> phone.sides.values.all { it.rows.isEmpty() } })
        assertEquals(Refusal.Disputed, refused("parth") { takeBack(takesBack(clock + 2, -1, "p1" to "p2"), around) })
        tap("parth") { withdraw(1, "m1", around) }
        talk()
        assertTrue("the taking back goes with it", phones.values.all { phone -> phone.sides.values.all { it.shown.entries.isEmpty() } })
    }

    @Test
    fun `a disputed taking back leaves the move itself counting`() {
        connect("r")
        connect("s")
        moves()
        tap("parth") { takeBack(takesBack(clock + 1), around) }
        talk()
        tap("sasti") { dispute(1, "t2", true, around) }
        talk()
        assertEquals(listOf(-100L, 100L, 100L, -100L), everyone())
    }

    @Test
    fun `half of someone else's move can be disputed, and given your own words, and nothing else`() {
        connect("r")
        connect("s")
        moves()
        talk()
        assertEquals(Refusal.HalfOfMove, refused("rondu") { delete(change(1, "m1", null), around) })
        assertEquals(Refusal.HalfOfMove, refused("rondu") { edit(change(1, "m1", half("m1", 70, "Moved")), around) })
        val before = log.getValue("r").size
        edits("rondu", "m1", 100, note = "Parth moved this")
        talk()
        assertEquals("nobody else hears of it", before, log.getValue("r").size)
        assertEquals("Parth moved this", side("rondu", "r").rows.getValue("m1").note)
        // An altered app can't either.
        slips("rondu", What.Delete, Line.Remove("m1"))
        slips("rondu", What.Edit, Line.Edit("m1", -70))
        slips("rondu", What.Count, Line.Count("m1", false))
        talk()
        assertEquals(listOf(-100L, 100L, 100L, -100L), everyone())
    }

    @Test
    fun `deleting the person who disputed a move lets the other half count again`() {
        connect("r")
        connect("s")
        moves()
        talk()
        tap("sasti") { dispute(1, "m2", true, around) }
        talk()
        assertEquals(0L, side("parth", "r").balanceMinor)
        change("parth") { letGo(2, around).settleMoves(around) }
        talk()
        assertEquals(listOf(-100L, 100L), balances("r"))
    }

    @Test
    fun `half of a move that someone got by connecting goes with the rest of it`() {
        connect("r")
        change("parth") { copy(ledgers = mapOf(2L to emptyMap())) }
        moves()
        talk()
        val before = phones.getValue("parth").ledgers.getValue(2)
        change("parth") { copy(ledgers = ledgers - 2L) }
        connect("s", mine = before.values.toList())
        assertEquals(listOf(-100L, 100L, 100L, -100L), everyone())
        tap("sasti") { dispute(1, "m2", true, around) }
        talk()
        assertEquals(listOf(0L, 0L, 0L, 0L), everyone())
        tap("parth") { withdraw(2, "m2", around) }
        talk()
        assertTrue(listOf("parth" to "r", "parth" to "s", "rondu" to "r", "sasti" to "s").all { (who, on) -> side(who, on).rows.isEmpty() })
    }

    @Test
    fun `a move that doesn't wait for anyone any more counts again, whoever makes the next connection`() {
        for (by in listOf("parth", "rondu")) with(RulesTest()) {
            connect("r")
            connect("s")
            moves()
            talk()
            tap("sasti") { dispute(1, "m2", true, around) }
            talk()
            assertEquals(listOf(0L, 0L), balances("r"))
            // Rondu hasn't heard that it counts again. Nothing on Parth's phone says that it was a move, with its other half gone.
            change("parth") { letGo(2, around).settleMoves(around) }
            connectAgain("r", by = by) {
                change("parth", "r") { copy(rows = rows.mapValues { (_, it) -> it.copy(kind = Kind.Plain, moveId = "") }) }
            }
            assertEquals(by, listOf(-100L, 100L), balances("r"))
            assertTrue(members.getValue("r").none { who -> side(who, "r").shown.entries.values.any { it.open } })
        }
    }

    @Test
    fun `withdrawing a move waits while someone in it is still being compared`() {
        connect("r")
        connect("s")
        moves()
        talk()
        tap("sasti") { dispute(1, "m2", true, around) }
        talk()
        change("parth", "r") { askToCompare(around) }
        post("parth", "r")
        read("parth", "r")
        assertEquals(Refusal.Comparing, refused("parth") { withdraw(2, "m2", around) })
        talk()
        tap("parth") { withdraw(2, "m2", around) }
        talk()
        assertEquals(listOf(0L, 0L, 0L, 0L), everyone())
    }

    /** Only whoever made it can undo it, so both phones have to think the same of that. */
    @Test
    fun `after comparing again the two phones still know who made a move, and what is disputed`() {
        connect("r")
        change("rondu") { copy(ledgers = mapOf(3L to emptyMap())) }
        tap("rondu") { move(listOf(Written(1, null, half("q1", -100, "Moved to Sasti")), Written(3, null, half("q2", 100, "Moved from Parth"))), emptyMap(), around) }
        records("rondu", row("d", -40))
        talk()
        tap("parth") { dispute(1, "d", true, around) }
        talk()
        repeat(2) {
            assertTrue(entry("rondu", "q1")!!.hub)
            assertFalse("the inviter didn't make it", entry("parth", "q1")!!.hub)
            assertEquals(listOf(By.Them, By.Me), members.getValue("r").map { entry(it, "d")!!.fixer })
            assertEquals(listOf(100L, -100L), balances("r"))
            clock += 2 * 24 * 60 * 60 * 1000L
            change("parth", "r") { askToCompare(around) }
            talk()
        }
        tap("parth") { dispute(1, "q1", true, around) }
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
        assertTrue(phones.getValue("rondu").ledgers.getValue(3).isEmpty())
    }

    // --- Remove connection ---------------------------------------------------------------------

    @Test
    fun `after Remove connection neither ledger hears of the other, and what went before it counts on both`() {
        connect("r")
        records("parth", row("a", 500))
        change("parth") { remove("r", around) }
        records("parth", row("b", 70))
        records("rondu", row("c", -300))
        atOnce("r", "parth", "rondu")
        assertEquals(listOf(Stage.Left, Stage.PeerLeft), members.getValue("r").map { side(it, "r").stage })
        assertEquals("what was recorded first goes first", listOf(570L, -800L), balances("r"))
        assertTrue(members.getValue("r").all { side(it, "r").shown.entries.isEmpty() && side(it, "r").outbox.isEmpty() })
        records("rondu", row("d", -10))
        talk()
        assertEquals(listOf(570L, -810L), balances("r"))
    }

    @Test
    fun `what is disputed stays marked on each phone, for each to count or delete for itself`() {
        connect("r")
        records("parth", row("a", 500))
        records("parth", row("b", 70, at = clock + 1))
        talk()
        tap("rondu") { dispute(1, "a", true, around) }
        talk()
        change("rondu") { remove("r", around) }
        talk()
        assertEquals(listOf(70L, -70L), balances("r"))
        assertEquals(listOf(setOf("a"), setOf("a")), members.getValue("r").map { side(it, "r").shown.entries.keys })
        assertEquals("their history can't be cleared meanwhile", Refusal.Disputed, phones.getValue("parth").tied(1))
        tap("parth") { settleHere(1, "a", true, around) }
        tap("rondu") { settleHere(1, "a", false, around) }
        assertEquals(listOf(570L, -70L), balances("r"))
        assertTrue(members.getValue("r").all { side(it, "r").shown.entries.isEmpty() })
        assertNull(phones.getValue("parth").tied(1))
    }

    @Test
    fun `after Remove connection a disputed change or delete can go either way`() {
        for (deleted in listOf(true, false)) for (count in listOf(true, false)) with(RulesTest()) {
            connect("r")
            records("parth", row("a", 500))
            talk()
            if (deleted) deletes("parth", "a") else edits("parth", "a", 800)
            talk()
            tap("rondu") { dispute(1, "a", false, around) }
            change("rondu") { remove("r", around) }
            talk()
            assertEquals("what was there before counts", listOf(500L, -500L), balances("r"))
            tap("rondu") { settleHere(1, "a", count, around) }
            val expected = if (deleted) (if (count) -500L else 0L) else (if (count) -800L else -500L)
            assertEquals(expected, side("rondu", "r").balanceMinor)
        }
    }

    // --- When something is wrong ---------------------------------------------------------------

    @Test
    fun `after a message from a later version everything waits for the update`() {
        connect("r")
        records("parth", row("a", 500))
        post("parth", "r")
        change("rondu", "r") { waitForUpdate() }
        val before = side("rondu", "r")
        change("rondu") { receive("r", before.cursor + 1, Arrived.Own("x"), around) }
        assertEquals(before, side("rondu", "r"))
        change("rondu", "r") { updated() }
        talk()
        assertEquals(listOf(500L, -500L), balances("r"))
    }

    @Test
    fun `two phones that count differently compare by themselves, at most once a day`() {
        connect("r")
        records("parth", row("a", 500))
        talk()
        // Nothing the app does can cause this. It is here to be found if something ever does.
        change("rondu", "r") {
            changing {
                copy(agreed = agreed.copy(entries = agreed.entries.mapValues { (_, it) -> it.copy(now = it.now.copy(row = it.now.row!!.copy(amountMinor = -400))) }),
                    tallies = listOf(tallies.last().copy(sumMinor = -400)))
            }
        }
        records("parth", row("b", 100))
        talk()
        assertTrue(side("rondu", "r").wantsCompare)
        assertEquals("it has just compared", side("rondu", "r"), side("rondu", "r").compareIfNeeded(around))
        clock += COMPARE_EVERY_MS
        change("rondu", "r") { compareIfNeeded(around) }
        talk()
        assertFalse(side("rondu", "r").wantsCompare)
        assertEquals("nobody can tell who is right, so it is the inviter's", listOf(600L, -600L), balances("r"))
        tap("rondu") { dispute(1, "a", false, around) }
        talk()
        assertEquals("and Rondu can say that it isn't", listOf(500L, -500L), balances("r"))
    }

    @Test
    fun `a message that never came makes the two compare, even when both count the same`() {
        connect("r")
        records("parth", row("a", 500))
        post("parth", "r")
        val (_, _, message) = log.getValue("r").last()
        for ((number, compares) in listOf(message.number to false, message.number + 1 to true)) {
            val rondu = side("rondu", "r").run { receive(cursor + 1, Arrived.Theirs(message.copy(number = number)), Out(), around) }
            assertEquals(-500L, rondu.balanceMinor)
            assertEquals(compares, rondu.wantsCompare)
        }
    }

    @Test
    fun `an entry deleted just as the two compare doesn't come back`() {
        for (who in listOf("parth", "rondu")) with(RulesTest()) {
            connect("r")
            records("parth", row("a", 500))
            talk()
            change("parth", "r") { askToCompare(around) }
            post("parth", "r")
            deletes(who, "a")
            talk()
            assertEquals(listOf(0L, 0L), balances("r"))
            assertTrue(members.getValue("r").all { side(it, "r").rows.isEmpty() })
        }
    }

    @Test
    fun `a dispute accepted just as the two compare is over`() {
        connect("r")
        records("parth", row("a", 500))
        talk()
        tap("rondu") { dispute(1, "a", true, around) }
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
        change("parth", "r") { askToCompare(around) }
        post("parth", "r")
        tap("rondu") { accept(1, "a", around) }
        talk()
        assertEquals(listOf(500L, -500L), balances("r"))
        assertTrue(members.getValue("r").none { entry(it, "a")!!.open })
    }

    @Test
    fun `a comparing makes good what was missed while it ran`() {
        connect("r")
        change("parth", "r") { askToCompare(around) }
        post("parth", "r")
        read("rondu", "r")
        assertEquals(Stage.Matching, side("rondu", "r").stage)
        change("rondu", "r") { copy(wantsCompare = true) }
        talk()
        assertEquals(Stage.Active, side("rondu", "r").stage)
        assertFalse(side("rondu", "r").wantsCompare)
    }

    @Test
    fun `a phone that was away for a month gets what it missed, and a disputed entry is still disputed`() {
        connect("r")
        records("parth", row("a", 500))
        records("parth", row("b", 70, at = clock + 1))
        talk()
        tap("rondu") { dispute(1, "a", true, around) }
        edits("rondu", "b", -90)
        records("rondu", row("c", -30, at = clock + 2))
        post("rondu", "r")
        read("rondu", "r")
        // The relay no longer has any of it by the time Parth's phone is on again.
        change("parth") { caughtUp("r", log.getValue("r").size.toLong(), closed = false, around) }
        assertEquals(Stage.Lost, side("parth", "r").stage)
        talk()
        assertEquals(listOf(Dispute.Entry, Dispute.Entry), members.getValue("r").map { entry(it, "a")!!.dispute })
        assertEquals("with what Rondu changed while it was off", listOf(120L, -120L), balances("r"))
        tap("parth") { dispute(1, "b", false, around) }
        talk()
        assertEquals("which Parth can dispute like any other change", listOf(100L, -100L), balances("r"))
    }

    @Test
    fun `what was deleted while a phone was away for a month is deleted there too`() {
        connect("r", mine = listOf(row("b", 300)), theirs = listOf(row("b", -300)))
        records("parth", row("a", 500))
        talk()
        deletes("rondu", "a")
        deletes("rondu", "b")
        post("rondu", "r")
        read("rondu", "r")
        change("parth") { caughtUp("r", log.getValue("r").size.toLong(), closed = false, around) }
        assertEquals(800L, side("parth", "r").balanceMinor)
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
    }

    @Test
    fun `an old backup takes nothing back that was changed, deleted or recorded since`() {
        for (who in members.getValue("r")) with(RulesTest()) {
            connect("r")
            records("parth", row("a", 500))
            records("rondu", row("b", -70, at = clock + 1))
            talk()
            val backup = side(who, "r").rows
            edits("rondu", "a", -600)
            deletes("parth", "b")
            records("rondu", row("c", -30, at = clock + 2))
            talk()
            change(who, "r") { replaced(backup, emptySet(), around) }
            talk()
            assertEquals(who, listOf(630L, -630L), balances("r"))
        }
    }

    @Test
    fun `an entry changed on each phone while neither heard of the other has the later amount once they compare`() {
        connect("r")
        records("parth", row("a", 500))
        talk()
        for ((who, amount) in listOf("rondu" to -600L, "parth" to 800L)) {
            edits(who, "a", amount)
            talk()
            // The other phone still has it as it was.
            change(if (who == "parth") "rondu" else "parth", "r") {
                changing { copy(agreed = agreed.copy(entries = agreed.entries.mapValues { (_, it) -> it.copy(now = it.before!!, before = null) })) }.askToCompare(around)
            }
            talk()
            assertEquals(listOf(kotlin.math.abs(amount), -kotlin.math.abs(amount)), balances("r"))
        }
    }

    @Test
    fun `a restored backup leaves a disputed entry disputed`() {
        connect("r")
        records("parth", row("a", 500))
        records("parth", row("b", 70, at = clock + 1))
        talk()
        val backup = side("parth", "r").rows
        tap("rondu") { dispute(1, "a", true, around) }
        talk()
        change("parth", "r") { replaced(backup, emptySet(), around) }
        assertEquals("not for a moment", 70L, side("parth", "r").balanceMinor)
        talk()
        assertEquals(listOf(70L, -70L), balances("r"))
        assertTrue(members.getValue("r").all { entry(it, "a")!!.open })
    }

    @Test
    fun `a file doesn't bring back what is disputed`() {
        connect("r")
        records("parth", row("a", 500))
        talk()
        val file = side("parth", "r").rows
        tap("rondu") { dispute(1, "a", true, around) }
        talk()
        change("parth") { with("r", sides.getValue("r").run { copy(rows = rows + file) }).added(this, around) }
        talk()
        assertEquals(listOf(0L, 0L), balances("r"))
        assertTrue(members.getValue("r").all { entry(it, "a")!!.open && side(it, "r").shown.entries.size == 1 })
    }

    @Test
    fun `the same message handed over twice counts once`() {
        connect("r")
        records("parth", row("a", 500))
        talk()
        val before = side("rondu", "r")
        val again = log.getValue("r").last { it.third.op is Op.Change }.third
        change("rondu") { receive("r", before.cursor + 1, Arrived.Theirs(again), around) }
        assertEquals(before.copy(cursor = before.cursor + 1), side("rondu", "r"))
    }
}
