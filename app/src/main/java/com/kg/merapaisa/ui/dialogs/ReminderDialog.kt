package com.kg.merapaisa.ui.dialogs

import com.kg.merapaisa.data.isUpiId
import com.kg.merapaisa.data.canOfferPayQr
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import android.net.Uri
import java.io.IOException
import com.kg.merapaisa.LocalAppTheme
import com.kg.merapaisa.data.PersonWithBalance
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.data.buildActivityLog
import com.kg.merapaisa.data.canShowPayQr
import com.kg.merapaisa.data.upiPayLink
import com.kg.merapaisa.ui.MainViewModel
import com.kg.merapaisa.ui.format.amountString
import com.kg.merapaisa.ui.pay.shareTextWithPicture
import com.kg.merapaisa.ui.pay.writeQrPicture
import com.kg.merapaisa.ui.shareText
import com.kg.merapaisa.ui.theme.MeraPaisaType
import com.kg.merapaisa.ui.theme.Shapes
import com.kg.merapaisa.ui.theme.Spacing
import com.kg.merapaisa.ui.SheetFrame
import com.kg.merapaisa.ui.SheetFoot
import com.kg.merapaisa.ui.PrimaryAction
import com.kg.merapaisa.ui.SecondaryAction
import kotlin.math.abs
import kotlinx.coroutines.launch

/**
 * A message about one balance, written for you and yours to edit before it goes.
 *
 * The draft is the whole point of the screen, so it is a field you can rewrite rather than a
 * preview: what this app knows is the figure, and what you know is how you talk to this person.
 */
@Composable
fun ReminderDialog(
    person: PersonWithBalance,
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
    /** Opens "Your UPI ID" over the sheet, for a reminder that could carry a QR but has no ID yet. */
    onAddUpiId: (() -> Unit)? = null
) {
    // Keyed on the person: `getTransactions` builds a fresh Flow on every call, and collecting a
    // new one on each recomposition restarted the query every time the draft changed.
    val stream = remember(person.id) { viewModel.getTransactions(person.id) }
    val entries by stream.collectAsState(initial = emptyList())
    val myUpiId by viewModel.myUpiId.collectAsState()
    val myName by produceState<String?>(null) { value = viewModel.myNameForUpi() }
    ReminderSheet(
        person = person,
        entries = entries,
        onDismiss = onDismiss,
        myUpiId = myUpiId,
        myName = myName,
        onAddUpiId = onAddUpiId
    )
}

/** The sheet itself, given the entries, so the gallery can draw it without a database. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReminderSheet(
    person: PersonWithBalance,
    entries: List<Transaction>,
    onDismiss: () -> Unit,
    /** Your own UPI ID: with it, a reminder to someone who owes you rupees can attach your QR. */
    myUpiId: String? = null,
    /** Your name, for their UPI app to show beside your ID, if you have given one. */
    myName: String? = null,
    /**
     * With no UPI ID yet, a row that opens "Your UPI ID" (v3.7.1); once it is saved, the QR's
     * switch takes the row's place, on. Null shows no row.
     */
    onAddUpiId: (() -> Unit)? = null
) {
    val theme = LocalAppTheme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Saveable, so turning the phone keeps what was written. Plain `remember` put the stock text
    // back, and a Send after a turn cut the first one short sent that instead.
    var message by rememberSaveable(person.id) { mutableStateOf(buildReminderText(person)) }
    var includeLog by rememberSaveable(person.id) { mutableStateOf(false) }
    // Offered only where Show QR is, and on every time the sheet opens (Parth, 15 Nov 2026): not
    // remembered from one reminder to the next.
    val canAttachQr = canShowPayQr(person.currency, person.balanceMinor, myUpiId)
    var attachQr by rememberSaveable(person.id) { mutableStateOf(true) }
    var sending by remember { mutableStateOf(false) }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val scroll = rememberScrollState()

    SheetFrame(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(scroll)
        ) {
            Text(
                "Send a reminder",
                style = MeraPaisaType.screenTitle,
                color = theme.textPrimary,
                modifier = Modifier.padding(horizontal = Spacing.lg)
            )
            Spacer(Modifier.height(Spacing.xs))
            Text(
                "It goes out through your phone's share sheet, so you pick which app sends it.",
                style = MeraPaisaType.body,
                color = theme.textSecondary,
                modifier = Modifier.padding(horizontal = Spacing.lg)
            )
            Spacer(Modifier.height(Spacing.lg))

            OutlinedTextField(
                value = message,
                onValueChange = { message = it },
                // One word on one line. "Message to Chaitanya Venkataraman" wrapped at large type
                // and its second line ran into the text being typed; the message itself opens
                // with their name.
                label = { Text("Message", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                textStyle = MeraPaisaType.body,
                minLines = 3,
                shape = Shapes.medium,
                modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.lg)
            )

            SwitchRow(
                title = "Attach every entry",
                subtitle = if (entries.isEmpty())
                    "There is nothing recorded against ${person.name} yet, so there is nothing to attach."
                else
                    "Adds the full list under your message, with the balance after each one.",
                checked = includeLog,
                enabled = entries.isNotEmpty(),
                onCheckedChange = { includeLog = it }
            )

            if (canAttachQr && myUpiId != null) {
                SwitchRow(
                    title = "Attach a QR to pay you",
                    subtitle = "A picture their UPI app can scan for " +
                        "${amountString(person.balanceMinor, "INR")}, and a line with your UPI ID.",
                    checked = attachQr,
                    enabled = true,
                    onCheckedChange = { attachQr = it }
                )
            } else if (onAddUpiId != null && canOfferPayQr(person.currency, person.balanceMinor) &&
                (myUpiId == null || !isUpiId(myUpiId))
            ) {
                AddUpiIdRow(onClick = onAddUpiId)
            }
        }

        SheetFoot(above = scroll) {
            SecondaryAction("Don't send", enabled = true) {
                scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
            }
            PrimaryAction("Send reminder", enabled = message.isNotBlank() && !sending) {
                sending = true
                val qrId = myUpiId?.takeIf { attachQr && canAttachQr }
                val log = if (includeLog && entries.isNotEmpty()) buildActivityLog(entries, person.currency) else null
                var picture: Uri? = null
                // The picture is drawn and the sheet played out before the share sheet arrives
                // over it, so the two do not animate across each other. Sending leaves nothing to
                // ask about later.
                scope.launch {
                    if (qrId != null) {
                        picture = try {
                            writeQrPicture(
                                context,
                                text = upiPayLink(qrId, myName, person.balanceMinor),
                                caption = reminderQrCaption(person.balanceMinor, qrId)
                            )
                        } catch (e: IOException) {
                            null
                        }
                    }
                    sheetState.hide()
                }.invokeOnCompletion { cause ->
                    // Cut short (the sheet closed, or the screen turned, while the picture was
                    // drawn): nothing is shared. Sharing anyway opened the chooser after Back,
                    // and without the QR the switch had asked for.
                    if (cause != null) {
                        sending = false
                        return@invokeOnCompletion
                    }
                    // Without the picture (it could not be written), the UPI line goes too, so
                    // the message never points at a QR that isn't there.
                    val shared = picture
                    if (shared != null && qrId != null) {
                        shareTextWithPicture(context, reminderToSend(message, log, reminderQrLine(qrId)), shared, "Send reminder via")
                    } else {
                        shareText(context, reminderToSend(message, log, qrLine = null), "Send reminder via")
                    }
                    onDismiss()
                }
            }
        }
    }
}

