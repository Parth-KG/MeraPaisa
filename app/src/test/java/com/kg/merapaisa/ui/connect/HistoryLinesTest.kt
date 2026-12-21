package com.kg.merapaisa.ui.connect

import com.kg.merapaisa.data.OPENING_UID_PREFIX
import com.kg.merapaisa.data.Person
import com.kg.merapaisa.data.PersonWithBalance
import com.kg.merapaisa.sync.Ending
import com.kg.merapaisa.sync.memoryHome
import com.kg.merapaisa.sync.rules.Asked
import com.kg.merapaisa.sync.rules.By
import com.kg.merapaisa.sync.rules.Dispute
import com.kg.merapaisa.sync.rules.Mark
import com.kg.merapaisa.sync.rules.Phone
import com.kg.merapaisa.sync.rules.Refusal
import com.kg.merapaisa.sync.rules.Simulator
import com.kg.merapaisa.sync.rules.Stage
import com.kg.merapaisa.sync.rules.TalkingPhones
import com.kg.merapaisa.sync.rules.ThisTest
import com.kg.merapaisa.sync.rules.accept
import com.kg.merapaisa.sync.rules.addForBoth
import com.kg.merapaisa.sync.rules.comparedRead
import com.kg.merapaisa.sync.rules.dispute
import com.kg.merapaisa.sync.rules.endRead
import com.kg.merapaisa.sync.rules.fix
import com.kg.merapaisa.sync.rules.remove
import com.kg.merapaisa.sync.rules.sayTheSame
import com.kg.merapaisa.sync.rules.settleHere
import com.kg.merapaisa.sync.rules.settleMoves
import com.kg.merapaisa.sync.rules.withdraw
import com.kg.merapaisa.sync.store.toRow
import com.kg.merapaisa.sync.store.toTransaction
import com.kg.merapaisa.sync.wire.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentSkipListMap
import java.util.stream.LongStream

/** What each line of a history says once two phones share it, on both of them. */
class HistoryLinesTest : TalkingPhones() {

    private val people = mapOf("parth" to mapOf(1L to "Rondu", 2L to "Sasti", 3L to "Diya"), "rondu" to mapOf(1L to "Parth"), "sasti" to mapOf(1L to "Parth"))

    private fun history(who: String, person: Long = 1, ending: Ending? = Ending.CaughtUp, now: Long = clock): SharedHistory =
        historyIn(phones.getValue(who), person, people.getValue(who), ending, now)

    private fun line(who: String, uid: String = "a", person: Long = 1, ending: Ending? = Ending.CaughtUp): HistoryLine =
        history(who, person, ending).lines.single { it.entry.uid == uid }

    private fun HistoryLine.offers() = actions.map { it.label }
    private fun HistoryLine.menu() = disputes.map { it.label }

    /** An entry of Rondu's for ₹5 that both have: Parth owes it. */
    private fun rondusEntry() {
        connect("r")
        records("rondu", row("a", 500))
        talk()
    }

    @Test
    fun `with nobody connected a history is its entries and nothing else`() {
        val entries = listOf(row("a", 500).toTransaction(1, 1))
        val shared = historyOf(PersonWithBalance(Person(id = 1, name = "Rondu"), 500), entries, null, null, emptyMap(), clock)
        assertEquals(SharedHistory(listOf(HistoryLine(entries.single()))), shared)
    }

    @Test
    fun `only the one who didn't record an entry can dispute it`() {
        rondusEntry()
        val (parth, rondu) = line("parth") to line("rondu")
        assertEquals(listOf("Dispute this entry"), parth.menu())
        assertTrue(parth.byThem && parth.counts && parth.both && parth.status == null)
        assertTrue(rondu.menu().isEmpty() && rondu.offers().isEmpty() && !rondu.byThem && rondu.status == null)
    }

