package com.kg.merapaisa.ui.groups

import androidx.compose.ui.semantics.Role
import com.kg.merapaisa.ui.ButtonLabel
import com.kg.merapaisa.ui.SecondaryAction
import com.kg.merapaisa.ui.PrimaryAction
import com.kg.merapaisa.ui.FootActions
import com.kg.merapaisa.ui.FootEdge
import com.kg.merapaisa.ui.TopEdge
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import com.kg.merapaisa.data.isMovedToLedger
import com.kg.merapaisa.data.ExpenseShare
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.Snackbar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kg.merapaisa.LocalAppTheme
import com.kg.merapaisa.data.Expense
import com.kg.merapaisa.data.Group
import com.kg.merapaisa.data.MemberBalance
import com.kg.merapaisa.data.Person
import com.kg.merapaisa.data.Transfer
import com.kg.merapaisa.ui.RowDivider
import com.kg.merapaisa.ui.TextRowInset
import com.kg.merapaisa.ui.format.AmountText
import com.kg.merapaisa.ui.format.SignStyle
import com.kg.merapaisa.ui.theme.MeraPaisaType
import com.kg.merapaisa.ui.theme.Shapes
import com.kg.merapaisa.ui.theme.Spacing
import com.kg.merapaisa.ui.coversLedger
import com.kg.merapaisa.ui.DecisionDialog
import com.kg.merapaisa.ui.format.amountString
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.TextButton
import com.kg.merapaisa.ui.LIST_STACK_FONT_SCALE
import com.kg.merapaisa.ui.LabelAndAmount
import com.kg.merapaisa.ui.listTitleMaxLines

/**
 * One group: where everybody stands, what has been spent, and a way to square it up.
 * Balances are derived from the expenses below them, so the two can never disagree.
 *
 * Everything in the list is a row on the background now, divided by hairlines, where it used to be
 * a stack of identical filled tiles with a gap between each one. The two actions are named and sit
 * together at the foot of the screen: adding an expense was a 65dp tile with a plus in it,
 * floating over the list, and the list carried 100dp of invisible padding to keep its last row out
 * from under it.
 */
