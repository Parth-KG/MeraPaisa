package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.Line
import com.kg.merapaisa.sync.wire.MAX_LINES
import com.kg.merapaisa.sync.wire.Op
import com.kg.merapaisa.sync.wire.Standing
import com.kg.merapaisa.sync.wire.What

/** Applies a message to the connection it came on, and then to any move it has something to say about. */
fun Phone.receive(channelId: String, seq: Long, arrived: Arrived, around: Surroundings): Phone {
    val side = sides[channelId] ?: return this
    val next = side.receive(seq, arrived, outOf(side.personId), around).matchIfReady(around)
    // A comparing says nothing of what was deleted before it.
    val compared = side.stage == Stage.Matching && next.stage == Stage.Active
    val here = if (compared) keeping(side, next) else this
    return here.with(channelId, next).let { if (compared) it.goneAfter(side, next, turns(), around).deletedSince(side, around) else it }.settleMoves(around)
}

private fun Phone.outOf(personId: Long): Out {
    val theirs = aside.values.filter { it.personId == personId }.ifEmpty { return Out() }
    val turns = turns()
    return Out(
        rows = theirs.associate { it.row.uid to it.row },
        held = theirs.filter { half -> turns[half.turn]?.any { (_, it) -> it.now.row != null } == true }.map { it.row.uid }.toSet()
    )
}

/**
 * They had said that a move shouldn't have been deleted, and accepted it just before the two were compared.
 * Their half is gone with that, and nobody else is left to say so about the rest. What was added for both
 * since has a turn of its own, and stays with the other half of that.
 */
private fun Phone.goneAfter(before: Side, after: Side, were: Turns, around: Surroundings): Phone {
    val accepted = before.shown.entries.values
        .filter { it.hub && it.now.row == null && it.counting != null && (it.localUid !in after.rows || it.localUid in after.alone) }.map { it.turn }.toSet()
    if (accepted.isEmpty()) return this
    val now = turns()
    val gone = looseHalves(were).filterKeys { it in accepted && it !in now }.values.flatten().filter { (_, row) -> row.turn() !in now }
    return gone.fold(this) { phone, (person, row) -> phone.writeHere(person, row.uid, null, around) }
}

/**
 * Both had their half of a move when the histories went out, and it has been deleted here since: whoever said
 * that it shouldn't be has accepted it. So the one who was being compared, and hadn't heard of it, is told.
 */
private fun Phone.deletedSince(before: Side, around: Surroundings): Phone {
    val id = before.channelId
    val counted = before.ownHistory?.run { localUids.filterIndexed { i, _ -> entries[i].standing == Standing.Counts } }.orEmpty().toSet() - before.rows.keys
    if (counted.isEmpty()) return this
    val others = copy(sides = sides - id).turns()
    val gone = sides.getValue(id).shown.entries.values.filter { half ->
        half.hub && half.dispute == Dispute.None && half.now.row != null && half.localUid in counted &&
            others.goesWith(half.turn)?.let { others.getValue(it) }.orEmpty().none { (_, other) -> other.open || other.counting != null }
    }
    return gone.map { Line.Remove(it.uid) }.chunked(MAX_LINES)
        .fold(this) { phone, some -> phone.with(id, phone.sides.getValue(id).act(What.Delete, some, around)) }
}

/**
 * What the relay said of a connection, once everything it handed over has been applied. [last] is its
 * highest number, and [closed] that the other phone is gone, perhaps without a word.
 */
fun Phone.caughtUp(channelId: String, last: Long, closed: Boolean, around: Surroundings): Phone {
    val side = sides[channelId] ?: return this
    if (side.newer) return this
    val told = with(channelId, if (last > side.cursor) side.missed(last, around) else side)
    return if (closed) told.ended(channelId, Stage.Gone, around) else told.settleMoves(around)
}

/** A connection that is over without this person having removed it. One that had ended before stays as it was. */
fun Phone.ended(channelId: String, stage: Stage, around: Surroundings): Phone {
    val side = sides[channelId] ?: return this
    return (if (side.ended) this else with(channelId, side.end(stage, around))).settleMoves(around)
}

