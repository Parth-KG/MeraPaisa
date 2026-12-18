package com.kg.merapaisa.data

/** One entry as [MIGRATION_12_13] reads it, with the person it belongs to. */
internal data class OldMoveRow(
    val id: Long,
    val personId: Long,
    val personName: String,
    val currency: String,
    val isSelf: Boolean,
    val amountMinor: Long,
    val timestamp: Long,
    val note: String,
    val uid: String,
    val fromShare: Boolean
)

/**
 * The moves made before v3.9.1 whose two halves can be told for certain, as row id to the `moveId`
 * it gets. [MIGRATION_12_13] is its only caller, so like the migration it never changes once shipped.
 *
 * Nothing recorded which entries were one move, only how they were written: both at the same instant,
 * each noted with the other person's name. So a pair is linked only when all of this holds, and
 * anything short of it stays as it was. A wrong link would change someone's balance later on; a
 * missing one changes nothing.
 *
 *  - At that instant there is one "Moved to" and one "Moved from", on two people, neither of them you,
 *    neither entry from an update link.
 *  - Each names the other person as they are called now, and the rest of the two notes is the same.
 *  - The amounts run opposite ways, and are equal in one currency, or are the two figures the note
 *    gives for two currencies.
 *  - Neither person has a reversal since. Nothing says whether it covered the move, and a move that was
 *    already undone by hand would be undone a second time.
 */
internal fun matchOldMoves(rows: List<OldMoveRow>): Map<Long, String> {
    val reversals = rows
        .filter { it.note.startsWith("Reversed") || it.note.startsWith("Rollback") }
        .groupBy { it.personId }
    val uidCount = rows.groupingBy { it.uid }.eachCount()
    val links = HashMap<Long, String>()

    rows.filter { it.note.startsWith(TO) || it.note.startsWith(FROM) }
        .groupBy { it.timestamp }
        .forEach { (at, together) ->
            val to = together.filter { it.note.startsWith(TO) }.singleOrNull() ?: return@forEach
            val from = together.filter { it.note.startsWith(FROM) }.singleOrNull() ?: return@forEach
            if (to.personId == from.personId) return@forEach
            if (listOf(to, from).any { it.isSelf || it.fromShare }) return@forEach
            if (to.uid.isBlank() || uidCount[to.uid] != 1) return@forEach

            val rest = to.restAfter(TO + from.personName) ?: return@forEach
            if (rest != from.restAfter(FROM + to.personName)) return@forEach
            if (rest.isNotEmpty() && DETAIL_STARTS.none { rest.startsWith(it) }) return@forEach

            if (java.lang.Long.signum(to.amountMinor) * java.lang.Long.signum(from.amountMinor) != -1) return@forEach
            val amountsMatch = if (normaliseCurrency(to.currency) == normaliseCurrency(from.currency)) {
                to.amountMinor == -from.amountMinor
            } else {
                figuresIn(rest) == (size(to.amountMinor) to size(from.amountMinor))
            }
            if (!amountsMatch) return@forEach

            val undoneSince = listOf(to, from).any { half ->
                reversals[half.personId].orEmpty().any { it.timestamp >= at }
            }
            if (undoneSince) return@forEach

            links[to.id] = to.uid
            links[from.id] = to.uid
        }
    return links
}

private const val TO = "Moved to "
private const val FROM = "Moved from "

/** How a move's note goes on after the name: the conversion, or what was typed, before and since v3.0. */
private val DETAIL_STARTS = listOf(", ", ": ", " \u2014 ")

private fun OldMoveRow.restAfter(start: String): String? =
    if (note.startsWith(start)) note.removePrefix(start) else null

private fun size(amountMinor: Long): Long = if (amountMinor < 0) -amountMinor else amountMinor

/** The two amounts in ", ₹850 as $9.21 at the day's rate", in hundredths, whatever the grouping. */
private fun figuresIn(rest: String): Pair<Long, Long>? {
    val end = rest.indexOf(" at the day's rate")
    if (!rest.startsWith(", ") || end < 0) return null
    val sides = rest.substring(2, end).split(" as ")
    if (sides.size != 2) return null
    val left = figure(sides[0]) ?: return null
    val right = figure(sides[1]) ?: return null
    return left to right
}

private val FIGURE = Regex("[0-9][0-9,]*(?:\\.[0-9]{2})?$")

/** The figure a converted amount ends with, after its symbol or code, in hundredths. */
private fun figure(text: String): Long? {
    val digits = FIGURE.find(text)?.value?.replace(",", "") ?: return null
    val parts = digits.split(".")
    val whole = parts[0].toLongOrNull() ?: return null
    val cents = parts.getOrNull(1)?.toLongOrNull() ?: 0L
    return if (whole > (Long.MAX_VALUE - cents) / 100) null else whole * 100 + cents
}