@Composable
fun GroupDetailScreen(
    group: Group,
    members: List<Person>,
    expenses: List<Expense>,
    balances: List<MemberBalance>,
    transfers: List<Transfer>,
    simplifyDebts: Boolean,
    onBack: () -> Unit,
    onAddExpense: () -> Unit,
    onSettleUp: () -> Unit,
    onDeleteExpense: (Long) -> Unit,
    onSimplifyChange: (Boolean) -> Unit,
    /** Rename the group or add people to it. Null hides the button. */
    onEdit: (() -> Unit)? = null,
    /** Open an expense (not a payment) in the expense sheet to change it. */
    onEditExpense: (Expense) -> Unit = {},
    /** Every share in the group, to name who a payment went to. */
    shares: List<ExpenseShare> = emptyList(),
    /** Move your part of the group to your ledger (v3.7.0). Null hides the button. */
    onMoveToLedger: (() -> Unit)? = null,
    /** The move just made, while its Undo is offered; null when there is none. */
    lastMove: com.kg.merapaisa.data.MoveReceipt? = null,
    onUndoMove: () -> Unit = {},
    onMoveNoticeGone: () -> Unit = {}
) {
    val theme = LocalAppTheme.current
    val list = rememberLazyListState()
    val names = remember(members) { MemberNames(members) }
    val everyoneEven = balances.all { it.amountMinor == 0L }
    // Repayments are expenses in the arithmetic but not spending, and showing them in one list
    // made a 500 dinner and a 500 repayment look identical.
    val purchases = expenses.filterNot { it.isSettlement }
    val settlements = expenses.filter { it.isSettlement }
    // Some of this group already went to your ledger, so a position you hold now is only what
    // changed since: a new expense, or one edited or deleted after it was moved.
    val movedBefore = settlements.any { it.isMovedToLedger }
    // The move takes what Settle up shows for you (v3.7.1), so it is offered whenever that lists a
    // payment of yours, even when you are even overall (owed by one member, owing another).
    val yourPartToMove = transfers.any { names.isYou(it.fromPersonId) || names.isYou(it.toPersonId) }
    val snackbar = remember { SnackbarHostState() }
    if (lastMove != null) {
        LaunchedEffect(lastMove) {
            val result = snackbar.showSnackbar(
                message = if (lastMove.people == 1) "1 entry added to your ledger." else "${lastMove.people} entries added to your ledger.",
                actionLabel = "Undo",
                duration = SnackbarDuration.Long
            )
            if (result == SnackbarResult.ActionPerformed) onUndoMove() else onMoveNoticeGone()
        }
    }
    // Each list is its own column, so each decides for itself whether whole amounts keep a slot.

    val memberCount = if (members.size == 1) "1 member" else "${members.size} members"
    val expenseCount = if (purchases.size == 1) "1 expense" else "${purchases.size} expenses"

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
            if (onEdit != null) {
                Spacer(Modifier.weight(1f))
                // Top right, as Clear history is on a person's history: a thing you do to the
                // group itself, rare enough not to take the foot of the screen.
                TextButton(onClick = onEdit, modifier = Modifier.heightIn(min = 48.dp)) {
                    ButtonLabel("Edit group", color = theme.textPrimary)
                }
            }
        }

        // The name gets the full width under the back button rather than a slot between two
        // controls, so a group called "Manali, October" is read rather than ellipsised. The count
        // line was "6 members • 5 expenses": a middle dot is the one piece of punctuation nobody
        // says out loud, and a comma does the same work.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(horizontal = Spacing.lg)
        ) {
            Text(
                group.name,
                style = MeraPaisaType.screenTitle,
                color = theme.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text("$memberCount, $expenseCount", style = MeraPaisaType.label, color = theme.textSecondary)
        }
        // Air under the count line, and a line once the list has scrolled under it (v3.7.1): the
        // rows ran right up against "6 members, 5 expenses" with nothing between.
        Spacer(Modifier.height(Spacing.sm))
        TopEdge(visible = list.canScrollBackward)

        LazyColumn(
            state = list,
            modifier = Modifier
                .weight(1f)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            contentPadding = PaddingValues(bottom = Spacing.lg)
        ) {
            // The plan comes first. "Where everyone stands" tells you the state; this tells
            // you what to actually do about it, which is what anybody opens a group for.
            item {
                SectionHeading(if (everyoneEven) "Everyone is even" else "Who pays whom")
            }

            if (!everyoneEven) {
                itemsIndexed(
                    transfers,
                    key = { _, t -> "transfer-${t.fromPersonId}-${t.toPersonId}" }
                ) { index, t ->
                    if (index > 0) RowDivider(TextRowInset)
                    TransferRow(
                        line = names.pays(t.fromPersonId, t.toPersonId),
                        amountMinor = t.amountMinor,
                        currency = group.currency
                    )
                }

                item {
                    // The whole row toggles, as the same setting does on the New group sheet. Only
                    // the switch at the end used to respond here.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(value = simplifyDebts, onValueChange = onSimplifyChange, role = Role.Switch)
                            .padding(horizontal = Spacing.lg, vertical = Spacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.md)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Fewest payments", style = MeraPaisaType.bodyStrong, color = theme.textPrimary)
                            Text(
                                if (simplifyDebts)
                                    "No one gets money just to pass it on, so there are as few payments as possible."
                                else
                                    "Each debt stays with the expense that created it: more payments, but every one traces back to something that happened.",
                                style = MeraPaisaType.label,
                                color = theme.textSecondary
                            )
                        }
                        Switch(checked = simplifyDebts, onCheckedChange = null)
                    }
                }
            }

            item { SectionHeading("Where everyone stands") }
            // Balances and expenses share this LazyColumn, so they share one key space.
            // Person ids and expense ids both start at 1, so a bare id collides and Compose
            // throws. The prefix keeps the two ranges apart.
            itemsIndexed(balances, key = { _, b -> "balance-${b.personId}" }) { index, b ->
                if (index > 0) RowDivider(TextRowInset)
                val isYou = names.isYou(b.personId)
                MemberBalanceRow(
                    name = names.subject(b.personId),
                    isYou = isYou,
                    amountMinor = b.amountMinor,
                    currency = group.currency
                )
                if (isYou && yourPartToMove) {
                    if (movedBefore) {
                        Text(
                            "Part of this group is already in your ledger. This is what's changed since.",
                            style = MeraPaisaType.label,
                            color = theme.textSecondary,
                            modifier = Modifier.padding(horizontal = Spacing.lg)
                        )
                    }
                    if (onMoveToLedger != null) MoveToLedgerButton(onClick = onMoveToLedger)
                }
            }

            item { SectionHeading("Expenses") }
            if (purchases.isEmpty()) {
                item {
                    Text(
                        "Nothing spent yet.",
                        style = MeraPaisaType.body,
                        color = theme.textSecondary,
                        modifier = Modifier.padding(horizontal = Spacing.lg)
                    )
                }
            }
            itemsIndexed(purchases, key = { _, e -> "expense-${e.id}" }) { index, e ->
                if (index > 0) RowDivider(TextRowInset)
                EntryRow(
                    title = e.description,
                    subtitle = "paid by ${names.objectOf(e.paidByPersonId)}",
                    amountMinor = e.amountMinor,
                    currency = group.currency,
                    deleteLabel = "Delete expense",
                    onDelete = { onDeleteExpense(e.id) },
                    onEdit = { onEditExpense(e) }
                )
            }

            // Repayments, kept apart from spending. They square positions rather than adding
            // to what the group spent, and reading them in one list with real expenses made a
            // 500 dinner and a 500 repayment indistinguishable.
            if (settlements.isNotEmpty()) {
                item { SectionHeading("Payments between members") }
                itemsIndexed(settlements, key = { _, e -> "settlement-${e.id}" }) { index, e ->
                    if (index > 0) RowDivider(TextRowInset)
                    if (e.isMovedToLedger) {
                        // Who the pair was with: the payer if they owed you, else whoever the
                        // payment was shared with.
                        val payerIsYou = names.isYou(e.paidByPersonId)
                        val other = if (payerIsYou) shares.firstOrNull { it.expenseId == e.id }?.personId else e.paidByPersonId
                        val otherName = other?.let { names.subject(it) } ?: "Someone"
                        EntryRow(
                            title = "Moved to your ledger",
                            subtitle = if (payerIsYou) "you owed ${other?.let { names.objectOf(it) } ?: "someone"}" else "$otherName owed you",
                            amountMinor = e.amountMinor,
                            currency = group.currency,
                            deleteLabel = "Delete payment",
                            onDelete = { onDeleteExpense(e.id) },
                            quiet = true,
                            deleteNote = "$otherName's entry in your ledger stays. Delete it there too if this move was a mistake."
                        )
                    } else {
                        EntryRow(
                            // Who got it is the payment's one share. It used to say "Bilal paid
                            // back", naming nobody, and not every payment pays something back.
                            title = names.paid(e.paidByPersonId, shares.firstOrNull { it.expenseId == e.id }?.personId),
                            subtitle = null,
                            amountMinor = e.amountMinor,
                            currency = group.currency,
                            deleteLabel = "Delete payment",
                            onDelete = { onDeleteExpense(e.id) },
                            quiet = true
                        )
                    }
                }
            }
        }
        FootEdge(visible = list.canScrollForward)
        SnackbarHost(snackbar) { data ->
            Snackbar(
                snackbarData = data,
                containerColor = theme.textPrimary,
                contentColor = theme.background,
                actionColor = theme.background,
                shape = Shapes.medium,
                modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm)
            )
        }

        // Both actions named, side by side, the way the people list carries its own two. Settling
        // up is the second one because it is what you reach for once, at the end of a trip.
        FootActions {
            PrimaryAction("Add an expense", enabled = true, onClick = onAddExpense)
            // In an even group too: cash handed over for anything else is recorded from there.
            SecondaryAction("Settle up", enabled = members.size > 1, onClick = onSettleUp)
        }
    }
}

