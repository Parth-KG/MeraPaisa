package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.data.MAX_NOTE_CHARS
import com.kg.merapaisa.data.typedUpTo
import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.Line
import com.kg.merapaisa.sync.wire.MAX_COVERS
import com.kg.merapaisa.sync.wire.MAX_LINES
import com.kg.merapaisa.sync.wire.Op
import com.kg.merapaisa.sync.wire.What
import com.kg.merapaisa.sync.wire.isSendable

/*
 * What a tap turns into once somebody is connected.
 *
 * The ledger's own code has already worked out what it would write. Each function here takes that, and
 * says what it means for the other phone. Either all of it counts here at once, or none of it does.
 */

/** One row the ledger's own code added, changed or removed. */
data class Written(val personId: Long, val before: Row?, val after: Row?) {
    /** The half of a move whose other half is gone stopped being part of one. Only this phone knows of it. */
    val onlyUnlinked: Boolean get() = before != null && after != null && before.copy(moveId = after.moveId) == after
}

sealed interface Asked {
    data class Ok(val phone: Phone) : Asked
    data class No(val personId: Long, val why: Refusal) : Asked
}

/** What is recorded for this person goes to their phone. Before the first comparing it only has to be in the ledger. */
internal fun Phone.connectedTo(personId: Long): Side? = sideOf(personId)?.takeIf { it.connected && it.stage != Stage.Pairing }

private fun Phone.rowsOf(personId: Long): Map<String, Row> = sideOf(personId)?.rows ?: ledgers[personId].orEmpty()

private fun Phone.changing(side: Side, step: Side.() -> Side): Phone = with(side.channelId, side.step())

/** Writes a row that no other phone has to hear of, or takes it out. */
internal fun Phone.writeHere(personId: Long, uid: String, row: Row?, around: Surroundings): Phone {
    val side = sideOf(personId)
    if (side != null) return changing(side) { writeHere(uid, row, around) }
    val ledger = ledgers[personId].orEmpty()
    return copy(ledgers = ledgers + (personId to if (row == null) ledger - uid else ledger + (uid to row)))
}

private fun List<Written>.new(): List<Pair<Long, Row>> = filter { it.before == null }.map { it.personId to it.after!! }

/** The ledger's own code has seen that one half of a move is gone, and lets go of the other. */
private fun Phone.unlinked(written: List<Written>, around: Surroundings): Phone = written.filter { it.onlyUnlinked }.fold(this) { phone, w ->
    val entry = phone.connectedTo(w.personId)?.shown?.byRow(w.before!!.uid)
    if (entry == null) phone.writeHere(w.personId, w.before!!.uid, w.after, around)
    else phone.changing(phone.sideOf(w.personId)!!) { changeHere(entry.uid) { it.copy(moveId = "") } }
}

private fun Row.sendable(words: String = note): Boolean = isSendable(amountMinor, timestamp, words)

private fun Row.put(uid: String = this.uid, words: String = note) = Line.Put(uid, amountMinor, timestamp, words, kind)

/** Someone in this move has disputed one of its turns, and the ledger has to have all of them to undo any. */
private fun Phone.isDisputed(moveId: String): Boolean = moveId.isNotEmpty() && sides.values.any { side ->
    side.shown.entries.values.any { it.hub && it.open && it.turn.startsWith("$moveId@") }
}

/** Why this row can't be changed or deleted now, or null when it can. */
private fun Phone.refusal(personId: Long, row: Row): Refusal? {
    if (isDisputed(row.moveId)) return Refusal.Disputed
    val side = connectedTo(personId) ?: return null
    val entry = side.shown.byRow(row.uid)
    return when {
        entry == null && row.uid in side.offered -> Refusal.EntryWaits
        entry != null && side.unsent(entry.uid) != null -> null
        side.stage != Stage.Active -> Refusal.Comparing
        entry == null -> null
        entry.dispute != Dispute.None -> Refusal.Disputed
        entry.kind == Kind.Move && entry.maker != By.Me -> Refusal.HalfOfMove
        else -> null
    }
}

/** Why this entry can't be changed or deleted now, for a screen to say before anyone has typed anything. */
fun Phone.whyItStays(personId: Long, localUid: String): Refusal? = rowsOf(personId)[localUid]?.let { refusal(personId, it) }

