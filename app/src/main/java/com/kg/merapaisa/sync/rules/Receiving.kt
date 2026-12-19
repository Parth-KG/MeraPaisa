package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.sync.wire.Cover
import com.kg.merapaisa.sync.wire.HistoryEntry
import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.Line
import com.kg.merapaisa.sync.wire.Message
import com.kg.merapaisa.sync.wire.Op
import com.kg.merapaisa.sync.wire.Tally
import com.kg.merapaisa.sync.wire.What
import com.kg.merapaisa.sync.wire.isSendable
import com.kg.merapaisa.sync.wire.mirrored

/** What a rule needs from outside: the time, and names for new things. */
interface Surroundings {
    val now: Long

    /** For a change or a message. */
    fun newId(): String

    /** For an entry. */
    fun newUid(): String
}

/** A comparing that this phone starts by itself runs at most this often, so a fault can't make it go round. */
const val COMPARE_EVERY_MS = 24L * 60 * 60 * 1000

/** One message, as the relay hands it over. */
sealed interface Arrived {
    /** This phone's own, which comes back only to say where it fell. */
    data class Own(val envelopeId: String) : Arrived

    /** The other phone's. Null when it can't be opened, or isn't something the app writes. */
    data class Theirs(val message: Message?) : Arrived
}

/**
 * Applies the message the relay numbered [seq].
 *
 * Both phones apply the same messages in the same order, their own among them, so whatever is decided
 * here from the shared entries and the numbered changes comes out the same on both. Nothing that only
 * this phone knows may decide whether a message counts.
 *
 * A message from a later version of the app never gets here: see [waitForUpdate].
 */
internal fun Side.receive(seq: Long, arrived: Arrived, around: Surroundings): Side {
    // The answer to an older request, or a channel that waits for the app to be updated.
    if (seq <= cursor || newer) return this
    // Some are gone, because this phone was away for longer than the relay keeps them.
    if (seq > cursor + 1) return missed(seq - 1, around).receive(seq, arrived, around)
    val here = copy(cursor = seq)
    if (ended) return here
    return when (arrived) {
        is Arrived.Own -> {
            val sent = outbox.firstOrNull { it.envelopeId == arrived.envelopeId }
                // This phone's data is older than what it has sent.
                ?: return here.lose(around)
            here.copy(outbox = outbox - sent).apply(sent.op, seq, mine = true, around)
        }
        is Arrived.Theirs -> here.copy(heardAt = around.now).hear(arrived.message, seq, around)
    }
}

private fun Side.hear(message: Message?, seq: Long, around: Surroundings): Side {
    if (message == null) return copy(wantsCompare = true)
    // The relay could hand the same message over again under another number.
    if (message.number <= heard) return this
    val missing = heard != UNKNOWN && message.number > heard + 1
    return this
        .copy(
            heard = message.number,
            wantsCompare = wantsCompare || missing || disagreesWith(message.tally)
        )
        .forgetTalliesBefore(message.tally)
        .apply(message.op.mirrored(), seq, mine = false, around)
}

private fun Side.apply(op: Op, seq: Long, mine: Boolean, around: Surroundings): Side = when (op) {
    is Op.Hello, is Op.Compare -> startMatching(seq, around)
    is Op.Leave -> end(if (mine) Stage.Left else Stage.PeerLeft, around)
    is Op.History -> if (mine || stage != Stage.Matching || op.start != start) this else hearHistory(op)
    is Op.Pairs -> if (stage != Stage.Matching || op.start != start || mine != inviter) this else match(op, seq, around)
    is Op.Change -> if (mine) numberOwn(op, seq, around) else hearChange(op, seq, around)
    else -> if (stage != Stage.Active) this else when (op) {
        is Op.Answer -> {
            val answered = op.yes.fold(this) { side, id -> side.answered(id, yes = true, seq, mine, around) }
            (op.no + op.had).fold(answered) { side, id -> side.answered(id, yes = false, seq, mine, around) }
        }
        is Op.Withdraw -> {
            val change = changes[op.id]
            if (change?.state != ChangeState.Waiting || change.mine != mine) this
            else finish(change, ChangeState.Withdrawn, around)
        }
        is Op.Decide -> decided(op, seq, mine, around)
        is Op.Same -> same(op, seq, mine, around)
        else -> this
    }
}

