package com.kg.merapaisa.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kg.merapaisa.LocalAppTheme
import com.kg.merapaisa.data.PersonWithBalance
import com.kg.merapaisa.ui.format.AmountText
import com.kg.merapaisa.ui.format.amountSpoken
import com.kg.merapaisa.ui.theme.MeraPaisaType
import com.kg.merapaisa.ui.theme.Shapes
import com.kg.merapaisa.ui.theme.Spacing
import com.kg.merapaisa.ui.walkthrough.TourId
import com.kg.merapaisa.ui.walkthrough.tourTarget

/**
 * One person in the list: a row on the background, not a tile.
 *
 * It used to be a filled, bordered, 16dp-rounded card, stacked with gaps, which is the card-kit
 * look: every item the same shape, so nothing reads as more or less important than anything else.
 * A ledger is a list of lines, and lines are what this is now. Selection is a wash of fill rather
 * than a change of shape, so the row does not jump when you tap it.
 *
 * The amount is given a floor and the name a ceiling, because neither can be allowed to push the
 * other off the row. With the real fixtures, "Chaitanya Venkataraman" and ₹12,34,567.50 collided
 * and shoved the history button off the screen entirely.
 */
@Composable
fun PersonRow(
    person: PersonWithBalance,
    isSelected: Boolean,
    onHistoryClick: () -> Unit,
    onClick: () -> Unit,
    onSendReminder: () -> Unit,
    onDelete: () -> Unit,
    onEditClick: () -> Unit,
    onSettleUp: () -> Unit,
    onShareSummary: () -> Unit,
    onShareLedger: () -> Unit,
    onMoveDebt: () -> Unit,
    /** Show a QR they can scan to pay you. Null hides it (see `canShowPayQr`). */
    onShowQr: (() -> Unit)? = null,
    /** True for someone who owes you outside rupees, once your UPI ID is set: say why there's no QR. */
    qrOnlyInRupees: Boolean = false,
    /** Connect with them, or see the connection there is. */
    onConnect: () -> Unit = {},
    isConnected: Boolean = false,
    /** What there is to settle with them, such as "1 disputed". */
    attention: String? = null
) {
    val theme = LocalAppTheme.current
    var showMenu by remember { mutableStateOf(false) }

    val direction = when {
        person.balanceMinor > 0 -> "owes you"
        person.balanceMinor < 0 -> "you owe"
        else -> "even"
    }.let { if (attention == null) it else "$it, $attention" }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (isSelected) theme.highlight else Color.Transparent)
            // Named, so TalkBack says what a long press does.
            .combinedClickable(onClick = onClick, onLongClickLabel = "More options", onLongClick = { showMenu = true })
            .padding(horizontal = Spacing.lg, vertical = Spacing.md)
            // One description for the row, so TalkBack reads "Asha owes you 1,200 rupees" rather
            // than spelling out a name, a label and a figure as three separate stops. Merged, not
            // cleared: clearing the row took the history button inside it along with the words,
            // and TalkBack could no longer reach a person's history at all.
            .semantics(mergeDescendants = true) {
                contentDescription = listOfNotNull(amountSpoken(person.balanceMinor, person.currency, person.name), attention).joinToString(", ")
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        // The initials, name and figure add nothing to the row's own sentence, so they are
        // silenced here rather than merged in and read twice.
        Box(Modifier.clearAndSetSemantics { }) { PfpView(person = person.person, size = 40) }

        // The amount never shrinks to make room for a long name: it is the thing being read. When
        // the two cannot share a line, at large type, the amount drops under the name.
        LabelAndAmount(
            modifier = Modifier.weight(1f).clearAndSetSemantics { },
            stackFromFontScale = LIST_STACK_FONT_SCALE,
            label = {
                Column {
                    Text(
                        person.name,
                        style = MeraPaisaType.bodyStrong,
                        color = theme.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(direction, style = MeraPaisaType.label, color = theme.textSecondary)
                }
            },
            amount = {
                AmountText(
                    amountMinor = person.balanceMinor,
                    currencyCode = person.currency,
                    style = MeraPaisaType.amount,
                    spokenOwner = person.name,
                    modifier = Modifier.tourTarget(TourId.PersonFigure)
                )
            }
        )

        // The menu anchors to the history button rather than to an empty, zero-size Box.
        Box {
            IconButton(
                onClick = onHistoryClick,
                modifier = Modifier.widthIn(min = 48.dp).heightIn(min = 48.dp).tourTarget(TourId.PersonHistory)
            ) {
                Icon(
                    Icons.Outlined.Schedule,
                    contentDescription = "History for ${person.name}",
                    tint = theme.textSecondary
                )
            }
            PersonMenu(
                person = person,
                expanded = showMenu,
                onDismiss = { showMenu = false },
                onSettleUp = onSettleUp,
                onSendReminder = onSendReminder,
                onShareSummary = onShareSummary,
                onShareLedger = onShareLedger,
                onMoveDebt = onMoveDebt,
                onEditClick = onEditClick,
                onDelete = onDelete,
                onShowQr = onShowQr,
                qrOnlyInRupees = qrOnlyInRupees,
                onConnect = onConnect,
                isConnected = isConnected
            )
        }
    }
}

