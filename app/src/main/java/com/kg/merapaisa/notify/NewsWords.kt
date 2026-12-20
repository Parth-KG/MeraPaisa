package com.kg.merapaisa.notify

import com.kg.merapaisa.sync.rules.Dispute
import com.kg.merapaisa.sync.rules.News
import com.kg.merapaisa.sync.rules.Row
import com.kg.merapaisa.sync.rules.Told
import com.kg.merapaisa.ui.connect.ConnectWords
import com.kg.merapaisa.ui.format.SignStyle
import com.kg.merapaisa.ui.format.amountString
import kotlin.math.abs

/** What a notification says. [name] is what this person calls the other one. */
internal class NewsWords(private val name: String, private val currency: String) {

    fun of(news: News): String {
        val from = news.from
        val to = news.to
        return when (news.what) {
            Told.Added -> "$name recorded ${owing(to!!, news.balanceBefore)}${if (to.note.isBlank()) "." else ": ${note(to)}"}"
            Told.Changed -> changed(from!!, to!!)
            Told.Deleted -> if (from == null) "$name deleted ${news.count} entries. ${stands(news.balance)}" else "$name deleted ${entry(from)}."
            Told.Settled -> if (news.balance == 0L) "$name settled up, so you're even." else "$name settled up with ${money(to!!)}. ${stands(news.balance)}"
            Told.Reversed -> "$name reversed ${if (news.count == 1) "1 entry" else "${news.count} entries"}. ${stands(news.balance)}"
            Told.Moved -> "$name moved a debt of ${money(to!!)}. ${stands(news.balance)}"
            Told.TakenBack -> "$name took back a move of ${money(to!!)}. ${stands(news.balance)}"
            Told.PutBack -> "$name put back a move of ${money(to!!)}. ${stands(news.balance)}"
            Told.Same -> "$name says their ${entry(from!!)} is the same as yours, so it counts once."

            Told.Disputed -> "$name disputes ${entry(from!!)}, so it doesn't count now."
            Told.ChangeDisputed -> "$name disputes your change to ${short(from!!)}, so ${asBefore(from, to!!)}."
            Told.DeleteDisputed -> "$name disputes that you deleted ${entry(from!!)}, so it still counts."

            Told.Fixed -> when {
                to == null -> "$name deleted ${entry(from!!)}, for you to accept."
                abs(from!!.amountMinor) != abs(to.amountMinor) -> "$name changed ${entry(from)} to ${money(to)} for you to accept."
                else -> "$name changed ${entry(from)}, for you to accept."
            }
            Told.Withdrawn -> "$name withdrew ${entry(from!!)}, so it's gone."
            Told.ChangeWithdrawn -> "$name withdrew their change to ${short(from!!)}, so ${asBefore(from, to!!)}."
            Told.DeleteWithdrawn -> "$name no longer wants ${entry(from!!)} deleted, so it counts."

            Told.Accepted -> when {
                to == null -> "$name accepts that you deleted ${entry(from!!)}."
                news.balance == news.balanceBefore -> "$name accepts ${entry(to)}."
                else -> "$name accepts ${entry(to)}, so it counts now."
            }
            Told.StoppedDisputing -> "$name no longer disputes ${entry(to!!)}."

            Told.Held -> "Someone else disputes a move $name made, so its ${money(from!!)} doesn't count now."
            Told.CountsAgain -> "A move $name made is no longer disputed, so its ${money(from!!)} counts again."

            Told.Asking -> "Someone has opened your link or QR for $name. Open Mera Paisa to answer."
            Told.Connected -> "You're connected." + (news.compared?.let { " " + ConnectWords.compared(name, it) } ?: " What either of you records now shows on both phones.")
            Told.Compared -> "Your phones compared entries again. " + ConnectWords.compared(name, news.compared!!)
            Told.Removed -> "$name removed the connection. Your ledger stays as it is."
            Told.Ended -> "The connection with $name has ended. Your ledger stays as it is."
        }
    }

    /** For a phone that comes back after a long time. Each of them is in the history. */
    fun many(count: Int, balance: Long): String = "$name recorded or changed $count entries. ${stands(balance)}"

    fun disputed(how: Dispute, deleted: Boolean, sent: Boolean): String = "Disputed. " + when {
        !sent -> "$name hears of it once you're online."
        how == Dispute.Entry -> "It doesn't count now."
        deleted -> "It still counts."
        else -> "It counts as it was before."
    }

    private fun changed(from: Row, to: Row): String {
        val turned = (from.amountMinor < 0) != (to.amountMinor < 0)
        return when {
            abs(from.amountMinor) != abs(to.amountMinor) ->
                "$name changed ${if (to.note.isBlank()) "" else "${note(to)} from "}${money(from)} to ${money(to)}${if (turned) ", the other way round" else ""}."
            turned -> "$name turned ${entry(to)} the other way round."
            from.note == to.note -> "$name changed the date of ${entry(to)}."
            from.note.isBlank() -> "$name added a note to ${money(to)}: ${note(to)}"
            to.note.isBlank() -> "$name removed the note from ${entry(from)}."
            else -> "$name changed the note on ${money(to)} from ${note(from)} to ${note(to)}."
        }
    }

    /** An amount that brings down what is owed is a payment. */
    private fun owing(row: Row, before: Long): String = money(row) + when {
        row.amountMinor < 0 -> if (before + row.amountMinor >= 0) " they paid you" else " you owe them"
        else -> if (before + row.amountMinor <= 0) " you paid them" else " they owe you"
    }

    private fun stands(balance: Long): String = when {
        balance < 0 -> "You now owe them ${money(balance)}."
        balance > 0 -> "They now owe you ${money(balance)}."
        else -> "You're even now."
    }

    private fun asBefore(from: Row, to: Row) = if (from.amountMinor == to.amountMinor) "it counts as it was" else "${money(from)} counts"

    /** "₹200 for lunch". */
    private fun entry(row: Row): String = if (row.note.isBlank()) money(row) else "${money(row)} for ${note(row)}"

    /** "lunch", and the amount where it has no name. */
    private fun short(row: Row): String = if (row.note.isBlank()) money(row) else note(row)

    /** On one line, since there is room for little more. The history has all of it. */
    private fun note(row: Row): String = row.note.trim().replace(Regex("\\s+"), " ").let { if (it.length <= MOST) it else it.take(MOST).trimEnd() + "…" }

    private fun money(row: Row) = money(row.amountMinor)

    private fun money(minor: Long) = amountString(minor, currency, SignStyle.None)

    companion object {
        private const val MOST = 80

        const val APP = "Mera Paisa"
        const val DISPUTE = "Dispute"
        const val CHECKING = "Checking for updates"
        const val UNLOCK_FIRST = "Unlock your phone first, then tap Dispute."

        fun updates(count: Int): String = if (count == 1) "1 update" else "$count updates"

        /** Nobody disputes something they weren't shown. */
        const val CHANGED_SINCE = "This has changed since, so nothing was disputed. Open it to see how it is now."
        const val COMPARING = "Your two phones are comparing entries, so nothing was disputed. Open it to try again."
    }
}