// ---------------------------------------------------------------------------------------------
// One person
// ---------------------------------------------------------------------------------------------

/**
 * New entries. Each person in a split hears of their own, so a dispute touches nobody else's. [payments] is
 * what Move to your ledger wrote in the group with an entry, by the entry's uid.
 */
fun Phone.record(rows: List<Pair<Long, Row>>, around: Surroundings, payments: Map<String, String> = emptyMap()): Asked {
    rows.firstOrNull { (person, row) -> connectedTo(person) != null && !row.sendable() }?.let { return Asked.No(it.first, Refusal.TooLong) }
    return Asked.Ok(rows.fold(this) { phone, (person, row) ->
        val side = phone.connectedTo(person) ?: return@fold phone.writeHere(person, row.uid, row, around)
        val own = Own(rows = mapOf(row.uid to row), payment = payments[row.uid].orEmpty())
        phone.changing(side) { act(What.Add, listOf(row.put()), around, own) }
    })
}

fun Phone.recordAll(written: List<Written>, around: Surroundings): Asked = record(written.new(), around)

fun Phone.edit(written: List<Written>, around: Surroundings): Asked {
    val (person, before, after) = written.singleOrNull() ?: return Asked.Ok(this)
    if (before == null || after == null) return Asked.Ok(this)
    val side = connectedTo(person)
    val entry = side?.shown?.byRow(before.uid)
    val inMove = before.moveId.isNotEmpty() || (entry?.kind == Kind.Move && entry.maker != By.Me)
    if (inMove && after.amountMinor != before.amountMinor) return Asked.No(person, Refusal.HalfOfMove)
    // Only the words can be changed in half of someone else's move, and only here: they may name someone
    // that the other person wasn't told of.
    val refusal = refusal(person, before)
    val wordsOnly = entry?.kind == Kind.Move && (entry.maker != By.Me || entry.now.words != before.note) && after.amountMinor == before.amountMinor
    if (refusal != null && !(refusal == Refusal.HalfOfMove && wordsOnly)) return Asked.No(person, refusal)
    if (side == null || entry == null) return Asked.Ok(writeHere(person, before.uid, after, around))
    if (wordsOnly) return Asked.Ok(changing(side) { changeHere(entry.uid) { it.copy(note = after.note) } })
    if (!after.sendable()) return Asked.No(person, Refusal.TooLong)
    val row = after.copy(moveId = before.moveId, timestamp = if (inMove) before.timestamp else after.timestamp)
    if (row == before) return Asked.Ok(this)
    side.unsent(entry.uid)?.let { return Asked.Ok(changing(side) { rewrite(it, entry.uid, row) }) }
    val line = Line.Edit(
        entry.uid, row.amountMinor,
        // Only what changed, so that each keeps the rest as they wrote it.
        timestamp = row.timestamp.takeIf { it != before.timestamp },
        note = row.note.takeIf { it != before.note }
    )
    return Asked.Ok(changing(side) { act(What.Edit, listOf(line), around) })
}

/** It hasn't gone yet, so the other person only ever sees it as it is now. */
private fun Side.rewrite(out: Outgoing, uid: String, row: Row): Side = changing {
    val op = out.op as Op.Change
    val changed = out.copy(op = op.copy(lines = listOf(row.put(uid))), own = out.own.copy(rows = mapOf(uid to row)))
    copy(outbox = outbox.map { if (it.envelopeId == out.envelopeId) changed else it })
}

/**
 * Settle up, and "Record ₹500" under your QR. It closes what both phones count, and each phone closes
 * what only it counts along with it.
 */