/** Stops at a message from a later version. The same message is read again once the app is updated. */
fun Side.waitForUpdate(): Side = copy(newer = true)

fun Side.updated(): Side = copy(newer = false)

// ---------------------------------------------------------------------------------------------
// Changes and answers
// ---------------------------------------------------------------------------------------------

private fun Side.numberOwn(op: Op.Change, seq: Long, around: Surroundings): Side {
    val change = changes[op.id]?.takeIf { it.open } ?: return this
    return when (stage) {
        Stage.Active ->
            if (accepts(op, mine = true)) put(change.copy(seq = seq, state = if (change.state == ChangeState.Unsent) ChangeState.Waiting else change.state))
            else finish(change, ChangeState.Void, around)
        // It was sent before this phone knew that the histories were being compared.
        Stage.Matching -> comparedInstead(change, around)
        // Whether it stands isn't known until then.
        else -> put(change.copy(seq = seq, state = if (change.state == ChangeState.Unsent) ChangeState.Waiting else change.state))
    }
}

private fun Side.hearChange(op: Op.Change, seq: Long, around: Surroundings): Side {
    if (stage != Stage.Active || !accepts(op, mine = false)) return this
    return put(
        Change(
            id = op.id,
            what = op.what,
            mine = false,
            lines = op.lines.map { it.toChangeLine(this, around) },
            state = ChangeState.Waiting,
            decider = deciderOf(op, mine = false),
            others = op.others,
            covers = op.covers,
            seq = seq,
            createdAt = around.now
        )
    )
}

/**
 * Whether a change can stand, in the order the relay put it. When two people change one entry at the
 * same time the first waits for its answer and the second is void, on both phones.
 */
private fun Side.accepts(op: Op.Change, mine: Boolean): Boolean {
    if (!mine && op.id in changes) return false
    if (op.lines.map { it.uid }.toSet().size != op.lines.size) return false
    val held = standingUids()
    val linesStand = op.lines.all { line ->
        if (line.base == 0) entries[line.uid] == null && !addedByAnother(line.uid, op, mine)
        else stands(line.uid, line.base, held)
    }
    return linesStand &&
        op.covers.all { stands(it.uid, it.version, held) } &&
        // Two would both be for the whole balance, and the second would push it past zero.
        (op.what != What.Settle || changes.values.none { it.standing && it.what == What.Settle })
}

private fun Side.stands(uid: String, version: Int, held: Set<String>): Boolean {
    val entry = entries[uid] ?: return false
    return !entry.deleted && entry.version == version && uid !in held
}

/** The same entry, with two amounts, may be offered from both sides at once. The first yes decides. */
private fun Side.addedByAnother(uid: String, op: Op.Change, mine: Boolean): Boolean =
    changes.values.any { c ->
        c.standing && c.lines.any { it.base == 0 && it.uid == uid } &&
            !(c.what == What.Offer && op.what == What.Offer && c.mine != mine)
    }

/** The shared entries that something numbered and unanswered would change, or counts on as they are. */
internal fun Side.standingUids(): Set<String> =
    changes.values.filter { it.standing }.flatMap { it.touched() }.toSet()

internal fun Change.touched(): List<String> =
    lines.filter { it.base > 0 }.map { it.uid } + covers.filter { it.version > 0 }.map { it.uid }

/**
 * Who has the last word. Half of a move belongs to whoever made it: only their phone knows the other
 * half, so the other person can't delete theirs alone, or change its amount.
 */
