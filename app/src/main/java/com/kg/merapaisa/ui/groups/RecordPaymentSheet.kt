package com.kg.merapaisa.ui.groups

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kg.merapaisa.LocalAppTheme
import com.kg.merapaisa.data.MemberBalance
import com.kg.merapaisa.data.Person
import com.kg.merapaisa.data.Transfer
import com.kg.merapaisa.data.currencySymbol
import com.kg.merapaisa.data.formatMinorPlain
import com.kg.merapaisa.data.isTypableAmount
import com.kg.merapaisa.data.parseAmountToMinor
import com.kg.merapaisa.data.standingAfter
import com.kg.merapaisa.ui.FootLine
import com.kg.merapaisa.ui.PrimaryAction
import com.kg.merapaisa.ui.RowDivider
import com.kg.merapaisa.ui.SecondaryAction
import com.kg.merapaisa.ui.SheetFoot
import com.kg.merapaisa.ui.SheetFrame
import com.kg.merapaisa.ui.dialogs.SheetHeading
import com.kg.merapaisa.ui.theme.MeraPaisaType
import com.kg.merapaisa.ui.theme.Shapes
import com.kg.merapaisa.ui.theme.Spacing
import kotlinx.coroutines.launch

/**
 * What the payment sheet opens on. From a line of Settle up's plan, [fromPlan], the two people are
 * settled and the amount is filled in; otherwise everything is still to be chosen.
 */
internal data class PaymentDraft(
    val fromPersonId: Long? = null,
    val toPersonId: Long? = null,
    val amountMinor: Long? = null,
    val fromPlan: Boolean = false
) {
    constructor(planned: Transfer) : this(planned.fromPersonId, planned.toPersonId, planned.amountMinor, fromPlan = true)
}

/**
 * Recording a payment between two members: the one Settle up lists, for the amount really paid, or
 * one it never listed (v3.9.0).
 *
 * Settle up used to record its own payments whole and nothing else, so half of one, or cash handed
 * over for any other reason, could not be written down. Any amount is taken. Above the foot, and so
 * on screen however long the group is, one line says where the payment leaves both people, which
 * is how paying too much is seen before it is recorded rather than refused.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecordPaymentSheet(
    draft: PaymentDraft,
    members: List<Person>,
    balances: List<MemberBalance>,
    currency: String,
    onRecord: (Transfer) -> Unit,
    onDismiss: () -> Unit
) {
    val theme = LocalAppTheme.current
    val names = remember(members) { MemberNames(members) }
    var from by remember { mutableStateOf(draft.fromPersonId) }
    var to by remember { mutableStateOf(draft.toPersonId) }
    var amount by remember {
        mutableStateOf(draft.amountMinor?.let { formatMinorPlain(it, currency).removeSuffix(".00") }.orEmpty())
    }
    var recording by remember { mutableStateOf(false) }

    // With two members, naming one names the other.
    fun otherOfTwo(id: Long): Long? = members.takeIf { it.size == 2 }?.firstOrNull { it.id != id }?.id

    val amountMinor = parseAmountToMinor(amount)
    val payment = from?.let { payer ->
        to?.let { receiver ->
            amountMinor?.takeIf { it > 0L && payer != receiver }?.let { Transfer(payer, receiver, it) }
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()

    SheetFrame(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(scroll)
        ) {
            Text(
                "Record a payment",
                style = MeraPaisaType.screenTitle,
                color = theme.textPrimary,
                modifier = Modifier.padding(horizontal = Spacing.lg)
            )
            Spacer(Modifier.height(Spacing.xs))
            Text(
                if (draft.fromPlan && draft.fromPersonId != null && draft.toPersonId != null)
                    "${names.pays(draft.fromPersonId, draft.toPersonId)}. Change the amount if it was less or more."
                else "Any payment between two members, for any amount.",
                style = MeraPaisaType.body,
                color = theme.textSecondary,
                modifier = Modifier.padding(horizontal = Spacing.lg)
            )
            Spacer(Modifier.height(Spacing.lg))
            OutlinedTextField(
                value = amount,
                onValueChange = { if (isTypableAmount(it, currency)) amount = it },
                label = { Text("Amount in ${currencySymbol(currency)}") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                shape = Shapes.medium,
                modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.lg)
            )

            if (!draft.fromPlan) {
                SheetHeading("Who paid")
                MemberChoices(members, chosen = from) { id ->
                    from = id
                    if (to == null || to == id) to = otherOfTwo(id)
                }
                // Whoever paid is left out, so nobody can pay themselves.
                SheetHeading("Who got it")
                MemberChoices(members.filter { it.id != from }, chosen = to) { id ->
                    to = id
                    if (from == null) from = otherOfTwo(id)
                }
            }
        }

        SheetFoot(
            above = scroll,
            lead = payment?.let {
                {
                    FootLine(
                        paymentStandingLine(
                            names, it.fromPersonId, it.toPersonId,
                            standingAfter(balances, it.fromPersonId, it.toPersonId, it.amountMinor),
                            currency
                        )
                    )
                }
            }
        ) {
            SecondaryAction("Don't record", enabled = true) {
                scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
            }
            PrimaryAction("Record payment", enabled = payment != null && !recording) {
                // Once only: the button stays live while the sheet slides away, and a second tap in
                // that time would record the payment twice.
                if (payment == null || recording) return@PrimaryAction
                recording = true
                scope.launch { sheetState.hide() }.invokeOnCompletion { onRecord(payment) }
            }
        }
    }
}

/** The members as radio rows, one of them [chosen] or none yet. */
@Composable
private fun MemberChoices(members: List<Person>, chosen: Long?, onChoose: (Long) -> Unit) {
    val theme = LocalAppTheme.current
    members.forEachIndexed { index, m ->
        if (index > 0) RowDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectable(selected = chosen == m.id, onClick = { onChoose(m.id) }, role = Role.RadioButton)
                .heightIn(min = 48.dp)
                .padding(horizontal = Spacing.lg),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            // The row carries the click and the role, so TalkBack hears one member, not a button
            // and a name.
            RadioButton(selected = chosen == m.id, onClick = null)
            Text(
                m.name,
                style = MeraPaisaType.body,
                color = theme.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
