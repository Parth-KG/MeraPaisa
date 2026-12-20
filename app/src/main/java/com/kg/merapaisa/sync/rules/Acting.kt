package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.Line
import com.kg.merapaisa.sync.wire.MAX_IDS
import com.kg.merapaisa.sync.wire.Op
import com.kg.merapaisa.sync.wire.What

/*
 * What a phone does by itself or at a tap, for one connection. Whatever it does counts here at once and
 * waits in the outbox, until the relay has given it its place among what the other phone does.
 */

/** Why something can't be done right now. Each is a sentence on the screen. */
enum class Refusal {
    /** The two phones are still comparing what they have, so only new entries can be recorded. */
    Comparing,

    /** The other person has been asked to add this entry, and hasn't answered. */
    EntryWaits,

    /** Entries from the first connection aren't answered yet, and approving one later would undo this. */
    OffersWait,

    /** It is disputed. Whoever made it can fix it or take it back. */
    Disputed,

    /** Half of a move. Only whoever made the move can change or delete it, and not its amount. */
    HalfOfMove,

    /** More than a message can carry. */
    TooLong,

    /** There is nothing to do it to any more. */
    Nothing,

    /** It would rewrite this phone's side alone, so the connection has to go first. */
    NotWhileConnected
}

/** Does [step] to what both phones share, and brings the ledger up to it. What only this phone counts stays. */
internal fun Side.changing(step: Side.() -> Side): Side {
    val here = alone
    val next = step().opened()
    val both = next.shown.rows
    // What is for both of them to say now isn't only here any more.
    return next.copy(rows = here + both, marks = next.marks.without(both.keys), names = next.names.without(both.keys))
}

/**
 * What a Settle up had closed here alone, and both phones have after all, isn't closed by it any more. It was
 * disputed in between, and opened again what it had closed.
 */
internal fun Side.opened(): Side {
    if (agreed.entries.values.all { it.closes.isEmpty() } && outbox.all { it.own.closes.isEmpty() }) return this
    val both = shown.entries.values.map { it.localUid }.toSet()
    fun Map<String, Long>.open() = filterKeys { it in both }
    fun Row?.without(open: Map<String, Long>) = this?.copy(amountMinor = amountMinor + open.values.sum())
    if (agreed.entries.values.all { it.closes.open().isEmpty() } && outbox.all { it.own.closes.open().isEmpty() }) return this
    return copy(
        agreed = agreed.copy(entries = agreed.entries.mapValues { (_, entry) ->
            entry.closes.open().let { if (it.isEmpty()) entry else entry.copy(closing = entry.closing.without(it), closes = entry.closes - it.keys) }
        }),
        outbox = outbox.map { out ->
            out.own.closes.open().let { if (it.isEmpty()) out else out.copy(own = out.own.copy(closing = out.own.closing.without(it), closes = out.own.closes - it.keys)) }
        }
    )
}

private fun <T> Map<String, T>.without(uids: Set<String>): Map<String, T> = if (keys.none { it in uids }) this else this - uids

internal fun Side.send(op: Op, around: Surroundings, urgent: Boolean = false, own: Own = Own()): Side =
    copy(outbox = outbox + Outgoing(around.newId(), op, own, urgent = urgent))

/** Something this person did, or that follows from what they did. Without a connection it is done here alone. */
internal fun Side.act(
    what: What,
    lines: List<Line>,
    around: Surroundings,
    own: Own = Own(),
    covers: List<String> = emptyList()
): Side {
    val op = Op.Change(around.newId(), what, cursor, lines, covers)
    if (connected) return closing(own).changing { send(op, around, urgent = true, own = own) }
    return cut(around).changing { copy(agreed = agreed.apply(op, By.Me, UNNUMBERED, own) ?: agreed) }
}

/** Rows from a backup aren't marked yet, and they are this phone's own again if what closes them is deleted. */
internal fun Side.closing(own: Own): Side =
    if (own.closes.keys.all { it in marks }) this else copy(marks = own.closes.keys.associateWith { Mark.Kept } + marks)