fun Phone.settleUp(written: List<Written>, around: Surroundings): Asked {
    val (personId, closing) = written.new().singleOrNull() ?: return Asked.Ok(this)
    val side = connectedTo(personId) ?: return Asked.Ok(writeHere(personId, closing.uid, closing, around))
    // The QR asked for what was owed a moment ago, and that is what was paid, whatever is owed now.
    if (closing.amountMinor != -side.balanceMinor) return record(listOf(personId to closing), around)
    if (side.stage != Stage.Active) return Asked.No(personId, Refusal.Comparing)
    if (side.offered.isNotEmpty() || side.toAnswer().isNotEmpty()) return Asked.No(personId, Refusal.OffersWait)
    val sum = side.shown.sumMinor
    if (sum == 0L) return Asked.Ok(changing(side) { closingAll(shown, closing, around).let { closeHere(it.closes.keys, it.closing) } })
    val row = closing.copy(amountMinor = -sum)
    if (!row.sendable()) return Asked.No(personId, Refusal.TooLong)
    return Asked.Ok(changing(side) {
        act(What.Settle, listOf(row.put()), around, closingAll(shown, closing, around).copy(rows = mapOf(row.uid to row)))
    })
}

/** "Ask Asha to add it": an entry they declined goes out again, under the name both phones know it by. */
fun Phone.offer(personId: Long, localUid: String, around: Surroundings): Asked {
    val side = connectedTo(personId) ?: return Asked.No(personId, Refusal.Nothing)
    val row = side.alone[localUid] ?: return Asked.No(personId, Refusal.Nothing)
    if (side.stage != Stage.Active) return Asked.No(personId, Refusal.Comparing)
    if (localUid in side.offered) return Asked.No(personId, Refusal.EntryWaits)
    if (side.isClosed(localUid) || side.marks[localUid] == Mark.CountedThere) return Asked.No(personId, Refusal.Nothing)
    if (!row.sendable()) return Asked.No(personId, Refusal.TooLong)
    // Both phones may use that name for something else by now.
    val name = (side.names[localUid] ?: localUid).takeIf { it !in side.shown.entries } ?: around.newUid()
    return Asked.Ok(changing(side) {
        copy(marks = marks - localUid, names = if (name == localUid) names - localUid else names + (localUid to name))
            .act(What.Offer, listOf(row.put(name)), around, Own(rows = mapOf(name to row)))
    })
}

// ---------------------------------------------------------------------------------------------
// More than one person: moves, and whatever undoes one
// ---------------------------------------------------------------------------------------------

/**
 * A move. [words] is what each connected person gets to read about it, where that isn't what this
 * person's own history says.
 */
fun Phone.move(written: List<Written>, words: Map<Long, String>, around: Surroundings): Asked {
    val halves = written.new()
    halves.firstOrNull { (person, row) -> connectedTo(person) != null && !row.sendable(words[person] ?: row.note) }
        ?.let { return Asked.No(it.first, Refusal.TooLong) }
    return Asked.Ok(halves.fold(this) { phone, (person, row) -> phone.half(person, row, What.Move, words[person] ?: row.note, around) })
}

private fun Phone.half(personId: Long, row: Row, what: What, words: String, around: Surroundings): Phone {
    val side = connectedTo(personId) ?: return writeHere(personId, row.uid, row, around)
    // A turn that was deleted before this one can't come back any more: this one wouldn't follow from it.
    val deleted = side.deletedOf(row.moveId)
    return changing(side) {
        act(what, listOf(row.put(words = words)) + deleted.take(MAX_LINES - 1).map { it.forGood() }, around, Own(rows = mapOf(row.uid to row)))
    }
}

/** Deletes an entry, or a move with everything that came after it. */
fun Phone.delete(written: List<Written>, around: Surroundings): Asked {
    val gone = written.filter { it.after == null }.map { it.personId to it.before!! }
    gone.forEach { (person, row) -> refusal(person, row)?.let { return Asked.No(person, it) } }
    val lines = LinkedHashMap<String, MutableList<Line>>()
    val single = gone.filter { (person, row) -> isSingle(person, row, gone) }
    val here = gone.fold(unlinked(written, around).apart(single)) { phone, (person, row) ->
        val side = phone.connectedTo(person)
        val entry = side?.shown?.byRow(row.uid) ?: return@fold phone.writeHere(person, row.uid, null, around)
        val out = side.unsent(entry.uid)
        if (out != null) phone.changing(side) { without(out) }
        else phone.also { lines.getOrPut(side.channelId) { mutableListOf() } += Line.Remove(entry.uid) }
    }
    val sent = lines.entries.fold(here) { phone, (channel, theirs) ->
        theirs.chunked(MAX_LINES).fold(phone) { p, some -> p.changing(p.sides.getValue(channel)) { act(What.Delete, some, around) } }
    }
    // The other person in the move can dispute that it was deleted. This half comes back with theirs then.
    val turns = sent.turns()
    val halves = (gone - single.toSet()).filter { (person, row) -> row.moveId.isNotEmpty() && sent.sideOf(person)?.shown?.entries?.values?.any { it.turn == row.turn() } != true }
        .mapNotNull { (person, row) -> turns.goesWith(row.turn())?.let { Aside(person, row, it) } }
        // Nobody else knew of one that was deleted without the turn it goes with, so it is gone for good.
        .filter { half -> half.turn == half.row.turn() || turns.getValue(half.turn).all { (_, it) -> it.now.row == null } }
    return Asked.Ok(sent.copy(aside = sent.aside + halves.associateBy { it.row.uid }))
}

