package com.kg.merapaisa.ui.dialogs

import com.kg.merapaisa.data.isTypableAmount
import com.kg.merapaisa.ui.ButtonLabel
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.kg.merapaisa.LocalAppTheme
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.data.currencySymbol
import com.kg.merapaisa.data.formatMinorPlain
import com.kg.merapaisa.data.parseAmountToMinor
import com.kg.merapaisa.ui.theme.MeraPaisaType
import com.kg.merapaisa.ui.theme.Shapes
import com.kg.merapaisa.ui.theme.Spacing
import kotlinx.coroutines.launch
import com.kg.merapaisa.ui.DecisionDialog
import com.kg.merapaisa.ui.format.amountString
import com.kg.merapaisa.ui.format.SignStyle
import com.kg.merapaisa.ui.SheetFrame
import com.kg.merapaisa.ui.SheetFoot
import com.kg.merapaisa.ui.FootLine
import com.kg.merapaisa.ui.connect.LineAction
import com.kg.merapaisa.ui.PrimaryAction
import com.kg.merapaisa.ui.SecondaryAction

/** A field of [EditEntrySheet], for opening it with that field ready to type in. */
enum class EntryField { Amount, Note }

/**
 * Corrects or removes a single entry. Before this, a mistyped amount could only be papered over
 * with a compensating entry, leaving the mistake in the history for good.
 *
 * Two fields and a way out is a form, not a decision, so it arrives on a sheet rather than in a
 * dialog. It used to be an AlertDialog opened on top of another AlertDialog, which stacked two
 * scrims over the history and left the entry being corrected hidden behind both.
 *
 * [isMove] is half of a move whose other half is here too (v3.9.1). Its amount is shown and not
 * offered, since the other half would no longer match it; only the note changes. [deleting] is what
 * removing the entry asks, which for a move names the other person it goes from.
 *
 * For someone connected (v4.0.0): [fixing] puts right an entry of yours that [name] disputes, so there is
 * nothing to delete here, and it says when it counts again. [theirMove] is half of a move they made, where
 * only your own note can change. With [noteStays] they read other words for the move. [disputes] is what can be disputed about the entry.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditEntrySheet(
    entry: Transaction,
    currency: String,
    onSave: (Transaction) -> Unit,
    onDelete: (Transaction) -> Unit,
    onDismiss: () -> Unit,
    focus: EntryField? = null,
    isMove: Boolean = false,
    deleting: Question? = null,
    name: String = "",
    fixing: Boolean = false,
    theirMove: Boolean = false,
    noteStays: Boolean = false,
    disputes: List<LineAction> = emptyList(),
    onDispute: (LineAction) -> Unit = {}
) {
    val theme = LocalAppTheme.current
    // The digits only, no symbol and no grouping, because this is a field the user types back
    // into and a comma would stop it parsing. A leading minus is how you flip which way it runs.
    // Paise keep both digits, as every other amount does: trimming zeros turned 1200.50 into
    // "1200.5". Only a whole ".00" is dropped.
    val initialAmount = remember(entry.id) {
        // The app's own minus, as the history beside it shows. The parser reads either.
        formatMinorPlain(entry.amountMinor, currency).removeSuffix(".00").replaceFirst("-", "\u2212")
    }
    // The cursor starts after what is there, so a long-press that asked for a field lands ready to
    // add to it.
    var amount by remember(entry.id) {
        mutableStateOf(TextFieldValue(initialAmount, TextRange(initialAmount.length)))
    }
    // The note is one line that scrolls, so its cursor decides which end shows. At the end, a long
    // note opened showing only its last words, as if the start had been lost. It starts at the
    // beginning unless the sheet was opened to edit the note.
    var note by remember(entry.id) {
        val cursor = if (focus == EntryField.Note) entry.note.length else 0
        mutableStateOf(TextFieldValue(entry.note, TextRange(cursor)))
    }
    val amountFocus = remember { FocusRequester() }
    val noteFocus = remember { FocusRequester() }

    // An untouched field keeps the stored figure. Yen is kept in hundredths and a split can leave
    // ¥33.34 in one entry, which the field shows as 33; saving a new note used to write back 33
    // and lose the rest.
    val amountMinor = if (amount.text == initialAmount) entry.amountMinor else parseAmountToMinor(amount.text)
    val isValid = amountMinor != null && amountMinor != 0L
    var confirmingDelete by remember(entry.id) { mutableStateOf(false) }
    val figure = amountString(entry.amountMinor, currency, SignStyle.None)
    val question = deleting ?: Question(
        title = "Delete this entry?",
        body = "The $figure goes from the history, and the balance moves back by that much. " +
            "This can't be undone."
    )

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    val scroll = rememberScrollState()

    SheetFrame(onDismissRequest = onDismiss, sheetState = sheetState) {
        // Asked from inside the sheet, which has its own window: from outside, the request ran
        // before that window had laid out the fields and found nothing to focus.
        if (focus != null) {
            LaunchedEffect(entry.id, focus) {
                val target = if (focus == EntryField.Amount) amountFocus else noteFocus
                repeat(30) {
                    withFrameNanos { }
                    if (target.requestFocus()) return@LaunchedEffect
                }
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(scroll)
        ) {
            Text(
                if (fixing) "Fix this entry" else "Edit entry",
                style = MeraPaisaType.screenTitle,
                color = theme.textPrimary,
                modifier = Modifier.padding(horizontal = Spacing.lg)
            )
            Spacer(Modifier.height(Spacing.lg))

            if (isMove || theirMove) {
                Column(Modifier.padding(horizontal = Spacing.lg)) {
                    Text(
                        "$figure in ${if (entry.amountMinor > 0L) "your" else "their"} favour",
                        style = MeraPaisaType.bodyStrong,
                        color = theme.textPrimary
                    )
                    Text(
                        when {
                            theirMove -> "This is half of $name's move, so only $name can change or delete it. The note is yours to change, on this phone only."
                            fixing -> "A move's amount can't be changed. Withdraw the move and make it again."
                            else -> "A move's amount can't be changed. Delete the move and make it again." +
                                if (noteStays) " $name reads other words about it, so a new note is for you alone." else ""
                        },
                        style = MeraPaisaType.label,
                        color = theme.textSecondary
                    )
                }
            } else OutlinedTextField(
                value = amount,
                onValueChange = { if (isTypableAmount(it.text, currency, allowNegative = true)) amount = it },
                label = { Text("Amount in ${currencySymbol(currency)}") },
                supportingText = {
                    // Says which way the entry runs while it is valid, and what to type when it
                    // is not. Worded as a change, not a debt: "You owe them this" was wrong for
                    // the entry that settled someone up, which is a payment to you. The minus is the plain keyboard one, because that is the key the
                    // field can actually read.
                    Text(
                        when {
                            amountMinor != null && amountMinor > 0L -> "In your favour: they owe you this much more"
                            amountMinor != null && amountMinor < 0L -> "In their favour: they owe you this much less"
                            amountMinor == 0L ->
                                "An entry of zero moves nothing. Type another amount, or delete " +
                                    "this entry."
                            amount.text.isBlank() ->
                                "Type the amount. A minus in front flips which way this entry runs."
                            else ->
                                "That is not an amount this app can read. Digits and one decimal " +
                                    "point, with a minus in front to flip which way it runs."
                        },
                        style = MeraPaisaType.label,
                        color = if (isValid) theme.textSecondary else theme.negative
                    )
                },
                isError = !isValid,
                singleLine = true,
                // Text rather than Decimal: the decimal keypad on most phones has no minus, and
                // the minus is the only way to turn an entry around.
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                shape = Shapes.medium,
                modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.lg).focusRequester(amountFocus)
            )
            Spacer(Modifier.height(Spacing.md))
            OutlinedTextField(
                value = note,
                onValueChange = {
                    val kept = com.kg.merapaisa.data.typedUpTo(it.text, com.kg.merapaisa.data.MAX_NOTE_CHARS)
                    note = if (kept == it.text) it else it.copy(text = kept, selection = androidx.compose.ui.text.TextRange(kept.length))
                },
                label = { Text("Note") },
                placeholder = { Text("Dinner, cab fare") },
                singleLine = true,
                shape = Shapes.medium,
                modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.lg).focusRequester(noteFocus)
            )

            Spacer(Modifier.height(Spacing.md))
            // Removing the line outright, kept apart from the two buttons that close the form so
            // it cannot be hit while reaching for Save.
            if (!fixing && !theirMove) TextButton(
                // Asked first. It deleted on the tap, and an entry is part of the balance.
                onClick = { confirmingDelete = true },
                modifier = Modifier.heightIn(min = 48.dp).padding(horizontal = Spacing.sm)
            ) {
                ButtonLabel(question.title.removeSuffix("?"), color = theme.textPrimary)
            }
            // Nothing to ask first: it is undone by accepting the entry again.
            disputes.forEach { dispute ->
                TextButton(
                    onClick = { scope.launch { sheetState.hide() }.invokeOnCompletion { onDispute(dispute) } },
                    modifier = Modifier.heightIn(min = 48.dp).padding(horizontal = Spacing.sm)
                ) {
                    ButtonLabel(dispute.label, color = theme.textPrimary)
                }
            }
        }

        SheetFoot(above = scroll, lead = if (fixing) ({ FootLine("It counts once $name accepts it.") }) else null) {
            SecondaryAction("Keep it as it was", enabled = true) {
                scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
            }
            PrimaryAction(if (fixing) "Send the fix" else "Save entry", enabled = isValid) {
                val minor = amountMinor ?: return@PrimaryAction
                // The sheet plays its way out before the entry is written, so the list behind
                // it is not seen reordering under a sheet that is still on screen.
                scope.launch { sheetState.hide() }.invokeOnCompletion {
                    onSave(entry.copy(amountMinor = minor, note = note.text.trim()))
                }
            }
        }
    }

    if (confirmingDelete) {
        DecisionDialog(
            title = question.title,
            body = question.body,
            confirmLabel = question.confirm,
            dismissLabel = "Keep it",
            destructive = true,
            onConfirm = {
                confirmingDelete = false
                scope.launch { sheetState.hide() }.invokeOnCompletion { onDelete(entry) }
            },
            onDismiss = { confirmingDelete = false }
        )
    }
}
