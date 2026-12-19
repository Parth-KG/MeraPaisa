package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.data.MAX_NOTE_CHARS
import com.kg.merapaisa.data.typedUpTo
import com.kg.merapaisa.sync.wire.Cover
import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.What

/*
 * What a tap turns into once somebody is connected.
 *
 * The ledger's own code has already worked out what it would write. Each function here takes that, and
 * says what of it counts at once and what has to wait for whose yes. Nothing is written by it.
 */

/** One row the ledger's own code added, changed or removed. */
data class Written(val personId: Long, val before: Row?, val after: Row?) {
    /** The half of a move whose other half is gone stopped being part of one. Only this phone knows of it. */
    val onlyUnlinked: Boolean get() = before != null && after != null && before.copy(moveId = after.moveId) == after
}

sealed interface Asked {
    /** [changes] wait for a yes now. With none, everything in [phone] counts already. */
    data class Ok(val phone: Phone, val changes: List<String> = emptyList()) : Asked

    data class No(val personId: Long, val why: Refusal) : Asked
}

private fun Phone.connectedTo(personId: Long): Side? = sideOf(personId)?.takeIf { it.connected }

private fun Phone.rowsOf(personId: Long): Map<String, Row> = sideOf(personId)?.rows ?: ledgers[personId].orEmpty()

private fun Phone.withRow(personId: Long, row: Row): Phone {
    val side = sideOf(personId) ?: return copy(ledgers = ledgers + (personId to ledgers[personId].orEmpty() + (row.uid to row)))
    return with(side.channelId, side.copy(rows = side.rows + (row.uid to row)))
}

private fun Phone.unlinked(written: List<Written>): Phone =
    written.filter { it.onlyUnlinked }.fold(this) { phone, w -> phone.withRow(w.personId, w.after!!) }

/** Why [rows] can't be touched now: something about them waits, or two phones are comparing them. */
private fun Phone.standsStill(rows: List<Pair<Long, Row>>): Asked.No? = rows.groupBy({ it.first }, { it.second }).firstNotNullOfOrNull { (person, theirs) ->
    val side = connectedTo(person)
    val held = heldRows(person)
    when {
        side != null && side.stage != Stage.Active -> Asked.No(person, Refusal.Comparing)
        theirs.any { it.uid in held } -> Asked.No(person, Refusal.EntryWaits)
        else -> null
    }
}

private fun Phone.ask(parts: List<Part>, loose: List<Loose>, around: Surroundings): Asked =
    when (val result = propose(parts, loose, around)) {
        is Proposed.Ok -> Asked.Ok(result.phone, listOf(result.id))
        is Proposed.No -> Asked.No(sides.getValue(result.channelId).personId, result.why)
    }

// ---------------------------------------------------------------------------------------------
// One person
// ---------------------------------------------------------------------------------------------

/**
 * New entries. Each person in a split is asked apart from the others, so one No undoes nobody else's.
 * [groupPayments] is what Move to your ledger writes in the group with an entry, by the entry's uid.
 */
fun Phone.record(rows: List<Pair<Long, Row>>, around: Surroundings, groupPayments: Map<String, String> = emptyMap()): Asked {
    val asked = ArrayList<String>()
    val phone = rows.fold(this) { phone, (person, row) ->
        val side = phone.connectedTo(person) ?: return@fold phone.withRow(person, row)
        val line = row.asNewLine(groupPayment = groupPayments[row.uid].orEmpty())
        when (val one = phone.ask(listOf(Part(side.channelId, What.Add, listOf(line))), emptyList(), around)) {
            is Asked.No -> return one
            is Asked.Ok -> one.phone.also { asked += one.changes }
        }
    }
    return Asked.Ok(phone, asked)
}

fun Phone.recordAll(written: List<Written>, around: Surroundings): Asked = record(written.new(), around)

private fun List<Written>.new(): List<Pair<Long, Row>> = filter { it.before == null }.map { it.personId to it.after!! }