/** Under your row in "Where everyone stands": takes what Settle up lists for you to Balances. */
@Composable
internal fun MoveToLedgerButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val theme = LocalAppTheme.current
    // 4dp outside plus the button's own 12dp inside puts its words on the gutter.
    TextButton(
        onClick = onClick,
        modifier = modifier.padding(horizontal = Spacing.xs).heightIn(min = 48.dp)
    ) {
        Text("Move to your ledger", style = MeraPaisaType.bodyStrong, color = theme.primary)
    }
}

/** A heading inside the list. Sentence case, quiet, with air above it and none below. */
@Composable
private fun SectionHeading(text: String) {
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
 * One member's position in the group.
 *
 * Zero used to read "square", which is a word this app does not use and is not a figure either.
 * It is an amount at zero now, with "even" written beside it, so the row has the same shape
 * whatever the number says.
 */
@Composable
internal fun MemberBalanceRow(
    name: String,
    isYou: Boolean,
    amountMinor: Long,
    currency: String
) {
    val theme = LocalAppTheme.current
    // Your own row is "You", so it takes "are owed" and "owe" rather than "is owed" and "owes".
    val standing = when {
        amountMinor > 0 -> if (isYou) "are owed" else "is owed"
        amountMinor < 0 -> if (isYou) "owe" else "owes"
        else -> "even"
    }

    // At large type the figure goes under the name, in every row alike, as on Balances.
    LabelAndAmount(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.lg, vertical = Spacing.md)
            // Merged into one stop for TalkBack, with the words written here rather than taken
            // from the figure: `amountSpoken` can only say owed to you or owed by you, and a
            // member's position in a group is owed to the member.
            .semantics(mergeDescendants = true) {
                contentDescription = if (amountMinor == 0L) "$name, even"
                else "$name $standing ${spokenFigure(amountMinor, currency)}"
            },
        stackFromFontScale = LIST_STACK_FONT_SCALE,
        label = {
            Column {
                Text(
                    name,
                    style = MeraPaisaType.bodyStrong,
                    color = theme.textPrimary,
                    maxLines = listTitleMaxLines(),
                    overflow = TextOverflow.Ellipsis
                )
                Text(standing, style = MeraPaisaType.label, color = theme.textSecondary)
            }
        },
        amount = {
            Box(Modifier.clearAndSetSemantics { }) {
                AmountText(
                    amountMinor = amountMinor,
                    currencyCode = currency,
                    style = MeraPaisaType.amount
                )
            }
        }
    )
}

