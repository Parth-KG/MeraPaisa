package com.kg.merapaisa.ui.connect

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.kg.merapaisa.BuildConfig
import com.kg.merapaisa.data.AppDatabase
import com.kg.merapaisa.data.MAX_NAME_CHARS
import com.kg.merapaisa.data.Person
import com.kg.merapaisa.data.claimedNameForDisplay
import com.kg.merapaisa.data.initialsOf
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.data.normaliseCurrency
import com.kg.merapaisa.data.typedUpTo
import com.kg.merapaisa.repository.PersonRepository
import com.kg.merapaisa.sync.Gate
import com.kg.merapaisa.sync.Outcome
import com.kg.merapaisa.sync.Stepped
import com.kg.merapaisa.sync.SyncGraph
import com.kg.merapaisa.sync.crypto.deviceIdOf
import com.kg.merapaisa.sync.pairing.InviteKind
import com.kg.merapaisa.sync.pairing.InviteState
import com.kg.merapaisa.sync.pairing.Invited
import com.kg.merapaisa.sync.pairing.LinkRead
import com.kg.merapaisa.sync.pairing.PairLink
import com.kg.merapaisa.sync.pairing.at
import com.kg.merapaisa.sync.pairing.connectingUntil
import com.kg.merapaisa.sync.pairing.isOn
import com.kg.merapaisa.sync.pairing.other
import com.kg.merapaisa.sync.rules.Dispute
import com.kg.merapaisa.sync.rules.Refusal
import com.kg.merapaisa.sync.rules.Side
import com.kg.merapaisa.sync.rules.Stage
import com.kg.merapaisa.sync.store.ChannelRow
import com.kg.merapaisa.sync.store.InviteRow
import com.kg.merapaisa.sync.store.NOBODY
import com.kg.merapaisa.sync.store.toRow
import com.kg.merapaisa.ui.dialogs.hueForName
import com.kg.merapaisa.widget.WidgetLedgerNotifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Connecting with someone. What has happened is read from the database, so a sheet that is closed, or an app
 * that is, finds it as it was; only what is being typed or chosen is kept here.
 */
class ConnectViewModel(application: Application) : AndroidViewModel(application) {

    private val db = AppDatabase.getDatabase(application)
    private val graph = SyncGraph.get(application)
    private val notifier = WidgetLedgerNotifier(application)
    private val people = PersonRepository(db.personDao(), notifier)