fun Phone.edit(written: List<Written>, around: Surroundings): Asked {
    val (person, before, after) = written.singleOrNull() ?: return Asked.Ok(this)
    if (before == null || after == null) return Asked.Ok(this)
    standsStill(listOf(person to before))?.let { return it }
    val here = withRow(person, before.copy(moveId = after.moveId))
    val side = here.connectedTo(person) ?: return Asked.Ok(withRow(person, after))
    val entry = side.sharedFor(before.uid) ?: return Asked.Ok(withRow(person, after))
    // The other half is on the phone that made the move, which is how it is for a move made here too.
    val wanted = if (entry.kind == Kind.Move && !entry.hub) after.copy(amountMinor = before.amountMinor) else after
    val line = side.editLine(wanted) ?: return Asked.Ok(here)
    if (line.note == null && line.timestamp == null && wanted.amountMinor == before.amountMinor) return Asked.Ok(here)
    // What they were told about a move can be less than what this person wrote down for themselves. A new
    // note stays here then, because it may still name someone they weren't told of.
    if (entry.kind != Kind.Move || entry.note == before.note) return here.ask(listOf(Part(side.channelId, What.Edit, listOf(line))), emptyList(), around)
    if (line.timestamp == null && wanted.amountMinor == before.amountMinor) return Asked.Ok(here.withRow(person, wanted))
    return here.ask(listOf(Part(side.channelId, What.Edit, listOf(line.copy(sentNote = null)))), emptyList(), around)
}

/**
 * Settle up, and "Record ₹500" under your QR. It closes what both phones count with the other person's
 * yes, and what is only here with it.
 */
fun Phone.settleUp(written: List<Written>, around: Surroundings): Asked {
    val (personId, closing) = written.new().singleOrNull() ?: return Asked.Ok(this)
    val side = connectedTo(personId) ?: return Asked.Ok(withRow(personId, closing))
    // The QR asked for what was owed a moment ago, and that is what was paid, whatever is owed now.
    if (closing.amountMinor != -side.balanceMinor) return record(listOf(personId to closing), around)
    if (side.stage != Stage.Active) return Asked.No(personId, Refusal.Comparing)
    side.settlePart(closing)?.let { return ask(listOf(it), emptyList(), around) }
    val open = side.changes.values.filter { it.open }
    return when {
        open.any { it.what == What.Settle } -> Asked.No(personId, Refusal.SettleUpWaits)
        open.any { it.what == What.Offer } -> Asked.No(personId, Refusal.OffersWait)
        heldRows(personId).isNotEmpty() -> Asked.No(personId, Refusal.EntryWaits)
        else -> Asked.Ok(with(side.channelId, side.closeAllAlone(closing)))
    }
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
    val (asks, rest) = halves.partition { (person, _) -> connectedTo(person) != null }
    if (asks.isEmpty()) return Asked.Ok(rest.fold(this) { phone, (person, row) -> phone.withRow(person, row) })
    return ask(
        asks.map { (person, row) ->
            Part(connectedTo(person)!!.channelId, What.Move, listOf(row.asNewLine(sentNote = words[person] ?: row.note)))
        },
        rest.map { (person, row) -> Loose(person, row.asNewLine()) },
        around
    )
}

/** Deletes an entry, or a move with everything that came after it. */
fun Phone.delete(written: List<Written>, around: Surroundings): Asked {
    val gone = written.filter { it.after == null }.mapNotNull { w -> w.before?.let { w.personId to it } }
    standsStill(gone)?.let { return it }
    val here = unlinked(written)
    val (parts, loose) = here.removing(gone)
    if (parts.isEmpty()) return Asked.Ok(loose.fold(here) { phone, l -> phone.writeAlone(l.personId, l.line) })
    return here.ask(parts, loose, around)
}

/** What deleting [rows] asks of whom. The rest needs nobody's yes, and waits with it. */
private fun Phone.removing(rows: List<Pair<Long, Row>>): Pair<List<Part>, List<Loose>> {
    val loose = ArrayList<Loose>()
    val parts = rows.groupBy({ it.first }, { it.second }).mapNotNull { (person, theirs) ->
        val side = connectedTo(person)
        val lines = theirs.mapNotNull { row ->
            side?.removeLine(row.uid) ?: null.also { loose += Loose(person, ChangeLine(row.uid, remove = true)) }
        }
        if (lines.isEmpty()) null else Part(side!!.channelId, What.Delete, lines)
    }
    return parts to loose
}

/** Takes back a move, or puts it back. */
fun Phone.takeBack(written: List<Written>, around: Surroundings): Asked {
    val turns = written.new().map { (person, row) -> Turn(person, row, halvesOf(person, row.moveId)) }
    if (turns.isEmpty()) return Asked.Ok(this)
    standsStill(turns.flatMap { t -> t.undoes.map { t.personId to it } })?.let { return it }
    val undone = turns.map { undo(it, around) }
    val parts = undone.filter { it.line != null }.map { Part(it.channelId, it.what, listOf(it.line!!), it.covers) }
    val loose = undone.flatMap { it.loose }
    if (parts.isEmpty()) return Asked.Ok(loose.fold(this) { phone, l -> phone.writeAlone(l.personId, l.line) })
    return ask(parts, loose, around)
}

