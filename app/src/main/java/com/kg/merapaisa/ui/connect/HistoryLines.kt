package com.kg.merapaisa.ui.connect

import com.kg.merapaisa.data.PersonWithBalance
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.sync.Ending
import com.kg.merapaisa.sync.rules.By
import com.kg.merapaisa.sync.rules.Dispute
import com.kg.merapaisa.sync.rules.Mark
import com.kg.merapaisa.sync.rules.Phone
import com.kg.merapaisa.sync.rules.Refusal
import com.kg.merapaisa.sync.rules.Row
import com.kg.merapaisa.sync.rules.Shared
import com.kg.merapaisa.sync.rules.Side
import com.kg.merapaisa.sync.rules.Stage
import com.kg.merapaisa.sync.rules.mentions
import com.kg.merapaisa.sync.rules.moveOf
import com.kg.merapaisa.sync.rules.tied
import com.kg.merapaisa.sync.rules.turn
import com.kg.merapaisa.sync.rules.whyItStays
import com.kg.merapaisa.sync.store.toRow
import com.kg.merapaisa.sync.store.toTransaction
import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.What
import com.kg.merapaisa.ui.format.SignStyle
import com.kg.merapaisa.ui.format.amountString
import kotlin.math.abs

/** Something this person can say or do about an entry because someone else has it too. */
enum class Step { Dispute, DisputeChange, Accept, Fix, Withdraw, AddForBoth, SameOne, Count, Drop }

/** [id] is what both phones call the entry, or this phone's uid, as the step needs it. */
data class LineAction(
    val step: Step,
    val id: String,
    val label: String,
    /** This person's own entry, which goes. */
    val mine: String = "",
    /** Whose entry it is, where that isn't the person whose history this is. */
    val about: Long? = null,
    /** Where the entry goes for good, for a step that deletes it, so the history asks first. */
    val goes: Goes? = null
)

/** Who loses an entry that is deleted once a connection is over. */
enum class Goes {
    /** This ledger alone. */
    Here,

    /** A move, from this ledger and from everyone in it who is still connected. */
    Everyone
}

/** One entry as a history shows it: the entry, and where it stands between the two people. */
data class HistoryLine(
    val entry: Transaction,
    /** It is in the balance. */
    val counts: Boolean = true,
    val status: String? = null,
    /** Somebody has still to settle whether it counts. */
    val disputed: Boolean = false,
    val byThem: Boolean = false,
    /** Both phones have it. */
    val both: Boolean = false,
    /** Right under it. */
    val actions: List<LineAction> = emptyList(),
    /** What can be disputed about it, from its menu and from the sheet that edits it. */
    val disputes: List<LineAction> = emptyList(),
    /** Why it can't be changed or deleted, where it can't. */
    val stays: Refusal? = null,
    /** What "Fix it" opens, which isn't always what counts meanwhile. */
    val toFix: Transaction? = null,
    /** A move they read other words about, so a new note here is only for this phone. */
    val noteStays: Boolean = false
)

/** What stands above a history, with the button that answers it. */
data class HistoryNotice(val lines: List<String>, val steps: List<NoticeStep> = emptyList(), val ids: Set<String> = emptySet())

/** [GotIt] is for what came to nothing, [ComparedRead] for what comparing did, and [EndRead] for a connection that is over. */
enum class NoticeStep(val label: String) { ConnectAgain("Connect again"), GotIt("Got it"), ComparedRead("Got it"), EndRead("Got it") }

data class SharedHistory(
    val lines: List<HistoryLine>,
    val notices: List<HistoryNotice> = emptyList(),
    /** Why this history can't be cleared, or null when it can. */
    val tied: Refusal? = null,
    val phones: OnPhones = OnPhones()
)

