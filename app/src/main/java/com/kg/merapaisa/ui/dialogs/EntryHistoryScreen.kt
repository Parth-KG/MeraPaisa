package com.kg.merapaisa.ui.dialogs

import com.kg.merapaisa.ui.connect.RefusedSheet
import com.kg.merapaisa.ui.connect.whyNotClear
import com.kg.merapaisa.ui.format.entrySpoken
import com.kg.merapaisa.ui.ButtonLabel
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kg.merapaisa.LocalAppTheme
import com.kg.merapaisa.data.PersonWithBalance
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.ui.DecisionDialog
import com.kg.merapaisa.ui.MainViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.kg.merapaisa.ui.RowDivider
import com.kg.merapaisa.ui.TextRowInset
import com.kg.merapaisa.ui.format.AmountText
import com.kg.merapaisa.ui.format.SignStyle
import com.kg.merapaisa.ui.format.amountSpoken
import com.kg.merapaisa.ui.format.amountString
import com.kg.merapaisa.ui.theme.MeraPaisaType
import com.kg.merapaisa.ui.theme.Shapes
import com.kg.merapaisa.ui.theme.Spacing
import com.kg.merapaisa.ui.walkthrough.TourId
import com.kg.merapaisa.ui.walkthrough.tourTarget
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import com.kg.merapaisa.ui.coversLedger
import com.kg.merapaisa.sync.rules.Refusal
import com.kg.merapaisa.ui.connect.ConnectViewModel
import com.kg.merapaisa.ui.connect.Goes
import com.kg.merapaisa.ui.connect.HistoryLine
import com.kg.merapaisa.ui.connect.HistoryNotice
import com.kg.merapaisa.ui.connect.LineAction
import com.kg.merapaisa.ui.connect.NoticeStep
import com.kg.merapaisa.ui.connect.SharedHistory
import com.kg.merapaisa.ui.connect.Step
import com.kg.merapaisa.ui.connect.historyOf
import com.kg.merapaisa.ui.LIST_STACK_FONT_SCALE
import com.kg.merapaisa.ui.LabelAndAmount
import com.kg.merapaisa.ui.listTitleMaxLines

/**
 * Everything ever recorded with one person, newest first.
 *
 * This was an AlertDialog with a LazyColumn inside it and three more AlertDialogs stacked on top,
 * which is a whole ledger read through a letterbox: a dialog is sized for a question, and a
 * person's history is the longest thing in the app. It is a screen now, built like
 * `GroupDetailScreen`, and the two decisions it still asks for are the only dialogs left.
 *
 * The entries are grouped by day. A flat run of timestamps makes you read the date on every line
 * to work out where one day ends, whereas a heading says it once and the lines below it only have
 * to carry a time.
 */
@Composable
fun EntryHistoryScreen(person: PersonWithBalance, viewModel: MainViewModel, connecting: ConnectViewModel, onBack: () -> Unit) {
    // Keyed on the person, because `getTransactions` builds a fresh Flow on every call and
    // collecting a new one each recomposition would restart the query for nothing.
    val stream = remember(person.id) { viewModel.getTransactions(person.id) }
    val entries by stream.collectAsState(initial = emptyList())
    val linked by viewModel.linkedEntries.collectAsState()
    val people by viewModel.persons.collectAsState()
    val phone by connecting.phone.collectAsState()
    val ending by connecting.lastTurn.collectAsState()
    val shared = remember(person, entries, phone, ending, people) {
        historyOf(person, entries, phone, ending, people.associate { it.id to it.name }, System.currentTimeMillis())
    }

    LifecycleResumeEffect(person.id) {
        connecting.reading(person.id, true)
        onPauseOrDispose { connecting.reading(person.id, false) }
    }

    EntryHistoryContent(
        person = person,
        entries = entries,
        onBack = onBack,
        onEdit = viewModel::editTransaction,
        onDelete = viewModel::deleteTransaction,
        onReverse = { target -> viewModel.rollbackToTransaction(person, target) },
        onClear = { viewModel.clearTransactionsForPerson(person.id) },
        linked = linked,
        people = people,
        onTakeBack = viewModel::takeBackMove,
        shared = shared,
        onStep = { connecting.take(person.id, it) },
        onFix = { uid, to -> connecting.fix(person.id, uid, to) },
        onRefused = { connecting.sayWhyNot(person.id, it) },
        onNotice = { notice, step ->
            when (step) {
                NoticeStep.ConnectAgain -> connecting.openFor(person.id, again = true)
                NoticeStep.GotIt -> connecting.heardOf(person.id, notice.ids)
                NoticeStep.ComparedRead -> connecting.comparedRead(person.id)
                NoticeStep.EndRead -> connecting.endRead(person.id)
            }
        }
    )
}

