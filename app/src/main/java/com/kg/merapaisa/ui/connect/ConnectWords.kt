package com.kg.merapaisa.ui.connect

import com.kg.merapaisa.sync.Ending
import com.kg.merapaisa.sync.pairing.InviteState
import com.kg.merapaisa.sync.pairing.NotHere
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Every sentence about connecting that depends on something, so that each is written once and can be tested. */
internal object ConnectWords {

    fun what(name: String) = "If $name uses Mera Paisa too, what either of you records about the other shows on both phones at once. " +
        "Either of you can dispute an entry, and then it doesn't count until you settle it."

    /** Null when there is nothing to send. */
    fun gets(name: String, entries: Int): String? = when (entries) {
        0 -> null
        1 -> "$name gets the one entry you have together, its note included."
        else -> "$name gets all $entries entries you have together, notes included."
    }

    /** On the phone that opens the link. They have only called themself something so far, so no name. */
    fun theyGet(entries: Int): String? = when (entries) {
        0 -> null
        1 -> "They get the one entry you have with them, its note included."
        else -> "They get all $entries entries you have with them, notes included."
    }

    /** Beside the name that a phone gave itself, before this person says yes to it. */
    fun makeSure(name: String, byQr: Boolean) =
        if (byQr) "This name came with their answer, so make sure it was $name who scanned your QR."
        else "This name came with their answer, so make sure it's $name. Someone else who can read that chat could have opened the link first."

    fun message(name: String, link: String, expiresAt: Long, now: Long) =
        "Hi $name, let's keep the same record on Mera Paisa. Open this link and choose Connect. " +
            "It works once, until ${time(expiresAt, now)}.\n\n$link"

    /** "6:40 pm" today, and with the day on any other. */
    fun time(at: Long, now: Long, locale: Locale = Locale.getDefault()): String {
        val clock = SimpleDateFormat("h:mm a", locale).format(Date(at)).lowercase(locale)
        return when (val days = daysBetween(now, at)) {
            0 -> clock
            1 -> "$clock tomorrow"
            -1 -> "$clock yesterday"
            else -> "$clock on ${SimpleDateFormat(if (days in -300..300) "d MMM" else "d MMM yyyy", locale).format(Date(at))}"
        }
    }

    private fun daysBetween(from: Long, to: Long): Int {
        fun day(at: Long) = Calendar.getInstance().apply {
            timeInMillis = at
            set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        return Math.round((day(to) - day(from)) / (24 * 60 * 60 * 1000.0)).toInt()
    }

    /** What has come of connecting so far, on both phones. */
    fun connected(name: String, step: ConnectStep.Connected): String = if (step.comparing)
        "The two phones are comparing what each of you has. That carries on by itself, as soon as both are online."
    else listOfNotNull(
        ReviewWords.matched(step.matched),
        if (step.toAnswer > 0) "${ReviewWords.theyHave(name, step.toAnswer)}." else null,
        if (step.asked > 0) "${ReviewWords.youHave(name, step.asked)}, and $name is asked about ${if (step.asked == 1) "it" else "them"}." else null,
        "What either of you records about the other now shows on both phones."
    ).joinToString(" ")

    /** What became of a link you opened: a title and what to do about it. */
    fun over(state: InviteState, name: String, expiresAt: Long, now: Long): Pair<String, String> = when (state) {
        InviteState.Used -> "This link has been used already" to
            "Ask $name for a new one. If it wasn't you who used it, tell $name to remove that connection."
        InviteState.Late -> "This link has stopped working" to
            if (expiresAt <= now) "It stopped at ${time(expiresAt, now)}. Ask $name for a new one." else "Ask $name for a new one."
        InviteState.Cancelled -> "This link has been closed" to
            "$name closed it before you opened it, or made a newer one. Ask $name for the latest."
        InviteState.Declined -> "$name chose not to connect" to "None of your entries were sent. Your ledger is as it was."
        InviteState.Unanswered -> "$name didn't answer" to
            "It has been a week, so the link is gone. None of your entries were sent. Ask $name for a new one if you still want to connect."
        else -> "You have too many connections" to "This phone can be connected with 200 people at once. Remove a connection first, then ask $name for a new link."
    }

    /** [what] is what hasn't happened because of it. */
    fun problem(problem: ConnectProblem, what: String): String = when (problem) {
        is ConnectProblem.Relay -> when (problem.why) {
            Ending.FullToday -> "The relay has reached its limit for today, so $what. Try again after 5:30 am."
            Ending.Busy -> "The relay couldn't take it just now, so $what. Try again in a minute."
            else -> "You're offline, so $what. Try again once you're online."
        }
        is ConnectProblem.Refused -> when (problem.why) {
            NotHere.Damaged -> "This link is damaged. Ask them to send it again."
            NotHere.Own -> "You made this link. It's for the other person to open."
            NotHere.SamePhone -> "You're connected with this phone already, under another name in your ledger."
            NotHere.AnswerFirst -> "They opened a link of yours too, and it waits for your answer. Answer that one first."
            NotHere.PersonConnected -> "You're connected with this person already. Choose someone else."
            NotHere.PersonGone -> "This person isn't in your ledger any more. Choose someone else."
            NotHere.OtherCurrency -> "You keep this person in another currency. Choose someone else."
        }
        ConnectProblem.TooManyToday -> "You've made 20 links and QRs today, which is as many as a day takes. Try again tomorrow."
        ConnectProblem.TooManyConnections -> "This phone can be connected with 200 people at once. Remove a connection first."
    }

    /** Someone by that name is there, and can't be chosen. */
    fun otherCurrency(name: String, yours: String, theirs: String) =
        "You keep $name in $yours and they keep you in $theirs, so those two can't be connected."

    fun unreadable(why: BadLink): Pair<String, String> = when (why) {
        BadLink.NotALink -> "Not a Mera Paisa link" to
            "There is no link to connect with in this. If you pasted it, check you copied the whole message and try again."
        BadLink.Damaged -> "This link is damaged" to
            "It arrived incomplete or altered. Chat apps sometimes cut long links in half. Ask them to send it again."
        BadLink.Newer -> "This link is too new" to
            "It was made by a newer version of Mera Paisa. Check for updates in Settings, then open the link again."
        BadLink.Own -> "This is your own link" to "You made it, so it's for the other person to open. Send it to them."
        BadLink.SamePhone -> "You're connected already" to
            "This link is from a phone you're connected with. To start again with them, remove that connection first."
    }
}