/** What undoing something has to say of the phones this one is connected with. */
data class OnPhones(
    /** Entries that the person they are with has as well, by person and uid. */
    val both: Set<Pair<Long, String>> = emptySet(),
    /** What a Settle up or a Reverse closed on this phone alone, and what closed it. Another Reverse leaves these as they are. */
    val closedHere: Set<String> = emptySet()
)

private fun onPhones(personId: Long, phone: Phone): OnPhones {
    val sides = phone.sides.values.filter { it.connected }
    val side = sides.firstOrNull { it.personId == personId }
    val closings = side?.shown?.entries?.values.orEmpty().mapNotNull { it.closing?.uid }
    return OnPhones(
        both = sides.flatMap { one -> one.shown.entries.values.filter { it.counting != null }.map { one.personId to it.localUid } }.toSet(),
        closedHere = side?.rows?.keys.orEmpty().filter { side!!.shown.byRow(it) == null && side.isClosed(it) }.toSet() + closings
    )
}

/** The history of someone, with what the two phones have to say about it. With nobody connected it is just the entries. */
internal fun historyOf(person: PersonWithBalance, entries: List<Transaction>, phone: Phone?, ending: Ending?, people: Map<Long, String>, now: Long): SharedHistory {
    if (phone == null) return SharedHistory(entries.map { HistoryLine(it) })
    val words = Standing(person, phone, ending, people, now)
    val here = entries.map(words::lineOf)
    val uids = entries.map { it.uid }.toSet()
    val away = words.away().filter { it.entry.uid !in uids }
    return SharedHistory((here + away).sortedByDescending { it.entry.timestamp }, words.notices(), phone.tied(person.id), onPhones(person.id, phone))
}

/** What Balances says beside which way the balance runs, or null. */
internal fun attentionOf(side: Side): String? {
    val disputed = side.shown.entries.values.count { it.open }
    return listOfNotNull(
        if (disputed > 0) "$disputed disputed" else null,
        if (side.endUnread) "connection ended" else null
    ).joinToString(", ").ifEmpty { null }
}

private class Standing(val person: PersonWithBalance, val phone: Phone, val ending: Ending?, val people: Map<Long, String>, val now: Long) {

    private val name = person.name
    private val side = phone.sideOf(person.id)
    private val settled = side != null && side.connected && side.stage == Stage.Active
    private val shared = side?.shown?.entries?.values.orEmpty()
    private val byRow = shared.filter { it.counting != null }.associateBy { it.localUid }
    private val closings = shared.mapNotNull { it.closing?.uid }.toSet()
    private val twins = if (settled) twins() else emptyMap()

    fun lineOf(entry: Transaction): HistoryLine {
        val stays = phone.whyItStays(person.id, entry.uid)
        val both = byRow[entry.uid]
        val line = when {
            both != null -> lineOf(both, entry)
            settled -> alone(entry)
            else -> HistoryLine(entry, status = disputedElsewhere(entry.moveId, entry.toRow().turn())?.let { if (it.deleted) countsAgain(it.name) else null })
        }
        return line.copy(stays = stays)
    }

    /** What isn't in the ledger and is still for someone to settle, or to dispute. */
    fun away(): List<HistoryLine> {
        val disputed = shared.filter { it.counting == null }.mapNotNull { entry ->
            val row = entry.now.row ?: entry.before?.row?.takeIf { entry.now.by == By.Them || entry.open } ?: return@mapNotNull null
            lineOf(entry, row.toTransaction(person.id))
        }
        // The other half of a move, with someone whose phone doesn't have it.
        val halves = phone.aside.values.filter { it.personId == person.id }.mapNotNull { half ->
            val by = disputedElsewhere(half.row.moveId, half.turn)?.takeIf { !it.deleted } ?: return@mapNotNull null
            HistoryLine(
                half.row.toTransaction(person.id), counts = false, status = heldBy(by.name), disputed = true,
                actions = if (by.canSettle) listOf(LineAction(Step.Withdraw, by.uid, "Withdraw", about = by.person)) else emptyList()
            )
        }
        return disputed + halves
    }