    @Test
    fun `a disputed entry is struck out on both phones, and each says what to do`() {
        rondusEntry()
        tap("parth") { dispute(1, "a", true, around) }
        talk()
        val (parth, rondu) = line("parth") to line("rondu")
        assertEquals("You dispute this, so it doesn't count.", parth.status)
        assertEquals("Parth disputes this, so it doesn't count.", rondu.status)
        assertEquals("nothing has been put right, so there is nothing to accept", listOf("Stop disputing"), parth.offers())
        assertEquals(listOf("Fix it", "Withdraw"), rondu.offers())
        assertTrue(listOf(parth, rondu).all { !it.counts && it.disputed && it.disputes.isEmpty() })
        assertEquals("1 disputed", attentionOf(side("parth", "r")))

        tap("rondu") { fix(1, "a", row("a", 300), around) }
        talk()
        assertEquals("Rondu has fixed this. Accept it and it counts.", line("parth").status)
        assertEquals("You've fixed this. It counts once Parth accepts it.", line("rondu").status)
        assertEquals("the figure is the one to accept", -300L, line("parth").entry.amountMinor)
        assertEquals(listOf("Accept"), line("parth").offers())
        tap("parth") { accept(1, "a", around) }
        talk()
        assertTrue(listOf("parth", "rondu").all { line(it).counts && !line(it).disputed })
        assertNull(attentionOf(side("parth", "r")))
    }

    @Test
    fun `a disputed change says both figures, and the one before counts`() {
        rondusEntry()
        edits("rondu", "a", 800)
        talk()
        assertEquals("Rondu changed ₹5 to ₹8.", line("parth").status)
        assertEquals(listOf("Dispute the change", "Dispute this entry"), line("parth").menu())
        assertNull("nobody is told of their own change", line("rondu").status)

        tap("parth") { dispute(1, "a", false, around) }
        talk()
        assertEquals("Rondu changed ₹5 to ₹8. You dispute that, so ₹5 counts.", line("parth").status)
        assertEquals(listOf("Stop disputing"), line("parth").offers())
        assertEquals("You changed ₹5 to ₹8. Parth disputes that, so ₹5 counts.", line("rondu").status)
        assertTrue(line("parth").counts && line("parth").disputed)
        assertEquals("the fix starts from what was disputed", 800L, line("rondu").toFix!!.amountMinor)
        assertEquals(Refusal.Disputed, line("rondu").stays)

        tap("rondu") { fix(1, "a", row("a", 600), around) }
        talk()
        assertEquals("Rondu changed it again, to ₹6. Until you accept that, ₹5 counts.", line("parth").status)
        assertEquals(listOf("Accept"), line("parth").offers())
        assertEquals("You changed it again, to ₹6. Until Parth accepts that, ₹5 counts.", line("rondu").status)
    }

    @Test
    fun `a dispute ended just as they put the entry right stays, and says why`() {
        rondusEntry()
        tap("parth") { dispute(1, "a", true, around) }
        talk()
        tap("rondu") { fix(1, "a", row("a", 300), around) }
        post("rondu", "r")
        // Parth's phone still shows the old figure.
        tap("parth") { accept(1, "a", around) }
        talk()
        assertEquals(listOf("Your answer about “Lunch” wasn't used, because Rondu had changed it by then. Have another look at it."), history("parth").notices.single().lines)
        assertEquals("Rondu has fixed this. Accept it and it counts.", line("parth").status)
        assertEquals(listOf("Accept"), line("parth").offers())
        assertTrue(listOf("parth", "rondu").none { line(it).counts })
    }

    @Test
    fun `a change that isn't to the amount says what it was`() {
        rondusEntry()
        edits("rondu", "a", 500, note = "Dinner")
        talk()
        assertEquals("Rondu changed the note from “Lunch”.", line("parth").status)
        tap("parth") { dispute(1, "a", false, around) }
        talk()
        assertEquals("Rondu changed the note from “Lunch”. You dispute that, so it counts as it was.", line("parth").status)
        tap("parth") { accept(1, "a", around) }
        talk()
        edits("rondu", "a", -500)
        talk()
        assertEquals("Rondu turned this the other way round.", line("parth").status)
    }

    @Test
    fun `an entry they deleted stays to be disputed, and one of your own is just gone`() {
        rondusEntry()
        deletes("rondu", "a")
        talk()
        assertTrue(history("rondu").lines.isEmpty())
        val gone = line("parth")
        assertEquals("Rondu deleted this.", gone.status)
        assertTrue(!gone.counts && !gone.disputed)
        assertEquals(listOf("Dispute"), gone.offers())
        assertNull("nothing is open", attentionOf(side("parth", "r")))

        tap("parth") { dispute(1, "a", false, around) }
        talk()
        assertEquals("Rondu deleted this. You dispute that, so it still counts.", line("parth").status)
        assertEquals("You deleted this. Parth disputes that, so it still counts.", line("rondu").status)
        assertEquals("there is nothing to put right", listOf("Withdraw"), line("rondu").offers())
        assertNull("it leaves the entry as it was", asksFirst("rondu"))
    }

