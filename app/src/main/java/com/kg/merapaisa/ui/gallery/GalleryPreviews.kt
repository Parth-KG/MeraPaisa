package com.kg.merapaisa.ui.gallery

import androidx.compose.runtime.remember
import com.kg.merapaisa.ui.connect.ConnectWords
import com.kg.merapaisa.ui.connect.ConnectedPeopleScreen
import com.kg.merapaisa.ui.connect.ConnectedWords
import com.kg.merapaisa.ui.connect.NamingScreen
import com.kg.merapaisa.ui.connect.NamingState
import com.kg.merapaisa.ui.connect.NotifySheet
import com.kg.merapaisa.ui.connect.OnPhones
import com.kg.merapaisa.ui.connect.whyNotClear
import com.kg.merapaisa.ui.connect.whyNotCurrency
import com.kg.merapaisa.ui.connect.whyNotCurrencyWhileConnecting
import com.kg.merapaisa.ui.dialogs.TakeBackChoice
import com.kg.merapaisa.ui.dialogs.ReverseQuestion
import com.kg.merapaisa.ui.dialogs.MoveWords
import com.kg.merapaisa.ui.dialogs.Question
import androidx.compose.foundation.background
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.kg.merapaisa.AppTheme
import com.kg.merapaisa.LocalAppTheme
import com.kg.merapaisa.themes
import com.kg.merapaisa.ui.DecisionDialog
import com.kg.merapaisa.ui.EmptyState
import com.kg.merapaisa.ui.ImportFlowState
import com.kg.merapaisa.ui.LockedScreen
import com.kg.merapaisa.ui.NetPosition
import com.kg.merapaisa.ui.NumPad
import com.kg.merapaisa.ui.PersonRow
import com.kg.merapaisa.ui.RowDivider
import com.kg.merapaisa.ui.TextRowInset
import com.kg.merapaisa.ui.SplitAdjustmentsContent
import com.kg.merapaisa.ui.SplitAmountScreen
import com.kg.merapaisa.ui.SplitPickerScreen
import com.kg.merapaisa.ui.Tab
import com.kg.merapaisa.ui.UpdateFlowState
import com.kg.merapaisa.ui.backup.BackupDialog
import com.kg.merapaisa.ui.dialogs.ThemeSheet
import com.kg.merapaisa.ui.dialogs.AddPersonDialog
import com.kg.merapaisa.ui.dialogs.ConvertCurrencyDialog
import com.kg.merapaisa.ui.dialogs.CreateGroupDialog
import com.kg.merapaisa.ui.dialogs.EditEntrySheet
import com.kg.merapaisa.ui.dialogs.EditPersonDialog
import com.kg.merapaisa.ui.dialogs.EntryHistoryContent
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import com.kg.merapaisa.ui.SheetFrame
import com.kg.merapaisa.ui.dialogs.MoveDebtDialog
import com.kg.merapaisa.ui.dialogs.SeenBy
import com.kg.merapaisa.ui.dialogs.ReminderSheet
import com.kg.merapaisa.ui.dialogs.SettingsScreen
import com.kg.merapaisa.ui.dialogs.WhatLeavesScreen
import com.kg.merapaisa.ui.format.amountString
import com.kg.merapaisa.ui.groups.AddExpenseDialog
import com.kg.merapaisa.ui.groups.GroupDetailScreen
import com.kg.merapaisa.ui.groups.GroupRow
import com.kg.merapaisa.ui.groups.GroupsEmptyState
import com.kg.merapaisa.ui.groups.EditGroupSheet
import com.kg.merapaisa.ui.groups.PaymentDraft
import com.kg.merapaisa.ui.groups.RecordPaymentSheet
import com.kg.merapaisa.ui.groups.SettleUpSheet
import com.kg.merapaisa.sync.Ending
import com.kg.merapaisa.sync.pairing.InviteState
import com.kg.merapaisa.ui.connect.BadLink
import com.kg.merapaisa.ui.connect.ConnectProblem
import com.kg.merapaisa.sync.rules.Compared
import com.kg.merapaisa.sync.rules.Refusal
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.ui.connect.SharedHistory
import com.kg.merapaisa.ui.dialogs.asksFirst
import com.kg.merapaisa.ui.connect.ConnectSheet
import com.kg.merapaisa.ui.connect.RefusedSheet
import com.kg.merapaisa.ui.connect.ConnectSheetState
import com.kg.merapaisa.ui.connect.ConnectStep
import com.kg.merapaisa.ui.connect.OpenLinkScreen
import com.kg.merapaisa.ui.connect.OpeningState
import com.kg.merapaisa.ui.share.ImportLedgerDialog
import com.kg.merapaisa.ui.share.ShareLedgerSheet
import com.kg.merapaisa.ui.theme.MeraPaisaTheme
import com.kg.merapaisa.ui.update.UpdateScreen
import com.kg.merapaisa.data.PersonWithBalance

/**
 * Every fake-data rendering, written once.
 *
 * Android Studio shows these as previews and [com.kg.merapaisa.ui.gallery.DesignGalleryTest]
 * screenshots the same functions on a device, so what gets reviewed is what gets shipped. Keeping
 * two copies of the fake data would let the two drift, and the screenshot is the one that counts.
 *
 * [GalleryCases] is the list the harness walks. Add a case there and it appears in every theme.
 */

/** Puts a case in a themed, full-bleed frame so a screenshot shows the real background. */
@Composable
fun GalleryFrame(theme: AppTheme, content: @Composable () -> Unit) {
    MeraPaisaTheme(theme) {
        CompositionLocalProvider(LocalAppTheme provides theme) {
            Box(Modifier.fillMaxSize().background(theme.background)) { content() }
        }
    }
}

// -- cases ---------------------------------------------------------------------------------

/** One row of each shape a balance can take, stacked so the amount column has to line up. */
@Composable
fun PeopleRowsCase() = PeopleRows(Fixtures.mixedPeople)

/** Whole amounts only, in rupees and yen: a column with no paise keeps no empty decimal slot. */
@Composable
fun PeopleRowsWholeCase() = PeopleRows(Fixtures.wholePeople)

@Composable
private fun PeopleRows(people: List<PersonWithBalance>, attention: Map<Long, String> = emptyMap()) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        people.forEachIndexed { index, person ->
            if (index > 0) RowDivider()
            PersonRow(
                person = person,
                isSelected = person.id == 1L,
                onHistoryClick = {}, onClick = {}, onSendReminder = {}, onDelete = {},
                onEditClick = {}, onSettleUp = {}, onShareSummary = {},
                onShareLedger = {}, onMoveDebt = {},
                attention = attention[person.id]
            )
        }
    }
}

/** Long enough to scroll: catches a row that only looks right in isolation. */
@Composable
fun PeopleListLongCase() {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Fixtures.manyPeople.forEachIndexed { index, person ->
            if (index > 0) RowDivider()
            PersonRow(
                person = person,
                isSelected = false,
                onHistoryClick = {}, onClick = {}, onSendReminder = {}, onDelete = {},
                onEditClick = {}, onSettleUp = {}, onShareSummary = {},
                onShareLedger = {}, onMoveDebt = {}
            )
        }
    }
}

/** Two people on Even: one squared with Settle up, one who never owed anything. */
@Composable
fun EvenPeopleCase() {
    Column(Modifier.fillMaxWidth()) {
        PersonRow(
            person = Fixtures.settledUpPerson,
            isSelected = false,
            onHistoryClick = {}, onClick = {}, onSendReminder = {}, onDelete = {},
            onEditClick = {}, onSettleUp = {}, onShareSummary = {},
            onShareLedger = {}, onMoveDebt = {}
        )
        PersonRow(
            person = Fixtures.evenPerson,
            isSelected = false,
            onHistoryClick = {}, onClick = {}, onSendReminder = {}, onDelete = {},
            onEditClick = {}, onSettleUp = {}, onShareSummary = {},
            onShareLedger = {}, onMoveDebt = {}
        )
    }
}

/** Three currencies, which must never be added together. */
@Composable
fun NetTotalMultiCase(bothSides: Boolean = false) = NetPosition(
    totals = Fixtures.totals,
    sides = Fixtures.sides,
    bothSides = bothSides,
    onToggle = {},
    modifier = Modifier.fillMaxWidth()
)