/**
 * The screen itself, given the entries, so the gallery can draw it without a database. [linked] is
 * every entry in the ledger that is part of a move, and [people] everyone, to name who else undoing
 * one touches. [shared] is where each entry stands with someone connected (v4.0.0): with nobody
 * connected it is the entries and nothing else.
 */
@Composable
fun EntryHistoryContent(
    person: PersonWithBalance,
    entries: List<Transaction>,
    onBack: () -> Unit,
    onEdit: (Transaction) -> Unit,
    onDelete: (Transaction) -> Unit,
    onReverse: (Transaction) -> Unit,
    onClear: () -> Unit,
    linked: List<Transaction> = emptyList(),
    people: List<PersonWithBalance> = emptyList(),
    onTakeBack: (Transaction) -> Unit = {},
    shared: SharedHistory = SharedHistory(entries.map { HistoryLine(it) }),
    onStep: (LineAction) -> Unit = {},
    onFix: (String, Transaction) -> Unit = { _, _ -> },
    onRefused: (Refusal) -> Unit = {},
    onNotice: (HistoryNotice, NoticeStep) -> Unit = { _, _ -> }
) {
    val theme = LocalAppTheme.current
    val lines = shared.lines
    val words = remember(person, entries, linked, people, shared.phones) { MoveWords(person, entries, linked, people, shared.phones) }

    var showClearConfirm by remember { mutableStateOf(false) }
    var pendingReversal by remember { mutableStateOf<Transaction?>(null) }
    var editing by remember { mutableStateOf<HistoryLine?>(null) }
    var fixing by remember { mutableStateOf<HistoryLine?>(null) }
    var asking by remember { mutableStateOf<Pair<HistoryLine, LineAction>?>(null) }
    // Which field a long-press asked for, so the sheet opens with it ready. A tap asks for none.
    var editingField by remember { mutableStateOf<EntryField?>(null) }

    // The screen is switched on by state and drawn over the people list rather than pushed onto a
    // back stack, so back has to be caught here or it would fall through to the list underneath.
    BackHandler(enabled = true) { onBack() }

    val count = if (entries.size == 1) "1 entry" else "${entries.size} entries"
    val disputed = lines.count { it.disputed }

    /** What can't be undone is asked about first. The rest is undone by the next tap. */
    fun take(line: HistoryLine, action: LineAction) {
        if (action.step == Step.Fix) fixing = line
        else if (asksFirst(line, action, person) != null) asking = line to action
        else onStep(action)
    }
    // The whole history is one column of figures, across the days.

    Column(modifier = Modifier.fillMaxSize().background(theme.background).coversLedger()) {

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                )
                .padding(horizontal = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.widthIn(min = 48.dp).heightIn(min = 48.dp)
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = theme.textPrimary
                )
            }
            Spacer(Modifier.weight(1f))
            // Clearing stays in the top bar rather than moving to a named button at the foot. It
            // is rare and destructive, and the foot of a screen is where the thing you came to do
            // belongs. There is nothing to clear on an empty history, and an item that always
            // refuses is worse than no item.
            if (entries.isNotEmpty()) {
                TextButton(
                    onClick = { showClearConfirm = true },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    ButtonLabel("Clear history", color = theme.textPrimary)
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(horizontal = Spacing.lg)
        ) {
            Text(
                "${person.name}'s history",
                style = MeraPaisaType.screenTitle,
                color = theme.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (lines.isNotEmpty()) {
                Text(if (disputed == 0) count else "$count, $disputed disputed", style = MeraPaisaType.label, color = theme.textSecondary)
            }
        }

        if (lines.isEmpty()) {
            Text(
                "Nothing recorded with ${person.name} yet.",
                style = MeraPaisaType.body,
                color = theme.textSecondary,
                modifier = Modifier
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .padding(start = Spacing.lg, end = Spacing.lg, top = Spacing.xl)
            )
        }

        val days = rememberDays(lines)

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
                ),
            contentPadding = PaddingValues(bottom = Spacing.lg)
        ) {
            items(shared.notices) { notice -> Notice(notice) { onNotice(notice, it) } }
            days.forEach { day ->
                item(key = "day-${day.key}") { DayHeading(day.heading) }
                // The index restarts inside each day, so the first line of a day carries no
                // hairline: the heading above it is already the separation.
                itemsIndexed(day.lines, key = { _, line -> day.keyOf(line) }) { index, line ->
                    val t = line.entry
                    fun edit(field: EntryField?) {
                        // Said before anything is typed, rather than when it is saved.
                        if (line.stays != null && line.stays != Refusal.HalfOfMove) onRefused(line.stays)
                        else { editingField = field; editing = line }
                    }
                    Column {
                        if (index > 0) RowDivider(TextRowInset)
                        EntryRow(
                            line = line,
                            person = person,
                            time = day.timeOf(t),
                            onEdit = { edit(null) },
                            onEditField = ::edit,
                            onReverse = { pendingReversal = t },
                            onStep = { take(line, it) },
                            isMove = words.moveOf(t) != null || line.stays == Refusal.HalfOfMove,
                            reverseLabel = if (words.canTakeBack(t)) "Take back this move" else "Reverse this entry and the newer ones"
                        )
                    }
                }
            }
        }
    }

    editing?.let { line ->
        val target = line.entry
        EditEntrySheet(
            entry = target,
            currency = person.currency,
            onSave = {
                onEdit(it)
                editing = null
            },
            onDelete = {
                onDelete(it)
                editing = null
            },
            onDismiss = { editing = null },
            focus = editingField,
            isMove = words.moveOf(target) != null,
            deleting = words.delete(target),
            name = person.name,
            theirMove = line.stays == Refusal.HalfOfMove,
            noteStays = line.noteStays,
            disputes = line.disputes,
            onDispute = {
                editing = null
                take(line, it)
            }
        )
    }

    fixing?.let { line ->
        EditEntrySheet(
            entry = line.toFix ?: line.entry,
            currency = person.currency,
            onSave = {
                onFix(line.actions.first { action -> action.step == Step.Fix }.id, it)
                fixing = null
            },
            onDelete = {},
            onDismiss = { fixing = null },
            isMove = line.entry.moveId.isNotEmpty(),
            name = person.name,
            fixing = true
        )
    }

    asking?.let { (line, action) ->
        val question = asksFirst(line, action, person)
        if (question == null) asking = null
        else DecisionDialog(
            title = question.title,
            body = question.body,
            confirmLabel = question.confirm,
            dismissLabel = if (action.step == Step.SameOne) "Keep both" else "Keep it",
            destructive = true,
            onConfirm = { onStep(action); asking = null },
            onDismiss = { asking = null }
        )
    }

    pendingReversal?.let { target ->
        ReverseQuestion(
            target = target,
            person = person,
            entries = entries,
            linked = linked,
            people = people,
            phones = shared.phones,
            onReverse = {
                onReverse(it)
                pendingReversal = null
            },
            onTakeBack = {
                onTakeBack(it)
                pendingReversal = null
            },
            onDismiss = { pendingReversal = null }
        )
    }

    if (showClearConfirm && shared.tied != null) {
        RefusedSheet(whyNotClear(shared.tied, person.name), onClose = { showClearConfirm = false })
    } else if (showClearConfirm) {
        // What is owed survives a clear: the balance is derived from these rows, so clearing them
        // carries the outstanding amount across as one opening entry. Saying so is the difference
        // between a warning somebody reads and one they guess at. The figure is written into the
        // sentence with no sign, because the words either side of it already say which way it runs.
        val direct = entries.sumOf { it.amountMinor }
        val figure = amountString(direct, person.currency, SignStyle.None)
        val body = when {
            direct == 0L ->
                "Deletes $count. They come to zero, so the balance stays where it is. " +
                    "This can't be undone."

            direct > 0 ->
                "Deletes $count. The $figure ${person.name} owes you from them is kept as an " +
                    "opening balance. This can't be undone."

            else ->
                "Deletes $count. The $figure you owe ${person.name} from them is kept as an " +
                    "opening balance. This can't be undone."
        }
        DecisionDialog(
            title = "Clear ${person.name}'s history?",
            body = body,
            confirmLabel = "Clear history",
            dismissLabel = "Keep the history",
            destructive = true,
            onConfirm = {
                onClear()
                showClearConfirm = false
            },
            onDismiss = { showClearConfirm = false }
        )
    }
}

