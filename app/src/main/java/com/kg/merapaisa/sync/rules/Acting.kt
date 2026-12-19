package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.sync.wire.Cover
import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.MAX_COVERS
import com.kg.merapaisa.sync.wire.MAX_IDS
import com.kg.merapaisa.sync.wire.MAX_LINES
import com.kg.merapaisa.sync.wire.Op
import com.kg.merapaisa.sync.wire.What
import com.kg.merapaisa.sync.wire.isSendable

/** Why something can't be proposed right now. Each is a sentence on the screen. */
enum class Refusal {
    /** The two phones are still comparing what they have, so only new entries can be recorded. */
    Comparing,

    /** Something else about the same entry is waiting for an answer. */
    EntryWaits,
    SettleUpWaits,

    /** Entries from the first connection aren't answered yet, and approving one later would undo this. */
    OffersWait,

    /** More than a message can carry. */
    TooLong,

    /** There is nothing for the other person to approve. */
    Nothing,

    /** It would rewrite this phone's side alone, so the connection has to go first. */
    NotWhileConnected
}

/** One connected person's part of a change. In a Reverse, the other half of a move is taken back. */
data class Part(
    val channelId: String,
    val what: What,
    val lines: List<ChangeLine>,
    val covers: List<Cover> = emptyList(),
    val closing: ChangeLine? = null
)

/** What happened to something proposed: the phone with it, or why not. */
sealed interface Proposed {
    data class Ok(val phone: Phone, val id: String) : Proposed
    data class No(val channelId: String, val why: Refusal) : Proposed
}

/**
 * Asks everyone in it to approve a change. With two people connected it counts for nobody until both
 * have said yes. [loose] needs nobody's, and waits with it.
 */
fun Phone.propose(parts: List<Part>, loose: List<Loose>, around: Surroundings): Proposed {
    refusal(parts)?.let { return it }
    val id = around.newId()
    val asked = parts.fold(this) { phone, part ->
        val side = phone.sides.getValue(part.channelId)
        val change = Change(
            id = id, what = part.what, mine = true, lines = part.lines, others = parts.size - 1,
            covers = part.covers, closing = part.closing, createdAt = around.now
        ).let { it.copy(decider = side.deciderOf(it.toOp(), mine = true)) }
        val offered = if (part.what == What.Offer) part.lines.associate { it.localUid to it.uid } else emptyMap()
        val kept = side.put(change).copy(names = side.names - offered.keys + offered.filter { (row, name) -> row != name })
        // Before the histories are matched it waits here, and goes out right after.
        phone.with(part.channelId, if (side.stage == Stage.Active) kept.send(change.toOp(), around, urgent = true) else kept)
    }
    return Proposed.Ok(if (loose.isEmpty()) asked else asked.copy(loose = asked.loose + (id to loose)), id)
}

private fun Phone.refusal(parts: List<Part>): Proposed.No? = parts.firstNotNullOfOrNull { part ->
    val side = sides.getValue(part.channelId)
    side.refusal(part, heldRows(side.personId))?.let { Proposed.No(part.channelId, it) }
}

private fun Side.refusal(part: Part, held: Set<String>): Refusal? {
    val what = part.what
    val puts = part.lines.filter { !it.remove }
    return when {
        part.lines.isEmpty() -> Refusal.Nothing
        stage != Stage.Active && what != What.Add -> Refusal.Comparing
        (part.lines.filter { it.base > 0 }.map { entries[it.uid]?.localUid ?: it.uid } +
            part.covers.map { entries[it.uid]?.localUid ?: it.uid } +
            (if (what == What.Offer) part.lines.map { it.localUid } else emptyList())).any { it in held } -> Refusal.EntryWaits
        what == What.Settle && changes.values.any { it.open && it.what == What.Settle } -> Refusal.SettleUpWaits
        what == What.Settle && changes.values.any { it.open && it.what == What.Offer } -> Refusal.OffersWait
        what == What.Offer && part.lines.any { marks[it.localUid] == Mark.Closed || marks[it.localUid] == Mark.CountedThere } ->
            Refusal.Nothing
        part.lines.size > MAX_LINES || part.covers.size > MAX_COVERS -> Refusal.TooLong
        puts.any { !isSendable(it.amountMinor, it.timestamp ?: 0, it.sentNote.orEmpty()) } -> Refusal.TooLong
        else -> null
    }
}

