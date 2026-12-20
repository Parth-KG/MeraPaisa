package com.kg.merapaisa.ui

import com.kg.merapaisa.data.BackupSnapshot
import com.kg.merapaisa.data.ImportOutcome
import com.kg.merapaisa.data.RestoreMode
import com.kg.merapaisa.data.ReconcilePlan
import com.kg.merapaisa.data.RestorePlan
import com.kg.merapaisa.data.SharePayload
import com.kg.merapaisa.sync.rules.Refusal

/**
 * Which list is on screen. Each name is also the tab's label.
 *
 * Even was Settled until v3.3.1, when the tabs began to follow the balance: Even is everyone at
 * exactly zero, which is the app's word for that already ("Everyone even").
 */
enum class Tab { Active, Even, Groups }

/**
 * Everything the main screen remembers between frames. It lives in the ViewModel rather than
 * in `remember`, so a rotation no longer throws away the typed amount, the selected person,
 * the current tab or a half-finished split.
 */
data class MainUiState(
    val tab: Tab = Tab.Active,
    val selectedId: Long? = null,
    val input: String = "",
    val note: String = "",
    val showNote: Boolean = false,
    val showAddDialog: Boolean = false,
    val showCreateGroupDialog: Boolean = false,
    /** The group whose detail screen is open, if any. */
    val openGroupId: Long? = null,
    val showAddExpenseDialog: Boolean = false,
    val showSettleUp: Boolean = false,
    val showSettingsDialog: Boolean = false,
    val editingPersonId: Long? = null,
    val historyPersonId: Long? = null,
    val pendingDeleteId: Long? = null,
    /** The group whose delete is waiting on a confirmation, if any. */
    val pendingGroupDeleteId: Long? = null,
    val pendingReminderId: Long? = null,
    val split: SplitFlowState? = null,
    /** The share-link sheet, absent when it is not open. */
    val share: ShareFlowState? = null,
    /** An incoming share link being read or confirmed, absent when none is in flight. */
    val import: ImportFlowState? = null,
    /** Backup and restore, absent when that screen is closed. */
    val backup: BackupFlowState? = null,
    /** An update being checked for, offered, or downloaded. Absent when nothing is in flight. */
    val update: UpdateFlowState? = null,
    /** Moving part of one person's balance onto another, absent when that sheet is closed. */
    val moveDebt: MoveDebtFlowState? = null,
    /** The person whose "Show QR to pay you" is open, if any. */
    val payQrPersonId: Long? = null,
    /** Moving your part of the open group to your ledger: the confirm sheet, while it is open. */
    val moveToLedger: MoveFlowState? = null,
    /** The move just made, while its Undo is offered. */
    val lastMove: com.kg.merapaisa.data.MoveReceipt? = null,
    /** The walkthrough while it is open, and where it was opened from. */
    val walkthrough: WalkthroughOrigin? = null,
    /** "What's new" after an update, while it waits to be read. */
    val whatsNew: com.kg.merapaisa.ui.whatsnew.WhatsNew? = null,
    /**
     * True once the first open has been decided and whatever it showed has closed. The daily
     * update check waits for it, so an offer to update never lands on top of either.
     */
    val firstOpenDone: Boolean = false
)

/** Where the walkthrough was opened from, which decides the words on its last button. */
enum class WalkthroughOrigin { FirstRun, WhatsNew, Settings }

/**
 * Only a first run starts with the themes (Parth, 20 Nov 2026): a replay from Settings has Theme
 * there already, and an existing user, who comes by What's new, has chosen one.
 */
val WalkthroughOrigin.offersThemes: Boolean get() = this == WalkthroughOrigin.FirstRun

/** One person in the move's confirm sheet. */
data class MoveLineState(
    val personId: Long,
    val name: String,
    /** Their ledger's currency, which may differ from the group's. */
    val currency: String,
    /** The pair in the group's currency, positive when they owe you. */
    val groupAmountMinor: Long,
    /** The entry their ledger gets, in [currency]; null while its rate is missing. */
    val ledgerAmountMinor: Long?
)

/** Moving your part of a group to your ledger, before anything is written (v3.7.0). */
data class MoveFlowState(
    val groupId: Long,
    val lines: List<MoveLineState>,
    /** Rates are being fetched for people kept in another currency. */
    val converting: Boolean = false,
    /** The group changed while the sheet was open, so the figures were worked out again. */
    val groupChanged: Boolean = false,
    val busy: Boolean = false
) {
    val rateMissing: Boolean get() = !converting && lines.any { it.ledgerAmountMinor == null }
    val ready: Boolean get() = !converting && !busy && lines.isNotEmpty() && lines.all { it.ledgerAmountMinor != null }
}

