package com.kg.merapaisa.ui.connect

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kg.merapaisa.LocalAppTheme
import com.kg.merapaisa.sync.pairing.InviteKind
import com.kg.merapaisa.ui.FootLine
import com.kg.merapaisa.ui.PrimaryAction
import com.kg.merapaisa.ui.QrImage
import com.kg.merapaisa.ui.SecondaryAction
import com.kg.merapaisa.ui.SheetFoot
import com.kg.merapaisa.ui.SheetFrame
import com.kg.merapaisa.ui.dialogs.ActionRow
import com.kg.merapaisa.ui.dialogs.SwitchRow
import com.kg.merapaisa.ui.theme.MeraPaisaType
import com.kg.merapaisa.ui.theme.Shapes
import com.kg.merapaisa.ui.theme.Spacing
import kotlinx.coroutines.launch

/**
 * Connecting with one person, on either phone: making the QR or link, answering whoever opened it, and waiting
 * for an answer. The steps follow each other in one sheet, because the other phone decides when the next comes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectSheet(
    state: ConnectSheetState,
    onYourName: (String) -> Unit,
    onMake: (InviteKind) -> Unit,
    onSendAgain: () -> Unit,
    onStopShowing: () -> Unit,
    onAnswer: (Boolean) -> Unit,
    onStopWaiting: () -> Unit,
    onReadOver: () -> Unit,
    onCompare: () -> Unit,
    onAgain: () -> Unit,
    onRemove: () -> Unit,
    onNotify: (Boolean) -> Unit,
    onPhoneSettings: () -> Unit,
    onClose: () -> Unit,
    /** Off for the whole app in the phone's settings, or never turned on. */
    notificationsOff: Boolean = false,
    /** Where closing goes, named: Settings when it was opened from there, the ledger otherwise. */
    backLabel: String = "Back to your ledger"
) {
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scroll = rememberScrollState()
    val name = state.personName
    val step = state.step
    val now = System.currentTimeMillis()
    val close = { scope.launch { sheetState.hide() }.invokeOnCompletion { onClose() }; Unit }

    SheetFrame(onDismissRequest = if (step is ConnectStep.Over) onReadOver else onClose, sheetState = sheetState) {
        Column(modifier = Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(scroll)) {
            when (step) {
                ConnectStep.Start -> {
                    Title("Connect with $name")
                    Words(ConnectWords.what(name))
                    ConnectWords.gets(name, state.entryCount)?.let { Gap(); Words(it) }
                    if (state.asksName) {
                        Gap()
                        YourName(state.yourName, "How you appear on $name's phone.", onYourName)
                    }
                }
                ConnectStep.Again -> {
                    Title("Connect again with $name")
                    Words(ConnectWords.again(name))
                    if (state.asksName) {
                        Gap()
                        YourName(state.yourName, "How you appear on $name's phone.", onYourName)
                    }
                }
                ConnectStep.Leaving -> {
                    Title("You've removed the connection")
                    Words("$name hears of it once you're online. Your ledger stays as it is.")
                }
                is ConnectStep.Qr -> {
                    Title("Connect with $name")
                    Words("$name scans this with their phone's camera. It works once, in the next 10 minutes.")
                    Gap()
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.xl),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (step.link != null) QrImage(text = step.link, description = "QR code for $name to connect with you") else Waiting()
                    }
                }
                is ConnectStep.Sent -> {
                    Title("Connect with $name")
                    Words("Your link works until ${ConnectWords.time(step.expiresAt, now)}, and nobody has opened it yet. When $name does, you'll be asked here.")
                    Gap()
                    ActionRow("Stop the link", "It won't connect anyone after that.", enabled = state.busy == null) { onStopShowing() }
                }
                is ConnectStep.Asked -> {
                    Title("$name's phone wants to connect")
                    ClaimedName(step.claimedName)
                    Gap()
                    Words(ConnectWords.makeSure(name, step.byQr))
                    if (step.again) { Gap(); Words(ConnectWords.replaces(name)) }
                    ConnectWords.gets(name, state.entryCount)?.let { Gap(); Words(it) }
                }
                is ConnectStep.Answered -> {
                    Title(if (step.yes) "Connecting with $name" else "Not connecting with $name")
                    Words("Your answer goes out once you're online. You can close this.")
                }
                is ConnectStep.Waiting -> {
                    Title("Waiting for $name")
                    Words(
                        if (step.sent) "$name has to say yes on their phone. You can close this, and it carries on by itself."
                        else "$name hears of it once you're online. You can close this, and it carries on by itself."
                    )
                }
                is ConnectStep.Over -> {
                    val (title, body) = ConnectWords.over(step.state, name, step.expiresAt, now)
                    Title(title)
                    Words(body)
                }
                is ConnectStep.Connected -> {
                    Title("You and $name are connected")
                    Words(ConnectWords.connected(name, step, now))
                    if (step.steady) {
                        Gap()
                        if (notificationsOff) ActionRow("Turn on notifications", "They're off for Mera Paisa in your phone's settings.", onClick = onPhoneSettings)
                        else SwitchRow("Notifications", ConnectWords.notifiesOf(name), checked = step.notify, enabled = true, onCheckedChange = onNotify)
                        if (!step.comparing) ActionRow("Compare again", ConnectWords.comparesAgain(step.changeDisputed), onClick = onCompare)
                        ActionRow("Connect again", "For when $name has a new phone, or has installed Mera Paisa again.", onClick = onAgain)
                        ActionRow("Remove connection", "You both keep your ledgers as they are.", onClick = onRemove)
                    }
                }
            }
            state.problem?.let { FootLine(ConnectWords.problem(it, notDone(step, name)), failure = true) }
        }

        SheetFoot(above = scroll) {
            when (step) {
                ConnectStep.Start, ConnectStep.Again -> {
                    SecondaryAction("Show a QR", enabled = state.canAct) { onMake(InviteKind.Qr) }
                    PrimaryAction("Send a link", enabled = state.canAct || state.busy == ConnectAct.Link, busyLabel = "Making it".takeIf { state.busy != null }) { onMake(InviteKind.Link) }
                }
                is ConnectStep.Qr -> PrimaryAction("Stop showing it", enabled = state.busy == null) { onStopShowing() }
                is ConnectStep.Sent -> {
                    SecondaryAction("Make a new one", enabled = state.canAct) { onMake(InviteKind.Link) }
                    PrimaryAction("Send it again", enabled = state.busy == null) { onSendAgain() }
                }
                is ConnectStep.Asked -> {
                    SecondaryAction("Don't connect", enabled = state.busy == null) { onAnswer(false) }
                    PrimaryAction("Connect", enabled = true, busyLabel = "Connecting".takeIf { state.busy == ConnectAct.Yes }) { onAnswer(true) }
                }
                is ConnectStep.Waiting -> {
                    SecondaryAction("Stop waiting", enabled = state.busy == null) { onStopWaiting() }
                    PrimaryAction(backLabel, enabled = true) { close() }
                }
                is ConnectStep.Over -> PrimaryAction(backLabel, enabled = true) {
                    scope.launch { sheetState.hide() }.invokeOnCompletion { onReadOver() }
                }
                is ConnectStep.Connected, is ConnectStep.Answered, ConnectStep.Leaving -> PrimaryAction(backLabel, enabled = true) { close() }
            }
        }
    }
}

