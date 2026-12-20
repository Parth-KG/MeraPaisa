package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.Line
import com.kg.merapaisa.sync.wire.Op
import com.kg.merapaisa.sync.wire.What

/*
 * What two phones share, and what each message does to it.
 *
 * Both phones apply the same messages in the order the relay gave them, and come to the same thing with
 * the amounts turned round. So whatever is decided here is decided from the messages alone. Nothing that
 * only one of the two phones knows may make a difference to whether something counts.
 */

/** Who did something. */
enum class By {
    Me, Them,

    /** Nobody in particular: both had it before they connected. */
    Nobody;

    val other: By get() = when (this) { Me -> Them; Them -> Me; Nobody -> Nobody }
}

/** The place of something the relay hasn't put in order yet. It comes after everything that has one. */
const val UNNUMBERED = Long.MAX_VALUE

/** An entry as somebody left it. */
data class Version(
    val by: By,
    /** The message that did it. */
    val seq: Long,
    /** This phone's own row for it, or null when it was deleted. */
    val row: Row?,
    /** The words the other phone has for it. Half of a move can say more here than it was told there. */
    val words: String = row?.note.orEmpty()
)

/** How much of an entry is disputed. */
enum class Dispute {
    None,

    /** What was last done to it. What was there before counts meanwhile. */
    Change,

    /** All of it, so nothing counts. */
    Entry
}

/** An entry both phones have, whether or not it counts. */
data class Shared(
    /** What both phones call it. */
    val uid: String,
    /** This phone's own row for it. Two people who had typed the same debt each keep their own. */
    val localUid: String,
    val kind: Kind,
    /** Who recorded it. Half of a move belongs to whoever made the move. */
    val maker: By,
    val now: Version,
    /** What it was before that, which a dispute of the last change goes back to. */
    val before: Version? = null,
    val dispute: Dispute = Dispute.None,
    /** It was changed by its maker since it was disputed, and waits to be accepted. */
    val fixed: Boolean = false,
    /** For half of a move: whether it counts, from the phone that knows who else is in it. Null until it says. */
    val held: Boolean? = null,
    /** The last message in which each person did anything to it. */
    val touchedByMe: Long = 0,
    val touchedByThem: Long = 0,

    // What only this phone knows of it.

    /** For half of a move this phone made: which of its turns this is. The other half has the same. */
    val turn: String = "",
    /**
     * What a Settle up or a Reverse closed on this phone alone, with what each came to then, and the row that
     * did. They count together. Where it all comes to nothing the row is for nothing, and isn't in the ledger.
     */
    val closing: Row? = null,
    val closes: Map<String, Long> = emptyMap(),
    /** The payment in a group that was written with it. */
    val payment: String = ""
) {
    /** This phone made the move that this is half of. */
    val hub: Boolean get() = kind == Kind.Move && maker == By.Me

    /** The row that counts, or null while none does. */
    val counting: Row? get() = when {
        held == false || dispute == Dispute.Entry -> null
        dispute == Dispute.Change || (held == true && now.row == null) -> before?.row
        else -> now.row
    }

    /** Whoever made what is disputed, and can withdraw it or put it right. */
    val fixer: By get() = if (kind != Kind.Move && dispute == Dispute.Change) now.by else maker

    /** It is gone, and nobody can bring it back. */
    val final: Boolean get() = now.row == null && before == null

    /** Somebody has still to settle whether it counts. */
    val open: Boolean get() = dispute != Dispute.None || (held == false && now.row != null)

    /** Its row is out of the ledger for as long as that takes. */
    val isOutside: Boolean get() = dispute == Dispute.Entry || (held == false && now.row != null)

    /** It was deleted, and counts all the same, because the delete of a move that it went with is disputed. */
    val broughtBack: Boolean get() = held == true && now.row == null

    /** The version that counts, or would if nobody objected. */
    val version: Version get() = if (dispute == Dispute.Change || now.row == null) before ?: now else now

    fun touched(by: By): Long = if (by == By.Me) touchedByMe else touchedByThem

    /** Somebody else has changed it since [by] last looked. */
    internal fun changedSince(seen: Long, by: By): Boolean = now.by == by.other && now.seq > seen
}

/** An entry that only one of the two phones counts, offered to the other person when the histories were compared. */
data class Offer(
    val id: String,
    val mine: Boolean,
    /** What both phones call it. */
    val uid: String,
    /** This phone's row for it: the one it has, or would get. */
    val row: Row,
    val words: String = row.note,
    val state: OfferState = OfferState.Waiting,
    val seq: Long = 0
) {
    val open: Boolean get() = state == OfferState.Waiting
}

enum class OfferState { Waiting, Approved, Declined, TakenBack,

    /** The same entry was offered from both sides, and the other one was approved. */
    Void
}

/** What only this phone knows about a change: its own rows for the new entries, and what goes with them. */
data class Own(
    /** By what both phones call each entry. */
    val rows: Map<String, Row> = emptyMap(),
    val closing: Row? = null,
    val closes: Map<String, Long> = emptyMap(),
    val payment: String = ""
)

