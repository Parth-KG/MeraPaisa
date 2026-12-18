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