/** A day's worth of entries, with the heading and the clock already worked out for them. */
private class HistoryDay(
    val key: String,
    val heading: String,
    val lines: List<HistoryLine>,
    private val clock: SimpleDateFormat
) {
    fun timeOf(entry: Transaction): String = clock.format(Date(entry.timestamp))

    /** An entry keeps its place when it stops counting and has no row of its own any more. */
    fun keyOf(line: HistoryLine): String =
        if (lines.count { it.entry.uid == line.entry.uid } == 1) "entry-${line.entry.uid}" else "entry-${line.entry.uid}-${line.entry.id}"
}

/**
 * Cuts the history into days, newest first.
 *
 * The rows arrive ordered by time, so grouping by a day key keeps that order without a second
 * sort. The key is a formatted date rather than a division of the timestamp: days are not all the
 * same length once a clock changes, and the phone's own calendar is the only thing that knows
 * where this person's midnight falls.
 *
 * Today and yesterday are named in words because that is how anybody would say them out loud, and
 * the year is left off within this one, where it is the same on every line and carries nothing.
 */
@Composable
private fun rememberDays(lines: List<HistoryLine>): List<HistoryDay> {
    val locale = Locale.getDefault()
    return remember(lines, locale) {
        val key = SimpleDateFormat("yyyy-MM-dd", locale)
        val thisYear = SimpleDateFormat("EEEE d MMMM", locale)
        val otherYear = SimpleDateFormat("d MMMM yyyy", locale)
        val clock = SimpleDateFormat("h:mm a", locale)

        val calendar = Calendar.getInstance()
        val todayKey = key.format(calendar.time)
        val currentYear = calendar.get(Calendar.YEAR)
        calendar.add(Calendar.DAY_OF_YEAR, -1)
        val yesterdayKey = key.format(calendar.time)

        lines.groupBy { key.format(Date(it.entry.timestamp)) }.map { (dayKey, sameDay) ->
            val date = Date(sameDay.first().entry.timestamp)
            val stamp = Calendar.getInstance().apply { time = date }
            HistoryDay(
                key = dayKey,
                heading = when {
                    dayKey == todayKey -> "Today"
                    dayKey == yesterdayKey -> "Yesterday"
                    stamp.get(Calendar.YEAR) == currentYear -> thisYear.format(date)
                    else -> otherYear.format(date)
                },
                lines = sameDay,
                clock = clock
            )
        }
    }
}

