package com.kg.merapaisa.data

import com.kg.merapaisa.ui.format.amountString

/** Where a move leaves the two people in it, each in their own currency: positive owes you. */
data class MoveOutcome(val fromMinor: Long, val toMinor: Long)

/**
 * Where moving [amountMinor] from one person onto another would leave them both, before anything is
 * written. [youOwe] is which way the first one's debt runs, as `PersonDao.moveDebt` takes it, and
 * [convertedMinor] the same amount in the second one's currency.
 */
fun moveOutcome(
    fromBalanceMinor: Long,
    toBalanceMinor: Long,
    youOwe: Boolean,
    amountMinor: Long,
    convertedMinor: Long
): MoveOutcome {
    val direction = if (youOwe) -1L else 1L
    return MoveOutcome(
        fromMinor = fromBalanceMinor - amountMinor * direction,
        toMinor = toBalanceMinor + convertedMinor * direction
    )
}

/** What the two halves of a move say in your own history: [from] on the one it leaves, [onto] on the one it goes to. */
data class MoveNotes(val from: String, val onto: String)

/** Each half names the other person, then what it was [converted] to if it was, then the [reason] typed. */
fun moveNotes(fromName: String, ontoName: String, converted: String?, reason: String): MoveNotes {
    val detail = (converted?.let { ", $it" } ?: "") + (if (reason.isBlank()) "" else ": $reason")
    return MoveNotes(from = "Moved to $ontoName$detail", onto = "Moved from $fromName$detail")
}

/** "₹1,50,000 as $1,755 at the day's rate", grouped as every other figure in the history. */
fun moveConversion(amountMinor: Long, currency: String, convertedMinor: Long, toCurrency: String): String =
    "${amountString(amountMinor, currency)} as ${amountString(convertedMinor, toCurrency)} at the day's rate"