/** What hasn't happened, after the reason why. */
private fun notDone(step: ConnectStep, name: String): String = when (step) {
    is ConnectStep.Qr -> "the QR still works"
    is ConnectStep.Sent -> "the link still works"
    is ConnectStep.Asked -> "$name hasn't had your answer"
    else -> "there's no link yet"
}

@Composable
private fun Title(text: String) {
    Text(text, style = MeraPaisaType.screenTitle, color = LocalAppTheme.current.textPrimary, modifier = Modifier.padding(horizontal = Spacing.lg))
    Spacer(Modifier.height(Spacing.xs))
}

@Composable
private fun Words(text: String) {
    Text(text, style = MeraPaisaType.body, color = LocalAppTheme.current.textSecondary, modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.lg))
}

@Composable
private fun Gap() = Spacer(Modifier.height(Spacing.lg))

@Composable
private fun Waiting() = CircularProgressIndicator(modifier = Modifier.padding(Spacing.xxl).size(24.dp), color = LocalAppTheme.current.primary)

/** Your own name, asked for once, where the app has only ever called you "You". */
@Composable
internal fun YourName(name: String, why: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = name,
        onValueChange = onChange,
        label = { Text("Your name") },
        supportingText = { Text(why, style = MeraPaisaType.label) },
        textStyle = MeraPaisaType.body,
        singleLine = true,
        shape = Shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.lg)
    )
}

/**
 * The name somebody's phone gave itself. Filled, and on a line of its own, so it reads as something they wrote
 * and never as the app talking, whatever it says.
 */
@Composable
internal fun ClaimedName(name: String, label: String = "It says it belongs to") {
    val theme = LocalAppTheme.current
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.lg),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        Text(label, style = MeraPaisaType.label, color = theme.textSecondary)
        Box(Modifier.clip(Shapes.small).background(theme.highlight).padding(horizontal = Spacing.md, vertical = Spacing.sm)) {
            Text(name, style = MeraPaisaType.bodyStrong, color = theme.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
