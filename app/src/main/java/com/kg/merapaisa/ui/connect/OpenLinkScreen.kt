package com.kg.merapaisa.ui.connect

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import com.kg.merapaisa.LocalAppTheme
import com.kg.merapaisa.data.PersonWithBalance
import com.kg.merapaisa.data.claimedNameForDisplay
import com.kg.merapaisa.data.normaliseCurrency
import com.kg.merapaisa.ui.FootActions
import com.kg.merapaisa.ui.Paragraph
import com.kg.merapaisa.ui.PrimaryAction
import com.kg.merapaisa.ui.RowDivider
import com.kg.merapaisa.ui.ScreenFrame
import com.kg.merapaisa.ui.SecondaryAction
import com.kg.merapaisa.ui.SectionHeading
import com.kg.merapaisa.ui.share.ChoiceRow
import com.kg.merapaisa.ui.share.PersonChoiceRow
import com.kg.merapaisa.ui.theme.MeraPaisaType
import com.kg.merapaisa.ui.theme.Shapes
import com.kg.merapaisa.ui.theme.Spacing

/** Opening somebody's link: pasted or tapped, and then who it is from. Nothing is sent before "Connect". */
@Composable
fun OpenLinkScreen(
    state: OpeningState,
    /** Everyone but those connected already. */
    persons: List<PersonWithBalance>,
    onText: (String) -> Unit,
    onOpenText: () -> Unit,
    onPerson: (Long) -> Unit,
    onNewName: (String) -> Unit,
    onYourName: (String) -> Unit,
    onConnect: () -> Unit,
    onClose: () -> Unit,
    /** Where closing goes, named: Settings when it was opened from there, the ledger otherwise. */
    backLabel: String = "Back to your ledger"
) {
    when (state) {
        is OpeningState.Pasting -> PasteScreen(state, onText, onOpenText, onClose)
        is OpeningState.Unreadable -> {
            val (title, body) = ConnectWords.unreadable(state.why)
            ScreenFrame(title, onBack = onClose, footer = { FootActions { PrimaryAction(backLabel, enabled = true, onClick = onClose) } }) {
                item { Paragraph(body, colour = LocalAppTheme.current.textPrimary) }
            }
        }
        is OpeningState.Choosing -> ChooseScreen(state, persons, onPerson, onNewName, onYourName, onConnect, onClose)
    }
}

@Composable
private fun PasteScreen(state: OpeningState.Pasting, onText: (String) -> Unit, onOpen: () -> Unit, onClose: () -> Unit) {
    ScreenFrame(
        title = "Connect with a link",
        onBack = onClose,
        footer = { FootActions { PrimaryAction("Open the link", enabled = state.text.isNotBlank(), onClick = onOpen) } }
    ) {
        item { Paragraph("Paste the whole message someone sent you. You'll choose who it's from before anything is sent.") }
        item { Spacer(Modifier.height(Spacing.lg)) }
        item {
            OutlinedTextField(
                value = state.text,
                onValueChange = onText,
                // A link, not prose, so nothing in it is corrected.
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                label = { Text("Link or message", style = MeraPaisaType.label) },
                textStyle = MeraPaisaType.body,
                shape = Shapes.medium,
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.lg)
            )
        }
    }
}

@Composable
private fun ChooseScreen(
    state: OpeningState.Choosing,
    persons: List<PersonWithBalance>,
    onPerson: (Long) -> Unit,
    onNewName: (String) -> Unit,
    onYourName: (String) -> Unit,
    onConnect: () -> Unit,
    onClose: () -> Unit
) {
    val theme = LocalAppTheme.current
    val currency = state.link.currency
    val claimed = claimedNameForDisplay(state.link.name)
    val eligible = persons.filter { normaliseCurrency(it.currency) == currency }
    val elsewhere = persons.firstOrNull { normaliseCurrency(it.currency) != currency && it.name.trim().equals(state.link.name.trim(), ignoreCase = true) }

    ScreenFrame(
        title = "Connect with someone",
        // While it is on its way, leaving wouldn't stop it.
        onBack = if (state.busy) null else onClose,
        footer = {
            FootActions {
                SecondaryAction("Don't connect", enabled = !state.busy, onClick = onClose)
                PrimaryAction("Connect", enabled = state.canConnect, busyLabel = "Connecting".takeIf { state.busy }, onClick = onConnect)
            }
        }
    ) {
        item { ClaimedName(claimed, label = "This link says it is from") }
        item { Spacer(Modifier.height(Spacing.lg)) }
        item { Paragraph("This name came with the link, so make sure you were expecting it.", colour = theme.textPrimary) }

        // Above the people, who can be a long list: without it there is no connecting.
        if (state.asksName) item {
            Spacer(Modifier.height(Spacing.lg))
            YourName(state.yourName, "How you appear on their phone.", onYourName)
        }

        item { SectionHeading("Who is this in your ledger?") }
        itemsIndexed(eligible, key = { _, person -> "person-${person.id}" }) { index, person ->
            if (index > 0) RowDivider()
            PersonChoiceRow(person = person, selected = state.personId == person.id, onClick = { onPerson(person.id) })
        }
        item {
            if (eligible.isNotEmpty()) RowDivider()
            ChoiceRow(selected = state.newName != null, onClick = { onNewName(claimed) }) {
                Text("Add a new person", style = MeraPaisaType.bodyStrong, color = theme.textPrimary)
            }
        }
        if (state.newName != null) item {
            OutlinedTextField(
                value = state.newName,
                onValueChange = onNewName,
                label = { Text("Their name", style = MeraPaisaType.label) },
                supportingText = { Text("Kept in $currency, as they keep you.", style = MeraPaisaType.label) },
                textStyle = MeraPaisaType.body,
                shape = Shapes.medium,
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.lg)
            )
        }
        if (elsewhere != null) item {
            Spacer(Modifier.height(Spacing.md))
            Paragraph(ConnectWords.otherCurrency(elsewhere.name, normaliseCurrency(elsewhere.currency), currency))
        }

        val other = persons.firstOrNull { state.again && it.id == state.personId }
        if (other != null) item {
            Spacer(Modifier.height(Spacing.md))
            Paragraph(ConnectWords.otherPhone(other.name), colour = theme.textPrimary)
        }

        item {
            Spacer(Modifier.height(Spacing.xl))
            Paragraph(
                listOfNotNull(
                    ConnectWords.theyGet(state.entryCount),
                    "What either of you records about the other then shows on both phones."
                ).joinToString(" ")
            )
        }
        state.problem?.let { problem ->
            item {
                Spacer(Modifier.height(Spacing.lg))
                Paragraph(ConnectWords.problem(problem, "they haven't been asked"), colour = theme.negative)
            }
        }
    }
}