/**
 * Rows of this phone's ledger that can't be changed until something is answered, by uid. A row is held
 * from the moment a change to it is recorded here, whether or not it has been sent.
 */
internal fun Side.heldRows(): Set<String> = changes.values.filter { it.open }.flatMap { c ->
    c.touched().map { entries[it]?.localUid ?: it } +
        c.covers.filter { it.version == 0 }.map { it.uid } +
        (if (c.what == What.Offer || c.state == ChangeState.Decided) c.lines.map { it.localUid } else emptyList())
}.toSet()

// ---------------------------------------------------------------------------------------------
// What a tap turns into
// ---------------------------------------------------------------------------------------------

internal fun Side.sharedFor(localUid: String): Shared? =
    entries.values.firstOrNull { it.localUid == localUid && !it.deleted }

/** An entry recorded here that the other phone doesn't have. */
fun Row.asNewLine(sentNote: String = note, groupPayment: String = "") = ChangeLine(
    uid = uid, amountMinor = amountMinor, timestamp = timestamp, note = note, sentNote = sentNote,
    kind = kind, moveId = moveId, byUpi = byUpi, groupPayment = groupPayment
)

/** An edit to an entry both phones have. Only what changed is sent, so each keeps the rest as they wrote it. */
fun Side.editLine(after: Row, sentNote: String? = null): ChangeLine? {
    val before = rows[after.uid] ?: return null
    val entry = sharedFor(after.uid) ?: return null
    val note = after.note.takeIf { it != before.note }
    return ChangeLine(
        uid = entry.uid, localUid = after.uid, base = entry.version, amountMinor = after.amountMinor,
        timestamp = after.timestamp.takeIf { it != before.timestamp }, note = note, sentNote = sentNote ?: note, kind = entry.kind
    )
}

fun Side.removeLine(localUid: String): ChangeLine? =
    sharedFor(localUid)?.let { ChangeLine(uid = it.uid, localUid = localUid, base = it.version, remove = true, kind = it.kind) }

/** Closes the balance both phones count. Null when it is even already, so there is nobody to ask. */
fun Side.settlePart(closing: Row): Part? {
    // A move that everyone has approved is in this phone's balance already, and on the other phone
    // before this is: the word about it went out first.
    val landed = changes.values.filter { it.state == ChangeState.Decided }.flatMap { it.lines }.sumOf { line ->
        line.amountMinor - (entries[line.uid]?.takeIf { line.base > 0 }?.amountMinor ?: 0)
    }
    val sum = entries.values.filter { !it.deleted }.sumOf { it.amountMinor } + landed
    return if (sum == 0L) null else Part(channelId, What.Settle, listOf(closing.copy(amountMinor = -sum).asNewLine()))
}

/**
 * Reverses a stretch of history. The part both phones count is one opposite entry for the other person to
 * approve; the part only this phone counts is another, written here with the same yes.
 */
fun Side.reversePart(reversed: List<Row>, closing: Row, ownUid: String): Part? {
    val (both, here) = reversed.partition { sharedFor(it.uid) != null }
    if (both.isEmpty()) return null
    val rest = here.filter { marks[it.uid] != Mark.Closed }
    return Part(
        channelId = channelId,
        what = What.Reverse,
        lines = listOf(closing.copy(amountMinor = -both.sumOf { it.amountMinor }).asNewLine()),
        covers = both.map { sharedFor(it.uid)!! }.map { Cover(it.uid, it.version) } + rest.map { Cover(it.uid, 0) },
        closing = if (rest.isEmpty()) null else closing.copy(uid = ownUid, amountMinor = -rest.sumOf { it.amountMinor }).asNewLine()
    )
}

/** "Ask Asha to add it": an entry they declined goes out again, under the name both phones know it by. */
fun Side.offerPart(localUid: String, around: Surroundings): Part? {
    val row = rows[localUid] ?: return null
    if (sharedFor(localUid) != null) return null
    // Both phones may use that name for something else by now.
    val name = (names[localUid] ?: localUid).takeIf { it !in entries } ?: around.newUid()
    return Part(channelId, What.Offer, listOf(row.asNewLine().copy(uid = name, localUid = localUid)))
}