/** Remove connection. From here on this person's ledger is nobody else's again. */
fun Phone.remove(channelId: String, around: Surroundings): Phone {
    val side = sides[channelId] ?: return this
    if (side.ended || side.leaving) return this
    // What was recorded before it goes first. What the two were comparing needs no answer any more.
    return with(channelId, side.send(Op.Leave, around, urgent = true)).settleMoves(around)
}

/** Everything that is out of this ledger while it is disputed, with whose it is. */
fun Phone.outside(): List<Pair<Long, Row>> =
    sides.values.flatMap { side -> side.outside.values.map { side.personId to it } } + heldAside().map { it.personId to it.row }

/** How many entries that is. What only closes another one here is part of it. */
fun Phone.disputedCount(): Int = sides.values.sumOf { side -> side.shown.entries.values.count { it.isOutside } } + heldAside().size

/** Halves of disputed moves. Those of deleted ones are kept too, and belong to nobody's ledger any more. */
private fun Phone.heldAside(): List<Aside> {
    val turns = turns()
    return aside.values.filter { half -> turns[half.turn]?.any { (_, it) -> it.now.row != null } == true }
}

/**
 * A file has added to this ledger, which was as in [before] and still has all of that. A turn of a move that a
 * connection still knows of was deleted, so what the file brings of it is an entry like any other.
 */
fun Phone.added(before: Phone, around: Surroundings): Phone {
    val known = before.turns().keys.map { moveOf(it) }.toSet()
    val outside = before.outside().map { (person, row) -> person to row.uid }.toSet()
    fun Row.alone() = if (moveId.isEmpty() || moveId !in known) this else copy(moveId = "", kind = Kind.Plain)
    val with = copy(
        ledgers = ledgers.mapValues { (person, rows) ->
            val had = before.ledgers[person].orEmpty()
            had + (rows - had.keys).values.filter { person to it.uid !in outside }
                .map { row -> row.alone().let { if (before.aside[it.uid]?.personId == person) it.copy(uid = around.newUid()) else it } }.associateBy { it.uid }
        },
        sides = sides.mapValues { (id, side) ->
            val had = before.sides.getValue(id).rows
            side.copy(rows = had).added((side.rows - had.keys).values.map { it.alone() }, around)
        }
    )
    return with.settleMoves(around)
}

internal fun Phone.with(channelId: String, side: Side): Phone = copy(sides = sides + (channelId to side))

/**
 * Sees to it that a move counts for everyone in it, or for nobody.
 *
 * The phone that made the move is the only one that knows everyone in it. When one of them disputes it,
 * this phone tells the others that it doesn't count, and tells them again when it does. Someone whose
 * phone hasn't got their half has it taken out of the ledger here, and put back the same way. A turn that
 * nobody else has stands or falls with the one before it, which it undoes.
 */
fun Phone.settleMoves(around: Surroundings): Phone {
    val turns = turns()
    if (turns.isEmpty() && aside.isEmpty() && sides.values.none { it.ended }) return this
    // What was taken out went with the move, when that was taken back for good. Or they have it now as well.
    val kept = aside.filterValues { out -> out.turn in turns && sideOf(out.personId)?.shown?.entries?.values?.any { it.localUid == out.row.uid } != true }
    // Someone can have got the turn it belongs to since, or the one before it.
    var phone = copy(aside = kept.mapValues { (_, out) -> out.copy(turn = turns.goesWith(out.row.turn()) ?: out.turn) })
    val loose = phone.looseHalves(turns)
    val out = phone.aside.values.groupBy { turns.goesWith(it.row.turn()) }
    val counting = turns.keys.groupBy { moveOf(it) }.values.flatMap { counting(it, turns) }.toSet()
    val disputed = turns.filterValues { halves -> halves.any { (_, half) -> half.dispute != Dispute.None } }.keys.map { moveOf(it) }.toSet()
    for ((turn, halves) in turns) {
        val wanted = turn in counting
        for ((channelId, half) in halves) {
            val on = phone.sides.getValue(channelId)
            // Nobody disputes the delete of this turn any more, and it counts: the others have it as new since
            // a comparing. So it wasn't deleted after all, for anyone.
            val stands = wanted && half.now.row == null && moveOf(turn) !in disputed && on.connected && on.stage == Stage.Active
            if (stands) phone = phone.with(channelId, on.act(What.Withdraw, listOf(Line.Withdraw(half.uid)), around))
            else if ((half.counting != null) != wanted) phone = phone.with(channelId, on.count(half.uid, wanted, around))
        }
        if (wanted) out[turn]?.forEach { (person, row) ->
            phone = phone.alone(person, row, around).let { it.copy(aside = it.aside - row.uid) }
        } else loose[turn]?.forEach { (person, row) ->
            phone = phone.writeHere(person, row.uid, null, around).let { it.copy(aside = it.aside + (row.uid to Aside(person, row, turn))) }
        }
    }
    // After a connection is gone, only what is still disputed has to be remembered.
    val settled = phone.sides.values.filter { it.ended }.fold(phone) { p, side ->
        val open = side.onlyOpen()
        if (open === side) p else p.keeping(side, open).with(side.channelId, open)
    }
    if (settled.aside.isEmpty()) return settled
    val left = settled.turns().keys
    return settled.copy(aside = settled.aside.filterValues { it.turn in left })
}