    private fun asks(line: HistoryLine, action: LineAction) =
        com.kg.merapaisa.ui.dialogs.asksFirst(line, action, PersonWithBalance(Person(id = 1, name = "Parth"), 0))

    @Test
    fun `deleting a move once the connection is over says who it goes from`() {
        rondusEntry()
        val line = line("rondu").let { it.copy(entry = it.entry.copy(moveId = "m1")) }
        val everyone = asks(line, LineAction(Step.Drop, "a", "Delete it", goes = Goes.Everyone))!!
        assertEquals("Delete this move?", everyone.title)
        assertEquals("It goes from your ledger and from everyone in it you're still connected with. This can't be undone.", everyone.body)
        val here = asks(line.copy(counts = true), LineAction(Step.Drop, "a", "Delete it", goes = Goes.Here))!!
        assertEquals("Delete this move?", here.title)
        assertEquals("It goes from your ledger, so the ₹5 stops counting. This can't be undone.", here.body)
    }

    private fun asksFirst(who: String) = line(who).let { com.kg.merapaisa.ui.dialogs.asksFirst(it, it.actions.single { a -> a.step == Step.Withdraw }, PersonWithBalance(Person(id = 1, name = "Parth"), 0)) }

    @Test
    fun `withdrawing an entry is asked about first`() {
        rondusEntry()
        tap("parth") { dispute(1, "a", true, around) }
        talk()
        assertEquals("It goes from both phones, so the ₹5 never counts. This can't be undone.", asksFirst("rondu")!!.body)
    }

    @Test
    fun `what hasn't gone yet says so, and only once the relay couldn't be reached`() {
        connect("r")
        records("parth", row("a", 500))
        assertNull(line("parth").status)
        assertEquals("Goes to Rondu once you're online.", line("parth", ending = Ending.Offline).status)
        assertEquals("Goes to Rondu in a little while.", line("parth", ending = Ending.Busy).status)
        assertTrue(line("parth", ending = Ending.FullToday).status!!.startsWith("Goes to Rondu after "))
        talk()
        assertNull("it has gone", line("parth", ending = Ending.Offline).status)
        tap("rondu") { dispute(1, "a", true, around) }
        assertEquals("You dispute this, so it doesn't count. Goes to Parth once you're online.", line("rondu", ending = Ending.Offline).status)
    }

    @Test
    fun `what only one of you had counts on both, and the history says so until it is read`() {
        connect("r", mine = listOf(row("a", 500), row("b", 200, at = clock - 40L * 24 * 3_600_000)), theirs = listOf(row("c", 900, at = clock - 90L * 24 * 3_600_000)))
        assertNull(line("parth").status)
        assertEquals(listOf("Dispute this entry"), line("parth", "c").menu())
        assertEquals(listOf("Dispute this entry"), line("rondu").menu())
        assertNull("nobody has anything to go through", attentionOf(side("parth", "r")))
        val notice = history("parth").notices.single()
        assertEquals(
            listOf("1 entry that only Rondu had now counts on both phones, and so do 2 of yours. If it's wrong or here twice, you can dispute it."), notice.lines
        )
        assertEquals(listOf(NoticeStep.ComparedRead), notice.steps)
        change("parth", "r") { comparedRead() }
        assertEquals(emptyList<HistoryNotice>(), history("parth").notices)
        assertEquals("the other one reads it on their own phone", 1, history("rondu").notices.size)
    }

    @Test
    fun `where the balances agreed, what only one has says so, and can be added for the other`() {
        connect("r", mine = listOf(row("a", 500), row("b", 200)), theirs = listOf(row("c", -700, at = clock - 90L * 24 * 3_600_000)))
        assertEquals("Only on your phone.", line("parth").status)
        assertEquals(listOf("Add it for Rondu too"), line("parth").offers())
        assertNull(line("parth").stays)
        assertEquals(
            listOf("Your balances agree already, so nothing else was added: 2 entries stay only on your phone, and 1 only on Rondu's."), history("parth").notices.single().lines
        )
        tap("parth") { addForBoth(1, "a", around) }
        assertNull(line("parth").status)
        talk()
        assertEquals(listOf("Dispute this entry"), line("rondu").menu())
        assertEquals(-1_200L, side("rondu", "r").balanceMinor)
    }