/**
 * Takes everything this phone has done into what is agreed, for when its order among the other phone's
 * changes no longer matters. Nothing in the ledger changes by it.
 */
internal fun Side.cut(around: Surroundings): Side = pending.fold(this) { side, out ->
    when (val op = out.op) {
        is Op.Change -> when (val next = side.agreed.apply(op, By.Me, UNNUMBERED, out.own)) {
            null -> side.tell(op, around)
            else -> side.copy(agreed = next, fresh = side.fresh + side.unheard(op).filter { next.entries[it] != side.agreed.entries[it] })
        }
        is Op.Answer -> {
            val next = side.agreed.answer(op, By.Me, UNNUMBERED)
            // A yes to something they had taken back by then came to nothing, and says nothing of that entry.
            side.copy(agreed = next, fresh = side.fresh + (next.entries.keys - side.agreed.entries.keys)).marking(side.agreed)
        }
        else -> side
    }
}.let { side -> side.copy(outbox = side.outbox.map { if (it.aboutEntries) it.copy(taken = true) else it }) }

/**
 * Of what [op] changed, the entries whose place in the history the other phone can't know by itself. That a
 * move doesn't count shows there. That a deleted part of one counts again, which nobody there has said, doesn't.
 */
private fun Side.unheard(op: Op.Change): List<String> = when (op.what) {
    What.Offer -> emptyList()
    What.Count -> op.lines.filter { it is Line.Count && it.counts && agreed.entries[it.uid]?.now?.row == null }.map { it.uid }
    else -> op.lines.map { it.uid }
}

/** Something this person did came to nothing. What the app does by itself isn't worth a word. */
internal fun Side.tell(op: Op.Change, around: Surroundings): Side =
    if (op.what == What.Count) this else tell(op.id, op.what, op.lines.first().uid, around)

internal fun Side.tell(id: String, what: What, uid: String, around: Surroundings): Side =
    copy(undone = undone.filter { it.id != id } + Undone(id, what, uid, around.now))

/** The person has read it. */
fun Side.heardOf(ids: Set<String>): Side = copy(undone = undone.filter { it.id !in ids })

/** An entry that was offered and didn't come to count stays this phone's own, and isn't offered by itself again. */
internal fun Side.marking(before: Agreed): Side {
    val ended = agreed.offers.values.filter { offer ->
        offer.mine && !offer.open && offer.state != OfferState.Approved && before.offers[offer.id]?.open != false
    }
    if (ended.isEmpty()) return this
    // Where both had it with two amounts and theirs was approved, the row is the shared entry's now.
    val shared = shown.entries.values.map { it.localUid }.toSet()
    return copy(marks = marks + ended.map { it.row.uid }.filter { it in rows && it !in marks && it !in shared }.associateWith { Mark.Kept })
}

// ---------------------------------------------------------------------------------------------
// What hasn't gone yet
// ---------------------------------------------------------------------------------------------

internal fun Outgoing.mentions(uid: String): Boolean = (op as? Op.Change)?.let { c -> uid in c.covers || c.lines.any { it.uid == uid } } == true

/** The message that says [uid] is new, as long as it is still here and nothing else is about that entry. */
internal fun Side.unsent(uid: String): Outgoing? =
    outbox.filter { it.mentions(uid) }.singleOrNull()
        ?.takeIf { it.number == 0L && !it.taken && (it.op as Op.Change).let { op -> op.what != What.Offer && op.lines.singleOrNull().let { line -> line is Line.Put && line.uid == uid } } }

internal fun Side.without(out: Outgoing): Side = changing { copy(outbox = outbox - out) }

/** Takes back the last thing said about [uid], when it was a [what] and hasn't gone. Null when it has. */
private fun Side.unsaid(uid: String, what: What): Side? {
    val last = outbox.lastOrNull { it.mentions(uid) } ?: return null
    return if (last.number == 0L && !last.taken && (last.op as Op.Change).what == what) without(last) else null
}

// ---------------------------------------------------------------------------------------------
// Rows that only this phone knows something about
// ---------------------------------------------------------------------------------------------

