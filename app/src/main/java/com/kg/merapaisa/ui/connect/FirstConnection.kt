package com.kg.merapaisa.ui.connect

import com.kg.merapaisa.sync.ThisPhone
import com.kg.merapaisa.sync.rules.Offer
import com.kg.merapaisa.sync.rules.Row
import com.kg.merapaisa.sync.rules.Side
import com.kg.merapaisa.sync.rules.answer
import com.kg.merapaisa.sync.rules.toAnswer
import com.kg.merapaisa.ui.format.SignStyle
import com.kg.merapaisa.ui.format.amountString
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** An entry of the other person's that this phone doesn't have, or has with another amount. */
data class OfferLine(val id: String, val row: Row, /** This phone's own amount for the same entry. */ val hereMinor: Long? = null)

/** What the two histories came to, for the one time they are gone through together. */
data class FirstConnectionState(
    val personId: Long,
    val name: String,
    val currency: String,
    /** Entries that count on both phones. */
    val matched: Int,
    /** The other person's, for this one to answer. Newest first, as in the history. */
    val theirs: List<OfferLine>,
    /** This person's, which the other one is asked about. */
    val yours: List<Row>,
    val balanceMinor: Long,
    /** What the balance would be with all of [theirs]. */
    val balanceAfterMinor: Long
) {
    /** Two lists that come to the same may well be the same debts, written down differently. */
    val mayBeTheSame: Boolean get() = theirs.isNotEmpty() && yours.isNotEmpty() && theirs.none { it.hereMinor != null } &&
        theirs.sumOf { it.row.amountMinor } == yours.sumOf { it.amountMinor }
}

internal fun firstConnectionOf(side: Side, name: String, currency: String): FirstConnectionState {
    val theirs = side.toAnswer().sortedByDescending { it.row.timestamp }
    val asked = side.shown.offers.values.filter { it.open && it.mine }
    // The same entry with two amounts is one line, where the other person's amount can be taken.
    val twice = theirs.map { it.uid }.toSet()
    return FirstConnectionState(
        personId = side.personId, name = name, currency = currency,
        matched = side.shown.entries.values.count { it.counting != null },
        theirs = theirs.map { offer -> OfferLine(offer.id, offer.row, asked.firstOrNull { it.uid == offer.uid }?.row?.amountMinor) },
        yours = asked.filter { it.uid !in twice }.map(Offer::row).sortedByDescending { it.timestamp },
        balanceMinor = side.balanceMinor,
        balanceAfterMinor = side.answer(theirs.map { it.id }.toSet(), emptySet(), ThisPhone).balanceMinor
    )
}

/** The sentences of the first connection. */
internal object ReviewWords {

    fun matched(entries: Int): String? = when (entries) {
        0 -> null
        1 -> "1 entry matches, so it counts once."
        else -> "$entries entries match, so they count once."
    }

    fun theyHave(name: String, entries: Int) = "$name has $entries you don't"

    fun youHave(name: String, entries: Int) = "You have $entries $name doesn't"

    fun asked(name: String, entries: Int) =
        if (entries == 1) "$name is asked about it. It counts here meanwhile." else "$name is asked about them. They count here meanwhile."

    /** "Now Asha owes you ₹1,200. With these 3, Asha owes you ₹1,450." */
    fun balances(state: FirstConnectionState): String {
        val now = standing(state.name, state.balanceMinor, state.currency)
        if (state.theirs.isEmpty()) return "${now.replaceFirstChar { it.uppercase() }}."
        val with = if (state.theirs.size == 1) "With this one" else "With these ${state.theirs.size}"
        return if (state.balanceAfterMinor == state.balanceMinor) "Now $now. $with, that stays the same."
        else "Now $now. $with, ${standing(state.name, state.balanceAfterMinor, state.currency)}."
    }

    fun standing(name: String, balanceMinor: Long, currency: String): String {
        val figure = amountString(balanceMinor, currency, SignStyle.None)
        return when {
            balanceMinor > 0 -> "$name owes you $figure"
            balanceMinor < 0 -> "you owe $name $figure"
            else -> "you and $name are even"
        }
    }

    fun mayBeTheSame(state: FirstConnectionState): String =
        "What ${state.name} has and what you have come to the same amount, so they may be the same debts written differently. " +
            "Approving would count those twice."

    fun otherAmount(name: String, line: OfferLine, currency: String): String =
        "You have ${amountString(line.hereMinor!!, currency, SignStyle.None)} for this. " +
            "Approving it uses $name's ${amountString(line.row.amountMinor, currency, SignStyle.None)}."

    fun approveAll(entries: Int) = when (entries) { 1 -> "Approve it"; 2 -> "Approve both"; else -> "Approve all $entries" }

    /** What an entry is called when nobody wrote anything on it. */
    fun title(row: Row): String = row.note.ifBlank { if (row.amountMinor > 0) "You paid for them" else "They paid for you" }

    /** "12 Dec, 4:17 pm", and with the year on any other. */
    fun time(at: Long, now: Long, locale: Locale = Locale.getDefault()): String {
        fun year(of: Long) = Calendar.getInstance().apply { timeInMillis = of }.get(Calendar.YEAR)
        val day = SimpleDateFormat(if (year(at) == year(now)) "d MMM" else "d MMM yyyy", locale).format(Date(at))
        return "$day, ${SimpleDateFormat("h:mm a", locale).format(Date(at)).lowercase(locale)}"
    }
}