    @Test
    fun `an opening balance and the entries folded into it say which phone has what`() {
        connect("r", mine = listOf(row("a", 500), row("b", 200)), theirs = listOf(row("${OPENING_UID_PREFIX}1", -700, at = clock - 1, kind = Kind.Opening)), cleared = setOf("a", "b"))
        assertEquals("Only on your phone. Rondu counts it in an opening balance.", line("parth").status)
        assertTrue(line("parth").offers().isEmpty())
        assertEquals("Only on your phone. Parth has the entries it stands for.", line("rondu", "${OPENING_UID_PREFIX}1").status)
    }

    @Test
    fun `the same thing recorded by both is noticed for a week, once for each`() {
        connect("r")
        val hour = 3_600_000L
        records("parth", row("m1", -500, at = clock - 2 * hour))
        records("parth", row("m2", -500, note = "", at = clock - 30 * hour))
        records("parth", row("m3", 500, at = clock - hour))
        records("rondu", row("a", 500, at = clock))
        talk()
        val line = line("parth")
        assertEquals("You recorded ₹5 too, “Lunch”, 2 hours earlier.", line.status)
        assertEquals(listOf("It's the same one"), line.offers())
        assertEquals("m1", line.actions.single().mine)
        assertEquals("their phone says it of the other one", "You recorded ₹5 too, “Lunch”, 2 hours later.", line("rondu", "m1").status)
        assertTrue(listOf("m1", "m2", "m3").all { line("parth", it).status == null })
        assertNull("a week on nobody is asked", history("parth", now = clock + 8 * 24 * hour).lines.single { it.entry.uid == "a" }.status)

        tap("parth") { sayTheSame(1, "a", "m1", around) }
        talk()
        assertEquals(listOf("a", "m3", "m2"), history("parth").lines.map { it.entry.uid })
    }

    @Test
    fun `everyone in a disputed move reads why it doesn't count, and only those connected can be named to its maker`() {
        connect("r")
        connect("s")
        moves()
        talk()
        assertEquals(listOf("Dispute this entry"), line("rondu", "m1").menu())
        assertEquals(Refusal.HalfOfMove, line("rondu", "m1").stays)
        tap("rondu") { dispute(1, "m1", true, around) }
        talk()
        assertEquals("You dispute this, so it doesn't count.", line("rondu", "m1").status)
        assertEquals("Rondu disputes this, so it doesn't count.", line("parth", "m1").status)
        assertEquals("Rondu disputes this move, so it doesn't count.", line("parth", "m2", person = 2).status)
        assertEquals("Someone else in this move disputes it, so it doesn't count.", line("sasti", "m2").status)
        assertEquals(listOf("Withdraw"), line("parth", "m2", person = 2).offers())
        assertEquals(listOf("Dispute it too"), line("sasti", "m2").offers())
        assertTrue(listOf(line("parth", "m1"), line("parth", "m2", person = 2), line("sasti", "m2")).none { it.counts })
    }

    @Test
    fun `a move they read other words about keeps its new note here`() {
        connect("r")
        connect("s")
        moves()
        talk()
        assertTrue("Sasti was told something else", line("parth", "m2", person = 2).noteStays)
        assertFalse(line("parth", "m1").noteStays)
        assertFalse("half of someone else's move says so anyway", line("rondu", "m1").noteStays)
    }

    @Test
    fun `the half of someone who isn't connected is struck out too`() {
        connect("r")
        change("parth") { copy(ledgers = ledgers + (3L to emptyMap())) }
        moves(sasti = 3)
        talk()
        assertTrue(line("parth", "m2", person = 3).counts)
        tap("rondu") { dispute(1, "m1", true, around) }
        talk()
        val half = line("parth", "m2", person = 3)
        assertEquals("Rondu disputes this move, so it doesn't count.", half.status)
        assertFalse(half.counts)
        assertEquals(LineAction(Step.Withdraw, "m1", "Withdraw", about = 1), half.actions.single())
    }