/** Where the halves of a move no longer match, the ledger deletes one of them alone. */
private fun Phone.isSingle(personId: Long, row: Row, gone: List<Pair<Long, Row>>): Boolean =
    row.moveId.isNotEmpty() && (sides.values.map { it.personId } + ledgers.keys).any { other ->
        other != personId && rowsOf(other).values.any { half -> half.turn() == row.turn() && (other to half) !in gone }
    }

/** A half that goes alone is no part of the move any more, so a dispute of that brings back nothing else. */
private fun Phone.apart(single: List<Pair<Long, Row>>): Phone = single.fold(this) { phone, (person, row) ->
    val side = phone.connectedTo(person)
    val entry = side?.shown?.byRow(row.uid) ?: return@fold phone
    phone.changing(side) { changeHere(entry.uid) { it.copy(moveId = "") } }
}

/** Takes back a move, or puts it back. */
fun Phone.takeBack(written: List<Written>, around: Surroundings): Asked {
    val turns = written.new().map { (person, row) -> Turn(person, row, halvesOf(person, row.moveId)) }
    refusal(turns)?.let { return it }
    return Asked.Ok(turns.fold(this) { phone, turn -> phone.undo(turn, around) })
}

private fun Phone.refusal(turns: List<Turn>): Asked.No? = turns.firstNotNullOfOrNull { turn ->
    if (isDisputed(turn.new.moveId)) return@firstNotNullOfOrNull Asked.No(turn.personId, Refusal.Disputed)
    turn.undoes.firstNotNullOfOrNull { row -> standsStill(turn.personId, row) }
}

/** Why [row] can't be undone by another entry now. It needn't be anyone's in particular for that. */
private fun Phone.standsStill(personId: Long, row: Row): Asked.No? {
    val side = connectedTo(personId) ?: return null
    return when {
        side.stage != Stage.Active -> Asked.No(personId, Refusal.Comparing)
        row.uid in side.offered -> Asked.No(personId, Refusal.EntryWaits)
        else -> null
    }
}

/**
 * Reverses everything of [personId]'s from [since] on, the moves in it on their other people included.
 *
 * The ordinary entries both phones count are one opposite entry. Those only this phone counts are another,
 * written here with it. Each move is taken back in a pair of entries of its own, so that it can be
 * disputed like any other.
 */
