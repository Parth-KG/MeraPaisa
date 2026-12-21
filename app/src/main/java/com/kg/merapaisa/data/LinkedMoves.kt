package com.kg.merapaisa.data

/**
 * The two halves of a move, and what undoing one of them does to the other (v3.9.1).
 *
 * A move writes one entry on each of two people. Undoing only one of them leaves the total between
 * you and everyone off by the moved amount, so both carry one [Transaction.moveId], and so does every
 * entry that later takes the move back or puts it back. Everything here is plain arithmetic over
 * rows: the history's confirms show it, and `PersonDao` works it out again inside the transaction that
 * writes it.
 */

/** One event of a move, the same instant on both people: the move, a take-back or a put-back. */
data class MovePair(val giver: Transaction, val receiver: Transaction) {
    val timestamp: Long get() = giver.timestamp

    fun of(personId: Long): Transaction = if (giver.personId == personId) giver else receiver
}

/** A move with both halves in the ledger. [pairs] runs oldest first, and the first is the move itself. */
data class LinkedMove(val id: String, val pairs: List<MovePair>) {
    /** Who the debt left: their half is noted "Moved to". */
    val giverId: Long get() = pairs.first().giver.personId
    val receiverId: Long get() = pairs.first().receiver.personId

    /**
     * Whether the move counts now. Each event turns it over, so an odd number means it does. Counted
     * rather than summed: changing a person's currency rounds each entry, and a move and its take-back
     * can be left a paisa apart.
     */
    val counts: Boolean get() = pairs.size % 2 == 1

    fun otherThan(personId: Long): Long = if (personId == giverId) receiverId else giverId
}

/**
 * The moves in [rows] that have both halves, by their id.
 *
 * Exactly two people, each with one entry at every instant of the move, the amounts running opposite
 * ways and turning over each time. Anything else (a half cleared or deleted, a person gone, a link a
 * Merge could not place) is left out, and its entries act like any other.
 *
 * [rows] has to hold every entry of a move or none of it: given one person's entries alone, no move
 * has two halves.
 */
fun wholeMoves(rows: List<Transaction>): Map<String, LinkedMove> =
    rows.filter { it.moveId.isNotEmpty() }
        .groupBy { it.moveId }
        .mapNotNull { (id, entries) -> wholeMove(id, entries)?.let { id to it } }
        .toMap()

private fun wholeMove(id: String, entries: List<Transaction>): LinkedMove? {
    val instants = entries.groupBy { it.timestamp }.toSortedMap().values.toList()
    val giverId = instants.first().singleOrNull { it.uid == id }?.personId ?: return null
    val receiverId = entries.map { it.personId }.distinct().singleOrNull { it != giverId } ?: return null

    val pairs = instants.map { together ->
        if (together.size != 2) return null
        val giver = together.singleOrNull { it.personId == giverId } ?: return null
        val receiver = together.singleOrNull { it.personId == receiverId } ?: return null
        MovePair(giver, receiver)
    }
    val first = java.lang.Long.signum(pairs.first().giver.amountMinor)
    if (first == 0) return null
    pairs.forEachIndexed { i, pair ->
        val expected = if (i % 2 == 0) first else -first
        if (java.lang.Long.signum(pair.giver.amountMinor) != expected) return null
        if (java.lang.Long.signum(pair.receiver.amountMinor) != -expected) return null
    }
    return LinkedMove(id, pairs)
}

/** One move turned over: what is written on the person it was asked of, and on the other one. */
data class MoveUndoing(
    val move: LinkedMove,
    val personId: Long,
    val hereMinor: Long,
    val thereMinor: Long
) {
    val otherId: Long get() = move.otherThan(personId)

    /** True when the move counted and is taken back, false when a take-back is undone and it counts again. */
    val takesBack: Boolean get() = move.counts
}

/**
 * What "Reverse entries" writes: one entry for everything ordinary in the range, and for each move in
 * it an entry of its own on both people.
 *
 * The move gets its own line because a later reversal has to be able to tell that it was undone.
 * Folded into one figure, it could only be guessed at, and the other person would be adjusted twice.
 */
data class ReversePlan(
    /** The "Reversed" entry. Zero when the ordinary entries come to nothing, and none is written. */
    val ordinaryMinor: Long,
    val moves: List<MoveUndoing>,
    /** Halves left alone by their other half and reversed here: they stop being part of a move. */
    val unlinkIds: List<Int>,
    /** When the newest entry it reverses was made. 0 when it reverses none. */
    val latest: Long = 0
) {
    /** The change to this person's own balance. */
    val hereMinor: Long get() = ordinaryMinor + moves.sumOf { it.hereMinor }
    val writesNothing: Boolean get() = ordinaryMinor == 0L && moves.isEmpty()
}

/** What deleting an entry removes: the entry alone, or both sides of a move. */
data class DeletePlan(
    val rows: List<Transaction>,
    /** The move it belongs to, when both halves are here. */
    val move: LinkedMove?,
    val unlinkIds: List<Int>
)

/**
 * Reverses everything of [personId]'s at or after [since]. [own] is all of their entries, [linked]
 * every entry in the ledger that has a `moveId`.
 *
 * The other person of a move gets that move and nothing else of theirs, by exactly the amounts on
 * their side, so a converted move comes back as it was recorded and never at today's rate. A move that
 * was also taken back inside the range comes to nothing there, and they are left alone.
 */
