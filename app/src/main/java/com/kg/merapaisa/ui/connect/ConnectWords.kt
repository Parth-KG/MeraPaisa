package com.kg.merapaisa.ui.connect

import com.kg.merapaisa.sync.Ending
import com.kg.merapaisa.sync.pairing.InviteState
import com.kg.merapaisa.sync.pairing.NotHere
import com.kg.merapaisa.sync.rules.Compared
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
        2 -> "$name gets both entries you have together, notes included."
        else -> "$name gets all $entries entries you have together, notes included."
    }

    /** On the phone that opens the link. They have only called themself something so far, so no name. */
    fun theyGet(entries: Int): String? = when (entries) {
        0 -> null
        1 -> "They get the one entry you have with them, its note included."
        2 -> "They get both entries you have with them, notes included."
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

    /** For a person who is connected already, and has another phone by now. */
    fun again(name: String) = "For when $name has a new phone, or has installed Mera Paisa again. They open a new QR or link on it. " +
        "The connection you have now ends once you've said yes to the new one, and the two phones compare your entries again."

    /** Their link came from another phone than the one you're connected with. */
    fun otherPhone(name: String) = "You're connected with $name on another phone. If theirs changed, connect again to carry on. " +
        "The connection with the other phone ends then."

    /** The same, on the phone that made the link. */
    fun replaces(name: String) = "The connection you have with $name's other phone ends when you connect with this one."

    fun removing(name: String, disputed: Int): String = listOfNotNull(
        "Nothing new reaches either phone after this. You both keep your ledgers as they are.",
        when (disputed) {
            0 -> null
            1 -> "The disputed entry stays marked, for each of you to count or delete."
            else -> "The $disputed disputed entries stay marked, for each of you to count or delete."
        },
        "$name is told. To connect again you'll need a new QR or link."
    ).joinToString(" ")

    /** Comparing again drops a disputed change without asking, so the row says so, and only then. */
    fun comparesAgain(changeDisputed: Boolean): String? =
        if (changeDisputed) "Where a change is disputed, it's dropped and what counts now stays." else null

    /** What has come of connecting so far, on both phones. */
    fun connected(name: String, step: ConnectStep.Connected, now: Long = System.currentTimeMillis()): String = if (step.comparing)
        "The two phones are comparing what each of you has. That carries on by itself, as soon as both are online."
    else if (step.steady) listOfNotNull(
        when (step.matched) {
            0 -> "The two of you have no entries together yet."
            1 -> "You both have the same entry."
            else -> "You both have the same ${step.matched} entries."
        },
        when (step.disputed) { 0 -> null; 1 -> "1 is disputed."; else -> "${step.disputed} are disputed." },
        when (step.onlyHere) { 0 -> null; 1 -> "1 counts only on your phone."; else -> "${step.onlyHere} count only on your phone." },
        if (step.heardAt > 0) "Last heard from $name's phone at ${time(step.heardAt, now)}." else null
    ).joinToString(" ")
    else listOfNotNull(
        step.compared?.let { compared(name, it) },
        "What either of you records about the other now shows on both phones."
    ).joinToString(" ")

    /** What comparing the two histories did, which nobody is asked about. */
    fun compared(name: String, it: Compared): String {
        fun entries(count: Int) = if (count == 1) "1 entry" else "$count entries"
        fun does(count: Int, one: String, many: String) = if (count == 1) one else many
        return listOfNotNull(
            when (it.matched) {
                0 -> null
                1 -> "1 entry matches, so it counts once."
                else -> "${it.matched} entries match, so they count once."
            },
            when {
                it.theirs > 0 && it.mine > 0 ->
                    "${entries(it.theirs)} that only $name had now ${does(it.theirs, "counts", "count")} on both phones, and so ${does(it.mine, "does", "do")} ${it.mine} of yours."
                it.theirs > 0 -> "${entries(it.theirs)} that only $name had now ${does(it.theirs, "counts", "count")} on both phones."
                it.mine > 0 -> "${entries(it.mine)} that only you had now ${does(it.mine, "counts", "count")} on both phones."
                else -> null
            },
            if (it.theirs > 0) "If ${does(it.theirs, "it's", "one is")} wrong or here twice, you can dispute it." else null,
            when {
                it.keptHere > 0 && it.keptThere > 0 ->
                    "Your balances agree already, so nothing else was added: ${entries(it.keptHere)} ${does(it.keptHere, "stays", "stay")} only on your phone, and ${it.keptThere} only on $name's."
                it.keptHere > 0 -> "Your balances agree already, so ${entries(it.keptHere)} ${does(it.keptHere, "stays", "stay")} only on your phone."
                it.keptThere > 0 -> "Your balances agree already, so ${entries(it.keptThere)} ${does(it.keptThere, "stays", "stay")} only on $name's phone."
                else -> null
            },
            when (it.gone) { 0 -> null; 1 -> "1 that $name had deleted is gone here too."; else -> "${it.gone} that $name had deleted are gone here too." }
        ).joinToString(" ")
    }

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
    fun problem(problem: ConnectProblem, what: String, now: Long = System.currentTimeMillis()): String = when (problem) {
        is ConnectProblem.Relay -> when (problem.why) {
            Ending.FullToday -> "Mera Paisa has passed on all it can for today, so $what. Try again after ${time(nextDay(now), now)}."
            Ending.Busy -> "That didn't get through just now, so $what. Try again in a minute."
            else -> "You're offline, so $what. Try again once you're online."
        }
        is ConnectProblem.Refused -> when (problem.why) {
            NotHere.Damaged -> "This link is damaged. Ask them to send it again."
            NotHere.Own -> "You made this link. It's for the other person to open."
            NotHere.SamePhone -> "You're connected with this phone already, under another name in your ledger."
            NotHere.AnswerFirst -> "They opened a link of yours too, and it waits for your answer. Answer that one first."
            NotHere.PersonConnected -> "You've been connected with this person meanwhile. Open the link again if it's for another phone of theirs."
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
            "This link is from a phone you're connected with. If it's for someone else, they have to send theirs. To start again with the same person, remove the connection first."
    }

    /** What turning notifications on brings. With the app lock on they name nobody. */
    fun notifies(lockOn: Boolean): String =
        "Mera Paisa can tell you when someone you're connected with records, changes or disputes an entry." +
            if (lockOn) " Because your app lock is on, it says only that there's an update, never who it's from or how much." else ""

    fun notifiesOf(name: String) = "When $name records, changes or deletes something. A dispute always reaches you."
}