    // --- Entries both have ---------------------------------------------------------------------

    private fun lineOf(entry: Shared, shown: Transaction): HistoryLine {
        val counts = entry.counting != null
        val ended = side!!.ended
        val twin = twins[entry.uid]
        val status = statusOf(entry) ?: twin?.let { sameAs(entry.now.row!!, it.now.row!!) }
        val actions = when {
            ended && entry.open -> settling(entry)
            !settled -> emptyList()
            twin != null && statusOf(entry) == null -> listOf(LineAction(Step.SameOne, entry.uid, "It's the same one", mine = twin.uid))
            else -> actions(entry, counts)
        }
        return HistoryLine(
            entry = shown, counts = counts, disputed = entry.open, byThem = entry.maker == By.Them, both = !ended,
            status = listOfNotNull(status, if (ended && entry.open) NOT_CONNECTED else null, goes(entry.uid)).joinToString(" ").ifEmpty { null },
            actions = actions, disputes = if (settled && counts) disputes(entry) else emptyList(),
            noteStays = entry.maker == By.Me && entry.kind == Kind.Move && entry.now.words != shown.note,
            toFix = if (actions.any { it.step == Step.Fix }) entry.now.row?.toTransaction(person.id) else null
        )
    }

    private fun statusOf(entry: Shared): String? {
        val now = entry.now.row
        val before = entry.before?.row
        val theirs = entry.now.by == By.Them
        val ended = side!!.ended
        return when (entry.dispute) {
            Dispute.Entry -> when {
                entry.maker == By.Them && entry.fixed && ended -> "$name fixed this, and you hadn't accepted it, so it doesn't count."
                entry.fixed && ended -> "You fixed this, and $name hadn't accepted it, so it doesn't count."
                entry.maker == By.Them && entry.fixed -> "$name has fixed this. Accept it and it counts."
                entry.maker == By.Them -> "You dispute this, so it doesn't count."
                entry.fixed -> "You've fixed this. It counts once $name accepts it."
                else -> "$name disputes this, so it doesn't count."
            }
            Dispute.Change -> {
                val kept = if (now != null && abs(now.amountMinor) != abs(before!!.amountMinor)) "${money(before.amountMinor)} counts" else "it counts as it was"
                when {
                    now == null && theirs -> "$name deleted this. You dispute that, so it still counts."
                    now == null -> "You deleted this. $name disputes that, so it still counts."
                    entry.fixed && theirs && ended -> "$name changed it again, to ${saying(now)}. You hadn't accepted that, so $kept."
                    entry.fixed && ended -> "You changed it again, to ${saying(now)}. $name hadn't accepted that, so $kept."
                    entry.fixed && theirs -> "$name changed it again, to ${saying(now)}. Until you accept that, $kept."
                    entry.fixed -> "You changed it again, to ${saying(now)}. Until $name accepts that, $kept."
                    theirs -> "$name ${change(before!!, now)}. You dispute that, so $kept."
                    else -> "You ${change(before!!, now)}. $name disputes that, so $kept."
                }
            }
            Dispute.None -> when {
                entry.held == false && now != null ->
                    if (entry.hub) disputedElsewhere(moveOf(entry.turn), entry.turn)?.let { heldBy(it.name) } ?: ELSEWHERE else ELSEWHERE
                entry.broughtBack ->
                    if (entry.hub) disputedElsewhere(moveOf(entry.turn), entry.turn)?.let { countsAgain(it.name) }
                    else "$name deleted this move. Someone else in it disputes that, so it still counts."
                now == null -> "$name deleted this."
                theirs && before != null -> "$name ${change(before, now)}."
                else -> null
            }
        }
    }