fun Phone.reverse(personId: Long, since: Long, written: List<Written>, around: Surroundings): Asked {
    val new = written.new()
    val turns = new.filter { it.second.moveId.isNotEmpty() }.map { (person, row) ->
        Turn(person, row, halvesOf(person, row.moveId).filter { it.timestamp >= since })
    }
    val undoneHere = turns.filter { it.personId == personId }.flatMap { it.undoes }.map { it.uid }.toSet()
    val ordinary = rowsOf(personId).values.filter { it.timestamp >= since && it.uid !in undoneHere }
    refusal(turns)?.let { return it }
    ordinary.firstNotNullOfOrNull { if (isDisputed(it.moveId)) Asked.No(personId, Refusal.Disputed) else standsStill(personId, it) }?.let { return it }

    val here = turns.fold(unlinked(written, around)) { phone, turn -> phone.undo(turn, around) }
    // The total can come to nothing while what both count does not, and then no entry was written to copy.
    val closing = new.firstOrNull { it.first == personId && it.second.moveId.isEmpty() }?.second
        ?: Row(around.newUid(), 0, new.firstOrNull()?.second?.timestamp ?: around.now, "Reversed")
    val side = here.connectedTo(personId)
        ?: return Asked.Ok(if (closing.amountMinor == 0L) here else here.writeHere(personId, closing.uid, closing, around))

    val closings = side.shown.entries.values.mapNotNull { it.closing?.uid }.toSet()
    val (both, alone) = ordinary.filter { it.uid !in closings }.partition { side.shown.byRow(it.uid) != null }
    val rest = alone.filter { !side.isClosed(it.uid) }
    val sum = both.sumOf { it.amountMinor }
    val left = rest.sumOf { it.amountMinor }
    if (sum == 0L) return Asked.Ok(here.changing(side) { closeHere(rest.map { it.uid }, if (left == 0L) null else closing.copy(amountMinor = -left)) })

    val row = closing.copy(amountMinor = -sum)
    if (both.size > MAX_COVERS || !row.sendable()) return Asked.No(personId, Refusal.TooLong)
    val own = Own(
        rows = mapOf(row.uid to row),
        closing = if (rest.isEmpty()) null else closing.copy(uid = around.newUid(), amountMinor = -left),
        closes = rest.associate { it.uid to it.amountMinor }
    )
    return Asked.Ok(here.changing(side) {
        act(What.Reverse, listOf(row.put()), around, own, covers = both.map { shown.byRow(it.uid)!!.uid })
    })
}

/** One person's entry in undoing a move, and the entries of theirs that it undoes. */
private class Turn(val personId: Long, val new: Row, val undoes: List<Row>)

private fun Phone.halvesOf(personId: Long, moveId: String): List<Row> =
    rowsOf(personId).values.filter { it.moveId == moveId }.sortedBy { it.timestamp }

private fun Phone.undo(turn: Turn, around: Surroundings): Phone {
    // What was kept for a turn that has been deleted can't come back once another one follows.
    val done = copy(aside = aside.filterValues { it.row.moveId != turn.new.moveId }).turnOver(turn, around)
    val side = done.sideOf(turn.personId) ?: return done
    // Where this turn says nothing to them, they still have to hear that.
    val deleted = side.deletedOf(turn.new.moveId).map { it.forGood() }
    return deleted.chunked(MAX_LINES).fold(done) { phone, some -> phone.changing(phone.sides.getValue(side.channelId)) { act(What.Delete, some, around) } }
}

/** Turns of this move that were deleted, which the other person could still say should count. */
private fun Side.deletedOf(moveId: String): List<Shared> =
    if (moveId.isEmpty()) emptyList() else shown.entries.values.filter { it.hub && it.now.row == null && moveOf(it.turn) == moveId }

/** What another turn after it makes of a deleted one: it stays deleted, or, where it counts all the same, it wasn't. */
private fun Shared.forGood(): Line = if (counting == null) Line.Remove(uid) else Line.Withdraw(uid)

private fun Phone.turnOver(turn: Turn, around: Surroundings): Phone {
    val side = connectedTo(turn.personId)
    val (both, alone) = turn.undoes.partition { side?.shown?.byRow(it.uid) != null }
    if (side == null || both.isEmpty()) return alone(turn.personId, turn.new, around)
    val what = if (halvesOf(turn.personId, turn.new.moveId).size % 2 == 1) What.TakeBack else What.PutBack
    val words = undoingWords(what, side.shown.byRow(both.last().uid)!!.version.words)
    if (alone.isEmpty()) return half(turn.personId, turn.new, what, words, around)
    // They have some of its turns and not others, so each phone undoes what it counts. What is written then
    // isn't the same on both people of the move any more, and no longer passes for one.
    val rest = -alone.sumOf { it.amountMinor }
    val shared = -both.sumOf { it.amountMinor }
    val moveId = if (rest == 0L || shared == 0L) turn.new.moveId else ""
    val sent = if (shared == 0L) this else half(turn.personId, turn.new.copy(amountMinor = shared, moveId = moveId), what, words, around)
    return if (rest == 0L) sent else sent.alone(turn.personId, turn.new.copy(uid = around.newUid(), amountMinor = rest, moveId = moveId), around)
}

