package com.kg.merapaisa.data

/**
 * What happened when a debt was moved from one person onto another.
 *
 * Every refusal is its own arm rather than a boolean, because each needs a different sentence on
 * screen. "One of them has been deleted" and "Rondu is in rupees and Sasti is in dollars" are not
 * the same problem, and collapsing them into "couldn't do that" would leave somebody re-tapping a
 * button that is never going to work.
 *
 * Moving more than the debt is not one of them: from v3.9.0 it turns the rest the other way.
 */
sealed interface MoveDebtResult {

    data class Moved(val amountMinor: Long) : MoveDebtResult

    /** Moving a debt onto the person who already owes it changes nothing. */
    data object SamePerson : MoveDebtResult

    /** Zero, or negative. Neither means anything here. */
    data object NotAnAmount : MoveDebtResult

    /**
     * The two people are tracked in different currencies.
     *
     * Refused rather than converted, for the same reason an incoming share link in the wrong
     * currency is refused: the amounts are minor units with no rate attached, so moving ₹100 onto
     * a dollar balance would silently claim $100.
     */
    data class CurrencyMismatch(val from: String, val to: String) : MoveDebtResult

    /** You are even with them, so there is no debt either way to hand on. */
    data class NothingToMove(val balanceMinor: Long) : MoveDebtResult

    /** One of the two people was deleted while the sheet was open. */
    data object PersonGone : MoveDebtResult

    /** The debt between you runs the other way from how it did when the sheet opened. */
    data object DebtTurned : MoveDebtResult

    /** [personId]'s phone and this one are still comparing their histories, so nothing between them can move. */
    data class NotNow(val personId: Long) : MoveDebtResult
}