@Composable
fun NetTotalSingleCase(bothSides: Boolean = false) = NetPosition(
    totals = Fixtures.totalsSingle,
    sides = Fixtures.sidesSingle,
    bothSides = bothSides,
    onToggle = {},
    modifier = Modifier.fillMaxWidth()
)

@Composable
fun NetTotalEvenCase() = NetPosition(totals = Fixtures.totalsEven, modifier = Modifier.fillMaxWidth())

@Composable
fun NumPadCase() {
    NumPad(
        person = Fixtures.asha,
        input = "1234.50",
        onKey = {}, onSettleUp = {}, onAdd = {}, onSubtract = {},
        note = Fixtures.LONG_NOTE,
        onNoteChange = {}, showNote = true, onToggleNote = {}
    )
}

/** The keypad at zero: nothing to settle, so no button under the two directions. */
@Composable
fun NumPadEvenCase() {
    NumPad(
        person = Fixtures.settledUpPerson,
        input = "",
        onKey = {}, onSettleUp = {}, onAdd = {}, onSubtract = {},
        note = "",
        onNoteChange = {}, showNote = false, onToggleNote = {}
    )
}

/** Yen has no fractions, so its keypad has no point: the slot stays empty beside the 0. */
@Composable
fun NumPadYenCase() {
    NumPad(
        person = Fixtures.asha.copy(person = Fixtures.asha.person.copy(currency = "JPY"), balanceMinor = 12_500_00),
        input = "1250",
        onKey = {}, onSettleUp = {}, onAdd = {}, onSubtract = {},
        note = "", onNoteChange = {}, showNote = false, onToggleNote = {}
    )
}

@Composable
fun EmptyActiveCase() = EmptyState(tab = Tab.Active, modifier = Modifier.fillMaxSize(), onAddPerson = {})

/** People exist, all of them even, so Active is empty for a happier reason. */
@Composable
fun EmptyActiveEveryoneEvenCase() =
    EmptyState(tab = Tab.Active, modifier = Modifier.fillMaxSize(), everyoneEven = true, onAddPerson = {})

@Composable
fun EmptyEvenCase() = EmptyState(tab = Tab.Even, modifier = Modifier.fillMaxSize())

@Composable
fun EmptyGroupsCase() = GroupsEmptyState(modifier = Modifier.fillMaxSize())

@Composable
fun GroupRowsCase() {
    Column(Modifier.fillMaxWidth()) {
        Fixtures.groupSummaries.forEachIndexed { index, summary ->
            if (index > 0) RowDivider(TextRowInset)
            GroupRow(summary = summary, onClick = {}, onDelete = {})
        }
    }
}

/** The Groups tab with its Archived section open: two in use, one archived (v3.7.0). */
@Composable
fun GroupsArchivedCase() = com.kg.merapaisa.ui.groups.GroupsList(
    groups = Fixtures.groupSummaries.take(2),
    archived = Fixtures.groupSummaries.drop(2).map { it.copy(group = it.group.copy(archived = true)) },
    showArchived = true,
    onToggleArchived = {}, onOpen = {}, onDelete = {}, onArchive = { _, _ -> }, onCreateGroup = {},
    modifier = Modifier.fillMaxSize()
)

/** Every group archived: the line says so, the section stays below, closed. */
@Composable
fun GroupsAllArchivedCase() = com.kg.merapaisa.ui.groups.GroupsList(
    groups = emptyList(),
    archived = Fixtures.groupSummaries.map { it.copy(group = it.group.copy(archived = true)) },
    showArchived = false,
    onToggleArchived = {}, onOpen = {}, onDelete = {}, onArchive = { _, _ -> }, onCreateGroup = {},
    modifier = Modifier.fillMaxSize()
)

/** Six members, unequal expenses, so the settle-up plan has something real to reduce. */
@Composable
fun GroupDetailCase() {
    GroupDetailScreen(
        group = Fixtures.group,
        members = Fixtures.groupMembers,
        expenses = Fixtures.groupExpenses,
        balances = Fixtures.groupBalances,
        transfers = Fixtures.groupTransfers,
        simplifyDebts = true,
        onBack = {}, onAddExpense = {}, onSettleUp = {},
        onDeleteExpense = {}, onSimplifyChange = {}
    )
}

/**
 * A group after part of it was moved to your ledger (v3.7.0): a moved payment under "Payments
 * between members", and a new expense since, so you hold a position again, with the line saying
 * so and the button to move it too.
 */
@Composable
fun GroupDetailMovedCase() {
    val you = com.kg.merapaisa.data.Person(id = 7, name = "You", currency = "INR", isSelf = true)
    val members = listOf(you) + Fixtures.groupMembers.take(2)
    GroupDetailScreen(
        group = Fixtures.group,
        members = members,
        expenses = listOf(
            com.kg.merapaisa.data.Expense(id = 1, groupId = 1, description = "Hotel, two nights", amountMinor = 9_000_00, paidByPersonId = 7),
            com.kg.merapaisa.data.Expense(id = 2, groupId = 1, description = "Boat", amountMinor = 1_800_00, paidByPersonId = 7),
            com.kg.merapaisa.data.Expense(id = 3, groupId = 1, description = com.kg.merapaisa.data.MOVED_TO_LEDGER,
                amountMinor = 3_000_00, paidByPersonId = 1, isSettlement = true),
            com.kg.merapaisa.data.Expense(id = 4, groupId = 1, description = com.kg.merapaisa.data.MOVED_TO_LEDGER,
                amountMinor = 3_000_00, paidByPersonId = 2, isSettlement = true)
        ),
        shares = listOf(
            com.kg.merapaisa.data.ExpenseShare(3, 7, 3_000_00),
            com.kg.merapaisa.data.ExpenseShare(4, 7, 3_000_00)
        ),
        balances = listOf(
            com.kg.merapaisa.data.MemberBalance(7, 1_200_00),
            com.kg.merapaisa.data.MemberBalance(1, -600_00),
            com.kg.merapaisa.data.MemberBalance(2, -600_00)
        ),
        transfers = listOf(
            com.kg.merapaisa.data.Transfer(1, 7, 600_00),
            com.kg.merapaisa.data.Transfer(2, 7, 600_00)
        ),
        simplifyDebts = true,
        onBack = {}, onAddExpense = {}, onSettleUp = {},
        onDeleteExpense = {}, onSimplifyChange = {},
        onMoveToLedger = {}
    )
}

/**
 * You are even overall but not pair by pair, Fewest payments off (v3.7.1): Asha owes you and you
 * owe Ravi, so Settle up lists both and the move is offered under your zero.
 */
@Composable
fun GroupDetailEvenPairsCase() {
    val you = com.kg.merapaisa.data.Person(id = 7, name = "You", currency = "INR", isSelf = true)
    val members = listOf(you) + Fixtures.groupMembers.take(2)
    val (asha, other) = Fixtures.groupMembers.take(2).map { it.id }
    GroupDetailScreen(
        group = Fixtures.group.copy(simplifyDebts = false),
        members = members,
        expenses = listOf(
            com.kg.merapaisa.data.Expense(id = 1, groupId = 1, description = "Houseboat", amountMinor = 2_400_00, paidByPersonId = 7),
            com.kg.merapaisa.data.Expense(id = 2, groupId = 1, description = "Fuel", amountMinor = 2_400_00, paidByPersonId = other)
        ),
        balances = listOf(
            com.kg.merapaisa.data.MemberBalance(7, 0),
            com.kg.merapaisa.data.MemberBalance(asha, -1_200_00),
            com.kg.merapaisa.data.MemberBalance(other, 1_200_00)
        ),
        transfers = listOf(
            com.kg.merapaisa.data.Transfer(asha, 7, 1_200_00),
            com.kg.merapaisa.data.Transfer(7, other, 1_200_00)
        ),
        simplifyDebts = false,
        onBack = {}, onAddExpense = {}, onSettleUp = {},
        onDeleteExpense = {}, onSimplifyChange = {},
        onMoveToLedger = {}
    )
}