    @Test
    fun `a deleted move that is disputed counts again, and says why everywhere`() {
        connect("r")
        connect("s")
        moves()
        talk()
        deletesMove()
        talk()
        assertEquals("Parth deleted this.", line("rondu", "m1").status)
        tap("rondu") { dispute(1, "m1", true, around) }
        talk()
        assertEquals("You deleted this. Rondu disputes that, so it still counts.", line("parth", "m1").status)
        assertEquals("You deleted this move. Rondu disputes that, so it still counts.", line("parth", "m2", person = 2).status)
        assertEquals("Parth deleted this move. Someone else in it disputes that, so it still counts.", line("sasti", "m2").status)
        assertTrue(line("sasti", "m2").counts)
        assertEquals(listOf("Dispute the delete too"), line("sasti", "m2").menu())
    }

    @Test
    fun `with the connection gone a disputed entry is for each to settle alone`() {
        rondusEntry()
        records("rondu", row("b", 700))
        talk()
        edits("rondu", "b", 900)
        talk()
        tap("parth") { dispute(1, "a", true, around) }
        tap("parth") { dispute(1, "b", false, around) }
        talk()
        change("parth") { remove("r", around) }
        talk()
        assertEquals("You dispute this, so it doesn't count. You're no longer connected, so this is yours to settle.", line("parth").status)
        assertEquals(listOf("Count it", "Delete it"), line("rondu").offers())
        assertEquals(listOf("Count ₹9", "Count ₹7"), line("rondu", "b").offers())
        val delete = line("rondu").actions.last()
        assertEquals(Goes.Here, delete.goes)
        assertEquals("Delete this entry?", asks(line("rondu"), delete)!!.title)
        assertEquals("It goes from your ledger, so the ₹5 never counts. This can't be undone.", asks(line("rondu"), delete)!!.body)
        assertNull("the entry stays, as it was before", asks(line("rondu", "b"), line("rondu", "b").actions.last()))
        assertNull("nothing goes", asks(line("rondu"), line("rondu").actions.first()))
        val (nine, _) = line("rondu", "b").actions
        tap("rondu") { settleHere(1, nine.id, true, around) }
        assertEquals(900L, line("rondu", "b").entry.amountMinor)
        assertNull(line("rondu", "b").status)
        assertTrue("whoever removed it knows", history("parth").notices.isEmpty())
    }

    @Test
    fun `whoever didn't end the connection is told of it until they have read it`() {
        rondusEntry()
        assertNull(attentionOf(side("rondu", "r")))
        change("parth") { remove("r", around) }
        assertTrue("on its way", history("rondu").notices.isEmpty())
        assertEquals(listOf("You've removed the connection, and Rondu hears of it once you're online."), history("parth").notices.single().lines)
        talk()
        val notice = history("rondu").notices.single()
        assertEquals(listOf("Parth removed the connection. Your ledger stays as it is."), notice.lines)
        assertEquals(listOf(NoticeStep.EndRead), notice.steps)
        assertEquals("connection ended", attentionOf(side("rondu", "r")))
        assertNull(attentionOf(side("parth", "r")))
        change("rondu", "r") { endRead() }
        assertTrue(history("rondu").notices.isEmpty())
        assertNull(attentionOf(side("rondu", "r")))
    }

    @Test
    fun `a connection lost with a phone is one to make again`() {
        rondusEntry()
        for ((stage, says) in listOf(Stage.Gone to "The connection with Rondu has ended.", Stage.Cut to "Your connection with Rondu stayed on the phone you had before.")) {
            change("parth") { copy(sides = sides + ("r" to sides.getValue("r").copy(stage = stage))) }
            val notice = history("parth").notices.single()
            assertTrue(notice.lines.single(), notice.lines.single().startsWith(says) && notice.lines.single().endsWith("Connect again to carry on."))
            assertEquals(listOf(NoticeStep.ConnectAgain, NoticeStep.EndRead), notice.steps)
        }
    }

    @Test
    fun `a fix nobody accepted before the connection went is not offered for accepting`() {
        rondusEntry()
        tap("parth") { dispute(1, "a", true, around) }
        talk()
        tap("rondu") { fix(1, "a", row("a", 300), around) }
        talk()
        change("parth") { remove("r", around) }
        talk()
        assertEquals("Rondu fixed this, and you hadn't accepted it, so it doesn't count. You're no longer connected, so this is yours to settle.", line("parth").status)
        assertEquals("You fixed this, and Parth hadn't accepted it, so it doesn't count. You're no longer connected, so this is yours to settle.", line("rondu").status)
    }