/** The multi-step split flow, absent when it is not running. */
data class SplitFlowState(
    val step: Int = 0,
    val amount: String = "",
    /** ISO 4217 code the split is entered in: the user's working currency, not a guess. */
    val currency: String = "INR",
    val note: String = "",
    val selectedIds: Set<Long> = emptySet(),
    val includeMe: Boolean = false
)

/**
 * The outgoing side of a share link: what the next link for this person would contain, shown before
 * anything is sent.
 *
 * [senderName] is editable here because the self row ships called "You", which tells the recipient
 * nothing. Confirming the sheet saves it, so it is asked once rather than every time.
 */
data class ShareFlowState(
    val personId: Long,
    val personName: String,
    val currency: String,
    val senderName: String,
    val entryCount: Int,
    val netMinor: Long,
    /** Ignore the watermark and send everything (the way back from a link that never arrived). */
    val fullHistory: Boolean = false,
    /** Nothing to update with because every new entry came from their own links. */
    val onlyTheirsAreNew: Boolean = false,
    val busy: Boolean = false
) {
    val hasNothingToSend: Boolean get() = entryCount == 0
}

/**
 * The incoming side. A link arrives from outside the app, so this models being unable to read it as
 * a first-class state rather than an error to swallow: a user who tapped a link and saw nothing
 * happen would have no idea whether their ledger changed.
 */
sealed interface ImportFlowState {

    /**
     * The user is pasting a link by hand.
     *
     * Not a fallback for completeness: Android only routes a tapped `https://` link into the app
     * once `assetlinks.json` is live at the domain root, so until then this is the *only* path an
     * incoming link can take. It also covers a chat app that refuses to linkify, and a link
     * forwarded as plain text.
     */
    data class Pasting(val text: String = "") : ImportFlowState

    /** Still decoding. Brief, but a link can arrive before the database is open. */
    data object Reading : ImportFlowState

    /** The link could not be read. Nothing has been written. */
    data class Unreadable(val reason: UnreadableReason) : ImportFlowState

    /**
     * Decoded, and waiting for the user to say where it goes and whether to apply it.
     *
     * Nothing is written until this is confirmed. That is not politeness: the payload is
     * unauthenticated, so the user confirming *is* the only check that the link is genuine.
     *
     * Exactly one of [targetPersonId] and [newPersonName] is set. File it against someone who
     * already exists, or create someone for it.
     */
    data class Confirming(
        val payload: SharePayload,
        val targetPersonId: Long? = null,
        val newPersonName: String? = null,
        val busy: Boolean = false,
        /**
         * How this link compares against what the chosen person already has.
         *
         * Null while it is still being worked out, and null for a brand-new person, who by
         * definition has nothing to compare against. Recomputed whenever the target changes,
         * because the same payload against a different person is a different answer.
         */
        val plan: ReconcilePlan? = null,
        /** The uids ticked to apply. Seeded from [ReconcilePlan.defaultSelection]. */
        val selected: Set<String> = emptySet(),
        /** Who it can't be filed against, and why (v4.0.0). */
        val tied: Map<Long, Refusal> = emptyMap()
    ) : ImportFlowState {
        val canApply: Boolean
            get() = !busy && (targetPersonId != null || !newPersonName.isNullOrBlank())

        /**
         * Whether to show the comparison at all.
         *
         * A plan that is nothing but new entries is the ordinary case and says nothing worth a
         * section: it is what importing a link has always meant. The comparison earns its space
         * only when it has found something the user did not already assume.
         */
        val showsDifferences: Boolean
            get() = plan != null && plan.comparable &&
                (plan.needsDecision || plan.unchanged.isNotEmpty() || plan.onlyYours.isNotEmpty())
    }

    /** Finished, one way or another. [personName] is who it was filed against, for the message. */
    data class Done(val outcome: ImportOutcome, val personName: String) : ImportFlowState
}

/** Why a link could not be read, each needing a different sentence on screen. */
enum class UnreadableReason {
    /** Nothing payload-shaped was found: a stray tap, or the wrong thing pasted. */
    NotALink,

    /** Payload-shaped but did not survive: clipped by a chat app, or edited by hand. */
    Damaged,

    /** A format this build does not know. Refused rather than guessed at. */
    NewerVersion
}

/**
 * Backup and restore.
 *
 * [Reviewing] is the reason this is a state machine rather than a couple of buttons: a restore can
 * delete a ledger, so what it is about to do has to be on screen, in counts, before it happens.
 */
sealed interface BackupFlowState {