fun planReverse(personId: Long, since: Long, own: List<Transaction>, linked: List<Transaction>): ReversePlan {
    val whole = wholeMoves(linked)
    val range = own.filter { it.timestamp >= since }
    val touched = range.mapNotNull { it.moveId.ifEmpty { null } }.distinct()
    val moves = touched.mapNotNull { whole[it] }.mapNotNull { undoing(it, personId, since) }
    return ReversePlan(
        ordinaryMinor = -range.sumOf { it.amountMinor } - moves.sumOf { it.hereMinor },
        moves = moves,
        unlinkIds = loneHalves(own, touched, whole),
        latest = range.maxOfOrNull { it.timestamp } ?: 0
    )
}

/**
 * Takes back only the move [entry] belongs to, or null when it can't be: it is no move, its other half
 * is gone, or it is already taken back.
 */
fun planTakeBack(entry: Transaction, linked: List<Transaction>): MoveUndoing? =
    wholeMoves(linked)[entry.moveId]?.takeIf { it.counts }?.let { undoing(it, entry.personId, Long.MIN_VALUE) }

/**
 * Deletes [entry]. Half of a move takes the other half with it, and whatever came after it in that
 * move: deleting the move leaves nothing of it on either person, and deleting a take-back makes the
 * move count again.
 */
fun planDelete(entry: Transaction, own: List<Transaction>, linked: List<Transaction>): DeletePlan {
    val whole = wholeMoves(linked)
    val move = whole[entry.moveId]
    return if (move == null) {
        DeletePlan(
            rows = listOf(entry),
            move = null,
            unlinkIds = loneHalves(own, listOf(entry.moveId), whole).filter { it != entry.id }
        )
    } else {
        val gone = move.pairs.filter { it.timestamp >= entry.timestamp }
        DeletePlan(rows = gone.flatMap { listOf(it.giver, it.receiver) }, move = move, unlinkIds = emptyList())
    }
}

/**
 * Whether [personId] has passed a debt on since [move]. Taking [move] back does not follow it there:
 * nothing says it was the same money, so the confirm says those stay. [undone] are the moves being
 * undone together, which do not stay.
 */
fun movedOnSince(
    personId: Long,
    move: LinkedMove,
    linked: List<Transaction>,
    undone: Set<String> = setOf(move.id)
): Boolean =
    wholeMoves(linked).values.any {
        it.id !in undone && it.counts && it.giverId == personId &&
            it.pairs.first().timestamp > move.pairs.first().timestamp
    }

/**
 * The entries a reversal writes, all at one instant so it stays one event on every person it touches.
 * Never earlier than what it undoes, or a phone whose clock went back would file it before the move, and
 * an entry dated ahead (another phone's clock, a file) would stay after it, to be reversed a second time.
 */
fun ReversePlan.entriesAt(personId: Long, now: Long, nameOf: (Long) -> String): List<Transaction> {
    val at = maxOf(moves.instantAfter(now), latest + 1)
    val ordinary = if (ordinaryMinor == 0L) emptyList() else {
        listOf(Transaction(personId = personId, amountMinor = ordinaryMinor, timestamp = at, note = "Reversed"))
    }
    return ordinary + moves.flatMap { it.entries(at, nameOf) }
}

fun MoveUndoing.entriesAt(now: Long, nameOf: (Long) -> String): List<Transaction> =
    entries(listOf(this).instantAfter(now), nameOf)

private fun List<MoveUndoing>.instantAfter(now: Long): Long =
    maxOfOrNull { it.move.pairs.last().timestamp + 1 }?.coerceAtLeast(now) ?: now

private fun MoveUndoing.entries(at: Long, nameOf: (Long) -> String): List<Transaction> {
    val ends = if (takesBack) "taken back" else "put back"
    fun entry(on: Long, amountMinor: Long): Transaction {
        val named = nameOf(move.otherThan(on))
        val way = if (on == move.giverId) "to" else "from"
        return Transaction(
            personId = on, amountMinor = amountMinor, timestamp = at,
            note = "Move $way $named $ends", moveId = move.id
        )
    }
    return listOf(entry(personId, hereMinor), entry(otherId, thereMinor))
}

/** Undoes what [move] did from [since] on, or null when that came to nothing: an even number of turns. */
private fun undoing(move: LinkedMove, personId: Long, since: Long): MoveUndoing? {
    val turns = move.pairs.filter { it.timestamp >= since }
    if (turns.size % 2 == 0) return null
    fun undo(person: Long): Long {
        val came = turns.sumOf { it.of(person).amountMinor }
        // A currency change can round a tiny move's turns into each other. Zero would unlink it.
        return -(if (came != 0L) came else turns.last().of(person).amountMinor)
    }
    return MoveUndoing(move, personId, undo(personId), undo(move.otherThan(personId)))
}

/** This person's entries in the moves [ids] that have no other half, so acting on one is final. */
private fun loneHalves(own: List<Transaction>, ids: List<String>, whole: Map<String, LinkedMove>): List<Int> =
    own.filter { it.moveId.isNotEmpty() && it.moveId in ids && it.moveId !in whole }.map { it.id }