    @Test
    fun `what came to nothing is said above the history until it is read`() {
        rondusEntry()
        edits("parth", "a", -600)
        deletes("rondu", "a")
        atOnce("r", "rondu", "parth")
        val notice = history("parth").notices.single()
        assertEquals(listOf("Your change to “Lunch” wasn't used, because Rondu did something to it first."), notice.lines)
        assertEquals(listOf(NoticeStep.GotIt), notice.steps)
        assertEquals(side("parth", "r").undone.map { it.id }.toSet(), notice.ids)
    }

    @Test
    fun `an entry keeps its name in that once the connection is over`() {
        rondusEntry()
        edits("parth", "a", -600)
        edits("rondu", "a", 700)
        atOnce("r", "rondu", "parth")
        change("parth") { remove("r", around) }
        talk()
        assertEquals(listOf("Your change to “Lunch” wasn't used, because Rondu did something to it first."), history("parth").notices.last().lines)
    }

    @Test
    fun `a removal that waits for the phone to be online says so, since nothing can be settled meanwhile`() {
        rondusEntry()
        tap("parth") { dispute(1, "a", true, around) }
        talk()
        change("parth") { remove("r", around) }
        assertEquals(emptyList<LineAction>(), line("parth").actions)
        assertEquals(
            listOf("You've removed the connection, and Rondu hears of it once you're online. After that you can count or delete the disputed entry."),
            history("parth").notices.single().lines
        )
    }

    @Test
    fun `while the phones compare, the history says why little can be done`() {
        rondusEntry()
        change("parth", "r") { copy(stage = Stage.Lost) }
        assertTrue(history("parth").notices.single().lines.single().startsWith("Your phone and Rondu's are comparing"))
        assertTrue(line("parth").let { it.actions.isEmpty() && it.disputes.isEmpty() && it.stays == Refusal.Comparing })
    }

    // --- Over histories nobody thought of --------------------------------------------------------

    @Test
    fun `everything a line offers can be done, and everything that can be done is offered`() {
        val seen = ConcurrentHashMap<Step, Int>()
        val failed = ConcurrentSkipListMap<Long, Throwable>()
        LongStream.range(0, 400).parallel().forEach { seed ->
            fun look(phone: Phone, now: Long) = checkHistories(seed, phone, now) { seen.merge(it, 1, Int::plus) }
            try {
                Simulator(seed, trouble = seed % 2 == 0L, look = ::look) { _, around -> memoryHome(around) }.run()
            } catch (e: AssertionError) {
                failed[seed] = e
            }
        }
        failed.values.take(6).drop(1).forEach { println(it.message.orEmpty().take(600)) }
        failed.values.firstOrNull()?.let { throw it }
        assertEquals(Step.entries.toSet(), seen.keys.toSet())
    }