/** Their phone hasn't got that half of a move, so it is this phone's alone, unless they are still to say. */
internal fun Phone.alone(personId: Long, row: Row, around: Surroundings): Phone {
    val here = writeHere(personId, row.uid, row, around)
    val side = here.connectedTo(personId)?.takeIf { row.uid !in it.offered } ?: return here
    return here.changing(side) { copy(marks = marks + (row.uid to Mark.Kept)) }
}

/**
 * What the other person reads when a move is taken back or put back: the words they already have for it.
 * This phone's own note names the third person, whom they may never have been told of.
 */
internal fun undoingWords(what: What, theirs: String): String {
    val words = theirs.removePrefix(TAKEN_BACK).removePrefix(PUT_BACK)
    return typedUpTo((if (what == What.PutBack) PUT_BACK else TAKEN_BACK) + words, MAX_NOTE_CHARS)
}

private const val TAKEN_BACK = "Taken back: "
private const val PUT_BACK = "Put back: "

// ---------------------------------------------------------------------------------------------
// Answers and disputes
// ---------------------------------------------------------------------------------------------

/** Approve, for what a comparing left over. */
fun Phone.approve(personId: Long, ids: Set<String>, around: Surroundings): Asked = answer(personId, ids, emptySet(), around)

/** Decline. A no to one of this person's own takes the offer back. */
fun Phone.decline(personId: Long, ids: Set<String>, around: Surroundings): Asked = answer(personId, emptySet(), ids, around)

private fun Phone.answer(personId: Long, yes: Set<String>, no: Set<String>, around: Surroundings): Asked {
    val side = connectedTo(personId) ?: return Asked.No(personId, Refusal.Nothing)
    if (side.stage != Stage.Active) return Asked.No(personId, Refusal.Comparing)
    return Asked.Ok(changing(side) { answer(yes, no, around) })
}

private fun Phone.about(personId: Long, uid: String, step: (Side, Shared) -> Asked): Asked {
    val side = connectedTo(personId) ?: return Asked.No(personId, Refusal.Nothing)
    if (side.stage != Stage.Active) return Asked.No(personId, Refusal.Comparing)
    return step(side, side.shown.entries[uid] ?: return Asked.No(personId, Refusal.Nothing))
}

/** Whether this line would do anything to the entry, as this phone sees it. */
private fun Side.does(what: What, line: Line): Boolean =
    shown.apply(Op.Change("", what, cursor, listOf(line)), By.Me, UNNUMBERED, Own()) != null

/** Dispute. Not [whole] is only about what was last done to the entry, and what was there before counts. */
fun Phone.dispute(personId: Long, uid: String, whole: Boolean, around: Surroundings): Asked = about(personId, uid) { side, entry ->
    val line = Line.Dispute(uid, whole)
    if (!side.does(What.Dispute, line)) Asked.No(personId, if (entry.dispute == Dispute.None) Refusal.Nothing else Refusal.Disputed)
    else Asked.Ok(changing(side) { act(What.Dispute, listOf(line), around) })
}

/** Accepts what this person had disputed, as it is now. */
fun Phone.accept(personId: Long, uid: String, around: Surroundings): Asked = about(personId, uid) { side, entry ->
    if (!side.does(What.Accept, Line.Accept(uid))) Asked.No(personId, Refusal.Nothing)
    else Asked.Ok(changing(side) { accept(entry, around) })
}

/** Puts right what the other person has disputed. They have to accept it before it counts. */
fun Phone.fix(personId: Long, uid: String, to: Row, around: Surroundings): Asked = about(personId, uid) { side, entry ->
    val row = entry.now.row
    val line = row?.let {
        Line.Edit(uid, to.amountMinor, to.timestamp.takeIf { t -> t != it.timestamp }, to.note.takeIf { note -> note != it.note })
    }
    when {
        row == null || entry.dispute == Dispute.None || entry.fixer != By.Me -> Asked.No(personId, Refusal.Nothing)
        entry.kind == Kind.Move && to.amountMinor != row.amountMinor -> Asked.No(personId, Refusal.HalfOfMove)
        !to.sendable() -> Asked.No(personId, Refusal.TooLong)
        else -> Asked.Ok(changing(side) { act(What.Edit, listOf(line!!), around) })
    }
}