// ---------------------------------------------------------------------------------------------
// Answering, and taking back
// ---------------------------------------------------------------------------------------------

/** Changes this phone has an answer, a withdrawal or a last word on its way for. */
fun Side.answersOnTheWay(): Set<String> = outbox.flatMap { out ->
    when (val op = out.op) {
        is Op.Answer -> op.yes + op.no + op.had
        is Op.Withdraw -> listOf(op.id)
        is Op.Decide -> listOf(op.id)
        is Op.Same -> listOf(op.keep, op.drop)
        else -> emptyList()
    }
}.toSet()

/** What the other person is waiting for an answer to. */
fun Side.toAnswer(): List<Change> {
    val answered = answersOnTheWay()
    return changes.values.filter { !it.mine && it.state == ChangeState.Waiting && it.id !in answered }
}

/**
 * Approve and Decline. [had] are declined because the same thing is recorded here already. A yes to
 * something that others have to agree to as well goes through [approveAndAsk], and is left out here.
 */
fun Phone.answer(
    channelId: String,
    yes: Set<String>,
    no: Set<String>,
    around: Surroundings,
    had: Set<String> = emptySet()
): Phone {
    val side = sides[channelId] ?: return this
    val alone = side.toAnswer().filter { it.decider != Decider.Me }.map { it.id }.toSet()
    return sendAnswers(channelId, yes.filter { it in alone }, no, had, around)
}

private fun Phone.sendAnswers(
    channelId: String,
    yes: Collection<String>,
    no: Set<String>,
    had: Set<String>,
    around: Surroundings
): Phone {
    val side = sides.getValue(channelId)
    val open = side.toAnswer().map { it.id }.toSet()
    val ids = listOf(yes, no - yes.toSet(), had - yes.toSet() - no).map { asked -> asked.filter { it in open } }
    if (side.stage != Stage.Active || side.leaving || ids.all { it.isEmpty() }) return this
    var sent: Side = side
    // Few enough for one message, however many there are.
    ids[0].chunked(MAX_IDS).forEach { sent = sent.send(Op.Answer(yes = it), around, urgent = true) }
    ids[1].chunked(MAX_IDS).forEach { sent = sent.send(Op.Answer(no = it), around, urgent = true) }
    ids[2].chunked(MAX_IDS).forEach { sent = sent.send(Op.Answer(had = it), around, urgent = true) }
    return with(channelId, sent)
}

/**
 * Approves something that touches a move this phone made, so others have to agree too. Their parts wait
 * until this yes is numbered: until then the person who asked could still take it back.
 */
fun Phone.approveAndAsk(
    channelId: String,
    id: String,
    others: List<Part>,
    loose: List<Loose>,
    around: Surroundings
): Proposed {
    val change = sides[channelId]?.toAnswer()?.firstOrNull { it.id == id } ?: return Proposed.No(channelId, Refusal.Nothing)
    if (sides.getValue(channelId).stage != Stage.Active) return Proposed.No(channelId, Refusal.Comparing)
    refusal(others)?.let { return it }
    val waiting = others.fold(this) { phone, part ->
        phone.with(
            part.channelId,
            phone.sides.getValue(part.channelId).put(
                Change(
                    id = id, what = part.what, mine = true, lines = part.lines, state = ChangeState.Later,
                    decider = Decider.Me, others = others.size, covers = part.covers, closing = part.closing, createdAt = around.now
                )
            )
        )
    }
    val kept = if (loose.isEmpty()) waiting else waiting.copy(loose = waiting.loose + (id to loose))
    return Proposed.Ok(kept.sendAnswers(channelId, setOf(id), emptySet(), emptySet(), around), id)
}

