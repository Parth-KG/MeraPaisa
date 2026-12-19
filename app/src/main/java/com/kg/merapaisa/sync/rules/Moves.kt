package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.sync.wire.Line
import com.kg.merapaisa.sync.wire.MAX_LINES
import com.kg.merapaisa.sync.wire.Op
import com.kg.merapaisa.sync.wire.What

/** Applies a message to the connection it came on, and then to any move it has something to say about. */
fun Phone.receive(channelId: String, seq: Long, arrived: Arrived, around: Surroundings): Phone {
    val side = sides[channelId] ?: return this
    val out = aside.values.filter { it.personId == side.personId }.associate { it.row.uid to it.row }
    val next = side.receive(seq, arrived, out, around).matchIfReady(around)
    // A comparing says nothing of what was deleted before it.
    val compared = side.stage == Stage.Matching && next.stage == Stage.Active
    val here = if (compared) keeping(side, next) else this
    return here.with(channelId, next).let { if (compared) it.goneAfter(side, next, around) else it }.settleMoves(around)
}

/**
 * They had said that a move shouldn't have been deleted, and accepted it just before the two were compared.
 * Their half is gone with that, and nobody else is left to say so about the rest.
 */
private fun Phone.goneAfter(before: Side, after: Side, around: Surroundings): Phone {
    val accepted = before.shown.entries.values.filter { it.hub && it.now.row == null && it.counting != null && it.localUid !in after.rows }.map { it.turn }.toSet()
    if (accepted.isEmpty()) return this
    return looseHalves(accepted - turns().keys).values.flatten().fold(this) { phone, (person, row) -> phone.writeHere(person, row.uid, null, around) }
}

/**
 * What the relay said of a connection, once everything it handed over has been applied. [last] is its
 * highest number, and [closed] that the other phone is gone, perhaps without a word.
 */
fun Phone.caughtUp(channelId: String, last: Long, closed: Boolean, around: Surroundings): Phone {
    val side = sides[channelId] ?: return this
    if (side.newer) return this
    val told = if (last > side.cursor) side.missed(last, around) else side
    return with(channelId, if (closed && !told.ended) told.end(Stage.PeerLeft, around) else told).settleMoves(around)
}

/** Remove connection. From here on this person's ledger is nobody else's again. */
fun Phone.remove(channelId: String, around: Surroundings): Phone {
    val side = sides[channelId] ?: return this
    if (side.ended || side.leaving) return this
    // What was recorded before it goes first. What the two were comparing needs no answer any more.
    return with(channelId, side.send(Op.Leave, around, urgent = true)).settleMoves(around)
}

internal fun Phone.with(channelId: String, side: Side): Phone = copy(sides = sides + (channelId to side))

/**
 * Sees to it that a move counts for everyone in it, or for nobody.
 *
 * The phone that made the move is the only one that knows everyone in it. When one of them disputes it,
 * this phone tells the others that it doesn't count, and tells them again when it does. Someone whose
 * phone hasn't got their half has it taken out of the ledger here, and put back the same way.
 */
fun Phone.settleMoves(around: Surroundings): Phone {
    val turns = turns()
    if (turns.isEmpty() && aside.isEmpty() && sides.values.none { it.ended }) return this
    // What was taken out went with the move, when that was taken back for good. Or they have it now as well.
    var phone = copy(aside = aside.filter { (turn, out) -> turns[turn]?.none { (_, half) -> half.localUid == out.row.uid } == true })
    val loose = phone.looseHalves(turns.keys)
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
        val out = phone.aside[turn]
        if (wanted && out != null) {
            phone = phone.alone(out.personId, out.row, around).let { it.copy(aside = it.aside - turn) }
        } else if (!wanted) loose[turn]?.forEach { (person, row) ->
            phone = phone.writeHere(person, row.uid, null, around).let { it.copy(aside = it.aside + (turn to Aside(person, row))) }
        }
    }
    // After a connection is gone, only what is still disputed has to be remembered.
    val settled = phone.sides.values.filter { it.ended }.fold(phone) { p, side ->
        val open = side.onlyOpen()
        if (open === side) p else p.keeping(side, open).with(side.channelId, open)
    }
    if (settled.aside.isEmpty()) return settled
    val left = settled.turns().keys
    return settled.copy(aside = settled.aside.filterKeys { it in left })
}

/**
 * Keeps half of a deleted move that this connection lets go of, for as long as someone else in the move can
 * say that it shouldn't have been deleted.
 */
private fun Phone.keeping(side: Side, after: Side): Phone {
    val lost = side.shown.entries.values
        .filter { it.hub && it.turn.isNotEmpty() && it.now.row == null && it.uid !in after.shown.entries && (it.counting == null || it.localUid !in after.rows) }
        .mapNotNull { half -> half.before?.row?.let { half.turn to Aside(side.personId, it) } }
        .filter { (turn, _) -> sides.values.any { other -> other !== side && other.shown.entries.values.any { it.hub && it.turn == turn } } }
    return if (lost.isEmpty()) this else copy(aside = aside + lost)
}

/** The halves both phones have of every move made here, by its turn and with the connection each is on. */
private fun Phone.turns(): Map<String, List<Pair<String, Shared>>> {
    val turns = LinkedHashMap<String, MutableList<Pair<String, Shared>>>()
    sides.values.forEach { side ->
        side.shown.entries.values.forEach { if (it.hub && it.turn.isNotEmpty()) turns.getOrPut(it.turn) { mutableListOf() } += side.channelId to it }
    }
    return turns
}

/**
 * Which turns of one move count. While one is disputed, neither does what came after it in that move: it
 * would undo something that doesn't count. A disputed delete brings back what went with it.
 */
private fun counting(move: List<String>, turns: Map<String, List<Pair<String, Shared>>>): List<String> {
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
        side.connected && side.stage == Stage.Matching && (aside.any { (turn, half) -> half.personId == side.personId && moveOf(turn) == move } || turns.values.any { halves -> halves.any { it.first == side.channelId } })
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
    if (entry.now.row == null) return Asked.Ok(without)
    // Nor is anyone still asked to add their half of it.
    return Asked.Ok(sides.values.filter { it.connected }.fold(without) { phone, side ->
        val offers = side.shown.offers.values.filter { it.open && it.mine && it.row.moveId == move && it.row.timestamp >= timeOf(entry.turn) }.map { it.id }.toSet()
        if (offers.isEmpty()) phone else phone.with(side.channelId, phone.sides.getValue(side.channelId).answer(emptySet(), offers, around))
    })
}

/** Halves that are only in this phone's own ledger, by the turn they are part of. */
private fun Phone.looseHalves(turns: Set<String>): Map<String, List<Pair<Long, Row>>> {
    val rows = ledgers.flatMap { (person, rows) -> rows.values.map { person to it } } +
        sides.values.flatMap { side -> if (turns.isEmpty()) emptyList() else side.alone.values.map { side.personId to it } }
    return rows.filter { (_, row) -> row.moveId.isNotEmpty() && row.turn() in turns }.groupBy { it.second.turn() }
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
