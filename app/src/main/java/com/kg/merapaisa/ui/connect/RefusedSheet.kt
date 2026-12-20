package com.kg.merapaisa.ui.connect

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import com.kg.merapaisa.LocalAppTheme
import com.kg.merapaisa.sync.rules.Refusal
import com.kg.merapaisa.ui.PrimaryAction
import com.kg.merapaisa.ui.SheetFoot
import com.kg.merapaisa.ui.SheetFrame
import com.kg.merapaisa.ui.theme.MeraPaisaType
import com.kg.merapaisa.ui.theme.Spacing
import kotlinx.coroutines.launch

/** Why a tap wrote nothing, where the two phones have something to settle first. */
internal fun whyNot(why: Refusal, name: String): Pair<String, String> = when (why) {
    Refusal.Comparing -> "Not just yet" to
        "Your phone and $name's are still comparing what they have, so only new entries can be recorded. Nothing has changed. Try again once that's done."
    Refusal.EntryWaits -> "$name hasn't answered yet" to
        "$name has been asked to add this entry, so it stays as it is until then. Nothing has changed."
    Refusal.OffersWait -> "Go through your entries first" to
        "Some entries from when you and $name connected haven't been answered, so settling up now could leave them out. Nothing has changed."
    Refusal.Disputed -> "This is disputed" to
        "It has to be settled first: whoever made it can fix it or withdraw it, and the other can accept it. Nothing has changed."
    Refusal.HalfOfMove -> "This is half of $name's move" to
        "Only $name can change or delete it. If it's wrong, dispute it. Nothing has changed."
    Refusal.TooLong -> "Too much for one entry" to
        "$name's phone can't take it. Use a smaller amount or a shorter note. Nothing has changed."
    Refusal.Nothing -> "Already settled" to
        "This changed a moment before, so there was nothing left to do."
    Refusal.NotWhileConnected -> "You and $name are connected" to
        "This would change only your side. Remove the connection with $name first."
}

/** The same for Clear history, said before it is asked rather than after. */
internal fun whyNotClear(why: Refusal, name: String): Pair<String, String> = when (why) {
    Refusal.NotWhileConnected -> "You and $name are connected" to
        "Clearing would change only your side. Remove the connection with $name first."
    else -> "Something here is disputed" to
        "Settle what's disputed with $name first, and then you can clear the rest."
}

/** Why [name]'s currency stays as it is, under the currencies in Edit person. */
internal fun whyNotCurrency(why: Refusal, name: String, currency: String): String = when (why) {
    Refusal.NotWhileConnected -> "You and $name are connected, and both phones count in $currency. To change it, remove the connection first."
    else -> "Something with $name is disputed. Settle that first, and then you can change the currency."
}

@Composable
fun RefusedSheet(why: Refusal, name: String, onClose: () -> Unit) = RefusedSheet(whyNot(why, name), onClose)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RefusedSheet(words: Pair<String, String>, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scroll = rememberScrollState()
    val (title, body) = words
    SheetFrame(onDismissRequest = onClose, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(scroll).padding(horizontal = Spacing.lg)) {
            Text(title, style = MeraPaisaType.screenTitle, color = LocalAppTheme.current.textPrimary)
            Spacer(Modifier.height(Spacing.xs))
            Text(body, style = MeraPaisaType.body, color = LocalAppTheme.current.textSecondary)
        }
        SheetFoot(above = scroll) {
            PrimaryAction("Leave it as it is", enabled = true) { scope.launch { sheetState.hide() }.invokeOnCompletion { onClose() } }
        }
    }
}