internal fun Side.deciderOf(op: Op.Change, mine: Boolean): Decider {
    val moved = op.lines.mapNotNull { line ->
        val entry = entries[line.uid]?.takeIf { line.base > 0 && it.kind == Kind.Move } ?: return@mapNotNull null
        entry.takeIf { line is Line.Remove || (line as Line.Put).amountMinor != entry.amountMinor }
    }
    val author = if (mine) Decider.Me else Decider.Them
    return when {
        moved.any { it.hub != mine } -> if (mine) Decider.Them else Decider.Me
        op.others > 0 -> author
        else -> Decider.Nobody
    }
}

/** Only the person who didn't propose it can answer, and only while it waits. */
private fun Side.answered(id: String, yes: Boolean, seq: Long, mine: Boolean, around: Surroundings): Side {
    val change = changes[id] ?: return this
    if (change.mine == mine || change.seq == 0L) return this
    if (change.state != ChangeState.Waiting) return this
    return when {
        !yes -> finish(change, ChangeState.Declined, around)
        change.decider != Decider.Nobody -> put(change.copy(state = ChangeState.Approved))
        else -> carryOut(change, seq, around)
    }
}

private fun Side.decided(op: Op.Decide, seq: Long, mine: Boolean, around: Surroundings): Side {
    val change = changes[op.id] ?: return this
    if (change.decider != (if (mine) Decider.Me else Decider.Them)) return this
    return when {
        !op.apply && change.standing -> finish(change, ChangeState.Dropped, around)
        op.apply && change.state == ChangeState.Decided -> carryOut(change, seq, around, rowsAreWritten = true)
        op.apply && change.state == ChangeState.Approved -> carryOut(change, seq, around)
        else -> this
    }
}

/** "It's the same one": one yes that also takes the other of the two away. */
private fun Side.same(op: Op.Same, seq: Long, mine: Boolean, around: Surroundings): Side {
    val keep = changes[op.keep] ?: return this
    if (keep.state != ChangeState.Waiting || keep.mine == mine || keep.decider != Decider.Nobody) return this
    val drop = changes[op.drop]
    // It ended without counting a moment before, so what is left is a plain yes.
    if (drop == null || (!drop.open && drop.state != ChangeState.Applied)) return carryOut(keep, seq, around)
    if (drop.state != ChangeState.Waiting || drop.mine != mine || drop.decider != Decider.Nobody) return this
    val kept = keep.lines.singleOrNull()?.takeIf { it.base == 0 } ?: return this
    val dropped = drop.lines.singleOrNull()?.takeIf { it.base == 0 } ?: return this
    if (kept.amountMinor != dropped.amountMinor || kept.kind != dropped.kind) return this
    // Where the dropped one is on its owner's phone already, that row stands for both from now on.
    val hasRow = mine && drop.what == What.Offer
    val line = (if (hasRow) kept.copy(localUid = dropped.localUid) else kept).copy(groupPayment = if (mine) dropped.groupPayment else kept.groupPayment)
    return carryOut(keep.copy(lines = listOf(line)), seq, around, rowsAreWritten = hasRow)
        .finish(drop, ChangeState.Dropped, around)
}

/** Writes an approved change: in the ledger, and in what both phones count. */
private fun Side.carryOut(approved: Change, seq: Long, around: Surroundings, rowsAreWritten: Boolean = false): Side {
    val change = approved.copy(lines = approved.lines.map { line ->
        if (line.base == 0 && isSpokenFor(line, approved)) line.copy(localUid = around.newUid()) else withOwnRow(line)
    })
    var side = if (rowsAreWritten) this else writeRows(change)
    side = side.copy(entries = change.lines.fold(side.entries) { entries, line -> entries + (line.uid to shared(line, change.mine)) })
    val both = change.lines.map { it.localUid }.toSet()
    side = side.copy(marks = side.marks - both, names = side.names - both)
    if (change.what == What.Settle) {
        side = side.closeAllAlone(change.lines.first().asRow(around.newUid(), fromPeer = !change.mine))
    }
    side = side.put(change.copy(state = ChangeState.Applied, seq = if (change.seq == 0L) seq else change.seq, endedAt = around.now))
    // The same entry was offered from both sides with two amounts, and one of them is agreed now.
    val added = change.lines.filter { it.base == 0 }.map { it.uid }.toSet()
    side = side.changes.values
        .filter { c -> c.standing && c.lines.any { it.base == 0 && it.uid in added } }
        .fold(side) { s, c -> s.finish(c, ChangeState.Void, around) }
    return side.copy(tallies = side.tallies + side.tallyAt(seq))
}