/** Changes this phone's own row for something both have, without a word to the other one. */
internal fun Side.changeHere(uid: String, change: (Row) -> Row): Side = changing {
    copy(
        agreed = agreed.entries[uid]?.let { entry ->
            val now = entry.now.copy(row = entry.now.row?.let(change))
            val before = entry.before?.let { it.copy(row = it.row?.let(change)) }
            agreed.copy(entries = agreed.entries + (uid to entry.copy(
                now = now, before = before,
                // A half whose other half is gone stands for itself from here on, also where the delete of it is being taken back.
                turn = if ((now.row ?: before?.row)?.moveId?.isEmpty() == true) "" else entry.turn
            )))
            // Approved here a moment ago, and the relay hasn't numbered that.
        } ?: agreed.copy(offers = agreed.offers.mapValues { (_, offer) -> if (offer.uid == uid && !offer.mine) offer.copy(row = change(offer.row)) else offer }),
        outbox = outbox.map { out -> out.own.rows[uid]?.let { out.copy(own = out.own.copy(rows = out.own.rows + (uid to change(it)))) } ?: out }
    )
}

/** Writes a row that nobody else has to hear of, or takes it out. */
internal fun Side.writeHere(uid: String, row: Row?, around: Surroundings): Side {
    if (uid !in shown.rows) return copy(
        rows = if (row == null) rows - uid else rows + (uid to row),
        agreed = if (row == null || uid !in offered) agreed
        else agreed.copy(offers = agreed.offers.mapValues { (_, offer) -> if (offer.mine && offer.row.uid == uid) offer.copy(row = row) else offer }),
        marks = if (row == null) marks - uid else marks,
        names = if (row == null) names - uid else names
    )
    // The line that closed what only this phone counted. It goes with a Settle up, and it can be changed here.
    if (shown.entries.values.any { it.closing?.uid == uid }) return changing {
        copy(
            agreed = agreed.copy(entries = agreed.entries.mapValues { (_, entry) -> if (entry.closing?.uid == uid) entry.copy(closing = row) else entry }),
            outbox = outbox.map { if (it.own.closing?.uid == uid) it.copy(own = it.own.copy(closing = row)) else it }
        )
    }
    // The connection is being removed or gone, so this phone's ledger is nobody else's.
    val here = cut(around)
    val apart = here.copy(agreed = here.agreed.copy(entries = here.agreed.entries.filterValues { it.localUid != uid }))
    return apart.copy(rows = if (row == null) apart.rows - uid else apart.rows + (uid to row))
}

/**
 * What a Settle up closes on this phone alone, so that it really does end at zero here too: everything
 * that isn't shared, or waiting to be. An earlier closing counts again in it, because what it closed may
 * have been changed or deleted since.
 */
internal fun Side.closingAll(from: Agreed, like: Row, around: Surroundings): Own {
    val offered = offered
    val rest = alone.values.filter { it.uid !in offered }
    val sum = rest.sumOf { it.amountMinor } + from.entries.values.sumOf { entry -> if (entry.counting == null) 0 else entry.closing?.amountMinor ?: 0 }
    val closes = rest.filter { marks[it.uid] != Mark.Closed && it.uid !in from.closed }.associate { it.uid to it.amountMinor }
    return Own(
        closing = if (sum == 0L && closes.isEmpty()) null else like.copy(uid = around.newUid(), amountMinor = -sum, kind = Kind.Plain),
        closes = closes
    )
}

/** Closes rows that only this phone counts, with one opposite line of its own where there is something to oppose. */
internal fun Side.closeHere(these: Collection<String>, closing: Row?): Side {
    val closed = copy(marks = marks + these.associateWith { Mark.Closed })
    if (closing == null || closing.amountMinor == 0L) return closed
    return closed.copy(rows = closed.rows + (closing.uid to closing), marks = closed.marks + (closing.uid to Mark.Closed))
}

// ---------------------------------------------------------------------------------------------
// Entries that a comparing left over
// ---------------------------------------------------------------------------------------------

/** What the other person is waiting for an answer to. */
fun Side.toAnswer(): List<Offer> = shown.offers.values.filter { it.open && !it.mine }

