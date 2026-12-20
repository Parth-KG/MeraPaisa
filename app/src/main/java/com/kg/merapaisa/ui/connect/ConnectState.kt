package com.kg.merapaisa.ui.connect

import com.kg.merapaisa.sync.Ending
import com.kg.merapaisa.sync.pairing.InviteKind
import com.kg.merapaisa.sync.pairing.InviteState
import com.kg.merapaisa.sync.pairing.NotHere
import com.kg.merapaisa.sync.pairing.PairLink
import com.kg.merapaisa.sync.rules.Compared

/** What the connect sheet shows for one person. What has happened so far is in the database, so it outlives the app. */
data class ConnectSheetState(
    val personId: Long,
    val personName: String,
    val entryCount: Int,
    /** What you call yourself on their phone. Blank until you have said, and then the sheet asks. */
    val yourName: String,
    val asksName: Boolean,
    val step: ConnectStep,
    /** Something is on its way to the relay, for this button. */
    val busy: ConnectAct? = null,
    val problem: ConnectProblem? = null
) {
    val canAct: Boolean get() = busy == null && yourName.isNotBlank()
}

/** How often to ask whether the other phone has done its part, or null when nothing is waited for. */
val ConnectStep.lookEveryMs: Long?
    get() = when (this) {
        is ConnectStep.Qr, is ConnectStep.Waiting, is ConnectStep.Answered -> 3_000L
        is ConnectStep.Sent -> 10_000L
        is ConnectStep.Connected -> if (comparing) 3_000L else null
        else -> null
    }

enum class ConnectAct { Link, Qr, Yes, No, Stop }

sealed interface ConnectStep {
    /** Nobody has been asked yet. */
    data object Start : ConnectStep

    /** They are connected, and a new QR or link is for another phone of the same person. */
    data object Again : ConnectStep

    /** The connection is removed here, and their phone hasn't heard. */
    data object Leaving : ConnectStep

    /** [link] is null for the moment it takes to read it. */
    data class Qr(val inviteId: String, val link: String?) : ConnectStep

    /** A link has been made, and nobody has opened it yet. */
    data class Sent(val inviteId: String, val expiresAt: Long) : ConnectStep

    /** Somebody has opened it. [claimedName] is what they call themself. */
    data class Asked(
        val inviteId: String,
        val claimedName: String,
        val byQr: Boolean = false,
        /** You are connected with another phone of theirs, which this one would replace. */
        val again: Boolean = false
    ) : ConnectStep

    /** You have said yes or no, and it hasn't got there. */
    data class Answered(val yes: Boolean) : ConnectStep

    /** You opened their link. [sent] once they have been asked. */
    data class Waiting(val inviteId: String, val sent: Boolean) : ConnectStep

    /** The link you opened came to nothing. */
    data class Over(val inviteId: String, val state: InviteState, val expiresAt: Long) : ConnectStep

    /** Both have said yes. The rest is what has come of the two histories so far. */
    data class Connected(
        val comparing: Boolean = false,
        val matched: Int = 0,
        /** What comparing did, until this person has read it. */
        val compared: Compared? = null,
        /** Opened from the menu, for what can be done about the connection, and not just made. */
        val steady: Boolean = false,
        /** Only on this phone. */
        val onlyHere: Int = 0,
        val disputed: Int = 0,
        /** Some of those are about a change, which comparing again lets go of. */
        val changeDisputed: Boolean = false,
        /** When something last came from their phone, or 0. */
        val heardAt: Long = 0,
        /** What they record is told in a notification. */
        val notify: Boolean = true
    ) : ConnectStep
}

/** Opening a link: pasting it, and saying who it is from. */
sealed interface OpeningState {
    data class Pasting(val text: String = "") : OpeningState

    data class Unreadable(val why: BadLink) : OpeningState

    data class Choosing(
        val link: PairLink,
        /** Exactly one of these two is set, or neither while nobody has been chosen. */
        val personId: Long? = null,
        val newName: String? = null,
        /** How many entries you have with whoever is chosen. */
        val entryCount: Int = 0,
        /** You are connected with another phone of theirs, which this one would replace. */
        val again: Boolean = false,
        val yourName: String = "",
        val asksName: Boolean = false,
        val busy: Boolean = false,
        val problem: ConnectProblem? = null
    ) : OpeningState {
        val canConnect: Boolean get() = !busy && yourName.isNotBlank() && (personId != null || !newName.isNullOrBlank())
    }
}

enum class BadLink { NotALink, Damaged, Newer, Own, SamePhone }

/** Why it didn't happen, for a sentence above the buttons. */
sealed interface ConnectProblem {
    data class Relay(val why: Ending) : ConnectProblem
    data class Refused(val why: NotHere) : ConnectProblem
    data object TooManyToday : ConnectProblem
    data object TooManyConnections : ConnectProblem
}

/** The button that makes this kind of invite. */
val InviteKind.act: ConnectAct get() = if (this == InviteKind.Qr) ConnectAct.Qr else ConnectAct.Link