    /** The menu: save a backup, restore one, or set up the weekly job. */
    data class Menu(
        val folderName: String? = null,
        val lastRun: Long = 0,
        val lastResult: String? = null,
        val busy: Boolean = false
    ) : BackupFlowState

    /** Reading or writing a file. Brief, but a large ledger on slow storage is not instant. */
    data object Working : BackupFlowState

    /**
     * A file has been read and understood, and nothing has been written yet.
     *
     * [plan] is recomputed whenever [mode] changes, so the counts on screen always describe the
     * mode currently selected rather than the one that was selected when the file was opened.
     */
    data class Reviewing(
        val source: RestoreSource,
        val incoming: BackupSnapshot,
        val exportedAt: Long?,
        val appVersion: String?,
        val mode: RestoreMode,
        val plan: RestorePlan,
        val busy: Boolean = false,
        /** Who this phone is connected with (v4.0.0). */
        val connected: Map<Long, String> = emptyMap()
    ) : BackupFlowState {
        /** Of those, whose phone hears of what this does. */
        val asked: List<String>
            get() = (if (mode == RestoreMode.Replace) connected else connected.filterKeys { id -> plan.transactions.any { it.personId == id } }).values.toList()

        /**
         * True when Replace would destroy groups the file cannot put back.
         *
         * A CSV carries no group data at all, so replacing from one deletes every group
         * permanently. That is a sentence the user has to see before tapping, not a footnote.
         */
        val replaceWouldLoseGroups: Boolean
            get() = mode == RestoreMode.Replace &&
                incoming.groups.isEmpty() &&
                plan.deletes.groups > 0
    }

    /** The file could not be used. Nothing was written. */
    data class Unreadable(val title: String, val detail: String) : BackupFlowState

    /** Finished, with a sentence describing what changed. */
    data class Done(val title: String, val detail: String) : BackupFlowState
}

/** Which kind of file a restore came from, since the two can restore different amounts. */
enum class RestoreSource {
    /** A full backup: everything, groups included. */
    Json,

    /** The spreadsheet export: people and transactions only. */
    Csv
}

/**
 * Looking for, and installing, a new version.
 *
 * The app is sideloaded, so nothing else will ever tell you a release exists. This flow is
 * deliberately quiet: it checks once a day in the background and only surfaces when there is
 * genuinely something newer, or when you ask it directly from Settings.
 */
sealed interface UpdateFlowState {

    /** Asking GitHub. Only shown when the user asked; the daily check stays silent. */
    data object Checking : UpdateFlowState

    /** Already on the newest release. Only shown for an explicit check. */
    data object UpToDate : UpdateFlowState

    /** Could not ask: no network, rate limited, or an answer that made no sense. */
    data class Unreachable(val reason: String) : UpdateFlowState

    /** A newer release exists. Nothing is downloaded until the user says so. */
    data class Available(
        val version: String,
        val downloadUrl: String,
        val sizeBytes: Long,
        val notes: String
    ) : UpdateFlowState

    /** [percent] is -1 when the server does not report a length. */
    data class Downloading(val version: String, val percent: Int) : UpdateFlowState

    /** Downloaded and signature-checked. The system installer takes it from here. */
    data class ReadyToInstall(val version: String, val path: String) : UpdateFlowState

    /**
     * The download was signed by a different key.
     *
     * Its own state, not a Failed with a message, because it means something quite different: not
     * "try again" but "the file you received is not the app you are running". The only safe action
     * is to stop and go to the releases page by hand.
     */
    data object SignatureMismatch : UpdateFlowState

    /**
     * The download or the installer failed. [downloaded] says which, because the two need
     * different sentences: a failed download has nothing on the phone yet, while a failed
     * installer leaves a checked file that simply never opened.
     */
    data class Failed(val reason: String, val downloaded: Boolean = false) : UpdateFlowState

    /** Android will not let the app install anything until this is granted, per-app, in Settings. */
    data class NeedsPermission(val version: String, val downloadUrl: String, val sizeBytes: Long) : UpdateFlowState
}

/**
 * Moving a debt between you and one person onto somebody else, whichever way it runs, for any
 * amount.
 *
 * The amount is held as typed text rather than a parsed number so the field behaves like every
 * other amount field in the app. A half-typed "12." is a legal thing to be looking at, and
 * parsing on every keystroke would fight the user.
 *
 * [availableMinor] is the size of the debt, positive either way. [youOwe] says which way it runs:
 * false when they owe you ("Move this debt"), true when you owe them ("Move what you owe").
 *
 * [rates] are today's rates from [currency], by the currency they go to, asked for once each and
 * kept while the sheet is open (v3.9.0). What the sheet says both people end up at, and what is
 * written, both come from the one kept here, so they can't differ.
 *
 * [says] is what was typed for someone connected to read about it, by person, where it isn't what your own
 * history will say (v4.0.0).
 */
