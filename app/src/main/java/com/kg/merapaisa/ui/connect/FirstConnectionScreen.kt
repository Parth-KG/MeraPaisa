package com.kg.merapaisa.ui.connect

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kg.merapaisa.LocalAppTheme
import com.kg.merapaisa.sync.rules.Row
import com.kg.merapaisa.ui.ButtonLabel
import com.kg.merapaisa.ui.FootActions
import com.kg.merapaisa.ui.LIST_STACK_FONT_SCALE
import com.kg.merapaisa.ui.LabelAndAmount
import com.kg.merapaisa.ui.Paragraph
import com.kg.merapaisa.ui.PrimaryAction
import com.kg.merapaisa.ui.RowDivider
import com.kg.merapaisa.ui.ScreenFrame
import com.kg.merapaisa.ui.SecondaryAction
import com.kg.merapaisa.ui.SectionHeading
import com.kg.merapaisa.ui.TextRowInset
import com.kg.merapaisa.ui.format.AmountText
import com.kg.merapaisa.ui.format.entrySpoken
import com.kg.merapaisa.ui.listTitleMaxLines
import com.kg.merapaisa.ui.theme.MeraPaisaType
import com.kg.merapaisa.ui.theme.Spacing

/**
 * The two histories side by side, once, after connecting. What matches counts already. The rest of the other
 * person's waits here for a yes, because this is the one place where the same debt could be counted twice.
 */
@Composable
fun FirstConnectionScreen(
    state: FirstConnectionState,
    onApprove: (Set<String>) -> Unit,
    onDecline: (Set<String>) -> Unit,
    onClose: () -> Unit,
    /** Where closing goes, named: Settings when it was opened from there, the ledger otherwise. */
    backLabel: String = "Back to your ledger"
) {
    val theme = LocalAppTheme.current
    val now = System.currentTimeMillis()
    ScreenFrame(
        title = "You and ${state.name}, side by side",
        onBack = onClose,
        footer = {
            FootActions {
                if (state.theirs.isEmpty()) PrimaryAction(backLabel, enabled = true, onClick = onClose)
                else {
                    SecondaryAction("Decide later", enabled = true, onClick = onClose)
                    PrimaryAction(ReviewWords.approveAll(state.theirs.size), enabled = true) { onApprove(state.theirs.map { it.id }.toSet()) }
                }
            }
        }
    ) {
        item {
            Paragraph(
                listOfNotNull(ReviewWords.matched(state.matched), ReviewWords.balances(state)).joinToString(" "),
                colour = theme.textPrimary
            )
        }
        if (state.mayBeTheSame) item {
            Spacer(Modifier.height(Spacing.md))
            Paragraph(ReviewWords.mayBeTheSame(state), colour = theme.textPrimary)
        }

        if (state.theirs.isNotEmpty()) item { SectionHeading(ReviewWords.theyHave(state.name, state.theirs.size)) }
        itemsIndexed(state.theirs, key = { _, line -> line.id }) { index, line ->
            Column(Modifier.animateItem()) {
                if (index > 0) RowDivider(TextRowInset)
                Entry(line.row, state.currency, now, line.hereMinor?.let { ReviewWords.otherAmount(state.name, line, state.currency) }, answered = true)
                FlowRow(Modifier.padding(horizontal = Spacing.xs)) {
                    Answer("Approve", line.row) { onApprove(setOf(line.id)) }
                    Answer("Decline", line.row) { onDecline(setOf(line.id)) }
                }
            }
        }

        if (state.yours.isNotEmpty()) item {
            SectionHeading(ReviewWords.youHave(state.name, state.yours.size))
            Paragraph(ReviewWords.asked(state.name, state.yours.size))
            Spacer(Modifier.height(Spacing.sm))
        }
        itemsIndexed(state.yours, key = { _, row -> "yours-${row.uid}" }) { index, row ->
            Column(Modifier.animateItem()) {
                if (index > 0) RowDivider(TextRowInset)
                Entry(row, state.currency, now)
            }
        }
    }
}

@Composable
private fun Entry(row: Row, currency: String, now: Long, about: String? = null, answered: Boolean = false) {
    val theme = LocalAppTheme.current
    val title = ReviewWords.title(row)
    val time = ReviewWords.time(row.timestamp, now)
    Column(
        Modifier.fillMaxWidth()
            // The buttons under it bring their own space.
            .padding(start = Spacing.lg, end = Spacing.lg, top = Spacing.md, bottom = if (answered) 0.dp else Spacing.md)
            .semantics(mergeDescendants = true) {
            contentDescription = listOfNotNull("$title, $time, ${entrySpoken(row.amountMinor, currency)}", about).joinToString(". ")
        }
    ) {
        LabelAndAmount(
            modifier = Modifier.clearAndSetSemantics { },
            stackFromFontScale = LIST_STACK_FONT_SCALE,
            label = {
                Column {
                    Text(title, style = MeraPaisaType.bodyStrong, color = theme.textPrimary, maxLines = listTitleMaxLines(), overflow = TextOverflow.Ellipsis)
                    Text(time, style = MeraPaisaType.label, color = theme.textSecondary)
                }
            },
            amount = { AmountText(amountMinor = row.amountMinor, currencyCode = currency, style = MeraPaisaType.amount) }
        )
        if (about != null) Text(about, style = MeraPaisaType.label, color = theme.textPrimary, modifier = Modifier.clearAndSetSemantics { })
    }
}

/** Named for the entry it is about, since TalkBack comes to it by itself. */
@Composable
private fun Answer(label: String, row: Row, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "$label ${ReviewWords.title(row)}" }
    ) { ButtonLabel(label, color = LocalAppTheme.current.primary) }
}