/**
 * Whether this phone's row of that name stands for something else by now: another entry both have, or
 * part of what a Settle up or a Reverse closes here, which comes to zero only as it is.
 */
private fun Side.isSpokenFor(line: ChangeLine, change: Change): Boolean =
    entries.values.any { it.localUid == line.localUid && it.uid != line.uid && !it.deleted } ||
        marks[line.localUid] == Mark.Closed ||
        changes.values.any { c -> c.open && c.id != change.id && c.covers.any { it.version == 0 && it.uid == line.localUid } }

private fun Side.shared(line: ChangeLine, mine: Boolean): Shared {
    val before = entries[line.uid]
    return when {
        before == null || line.base == 0 -> Shared(
            uid = line.uid,
            localUid = line.localUid,
            version = 1,
            amountMinor = line.amountMinor,
            note = line.sentNote.orEmpty(),
            kind = line.kind,
            hub = mine && line.kind == Kind.Move
        )
        line.remove -> before.copy(version = before.version + 1, deleted = true)
        else -> before.copy(
            version = before.version + 1,
            amountMinor = line.amountMinor,
            note = line.sentNote ?: before.note
        )
    }
}

/** The ledger's part of a change. Also run by itself for a move, which lands everywhere at once. */
internal fun Side.writeRows(change: Change): Side {
    val written = copy(
        rows = rows.write(change.lines.map { withOwnRow(it) }, fromPeer = !change.mine, offered = change.mine && change.what == What.Offer)
    )
    val closing = change.closing ?: return written
    val these = change.covers.filter { it.version == 0 }.mapNotNull { rows[it.uid] }
    return written.closeAlone(these, closing.asRow(closing.localUid, fromPeer = false))
}

private fun ChangeLine.asRow(uid: String, fromPeer: Boolean) = Row(
    uid = uid, amountMinor = amountMinor, timestamp = timestamp ?: 0, note = note.orEmpty(),
    kind = kind, moveId = moveId, byUpi = byUpi, fromPeer = fromPeer
)

/** A line of something both phones have, with the uid of this phone's own row for it. */
private fun Side.withOwnRow(line: ChangeLine): ChangeLine =
    if (line.base > 0) line.copy(localUid = entries[line.uid]?.localUid ?: line.uid) else line

internal fun Map<String, Row>.write(lines: List<ChangeLine>, fromPeer: Boolean, offered: Boolean = false): Map<String, Row> =
    lines.fold(this) { rows, line ->
        val before = rows[line.localUid]
        when {
            line.remove -> rows - line.localUid
            // Its owner has it already: that is what offering it means.
            offered -> rows
            before != null -> rows + (line.localUid to before.copy(
                amountMinor = line.amountMinor,
                timestamp = line.timestamp ?: before.timestamp,
                note = line.note ?: before.note
            ))
            // It was deleted here after the connection was removed, before an older yes came in.
            line.base > 0 -> rows
            else -> rows + (line.localUid to line.asRow(line.localUid, fromPeer))
        }
    }

/**
 * Closes rows that only this phone counts, with one opposite entry written like [closing]. It is also all
 * that a Reverse does when there is nothing in it for the other person to approve.
 */
fun Side.closeAlone(these: List<Row>, closing: Row): Side = close(these.filter { marks[it.uid] != Mark.Closed }, closing)

/**
 * A Settle up closes what both phones count, and each phone closes its own rest with it, so that it
 * really does end at zero on both. An entry closed earlier counts again here: its owner may have changed
 * or deleted it since, and what that left is part of the balance.
 */