/** The date over a day's entries. Sentence case, quiet, with air above it and none below. */
@Composable
private fun DayHeading(text: String) {
    val theme = LocalAppTheme.current
    Text(
        text,
        style = MeraPaisaType.sectionTitle,
        color = theme.textSecondary,
        modifier = Modifier.padding(
            start = Spacing.lg,
            end = Spacing.lg,
            top = Spacing.xl,
            bottom = Spacing.sm
        )
    )
}

/**
 * What an entry is called in the history. An entry with no note is named for what made it: the
 * keypad button ("You owe them" under a "They paid for you" entry described a debt the entry had
 * not created), or a payment by UPI recorded from Show QR.
 */
internal fun entryTitle(entry: Transaction): String = entry.note.ifBlank {
    when {
        entry.paidByUpi && entry.amountMinor > 0 -> "You paid by UPI"
        entry.paidByUpi -> "They paid by UPI"
        entry.amountMinor > 0 -> "You paid for them"
        else -> "They paid for you"
    }
}

/**
 * The quieter line under it: when, and for a UPI payment with a note of its own, that it went by
 * UPI. Said in words rather than an icon, so it reads the same to everyone and to TalkBack.
 */
internal fun entryDetail(entry: Transaction, time: String): String =
    if (entry.paidByUpi && entry.note.isNotBlank()) "$time, by UPI" else time