/**
 * Reverses everything of [personId]'s from [since] on, with one Yes or No for all of it, the moves in
 * it on their other people included.
 *
 * The ordinary entries both phones count are one opposite entry, for the other person to approve. Those
 * only this phone counts are another, written here with the same yes. Each move keeps a line of its own.
 */
fun Phone.reverse(personId: Long, since: Long, written: List<Written>, around: Surroundings): Asked {
    val new = written.new()
    val turns = new.filter { it.second.moveId.isNotEmpty() }.map { (person, row) ->
        Turn(person, row, halvesOf(person, row.moveId).filter { it.timestamp >= since })
    }
    val undoneHere = turns.filter { it.personId == personId }.flatMap { it.undoes }.map { it.uid }.toSet()
    val ordinary = rowsOf(personId).values.filter { it.timestamp >= since && it.uid !in undoneHere }
    standsStill(ordinary.map { personId to it } + turns.flatMap { t -> t.undoes.map { t.personId to it } })?.let { return it }

    val here = unlinked(written)
    val side = here.connectedTo(personId)
    // The total can come to nothing while what both count does not, and then no entry was written to copy.
    val closing = new.firstOrNull { it.first == personId && it.second.moveId.isEmpty() }?.second
        ?: Row(around.newUid(), 0, new.firstOrNull()?.second?.timestamp ?: around.now, "Reversed")
    val (both, alone) = ordinary.partition { side?.sharedFor(it.uid) != null }
    val rest = alone.filter { side?.marks?.get(it.uid) != Mark.Closed }
    val bothMinor = both.sumOf { it.amountMinor }
    val restMinor = rest.sumOf { it.amountMinor }

    val undone = turns.map { here.undo(it, around) }
    val loose = undone.flatMap { it.loose }
    val ownTurns = undone.filter { it.personId == personId && it.line != null }
    val lines = listOfNotNull(if (bothMinor == 0L) null else closing.copy(amountMinor = -bothMinor).asNewLine()) + ownTurns.map { it.line!! }
    val others = undone.filter { it.personId != personId && it.line != null }.groupBy { it.channelId }.map { (channel, theirs) ->
        Part(channel, theirs.map { it.what }.distinct().singleOrNull() ?: What.TakeBack, theirs.map { it.line!! }, theirs.flatMap { it.covers })
    }
    val held = rest.map { Cover(it.uid, 0) }
    // This phone's own part. Beside an entry both count it has to have a name of its own.
    val own = closing.copy(uid = if (bothMinor == 0L) closing.uid else around.newUid(), amountMinor = -restMinor)
    val mine = if (side == null || lines.isEmpty()) null else Part(
        channelId = side.channelId,
        what = What.Reverse,
        lines = lines,
        covers = both.map { side.sharedFor(it.uid)!! }.map { Cover(it.uid, it.version) } + ownTurns.flatMap { it.covers } + held,
        closing = if (rest.isEmpty()) null else own.asNewLine()
    )

    if (mine != null) return here.ask(listOf(mine) + others, loose, around)
    if (others.isNotEmpty()) {
        // Nothing for this person to approve, and it still waits for the others, held where it is.
        val waits = if (restMinor == 0L) loose else loose + Loose(personId, own.asNewLine())
        return here.ask(listOf(others[0].copy(covers = others[0].covers + held)) + others.drop(1), waits, around)
    }
    val closed = when {
        side != null -> here.with(side.channelId, side.closeAlone(rest, own))
        restMinor != 0L -> here.withRow(personId, own)
        else -> here
    }
    return Asked.Ok(loose.fold(closed) { phone, l -> phone.writeAlone(l.personId, l.line) })
}

/** One person's entry in undoing a move, and the entries of theirs that it undoes. */
private class Turn(val personId: Long, val new: Row, val undoes: List<Row>)

private class Undone(
    val personId: Long,
    val channelId: String,
    val what: What,
    /** For the other person to approve, or null when their phone never had any of it. */
    val line: ChangeLine?,
    val covers: List<Cover>,
    val loose: List<Loose>
)

private fun Phone.halvesOf(personId: Long, moveId: String): List<Row> =
    rowsOf(personId).values.filter { it.moveId == moveId }.sortedBy { it.timestamp }

