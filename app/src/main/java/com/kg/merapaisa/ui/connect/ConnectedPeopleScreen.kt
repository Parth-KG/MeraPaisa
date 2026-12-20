package com.kg.merapaisa.ui.connect

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kg.merapaisa.LocalAppTheme
import com.kg.merapaisa.data.PersonWithBalance
import com.kg.merapaisa.data.normaliseCurrency
import com.kg.merapaisa.ui.DecisionDialog
import com.kg.merapaisa.ui.FootActions
import com.kg.merapaisa.ui.Paragraph
import com.kg.merapaisa.ui.PfpView
import com.kg.merapaisa.ui.PrimaryAction
import com.kg.merapaisa.ui.RowDivider
import com.kg.merapaisa.ui.ScreenFrame
import com.kg.merapaisa.ui.SecondaryAction
import com.kg.merapaisa.ui.SectionHeading
import com.kg.merapaisa.ui.TextRowInset
import com.kg.merapaisa.ui.dialogs.ActionRow
import com.kg.merapaisa.ui.listTitleMaxLines
import com.kg.merapaisa.ui.share.ChoiceRow
import com.kg.merapaisa.ui.share.PersonChoiceRow
import com.kg.merapaisa.ui.theme.MeraPaisaType
import com.kg.merapaisa.ui.theme.Shapes
import com.kg.merapaisa.ui.theme.Spacing

/** Settings, "Connected people". A tap opens what their menu calls "Your connection with Asha". */
@Composable
fun ConnectedPeopleScreen(state: ConnectedPeople, onPerson: (Long) -> Unit, onNameless: (Nameless) -> Unit, onClose: () -> Unit) {
    val theme = LocalAppTheme.current
    ScreenFrame(title = "Connected people", onBack = onClose) {
        if (state.isEmpty) item { Paragraph("No one yet. To connect with someone, hold their name on Balances.") }

        if (state.nameless.isNotEmpty()) {
            item { SectionHeading("Not in your ledger") }
            item { Paragraph(ConnectedWords.NAMELESS) }
            item { Spacer(Modifier.height(Spacing.sm)) }
            itemsIndexed(state.nameless, key = { _, it -> it.channelId }) { index, them ->
                if (index > 0) RowDivider(TextRowInset)
                ActionRow(them.name, "Say who they are, or remove the connection.") { onNameless(them) }
            }
            if (state.people.isNotEmpty()) item { SectionHeading("In your ledger") }
        } else item { Spacer(Modifier.height(Spacing.sm)) }

        itemsIndexed(state.people, key = { _, it -> it.person.id }) { index, it ->
            if (index > 0) RowDivider()
            Row(
                modifier = Modifier.fillMaxWidth().clickable { onPerson(it.person.id) }.heightIn(min = 48.dp)
                    .padding(horizontal = Spacing.lg, vertical = Spacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                PfpView(it.person.person, size = 40)
                Column(Modifier.weight(1f)) {
                    Text(it.person.name, style = MeraPaisaType.bodyStrong, color = theme.textPrimary, maxLines = listTitleMaxLines(), overflow = TextOverflow.Ellipsis)
                    Text(it.line, style = MeraPaisaType.label, color = theme.textSecondary)
                }
            }
        }
    }
}

/** Who a connection is with, once a backup has left it with nobody. */
@Composable
fun NamingScreen(
    state: NamingState,
    /** Everyone but those connected already. */
    persons: List<PersonWithBalance>,
    onPerson: (Long) -> Unit,
    onNewName: (String) -> Unit,
    onConnect: () -> Unit,
    onRemove: () -> Unit,
    onClose: () -> Unit
) {
    val theme = LocalAppTheme.current
    val them = state.them
    val eligible = persons.filter { normaliseCurrency(it.currency) == them.currency }
    val elsewhere = persons.firstOrNull { normaliseCurrency(it.currency) != them.currency && it.name.trim().equals(them.name.trim(), ignoreCase = true) }
    var removing by rememberSaveable { mutableStateOf(false) }

    ScreenFrame(
        title = "Who is ${them.name} in your ledger?",
        onBack = if (state.busy) null else onClose,
        footer = {
            FootActions {
                SecondaryAction("Decide later", enabled = !state.busy, onClick = onClose)
                PrimaryAction("Connect with them", enabled = state.canConnect, busyLabel = "Connecting".takeIf { state.busy }, onClick = onConnect)
            }
        }
    ) {
        item { Paragraph(ConnectedWords.onceChosen(them.name)) }
        item { Spacer(Modifier.height(Spacing.md)) }
        itemsIndexed(eligible, key = { _, person -> "person-${person.id}" }) { index, person ->
            if (index > 0) RowDivider()
            PersonChoiceRow(person = person, selected = state.personId == person.id, onClick = { onPerson(person.id) })
        }
        item {
            if (eligible.isNotEmpty()) RowDivider()
            ChoiceRow(selected = state.newName != null, onClick = { onNewName(them.name) }) {
                Text("Add a new person", style = MeraPaisaType.bodyStrong, color = theme.textPrimary)
            }
        }
        if (state.newName != null) item {
            OutlinedTextField(
                value = state.newName,
                onValueChange = onNewName,
                label = { Text("Their name", style = MeraPaisaType.label) },
                supportingText = { Text("Kept in ${them.currency}, as they keep you.", style = MeraPaisaType.label) },
                textStyle = MeraPaisaType.body,
                shape = Shapes.medium,
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.lg)
            )
        }
        if (elsewhere != null) item {
            Spacer(Modifier.height(Spacing.md))
            Paragraph(ConnectWords.otherCurrency(elsewhere.name, normaliseCurrency(elsewhere.currency), them.currency))
        }
        if (state.refused) item {
            Spacer(Modifier.height(Spacing.md))
            Paragraph(ConnectedWords.REFUSED, colour = theme.negative)
        }
        item { Spacer(Modifier.height(Spacing.xl)) }
        item {
            ActionRow("Remove connection", "For when you don't keep a record with them any more.", enabled = !state.busy) { removing = true }
        }
    }
    if (removing) DecisionDialog(
        title = "Remove the connection with ${them.name}?",
        body = ConnectWords.removing(them.name, 0),
        confirmLabel = "Remove connection",
        dismissLabel = "Stay connected",
        destructive = true,
        onConfirm = { removing = false; onRemove() },
        onDismiss = { removing = false }
    )
}