/**
 * What is asked before a step that can't be undone (v4.0.0), or null where the next tap undoes it:
 * a dispute ends by accepting, and a change that is withdrawn can be made again. Deleting a disputed
 * entry once the connection is over asks too, as every delete does.
 */
internal fun asksFirst(line: HistoryLine, action: LineAction, person: PersonWithBalance): Question? {
    val figure = amountString(line.entry.amountMinor, person.currency, SignStyle.None)
    return when {
        action.step == Step.SameOne -> Question(
            title = "Keep only ${person.name}'s entry?",
            body = "Yours is deleted on both phones, and ${person.name}'s $figure stays. This can't be undone.",
            confirm = "Delete mine"
        )
        action.goes == Goes.Everyone -> Question(
            title = "Delete this move?",
            body = "It goes from your ledger and from everyone in it you're still connected with. This can't be undone."
        )
        action.goes == Goes.Here -> Question(
            title = if (line.entry.moveId.isEmpty()) "Delete this entry?" else "Delete this move?",
            body = "It goes from your ledger, so the $figure ${if (line.counts) "stops counting" else "never counts"}. This can't be undone."
        )
        // A change that is withdrawn leaves the entry as it was, and so does a delete.
        action.step != Step.Withdraw || line.counts -> null
        line.entry.moveId.isNotEmpty() -> Question(
            title = "Withdraw this move?",
            body = "It goes from everyone in it, with anything you did to it afterwards. This can't be undone.",
            confirm = "Withdraw"
        )
        else -> Question(
            title = "Withdraw this entry?",
            body = "It goes from both phones, so the $figure never counts. This can't be undone.",
            confirm = "Withdraw"
        )
    }
}