private fun Phone.undo(turn: Turn, around: Surroundings): Undone {
    val side = connectedTo(turn.personId)
    val what = if (halvesOf(turn.personId, turn.new.moveId).size % 2 == 1) What.TakeBack else What.PutBack
    val (both, alone) = turn.undoes.partition { side?.sharedFor(it.uid) != null }
    if (side == null || both.isEmpty()) {
        return Undone(turn.personId, "", what, null, emptyList(), listOf(Loose(turn.personId, turn.new.asNewLine())))
    }
    val covers = both.map { side.sharedFor(it.uid)!! }.map { Cover(it.uid, it.version) }
    val words = undoingWords(what, side.sharedFor(both.first().uid)!!.note)
    if (alone.isEmpty()) return Undone(turn.personId, side.channelId, what, turn.new.asNewLine(sentNote = words), covers, emptyList())
    // They have some of its turns and not others, so each phone undoes what it counts. What is written then
    // isn't the same on both people of the move any more, and no longer passes for one.
    val rest = -alone.sumOf { it.amountMinor }
    val line = turn.new.copy(amountMinor = -both.sumOf { it.amountMinor }, moveId = if (rest == 0L) turn.new.moveId else "")
    return Undone(
        turn.personId, side.channelId, what,
        line = if (line.amountMinor == 0L) null else line.asNewLine(sentNote = words),
        covers = covers,
        loose = if (rest == 0L) emptyList()
        else listOf(Loose(turn.personId, turn.new.copy(uid = around.newUid(), amountMinor = rest, moveId = if (line.amountMinor == 0L) turn.new.moveId else "").asNewLine()))
    )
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
// Answering
// ---------------------------------------------------------------------------------------------

/**
 * Approve. When the other person asks to delete their half of a move this phone made, the people with the
 * other halves have to agree as well, and they are asked by the same tap.
 */
fun Phone.approve(personId: Long, ids: Set<String>, around: Surroundings): Asked {
    val side = connectedTo(personId) ?: return Asked.Ok(this)
    val (moves, plain) = side.toAnswer().filter { it.id in ids }.partition { it.decider == Decider.Me }
    val phone = answer(side.channelId, plain.map { it.id }.toSet(), emptySet(), around)
    return moves.fold(Asked.Ok(phone)) { done, change ->
        // Only a delete can be followed to the other half. Anything else about a move is for the phone that made it.
        if (change.lines.any { !it.remove }) return Asked.No(personId, Refusal.Nothing)
        val rows = change.lines.mapNotNull { line -> side.entries[line.uid]?.let { side.rows[it.localUid] } }
        val halves = rows.filter { it.moveId.isNotEmpty() }.flatMap { done.phone.otherHalf(personId, it) }
        done.phone.standsStill(halves)?.let { return it }
        val (parts, loose) = done.phone.removing(halves)
        when (val asked = done.phone.approveAndAsk(side.channelId, change.id, parts, loose, around)) {
            is Proposed.Ok -> Asked.Ok(asked.phone)
            is Proposed.No -> return Asked.No(done.phone.sides.getValue(asked.channelId).personId, asked.why)
        }
    }
}

/** The same instant of the same move, on the other person in it. */
private fun Phone.otherHalf(personId: Long, row: Row): List<Pair<Long, Row>> =
    (sides.values.map { it.personId } + ledgers.keys).distinct().filter { it != personId }
        .flatMap { other -> rowsOf(other).values.filter { it.moveId == row.moveId && it.timestamp == row.timestamp }.map { other to it } }

/** Takes back something waiting, whoever it is with. */
fun Phone.withdraw(ids: Set<String>, around: Surroundings): Phone = ids.fold(this) { phone, id ->
    val side = phone.sides.values.firstOrNull { it.changes[id]?.open == true } ?: return@fold phone
    phone.withdraw(side.channelId, id, around)
}

/**
 * Before someone is deleted. A connection with them ends, and whatever waits with a half of it on them
 * is taken back, because only the other half would be left to land.
 */
fun Phone.letGo(personId: Long, around: Surroundings): Phone {
    val waiting = loose.filter { (_, lines) -> lines.any { it.personId == personId } }.keys
    val phone = withdraw(waiting, around)
    val side = phone.sideOf(personId) ?: return phone
    // Their yes to a move can be on its way already, and with them gone it would land on the other person alone.
    return phone.copy(loose = phone.loose - side.changes.keys).remove(side.channelId, around)
}

/** Whether something of this person's is for someone else to agree to, so it can't be rewritten here alone. */
fun Phone.isTiedTo(personId: Long): Boolean = connectedTo(personId) != null || loose.values.flatten().any { it.personId == personId }

/** People whose part of a group is on its way to the ledger, by what each would write in the group. */
fun Phone.waitingGroupPayments(): List<Pair<Long, String>> = sides.values.flatMap { side ->
    side.changes.values.filter { it.open }.flatMap { it.lines }.filter { it.groupPayment.isNotEmpty() }.map { side.personId to it.groupPayment }
}