    private fun checkHistories(seed: Long, phone: Phone, now: Long, seen: (Step) -> Unit) {
        val names = phone.people.associateWith { "Person $it" }
        for (person in phone.people) {
            val shared = historyIn(phone, person, names, Ending.Offline, now)
            fun say(what: String) = "seed $seed, person $person: $what, in $phone"
            val side = phone.sideOf(person)
            assertEquals(say("what counts adds up"), phone.rowsOf(person).values.sumOf { it.amountMinor }, shared.lines.filter { it.counts }.sumOf { it.entry.amountMinor })
            assertEquals(say("each entry once"), shared.lines.size, shared.lines.map { it.entry.uid to it.entry.id }.toSet().size)
            for (line in shared.lines) {
                if (!line.counts || line.disputed) assertTrue(say("a reason for $line"), line.status != null)
                if (line.disputed && side != null && (side.ended || side.connected && side.stage == Stage.Active) && line.both)
                    assertTrue(say("something to do about $line"), line.actions.isNotEmpty())
                for (action in line.actions + line.disputes) {
                    seen(action.step)
                    val done = phone.does(action.about ?: person, action, line)
                    // A move goes for everyone in it at once, so it waits while one of them is still being compared.
                    val waits = action.step == Step.Withdraw && line.entry.moveId.isNotEmpty() && done is Asked.No && done.why == Refusal.Comparing
                    assertTrue(say("$action can be done, and not $done".take(300)), waits || done is Asked.Ok)
                    // What the question before a delete says goes is what goes.
                    if (action.goes != null && done is Asked.Ok) {
                        // As the app has it after the step, once the moves are settled.
                        val after = done.phone.settleMoves(ThisTest)
                        assertTrue(say("$action deletes it"), line.entry.uid !in after.rowsOf(person))
                        val others = (phone.people - person).filter { phone.everythingOf(it) != after.everythingOf(it) }
                        if (action.goes == Goes.Here) assertEquals(say("$action leaves everyone else as they were"), emptyList<Long>(), others)
                        else assertTrue(say("$action reaches someone else in the move"), others.isNotEmpty())
                    }
                }
            }
            // The other way round: nothing that the rules allow is missing from the screen.
            if (side == null || side.ended || !side.connected || side.stage != Stage.Active) continue
            val offered = shared.lines.flatMap { it.actions + it.disputes }.map { it.step to it.id }.toSet()
            for (entry in side.shown.entries.values) {
                fun there(step: Step) = assertTrue(say("$step of $entry"), step to entry.uid in offered)
                if (phone.accept(person, entry.uid, ThisTest) is Asked.Ok) there(Step.Accept)
                // Where a later turn of a move is disputed, that is the line to withdraw, and not the move before it.
                if ((entry.open || entry.broughtBack) && phone.withdraw(person, entry.uid, ThisTest) is Asked.Ok) there(Step.Withdraw)
                if (entry.dispute != Dispute.None && entry.fixer == By.Me && entry.now.row != null) there(Step.Fix)
                val whole = phone.dispute(person, entry.uid, true, ThisTest) is Asked.Ok
                val change = phone.dispute(person, entry.uid, false, ThisTest) is Asked.Ok
                val either = Step.Dispute to entry.uid in offered || Step.DisputeChange to entry.uid in offered
                if (whole || change) assertTrue(say("a dispute of $entry"), either)
                if (entry.kind != Kind.Move) {
                    if (whole) there(Step.Dispute)
                    if (change) there(Step.DisputeChange)
                }
            }
        }
    }

    private fun Phone.does(person: Long, action: LineAction, line: HistoryLine): Asked = when (action.step) {
        Step.Dispute -> dispute(person, action.id, true, ThisTest)
        Step.DisputeChange -> dispute(person, action.id, false, ThisTest)
        Step.Accept -> accept(person, action.id, ThisTest)
        Step.Withdraw -> withdraw(person, action.id, ThisTest)
        Step.Fix -> fix(person, action.id, line.toFix!!.toRow().copy(note = "Fixed"), ThisTest)
        Step.AddForBoth -> addForBoth(person, action.id, ThisTest)
        Step.SameOne -> sayTheSame(person, action.id, action.mine, ThisTest)
        Step.Count -> settleHere(person, action.id, true, ThisTest)
        Step.Drop -> settleHere(person, action.id, false, ThisTest)
    }

    private val Phone.people: Set<Long> get() = sides.values.map { it.personId }.toSet() + ledgers.keys + aside.values.map { it.personId }

    /** All this phone holds about [person]: their ledger, the connection's record of it, what waits to go, and halves set aside. */
    private fun Phone.everythingOf(person: Long) = listOf(
        rowsOf(person), sideOf(person)?.shown, sideOf(person)?.agreed, sideOf(person)?.outbox, aside.values.filter { it.personId == person }
    )

    private fun Phone.rowsOf(person: Long) = sideOf(person)?.rows ?: ledgers[person].orEmpty()

    private fun historyIn(phone: Phone, person: Long, names: Map<Long, String>, ending: Ending?, now: Long): SharedHistory {
        val entries = phone.rowsOf(person).values.sortedByDescending { it.timestamp }.mapIndexed { i, row -> row.toTransaction(person, i + 1) }
        val them = PersonWithBalance(Person(id = person, name = names.getValue(person)), entries.sumOf { it.amountMinor })
        return historyOf(them, entries, phone, ending, names, now)
    }

    @Test
    fun `what undoing something has to name is who else has it, and what was closed on this phone alone`() {
        connect("r", mine = listOf(row("old", 70), row("older", -70)))
        assertEquals(Mark.Kept, side("parth", "r").marks["old"])
        records("parth", row("a", 200))
        talk()
        assertEquals(setOf(1L to "a"), history("parth").phones.both)
        assertEquals(emptySet<String>(), history("parth").phones.closedHere)
        settles("parth")
        talk()
        val phones = history("parth").phones
        assertTrue("the entries only this phone has are closed", phones.closedHere.containsAll(setOf("old", "older")))
        assertEquals(2, phones.both.size)
    }
}