/** Everything you can do to one person. Pulled out so the row itself stays readable. */
@Composable
private fun PersonMenu(
    person: PersonWithBalance,
    expanded: Boolean,
    onDismiss: () -> Unit,
    onSettleUp: () -> Unit,
    onSendReminder: () -> Unit,
    onShareSummary: () -> Unit,
    onShareLedger: () -> Unit,
    onMoveDebt: () -> Unit,
    onEditClick: () -> Unit,
    onDelete: () -> Unit,
    onShowQr: (() -> Unit)?,
    qrOnlyInRupees: Boolean,
    onConnect: () -> Unit,
    isConnected: Boolean
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, shape = Shapes.medium) {
        PersonMenuItems(
            person = person,
            onDismiss = onDismiss,
            onSettleUp = onSettleUp,
            onSendReminder = onSendReminder,
            onShareSummary = onShareSummary,
            onShareLedger = onShareLedger,
            onMoveDebt = onMoveDebt,
            onEditClick = onEditClick,
            onDelete = onDelete,
            onShowQr = onShowQr,
            qrOnlyInRupees = qrOnlyInRupees,
            onConnect = onConnect,
            isConnected = isConnected
        )
    }
}

/**
 * The rows of a person's menu, in order. Apart from the popup so the walkthrough can draw the menu
 * open without a window of its own.
 */
@Composable
internal fun PersonMenuItems(
    person: PersonWithBalance,
    onDismiss: () -> Unit,
    onSettleUp: () -> Unit,
    onSendReminder: () -> Unit,
    onShareSummary: () -> Unit,
    onShareLedger: () -> Unit,
    onMoveDebt: () -> Unit,
    onEditClick: () -> Unit,
    onDelete: () -> Unit,
    onShowQr: (() -> Unit)?,
    qrOnlyInRupees: Boolean,
    onConnect: () -> Unit,
    isConnected: Boolean
) {
    val theme = LocalAppTheme.current
    // Only with a balance to square. At zero the person is already on Even.
    if (!person.isEven) {
        MenuRow("Settle up", theme.textPrimary) { onDismiss(); onSettleUp() }
    }
    MenuRow("Send a reminder", theme.textPrimary) { onDismiss(); onSendReminder() }
    // For paying you face to face: their UPI app scans it with the amount filled in.
    if (onShowQr != null) {
        MenuRow("Show QR to pay you", theme.textPrimary) { onDismiss(); onShowQr() }
    } else if (qrOnlyInRupees) {
        DropdownMenuItem(
            text = { Text("Show QR (UPI is rupees only)", style = MeraPaisaType.body, color = theme.textSecondary) },
            enabled = false,
            onClick = {}
        )
    }
    MenuRow(if (isConnected) "Your connection with ${person.name}" else "Connect with ${person.name}", theme.textPrimary) { onDismiss(); onConnect() }
    MenuRow("Share a summary", theme.textPrimary) { onDismiss(); onShareSummary() }
    // Distinct from a summary: that sends text a human reads, this sends a link their app
    // records, so both ledgers end up agreeing. Marked (beta) wherever it is named: a long
    // history makes a link that chat apps cut or the other phone refuses, and a debt both
    // people record themselves counts twice. Both are still to be solved.
    // Not to someone connected, whose phone has every entry already.
    if (!isConnected) MenuRow(betaLabel("Send an update link"), theme.textPrimary) { onDismiss(); onShareLedger() }
    // Only when something is owed, named for which way it runs. At zero there is nothing to
    // hand on, and an always-visible item that always refuses is worse than no item.
    if (person.balanceMinor > 0) {
        MenuRow("Move this debt", theme.textPrimary) { onDismiss(); onMoveDebt() }
    } else if (person.balanceMinor < 0) {
        MenuRow("Move what you owe", theme.textPrimary) { onDismiss(); onMoveDebt() }
    }
    MenuRow("Edit", theme.textPrimary) { onDismiss(); onEditClick() }
    MenuRow("Delete", theme.textPrimary) { onDismiss(); onDelete() }
}

@Composable
private fun MenuRow(label: String, colour: Color, onClick: () -> Unit) =
    MenuRow(AnnotatedString(label), colour, onClick)

@Composable
private fun MenuRow(label: AnnotatedString, colour: Color, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label, style = MeraPaisaType.body, color = colour) },
        onClick = onClick
    )
}