/** Something to answer or to know about, above the days. */
@Composable
private fun Notice(notice: HistoryNotice, onAnswer: (NoticeStep) -> Unit) {
    val theme = LocalAppTheme.current
    Column(Modifier.fillMaxWidth().padding(top = Spacing.lg)) {
        Column(Modifier.padding(horizontal = Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            notice.lines.forEach { Text(it, style = MeraPaisaType.body, color = theme.textPrimary) }
        }
        if (notice.steps.isNotEmpty()) FlowRow(Modifier.padding(horizontal = Spacing.xs)) {
            notice.steps.forEach { step ->
                TextButton(onClick = { onAnswer(step) }, modifier = Modifier.heightIn(min = 48.dp)) { ButtonLabel(step.label, color = theme.primary) }
            }
        }
    }
}

/**
 * One line of the ledger: a row on the background, not a tile.
 *
 * The figure keeps its sign and its ink, because an entry is money running one way or the other
 * and this is the one screen where you can see which. An entry with no note says the direction in
 * words instead, so the row never opens with an empty line.
 *
 * The two actions sit apart. Tapping the line opens it for correction, which is what you reach for
 * after a typo; reversing is its own button because it reaches past this entry to every newer one,
 * and that is not something to hit by aiming at a row.
 *
 * With someone connected, a line under the entry says where it stands between the two of you, with what
 * you can do about it. A figure that doesn't count is struck out, and there is nothing to edit or reverse.
 */
@Composable
internal fun EntryRow(
    line: HistoryLine,
    person: PersonWithBalance,
    time: String,
    onEdit: () -> Unit,
    onEditField: (EntryField) -> Unit,
    onReverse: () -> Unit,
    onStep: (LineAction) -> Unit,
    isMove: Boolean,
    reverseLabel: String
) {
    val theme = LocalAppTheme.current
    val entry = line.entry
    var menuOpen by remember { mutableStateOf(false) }
    val title = entryTitle(entry)
    val detail = entryDetail(entry, time) + if (line.byThem) ", recorded by ${person.name}" else ""

    Column {

    Row(
        modifier = Modifier.fillMaxWidth().padding(end = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                // A tap opens the whole entry, as it always has. Nobody found that, because a
                // long-press did nothing, so a long-press now offers the two things people reach
                // for: the note and the amount.
                .then(
                    if (!line.counts) Modifier else Modifier.combinedClickable(
                        onClickLabel = "Edit this entry",
                        onClick = onEdit,
                        onLongClickLabel = when {
                            line.disputes.isNotEmpty() -> "Edit or dispute this entry"
                            isMove -> "Edit the note"
                            else -> "Edit the note or the amount"
                        },
                        onLongClick = { menuOpen = true }
                    )
                )
                .padding(start = Spacing.lg, end = Spacing.sm, top = Spacing.md, bottom = if (line.status == null) Spacing.md else 0.dp)
                // Merged rather than cleared, so the line is one stop for TalkBack while the
                // button beside it stays a stop of its own.
                .semantics(mergeDescendants = true) {
                    contentDescription = "$title, $detail, ${entrySpoken(entry.amountMinor, person.currency)}" +
                        if (line.counts) "" else ", doesn't count"
                }
        ) {
            // At large type the figure goes under the words rather than squeezing the note to a
            // letter or two, the same in every row so the amounts stay one column.
            LabelAndAmount(
                stackFromFontScale = LIST_STACK_FONT_SCALE,
                label = {
                    // The menu anchors to the words it is about.
                    Box {
                        Column(if (line.byThem) Modifier.tourTarget(TourId.RecordedBy) else Modifier) {
                            Text(
                                title,
                                style = MeraPaisaType.bodyStrong,
                                color = theme.textPrimary,
                                maxLines = listTitleMaxLines(),
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(detail, style = MeraPaisaType.label, color = theme.textSecondary)
                        }
                        DropdownMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false },
                            shape = Shapes.medium
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (entry.note.isBlank()) "Add a note" else "Edit note",
                                        style = MeraPaisaType.body,
                                        color = theme.textPrimary
                                    )
                                },
                                onClick = { menuOpen = false; onEditField(EntryField.Note) }
                            )
                            // Half of a move keeps the amount its other half has.
                            if (!isMove) DropdownMenuItem(
                                text = {
                                    Text(
                                        "Edit amount",
                                        style = MeraPaisaType.body,
                                        color = theme.textPrimary
                                    )
                                },
                                onClick = { menuOpen = false; onEditField(EntryField.Amount) }
                            )
                            line.disputes.forEach { dispute ->
                                DropdownMenuItem(
                                    text = { Text(dispute.label, style = MeraPaisaType.body, color = theme.textPrimary) },
                                    onClick = { menuOpen = false; onStep(dispute) }
                                )
                            }
                        }
                    }
                },
                amount = {
                    Box(Modifier.clearAndSetSemantics { }.then(if (line.disputed) Modifier.tourTarget(TourId.DisputedFigure) else Modifier)) {
                        AmountText(
                            amountMinor = entry.amountMinor,
                            currencyCode = person.currency,
                            style = MeraPaisaType.amount,
                            counts = line.counts
                        )
                    }
                }
            )
        }

        // The figure keeps its place in the column without the arrow.
        if (!line.counts) Spacer(Modifier.width(48.dp)) else IconButton(
            onClick = onReverse,
            // Beside the figure still, where the line below has taken the space under it.
            modifier = Modifier.offset(y = if (line.status == null) 0.dp else Spacing.md / 2).widthIn(min = 48.dp).heightIn(min = 48.dp)
        ) {
            Icon(
                Icons.AutoMirrored.Filled.Undo,
                contentDescription = reverseLabel,
                tint = theme.textSecondary
            )
        }
    }
    if (line.status != null) Text(
        line.status,
        style = MeraPaisaType.label,
        color = if (line.disputed) theme.textPrimary else theme.textSecondary,
        modifier = Modifier.fillMaxWidth().padding(
            start = Spacing.lg, end = Spacing.lg, top = Spacing.xs, bottom = if (line.actions.isEmpty()) Spacing.md else 0.dp
        )
    )
    if (line.actions.isNotEmpty()) FlowRow(Modifier.padding(horizontal = Spacing.xs)) {
        line.actions.forEach { action ->
            TextButton(
                onClick = { onStep(action) },
                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "${action.label}, $title" }
            ) { ButtonLabel(action.label, color = theme.primary) }
        }
    }
    }
}