/**
 * The draft, in the three shapes a balance can take.
 *
 * It used to open by apologising for asking, in the stock phrase a billing system uses, and at
 * zero it announced that everything was settled up, with an exclamation mark. Asking for money is
 * awkward enough without sounding like an invoice about it, and nobody writing to a person they
 * know types that sentence. Zero is not settled here either, since settled is something you choose
 * to do to somebody. It is even.
 *
 * The figure goes through `amountString`, so ₹1,00,000 arrives grouped the way the ledger shows it
 * rather than as a run of digits. The magnitude is sent without a sign, because the sentence
 * around it already says which way the money runs.
 */
internal fun buildReminderText(person: PersonWithBalance): String {
    val amount = amountString(abs(person.balanceMinor), person.currency)
    return when {
        person.balanceMinor > 0 -> "Hi ${person.name}, you owe me $amount. Send it when you can."
        person.balanceMinor < 0 -> "Hi ${person.name}, I owe you $amount. Will send it soon."
        else -> "Hi ${person.name}, we're even now."
    }
}

/**
 * What goes out: your [message] as you left it, then the UPI line when the QR is attached, then
 * the entries. The UPI line is added here, at send time, never put in the box you edit (Parth,
 * 15 Nov 2026), so switching the QR off can't leave a line pointing at a missing picture, and
 * nothing rewrites what you typed.
 */
internal fun reminderToSend(message: String, log: String?, qrLine: String?): String = buildString {
    append(message)
    if (qrLine != null) append("\n\n").append(qrLine)
    if (log != null) append("\n\nEvery entry so far:\n").append(log)
}

/**
 * The line under a reminder that attaches your QR. It names your UPI ID too, for anyone whose UPI
 * app will not scan from a photo, or who would rather type.
 */
internal fun reminderQrLine(myUpiId: String): String = "Scan the QR to pay me by UPI, or pay $myUpiId."

/** The words drawn under the QR picture, so it reads on its own once saved or forwarded. */
internal fun reminderQrCaption(amountMinor: Long, myUpiId: String): String =
    "Scan to pay ${amountString(amountMinor, "INR")} to $myUpiId"

/** A titled switch the whole width of the sheet, one TalkBack stop, at least 48dp tall. */
/**
 * "Add your UPI ID to attach a QR", where the QR's switch would be: the words in the accent, set on
 * the gutter like the rows above, one TalkBack stop (v3.7.1).
 */
@Composable
private fun AddUpiIdRow(onClick: () -> Unit) {
    val theme = LocalAppTheme.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = Spacing.lg, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Add your UPI ID to attach a QR", style = MeraPaisaType.bodyStrong, color = theme.primary)
    }
}

@Composable
internal fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val theme = LocalAppTheme.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, onValueChange = onCheckedChange, role = Role.Switch)
            .heightIn(min = 48.dp)
            .padding(horizontal = Spacing.lg, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MeraPaisaType.bodyStrong, color = theme.textPrimary)
            Text(subtitle, style = MeraPaisaType.label, color = theme.textSecondary)
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