/** Approve and Decline. A no to this phone's own takes the offer back. */
internal fun Side.answer(yes: Set<String>, no: Set<String>, around: Surroundings): Side {
    val open = shown.offers.filterValues { it.open }
    val (approved, declined) = open.values.filter { !it.mine && it.id in yes }.map { it.id } to open.keys.filter { it in no && it !in yes }
    // Never sent, so nobody has to hear that it isn't offered after all.
    val quiet = outbox.filter { out -> out.number == 0L && !out.taken && (out.op as? Op.Change)?.let { it.what == What.Offer && it.id in declined } == true }
    var side = quiet.fold(this) { s, out -> s.without(out).copy(marks = s.marks + listOf(out.own.rows.values.single().uid).filter { it in s.rows }.associateWith { Mark.Kept }) }
    side = side.makingRoom(approved, around)
    approved.chunked(MAX_IDS).forEach { ids ->
        // Where both had the entry with two amounts, theirs takes the place of this phone's row.
        val replaced = ids.mapNotNull { id -> side.rows[side.agreed.offers[id]?.row?.uid]?.let { id to it } }.toMap()
        side = side.changing { send(Op.Answer(yes = ids), around, urgent = true, own = Own(rows = replaced)) }
    }
    (declined - quiet.map { (it.op as Op.Change).id }.toSet()).chunked(MAX_IDS).forEach { ids ->
        side = side.changing { send(Op.Answer(no = ids), around, urgent = true) }
    }
    return side
}

/**
 * The name an offered entry would get here can stand for something else by now: another entry both have,
 * or part of what a Settle up closed, which comes to zero only as it is.
 */
private fun Side.makingRoom(ids: List<String>, around: Surroundings): Side {
    val taken = ids.mapNotNull { agreed.offers[it] }.filter { (_, _, _, row) ->
        if (row.uid in rows) row.uid in shown.rows || isClosed(row.uid) else row.uid in everClosed
    }
    if (taken.isEmpty()) return this
    return copy(agreed = agreed.copy(offers = agreed.offers + taken.map { it.id to it.copy(row = it.row.copy(uid = around.newUid())) }))
}

// ---------------------------------------------------------------------------------------------
// Disputes
// ---------------------------------------------------------------------------------------------

/** Accepts what this person disputed, or takes the dispute back before anyone has heard of it. */
internal fun Side.accept(entry: Shared, around: Surroundings): Side =
    unsaid(entry.uid, What.Dispute) ?: act(What.Accept, listOf(Line.Accept(entry.uid)), around)

// ---------------------------------------------------------------------------------------------
// Comparing, and sending
// ---------------------------------------------------------------------------------------------

/** The relay no longer has something this phone never got. [from] is the last number that is gone. */
internal fun Side.missed(from: Long, around: Surroundings): Side {
    val here = copy(cursor = maxOf(cursor, from))
    if (ended) return here
    // What was sent may have been among them, and the other phone may count it. Sent again it would be
    // taken for a repeat there and not here, so this phone starts afresh with the comparing.
    val cut = here.cut(around)
    return cut.copy(heard = UNKNOWN, outbox = cut.outbox.filter { it.number == 0L || it.op is Op.Leave }).lose(around)
}

/** A backup replaced this person's ledger. What had been done here and not sent went with the old one. */
fun Side.replaced(rows: Map<String, Row>, cleared: Set<String>, around: Surroundings): Side {
    val known = marks.filterKeys { it in rows }
    val named = names.filterKeys { it in rows }
    if (ended || stage == Stage.Pairing) {
        val left = agreed.copy(entries = agreed.entries.filterValues { it.localUid !in rows })
        return copy(rows = rows + left.rows, cleared = cleared, marks = known, names = named, agreed = left)
    }
    // A disputed entry stays disputed, whatever the backup says of it.
    val out = shown.entries.values.filter { it.isOutside }
    val ledger = rows - out.flatMap { listOfNotNull(it.localUid, it.closing?.uid) }.toSet()
    val entries = out + shown.entries.values.filter { it.counting != null && it.localUid in ledger }.map { entry ->
        entry.copy(
            now = entry.version.copy(row = ledger.getValue(entry.localUid).copy(kind = entry.kind)), before = null, dispute = Dispute.None, fixed = false,
            closing = entry.closing?.let { if (it.amountMinor == 0L) it else ledger[it.uid] }, closes = entry.closes.filterKeys { it in ledger }
        )
    }
    val restored = copy(
        agreed = Agreed(entries.associateBy { it.uid }),
        cleared = cleared, marks = known, names = named, fresh = emptySet(),
        outbox = outbox.filter { !it.aboutEntries || it.number > 0 }.map { if (it.aboutEntries) it.copy(taken = true) else it }
    )
    return restored.copy(rows = ledger + restored.shown.rows).lose(around, again = true)
}