/**
 * Payments between members, naming both: one to you, one by you, one between two others (v3.9.0).
 * The three cancel out and nobody's standing is listed, so the rows are in the picture at double
 * type too.
 */
@Composable
fun GroupDetailPaymentsCase() {
    val you = com.kg.merapaisa.data.Person(id = 7, name = "You", currency = "INR", isSelf = true)
    fun payment(id: Long, from: Long) = com.kg.merapaisa.data.Expense(
        id = id, groupId = 1, description = "Settlement", amountMinor = 1_250_50, paidByPersonId = from, isSettlement = true
    )
    GroupDetailScreen(
        group = Fixtures.group,
        members = listOf(you) + Fixtures.groupMembers.take(3),
        expenses = listOf(payment(1, 1), payment(2, 7), payment(3, 3)),
        shares = listOf(
            com.kg.merapaisa.data.ExpenseShare(1, 7, 1_250_50),
            com.kg.merapaisa.data.ExpenseShare(2, 3, 1_250_50),
            com.kg.merapaisa.data.ExpenseShare(3, 1, 1_250_50)
        ),
        balances = emptyList(),
        transfers = emptyList(),
        simplifyDebts = true,
        onBack = {}, onAddExpense = {}, onSettleUp = {},
        onDeleteExpense = {}, onSimplifyChange = {}
    )
}

@Composable
private fun RecordPaymentCase(draft: PaymentDraft) = RecordPaymentSheet(
    draft = draft,
    members = Fixtures.groupMembers,
    balances = Fixtures.groupBalances,
    currency = "INR",
    onRecord = {},
    onDismiss = {}
)

/** The same group with nothing outstanding, which is a different sentence on screen. */
@Composable
fun GroupDetailEvenCase() {
    GroupDetailScreen(
        group = Fixtures.group,
        members = Fixtures.groupMembers.take(3),
        expenses = emptyList(),
        balances = Fixtures.groupMembers.take(3).map { com.kg.merapaisa.data.MemberBalance(it.id, 0) },
        transfers = emptyList(),
        simplifyDebts = true,
        onBack = {}, onAddExpense = {}, onSettleUp = {},
        onDeleteExpense = {}, onSimplifyChange = {}
    )
}

// -- the split flow -------------------------------------------------------------------------

@Composable
fun SplitAmountCase() {
    SplitAmountScreen(
        amount = "12345.50",
        currency = "INR",
        onCurrencyChange = {}, onAmountChange = {}, onCancel = {}, onNext = {}
    )
}

/** Mixed currencies and a long name, so the picker has to show real signed balances. */
@Composable
fun SplitPickerCase() {
    SplitPickerScreen(
        allPersons = Fixtures.mixedPeople,
        selectedIds = setOf(1L, 3L),
        includeMe = true,
        onToggleMe = {}, onTogglePerson = {}, onAddPerson = {},
        onBack = {}, onCancel = {}, onNext = {}
    )
}

/** One person selected, which is the state the primary action must refuse. */
@Composable
fun SplitPickerTooFewCase() {
    SplitPickerScreen(
        allPersons = Fixtures.mixedPeople,
        selectedIds = setOf(1L),
        includeMe = false,
        onToggleMe = {}, onTogglePerson = {}, onAddPerson = {},
        onBack = {}, onCancel = {}, onNext = {}
    )
}

/**
 * The screen the rework is really about: locked shares, and the rest redistributing.
 *
 * `convert` returns the amount unchanged, since a gallery run has no network and conversion is
 * not what this case is for.
 */
@Composable
fun SplitAdjustmentsCase() {
    SplitAdjustmentsContent(
        convert = { amount, _, _ -> amount },
        amountMinor = 12_345_50,
        sourceCurrency = "INR",
        selectedPersons = Fixtures.mixedPeople.take(4),
        includeMe = true,
        note = Fixtures.LONG_NOTE,
        onNoteChange = {}, onBack = {}, onCancel = {}, onConfirm = {}
    )
}

/**
 * Two shares locked and the rest absorbing the difference.
 *
 * The state the split rework is really about, and the one no screenshot showed until now: a locked
 * share has to read as locked without relying on a tint.
 */
@Composable
fun SplitAdjustmentsLockedCase() {
    SplitAdjustmentsContent(
        convert = { amount, _, _ -> amount },
        amountMinor = 12_345_50,
        sourceCurrency = "INR",
        selectedPersons = Fixtures.mixedPeople.take(4),
        includeMe = true,
        note = "Dinner",
        onNoteChange = {}, onBack = {}, onCancel = {}, onConfirm = {},
        initiallyLockedIds = setOf(1L, 2L)
    )
}

// -- full screens ---------------------------------------------------------------------------

/** A day's worth of entries under each kind of heading, with a lakh figure in the column. */
@Composable
fun HistoryCase() = EntryHistoryContent(
    person = Fixtures.asha,
    entries = Fixtures.ashaHistory,
    onBack = {}, onEdit = {}, onDelete = {}, onReverse = {}, onClear = {}
)

/** Moves made, taken back and in another currency, between ordinary entries. */
@Composable
fun HistoryMovesCase() = EntryHistoryContent(
    person = Fixtures.asha,
    entries = Fixtures.movesOf(Fixtures.asha),
    onBack = {}, onEdit = {}, onDelete = {}, onReverse = {}, onClear = {},
    linked = Fixtures.moves.filter { it.moveId.isNotEmpty() },
    people = Fixtures.mixedPeople
)

@Composable
private fun SharedHistoryCase(history: Pair<List<Transaction>, SharedHistory>) = EntryHistoryContent(
    person = Fixtures.asha, entries = history.first, shared = history.second,
    onBack = {}, onEdit = {}, onDelete = {}, onReverse = {}, onClear = {}
)

/** With someone connected: what each of you disputes, a fix, and an entry they deleted. */
@Composable
fun HistoryDisputedCase() = SharedHistoryCase(SharedFixtures.disputes)

/** The rest of what can be said under an entry, and above all of them. */
@Composable
fun HistorySharedCase() = SharedHistoryCase(SharedFixtures.others)

@Composable
fun HistoryDisputedMoveCase() = SharedHistoryCase(SharedFixtures.move)

@Composable
fun HistoryDisputedEndedCase() = SharedHistoryCase(SharedFixtures.ended)

@Composable
fun HistoryConnectionCutCase() = SharedHistoryCase(SharedFixtures.cut)

/** People with something to settle, the longest name among them. */
@Composable
fun PeopleDisputedCase() = PeopleRows(Fixtures.mixedPeople, mapOf(1L to "1 disputed", 3L to "2 disputed, connection ended", 6L to "connection ended"))

/** What the arrow beside entry [id] asks, in [Fixtures.moves]. */
@Composable
private fun ReverseCase(
    person: PersonWithBalance, id: Int, choice: TakeBackChoice? = null, onlyUpTo: Int = Int.MAX_VALUE, phones: OnPhones = OnPhones()
) {
    val entries = remember { Fixtures.movesOf(person).filter { it.id <= onlyUpTo } }
    val linked = remember { Fixtures.moves.filter { it.moveId.isNotEmpty() } }
    ReverseQuestion(
        target = entries.first { it.id == id },
        person = person,
        entries = entries,
        linked = linked,
        people = Fixtures.mixedPeople,
        onReverse = {}, onTakeBack = {}, onDismiss = {},
        firstChoice = choice,
        phones = phones
    )
}

private fun everyoneHas(entries: List<Transaction>) = OnPhones(both = entries.map { it.personId to it.uid }.toSet())

/** What deleting Asha's entry [id] in [Fixtures.moves] asks. */
private fun deleteQuestion(id: Int): Question {
    val moves = Fixtures.moves
    val entries = moves.filter { it.personId == Fixtures.asha.id }
    return MoveWords(Fixtures.asha, entries, moves.filter { it.moveId.isNotEmpty() }, Fixtures.mixedPeople)
        .delete(entries.first { it.id == id })
}