    private fun actions(entry: Shared, counts: Boolean): List<LineAction> {
        fun action(step: Step, label: String) = LineAction(step, entry.uid, label)
        return when {
            // The same step, but until they have put something right there is nothing of theirs to accept.
            entry.dispute != Dispute.None && entry.fixer == By.Them -> listOf(action(Step.Accept, if (entry.fixed) "Accept" else "Stop disputing"))
            entry.dispute != Dispute.None -> listOfNotNull(if (entry.now.row == null) null else action(Step.Fix, "Fix it"), action(Step.Withdraw, "Withdraw"))
            // A move goes for everyone in it, and it can be withdrawn from any of them.
            entry.hub && (entry.open || entry.broughtBack) -> listOf(action(Step.Withdraw, "Withdraw"))
            !counts && entry.now.row == null && entry.now.by == By.Them -> listOf(action(Step.DisputeChange, "Dispute"))
            // It would count again as soon as whoever disputes it now accepts it.
            !counts && entry.maker == By.Them -> listOf(action(Step.Dispute, "Dispute it too"))
            else -> emptyList()
        }
    }

    private fun disputes(entry: Shared): List<LineAction> {
        if (entry.dispute != Dispute.None) return emptyList()
        if (entry.now.row == null) return if (entry.maker == By.Them) listOf(LineAction(Step.DisputeChange, entry.uid, "Dispute the delete too")) else emptyList()
        val whole = entry.maker == By.Them
        val change = entry.kind != Kind.Move && entry.now.by == By.Them && entry.before != null
        return listOfNotNull(
            if (change) LineAction(Step.DisputeChange, entry.uid, "Dispute the change") else null,
            if (whole) LineAction(Step.Dispute, entry.uid, "Dispute this entry") else null
        )
    }

    /** With the connection gone there is nobody to settle it with. */
    private fun settling(entry: Shared): List<LineAction> {
        fun action(count: Boolean, label: String, goes: Goes? = null) = LineAction(if (count) Step.Count else Step.Drop, entry.uid, label, goes = goes)
        val now = entry.now.row
        val before = entry.before?.row
        return if (entry.dispute == Dispute.Change && now != null && now.amountMinor != before!!.amountMinor)
            listOf(action(true, "Count ${money(now.amountMinor)}"), action(false, "Count ${money(before.amountMinor)}"))
        else if (entry.dispute == Dispute.Change && now != null) listOf(action(true, "Keep the change"), action(false, "Leave it out"))
        // A turn of a move that still stands goes from everyone in the move, as settling it here takes it out.
        else listOf(action(true, "Count it"), action(false, "Delete it", if (entry.hub && entry.turn.isNotEmpty() && now != null) Goes.Everyone else Goes.Here))
    }

    // --- Entries only this phone counts --------------------------------------------------------

    private fun alone(entry: Transaction): HistoryLine {
        fun line(status: String, vararg actions: LineAction) = HistoryLine(entry, status = status, actions = actions.toList())
        return when {
            entry.uid in closings || side!!.isClosed(entry.uid) -> line(ONLY_HERE)
            side.marks[entry.uid] == Mark.CountedThere ->
                line(if (side.rows[entry.uid]?.kind == Kind.Opening) "$ONLY_HERE $name has the entries it stands for." else "$ONLY_HERE $name counts it in an opening balance.")
            else -> line(ONLY_HERE, LineAction(Step.AddForBoth, entry.uid, "Add it for $name too"))
        }
    }

    // --- The same thing, recorded twice --------------------------------------------------------

    /** For each of theirs from the last week, this person's own entry that may well be the same one. */
    private fun twins(): Map<String, Shared> {
        val plain = shared.filter { it.kind == Kind.Plain && it.dispute == Dispute.None && it.counting != null && it.now.row != null }
        val mine = plain.filter { it.maker == By.Me && it.closing == null }.toMutableList()
        return plain.filter { it.maker == By.Them && now - it.now.row!!.timestamp < WEEK_MS }.sortedBy { it.now.row!!.timestamp }.mapNotNull { theirs ->
            val row = theirs.now.row!!
            val twin = mine.filter { it.now.row!!.amountMinor == row.amountMinor && abs(it.now.row.timestamp - row.timestamp) <= DAY_MS }
                .minByOrNull { abs(it.now.row!!.timestamp - row.timestamp) } ?: return@mapNotNull null
            mine -= twin
            theirs.uid to twin
        }.toMap()
    }

