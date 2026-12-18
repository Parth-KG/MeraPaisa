package com.kg.merapaisa.ui.groups

import com.kg.merapaisa.data.PaymentStanding
import com.kg.merapaisa.ui.format.SignStyle
import com.kg.merapaisa.ui.format.amountString
import kotlin.math.abs

/**
 * Where a payment leaves the two people in it, in words: "Bilal will then be owed ₹50. Asha will
 * then be owed ₹150." The payer first, as in "Bilal pays Asha".
 *
 * It says what "Where everyone stands" will say, and leaves who pays whom to Settle up.
 */
internal fun paymentStandingLine(
    names: MemberNames,
    fromPersonId: Long,
    toPersonId: Long,
    standing: PaymentStanding,
    currency: String
): String {
    if (standing.payerMinor == 0L && standing.receiverMinor == 0L) {
        // "You" leads whichever side you are on: "You and Asha", never "Asha and you".
        val (first, second) = if (names.isYou(toPersonId)) toPersonId to fromPersonId else fromPersonId to toPersonId
        return "${names.subject(first)} and ${names.objectOf(second)} will then both be even."
    }
    return standsAt(names, fromPersonId, standing.payerMinor, currency) + " " +
        standsAt(names, toPersonId, standing.receiverMinor, currency)
}

private fun standsAt(names: MemberNames, personId: Long, amountMinor: Long, currency: String): String {
    val who = if (names.isYou(personId)) "You'll then" else "${names.subject(personId)} will then"
    val figure = amountString(abs(amountMinor), currency, SignStyle.None)
    return when {
        amountMinor > 0 -> "$who be owed $figure."
        amountMinor < 0 -> "$who owe $figure."
        else -> "$who be even."
    }
}