/** The boxes by themselves: on the sheet they come after everyone the debt could go to. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoveSeenByBoxesCase() = SheetFrame(onDismissRequest = {}, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    val move = Fixtures.moveSeenBy
    SeenBy(move, Fixtures.mixedPeople, setOf(move.fromPersonId, move.toPersonId!!)) { _, _ -> }
}

@Composable
private fun EditSharedCase(uid: String, fixing: Boolean = false) {
    val line = SharedFixtures.disputes.second.lines.single { it.entry.uid == uid }
    EditEntrySheet(
        entry = line.entry, currency = "INR", onSave = {}, onDelete = {}, onDismiss = {},
        name = "Asha", fixing = fixing, disputes = line.disputes
    )
}

@Composable
private fun DeleteMoveCase(id: Int) {
    val question = remember { deleteQuestion(id) }
    DecisionDialog(
        title = question.title,
        body = question.body,
        confirmLabel = question.confirm,
        dismissLabel = "Keep it",
        destructive = true,
        onConfirm = {},
        onDismiss = {}
    )
}

@Composable
fun HistoryEmptyCase() = EntryHistoryContent(
    person = Fixtures.evenPerson,
    entries = emptyList(),
    onBack = {}, onEdit = {}, onDelete = {}, onReverse = {}, onClear = {}
)

/** Settings as it opens, the theme one row among the others. */
@Composable
fun SettingsCase() = SettingsScreen(
    people = Fixtures.mixedPeople,
    appLockEnabled = true,
    appLockAvailable = true,
    onAppLockChange = {},
    onImportLink = {},
    onBackupRestore = {},
    onExportCsv = {},
    canExport = true,
    onCheckUpdates = {},
    appVersion = "2.6.0",
    onDismiss = {},
    onApply = {}
)

/** Settings with your own UPI ID set. */
@Composable
fun SettingsUpiCase() = SettingsScreen(
    people = Fixtures.mixedPeople,
    appLockEnabled = true,
    appLockAvailable = true,
    onAppLockChange = {},
    onImportLink = {},
    onBackupRestore = {},
    onExportCsv = {},
    canExport = true,
    onCheckUpdates = {},
    appVersion = "3.6.0",
    onDismiss = {},
    onApply = {},
    myUpiId = "parth@example",
    connected = ConnectedWords.summary(Fixtures.connections)
)

@Composable
fun ConnectedPeopleCase() = ConnectedPeopleScreen(Fixtures.connections.copy(nameless = emptyList()), onPerson = {}, onNameless = {}, onClose = {})

@Composable
fun ConnectedNamelessCase() = ConnectedPeopleScreen(Fixtures.connections, onPerson = {}, onNameless = {}, onClose = {})

@Composable
private fun Naming(state: NamingState) =
    NamingScreen(state, persons = Fixtures.mixedPeople, onPerson = {}, onNewName = {}, onConnect = {}, onRemove = {}, onClose = {})

@Composable
fun NamingCase() = Naming(NamingState(Fixtures.connections.nameless.single(), personId = Fixtures.bilal.id))

@Composable
fun NamingNewCase() = Naming(NamingState(Fixtures.connections.nameless.single(), newName = "Bilal"))

@Composable
fun WhatLeavesCase() = WhatLeavesScreen(onClose = {})

@Composable
private fun Backup(state: com.kg.merapaisa.ui.BackupFlowState) = BackupDialog(
    state = state,
    onSaveBackup = {}, onRestore = {}, onPickFolder = {}, onTurnOffAuto = {}, onBackUpNow = {},
    onModeChange = {}, onApply = {}, onDismiss = {}
)

@Composable
fun BackupMenuCase() = Backup(Fixtures.backupMenu)

/** Replace from a CSV export, so the lost-groups warning is on screen. */
@Composable
fun BackupReviewCase() = Backup(Fixtures.backupReview)

/** Merge from a full backup, where people already here with no photo get the file's. */
@Composable
fun BackupReviewMergeCase() = Backup(Fixtures.backupReviewMerge)

@Composable
fun BackupDoneCase() = Backup(Fixtures.backupDone)

@Composable
fun BackupReviewConnectedCase() = Backup(Fixtures.backupReviewConnected)

@Composable
fun BackupReviewMergeConnectedCase() = Backup(Fixtures.backupReviewMergeConnected)

@Composable
fun BackupDoneConnectedCase() = Backup(Fixtures.backupDoneConnected)

@Composable
private fun Connect(step: ConnectStep, entries: Int = 14, asksName: Boolean = false, problem: ConnectProblem? = null, off: Boolean = false) = ConnectSheet(
    state = ConnectSheetState(1, "Asha", entries, if (asksName) "" else "Parth", asksName, step, problem = problem),
    onYourName = {}, onMake = {}, onSendAgain = {}, onStopShowing = {}, onAnswer = {}, onStopWaiting = {}, onReadOver = {},
    onCompare = {}, onAgain = {}, onRemove = {}, onNotify = {}, onPhoneSettings = {}, onClose = {}, notificationsOff = off
)

@Composable
private fun OpenLink(state: OpeningState) = OpenLinkScreen(
    state = state, persons = Fixtures.mixedPeople,
    onText = {}, onOpenText = {}, onPerson = {}, onNewName = {}, onYourName = {}, onConnect = {}, onClose = {}
)

@Composable
fun ConnectPasteCase() = OpenLink(OpeningState.Pasting())

/** Someone found by name, who is told what they will get. */
@Composable
fun ConnectJoiningCase() = OpenLink(OpeningState.Choosing(Fixtures.pairLink, personId = 2, entryCount = 14, yourName = "Asha"))

/** They are connected already, so this has to be another phone of theirs. */
@Composable
fun ConnectJoiningAgainCase() = OpenLink(OpeningState.Choosing(Fixtures.pairLink, personId = 2, entryCount = 14, yourName = "Asha", again = true))

/** Nobody by that name in the link's currency, though there is one in another, and your own name not yet given. */
@Composable
fun ConnectJoiningNewCase() = OpenLink(
    OpeningState.Choosing(Fixtures.pairLink.copy(name = "Diego Hernández"), newName = "Diego Hernández", asksName = true, problem = ConnectProblem.Relay(Ending.Offline))
)

@Composable
fun ConnectDamagedCase() = OpenLink(OpeningState.Unreadable(BadLink.Damaged))

@Composable
private fun Import(state: ImportFlowState) = ImportLedgerDialog(
    state = state,
    persons = Fixtures.mixedPeople,
    onTargetChange = {}, onNewPersonNameChange = {}, onToggleItem = {}, onApply = {},
    onPasteChange = {}, onPasteSubmit = {}, onDismiss = {}
)

@Composable
fun ImportPasteCase() = Import(ImportFlowState.Pasting())

/** One of every difference a comparison can find. */
@Composable
fun ImportConfirmCase() = Import(Fixtures.importConfirming)

@Composable
fun ImportHeldBackCase() = Import(Fixtures.importHeldBack)

@Composable
fun ImportFromConnectedCase() = Import(Fixtures.importFromConnected)

@Composable
fun ImportDoneCase() = Import(Fixtures.importDone)

@Composable
private fun Update(state: UpdateFlowState) = UpdateScreen(
    state = state,
    onDownload = { _, _ -> }, onInstall = {}, onGrantPermission = {}, onDismiss = {}, onClose = {}
)

@Composable
fun UpdateAvailableCase() = Update(Fixtures.updateAvailable)

@Composable
fun UpdateDownloadingCase() = Update(UpdateFlowState.Downloading("2.6.0", 42))

@Composable
fun UpdateInstallerFailedCase() = Update(UpdateFlowState.Failed("", downloaded = true))

@Composable
fun LockedCase() = LockedScreen(onUnlock = {})

@Composable
fun LockedNoScreenLockCase() = LockedScreen(onUnlock = {}, noScreenLock = true)

/**
 * The gallery's running order. The harness renders each of these in every theme, so this list is
 * the single place that decides what gets reviewed.
 */
/**
 * The launcher icon's one-colour layer (v3.7.1), as a themed icon draws it: the mark in the theme's
 * ink on a tinted circle, at a launcher's size and larger. Not on the launcher itself, where the
 * release app sits beside the debug one.
 */