    private val invites = db.syncDao().watchInvites().stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val channels = db.syncDao().watchChannels().stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Everything this phone shares with anyone. Null with nobody connected, ever. */
    val phone = graph.store.watch().flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** The same, by person. Someone whose connection has ended is here while something is left to settle. */
    private val sides = phone.map { phone -> phone?.sides?.values.orEmpty().filter { it.personId != NOBODY }.associateBy { it.personId } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** What Balances says beside each person. */
    val attention = sides.map { sides -> sides.mapNotNull { (id, side) -> attentionOf(side)?.let { id to it } }.toMap() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** Why something may not have gone yet. */
    val lastTurn = graph.lastTurn

    /** Everyone connected, for their menus. */
    val connected = sides.map { sides -> sides.filterValues { it.connected }.keys }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** Everyone a connection is being made with, and until when: their currency stays as both phones said. */
    val connectingWith = invites.map { rows ->
        rows.orEmpty().mapNotNull { row -> row.connectingUntil()?.let { row.personId to it } }.groupBy({ it.first }, { it.second }).mapValues { it.value.max() }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** The person the sheet is open for, with what isn't in the database. */
    private data class Open(
        val personId: Long, val name: String, val entryCount: Int, val yourName: String, val asksName: Boolean,
        /** They were connected when it was opened. */
        val steady: Boolean = false,
        /** "Connect again": a new QR or link for someone connected. */
        val again: Boolean = false,
        val busy: ConnectAct? = null, val problem: ConnectProblem? = null, val link: PairLink? = null
    )

    private val open = MutableStateFlow<Open?>(null)

    val sheet = combine(open, invites, channels, sides) { open, invites, channels, sides ->
        open?.let {
            ConnectSheetState(
                it.personId, it.name, it.entryCount, it.yourName, it.asksName,
                stepFor(it, invites.orEmpty().lastOrNull { row -> row.personId == it.personId && row.at != InviteState.Dropping }, channels.orEmpty(), sides[it.personId]),
                it.busy, it.problem
            )
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _opening = MutableStateFlow<OpeningState?>(null)
    val opening = _opening.asStateFlow()

    /** Questions this person closed without answering, until the app is opened again. */
    private val later = HashSet<String>()

    init {
        // Someone opened a link made here, perhaps while the app was closed.
        viewModelScope.launch {
            invites.collect { rows ->
                val asking = rows.orEmpty().firstOrNull { it.at == InviteState.Asking && it.inviteId !in later } ?: return@collect
                if (open.value == null && _opening.value == null) openFor(asking.personId)
            }
        }
    }

    private fun stepFor(open: Open, row: InviteRow?, channels: List<ChannelRow>, side: Side?): ConnectStep = when (row?.at) {
        null -> when {
            side?.leaving == true -> ConnectStep.Leaving
            !isConnected(open.personId, channels) -> ConnectStep.Start
            open.again -> ConnectStep.Again
            else -> connected(side, open.steady, notify = channels.none { it.personId == open.personId && !it.notify })
        }
        InviteState.Open ->
            if (row.kind == InviteKind.Qr.code) ConnectStep.Qr(row.inviteId, open.link?.takeIf { it.inviteId == row.inviteId }?.write(BuildConfig.PAIR_LINK))
            else ConnectStep.Sent(row.inviteId, row.expiresAt)
        InviteState.Asking -> ConnectStep.Asked(row.inviteId, claimedNameForDisplay(row.other!!.name), byQr = row.kind == InviteKind.Qr.code, again = isConnected(open.personId, channels))
        InviteState.Accepting -> ConnectStep.Answered(yes = true)
        InviteState.Declining -> ConnectStep.Answered(yes = false)
        InviteState.Joining -> ConnectStep.Waiting(row.inviteId, sent = false)
        InviteState.Waiting -> ConnectStep.Waiting(row.inviteId, sent = true)
        InviteState.Dropping -> ConnectStep.Start
        InviteState.Used, InviteState.Late, InviteState.Declined, InviteState.Unanswered, InviteState.Cancelled, InviteState.TooMany ->
            ConnectStep.Over(row.inviteId, row.at, row.expiresAt)
    }

    private fun isConnected(personId: Long, channels: List<ChannelRow>) = channels.any { it.personId == personId && it.isOn }

    private fun connected(side: Side?, steady: Boolean, notify: Boolean): ConnectStep.Connected = when {
        side == null || side.comparing -> ConnectStep.Connected(comparing = true, steady = steady, notify = notify)
        else -> {
            val shared = side.shown.entries.values
            val closings = shared.mapNotNull { it.closing?.uid }.toSet()
            ConnectStep.Connected(
                matched = shared.count { it.counting != null },
                compared = side.compared, steady = steady,
                onlyHere = side.alone.keys.count { it !in closings && !side.isClosed(it) },
                disputed = shared.count { it.open }, changeDisputed = shared.any { it.dispute == Dispute.Change }, heardAt = side.heardAt,
                notify = notify
            )
        }
    }

    // --- The sheet -----------------------------------------------------------------------------

    /** "Connect with Asha" and "Your connection with Asha" from the menu, or their question when it comes. */
    fun openFor(personId: Long, again: Boolean = false) {
        viewModelScope.launch {
            val person = db.personDao().getPersonNow(personId) ?: return@launch
            val yourName = yourName()
            open.value = Open(
                personId, person.name, db.personDao().getTransactionsForPersonNow(personId).size,
                yourName.orEmpty(), asksName = yourName == null,
                steady = isConnected(personId, db.syncDao().channels()), again = again
            )
            val shown = db.syncDao().invites().lastOrNull { it.personId == personId && it.mine && it.at == InviteState.Open }
            if (shown != null) readLink(shown.inviteId)
        }
    }

    /** "You" is what the app calls you until you say otherwise, and means nothing on anyone else's phone. */
    private suspend fun yourName(): String? = people.self().name.trim().takeUnless { it.isEmpty() || it == "You" }

    private suspend fun readLink(inviteId: String) {
        val link = graph.linkOf(inviteId) ?: return
        open.update { it?.copy(link = link) }
    }

    fun setYourName(name: String) = open.update { it?.copy(yourName = typedUpTo(name, MAX_NAME_CHARS)) }

    fun closeSheet() {
        sheetInvite()?.let { if (it.at == InviteState.Asking) later += it.inviteId }
        sheet.value?.let { now -> if ((now.step as? ConnectStep.Connected)?.let { !it.steady && it.compared != null } == true) comparedRead(now.personId) }
        open.value = null
    }

    private fun sheetInvite(): InviteRow? =
        open.value?.let { open -> invites.value.orEmpty().lastOrNull { it.personId == open.personId && it.at != InviteState.Dropping } }

    /** "Send a link", "Show a QR" and "Make a new one". [onMessage] gets the words to send, with the link in them. */
    fun make(kind: InviteKind, onMessage: (String) -> Unit) = act(kind.act) { open ->
        val name = open.yourName.trim()
        // Where they were already connected when this was made, it stays so until both say yes to the new one.
        val again = sheet.value?.step != ConnectStep.Start
        people.renameSelf(name)
        when (val made = graph.pair { invite(it, open.personId, kind, name, again) }) {
            is Stepped.No -> ConnectProblem.Relay(made.why)
            is Stepped.Done -> when (val invited = made.value) {
                is Invited.Ok -> {
                    this.open.update { it?.copy(link = invited.link) }
                    if (kind == InviteKind.Link) onMessage(messageOf(open.name, invited.link))
                    null
                }
                Invited.TooManyToday -> ConnectProblem.TooManyToday
                Invited.TooManyConnections -> ConnectProblem.TooManyConnections
                // The sheet shows who has to be answered, or that they are connected by now.
                Invited.AnswerFirst, Invited.NotNow -> null
            }
        }
    }

    /** The same link once more, for a message that was never sent. */
    fun sendAgain(onMessage: (String) -> Unit) {
        val open = open.value ?: return
        open.link?.let { onMessage(messageOf(open.name, it)) }
    }

    private fun messageOf(name: String, link: PairLink) =
        ConnectWords.message(name, link.write(BuildConfig.PAIR_LINK), link.expiresAt, System.currentTimeMillis())

    /** "Stop showing it". Closes the sheet, unless someone opened it a moment before. */
    fun stopShowing() = act(ConnectAct.Stop) {
        val shown = sheetInvite() ?: return@act null.also { open.value = null }
        when (val stopped = graph.pair { withdraw(it, shown.inviteId) }) {
            is Stepped.No -> ConnectProblem.Relay(stopped.why)
            is Stepped.Done -> null.also { if (stopped.value) open.value = null }
        }
    }

    fun answer(yes: Boolean) = act(if (yes) ConnectAct.Yes else ConnectAct.No) {
        val asked = sheetInvite()?.takeIf { it.at == InviteState.Asking } ?: return@act null
        val answered = graph.pair { answer(it, asked.inviteId, yes) }
        if (!yes) open.value = null
        // It is kept, and goes out by itself. Only before that is there something to say.
        if (answered is Stepped.No && db.syncDao().invite(asked.inviteId)?.at == InviteState.Asking) ConnectProblem.Relay(answered.why) else null
    }

    /** "Stop waiting". */
    fun stopWaiting() = act(ConnectAct.Stop) {
        val row = sheetInvite() ?: return@act null
        graph.pair { drop(it, row.inviteId) }
        open.value = null
        null
    }

    /** They have read that it came to nothing. */
    fun readOver() {
        val row = sheetInvite() ?: return
        open.value = null
        viewModelScope.launch { if (row.at.over) db.syncDao().deleteInvite(row.inviteId) }
    }

    // --- A connection that is there ------------------------------------------------------------

    fun compareAgain() { tap(open.value?.personId ?: return) { compare(it) } }

    fun connectAgain() = open.update { it?.copy(again = true, problem = null) }

    fun remove() {
        val personId = open.value?.personId ?: return
        open.value = null
        tap(personId) { remove(it) }
    }

    fun endRead(personId: Long) = tap(personId) { endRead(it) }

    private fun act(act: ConnectAct, step: suspend (Open) -> ConnectProblem?) {
        val now = open.value ?: return
        if (now.busy != null) return
        open.value = now.copy(busy = act, problem = null)
        viewModelScope.launch {
            val problem = step(now)
            open.update { it?.copy(busy = null, problem = problem) }
        }
    }

    /** Runs while a sheet waits for the other phone: every few seconds with a QR on screen, less often with a link sent. */
    suspend fun keepLooking(everyMs: Long) {
        while (true) {
            if (sheet.value?.step is ConnectStep.Connected) graph.sync() else graph.look()
            delay(everyMs)
        }
    }

    // --- Notifications -------------------------------------------------------------------------

    /** Whose name to ask with, whether this phone may tell of what others record. Null where it needn't be asked. */
    val asksToNotify = combine(graph.notifications.unasked, connected, people.personsWithBalances(), sheet, _opening) { unasked, connected, persons, sheet, opening ->
        if (!unasked || sheet != null || opening != null) null else persons.firstOrNull { it.id in connected }?.name
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun askedToNotify() = graph.notifications.asked()

    fun notify(on: Boolean) {
        val personId = open.value?.personId ?: return
        viewModelScope.launch { db.syncDao().setNotify(personId, on) }
    }

    /** Whose history or connection is in front. What they do shows there, and needs no notification. */
    fun reading(personId: Long, on: Boolean) = graph.notifications.reading(personId, on)

    // --- Everyone, in Settings ------------------------------------------------------------------

    val connections = combine(phone, channels, people.personsWithBalances()) { phone, channels, persons ->
        connectedPeopleOf(phone, channels.orEmpty(), persons, System.currentTimeMillis())
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ConnectedPeople())

    private val _naming = MutableStateFlow<NamingState?>(null)

    /** Saying who a connection is with, after a backup has left it with nobody. */
    val naming = _naming.asStateFlow()

    fun openNaming(them: Nameless) {
        _naming.value = NamingState(them)
        viewModelScope.launch {
            val taken = connectedNow()
            val match = people.personsForImport().firstOrNull {
                it.id !in taken && it.name.trim().equals(them.name.trim(), ignoreCase = true) && normaliseCurrency(it.currency) == them.currency
            } ?: return@launch
            _naming.update { if (it?.them == them && it.personId == null && it.newName == null) it.copy(personId = match.id) else it }
        }
    }

    fun closeNaming() { _naming.value = null }

    fun nameAs(personId: Long) = _naming.update { it?.copy(personId = personId, newName = null, refused = false) }

    fun nameAsNew(name: String) = _naming.update { it?.copy(personId = null, newName = typedUpTo(name, MAX_NAME_CHARS), refused = false) }

    fun connectNamed() {
        val now = _naming.value?.takeIf { it.canConnect } ?: return
        _naming.value = now.copy(busy = true)
        viewModelScope.launch {
            val personId = now.personId ?: addPerson(now.newName!!.trim(), now.them.currency)
            if (!graph.restoring.link(now.them.channelId, personId)) {
                _naming.value = NamingState(now.them, refused = true)
                return@launch
            }
            _naming.value = null
            notifier.onLedgerChanged()
            openFor(personId)
            graph.sync()
        }
    }

    fun removeNameless() {
        val now = _naming.value ?: return
        _naming.value = null
        viewModelScope.launch {
            graph.restoring.remove(now.them.channelId)
            graph.sync()
        }
    }

    // --- The two histories ---------------------------------------------------------------------

    /** The gate says by itself why something couldn't be done. */
    private fun tap(personId: Long, step: suspend Gate.(Long) -> Outcome) {
        viewModelScope.launch {
            graph.gate.step(personId)
            notifier.onLedgerChanged()
        }
    }

    // --- An entry both have --------------------------------------------------------------------

    /** What a line of someone's history offers. "Fix it" opens a sheet first, and ends in [fix]. */
    fun take(personId: Long, action: LineAction) = tap(action.about ?: personId) {
        when (action.step) {
            Step.Dispute -> dispute(it, action.id, whole = true)
            Step.DisputeChange -> dispute(it, action.id, whole = false)
            Step.Accept -> accept(it, action.id)
            Step.Withdraw -> withdraw(it, action.id)
            Step.AddForBoth -> addForBoth(it, action.id)
            Step.SameOne -> sayTheSame(it, theirs = action.id, mine = action.mine)
            Step.Count -> settleHere(it, action.id, count = true)
            Step.Drop -> settleHere(it, action.id, count = false)
            Step.Fix -> Outcome.Done
        }
    }

    fun fix(personId: Long, uid: String, to: Transaction) = tap(personId) { fix(it, uid, to.toRow()) }

    /** They have read what came to nothing. */
    fun heardOf(personId: Long, changes: Set<String>) = tap(personId) { heardOf(it, changes) }

    /** They have read what comparing did. */
    fun comparedRead(personId: Long) = tap(personId) { comparedRead(it) }

    fun sayWhyNot(personId: Long, why: Refusal) = graph.refuse(personId, why)

    /** Why the last tap wrote nothing, and whom that is about. */
    val refused = combine(graph.refused, people.personsWithBalances()) { refused, persons ->
        refused?.let { it.why to (persons.firstOrNull { person -> person.id == it.personId }?.name ?: "them") }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun readRefusal() = graph.readRefusal()

    // --- Opening a link ------------------------------------------------------------------------

    fun paste() { _opening.value = OpeningState.Pasting() }

    fun setPasted(text: String) = _opening.update { (it as? OpeningState.Pasting)?.copy(text = text) ?: it }

    fun closeOpening() { _opening.value = null }

    /** True when there is a link for connecting in [text], which is then opened. An update link isn't one. */
    fun opens(text: String): Boolean {
        val read = PairLink.read(text, BuildConfig.PAIR_LINK) ?: return false
        when (read) {
            LinkRead.Damaged -> _opening.value = OpeningState.Unreadable(BadLink.Damaged)
            LinkRead.Newer -> _opening.value = OpeningState.Unreadable(BadLink.Newer)
            is LinkRead.Ok -> viewModelScope.launch { choose(read.link) }
        }
        return true
    }

    fun openPasted() {
        val text = (_opening.value as? OpeningState.Pasting)?.text ?: return
        if (!opens(text)) _opening.value = OpeningState.Unreadable(BadLink.NotALink)
    }

    private suspend fun choose(link: PairLink) {
        val dao = db.syncDao()
        val known = dao.invite(link.inviteId)
        val them = deviceIdOf(link.signingKey)
        when {
            known?.mine == true || graph.isOwn(link) -> return _opening.update { OpeningState.Unreadable(BadLink.Own) }
            // Opened before, so this only shows how it stands.
            known != null -> {
                _opening.value = null
                return openFor(known.personId)
            }
        }
        suspend fun isSamePhone() = dao.channels().any { it.isOn && it.peerDeviceId == them && it.currency == link.currency }
        // They may have removed the connection a moment ago, and this phone hasn't heard.
        if (isSamePhone()) graph.sync()
        if (isSamePhone()) return _opening.update { OpeningState.Unreadable(BadLink.SamePhone) }
        val connected = connectedNow()
        val match = people.personsForImport().filter {
            it.name.trim().equals(link.name.trim(), ignoreCase = true) && normaliseCurrency(it.currency) == link.currency
        }.minByOrNull { it.id in connected }
        val yourName = yourName()
        _opening.value = OpeningState.Choosing(
            link, personId = match?.id, newName = if (match == null) claimedNameForDisplay(link.name) else null,
            entryCount = match?.let { countOf(it.id) } ?: 0, again = match?.id in connected, yourName = yourName.orEmpty(), asksName = yourName == null
        )
    }

    private suspend fun connectedNow(): Set<Long> = db.syncDao().channels().filter { it.isOn }.mapNotNull { it.personId }.toSet()

    private suspend fun countOf(personId: Long) = db.personDao().getTransactionsForPersonNow(personId).size

    private fun choosing(change: (OpeningState.Choosing) -> OpeningState.Choosing) =
        _opening.update { (it as? OpeningState.Choosing)?.let(change) ?: it }

    fun choosePerson(personId: Long) {
        choosing { it.copy(personId = personId, newName = null, entryCount = 0, again = false, problem = null) }
        viewModelScope.launch {
            val entries = countOf(personId)
            val again = personId in connectedNow()
            choosing { if (it.personId == personId) it.copy(entryCount = entries, again = again) else it }
        }
    }

    fun chooseNew(name: String) = choosing { it.copy(personId = null, newName = typedUpTo(name, MAX_NAME_CHARS), entryCount = 0, again = false, problem = null) }

    fun setYourNameHere(name: String) = choosing { it.copy(yourName = typedUpTo(name, MAX_NAME_CHARS)) }

    /** "Connect", on the phone that opened the link. */
    fun connect() {
        val now = (_opening.value as? OpeningState.Choosing)?.takeIf { it.canConnect } ?: return
        choosing { it.copy(busy = true, problem = null) }
        viewModelScope.launch {
            val personId = now.personId ?: addPerson(now.newName!!.trim(), now.link.currency)
            // Chosen from here on, so a second try doesn't add them twice.
            choosing { it.copy(personId = personId, newName = null) }
            people.renameSelf(now.yourName)
            val joined = graph.pair { join(it, now.link, personId, now.yourName.trim(), now.again) }
            val problem = when {
                // On its way, or there already: the sheet says which.
                db.syncDao().invite(now.link.inviteId) != null || db.syncDao().channels().any { it.isOn && it.personId == personId && it.peerDeviceId == deviceIdOf(now.link.signingKey) } -> null
                joined is Stepped.No -> ConnectProblem.Relay(joined.why)
                else -> (joined as Stepped.Done).value?.let { ConnectProblem.Refused(it) }
            }
            choosing { it.copy(busy = false, problem = problem) }
            if (problem == null) {
                _opening.value = null
                openFor(personId)
            }
        }
    }

    private suspend fun addPerson(name: String, currency: String): Long = people.addPerson(
        Person(name = name, pfpValue = initialsOf(name), pfpColor = hueForName(name), sortOrder = people.nextSortOrder(), currency = currency)
    )
}