/**
 * One line of the group's history: something bought, or somebody paying somebody back.
 *
 * An expense has no direction, so the figure carries no sign and no ink. A repayment is set in the
 * quiet colour instead of being boxed in an outline, because what separates it from spending is
 * that it is not news.
 */
@Composable
private fun EntryRow(
    title: String,
    subtitle: String?,
    amountMinor: Long,
    currency: String,
    deleteLabel: String,
    onDelete: () -> Unit,
    quiet: Boolean = false,
    /** "Edit expense" above Delete. Null for a payment, which is deleted and recorded again. */
    onEdit: (() -> Unit)? = null,
    /** A sentence added to the delete question, for a payment that has a twin in your ledger. */
    deleteNote: String? = null
) {
    val theme = LocalAppTheme.current
    var showMenu by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    val ink = if (quiet) theme.textSecondary else theme.textPrimary

    Box {
        // At large type the figure goes under the words, in every row alike, as on Balances.
        LabelAndAmount(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (showMenu) theme.highlight else Color.Transparent)
                // A tap opens the menu too. It did nothing, so TalkBack offered a tap that went
                // nowhere, and deleting an expense could only be reached by a long press.
                .combinedClickable(
                    onClickLabel = "Options",
                    onClick = { showMenu = true },
                    onLongClickLabel = "Options",
                    onLongClick = { showMenu = true }
                )
                .padding(horizontal = Spacing.lg, vertical = Spacing.md)
                .semantics(mergeDescendants = true) {
                    contentDescription = listOfNotNull(title, subtitle)
                        .joinToString(", ") + ", " + spokenFigure(amountMinor, currency)
                },
            stackFromFontScale = LIST_STACK_FONT_SCALE,
            label = {
                Column {
                    Text(
                        title,
                        style = MeraPaisaType.bodyStrong,
                        color = ink,
                        // A payment names two people and wraps however long they are: cut to one
                        // line, "Chaitanya Venkataraman paid A…" lost who got the money.
                        maxLines = if (quiet) Int.MAX_VALUE else listTitleMaxLines(),
                        overflow = TextOverflow.Ellipsis
                    )
                    if (subtitle != null) {
                        Text(subtitle, style = MeraPaisaType.label, color = theme.textSecondary)
                    }
                }
            },
            amount = {
                Box(Modifier.clearAndSetSemantics { }) {
                    AmountText(
                        amountMinor = amountMinor,
                        currencyCode = currency,
                        style = MeraPaisaType.amount,
                        signStyle = SignStyle.None,
                        colourByDirection = false
                    )
                }
            }
        )
        DropdownMenu(
            expanded = showMenu,
            onDismissRequest = { showMenu = false },
            shape = Shapes.medium
        ) {
            if (onEdit != null) {
                DropdownMenuItem(
                    text = { Text("Edit expense", style = MeraPaisaType.body, color = theme.textPrimary) },
                    onClick = { showMenu = false; onEdit() }
                )
            }
            DropdownMenuItem(
                text = { Text(deleteLabel, style = MeraPaisaType.body, color = theme.textPrimary) },
                onClick = { showMenu = false; confirming = true }
            )
        }
    }

    // Asked, like deleting a person or a group. It went straight through from the menu, and an
    // expense or a payment is part of what every member owes: one mis-tap moved several balances
    // with no way back.
    if (confirming) {
        val figure = amountString(amountMinor, currency, SignStyle.None)
        DecisionDialog(
            title = if (quiet) "Delete this payment?" else "Delete $title?",
            body = (if (quiet) "Removes this $figure payment" else "Removes this $figure expense") +
                " from the group, and what its members owe each other changes to match. " +
                (deleteNote?.let { "$it " } ?: "") +
                "This can't be undone.",
            confirmLabel = "Delete",
            dismissLabel = "Keep it",
            destructive = true,
            onConfirm = { confirming = false; onDelete() },
            onDismiss = { confirming = false }
        )
    }
}