fun Side.closeAllAlone(closing: Row): Side = close(onlyHere(), closing)

private fun Side.close(rest: List<Row>, closing: Row): Side {
    val sum = rest.sumOf { it.amountMinor }
    val closed = copy(marks = marks + rest.map { it.uid to Mark.Closed })
    if (sum == 0L) return closed
    return closed.copy(
        rows = closed.rows + (closing.uid to closing.copy(amountMinor = -sum)),
        marks = closed.marks + (closing.uid to Mark.Closed)
    )
}

/**
 * Rows that count on this phone alone, for good or for now. Not the ones offered and unanswered, which
 * may count on both at any moment, nor a move that is written and not yet numbered.
 */
fun Side.onlyHere(): List<Row> {
    val both = entries.values.filter { !it.deleted }.map { it.localUid }.toHashSet()
    val waiting = changes.values
        .filter { it.open && ((it.mine && it.what == What.Offer) || it.state == ChangeState.Decided) }
        .flatMap { c -> c.lines.map { it.localUid } }.toHashSet()
    return rows.values.filter { it.uid !in both && it.uid !in waiting }
}

/** Closes a change that won't count. An entry that was only offered stays where it was. */
internal fun Side.finish(change: Change, state: ChangeState, around: Surroundings, keepOffer: Boolean = true): Side {
    val ended = put(change.copy(state = state, endedAt = around.now))
    if (!keepOffer || !change.mine || change.what != What.Offer) return ended
    val both = entries.values.filter { !it.deleted }.map { it.localUid }.toSet()
    val offered = change.lines.map { it.localUid }.filter { it in rows && it !in marks && it !in both }
    return ended.copy(marks = ended.marks + offered.map { it to Mark.Kept })
}

internal fun Side.put(change: Change): Side = copy(changes = changes + (change.id to change))

private fun Line.toChangeLine(side: Side, around: Surroundings): ChangeLine = when (this) {
    is Line.Remove -> ChangeLine(uid, base = base, remove = true)
    is Line.Put -> ChangeLine(
        uid = uid,
        // Where both had the entry with two amounts, taking theirs changes this phone's row.
        localUid = if (base == 0) side.rowFor(uid, around) else uid,
        base = base,
        amountMinor = amountMinor,
        timestamp = timestamp,
        note = note,
        kind = kind
    )
}

/**
 * This phone's own row for something new from the other one. Mostly it goes by the same name. But what
 * they call it can be the name of a row here that both know by another, and that one isn't theirs.
 */
private fun Side.rowFor(uid: String, around: Surroundings): String =
    names.entries.firstOrNull { it.value == uid }?.key ?: if (uid in names) around.newUid() else uid

// ---------------------------------------------------------------------------------------------
// Counting
// ---------------------------------------------------------------------------------------------

internal fun Side.tallyAt(seq: Long): Tally {
    val live = entries.values.filter { !it.deleted }
    return Tally(seq, live.size, live.sumOf { it.amountMinor })
}

/** Whether the other phone counted something else at the moment it speaks of. */
private fun Side.disagreesWith(theirs: Tally?): Boolean {
    if (theirs == null || stage != Stage.Active) return false
    val ours = tallies.lastOrNull { it.seq <= theirs.seq } ?: return false
    return ours.count != theirs.count || ours.sumMinor != -theirs.sumMinor
}

/** The other phone never speaks of an earlier moment than it already has. */
private fun Side.forgetTalliesBefore(theirs: Tally?): Side {
    if (theirs == null) return this
    val current = tallies.indexOfLast { it.seq <= theirs.seq }
    return if (current <= 0) this else copy(tallies = tallies.drop(current))
}

// ---------------------------------------------------------------------------------------------
// Comparing
// ---------------------------------------------------------------------------------------------

/**
 * From this message on, until the two histories are matched, nothing changes the ledger for this
 * person. So what each phone sends now is exactly what it has when they are matched.
 */