/** "It's the same one": [keep] is theirs, [drop] is this phone's own, still waiting. */
fun Phone.sayTheSame(channelId: String, keep: String, drop: String, around: Surroundings): Phone {
    val side = sides[channelId] ?: return this
    val theirs = side.toAnswer().firstOrNull { it.id == keep } ?: return this
    val own = side.changes[drop]?.takeIf { it.mine && it.open && it.id !in side.answersOnTheWay() } ?: return this
    if (side.stage != Stage.Active || side.leaving) return this
    return with(
        channelId,
        if (side.stillHere(own)) {
            // They never saw it, so this is a plain yes to theirs.
            side.unsend(own).finish(own, ChangeState.Dropped, around)
                .put(theirs.copy(lines = theirs.lines.map { it.copy(groupPayment = own.lines.first().groupPayment) }))
                .send(Op.Answer(yes = listOf(theirs.id)), around, urgent = true)
        } else {
            side.send(Op.Same(keep, drop), around, urgent = true)
        }
    )
}

/** Takes back something this phone proposed. Nobody hears of it if it was never sent. */
fun Phone.withdraw(channelId: String, id: String, around: Surroundings): Phone {
    val side = sides[channelId] ?: return this
    val change = side.changes[id]?.takeIf { it.open } ?: return this
    if (change.decider == Decider.Me) return drop(id, around).settleMoves(around)
    if (!change.mine || id in side.answersOnTheWay()) return this
    return with(
        channelId,
        when {
            side.stillHere(change) -> side.unsend(change).finish(change, ChangeState.Withdrawn, around)
            change.state == ChangeState.Unsent || change.state == ChangeState.Waiting -> side.send(Op.Withdraw(id), around, urgent = true)
            else -> side
        }
    ).settleMoves(around)
}

/** Remove connection. From here on this person's ledger is written to at once again. */
fun Phone.remove(channelId: String, around: Surroundings): Phone {
    val side = sides[channelId] ?: return this
    if (side.ended || side.leaving) return this
    // What was never sent isn't sent now. What may have been goes first, so it keeps its place.
    val sent = side.copy(outbox = side.outbox.filter { it.number > 0 || (it.op as? Op.Decide)?.apply == true })
    return with(channelId, sent.send(Op.Leave, around, urgent = true)).settleMoves(around)
}

/** Entries this person recorded that were still waiting when the connection ended. They can keep them. */
fun Side.leftWaiting(): List<Change> =
    if (!ended) emptyList()
    else changes.values.filter { it.mine && it.what == What.Add && it.state == ChangeState.Cancelled }.sortedBy { it.createdAt }

/** Keeps [ids] of those on this phone alone, and lets the rest go. */
fun Side.keepLeftWaiting(ids: Set<String>): Side {
    val left = leftWaiting()
    val kept = left.filter { it.id in ids }
    return copy(
        rows = kept.fold(rows) { rows, change -> rows.write(change.lines, fromPeer = false) },
        changes = changes - left.map { it.id }.toSet()
    )
}

// ---------------------------------------------------------------------------------------------
// Comparing, and sending
// ---------------------------------------------------------------------------------------------

/** The relay no longer has something this phone never got. [from] is the last number that is gone. */
internal fun Side.missed(from: Long, around: Surroundings): Side {
    val here = copy(cursor = maxOf(cursor, from))
    if (ended) return here
    // What was sent may have been among them, and the other phone may have acted on it. Sent again it
    // would be taken for a repeat there and not here, so this phone starts afresh with the comparing.
    return here.copy(heard = UNKNOWN, outbox = outbox.filter { it.number == 0L || it.op is Op.Leave }).lose(around)
}

/** A backup replaced this person's ledger. */
fun Side.replaced(rows: Map<String, Row>, cleared: Set<String>, around: Surroundings): Side {
    val here = copy(rows = rows, cleared = cleared, marks = marks.filterKeys { it in rows }, names = names.filterKeys { it in rows })
    // The very first comparing hasn't happened yet, and it will read the ledger as it is then.
    return if (ended || stage == Stage.Pairing) here else here.lose(around, again = true)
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

/** Gives every message its number, in order, right before it is sent for the first time. */
fun Side.stamped(): Side {
    if (outbox.all { it.number > 0 }) return this
    var number = sent
    val tally = if (stage == Stage.Active) tallyAt(cursor) else null
    val numbered = outbox.map { if (it.number > 0) it else it.copy(number = ++number, tally = tally) }
    return copy(outbox = numbered, sent = number)
}

/** The phone holds the key and the other one is let in: the first message on a connection. */
fun Side.greet(name: String, currency: String, around: Surroundings): Side = send(Op.Hello(name, currency), around)