@Composable
fun ThemedIconCase() {
    val theme = LocalAppTheme.current
    androidx.compose.foundation.layout.Row(
        modifier = Modifier.fillMaxWidth().background(theme.background)
            .padding(com.kg.merapaisa.ui.theme.Spacing.lg),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(com.kg.merapaisa.ui.theme.Spacing.lg),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
    ) {
        listOf(40, 64, 104).forEach { size ->
            Box(
                modifier = Modifier
                    .size(size.dp)
                    .background(theme.highlight, androidx.compose.foundation.shape.CircleShape),
                contentAlignment = androidx.compose.ui.Alignment.Center
            ) {
                androidx.compose.material3.Icon(
                    painter = androidx.compose.ui.res.painterResource(com.kg.merapaisa.R.drawable.ic_launcher_monochrome),
                    contentDescription = null,
                    tint = theme.primary,
                    // The layer is 108dp with the icon's 72dp in its middle, as an adaptive icon is.
                    modifier = Modifier.requiredSize((size * 1.5f).dp)
                )
            }
        }
    }
}

val GalleryCases: List<Pair<String, @Composable () -> Unit>> = listOf(
    "icon-themed" to { ThemedIconCase() },
    "people-rows" to { PeopleRowsCase() },
    "people-rows-whole" to { PeopleRowsWholeCase() },
    "people-disputed" to { PeopleDisputedCase() },
    "people-list-long" to { PeopleListLongCase() },
    "people-even" to { EvenPeopleCase() },
    "net-total-multi" to { NetTotalMultiCase() },
    "net-total-single" to { NetTotalSingleCase() },
    "net-total-multi-both-sides" to { NetTotalMultiCase(bothSides = true) },
    "net-total-single-both-sides" to { NetTotalSingleCase(bothSides = true) },
    "net-total-even" to { NetTotalEvenCase() },
    "numpad" to { NumPadCase() },
    "numpad-yen" to { NumPadYenCase() },
    "numpad-even" to { NumPadEvenCase() },
    "empty-active" to { EmptyActiveCase() },
    "empty-even" to { EmptyEvenCase() },
    "empty-active-everyone-even" to { EmptyActiveEveryoneEvenCase() },
    "empty-groups" to { EmptyGroupsCase() },
    "group-rows" to { GroupRowsCase() },
    "groups-archived" to { GroupsArchivedCase() },
    "group-detail-moved" to { GroupDetailMovedCase() },
    "groups-all-archived" to { GroupsAllArchivedCase() },
    "group-detail" to { GroupDetailCase() },
    "group-detail-payments" to { GroupDetailPaymentsCase() },
    "group-detail-even" to { GroupDetailEvenCase() },
    "group-detail-even-pairs" to { GroupDetailEvenPairsCase() },
    "split-amount" to { SplitAmountCase() },
    "split-picker" to { SplitPickerCase() },
    "split-picker-too-few" to { SplitPickerTooFewCase() },
    "split-adjustments" to { SplitAdjustmentsCase() },
    "split-adjustments-locked" to { SplitAdjustmentsLockedCase() },
    "history" to { HistoryCase() },
    "history-empty" to { HistoryEmptyCase() },
    "history-moves" to { HistoryMovesCase() },
    "history-disputed" to { HistoryDisputedCase() },
    "history-shared" to { HistorySharedCase() },
    "history-disputed-move" to { HistoryDisputedMoveCase() },
    "history-disputed-ended" to { HistoryDisputedEndedCase() },
    "history-connection-cut" to { HistoryConnectionCutCase() },
    "settings" to { SettingsCase() },
    "settings-upi" to { SettingsUpiCase() },
    "connected-people" to { ConnectedPeopleCase() },
    "connected-people-nameless" to { ConnectedNamelessCase() },
    "connected-naming" to { NamingCase() },
    "connected-naming-new" to { NamingNewCase() },
    "what-leaves" to { WhatLeavesCase() },
    "backup-menu" to { BackupMenuCase() },
    "backup-review" to { BackupReviewCase() },
    "backup-review-merge" to { BackupReviewMergeCase() },
    "backup-done" to { BackupDoneCase() },
    "backup-review-connected" to { BackupReviewConnectedCase() },
    "backup-review-merge-connected" to { BackupReviewMergeConnectedCase() },
    "backup-done-connected" to { BackupDoneConnectedCase() },
    "connect-paste" to { ConnectPasteCase() },
    "connect-joining" to { ConnectJoiningCase() },
    "connect-joining-again" to { ConnectJoiningAgainCase() },
    "connect-joining-new" to { ConnectJoiningNewCase() },
    "connect-damaged" to { ConnectDamagedCase() },
    "import-paste" to { ImportPasteCase() },
    "import-confirm" to { ImportConfirmCase() },
    "import-held-back" to { ImportHeldBackCase() },
    "import-from-connected" to { ImportFromConnectedCase() },
    "import-done" to { ImportDoneCase() },
    "update-available" to { UpdateAvailableCase() },
    "update-downloading" to { UpdateDownloadingCase() },
    "update-installer-failed" to { UpdateInstallerFailedCase() },
    "locked" to { LockedCase() },
    "locked-no-screen-lock" to { LockedNoScreenLockCase() },
    "walkthrough-0-theme" to { WalkthroughCase(0) },
    "walkthrough-0-theme-end" to { WalkthroughCase(0, end = true) },
    "walkthrough-1-welcome" to { WalkthroughCase(1) },
    "walkthrough-2-balances" to { WalkthroughCase(2) },
    "walkthrough-2-balances-end" to { WalkthroughCase(2, end = true) },
    "walkthrough-3-keypad" to { WalkthroughCase(3) },
    "walkthrough-3-keypad-end" to { WalkthroughCase(3, end = true) },
    "walkthrough-4-person" to { WalkthroughCase(4) },
    "walkthrough-4-person-end" to { WalkthroughCase(4, end = true) },
    "walkthrough-5-connecting" to { WalkthroughCase(5) },
    "walkthrough-5-connecting-end" to { WalkthroughCase(5, end = true) },
    "walkthrough-6-split" to { WalkthroughCase(6) },
    "walkthrough-6-split-end" to { WalkthroughCase(6, end = true) },
    "walkthrough-7-groups" to { WalkthroughCase(7) },
    "walkthrough-7-groups-end" to { WalkthroughCase(7, end = true) },
    "walkthrough-8-setup" to { WalkthroughCase(8) },
    "walkthrough-8-setup-replay" to { WalkthroughCase(7, replay = true) }
)

/**
 * One page of the walkthrough, as a first run shows it (counting the themes as page 0), or as the
 * replay from Settings does with [replay]. [end] scrolls a tall page to its foot, so
 * the callouts under the picture are photographed too. Keyed, so moving from one page's case to
 * the next starts a fresh pager rather than keeping the last one's page.
 */
@Composable
fun WalkthroughCase(page: Int, end: Boolean = false, replay: Boolean = false) {
    androidx.compose.runtime.key(page, end, replay) {
        com.kg.merapaisa.ui.walkthrough.WalkthroughScreen(
            finishLabel = if (replay) "Back to Settings" else "Start",
            onFinish = {},
            // A first run's pages start with the themes, the gallery's theme the one in use; a
            // replay from Settings has none.
            chooseTheme = if (replay) null else {
                {
                    com.kg.merapaisa.ui.walkthrough.WalkthroughThemes(
                        inUse = LocalAppTheme.current,
                        onChoose = {},
                        scrolledToEnd = end
                    )
                }
            },
            setUp = {
                // A first run has nothing set; a replay from Settings, everything.
                com.kg.merapaisa.ui.walkthrough.WalkthroughSetUp(
                    appLockEnabled = replay,
                    appLockAvailable = true,
                    onAppLockChange = {},
                    myUpiId = if (replay) "parth@example" else null,
                    onMyUpiId = {},
                    backupFolder = if (replay) "Backups" else null,
                    onPickFolder = {}
                )
            },
            initialPage = page,
            scrolledToEnd = end
        )
    }
}

// -- sheets and dialogs -----------------------------------------------------------------------