private fun Side.startMatching(seq: Long, around: Surroundings): Side {
    val sentAlready = outbox.filter { it.number > 0 }.mapNotNull { (it.op as? Op.Change)?.id }.toSet()
    val takenBack = outbox.mapNotNull { (it.op as? Op.Withdraw)?.id }.toSet()
    // Messages not sent yet were about what is now being compared. A request to compare is this one.
    var side = copy(
        stage = Stage.Matching,
        start = seq,
        ownHistory = null,
        peerHistory = emptyMap(),
        tallies = emptyList(),
        wantsCompare = false,
        comparedAt = around.now,
        outbox = outbox.filter { it.number > 0 || it.op is Op.Leave }
    )
    side = changes.values.filter { it.open }.fold(side) { s, change ->
        when {
            change.mine && change.id in takenBack -> s.finish(change, ChangeState.Withdrawn, around, keepOffer = false)
            // It is on its way, gets its number soon, and ends then.
            change.seq == 0L && change.id in sentAlready -> s
            else -> s.comparedInstead(change, around)
        }
    }
    if (leaving) return side

    val sharedUids = entries.values.filter { !it.deleted }.associate { it.localUid to it.uid }
    val sharedNames = sharedUids.values.toSet()
    val madeHere = entries.values.filter { !it.deleted && it.hub }.map { it.localUid }.toSet()
    // Both phones may use a row's own name for some other entry. It needs one of its own then.
    fun nameOf(row: Row) = sharedUids[row.uid] ?: if (row.uid in sharedNames) around.newUid() else row.uid
    val rows = side.rows.values
        // What a Settle up closed here comes to zero only with all of it, so none of it is matched.
        .filter { marks[it.uid] != Mark.Closed }
        // A CSV or an old backup can hold one that no message may carry. It stays on this phone.
        .filter { isSendable(it.amountMinor, it.timestamp, noteFor(it)) }
        .sortedWith(compareBy({ it.timestamp }, { it.uid }))
    fun made(row: Row) = row.kind == Kind.Move && (row.moveId.isNotEmpty() || row.uid in madeHere)
    val own = OwnHistory(
        entries = rows.map { HistoryEntry(nameOf(it), it.amountMinor, it.timestamp, noteFor(it), it.kind, it.uid in marks, made(it)) },
        localUids = rows.map { it.uid },
        cleared = cleared.sorted()
    )
    side = side.copy(ownHistory = own)
    return historyParts(seq, own).fold(side) { s, part -> s.send(part, around) }
}

/** The words the other phone has, where there are some: this person's own may say more. */
private fun Side.noteFor(row: Row): String =
    entries.values.firstOrNull { it.localUid == row.uid && !it.deleted && it.kind == Kind.Move }?.note ?: row.note

/**
 * What becomes of an unanswered change when the histories are compared. What someone recorded is
 * offered again by itself afterwards. Anything else was about entries that may look different by then,
 * so its owner is told that it has to be done again.
 */
private fun Side.comparedInstead(change: Change, around: Surroundings): Side {
    val recordedHere = change.mine && change.what == What.Add && change.decider == Decider.Nobody
    if (!recordedHere) return finish(change, ChangeState.Void, around, keepOffer = false)
    // The other phone may have seen the old id, and ended it here as well. So it goes under a new one.
    val again = change.copy(id = around.newId(), state = ChangeState.Unsent, seq = 0)
    return copy(changes = changes - change.id + (again.id to again))
}

private fun Side.hearHistory(op: Op.History): Side {
    val before = peerHistory.values.firstOrNull()
    if (before != null && before.of != op.of) return this
    return copy(peerHistory = peerHistory + (op.part to op))
}

private val Side.peerHistoryIsWhole: Boolean
    get() = peerHistory.isNotEmpty() && peerHistory.size == peerHistory.values.first().of

private fun Side.peerEntries(): List<HistoryEntry> = peerHistory.toSortedMap().values.flatMap { it.entries }

