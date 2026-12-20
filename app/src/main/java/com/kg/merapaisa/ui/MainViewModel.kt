package com.kg.merapaisa.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.core.net.toUri
import androidx.lifecycle.viewModelScope
import com.kg.merapaisa.CurrencyStore
import com.kg.merapaisa.data.AppDatabase
import com.kg.merapaisa.data.Person
import com.kg.merapaisa.data.PersonWithBalance
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.data.appendAmountKey
import com.kg.merapaisa.data.buildLedgerCsv
import com.kg.merapaisa.data.ImportOutcome
import com.kg.merapaisa.data.PayloadResult
import com.kg.merapaisa.data.SharePayload
import com.kg.merapaisa.data.buildPersonSummary
import com.kg.merapaisa.data.MoveDebtResult
import com.kg.merapaisa.data.buildShareLink
import com.kg.merapaisa.data.claimedNameForDisplay
import com.kg.merapaisa.AppPhotoStore
import com.kg.merapaisa.UpiStore
import com.kg.merapaisa.BackupStore
import com.kg.merapaisa.BuildConfig
import com.kg.merapaisa.FirstOpenStore
import com.kg.merapaisa.ui.backup.notInTheBackup
import com.kg.merapaisa.ui.whatsnew.FirstOpen
import com.kg.merapaisa.ui.whatsnew.firstOpen
import com.kg.merapaisa.ui.whatsnew.seenAfter
import com.kg.merapaisa.backup.AutoExportWorker
import com.kg.merapaisa.backup.BackupWriter
import com.kg.merapaisa.update.UpdateCheck
import com.kg.merapaisa.update.UpdateInstaller
import com.kg.merapaisa.update.UpdateStatus
import com.kg.merapaisa.update.UpdateStore
import java.io.File
import com.kg.merapaisa.data.BackupResult
import com.kg.merapaisa.data.BackupSnapshot
import com.kg.merapaisa.data.CsvImportResult
import com.kg.merapaisa.data.RestoreMode
import com.kg.merapaisa.data.backupFileName
import com.kg.merapaisa.data.buildShareMessage
import com.kg.merapaisa.data.decodeBackup
import com.kg.merapaisa.data.readLedgerCsv
import com.kg.merapaisa.repository.BackupRepository
import com.kg.merapaisa.repository.toSnapshot
import com.kg.merapaisa.data.decodePayload
import com.kg.merapaisa.data.encodePayload
import com.kg.merapaisa.data.extractPayloadBlob
import com.kg.merapaisa.ui.format.amountString
import com.kg.merapaisa.data.normaliseCurrency
import com.kg.merapaisa.deleteProfilePhoto
import com.kg.merapaisa.network.ExchangeRateApi
import com.kg.merapaisa.repository.GroupDetail
import com.kg.merapaisa.repository.GroupRepository
import com.kg.merapaisa.repository.PersonRepository
import com.kg.merapaisa.sync.SyncGraph
import com.kg.merapaisa.widget.WidgetLedgerNotifier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Holds screen state and orchestrates. Database work belongs to [PersonRepository] and network
 * work to [ExchangeRateApi]; nothing here takes a Context or sends a broadcast.
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val graph = SyncGraph.get(application)

    private val repository = PersonRepository(
        dao = AppDatabase.getDatabase(application).personDao(),
        notifier = WidgetLedgerNotifier(application),
        gate = graph.gate
    )
    private val groupRepository = GroupRepository(
        groupDao = AppDatabase.getDatabase(application).groupDao(),
        personDao = AppDatabase.getDatabase(application).personDao(),
        notifier = WidgetLedgerNotifier(application),
        gate = graph.gate
    )
    private val backupRepository = BackupRepository(
        db = AppDatabase.getDatabase(application),
        personDao = AppDatabase.getDatabase(application).personDao(),
        groupDao = AppDatabase.getDatabase(application).groupDao(),
        notifier = WidgetLedgerNotifier(application),
        photos = AppPhotoStore(application),
        connections = graph.restoring
    )
    private val exchangeRates = ExchangeRateApi()

    /** Your own UPI ID, from Settings, or null when it is not set. */
    val myUpiId = UpiStore.myUpiId(application)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /**
     * Writes your own UPI ID. Only called once the phone's fingerprint, face or screen lock has
     * been passed, or, on a phone with no screen lock, once the change has been confirmed.
     */
    fun setMyUpiId(id: String?) {
        viewModelScope.launch { UpiStore.setMyUpiId(getApplication(), id) }
    }

    // --- Show QR to pay you (v3.6.0) ---

    fun openPayQr(personId: Long) = _uiState.update { it.copy(payQrPersonId = personId) }

    /**
     * Closes "Show QR to pay you". If they paid, the full amount is recorded now with the UPI mark;
     * otherwise nothing is recorded and nothing is left to ask about (a part payment goes through
     * Settle up, without the mark).
     */
    fun closePayQr(person: PersonWithBalance, paid: Boolean) {
        // Records once per opening of the sheet: a second call finds it already closed.
        var wasOpen = false
        _uiState.update { wasOpen = it.payQrPersonId == person.id; it.copy(payQrPersonId = null) }
        if (!wasOpen || !paid || person.balanceMinor <= 0) return
        viewModelScope.launch {
            repository.recordEntries(listOf(Transaction(personId = person.id, amountMinor = -person.balanceMinor, paidByUpi = true)))
        }
    }

    /** Your name for a UPI app to show, or null while the self row is still just "You". */
    suspend fun myNameForUpi(): String? = repository.self().name.trim().takeUnless { it.isEmpty() || it == "You" }
    private val updates = UpdateCheck()

    // null until the first read comes back, so the screen can tell "nobody here" from "not
    // loaded yet". Treating the two alike showed "No one here yet" for a moment on every launch.
    private val groupsOrNull = groupRepository.groupSummaries()
        .map<List<com.kg.merapaisa.data.GroupSummary>, List<com.kg.merapaisa.data.GroupSummary>?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val groups = groupsOrNull.map { it.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Archived groups, for the collapsed section at the bottom of the Groups tab (v3.7.0). */
    val archivedGroups = groupRepository.archivedGroupSummaries()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun setGroupArchived(groupId: Long, archived: Boolean) {
        viewModelScope.launch { groupRepository.setArchived(groupId, archived) }
    }

    private val personsOrNull = repository.personsWithBalances()
        .map<List<PersonWithBalance>, List<PersonWithBalance>?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val persons = personsOrNull.map { it.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Both lists have been read at least once. */
    val ledgerReady = combine(personsOrNull, groupsOrNull) { p, g -> p != null && g != null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState = _uiState.asStateFlow()

    // --- The first open: the walkthrough, or "What's new" (v3.8.0) ---

    init {
        // Decided once, as soon as the ledger is unlocked, which is when this ViewModel is made.
        // Before a held share link can be confirmed, too, so someone who arrived by a link is still
        // a first run: the link goes first, and the walkthrough once it is done.
        viewModelScope.launch {
            val context = getApplication<Application>()
            val current = BuildConfig.VERSION_CODE
            val lastSeen = FirstOpenStore.lastSeen(context)
            val hasData = lastSeen == null && (repository.hasAnyoneButYou() || groupRepository.hasAnyGroup())
            when (val open = firstOpen(lastSeen, hasData, current)) {
                FirstOpen.Walkthrough -> _uiState.update { it.copy(walkthrough = WalkthroughOrigin.FirstRun) }
                is FirstOpen.News -> _uiState.update { it.copy(whatsNew = open.whatsNew) }
                FirstOpen.Nothing -> {
                    FirstOpenStore.markSeen(context, seenAfter(open, current))
                    _uiState.update { it.copy(firstOpenDone = true) }
                }
            }
        }
    }

    /** "How Mera Paisa works" from Settings, or "Show me how it works" from What's new. */
    fun openWalkthrough(origin: WalkthroughOrigin) = _uiState.update { it.copy(walkthrough = origin) }

    /** Skip, Start, or Back from the first page. A first run is remembered as seen from here. */
    fun closeWalkthrough() {
        val origin = _uiState.value.walkthrough ?: return
        _uiState.update { it.copy(walkthrough = null, firstOpenDone = true) }
        if (origin == WalkthroughOrigin.FirstRun) {
            viewModelScope.launch {
                FirstOpenStore.markSeen(getApplication(), seenAfter(FirstOpen.Walkthrough, BuildConfig.VERSION_CODE))
            }
        }
    }

    /** What's new read, remembered as seen; [showWalkthrough] goes on to the walkthrough. */
    fun closeWhatsNew(showWalkthrough: Boolean) {
        val news = _uiState.value.whatsNew ?: return
        _uiState.update {
            it.copy(
                whatsNew = null,
                walkthrough = if (showWalkthrough) WalkthroughOrigin.WhatsNew else null,
                firstOpenDone = !showWalkthrough
            )
        }
        viewModelScope.launch {
            FirstOpenStore.markSeen(getApplication(), seenAfter(FirstOpen.News(news), BuildConfig.VERSION_CODE))
        }
    }

    /** Set while a currency conversion is in flight, so the edit dialog can block its save. */
    private val _converting = MutableStateFlow(false)
    val converting = _converting.asStateFlow()

    /** Surfaced in the edit dialog when a conversion fails, instead of silently doing nothing. */
    private val _conversionError = MutableStateFlow<String?>(null)
    val conversionError = _conversionError.asStateFlow()

    // --- screen state ---

    fun selectTab(tab: Tab) = _uiState.update {
        it.copy(tab = tab, selectedId = null, input = "")
    }

    /**
     * Moves to [tab] without letting go of the person whose keypad is open, so the tab can follow
     * them when an entry takes their balance across zero.
     */
    fun followToTab(tab: Tab) = _uiState.update { it.copy(tab = tab) }

    fun togglePerson(personId: Long) = _uiState.update {
        val next = if (it.selectedId == personId) null else personId
        it.copy(selectedId = next, input = "")
    }

    fun clearSelection() = _uiState.update { it.copy(selectedId = null, input = "", note = "") }

    fun onKeyPress(key: String) = _uiState.update { it.copy(input = appendAmountKey(it.input, key)) }

    fun setNote(note: String) = _uiState.update { it.copy(note = note) }

    fun toggleNoteField() = _uiState.update { it.copy(showNote = !it.showNote) }

    fun showAddDialog(show: Boolean) = _uiState.update { it.copy(showAddDialog = show) }

    /**
     * Detail for whichever group is open, recomputed whenever its expenses change.
     *
     * [distinctUntilChanged] is what keeps "whenever its expenses change" true. Every field of
     * [MainUiState] shares one flow, so a tab switch, a numpad key or a dialog opening all
     * re-emit the same `openGroupId`. Without the filter each of those restarted
     * `groupDetail`, re-running its three Room queries for a group that had not changed.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val openGroup = _uiState
        .map { it.openGroupId }
        .distinctUntilChanged()
        .flatMapLatest { id -> if (id == null) flowOf(null) else groupRepository.groupDetail(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val _selfId = MutableStateFlow(0L)
    val selfId = _selfId.asStateFlow()

    init {
        // Followed rather than read once: a Replace restore gives "you" a new id.
        viewModelScope.launch { groupRepository.selfIds().collect { _selfId.value = it } }
    }

    fun openGroup(groupId: Long?) = _uiState.update {
        it.copy(openGroupId = groupId, showAddExpenseDialog = false, showSettleUp = false, moveToLedger = null, lastMove = null)
    }

    fun showAddExpenseDialog(show: Boolean) = _uiState.update { it.copy(showAddExpenseDialog = show) }

    fun showSettleUp(show: Boolean) = _uiState.update { it.copy(showSettleUp = show) }

    fun addExpense(description: String, amountMinor: Long, paidByPersonId: Long, sharesByPerson: Map<Long, Long>) {
        val groupId = _uiState.value.openGroupId ?: return
        viewModelScope.launch {
            groupRepository.addExpense(groupId, description, amountMinor, paidByPersonId, sharesByPerson)
            _uiState.update { it.copy(showAddExpenseDialog = false) }
        }
    }

    fun editExpense(expenseId: Long, description: String, amountMinor: Long, paidByPersonId: Long, sharesByPerson: Map<Long, Long>) {
        viewModelScope.launch {
            groupRepository.editExpense(expenseId, description, amountMinor, paidByPersonId, sharesByPerson)
        }
    }

    fun recordTransfer(fromPersonId: Long, toPersonId: Long, amountMinor: Long) {
        val groupId = _uiState.value.openGroupId ?: return
        viewModelScope.launch { groupRepository.recordTransfer(groupId, fromPersonId, toPersonId, amountMinor) }
    }

    // --- Moving your part of a group to your ledger (v3.7.0) ---

    /**
     * Opens the confirm sheet for the open group: one line per payment of Settle up's that involves
     * you, in the group's currency, and, for anyone kept in another currency, the entry their ledger
     * would get at today's rate. Nothing is written yet.
     */
    fun openMoveToLedger() {
        val detail = openGroup.value ?: return
        val groupId = _uiState.value.openGroupId ?: return
        val self = _selfId.value
        val pairs = com.kg.merapaisa.data.moveLinesFor(detail.transfers, self)
        if (pairs.isEmpty()) return
        val people = persons.value.associateBy { it.id }
        val lines = pairs.map { (id, amount) ->
            val person = people[id]
            MoveLineState(
                personId = id,
                name = person?.name ?: detail.members.firstOrNull { it.id == id }?.name ?: "Someone",
                currency = com.kg.merapaisa.data.normaliseCurrency(person?.currency ?: groupCurrency(groupId)),
                groupAmountMinor = amount,
                ledgerAmountMinor = null
            )
        }
        _uiState.update { it.copy(moveToLedger = MoveFlowState(groupId, lines, converting = true)) }
        convertMoveLines()
    }

    private fun groupCurrency(groupId: Long): String =
        (groups.value + archivedGroups.value).firstOrNull { it.group.id == groupId }?.group?.currency ?: "INR"

    /** Works out each ledger entry, at today's rate where the currencies differ. */
    private fun convertMoveLines() {
        val flow = _uiState.value.moveToLedger ?: return
        val from = com.kg.merapaisa.data.normaliseCurrency(groupCurrency(flow.groupId))
        viewModelScope.launch {
            val converted = flow.lines.map { line ->
                if (line.ledgerAmountMinor != null) return@map line
                val magnitude = if (line.currency == from) {
                    kotlin.math.abs(line.groupAmountMinor)
                } else {
                    convertCurrency(kotlin.math.abs(line.groupAmountMinor), from, line.currency)
                }
                line.copy(ledgerAmountMinor = magnitude?.let { if (line.groupAmountMinor < 0) -it else it })
            }
            _uiState.update { state ->
                val current = state.moveToLedger
                if (current == null || current.groupId != flow.groupId) state
                else state.copy(moveToLedger = current.copy(lines = converted, converting = false))
            }
        }
    }

    /** "Try again" after a rate didn't come. */
    fun retryMoveRates() {
        _uiState.update { it.copy(moveToLedger = it.moveToLedger?.copy(converting = true)) }
        convertMoveLines()
    }

    fun closeMoveToLedger() = _uiState.update { it.copy(moveToLedger = null) }

    /**
     * Writes the move, both sides in one transaction, and offers Undo. If the group changed while
     * the sheet was open, nothing is written and the sheet works its figures out again.
     */
    fun confirmMoveToLedger(groupName: String) {
        val flow = _uiState.value.moveToLedger ?: return
        if (!flow.ready) return
        _uiState.update { it.copy(moveToLedger = flow.copy(busy = true)) }
        viewModelScope.launch {
            val lines = flow.lines.map {
                com.kg.merapaisa.data.MoveLine(it.personId, it.groupAmountMinor, it.ledgerAmountMinor ?: 0L)
            }
            val receipt = groupRepository.moveToLedger(flow.groupId, groupName, lines)
            if (receipt == null) {
                _uiState.update { it.copy(moveToLedger = null) }
                openMoveToLedger()
                _uiState.update { it.copy(moveToLedger = it.moveToLedger?.copy(groupChanged = true)) }
            } else {
                _uiState.update { it.copy(moveToLedger = null, lastMove = receipt) }
            }
        }
    }

    /** Undo in the snackbar: the move's payment rows and ledger entries go together. */
    fun undoLastMove() {
        val receipt = _uiState.value.lastMove ?: return
        _uiState.update { it.copy(lastMove = null) }
        viewModelScope.launch { groupRepository.undoMove(receipt) }
    }

    fun forgetLastMove() = _uiState.update { it.copy(lastMove = null) }

    fun deleteExpense(expenseId: Long) {
        viewModelScope.launch { groupRepository.deleteExpense(expenseId) }
    }

    fun showCreateGroupDialog(show: Boolean) = _uiState.update { it.copy(showCreateGroupDialog = show) }

    fun createGroup(name: String, currency: String, memberIds: List<Long>, simplifyDebts: Boolean) {
        viewModelScope.launch {
            groupRepository.createGroup(name, currency, memberIds, simplifyDebts)
            _uiState.update { it.copy(showCreateGroupDialog = false) }
        }
    }

    /**
     * Flips how the open group's settle-up plan is worked out.
     *
     * Writes one column. Nothing reaches the expense list: switching between the two views is not
     * an event that happened to anybody's money.
     */
    fun setSimplifyDebts(simplify: Boolean) {
        val groupId = _uiState.value.openGroupId ?: return
        viewModelScope.launch { groupRepository.setSimplifyDebts(groupId, simplify) }
    }

    fun deleteGroup(groupId: Long) {
        viewModelScope.launch { groupRepository.deleteGroup(groupId) }
    }

    fun editGroup(groupId: Long, name: String, newMemberIds: List<Long>, removedMemberIds: List<Long> = emptyList()) {
        viewModelScope.launch { groupRepository.editGroup(groupId, name, newMemberIds, removedMemberIds) }
    }

    fun showSettingsDialog(show: Boolean) = _uiState.update { it.copy(showSettingsDialog = show) }

    fun editPerson(personId: Long?) = _uiState.update { it.copy(editingPersonId = personId) }

    fun showHistory(personId: Long?) = _uiState.update { it.copy(historyPersonId = personId) }

    /** A tapped notification is about [personId]. Their history comes to the front, but never over something half typed. */
    fun openFromNotification(personId: Long) = _uiState.update {
        val typing = it.showAddExpenseDialog || it.showSettleUp || it.moveToLedger != null
        it.copy(historyPersonId = personId, showSettingsDialog = false, openGroupId = it.openGroupId.takeIf { typing })
    }

    fun confirmDelete(personId: Long?) = _uiState.update { it.copy(pendingDeleteId = personId) }

    fun confirmDeleteGroup(groupId: Long?) = _uiState.update { it.copy(pendingGroupDeleteId = groupId) }

    fun composeReminder(personId: Long?) = _uiState.update { it.copy(pendingReminderId = personId) }

    /** Splits are entered in whichever currency you last used, not in a hardcoded one. */
    fun startSplit() {
        viewModelScope.launch {
            val currency = CurrencyStore.getLastCurrency(getApplication()).first()
            _uiState.update { it.copy(split = SplitFlowState(currency = currency)) }
        }
    }

    fun cancelSplit() = _uiState.update { it.copy(split = null, selectedId = null) }

    fun updateSplit(transform: (SplitFlowState) -> SplitFlowState) = _uiState.update {
        it.copy(split = it.split?.let(transform))
    }

    // --- writes ---

    fun settlePerson(person: PersonWithBalance) {
        viewModelScope.launch {
            repository.settle(person.id)
            _uiState.update { it.copy(tab = Tab.Even, selectedId = null, input = "", note = "") }
        }
    }

    fun addPerson(
        name: String,
        pfpType: String,
        pfpValue: String,
        pfpColor: String,
        currency: String,
        onAdded: (Long) -> Unit
    ) {
        viewModelScope.launch {
            val newId = repository.addPerson(
                Person(
                    name = name,
                    pfpType = pfpType,
                    pfpValue = pfpValue,
                    pfpColor = pfpColor,
                    currency = currency,
                    sortOrder = repository.nextSortOrder()
                )
            )
            CurrencyStore.setLastCurrency(getApplication(), currency)
            onAdded(newId)
        }
    }

    /** The balance follows from the rows, so recording the entry is the whole write. */
    fun recordAmount(personId: Long, amountMinor: Long, note: String = "") {
        viewModelScope.launch { repository.recordAmount(personId, amountMinor, note) }
    }

    fun recordSplit(amountsByPerson: Map<Long, Long>, note: String) {
        viewModelScope.launch {
            repository.recordEntries(
                amountsByPerson
                    .filterValues { it != 0L }
                    .map { (personId, amountMinor) ->
                        Transaction(personId = personId, amountMinor = amountMinor, note = note)
                    }
            )
        }
    }

    fun editTransaction(transaction: Transaction) {
        viewModelScope.launch { repository.editTransaction(transaction) }
    }

    fun deleteTransaction(transaction: Transaction) {
        viewModelScope.launch { repository.deleteTransaction(transaction) }
    }

    fun clearTransactionsForPerson(personId: Long) {
        viewModelScope.launch { repository.clearTransactions(personId) }
    }

    /**
     * Saves an edit, converting the balance first when asked to. The save is only applied once
     * the conversion resolves: a failed rate lookup leaves both the amount and the currency
     * label alone and reports why, rather than relabelling money it never converted.
     */
    fun savePersonEdit(
        snapshot: PersonWithBalance,
        name: String,
        pfpType: String,
        pfpValue: String,
        pfpColor: String,
        currency: String,
        convertBalance: Boolean,
        onSaved: () -> Unit
    ) {
        viewModelScope.launch {
            _conversionError.value = null
            val currencyChanged = currency != snapshot.currency

            // Converting rewrites every entry rather than recording a correction. The balance is
            // derived from those entries, so converting them is converting the balance. It also
            // leaves a log that reads wholly in one currency instead of old amounts plus a
            // mystery adjustment. Irreversible; the dialog says so.
            //
            // The condition no longer excludes a zero balance: someone settled can still have a
            // history worth converting, and their entries would otherwise be left in the old
            // currency under a new label.
            if (convertBalance && currencyChanged) {
                _converting.value = true
                val rate = try {
                    exchangeRates.rate(snapshot.currency, currency)
                } finally {
                    _converting.value = false
                }
                if (rate == null) {
                    _conversionError.value =
                        "Couldn't get today's ${snapshot.currency} to $currency rate, so nothing " +
                        "was saved. Try again once you're online, or keep the amounts as they " +
                        "are and only change the currency."
                    return@launch
                }
                // From the currency this edit started in. A second Save landing after the first
                // had converted would otherwise convert the converted entries again.
                if (!repository.convertCurrency(snapshot.id, currency, rate, fromCurrency = snapshot.currency)) return@launch
            }

            // The edit is committed, so the photo it replaced is now unreferenced.
            if (snapshot.person.pfpType == "photo" && snapshot.person.pfpValue != pfpValue) {
                deleteProfilePhoto(getApplication(), snapshot.person.pfpValue)
            }

            repository.updatePerson(
                snapshot.person.copy(
                    name = name,
                    pfpType = pfpType,
                    pfpValue = pfpValue,
                    pfpColor = pfpColor,
                    currency = currency
                )
            )
            CurrencyStore.setLastCurrency(getApplication(), currency)
            onSaved()
        }
    }

    /**
     * Builds a CSV of the whole ledger. The file itself is written and shared by the UI, which
     * is the only layer that should be holding a Context.
     */
    fun exportLedgerCsv(onReady: (String) -> Unit) {
        viewModelScope.launch { onReady(buildLedgerCsv(repository.ledgerSnapshot())) }
    }

    /** Plain text for one person, ready to paste into a chat with them. */
    fun personSummary(person: PersonWithBalance, onReady: (String) -> Unit) {
        viewModelScope.launch {
            onReady(buildPersonSummary(person, repository.transactionsNow(person.id)))
        }
    }

    fun dismissConversionError() {
        _conversionError.value = null
    }

    fun getTransactions(personId: Long) = repository.transactions(personId)

    fun getTransactionCount(personId: Long) = repository.transactionCount(personId)

    /** How much group history a delete would take with it, so the warning can say so. */
    fun getGroupExpenseCount(personId: Long) = groupRepository.expensesPaidBy(personId)

    fun getGroupSharedCount(personId: Long) = groupRepository.expensesSharedBy(personId)

    /**
     * Converts at today's rate, asked for once per pair and reused for ten minutes.
     *
     * A split converts every foreign share again whenever a share changes, and asking the service
     * each time meant one refused or slow request turned a working split into "Couldn't get
     * today's rate" moments after it had one. The rate does not change within a split.
     */
    suspend fun convertCurrency(amountMinor: Long, from: String, to: String): Long? {
        if (from == to || amountMinor == 0L) return amountMinor
        return rateFor(from, to)?.let { com.kg.merapaisa.network.convertedAt(amountMinor, it, to) }
    }

    /** Today's rate, from the last ten minutes if it was asked for then. Null when there is none. */
    private suspend fun rateFor(from: String, to: String): Double? {
        val key = from to to
        val now = System.currentTimeMillis()
        return rateCache[key]?.takeIf { now - it.first < RATE_REUSE_MS }?.second
            ?: exchangeRates.rate(from, to)?.also { rateCache[key] = now to it }
    }

    private val rateCache = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, Pair<Long, Double>>()

    fun deletePerson(person: Person) {
        viewModelScope.launch {
            deleteProfilePhoto(getApplication(), person.pfpValue.takeIf { person.pfpType == "photo" })
            repository.deletePerson(person)
        }
    }

    fun rollbackToTransaction(person: PersonWithBalance, target: Transaction) {
        viewModelScope.launch { repository.rollbackTo(person.id, target.timestamp) }
    }

    /** Every entry that is part of a move, so the history can name who else undoing one touches. */
    val linkedEntries = repository.linkedEntries()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun takeBackMove(entry: Transaction) {
        viewModelScope.launch { repository.takeBackMove(entry) }
    }

    // =========================================================================================
    // Two-sided ledger over share links: outgoing
    // =========================================================================================

    /**
     * Opens the share sheet for [personId], having worked out what the next link would carry.
     *
     * Nothing is sent and no watermark moves here. This only reads, so backing out of the sheet
     * leaves no trace. That matters because the sheet is also where an empty payload is
     * explained ("nothing new since you last shared").
     */
    fun openShareSheet(personId: Long) {
        viewModelScope.launch {
            val person = persons.value.firstOrNull { it.id == personId }
            val entries = repository.entriesToShare(personId, fullHistory = false)
            val onlyTheirs = entries.isEmpty() && repository.onlyTheirEntriesAreNew(personId)
            // Blank rather than "You": the sheet asks for a real name the first time, because
            // "You" means nothing on the recipient's phone.
            //
            // Read before the update rather than inside it. `update` is inline, so a suspend call
            // in its block compiles. But it retries the block on contention, which would mean
            // re-querying the database for every retry.
            val myName = repository.self().name.takeUnless { it == "You" } ?: ""

            _uiState.update {
                it.copy(
                    share = ShareFlowState(
                        personId = personId,
                        personName = person?.name ?: "",
                        currency = normaliseCurrency(person?.currency ?: "INR"),
                        senderName = myName,
                        entryCount = entries.size,
                        netMinor = entries.sumOf { e -> e.amountMinor },
                        onlyTheirsAreNew = onlyTheirs
                    )
                )
            }
        }
    }

    fun closeShareSheet() = _uiState.update { it.copy(share = null) }

    fun setShareSenderName(name: String) = _uiState.update {
        it.copy(share = it.share?.copy(senderName = name))
    }

    /** Flips between "only what is new" and the whole history, recounting what would be sent. */
    fun setShareFullHistory(full: Boolean) {
        val current = _uiState.value.share ?: return
        viewModelScope.launch {
            val entries = repository.entriesToShare(current.personId, fullHistory = full)
            val onlyTheirs = !full && entries.isEmpty() && repository.onlyTheirEntriesAreNew(current.personId)
            _uiState.update {
                it.copy(
                    share = it.share?.copy(
                        fullHistory = full,
                        onlyTheirsAreNew = onlyTheirs,
                        entryCount = entries.size,
                        netMinor = entries.sumOf { e -> e.amountMinor }
                    )
                )
            }
        }
    }

    /**
     * Builds the link and hands the finished message back through [onReady] for the share sheet.
     *
     * The watermark advances here, before we know whether the user actually sent the message:
     * Android does not report that. Advancing optimistically can skip entries if they back out,
     * which "send full history" exists to undo. The other order would double-send by default, and
     * a debt counted twice is worse than one that needs re-sending.
     *
     * The Context stays in the UI layer: this returns a String and never touches an Intent.
     */
    fun prepareShareMessage(onReady: (String) -> Unit) {
        val current = _uiState.value.share ?: return
        if (current.busy || current.hasNothingToSend) return
        _uiState.update { it.copy(share = it.share?.copy(busy = true)) }

        viewModelScope.launch {
            val senderName = current.senderName.trim().ifEmpty { "Someone" }
            repository.renameSelf(senderName)

            val built = repository.buildPayload(current.personId, senderName, current.fullHistory)
            if (built == null) {
                _uiState.update { it.copy(share = it.share?.copy(busy = false, entryCount = 0)) }
                return@launch
            }
            val (payload, upTo) = built
            repository.markShared(current.personId, upTo)

            val message = buildShareMessage(
                senderName = senderName,
                entryCount = payload.entries.size,
                netText = netPhrase(payload.netMinor, payload.currency),
                link = buildShareLink(encodePayload(payload))
            )
            _uiState.update { it.copy(share = null) }
            onReady(message)
        }
    }

    /** Reads from the recipient's side, which is the side that has to act on it. */
    private fun netPhrase(netMinor: Long, currency: String): String = when {
        netMinor > 0 -> "you owe ${amountString(netMinor, currency)}"
        netMinor < 0 -> "they owe you ${amountString(-netMinor, currency)}"
        else -> "nothing outstanding"
    }

    // =========================================================================================
    // Two-sided ledger over share links: incoming
    // =========================================================================================

    /**
     * Handles a link arriving from outside the app: tapped in a chat, or pasted by hand.
     *
     * Decodes and stops. Nothing is written until the user confirms, because the payload is
     * unauthenticated and their confirmation is the only thing standing in for a signature.
     */
    fun onShareLinkReceived(raw: String) {
        _uiState.update { it.copy(import = ImportFlowState.Reading) }

        val blob = extractPayloadBlob(raw)
        if (blob == null) {
            _uiState.update {
                it.copy(import = ImportFlowState.Unreadable(UnreadableReason.NotALink))
            }
            return
        }

        when (val result = decodePayload(blob)) {
            is PayloadResult.TooNew -> _uiState.update {
                it.copy(import = ImportFlowState.Unreadable(UnreadableReason.NewerVersion))
            }
            PayloadResult.Malformed -> _uiState.update {
                it.copy(import = ImportFlowState.Unreadable(UnreadableReason.Damaged))
            }
            is PayloadResult.Ok -> beginConfirming(result.payload)
        }
    }

    /**
     * Preselects the person the link most likely refers to, matching on name.
     *
     * A suggestion only. The user can change it, and must confirm either way. Matching on an
     * unverified name is a convenience, never a decision: a crafted link naming someone should
     * cost a tap to notice, not apply itself.
     */
    private fun beginConfirming(payload: SharePayload) {
        viewModelScope.launch {
            // Already applied? Say so now rather than after a preview that promises a change which
            // will not happen. Found on a device: re-opening a used link showed the full
            // "you will owe ₹240" screen, and only the tap revealed it was a no-op.
            val already = repository.appliedPayload(payload.payloadId)
            if (already != null) {
                val name = persons.value.firstOrNull { it.id == already.personId }?.name
                    ?: claimedNameForDisplay(already.senderName)
                _uiState.update {
                    it.copy(import = ImportFlowState.Done(
                        ImportOutcome.AlreadyApplied(already.appliedAt),
                        name
                    ))
                }
                return@launch
            }
            offerConfirmation(payload)
        }
    }

    /**
     * The people this link could be filed against, read straight from the database.
     *
     * Not `persons.value`. A tapped link cold-starts the app, and the flow backing that property is
     * still empty for the first moment afterwards, so the name match found nobody and the screen
     * offered to *create* a second Rahul beside the one already there. Taking that offer splits a
     * ledger in two, and from v2.5 it also means the new entries share no history with the old
     * ones, so nothing will ever reconcile against them again. Found on a device, by reinstalling
     * and tapping a link: the same link matched correctly when the app was already running.
     */
    private suspend fun personsForMatching(): List<PersonWithBalance> =
        persons.value.ifEmpty { repository.personsForImport() }

    private suspend fun offerConfirmation(payload: SharePayload) {
        val claimed = payload.senderName.trim()
        val tied = repository.tied()
        val (held, candidates) = personsForMatching().partition { it.id in tied }
        // Currency is part of the match, not just the name. The import screen only offers people in
        // the payload's currency, so matching on name alone could preselect somebody who is not in
        // that list, leaving the dialog looking like nothing was chosen while "Record it" was live,
        // and ending in a currency refusal. A name match in the wrong currency falls through to
        // "add someone new", which creates them in the right one.
        val match = candidates.firstOrNull {
            it.name.trim().equals(claimed, ignoreCase = true) &&
                normaliseCurrency(it.currency) == payload.currency
        }
        // Nobody is suggested when it seems to be from someone connected, least of all a second one of them.
        val isHeld = match == null && held.any { it.name.trim().equals(claimed, ignoreCase = true) }
        _uiState.update {
            it.copy(
                import = ImportFlowState.Confirming(
                    payload = payload,
                    targetPersonId = match?.id,
                    // Sanitised: this becomes a person's name if accepted, and it is
                    // attacker-chosen text. Matching above still uses the raw value.
                    newPersonName = if (match == null && !isHeld) claimedNameForDisplay(claimed) else null,
                    tied = tied
                )
            )
        }
        match?.id?.let { refreshReconcilePlan(it, payload) }
    }

    /**
     * Works out what the link would change for this person, and ticks the safe parts.
     *
     * Runs on every change of target rather than once, because the answer depends entirely on who
     * the link is being filed against: the same payload is "three edits and a deletion" against the
     * person it came from and "three new entries" against anybody else.
     */
    private fun refreshReconcilePlan(personId: Long, payload: SharePayload) {
        if (!payload.canReconcile) return
        viewModelScope.launch {
            val plan = repository.previewReconcile(personId, payload, System.currentTimeMillis())
            _uiState.update { state ->
                val confirming = state.import as? ImportFlowState.Confirming ?: return@update state
                // The target may have moved on while this was being computed; a plan for the wrong
                // person would tick boxes against somebody else's entries.
                if (confirming.targetPersonId != personId) return@update state
                state.copy(
                    import = confirming.copy(plan = plan, selected = plan.defaultSelection)
                )
            }
        }
    }

    fun setImportTarget(personId: Long) {
        val confirming = _uiState.value.import as? ImportFlowState.Confirming ?: return
        _uiState.update {
            it.copy(
                import = confirming.copy(
                    targetPersonId = personId,
                    newPersonName = null,
                    // Cleared rather than kept: the old plan belongs to the old person, and showing
                    // it for a moment against the new one would be showing somebody the wrong
                    // entries with ticks already in them.
                    plan = null,
                    selected = emptySet()
                )
            )
        }
        refreshReconcilePlan(personId, confirming.payload)
    }

    /** Ticks or unticks one difference. Nothing is written until the whole thing is confirmed. */
    fun toggleReconcileItem(uid: String) = _uiState.update {
        val confirming = it.import as? ImportFlowState.Confirming ?: return@update it
        val next = if (uid in confirming.selected) confirming.selected - uid else confirming.selected + uid
        it.copy(import = confirming.copy(selected = next))
    }

    /** Switches to creating someone new. Null name means "back to picking an existing person". */
    fun setImportNewPersonName(name: String?) = _uiState.update {
        val confirming = it.import as? ImportFlowState.Confirming ?: return@update it
        // Somebody who does not exist yet has nothing to compare against, so there is no plan.
        it.copy(import = confirming.copy(newPersonName = name, targetPersonId = null, plan = null, selected = emptySet()))
    }

    /**
     * Writes the link, creating the person first if that is what was chosen.
     *
     * A new person is created in the payload's currency, not the app default: creating them in
     * the wrong one would immediately trip the currency guard and refuse the very link that made
     * them.
     */
    fun applyImport() {
        val confirming = _uiState.value.import as? ImportFlowState.Confirming ?: return
        if (!confirming.canApply) return
        _uiState.update { it.copy(import = confirming.copy(busy = true)) }

        viewModelScope.launch {
            val personId = confirming.targetPersonId ?: repository.addPerson(
                Person(
                    name = confirming.newPersonName!!.trim(),
                    pfpValue = com.kg.merapaisa.data.initialsOf(confirming.newPersonName),
                    pfpColor = com.kg.merapaisa.ui.dialogs.hueForName(confirming.newPersonName),
                    sortOrder = repository.nextSortOrder(),
                    currency = confirming.payload.currency
                )
            )
            val name = persons.value.firstOrNull { it.id == personId }?.name
                ?: confirming.newPersonName?.trim()
                // Sanitised, like everywhere else this string is shown. It is chosen by whoever
                // built the link, and the Done dialog renders it inside a sentence, which is
                // exactly the shape of the v2.2.1 spoofing bug, on a screen that fix did not
                // reach. Only used when the person list has not caught up yet.
                ?: claimedNameForDisplay(confirming.payload.senderName)

            val now = System.currentTimeMillis()
            val outcome = if (confirming.payload.canReconcile && confirming.targetPersonId != null) {
                // Decided by the payload and the target, never by whether the plan happens to have
                // arrived. It is computed asynchronously, so a quick tap on a cold start used to
                // fall through to appending, silently writing a second copy of every entry the
                // ledger already had. A null selection tells the repository to use its own
                // defaults rather than treating "not loaded" as "nothing ticked".
                //
                // The selection travels by uid, not by row id or list position, so a plan
                // recomputed inside the repository still ticks the same entries.
                repository.applyReconcile(
                    personId = personId,
                    payload = confirming.payload,
                    selected = if (confirming.plan != null) confirming.selected else null,
                    now = now
                )
            } else {
                // Nothing to compare against: a new person, or a version 1 link with no uids.
                // Appending is the whole of the correct behaviour here, not a fallback.
                repository.importPayload(personId, confirming.payload, now)
            }
            // They have connected, or something was disputed, while this was on screen. A sheet says so.
            val tied = if (outcome == null) repository.tied() else emptyMap()
            _uiState.update { state ->
                // Only if the flow is still the one that started this write. The dialog blocks
                // dismissal while busy, but a second route to closing it (a later release adding
                // one, or anything that resets the flow) must not be able to make a finished
                // import pop back up on top of whatever the user moved on to.
                val still = state.import as? ImportFlowState.Confirming
                if (still?.payload?.payloadId != confirming.payload.payloadId) state
                else if (outcome == null) state.copy(import = still.copy(busy = false, targetPersonId = null, plan = null, selected = emptySet(), tied = tied))
                else state.copy(import = ImportFlowState.Done(outcome, name))
            }
        }
    }

    /** Opens the paste box. See [ImportFlowState.Pasting] for why this is a primary path. */
    fun openPasteImport() = _uiState.update {
        it.copy(import = ImportFlowState.Pasting())
    }

    fun setPasteText(text: String) = _uiState.update {
        val pasting = it.import as? ImportFlowState.Pasting ?: return@update it
        it.copy(import = pasting.copy(text = text))
    }

    /** Reads whatever was pasted, taking the same path a tapped link does. */
    fun submitPaste() {
        val pasting = _uiState.value.import as? ImportFlowState.Pasting ?: return
        onShareLinkReceived(pasting.text)
    }

    fun dismissImport() = _uiState.update { it.copy(import = null) }

    // =========================================================================================
    // Backup and restore
    // =========================================================================================

    fun openBackupScreen() {
        viewModelScope.launch {
            _uiState.update { it.copy(backup = BackupFlowState.Menu()) }
            refreshBackupMenu()
        }
    }

    fun closeBackupScreen() = _uiState.update { it.copy(backup = null) }

    /** Re-reads the folder and last-run details behind the menu. */
    private suspend fun refreshBackupMenu() {
        val context = getApplication<Application>()
        val folder = BackupStore.folderUriNow(context)
        val lastRun = BackupStore.lastRun(context).first()
        val lastResult = BackupStore.lastResult(context).first()
        _uiState.update {
            it.copy(
                backup = BackupFlowState.Menu(
                    folderName = folder?.let(::backupFolderLabel),
                    lastRun = lastRun,
                    lastResult = lastResult
                )
            )
        }
    }

    /**
     * Writes a full backup to the file the user picked.
     *
     * The JSON is built before the file is opened so that a failure to read the ledger cannot leave
     * an empty file sitting where a backup is supposed to be.
     */
    fun writeBackupTo(uriString: String?) {
        if (uriString == null) { viewModelScope.launch { refreshBackupMenu() }; return }
        _uiState.update { it.copy(backup = BackupFlowState.Working) }

        viewModelScope.launch {
            val context = getApplication<Application>()
            val result = runCatching {
                val json = backupRepository.exportJson(System.currentTimeMillis(), BuildConfig.VERSION_NAME)
                val bytes = json.toByteArray(Charsets.UTF_8)
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uriString.toUri())?.use { out ->
                        out.write(bytes)
                        out.flush()
                    } ?: error("could not open the file for writing")
                }
                bytes.size to backupRepository.disputedCount()
            }
            _uiState.update {
                it.copy(
                    backup = result.fold(
                        onSuccess = { (size, disputed) ->
                            BackupFlowState.Done(
                                "Backup saved",
                                "Everything is in that file: people and their photos, entries, groups and expenses." +
                                    notInTheBackup(disputed) + " Keep it somewhere that is not this phone. (${maxOf(1, (size + 1023) / 1024)} KB)"
                            )
                        },
                        onFailure = { e ->
                            BackupFlowState.Unreadable(
                                "Could not save the backup",
                                "The file you picked may be empty or incomplete, so don't keep it " +
                                    "as a backup. Try again, or pick a different place. " +
                                    "(${e.message ?: "the file could not be written"})"
                            )
                        }
                    )
                )
            }
        }
    }

    /**
     * Reads a file the user picked and works out what restoring it would do.
     *
     * Understands both shapes. A JSON backup restores everything; a CSV restores people and
     * entries only, which the preview then has to say out loud.
     */
    fun readRestoreFrom(uriString: String?) {
        if (uriString == null) { viewModelScope.launch { refreshBackupMenu() }; return }
        _uiState.update { it.copy(backup = BackupFlowState.Working) }

        viewModelScope.launch {
            val context = getApplication<Application>()
            val text = runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uriString.toUri())
                        ?.use { it.readBytes().toString(Charsets.UTF_8) }
                        ?: error("could not open the file")
                }
            }.getOrNull()

            if (text == null) {
                _uiState.update {
                    it.copy(backup = BackupFlowState.Unreadable(
                        "Could not read that file",
                        "It may have been moved or deleted since you picked it. Nothing was " +
                            "changed. Find the file and pick it again."
                    ))
                }
                return@launch
            }
            interpretRestoreFile(text)
        }
    }

    /** JSON first, then CSV, then give up, with a sentence that says which it tried. */
    private suspend fun interpretRestoreFile(text: String) {
        when (val backup = decodeBackup(text)) {
            is BackupResult.Ok ->
                beginReview(RestoreSource.Json, backup.snapshot, backup.exportedAt, backup.appVersion)

            is BackupResult.TooNew -> _uiState.update {
                it.copy(backup = BackupFlowState.Unreadable(
                    "This backup is too new",
                    "It was written by a newer version of Mera Paisa. Nothing has been changed, " +
                        "because guessing at a format this version doesn't know could restore the " +
                        "wrong amounts. Update the app and try again."
                ))
            }

            BackupResult.Damaged -> _uiState.update {
                it.copy(backup = BackupFlowState.Unreadable(
                    "This backup is damaged",
                    "It is a Mera Paisa backup, but it is incomplete or has been edited into a " +
                        "shape that no longer adds up. Nothing has been changed. Try an older backup."
                ))
            }

            BackupResult.NotABackup -> when (val csv = readLedgerCsv(text)) {
                is CsvImportResult.Ok ->
                    beginReview(RestoreSource.Csv, csv.people.toSnapshot(), null, null)

                is CsvImportResult.Damaged -> _uiState.update {
                    it.copy(backup = BackupFlowState.Unreadable(
                        "That CSV could not be read",
                        "Line ${csv.line}: ${csv.reason}. Nothing has been changed. Fix the " +
                            "file and try again, or restore from a backup instead."
                    ))
                }

                CsvImportResult.NotALedgerCsv -> _uiState.update {
                    it.copy(backup = BackupFlowState.Unreadable(
                        "That is not a Mera Paisa file",
                        "Pick a backup this app saved, or a ledger CSV it exported."
                    ))
                }
            }
        }
    }

    private suspend fun beginReview(
        source: RestoreSource,
        incoming: BackupSnapshot,
        exportedAt: Long?,
        appVersion: String?
    ) {
        val plan = backupRepository.plan(incoming, RestoreMode.Merge)
        val connected = backupRepository.connectedPeople()
        _uiState.update {
            it.copy(backup = BackupFlowState.Reviewing(
                source = source,
                incoming = incoming,
                exportedAt = exportedAt,
                appVersion = appVersion,
                mode = RestoreMode.Merge,
                plan = plan,
                connected = connected
            ))
        }
    }

    /** Switching mode recomputes the plan, so the counts always describe the mode on screen. */
    fun setRestoreMode(mode: RestoreMode) {
        val reviewing = _uiState.value.backup as? BackupFlowState.Reviewing ?: return
        if (reviewing.mode == mode || reviewing.busy) return
        viewModelScope.launch {
            val plan = backupRepository.plan(reviewing.incoming, mode)
            _uiState.update {
                val current = it.backup as? BackupFlowState.Reviewing ?: return@update it
                it.copy(backup = current.copy(mode = mode, plan = plan))
            }
        }
    }

    fun applyRestore() {
        val reviewing = _uiState.value.backup as? BackupFlowState.Reviewing ?: return
        if (reviewing.busy) return
        _uiState.update { it.copy(backup = reviewing.copy(busy = true)) }

        viewModelScope.launch {
            val result = runCatching { backupRepository.apply(reviewing.plan) }.map { alone ->
                // It is done by now, whatever becomes of the words for it.
                val asked = if (reviewing.mode == RestoreMode.Merge) reviewing.asked
                else runCatching { backupRepository.connectedPeople().values.toList() }.getOrDefault(emptyList())
                com.kg.merapaisa.ui.backup.restoreDoneMessage(reviewing.plan, asked, alone.map { claimedNameForDisplay(it) })
            }
            _uiState.update {
                it.copy(backup = result.fold(
                    onSuccess = { (title, detail) -> BackupFlowState.Done(title, detail) },
                    onFailure = { e ->
                        BackupFlowState.Unreadable(
                            "The restore did not finish",
                            "Nothing was changed. A restore either finishes completely or leaves " +
                                "your ledger exactly as it was. Try again, or restore from a " +
                                "different file. (${e.message ?: e::class.simpleName})"
                        )
                    }
                ))
            }
        }
    }

    // --- the weekly job ----------------------------------------------------------------------

    /** Chooses the folder and starts the weekly job; a null uri means the picker was cancelled. */
    fun setBackupFolder(uriString: String?) {
        if (uriString == null) return
        viewModelScope.launch {
            val context = getApplication<Application>()
            BackupStore.setFolderUri(context, uriString)
            AutoExportWorker.schedule(context)
            refreshBackupMenu()
        }
    }

    fun turnOffAutomaticBackups() {
        viewModelScope.launch {
            val context = getApplication<Application>()
            AutoExportWorker.cancel(context)
            BackupStore.setFolderUri(context, null)
            refreshBackupMenu()
        }
    }

    /** Runs the weekly job's work immediately, so the folder can be proved to work now. */
    fun backUpNow() {
        val menu = _uiState.value.backup as? BackupFlowState.Menu ?: return
        if (menu.busy) return
        _uiState.update { it.copy(backup = menu.copy(busy = true)) }

        viewModelScope.launch {
            val context = getApplication<Application>()
            val folder = BackupStore.folderUriNow(context)
            val now = System.currentTimeMillis()
            val message = if (folder == null) "No folder chosen, so nothing was backed up. Choose one first." else {
                val uri = folder.toUri()
                val json = backupRepository.exportJson(now, BuildConfig.VERSION_NAME)
                val written = BackupWriter.write(context, uri, backupFileName(BackupWriter.stamp(now)), json)
                if (written == null) "Couldn't write to the backup folder, so nothing was saved. " +
                    "If it was moved or deleted, pick it again with Change folder."
                else {
                    val pruned = BackupWriter.prune(context, uri)
                    "Saved a backup." + notInTheBackup(backupRepository.disputedCount()) +
                        if (pruned > 0) " $pruned older ${if (pruned == 1) "backup" else "backups"} removed." else ""
                }
            }
            BackupStore.recordRun(context, now, message)
            refreshBackupMenu()
        }
    }

    // =========================================================================================
    // In-app updates
    // =========================================================================================

    /**
     * The once-a-day background check, called on launch.
     *
     * Silent unless it finds something: no spinner, no "you're up to date", nothing at all if
     * GitHub is unreachable. An app that interrupts you to say nothing has changed is worse than
     * one that never checks.
     */
    fun checkForUpdatesQuietly() {
        viewModelScope.launch {
            val context = getApplication<Application>()
            val now = System.currentTimeMillis()
            if (!UpdateStore.isDue(context, now)) return@launch
            UpdateStore.recordCheck(context, now)

            val status = updates.check(BuildConfig.VERSION_NAME)
            if (status !is UpdateStatus.Available) return@launch
            // Already told "not now" for this exact version, so do not ask again.
            if (UpdateStore.dismissedVersion(context) == status.version) return@launch

            _uiState.update { it.copy(update = status.toFlowState()) }
        }
    }

    /** The explicit "Check for updates" in Settings, which reports every outcome. */
    fun checkForUpdatesNow() {
        _uiState.update { it.copy(update = UpdateFlowState.Checking) }
        viewModelScope.launch {
            val context = getApplication<Application>()
            UpdateStore.recordCheck(context, System.currentTimeMillis())
            val status = updates.check(BuildConfig.VERSION_NAME)
            _uiState.update {
                it.copy(update = when (status) {
                    is UpdateStatus.Available -> status.toFlowState()
                    UpdateStatus.UpToDate -> UpdateFlowState.UpToDate
                    is UpdateStatus.Unreachable -> UpdateFlowState.Unreachable(status.reason)
                })
            }
        }
    }

    private fun UpdateStatus.Available.toFlowState() =
        UpdateFlowState.Available(version, downloadUrl, sizeBytes, notes)

    /**
     * Downloads the update, then hands it to the system installer.
     *
     * The signature check lives in [UpdateInstaller] and runs before the installer is ever opened,
     * so the system's confirmation prompt is only shown for a file signed by the same key as the
     * running app.
     */
    fun downloadUpdate(version: String, url: String) {
        val context = getApplication<Application>()
        if (!UpdateInstaller.canInstall(context)) {
            val current = _uiState.value.update as? UpdateFlowState.Available
            _uiState.update {
                it.copy(update = UpdateFlowState.NeedsPermission(version, url, current?.sizeBytes ?: 0L))
            }
            return
        }

        _uiState.update { it.copy(update = UpdateFlowState.Downloading(version, 0)) }
        viewModelScope.launch {
            val result = UpdateInstaller.download(context, url, version) { percent ->
                _uiState.update { state ->
                    val d = state.update as? UpdateFlowState.Downloading ?: return@update state
                    state.copy(update = d.copy(percent = percent))
                }
            }
            _uiState.update {
                it.copy(update = when (result) {
                    is UpdateInstaller.Result.Ready ->
                        UpdateFlowState.ReadyToInstall(version, result.file.absolutePath)
                    UpdateInstaller.Result.SignatureMismatch -> UpdateFlowState.SignatureMismatch
                    is UpdateInstaller.Result.Failed -> UpdateFlowState.Failed(result.reason)
                })
            }
        }
    }

    /** Opens the system installer for a file that has already passed the signature check. */
    fun installDownloadedUpdate(path: String) {
        val context = getApplication<Application>()
        runCatching { UpdateInstaller.install(context, File(path)) }
            .onFailure { e ->
                _uiState.update { s ->
                    s.copy(update = UpdateFlowState.Failed(e.message.orEmpty(), downloaded = true))
                }
            }
    }

    /** "Not now" is remembered for this version only, so the next release still gets offered. */
    fun dismissUpdate() {
        val version = when (val u = _uiState.value.update) {
            is UpdateFlowState.Available -> u.version
            is UpdateFlowState.NeedsPermission -> u.version
            else -> null
        }
        viewModelScope.launch {
            if (version != null) UpdateStore.dismiss(getApplication(), version)
            _uiState.update { it.copy(update = null) }
        }
    }

    fun closeUpdate() = _uiState.update { it.copy(update = null) }

    // =========================================================================================
    // Moving a debt between people
    // =========================================================================================

    /**
     * Opens the sheet for [personId]. Something has to be owed one way or the other for there to
     * be a debt to move, which is why the menu offers it only then.
     */
    fun openMoveDebt(personId: Long) {
        val person = persons.value.firstOrNull { it.id == personId } ?: return
        if (person.balanceMinor == 0L) return
        _uiState.update {
            it.copy(moveDebt = MoveDebtFlowState(
                fromPersonId = personId,
                fromName = person.name,
                currency = normaliseCurrency(person.currency),
                availableMinor = kotlin.math.abs(person.balanceMinor),
                youOwe = person.balanceMinor < 0L
            ))
        }
    }

    fun closeMoveDebt() = _uiState.update { it.copy(moveDebt = null) }

    fun onMoveDebtKey(key: String) = _uiState.update {
        val m = it.moveDebt ?: return@update it
        it.copy(moveDebt = m.withAmount(appendAmountKey(m.amount, key)))
    }

    /**
     * Picks who takes it. Someone in another currency needs today's rate, which is asked for here
     * rather than when the move is pressed, because the sheet says where both people end up first.
     */
    fun setMoveDebtTarget(personId: Long) {
        val person = persons.value.firstOrNull { it.id == personId } ?: return
        val currency = normaliseCurrency(person.currency)
        val before = _uiState.value.moveDebt ?: return
        val picked = before.picking(personId, currency, person.name)
        _uiState.update { it.copy(moveDebt = picked) }
        if (picked.askingRateFor == currency && before.askingRateFor != currency) askMoveRate(picked.currency, currency)
    }

    /** "Try again" after a rate didn't come. */
    fun retryMoveDebtRate() {
        val again = _uiState.value.moveDebt?.askingAgain() ?: return
        _uiState.update { it.copy(moveDebt = again) }
        again.askingRateFor?.let { askMoveRate(again.currency, it) }
    }

    private fun askMoveRate(from: String, to: String) {
        viewModelScope.launch {
            val rate = rateFor(from, to)
            _uiState.update { state ->
                val m = state.moveDebt
                // The sheet may have closed, or opened again for somebody in another currency.
                if (m == null || m.currency != from) state else state.copy(moveDebt = m.withRate(to, rate))
            }
        }
    }

    fun setMoveDebtNote(note: String) = _uiState.update {
        it.copy(moveDebt = it.moveDebt?.copy(note = note))
    }

    /** What someone connected reads about the move, where it isn't what your own history says. */
    fun setMoveDebtSays(personId: Long, words: String) = _uiState.update {
        it.copy(moveDebt = it.moveDebt?.let { m -> m.copy(says = m.says + (personId to words)) })
    }

    /**
     * Performs the move, or leaves the sheet open saying why not.
     *
     * [MoveDebtFlowState.busy] is what stops a second tap moving the same money again, now that a
     * move may be for more than the debt. Which way the debt runs is read again inside the database
     * transaction that writes the move. [connected] is who reads about it on their own phone, as the sheet had it.
     */
    fun confirmMoveDebt(connected: Set<Long> = emptySet()) {
        val m = _uiState.value.moveDebt ?: return
        if (!m.canMove) return
        val words = m.told(connected)
        _uiState.update { it.copy(moveDebt = m.copy(busy = true, problem = null)) }

        viewModelScope.launch {
            // Someone in another currency takes the debt in theirs: the figure the sheet worked its
            // line out from, at the rate it was shown at, never a rate fetched again here.
            val result = if (m.converting) {
                repository.moveDebtConverted(
                    fromPersonId = m.fromPersonId,
                    toPersonId = m.toPersonId!!,
                    amountMinor = m.amountMinor!!,
                    convertedMinor = m.convertedMinor!!,
                    youOwe = m.youOwe,
                    note = m.note.trim(),
                    words = words
                )
            } else {
                repository.moveDebt(
                    fromPersonId = m.fromPersonId,
                    toPersonId = m.toPersonId!!,
                    amountMinor = m.amountMinor!!,
                    youOwe = m.youOwe,
                    note = m.note.trim(),
                    words = words
                )
            }
            // The sheet says why itself.
            if (result is MoveDebtResult.NotNow) graph.readRefusal()
            _uiState.update { state ->
                when (result) {
                    is MoveDebtResult.Moved -> state.copy(moveDebt = null, selectedId = null)
                    is MoveDebtResult.CurrencyMismatch -> state.copy(
                        moveDebt = m.copy(busy = false, problem =
                            (if (m.youOwe) "What you owe ${m.fromName}" else "${m.fromName}'s debt") +
                                " is in ${result.from} and the person you picked is in ${result.to}. " +
                                "Moving it between currencies would need an exchange rate nobody " +
                                "agreed to, so pick someone in ${result.from}.")
                    )
                    MoveDebtResult.DebtTurned -> state.copy(
                        moveDebt = m.copy(busy = false, problem =
                            "What you and ${m.fromName} owe each other changed while this was open, " +
                                "so nothing was moved. Close this and open it again.")
                    )
                    is MoveDebtResult.NothingToMove -> state.copy(
                        moveDebt = m.copy(busy = false, problem =
                            if (m.youOwe) "You don't owe ${m.fromName} anything."
                            else "${m.fromName} does not owe you anything, so there is nothing to move.")
                    )
                    MoveDebtResult.SamePerson -> state.copy(
                        moveDebt = m.copy(busy = false, problem = "Pick somebody other than ${m.fromName}.")
                    )
                    MoveDebtResult.NotAnAmount -> state.copy(
                        moveDebt = m.copy(busy = false, problem = "Enter an amount above zero.")
                    )
                    MoveDebtResult.PersonGone -> state.copy(
                        moveDebt = m.copy(busy = false, problem =
                            "One of them has been deleted, so there is no one to move it to. Pick someone else.")
                    )
                    is MoveDebtResult.NotNow -> state.copy(
                        moveDebt = m.copy(busy = false, problem =
                            "You and ${persons.value.firstOrNull { it.id == result.personId }?.name ?: m.fromName} " +
                                "are still comparing what you each have, so nothing was moved. Try again once that's done.")
                    )
                }
            }
        }
    }
}

private const val RATE_REUSE_MS = 10 * 60 * 1000L

/** The tail of a tree uri is the closest thing to a folder name SAF will give us. */
internal fun backupFolderLabel(uri: String): String =
    uri.substringAfterLast("%2F").substringAfterLast("/").ifBlank { "the folder you chose" }