/** All that two phones share, at one moment. */
data class Agreed(
    val entries: Map<String, Shared> = emptyMap(),
    val offers: Map<String, Offer> = emptyMap(),
    /** The last message in which each person undid or settled a stretch of the history. */
    val squaredByMe: Long = 0,
    val squaredByThem: Long = 0
) {
    /** This phone's rows that are in the ledger because of this. */
    val rows: Map<String, Row> by lazy {
        val rows = LinkedHashMap<String, Row>()
        for (entry in entries.values) {
            val row = entry.counting ?: continue
            rows[entry.localUid] = row
            entry.closing?.takeIf { it.amountMinor != 0L }?.let { rows[it.uid] = it }
        }
        rows
    }

    /** Rows of this phone alone that a Settle up or a Reverse has closed, for as long as that counts. */
    val closed: Set<String> by lazy { entries.values.filter { it.counting != null }.flatMap { it.closes.keys }.toSet() }

    val sumMinor: Long get() = entries.values.sumOf { it.counting?.amountMinor ?: 0 }

    fun byRow(localUid: String): Shared? = entries.values.firstOrNull { it.localUid == localUid && it.counting != null }
}

// ---------------------------------------------------------------------------------------------
// Changes
// ---------------------------------------------------------------------------------------------

/**
 * Applies what [by] did, or gives null when it does nothing, because something else came first.
 *
 * When two people do something to one entry at once, the first in the relay's order counts. "At once" is
 * when the second hadn't seen the first, which [Op.Change.seen] says.
 */
internal fun Agreed.apply(op: Op.Change, by: By, seq: Long, own: Own): Agreed? {
    if (op.what == What.Offer) return offer(op, by, seq, own)
    if (op.covers.any { uid -> entries[uid].let { it?.counting == null || it.touched(by.other) > op.seen } }) return null
    // Both would be for the same balance, and together they would push it past zero.
    if (op.what.goesByTheBalance && squared(by.other) > op.seen) return null
    var changed = entries
    for (line in op.lines) {
        val entry = changed[line.uid]
        val next = if (line is Line.Put) { if (entry == null) line.written(op, by, seq, own) else null } else entry?.apply(line, by, seq, op.seen)
        if (next != null) changed = changed + (line.uid to next.touchedAt(by, seq))
    }
    if (changed === entries) return null
    val next = copy(entries = changed.filterValues { !it.final })
    return if (!op.what.squares) next else if (by == By.Me) next.copy(squaredByMe = seq) else next.copy(squaredByThem = seq)
}

private val What.goesByTheBalance get() = this == What.Settle || this == What.Reverse
private val What.squares get() = goesByTheBalance || this == What.TakeBack || this == What.PutBack

private fun Agreed.squared(by: By) = if (by == By.Me) squaredByMe else squaredByThem

private fun Shared.touchedAt(by: By, seq: Long) = if (by == By.Me) copy(touchedByMe = seq) else copy(touchedByThem = seq)

private fun Line.Put.written(op: Op.Change, by: By, seq: Long, own: Own): Shared {
    val row = own.rows[uid] ?: Row(uid, amountMinor, timestamp, note, kind, fromPeer = by != By.Me)
    val alone = op.lines.firstOrNull { it is Line.Put } === this
    return Shared(
        uid = uid, localUid = row.uid, kind = kind, maker = by, now = Version(by, seq, row, note), turn = row.turn(),
        closing = own.closing.takeIf { alone }, closes = if (alone) own.closes else emptyMap(), payment = if (alone) own.payment else ""
    )
}

/** Names one turn of a move: the move itself, taking it back, or putting it back. */
internal fun Row.turn(): String = if (moveId.isEmpty()) "" else "$moveId@$timestamp"

internal fun moveOf(turn: String): String = turn.substringBeforeLast('@')

/** The turns of one move follow each other, and each undoes the one before. */
internal fun timeOf(turn: String): Long = turn.substringAfterLast('@').toLong()

private fun Shared.apply(line: Line, by: By, seq: Long, seen: Long): Shared? = when (line) {
    is Line.Put -> null
    is Line.Edit -> if (changedSince(seen, by)) null else edit(line, by, seq)
    is Line.Remove -> if (changedSince(seen, by)) null else remove(by, seq)
    is Line.Dispute -> dispute(line.whole, by, seen)
    is Line.Accept -> if (dispute == Dispute.None || by != fixer.other || changedSince(seen, by)) null else copy(dispute = Dispute.None, fixed = false)
    is Line.Withdraw -> withdraw(by, seq)
    is Line.Count -> if (kind != Kind.Move || by != maker || final) null else copy(held = line.counts)
}