/** Run after every message: the inviter's phone matches the histories once it has both. */
internal fun Side.matchIfReady(around: Surroundings): Side {
    val own = ownHistory ?: return this
    if (!inviter || stage != Stage.Matching || !peerHistoryIsWhole || leaving) return this
    if (outbox.any { (it.op as? Op.Pairs)?.start == start }) return this
    val clearedThere = peerHistory.values.flatMap { it.cleared }.toSet()
    return send(matchHistories(start, own.entries, peerEntries(), own.cleared.toSet(), clearedThere), around)
}

/** Both phones have both histories here, and the inviter's word on how they go together. */
private fun Side.match(pairs: Op.Pairs, seq: Long, around: Surroundings): Side {
    val own = ownHistory ?: return this
    val theirs = peerEntries()
    val ownAt = { pair: Pair<Int, Int> -> if (inviter) pair.first else pair.second }
    val theirsAt = { pair: Pair<Int, Int> -> if (inviter) pair.second else pair.first }
    val ownKeeps = (if (inviter) pairs.inviterKeeps else pairs.joinerKeeps).toSet()
    val theirKeeps = (if (inviter) pairs.joinerKeeps else pairs.inviterKeeps).toSet()
    val ownPaired = pairs.same.map(ownAt)
    val theirsPaired = pairs.same.map(theirsAt)
    val sound = peerHistoryIsWhole &&
        ownPaired.toSet().size == ownPaired.size && theirsPaired.toSet().size == theirsPaired.size &&
        ownPaired.all { it in own.entries.indices } && theirsPaired.all { it in theirs.indices } &&
        pairs.same.all { own.entries[ownAt(it)].amountMinor == theirs[theirsAt(it)].amountMinor }
    if (!sound) return copy(wantsCompare = true)

    val shared = pairs.same.associate { pair ->
        val mine = own.entries[ownAt(pair)]
        val other = theirs[theirsAt(pair)]
        // Each keeps its own words. Between them it goes by the inviter's uid.
        val uid = if (inviter) mine.uid else other.uid
        uid to Shared(
            uid = uid,
            localUid = own.localUids[ownAt(pair)],
            version = 1,
            amountMinor = mine.amountMinor,
            note = other.note,
            kind = if (other.kind == Kind.Move) Kind.Move else mine.kind,
            // Both phones have to think the same of it, so where neither made it, or both, it is the inviter's.
            hub = (mine.kind == Kind.Move || other.kind == Kind.Move) && (if (mine.made != other.made) mine.made else inviter)
        )
    }
    // From here on both know each entry by its name in these histories, whatever they called it before.
    val named = copy(
        names = own.entries.indices.filter { own.entries[it].uid != own.localUids[it] }.associate { own.localUids[it] to own.entries[it].uid }
    )

    fun offers(entries: List<HistoryEntry>, paired: List<Int>, keeps: Set<Int>, mine: Boolean): List<Change> =
        entries.indices.filter { it !in paired.toHashSet() && it !in keeps }.map { i ->
            val entry = entries[i]
            Change(
                // Made from what both phones know, so both call it the same, and no other connection does.
                id = "$channelId.$seq${if (mine == inviter) "a" else "b"}$i",
                what = What.Offer,
                mine = mine,
                lines = listOf(
                    ChangeLine(
                        uid = entry.uid,
                        localUid = if (mine) own.localUids[i] else named.rowFor(entry.uid, around),
                        amountMinor = entry.amountMinor,
                        timestamp = entry.timestamp,
                        note = entry.note,
                        kind = entry.kind
                    )
                ),
                state = ChangeState.Waiting,
                seq = seq,
                createdAt = around.now
            )
        }

    val offered = offers(own.entries, ownPaired, ownKeeps, mine = true) + offers(theirs, theirsPaired, theirKeeps, mine = false)
    val clearedThere = peerHistory.values.flatMap { it.cleared }.toSet()
    val keptHere = ownKeeps.filter { it in own.localUids.indices && own.localUids[it] !in marks }
        .associate { own.localUids[it] to if (own.entries[it].uid in clearedThere) Mark.CountedThere else Mark.Kept }
    val matched = copy(
        stage = Stage.Active,
        entries = shared,
        marks = marks - shared.values.map { it.localUid }.toSet() + keptHere,
        names = named.names - shared.values.map { it.localUid }.toSet(),
        changes = changes + offered.associateBy { it.id },
        ownHistory = null,
        peerHistory = emptyMap(),
        // Whatever was missed before this has just been made good.
        wantsCompare = false
    )
    return matched.copy(tallies = listOf(matched.tallyAt(seq))).sendWhatWaited(around)
}