/**
 * Everything that opens a window of its own: the bottom sheets and the dialogs.
 *
 * Kept apart from [GalleryCases] because `captureToImage` cannot see a second window. The window
 * harness captures the whole display instead, which is also what a person sees: the sheet or the
 * dialog, over the scrim, over the themed background.
 */
val GalleryWindowCases: List<Pair<String, @Composable () -> Unit>> = listOf(
    "sheet-whats-new" to {
        com.kg.merapaisa.ui.whatsnew.WhatsNewSheet(
            whatsNew = com.kg.merapaisa.ui.whatsnew.whatsNewSince(lastSeen = 27)!!,
            onClose = {},
            onShowWalkthrough = {}
        )
    },
    "sheet-whats-new-skipped" to {
        com.kg.merapaisa.ui.whatsnew.WhatsNewSheet(
            whatsNew = com.kg.merapaisa.ui.whatsnew.whatsNewSince(lastSeen = 24, releases = Fixtures.skippedReleases)!!,
            onClose = {},
            onShowWalkthrough = {}
        )
    },
    "sheet-add-person" to { AddPersonDialog(onDismiss = {}, onAdd = { _, _, _, _, _ -> }) },
    "sheet-edit-person" to {
        EditPersonDialog(
            person = Fixtures.chaitanya.person,
            converting = false,
            conversionError = null,
            onDismiss = {},
            onSave = { _, _, _, _, _, _ -> }
        )
    },
    "sheet-edit-person-connected" to {
        EditPersonDialog(
            person = Fixtures.asha.person,
            converting = false,
            conversionError = null,
            onDismiss = {},
            onSave = { _, _, _, _, _, _ -> },
            currencyFixed = whyNotCurrency(Refusal.NotWhileConnected, "Asha", "INR")
        )
    },
    "sheet-edit-person-connecting" to {
        EditPersonDialog(
            person = Fixtures.asha.person,
            converting = false,
            conversionError = null,
            onDismiss = {},
            onSave = { _, _, _, _, _, _ -> },
            currencyFixed = whyNotCurrencyWhileConnecting("Asha", "INR")
        )
    },
    "sheet-own-upi" to {
        com.kg.merapaisa.ui.dialogs.OwnUpiSheet(
            current = "parth@example", yourName = "Parth", onDismiss = {}, onSave = {}
        )
    },
    "sheet-own-upi-empty" to {
        com.kg.merapaisa.ui.dialogs.OwnUpiSheet(current = null, yourName = null, onDismiss = {}, onSave = {})
    },
    "sheet-reminder-qr" to {
        ReminderSheet(
            person = Fixtures.asha, entries = Fixtures.ashaHistory, onDismiss = {},
            myUpiId = "parth@example", myName = "Parth"
        )
    },
    "sheet-reminder" to {
        ReminderSheet(person = Fixtures.chaitanya, entries = Fixtures.ashaHistory, onDismiss = {})
    },
    // Asha owes you rupees and there is no UPI ID yet (v3.7.1): the row that adds one.
    "sheet-reminder-add-upi" to {
        ReminderSheet(
            person = Fixtures.asha, entries = Fixtures.ashaHistory, onDismiss = {},
            myUpiId = null, myName = "Parth", onAddUpiId = {}
        )
    },
    "sheet-share" to {
        ShareLedgerSheet(
            state = Fixtures.shareState,
            onSenderNameChange = {}, onFullHistoryChange = {}, onShare = {}, onDismiss = {}
        )
    },
    "sheet-connect" to { Connect(ConnectStep.Start) },
    "sheet-connect-first" to { Connect(ConnectStep.Start, entries = 1, asksName = true) },
    "sheet-connect-offline" to { Connect(ConnectStep.Start, problem = ConnectProblem.Relay(Ending.Offline)) },
    "sheet-connect-qr" to { Connect(ConnectStep.Qr("", Fixtures.pairLink.write("https://parth-kg.github.io/MeraPaisa/p#"))) },
    "sheet-connect-sent" to { Connect(ConnectStep.Sent("", System.currentTimeMillis() + 20 * 60 * 60_000L)) },
    "sheet-connect-asked" to { Connect(ConnectStep.Asked("", "Asha K")) },
    "sheet-connect-waiting" to { Connect(ConnectStep.Waiting("", sent = true)) },
    "sheet-connect-used" to { Connect(ConnectStep.Over("", InviteState.Used, 0)) },
    "sheet-connect-unanswered" to { Connect(ConnectStep.Over("", InviteState.Unanswered, 0)) },
    "sheet-connected" to { Connect(ConnectStep.Connected(compared = Compared(matched = 12, theirs = 3, mine = 2))) },
    "sheet-connected-agreeing" to { Connect(ConnectStep.Connected(compared = Compared(matched = 1, keptHere = 2, keptThere = 1))) },
    "sheet-connected-comparing" to { Connect(ConnectStep.Connected(comparing = true)) },
    "sheet-connected-nothing-left" to { Connect(ConnectStep.Connected(compared = Compared(matched = 12))) },
    "sheet-connection" to { Connect(Fixtures.connection) },
    "sheet-connection-quiet" to { Connect(Fixtures.connection.copy(notify = false)) },
    "sheet-connection-change-disputed" to { Connect(Fixtures.connection.copy(changeDisputed = true)) },
    "sheet-connection-notifications-off" to { Connect(Fixtures.connection, off = true) },
    "sheet-notify" to { NotifySheet("Asha", lockOn = false, onTurnOn = {}, onClose = {}) },
    "sheet-notify-locked" to { NotifySheet("Asha", lockOn = true, onTurnOn = {}, onClose = {}) },
    "sheet-connection-comparing" to { Connect(ConnectStep.Connected(comparing = true, steady = true)) },
    "sheet-connect-again" to { Connect(ConnectStep.Again) },
    "sheet-connect-asked-again" to { Connect(ConnectStep.Asked("", "Asha K", again = true)) },
    "sheet-connection-leaving" to { Connect(ConnectStep.Leaving) },
    "dialog-remove-connection" to {
        DecisionDialog(
            title = "Remove the connection with Asha?", body = ConnectWords.removing("Asha", disputed = 2),
            confirmLabel = "Remove connection", dismissLabel = "Stay connected", destructive = true, onConfirm = {}, onDismiss = {}
        )
    },
    "sheet-refused" to { RefusedSheet(Refusal.Comparing, "Asha", onClose = {}) },
    "sheet-move-debt" to {
        MoveDebtDialog(
            state = Fixtures.moveDebt,
            people = Fixtures.mixedPeople,
            onKey = {}, onTargetChange = {}, onNoteChange = {}, onConfirm = {}, onDismiss = {}
        )
    },
    "sheet-move-what-you-owe" to {
        MoveDebtDialog(
            state = Fixtures.moveWhatYouOwe,
            people = Fixtures.mixedPeople,
            onKey = {}, onTargetChange = {}, onNoteChange = {}, onConfirm = {}, onDismiss = {}
        )
    },
    // More than the debt, both ways, then onto somebody in dollars, with and without a rate (v3.9.0).
    "sheet-move-debt-flip" to {
        MoveDebtDialog(
            state = Fixtures.moveDebtFlip,
            people = Fixtures.mixedPeople,
            onKey = {}, onTargetChange = {}, onNoteChange = {}, onConfirm = {}, onDismiss = {}
        )
    },
    "sheet-move-what-you-owe-flip" to {
        MoveDebtDialog(
            state = Fixtures.moveWhatYouOweFlip,
            people = Fixtures.mixedPeople,
            onKey = {}, onTargetChange = {}, onNoteChange = {}, onConfirm = {}, onDismiss = {}
        )
    },
    "sheet-move-debt-other-currency" to {
        MoveDebtDialog(
            state = Fixtures.moveDebtDollars,
            people = Fixtures.mixedPeople,
            onKey = {}, onTargetChange = {}, onNoteChange = {}, onConfirm = {}, onDismiss = {}
        )
    },
    "sheet-move-debt-no-rate" to {
        MoveDebtDialog(
            state = Fixtures.moveDebtNoRate,
            people = Fixtures.mixedPeople,
            onKey = {}, onTargetChange = {}, onNoteChange = {}, onConfirm = {}, onDismiss = {}
        )
    },
    "sheet-move-seen-by-boxes" to { MoveSeenByBoxesCase() },
    "sheet-move-seen-by" to {
        MoveDebtDialog(
            state = Fixtures.moveSeenBy,
            people = Fixtures.mixedPeople,
            onKey = {}, onTargetChange = {}, onNoteChange = {}, onConfirm = {}, onDismiss = {},
            connected = setOf(Fixtures.moveSeenBy.fromPersonId, Fixtures.moveSeenBy.toPersonId!!)
        )
    },
    "sheet-edit-entry" to {
        EditEntrySheet(
            entry = Fixtures.ashaHistory.first(),
            currency = "INR",
            onSave = {}, onDelete = {}, onDismiss = {}
        )
    },
    "sheet-edit-entry-disputable" to { EditSharedCase("dinner") },
    "sheet-fix-entry" to { EditSharedCase("tickets", fixing = true) },
    "dialog-withdraw-entry" to {
        val line = SharedFixtures.disputes.second.lines.single { it.entry.uid == "tickets" }
        val question = asksFirst(line, line.actions.last(), Fixtures.asha)!!
        DecisionDialog(question.title, question.body, question.confirm, onConfirm = {}, onDismiss = {}, dismissLabel = "Keep it", destructive = true)
    },
    // Once the connection is over, a disputed entry is yours to settle, and deleting it asks first.
    "dialog-delete-disputed" to {
        val line = SharedFixtures.disputes.second.lines.single { it.entry.uid == "tickets" }
        val delete = com.kg.merapaisa.ui.connect.LineAction(
            com.kg.merapaisa.ui.connect.Step.Drop, "tickets", "Delete it", goes = com.kg.merapaisa.ui.connect.Goes.Here
        )
        val question = asksFirst(line, delete, Fixtures.asha)!!
        DecisionDialog(question.title, question.body, question.confirm, onConfirm = {}, onDismiss = {}, dismissLabel = "Keep it", destructive = true)
    },
    "sheet-create-group" to {
        CreateGroupDialog(
            people = Fixtures.mixedPeople,
            defaultCurrency = "INR",
            onDismiss = {},
            onCreate = { _, _, _, _ -> }
        )
    },
    // Nobody in the ledger yet: the "Add a new person" row is the whole list (v3.7.0).
    "sheet-create-group-empty" to {
        CreateGroupDialog(people = emptyList(), defaultCurrency = "INR", onDismiss = {}, onCreate = { _, _, _, _ -> })
    },
    // Everyone in a long ledger to choose from, so the list runs on under the foot and its edge shows.
    "sheet-create-group-long" to {
        CreateGroupDialog(
            people = Fixtures.manyPeople,
            defaultCurrency = "INR",
            onDismiss = {},
            onCreate = { _, _, _, _ -> }
        )
    },
    // Three members and four people who could join, two of them ticked: the sheet as it looks once
    // someone is being added, with the count in the heading.
    "sheet-edit-group" to {
        EditGroupSheet(
            group = Fixtures.group,
            members = Fixtures.mixedPeople.take(3).map { it.person },
            people = Fixtures.mixedPeople,
            onDismiss = {},
            onSave = { _, _, _ -> },
            initiallySelectedIds = setOf(Fixtures.dollarPerson.id, Fixtures.shortName.id),
            // The first member paid for something, the second shares in it, the third is free to go.
            expenses = listOf(
                com.kg.merapaisa.data.Expense(id = 1, groupId = Fixtures.group.id, description = "Hotel",
                    amountMinor = 1_000_00, paidByPersonId = Fixtures.mixedPeople[0].id)
            ),
            shares = listOf(
                com.kg.merapaisa.data.ExpenseShare(1, Fixtures.mixedPeople[0].id, 500_00),
                com.kg.merapaisa.data.ExpenseShare(1, Fixtures.mixedPeople[1].id, 500_00)
            )
        )
    },
    "sheet-add-expense" to {
        AddExpenseDialog(
            members = Fixtures.groupMembers,
            currency = "INR",
            selfId = 1,
            onDismiss = {},
            onSave = { _, _, _, _ -> }
        )
    },
    // An expense opened to change it, with shares that aren't equal (v3.7.0).
    "sheet-edit-expense" to {
        val ids = Fixtures.groupMembers.map { it.id }
        AddExpenseDialog(
            members = Fixtures.groupMembers,
            currency = "INR",
            selfId = 1,
            onDismiss = {},
            onSave = { _, _, _, _ -> },
            editing = com.kg.merapaisa.ui.groups.ExpenseDraft(
                description = "Dinner at Thalassa",
                amountMinor = 4_200_00,
                paidByPersonId = ids[1],
                shares = com.kg.merapaisa.data.evenShares(4_200_00, ids.take(3))
            )
        )
    },
    // An expense saved with unequal shares opens with "Adjust the shares" already on (v3.7.0).
    "sheet-edit-expense-unequal" to {
        val ids = Fixtures.groupMembers.map { it.id }
        AddExpenseDialog(
            members = Fixtures.groupMembers.take(3),
            currency = "INR",
            selfId = 1,
            onDismiss = {},
            onSave = { _, _, _, _ -> },
            editing = com.kg.merapaisa.ui.groups.ExpenseDraft(
                description = "Deposit for the flat",
                amountMinor = 30_000_00,
                paidByPersonId = ids[0],
                shares = mapOf(ids[0] to 15_000_00L, ids[1] to 10_000_00L, ids[2] to 5_000_00L)
            )
        )
    },
    // Moving your part of a group to your ledger (v3.7.0): an INR and a USD person, then the
    // same with the dollar rate missing.
    "sheet-move-to-ledger" to {
        com.kg.merapaisa.ui.groups.MoveToLedgerSheet(
            groupName = "Goa, October", groupCurrency = "INR",
            flow = com.kg.merapaisa.ui.MoveFlowState(
                groupId = 1,
                lines = listOf(
                    com.kg.merapaisa.ui.MoveLineState(1, "Asha", "INR", 3_000_00, 3_000_00),
                    com.kg.merapaisa.ui.MoveLineState(2, "Diego Hernández", "USD", -1_250_00, -14_92),
                    com.kg.merapaisa.ui.MoveLineState(3, "Chaitanya Venkataraman", "INR", 618_92, 618_92)
                )
            ),
            onRetry = {}, onDismiss = {}, onMove = {}
        )
    },
    "sheet-move-to-ledger-no-rate" to {
        com.kg.merapaisa.ui.groups.MoveToLedgerSheet(
            groupName = "Goa, October", groupCurrency = "INR",
            flow = com.kg.merapaisa.ui.MoveFlowState(
                groupId = 1,
                lines = listOf(
                    com.kg.merapaisa.ui.MoveLineState(1, "Asha", "INR", 3_000_00, 3_000_00),
                    com.kg.merapaisa.ui.MoveLineState(2, "Diego Hernández", "USD", -1_250_00, null)
                )
            ),
            onRetry = {}, onDismiss = {}, onMove = {}
        )
    },
    "sheet-settle-up" to {
        SettleUpSheet(
            transfers = Fixtures.groupTransfers,
            members = Fixtures.groupMembers,
            balances = Fixtures.groupBalances,
            currency = "INR",
            onRecord = {},
            onDismiss = {}
        )
    },
    // An even group still records a payment (v3.9.0).
    "sheet-settle-up-even" to {
        SettleUpSheet(
            transfers = emptyList(),
            members = Fixtures.groupMembers,
            balances = Fixtures.groupMembers.map { com.kg.merapaisa.data.MemberBalance(it.id, 0) },
            currency = "INR",
            onRecord = {},
            onDismiss = {}
        )
    },
    // Recording a payment (v3.9.0): part of one the plan lists, more than it, and one it never had.
    "sheet-record-payment" to { RecordPaymentCase(PaymentDraft(2, 1, 1_500_00, fromPlan = true)) },
    "sheet-record-payment-over" to { RecordPaymentCase(PaymentDraft(2, 1, 4_000_00, fromPlan = true)) },
    "sheet-record-payment-other" to { RecordPaymentCase(PaymentDraft(3, 4, 12_34_567_50)) },
    "dialog-delete-person" to {
        val person = Fixtures.chaitanya
        DecisionDialog(
            title = "Delete ${person.name}?",
            body = "Removes the ${amountString(person.balanceMinor, person.currency)} they owe you and their " +
                "23 entries. It also removes 2 group expenses they paid for, changing what the " +
                "other members of those groups owe. This can't be undone.",
            confirmLabel = "Delete",
            dismissLabel = "Keep ${person.name}",
            destructive = true,
            onConfirm = {},
            onDismiss = {}
        )
    },
    // The sentences MainScreen, EditEntrySheet and GroupDetailScreen build for these cases.
    "sheet-pay-qr" to {
        com.kg.merapaisa.ui.pay.PayQrSheet(
            personName = "Asha", amountMinor = 1_200_00,
            link = com.kg.merapaisa.data.upiPayLink("parth@example", "Parth", 1_200_00),
            myUpiId = "parth@example", onNotYet = {}, onPaid = {}
        )
    },
    "dialog-settle-up" to {
        DecisionDialog(
            title = "Settle up with Asha?",
            body = "Records Asha paying you ${amountString(1_250_00, "INR")}, which squares you, and " +
                "moves them to Even.",
            confirmLabel = "Settle up",
            dismissLabel = "Not yet",
            onConfirm = {},
            onDismiss = {}
        )
    },
    "sheet-edit-move" to {
        EditEntrySheet(
            entry = Fixtures.moves.first { it.id == 43 }, currency = "INR",
            onSave = {}, onDelete = {}, onDismiss = {}, isMove = true, deleting = deleteQuestion(43)
        )
    },
    "dialog-delete-move" to { DeleteMoveCase(41) },
    "dialog-delete-move-taken-back" to { DeleteMoveCase(48) },
    "dialog-delete-take-back" to { DeleteMoveCase(50) },
    "dialog-delete-entry" to {
        DecisionDialog(
            title = "Delete this entry?",
            body = "The ${amountString(340_00, "INR")} goes from the history, and the balance moves " +
                "back by that much. This can't be undone.",
            confirmLabel = "Delete",
            dismissLabel = "Keep it",
            destructive = true,
            onConfirm = {},
            onDismiss = {}
        )
    },
    "dialog-delete-expense" to {
        DecisionDialog(
            title = "Delete Hotel?",
            body = "Removes this ${amountString(6_000_00, "INR")} expense from the group, and what its " +
                "members owe each other changes to match. This can't be undone.",
            confirmLabel = "Delete",
            dismissLabel = "Keep it",
            destructive = true,
            onConfirm = {},
            onDismiss = {}
        )
    },
    "dialog-delete-group" to {
        DecisionDialog(
            title = "Delete Goa, October?",
            body = "Removes every expense and payment in it, and what its members owe each " +
                "other there. Balances on Active and Even don't change. This can't be undone.",
            confirmLabel = "Delete",
            dismissLabel = "Keep the group",
            destructive = true,
            onConfirm = {},
            onDismiss = {}
        )
    },
    "dialog-clear-history" to {
        DecisionDialog(
            title = "Clear Asha's history?",
            body = "Deletes 14 entries. The ${amountString(1_200_00, "INR")} Asha owes you from them " +
                "is kept as an opening balance. This can't be undone.",
            confirmLabel = "Clear history",
            dismissLabel = "Keep the history",
            destructive = true,
            onConfirm = {},
            onDismiss = {}
        )
    },
    "dialog-clear-blocked" to { RefusedSheet(whyNotClear(Refusal.NotWhileConnected, "Asha"), onClose = {}) },
    "dialog-import-deletions" to {
        DecisionDialog(
            title = "Delete 2 entries here?",
            body = "You ticked 2 entries the sender removed, so recording this takes them out of " +
                "your ledger too. This can't be undone.",
            confirmLabel = "Delete and record",
            dismissLabel = "Go back",
            destructive = true,
            onConfirm = {},
            onDismiss = {}
        )
    },
    // Taking a move back (v3.9.1): how much to undo, before and after choosing, with the partner's line.
    "sheet-take-back-unchosen" to { ReverseCase(Fixtures.asha, 43) },
    "sheet-take-back-move" to { ReverseCase(Fixtures.asha, 41, TakeBackChoice.JustTheMove) },
    "sheet-take-back-everything" to { ReverseCase(Fixtures.asha, 41, TakeBackChoice.EverythingAfter) },
    // Nothing newer, so one question; then a range with several moves in it; then a lone half.
    "dialog-take-back-move" to { ReverseCase(Fixtures.asha, 43, onlyUpTo = 43) },
    "dialog-reverse-with-moves" to { ReverseCase(Fixtures.asha, 40) },
    "dialog-reverse-connected" to { ReverseCase(Fixtures.asha, 40, phones = everyoneHas(Fixtures.moves)) },
    "sheet-take-back-connected" to { ReverseCase(Fixtures.asha, 41, TakeBackChoice.EverythingAfter, phones = everyoneHas(Fixtures.moves)) },
    "dialog-reverse-move-half-gone" to { ReverseCase(Fixtures.shortName, 52) },
    // Not destructive: it adds a line and removes none, so its confirm keeps the accent.
    "dialog-reverse" to {
        DecisionDialog(
            title = "Reverse this entry and the newer ones?",
            body = "Adds one entry of ${amountString(340_00, "INR")} in their favour that cancels " +
                "this entry and the 2 newer ones, so Asha's balance goes back to what it was " +
                "before. Nothing is deleted: the old entries stay in the history.",
            confirmLabel = "Reverse entries",
            dismissLabel = "Don't reverse",
            onConfirm = {},
            onDismiss = {}
        )
    },
    "dialog-replace-ledger" to {
        DecisionDialog(
            title = "Replace your ledger?",
            // The sentence BackupDialog builds for these counts.
            body = "Deletes 9 people, 61 entries and 3 groups. This can't be undone.",
            warning = "A CSV export puts no groups back.",
            confirmLabel = "Replace my ledger",
            dismissLabel = "Keep my ledger",
            destructive = true,
            onConfirm = {},
            onDismiss = {}
        )
    },
    "dialog-convert-currency" to {
        ConvertCurrencyDialog(
            personName = "Asha",
            from = "INR",
            to = "USD",
            onConvert = {},
            onRelabel = {},
            onDismiss = {}
        )
    },
    // The theme picker as it opens, and trying the theme five along, across the line between dark
    // and light, so every theme is seen as the sheet and as the picture inside one.
    "sheet-theme" to {
        ThemeSheet(inUse = LocalAppTheme.current, people = Fixtures.mixedPeople, onDismiss = {}, onUse = {})
    },
    "sheet-theme-trying" to {
        val inUse = LocalAppTheme.current
        ThemeSheet(
            inUse = inUse,
            people = Fixtures.mixedPeople,
            onDismiss = {},
            onUse = {},
            startWith = themes[(themes.indexOf(inUse) + themes.size / 2) % themes.size].name
        )
    }
)

// -- Android Studio previews ---------------------------------------------------------------

@Preview(name = "People rows, Neel", heightDp = 620)
@Composable
private fun PreviewPeopleNeel() = GalleryFrame(themes.first { it.name == "Neel" }) { PeopleRowsCase() }

@Preview(name = "People rows, Diya", heightDp = 620)
@Composable
private fun PreviewPeopleDiya() = GalleryFrame(themes.first { it.name == "Diya" }) { PeopleRowsCase() }

@Preview(name = "Net position, Gulab")
@Composable
private fun PreviewNetTotalGulab() = GalleryFrame(themes.first { it.name == "Gulab" }) { NetTotalMultiCase() }

@Preview(name = "Group detail, Monsoon", heightDp = 800)
@Composable
private fun PreviewGroupMonsoon() = GalleryFrame(themes.first { it.name == "Monsoon" }) { GroupDetailCase() }

@Preview(name = "Numpad, Kamal", heightDp = 620)
@Composable
private fun PreviewNumPadKamal() = GalleryFrame(themes.first { it.name == "Kamal" }) { NumPadCase() }