/**
 * Keeps half of a deleted move that this connection lets go of, for as long as someone else in the move can
 * say that it shouldn't have been deleted.
 */
private fun Phone.keeping(side: Side, after: Side): Phone {
    val lost = side.shown.entries.values
        .filter { it.hub && it.turn.isNotEmpty() && it.now.row == null && it.uid !in after.shown.entries && (it.counting == null || it.localUid !in after.rows) }
        .mapNotNull { half -> half.before?.row?.let { Aside(side.personId, it, half.turn) } }
        .filter { lost -> sides.values.any { other -> other !== side && other.shown.entries.values.any { it.hub && it.turn == lost.turn } } }
    return if (lost.isEmpty()) this else copy(aside = aside + lost.associateBy { it.row.uid })
}

/** The halves both phones have of every move made here, by its turn and with the connection each is on. */
private typealias Turns = Map<String, List<Pair<String, Shared>>>

internal fun Phone.turns(): Turns {
    val turns = LinkedHashMap<String, MutableList<Pair<String, Shared>>>()
    sides.values.forEach { side ->
        side.shown.entries.values.forEach { if (it.hub && it.turn.isNotEmpty()) turns.getOrPut(it.turn) { mutableListOf() } += side.channelId to it }
    }
    return turns
}

/**
 * The turn that [turn] stands or falls with: itself, or where no other phone has it, the last one before it
 * that one does. Null where it stands for itself. One that can't come back any more has nothing after it.
 */
internal fun Turns.goesWith(turn: String): String? =
    if (turn in this) turn else keys.filter { other ->
        moveOf(other) == moveOf(turn) && timeOf(other) < timeOf(turn) && getValue(other).any { (_, half) -> !half.final }
    }.maxByOrNull { timeOf(it) }

/**
 * Which turns of one move count. While one is disputed, neither does what came after it in that move: it
 * would undo something that doesn't count. A disputed delete brings back what went with it.
 */
private fun counting(move: List<String>, turns: Turns): List<String> {
    val halves = move.flatMap { turn -> turns.getValue(turn).map { (channel, half) -> Triple(timeOf(turn), channel, half) } }
    val until = halves.filter { it.third.dispute == Dispute.Entry }.minOfOrNull { it.first } ?: Long.MAX_VALUE
    val back = halves.filter { it.third.dispute == Dispute.Change }.maxOfOrNull { (_, channel, half) -> halves.deletedWith(channel, half) } ?: Long.MIN_VALUE
    return move.filter { turn -> timeOf(turn).let { it < until && (it <= back || turns.getValue(turn).any { (_, half) -> half.now.row != null }) } }
}

/** Until which turn the delete of [half] reached. Deleting one takes what came after it in the move along. */
private fun List<Triple<Long, String, Shared>>.deletedWith(channel: String, half: Shared): Long =
    filter { (_, other, it) -> other == channel && it.now.row == null && it.now.seq == half.now.seq }.maxOf { it.first }