/** What was recorded while the histories were being compared, or before that and never answered. */
private fun Side.sendWhatWaited(around: Surroundings): Side =
    changes.values.filter { it.state == ChangeState.Unsent && it.seq == 0L }.sortedBy { it.createdAt }.fold(this) { side, change ->
        val uids = change.lines.map { it.uid }.toSet()
        val theirs = side.changes.values.filter { c ->
            !c.mine && c.what == What.Offer && c.standing && c.lines.any { it.uid in uids }
        }
        when {
            theirs.isEmpty() && uids.none { it in side.entries } -> side.send(change.toOp(), around, urgent = true)
            // It is on the other phone already: they had approved it, and the yes got lost. It was
            // recorded here and approved there, so nobody has to be asked again.
            theirs.size == change.lines.size && change.lines.all { line ->
                theirs.any { c -> c.lines.any { it.uid == line.uid && it.amountMinor == line.amountMinor } }
            } -> theirs.fold(side.finish(change, ChangeState.Dropped, around)) { s, c ->
                s.put(c.copy(lines = c.lines.map { line -> line.copy(groupPayment = change.lines.first { it.uid == line.uid }.groupPayment) }))
            }.send(Op.Answer(yes = theirs.map { it.id }), around)
            else -> side.finish(change, ChangeState.Void, around)
        }
    }

/** Nothing counts after this. What was numbered before it has been applied already. */
internal fun Side.end(stage: Stage, around: Surroundings): Side =
    changes.values.filter { it.open }
        .fold(this) { side, change -> side.finish(change, ChangeState.Cancelled, around) }
        .copy(stage = stage, outbox = emptyList(), ownHistory = null, peerHistory = emptyMap(), wantsCompare = false, newer = false)

// ---------------------------------------------------------------------------------------------
// Sending
// ---------------------------------------------------------------------------------------------

internal fun Side.send(op: Op, around: Surroundings, urgent: Boolean = false): Side =
    copy(outbox = outbox + Outgoing(around.newId(), op, urgent))

internal fun Change.toOp(): Op.Change = Op.Change(
    id = id,
    what = what,
    lines = lines.map { line ->
        if (line.remove) Line.Remove(line.uid, line.base)
        else Line.Put(line.uid, line.base, line.amountMinor, line.timestamp, line.sentNote, line.kind)
    },
    covers = covers.filter { it.version > 0 },
    others = others
)

/** How much of a history goes in one message: well inside the limit even if nothing compresses. */
private const val PART_CHARS = 14_000

private fun historyParts(start: Long, own: OwnHistory): List<Op.History> {
    val parts = mutableListOf<Pair<MutableList<HistoryEntry>, MutableList<String>>>()
    var size = PART_CHARS
    fun room(chars: Int) {
        if (size + chars > PART_CHARS) {
            parts += mutableListOf<HistoryEntry>() to mutableListOf()
            size = 0
        }
        size += chars
    }
    if (own.entries.isEmpty() && own.cleared.isEmpty()) room(0)
    own.entries.forEach { room(it.note.length + it.uid.length + 84); parts.last().first += it }
    own.cleared.forEach { room(it.length + 4); parts.last().second += it }
    if (parts.isEmpty()) parts += mutableListOf<HistoryEntry>() to mutableListOf()
    return parts.mapIndexed { i, (entries, cleared) -> Op.History(start, i + 1, parts.size, entries, cleared) }
}