data class MoveDebtFlowState(
    val fromPersonId: Long,
    val fromName: String,
    val currency: String,
    val availableMinor: Long,
    val youOwe: Boolean = false,
    val amount: String = "",
    val toPersonId: Long? = null,
    val toName: String = "",
    /** The currency whoever was picked is kept in. */
    val toCurrency: String? = null,
    val rates: Map<String, Double> = emptyMap(),
    /** The currency a rate is being fetched for, and the one it last didn't come for. */
    val askingRateFor: String? = null,
    val noRateFor: String? = null,
    val note: String = "",
    val says: Map<Long, String> = emptyMap(),
    val busy: Boolean = false,
    /** Set when the attempt was refused, so the sheet can say why without closing. */
    val problem: String? = null
) {
    val amountMinor: Long? get() = com.kg.merapaisa.data.parseAmountToMinor(amount)

    /** Whoever was picked is kept in another currency. */
    val converting: Boolean get() = toCurrency != null && toCurrency != currency

    /** The amount in the picked person's currency; null without an amount, a person or the rate. */
    val convertedMinor: Long?
        get() {
            val typed = amountMinor ?: return null
            val to = toCurrency ?: return null
            if (!converting) return typed
            return rates[to]?.let { com.kg.merapaisa.network.convertedAt(typed, it, to) }
        }

    val gettingRate: Boolean get() = converting && askingRateFor == toCurrency
    val rateMissing: Boolean get() = converting && noRateFor == toCurrency

    val canMove: Boolean
        get() = !busy && toPersonId != null && (amountMinor ?: 0L) > 0L && (convertedMinor ?: 0L) > 0L

    private val conversion: String?
        get() = if (!converting) null else convertedMinor?.let { com.kg.merapaisa.data.moveConversion(amountMinor!!, currency, it, toCurrency!!) }

    /**
     * What each person in the move who is connected will read: what was typed for them, or else what your own
     * history will say. Nobody until it is known what that says.
     */
    fun seen(connected: Set<Long>): Map<Long, String> {
        val to = toPersonId ?: return emptyMap()
        if (converting && (convertedMinor ?: 0L) <= 0L) return emptyMap()
        val notes = com.kg.merapaisa.data.moveNotes(fromName, toName, conversion, note.trim())
        return listOf(fromPersonId to notes.from, to to notes.onto).filter { (id, _) -> id in connected }
            .associate { (id, words) -> id to (says[id] ?: words) }
    }

    /** The same as it is sent. Cleared, it says only that something was moved, and never falls back to what was cleared. */
    fun told(connected: Set<Long>): Map<Long, String> = seen(connected).mapValues { (_, words) -> words.trim().ifEmpty { MOVED } }

    /** Another amount. Words typed for someone go only if they give the figure it was converted to, which is no longer right. */
    fun withAmount(typed: String): MoveDebtFlowState = copy(amount = typed, problem = null, says = says.without(conversion))

    private fun Map<Long, String>.without(gone: String?) = if (gone.isNullOrEmpty()) this else filterValues { !it.contains(gone, ignoreCase = true) }

    /** With somebody picked, asking for their currency's rate if it is needed and not yet known. */
    fun picking(personId: Long, personCurrency: String, name: String = ""): MoveDebtFlowState {
        // What was typed for the one picked before goes, and so does anything that names them.
        val kept = if (personId == toPersonId) says else says.without(conversion).without(toName).filterKeys { it == fromPersonId }
        val picked = copy(toPersonId = personId, toName = name, toCurrency = personCurrency, says = kept, problem = null)
        val needed = picked.converting && personCurrency !in rates && noRateFor != personCurrency
        return if (needed) picked.copy(askingRateFor = personCurrency) else picked
    }

    /** "Try again": the one way a rate is asked for twice. */
    fun askingAgain(): MoveDebtFlowState =
        if (rateMissing) copy(askingRateFor = toCurrency, noRateFor = null) else this

    /** A rate came back for [to], or null when it didn't. */
    fun withRate(to: String, rate: Double?): MoveDebtFlowState = copy(
        rates = if (rate == null || to in rates) rates else rates + (to to rate),
        askingRateFor = askingRateFor.takeIf { it != to },
        noRateFor = if (rate == null) to else noRateFor.takeIf { it != to }
    )

    companion object {
        /** What someone reads about a move that nothing more is said about. */
        const val MOVED = "Moved"
    }
}