/**
 * Takes back a turn of a move that is disputed, for everyone in it: that turn with all that came after it
 * in the move, or the delete of it with all that this delete took along.
 */
internal fun Phone.takeOut(channelId: String, entry: Shared, around: Surroundings): Asked {
    val move = moveOf(entry.turn)
    val turns = turns().filterKeys { moveOf(it) == move }
    // What they are comparing has the other half in it, and one phone can't take it out of that.
    sides.values.firstOrNull { side ->
        side.connected && side.stage == Stage.Matching && (aside.values.any { half -> half.personId == side.personId && half.row.moveId == move } || turns.values.any { halves -> halves.any { it.first == side.channelId } })
    }?.let { return Asked.No(it.personId, Refusal.Comparing) }
    val halves = turns.flatMap { (turn, halves) -> halves.map { (channel, half) -> Triple(timeOf(turn), channel, half) } }
    val lines: List<Pair<String, Line>> = if (entry.now.row == null) {
        val until = halves.deletedWith(channelId, entry)
        halves.filter { it.first <= until && it.third.now.row == null }.map { it.second to Line.Withdraw(it.third.uid) }
    } else halves.filter { it.first >= timeOf(entry.turn) }.map { (_, channel, half) ->
        channel to if (half.now.row == null) Line.Remove(half.uid) else Line.Withdraw(half.uid)
    }
    val without = lines.groupBy({ it.first }, { it.second }).entries.fold(this) { phone, (channel, theirs) ->
        theirs.chunked(MAX_LINES).fold(phone) { p, some -> p.with(channel, p.sides.getValue(channel).act(What.Withdraw, some, around)) }
    }
    return Asked.Ok(without)
}

/** Halves that are only in this phone's own ledger, by the turn they go with. */
private fun Phone.looseHalves(turns: Turns): Map<String, List<Pair<Long, Row>>> {
    if (turns.isEmpty()) return emptyMap()
    val moves = turns.keys.map { moveOf(it) }.toSet()
    val rows = ledgers.flatMap { (person, rows) -> rows.values.map { person to it } } +
        sides.values.flatMap { side -> side.alone.values.map { side.personId to it } }
    // A half whose other half is gone stands for itself, as it does in the ledger. It went alone, or it was made
    // something else of, and nothing that becomes of the move reaches it any more.
    val paired = (rows.map { it.second } + aside.values.map { it.row }).filter { it.moveId in moves }
        .groupingBy { it.turn() }.eachCount().filterValues { it > 1 }.keys
    val loose = LinkedHashMap<String, MutableList<Pair<Long, Row>>>()
    rows.filter { (_, row) -> row.moveId in moves && (row.turn() in turns || row.turn() in paired) }
        .forEach { half -> turns.goesWith(half.second.turn())?.let { loose.getOrPut(it) { mutableListOf() } += half } }
    return loose
}

private fun Side.count(uid: String, counts: Boolean, around: Surroundings): Side {
    // Something like it that hasn't gone yet is out of date now, unless what was done after it goes by it.
    val since = outbox.indexOfLast { it.mentions(uid) && (it.op as Op.Change).what != What.Count }
    val here = changing {
        copy(outbox = outbox.filterIndexed { i, out -> i < since || out.number > 0 || !(out.mentions(uid) && (out.op as Op.Change).what == What.Count) })
    }
    val half = here.shown.entries[uid] ?: return here
    return if ((half.counting != null) == counts) here else here.act(What.Count, listOf(Line.Count(uid, counts)), around)
}

/** Lets go of what is settled. Its rows stay in the ledger, as they would without a connection. */
internal fun Side.onlyOpen(): Side {
    val (open, settled) = agreed.entries.values.partition { it.open || it.broughtBack }
    if (settled.isEmpty()) return this
    val closed = settled.filter { it.counting != null }.flatMap { it.closes.keys + listOfNotNull(it.closing?.uid) }.filter { it in rows }
    return copy(agreed = agreed.copy(entries = open.associateBy { it.uid }), marks = marks + closed.associateWith { Mark.Closed })
}