/** Takes back what the other person has disputed: the entry, or the last change to it. A move goes for everyone in it. */
fun Phone.withdraw(personId: Long, uid: String, around: Surroundings): Asked = about(personId, uid) { side, entry ->
    if (!side.does(What.Withdraw, Line.Withdraw(uid))) return@about Asked.No(personId, Refusal.Nothing)
    if (!entry.hub || entry.turn.isEmpty()) return@about Asked.Ok(changing(side) { act(What.Withdraw, listOf(Line.Withdraw(uid)), around) })
    if (isDisputed(moveOf(entry.turn))) takeOut(side.channelId, entry, around) else Asked.No(personId, Refusal.Nothing)
}

/** "It's the same one": this person's own goes, as long as theirs still counts. */
fun Phone.sayTheSame(personId: Long, theirs: String, mine: String, around: Surroundings): Asked = about(personId, theirs) { side, kept ->
    val own = side.shown.entries[mine]
    when {
        own == null || kept.counting == null || kept.maker != By.Them || own.maker != By.Me || own.open || own.closing != null -> Asked.No(personId, Refusal.Nothing)
        else -> Asked.Ok(side.unsent(mine)?.let { out -> changing(side) { without(out) } }
            ?: changing(side) { act(What.Same, listOf(Line.Remove(mine)), around, covers = listOf(theirs)) })
    }
}

// ---------------------------------------------------------------------------------------------
// After a connection
// ---------------------------------------------------------------------------------------------

/**
 * What becomes of a disputed entry of someone whose connection has gone. With nobody left to settle it with,
 * it is for this ledger alone. [count] is whether the entry is to count as it was left last. Where that was
 * a delete, it is whether the entry is to count after all.
 */
fun Phone.settleHere(personId: Long, uid: String, count: Boolean, around: Surroundings): Asked {
    val side = sideOf(personId)?.takeIf { it.ended } ?: return Asked.No(personId, Refusal.Nothing)
    val entry = side.agreed.entries[uid]?.takeIf { it.open } ?: return Asked.No(personId, Refusal.Nothing)
    val asItIs = count != (entry.now.row == null)
    if (!asItIs && entry.hub && entry.turn.isNotEmpty()) return takeOut(side.channelId, entry, around)
    val settled = when {
        asItIs -> entry.copy(dispute = Dispute.None, fixed = false, held = null)
        entry.dispute == Dispute.Change -> entry.copy(now = entry.before!!, before = null, dispute = Dispute.None, fixed = false)
        else -> null
    }
    return Asked.Ok(changing(side) {
        changing { copy(agreed = agreed.copy(entries = if (settled == null) agreed.entries - uid else agreed.entries + (uid to settled))) }
    })
}

/**
 * Before someone is deleted. The connection with them ends, and what they had to say about a move goes with
 * them, so the other half of it stays as it would without one.
 */
fun Phone.letGo(personId: Long, around: Surroundings): Phone {
    val here = copy(aside = aside.filterValues { it.personId != personId }, ledgers = ledgers - personId)
    val side = here.sideOf(personId) ?: return here
    val left = side.cut(around)
    val turns = side.shown.entries.values.filter { it.hub && it.now.row != null }.map { it.turn }.toSet()
    val without = here.with(side.channelId, left.copy(rows = emptyMap(), agreed = Agreed()))
    return here.aside.values.filter { it.turn in turns }
        .fold(without) { phone, half -> phone.alone(half.personId, half.row, around).let { it.copy(aside = it.aside - half.row.uid) } }
        .remove(side.channelId, around)
}

/** Why this person's ledger can't be rewritten here alone, or null when it can. */
fun Phone.tied(personId: Long): Refusal? {
    val side = sideOf(personId)
    return when {
        side?.connected == true -> Refusal.NotWhileConnected
        side?.agreed?.entries?.isNotEmpty() == true || aside.values.any { it.personId == personId && isDisputed(it.row.moveId) } ->
            Refusal.Disputed
        else -> null
    }
}

/** Their ledger is rewritten, and what was kept for a deleted move, in case it should count after all, wouldn't fit it any more. */
fun Phone.rewritten(personId: Long): Phone = copy(aside = aside.filterValues { it.personId != personId })