    private fun sameAs(theirs: Row, mine: Row): String {
        val apart = mine.timestamp - theirs.timestamp
        val minutes = abs(apart) / 60_000
        val (count, unit) = when {
            minutes < 1 -> 0L to ""
            minutes < 60 -> minutes to "minute"
            minutes < 24 * 60 -> minutes / 60 to "hour"
            else -> 1L to "day"
        }
        val span = if (count == 0L) "at the same time" else "$count $unit${if (count == 1L) "" else "s"} ${if (apart < 0) "earlier" else "later"}"
        return "You recorded ${money(mine.amountMinor)} too, ${if (mine.note.isBlank()) "" else "“${mine.note}”, "}$span."
    }

    // --- Above the history ---------------------------------------------------------------------

    fun notices(): List<HistoryNotice> {
        val side = side ?: return emptyList()
        val nothing = side.undone.mapNotNull { undone -> nothingCame(undone.what, undone.uid)?.let { undone.id to it } }
        return listOfNotNull(
            whyOver(side),
            if (side.leaving) HistoryNotice(listOf(leavingWords(side.shown.entries.values.count { it.open }))) else null,
            if (side.connected && ending == Ending.KeysGone) HistoryNotice(
                listOf("This phone can't read its keys for the connection with $name, so nothing goes out or comes in. Restart the phone, and if that doesn't help, connect again."),
                listOf(NoticeStep.ConnectAgain)
            ) else null,
            if (side.newer) HistoryNotice(listOf("$name has a later version of Mera Paisa, and sent something this one can't read. Update Mera Paisa to see it.")) else null,
            if (side.connected && side.stage != Stage.Active) HistoryNotice(listOf("Your phone and $name's are comparing what they have. Until that's done, only new entries can be recorded.")) else null,
            side.compared?.takeIf { settled }?.let { HistoryNotice(listOf(ConnectWords.compared(name, it)), listOf(NoticeStep.ComparedRead)) },
            if (nothing.isNotEmpty()) HistoryNotice(nothing.map { it.second }, listOf(NoticeStep.GotIt), side.undone.map { it.id }.toSet()) else null
        )
    }

    private fun whyOver(side: Side): HistoryNotice? = when (side.stage) {
        Stage.PeerLeft -> HistoryNotice(listOf("$name removed the connection. Your ledger stays as it is."), listOf(NoticeStep.EndRead))
        Stage.Gone -> HistoryNotice(
            listOf("The connection with $name has ended. Your ledger stays as it is. Connect again to carry on."), listOf(NoticeStep.ConnectAgain, NoticeStep.EndRead)
        )
        Stage.Cut -> HistoryNotice(
            listOf("Your connection with $name stayed on the phone you had before. Your ledger is all here. Connect again to carry on."),
            listOf(NoticeStep.ConnectAgain, NoticeStep.EndRead)
        )
        else -> null
    }

    /** Until the other phone can hear of it, nothing here can be settled by either of them. */
    private fun leavingWords(disputed: Int) = "You've removed the connection, and $name hears of it once you're online." + when (disputed) {
        0 -> ""
        1 -> " After that you can count or delete the disputed entry."
        else -> " After that you can count or delete the disputed entries."
    }

