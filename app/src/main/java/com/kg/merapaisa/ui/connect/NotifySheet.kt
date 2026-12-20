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
import com.kg.merapaisa.ui.PrimaryAction
import com.kg.merapaisa.ui.SecondaryAction
import com.kg.merapaisa.ui.SheetFoot
import com.kg.merapaisa.ui.SheetFrame
import com.kg.merapaisa.ui.theme.MeraPaisaType
import com.kg.merapaisa.ui.theme.Spacing
import kotlinx.coroutines.launch

/** Asked once, after the first connection, because Android asks only once or twice and never says what it is for. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotifySheet(name: String, lockOn: Boolean, onTurnOn: () -> Unit, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scroll = rememberScrollState()
    val close: (then: () -> Unit) -> Unit = { then -> scope.launch { sheetState.hide() }.invokeOnCompletion { onClose(); then() } }
    SheetFrame(onDismissRequest = onClose, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(scroll).padding(horizontal = Spacing.lg)) {
            Text("Know when $name records something?", style = MeraPaisaType.screenTitle, color = LocalAppTheme.current.textPrimary)
            Spacer(Modifier.height(Spacing.xs))
            Text(ConnectWords.notifies(lockOn), style = MeraPaisaType.body, color = LocalAppTheme.current.textSecondary)
        }
        SheetFoot(above = scroll) {
            SecondaryAction("Not now", enabled = true) { close {} }
            PrimaryAction("Turn on", enabled = true) { close(onTurnOn) }
        }
    }
}