/**
 * A file brought [new] entries. What was deleted comes back as an entry of its own, and what is disputed doesn't
 * come back by it. The other phone is asked about them in a comparing.
 */
internal fun Side.added(new: Collection<Row>, around: Surroundings): Side {
    val known = (agreed.entries.values + shown.entries.values).flatMap { listOfNotNull(it.uid, it.localUid, it.closing?.uid) }.toSet() +
        agreed.offers.values.map { it.row.uid } + names.keys + names.values + marks.keys + everClosed
    val added = new.filter { it.uid !in outside }.map { if (it.uid in known) it.copy(uid = around.newUid()) else it }
    return if (added.isEmpty()) this else copy(rows = rows + added.associateBy { it.uid }).askToCompare(around)
}

internal fun Side.lose(around: Surroundings, again: Boolean = false): Side =
    copy(stage = Stage.Lost, tallies = emptyList()).askToCompare(around, again)

/** "Compare again", and what a Merge or a CSV ends with. Until the relay numbers it, all goes on as it was. */
fun Side.askToCompare(around: Surroundings, again: Boolean = false): Side {
    if (ended || leaving || stage == Stage.Pairing) return this
    // One on its way will do, unless the ledger has been replaced since it was sent.
    if (outbox.any { it.op is Op.Compare && (it.number == 0L || !again) }) return this
    return send(Op.Compare, around)
}

/** Compares by itself when the two phones have turned out to disagree, but not over and over. */
fun Side.compareIfNeeded(around: Surroundings): Side =
    if (!wantsCompare || stage == Stage.Pairing || stage == Stage.Lost) this
    else if (around.now - comparedAt < COMPARE_EVERY_MS) this
    else askToCompare(around)

/**
 * Gives every message its number, in order, right before it is sent for the first time. What was recorded
 * while the histories are being compared waits without one, and goes out right after.
 */
fun Side.stamped(): Side {
    if (outbox.none { it.number == 0L && canGo(it) }) return this
    var number = sent
    // Someone who was deleted has nothing left here to count, and after a Leave nobody asks.
    val tally = if (stage == Stage.Active && !leaving) tallyAt(cursor) else null
    val numbered = outbox.map { if (it.number == 0L && canGo(it)) it.copy(number = ++number, tally = tally) else it }
    return copy(outbox = numbered, sent = number)
}

private fun Side.canGo(out: Outgoing): Boolean = stage == Stage.Active || !out.aboutEntries

/** What has its number, and so is on its way to the relay. Something that waited for one can be older than what didn't. */
val Side.toSend: List<Outgoing> get() = outbox.filter { it.number > 0 }.sortedBy { it.number }

val Side.hasToSend: Boolean get() = outbox.any { it.number > 0 || canGo(it) }

/**
 * Connecting again with someone: what was still disputed when the [last] connection ended is disputed in this
 * one, once the two phones have compared. The rest is in the ledger, and is compared as it is.
 */
fun Side.following(last: Side): Side =
    copy(agreed = Agreed(last.agreed.entries), marks = last.marks, names = last.names, undone = last.undone)

/** They have read that it ended. */
fun Side.endRead(): Side = if (endUnread) copy(stage = Stage.Left) else this

/** The phone holds the key and the other one is let in: the first message on a connection. */
fun Side.greet(name: String, currency: String, around: Surroundings): Side = send(Op.Hello(name, currency), around)