    /** Why something this person did came to nothing. */
    private fun nothingCame(what: What, uid: String): String? {
        // Once the connection is over its entries are only lines of this ledger.
        val row = side!!.shown.entries[uid]?.version?.row ?: side.rows[uid]
        val it = when {
            row == null -> "an entry"
            row.note.isBlank() -> "an entry of ${money(row.amountMinor)}"
            else -> "“${row.note}”"
        }
        val first = it.replaceFirstChar(Char::uppercase)
        return when (what) {
            What.Edit -> "Your change to $it wasn't used, because $name did something to it first."
            What.Delete -> "$first wasn't deleted, because $name did something to it first."
            What.Settle -> "Settle up wasn't used, because $name settled up or undid something first."
            What.Reverse -> "Nothing was reversed, because $name changed some of it first."
            What.Same -> "You said two entries were the same one, but $name had changed theirs by then. Yours is still there."
            What.Dispute -> "Your dispute of $it wasn't used, because $name had changed or deleted it by then."
            What.Accept -> "Your answer about $it wasn't used, because $name had changed it by then. Have another look at it."
            What.Withdraw -> "$first wasn't withdrawn, because $name had accepted it by then."
            What.Add, What.Move, What.TakeBack, What.PutBack -> "Something you recorded wasn't used, because $name did something first. Check the balance."
            // Nobody asked for it.
            What.Count -> null
        }
    }

    // --- Words ---------------------------------------------------------------------------------

    private fun money(amountMinor: Long) = amountString(amountMinor, person.currency, SignStyle.None)

    private fun saying(row: Row) = money(row.amountMinor)

    /** "changed ₹200 to ₹250". */
    private fun change(from: Row, to: Row): String {
        val turned = (from.amountMinor < 0) != (to.amountMinor < 0)
        return when {
            abs(from.amountMinor) != abs(to.amountMinor) -> "changed ${money(from.amountMinor)} to ${money(to.amountMinor)}" + if (turned) ", the other way round" else ""
            turned -> "turned this the other way round"
            from.note != to.note -> if (from.note.isBlank()) "added the note" else "changed the note from “${from.note}”"
            else -> "changed the date"
        }
    }

    private fun heldBy(who: String) = "$who disputes this move, so it doesn't count."

    private fun countsAgain(who: String) = "You deleted this move. $who disputes that, so it still counts."

    /** Someone who disputes a move of this phone's, or that it was [deleted]. */
    private class Disputer(val name: String, val person: Long, val uid: String, val deleted: Boolean, val canSettle: Boolean)

    private fun disputedElsewhere(moveId: String, turn: String): Disputer? {
        if (moveId.isEmpty()) return null
        for (side in phone.sides.values) for (entry in side.shown.entries.values) {
            if (!entry.hub || entry.dispute == Dispute.None || moveOf(entry.turn) != moveId) continue
            if (entry.now.row == null && entry.turn != turn) continue
            return Disputer(people[side.personId] ?: "Someone in it", side.personId, entry.uid, entry.now.row == null, side.connected && side.stage == Stage.Active)
        }
        return null
    }

    /** It is recorded here, and the last try at reaching the relay didn't work. */
    private fun goes(uid: String): String? {
        if (side == null || !side.connected || side.outbox.none { !it.taken && it.mentions(uid) }) return null
        return when (ending) {
            Ending.Offline -> "Goes to $name once you're online."
            Ending.Busy -> "Goes to $name in a little while."
            Ending.FullToday -> "Goes to $name after ${ConnectWords.time(nextDay(now), now)}. Mera Paisa has passed on all it can for today."
            else -> null
        }
    }

    private companion object {
        const val DAY_MS = 24 * 60 * 60_000L
        const val WEEK_MS = 7 * DAY_MS
        const val ONLY_HERE = "Only on your phone."
        const val NOT_CONNECTED = "You're no longer connected, so this is yours to settle."
        const val ELSEWHERE = "Someone else in this move disputes it, so it doesn't count."
    }
}

/** What the relay is allowed in a day starts again at midnight in UTC. */
internal fun nextDay(now: Long): Long = (now / DAY_MS + 1) * DAY_MS

private const val DAY_MS = 24 * 60 * 60_000L
