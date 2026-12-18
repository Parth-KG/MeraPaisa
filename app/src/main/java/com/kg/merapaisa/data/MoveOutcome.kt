package com.kg.merapaisa.data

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