private fun Shared.edit(line: Line.Edit, by: By, seq: Long): Shared? {
    val row = now.row ?: return null
    val next = Version(
        by, seq,
        row.copy(amountMinor = line.amountMinor, timestamp = line.timestamp ?: row.timestamp, note = line.note ?: row.note),
        line.note ?: now.words
    )
    return when {
        // Half of a move is for the phone that made it to change. With the same amount it is the same move.
        kind == Kind.Move && by != maker -> null
        kind == Kind.Move && line.amountMinor == row.amountMinor ->
            copy(now = now.copy(row = next.row!!.copy(timestamp = row.timestamp), words = next.words), fixed = dispute != Dispute.None)
        dispute == Dispute.None -> copy(now = next, before = now)
        by == fixer -> copy(now = next, fixed = true)
        else -> null
    }
}

private fun Shared.remove(by: By, seq: Long): Shared? {
    if (kind == Kind.Move && by != maker) return null
    // Something came after it in that move, so it can't be brought back any more.
    if (now.row == null) return if (kind == Kind.Move) gone(by, seq) else null
    val gone = Version(by, seq, null, now.words)
    return when {
        // Someone else in the move can still say that it should count, and then it does for everyone.
        dispute == Dispute.None || (kind == Kind.Move && dispute == Dispute.Entry) ->
            copy(now = gone, before = now, dispute = Dispute.None, fixed = false, held = null)
        // They disputed it a moment before it was deleted, so that is what both want.
        dispute == Dispute.Entry -> if (by == maker) gone(by, seq) else null
        else -> if (by == fixer) copy(now = gone, fixed = true) else null
    }
}

private fun Shared.gone(by: By, seq: Long) =
    copy(now = Version(by, seq, null, now.words), before = null, dispute = Dispute.None, fixed = false, held = null)

private fun Shared.dispute(whole: Boolean, by: By, seen: Long): Shared? = when {
    dispute != Dispute.None || final -> null
    // Where the move was deleted before they disputed it, and they hadn't seen that, both want it gone.
    kind == Kind.Move -> if (by != maker.other || (now.row == null && changedSince(seen, by))) null
    else copy(dispute = if (now.row != null) Dispute.Entry else Dispute.Change, fixed = false)
    whole -> if (by != maker.other || now.row == null) null else copy(dispute = Dispute.Entry, fixed = false)
    // The change they mean has to be the one that is there.
    else -> if (by != now.by.other || before == null || changedSince(seen, by)) null else copy(dispute = Dispute.Change, fixed = false)
}

private fun Shared.withdraw(by: By, seq: Long): Shared? = when {
    by != fixer || final -> null
    // A move goes for everyone in it, whoever of them disputed it.
    kind == Kind.Move -> if (now.row != null) gone(by, seq) else copy(now = before!!, before = null, dispute = Dispute.None, fixed = false, held = null)
    dispute == Dispute.Entry -> gone(by, seq)
    dispute == Dispute.Change -> copy(now = before!!, before = null, dispute = Dispute.None, fixed = false)
    else -> null
}

// ---------------------------------------------------------------------------------------------
// Offers, which are the one thing that waits for an answer
// ---------------------------------------------------------------------------------------------

private fun Agreed.offer(op: Op.Change, by: By, seq: Long, own: Own): Agreed? {
    val put = op.lines.singleOrNull() as? Line.Put ?: return null
    val mine = by == By.Me
    // The same entry, with two amounts, may be offered from both sides at once. The first yes decides.
    if (put.uid in entries || op.id in offers || offers.values.any { it.open && it.uid == put.uid && it.mine == mine }) return null
    val row = own.rows[put.uid] ?: Row(put.uid, put.amountMinor, put.timestamp, put.note, put.kind, fromPeer = !mine)
    return copy(offers = offers + (op.id to Offer(op.id, mine, put.uid, row, put.note, seq = seq)))
}

/** Only the first answer counts, and only the other person can approve. */
internal fun Agreed.answer(op: Op.Answer, by: By, seq: Long): Agreed {
    val approved = op.yes.fold(this) { agreed, id ->
        val offer = agreed.offers[id]?.takeIf { it.open && it.mine != (by == By.Me) && it.uid !in agreed.entries } ?: return@fold agreed
        val kind = offer.row.kind
        val entry = Shared(
            uid = offer.uid, localUid = offer.row.uid, kind = kind, maker = by.other,
            // It has been there since it was offered, so whoever approves it has seen it and can go on to change it.
            now = Version(by.other, offer.seq, offer.row, offer.words), turn = if (offer.mine) offer.row.turn() else ""
        )
        agreed.copy(
            entries = agreed.entries + (offer.uid to entry.touchedAt(by, seq)),
            offers = agreed.offers.mapValues { (_, other) ->
                if (other.id == id) other.copy(state = OfferState.Approved)
                else if (other.open && other.uid == offer.uid) other.copy(state = OfferState.Void) else other
            }
        )
    }
    return op.no.fold(approved) { agreed, id ->
        val offer = agreed.offers[id]?.takeIf { it.open } ?: return@fold agreed
        val state = if (offer.mine == (by == By.Me)) OfferState.TakenBack else OfferState.Declined
        agreed.copy(offers = agreed.offers + (id to offer.copy(state = state)))
    }
}
