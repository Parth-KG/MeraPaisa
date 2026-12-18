package com.kg.merapaisa.ui.dialogs

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.kg.merapaisa.LocalAppTheme
import com.kg.merapaisa.data.PersonWithBalance
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.data.planTakeBack
import com.kg.merapaisa.ui.DecisionDialog
import com.kg.merapaisa.ui.FootLine
import com.kg.merapaisa.ui.PrimaryAction
import com.kg.merapaisa.ui.SecondaryAction
import com.kg.merapaisa.ui.SheetFoot
import com.kg.merapaisa.ui.SheetFrame
import com.kg.merapaisa.ui.backup.ModeOption
import com.kg.merapaisa.ui.theme.MeraPaisaType
import com.kg.merapaisa.ui.theme.Spacing
import kotlinx.coroutines.launch

/** How much to undo, starting from a move. */
enum class TakeBackChoice { JustTheMove, EverythingAfter }

/**
 * What the undo arrow beside an entry asks.
 *
 * A move with newer entries after it can mean two things, the move alone or everything from it on, so
 * [TakeBackSheet] asks which. With nothing newer they are the same, and one question is enough. For
 * every other entry, and a move that is taken back already, it is today's Reverse, which says what
 * happens to the other person of any move in its range.
 */
@Composable
internal fun ReverseQuestion(
    target: Transaction,
    person: PersonWithBalance,
    entries: List<Transaction>,
    linked: List<Transaction>,
    people: List<PersonWithBalance>,
    onReverse: (Transaction) -> Unit,
    onTakeBack: (Transaction) -> Unit,
    onDismiss: () -> Unit,
    firstChoice: TakeBackChoice? = null
) {
    val words = remember(person, entries, linked, people) { MoveWords(person, entries, linked, people) }
    val undoing = if (words.canTakeBack(target)) planTakeBack(target, linked) else null

    when {
        undoing == null -> {
            val question = words.reverse(target)
            DecisionDialog(
                title = question.title,
                body = question.body,
                confirmLabel = "Reverse entries",
                dismissLabel = "Don't reverse",
                // Not destructive: it writes lines rather than removing any, so it takes the accent
                // that every other action on the screen takes.
                onConfirm = { onReverse(target) },
                onDismiss = onDismiss
            )
        }

        words.newerThan(target) == 0 -> {
            val question = words.takeBack(undoing)
            DecisionDialog(
                title = question.title,
                body = question.body,
                confirmLabel = "Take back the move",
                dismissLabel = "Don't take it back",
                onConfirm = { onTakeBack(target) },
                onDismiss = onDismiss
            )
        }

        else -> {
            val newer = words.newerThan(target)
            val entriesAfter = if (newer == 1) "1 newer entry" else "$newer newer entries"
            TakeBackSheet(
                moved = words.moved(undoing.move),
                justTheMove = "${person.name}'s $entriesAfter ${if (newer == 1) "stays" else "stay"}.",
                everythingAfter = "Cancels it and ${person.name}'s $entriesAfter, so ${person.name}'s " +
                    "balance goes back to what it was before.",
                othersFor = { choice ->
                    val undone = if (choice == TakeBackChoice.EverythingAfter) words.planFrom(target).moves else listOf(undoing)
                    words.others(undone, undoing.move.id)
                },
                onConfirm = { choice ->
                    if (choice == TakeBackChoice.JustTheMove) onTakeBack(target) else onReverse(target)
                },
                onDismiss = onDismiss,
                firstChoice = firstChoice
            )
        }
    }
}

/**
 * How much to undo from a move: the move alone, or it and everything after it.
 *
 * Neither is chosen at first. They differ by every entry made since, and one already ticked would be
 * taken by whoever reads only the buttons. What happens to the other person is the same either way and
 * sits just above the buttons, where it can't scroll out of sight.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TakeBackSheet(
    moved: String,
    justTheMove: String,
    everythingAfter: String,
    othersFor: (TakeBackChoice?) -> String,
    onConfirm: (TakeBackChoice) -> Unit,
    onDismiss: () -> Unit,
    firstChoice: TakeBackChoice?
) {
    val theme = LocalAppTheme.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    var choice by remember { mutableStateOf(firstChoice) }

    SheetFrame(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(scroll)
        ) {
            Text(
                "Take back this move?",
                style = MeraPaisaType.screenTitle,
                color = theme.textPrimary,
                modifier = Modifier.padding(horizontal = Spacing.lg)
            )
            Spacer(Modifier.height(Spacing.sm))
            Text(
                "$moved Nothing is deleted either way: the old entries stay in the history.",
                style = MeraPaisaType.body,
                color = theme.textSecondary,
                modifier = Modifier.padding(horizontal = Spacing.lg)
            )
            Spacer(Modifier.height(Spacing.md))
            Column(Modifier.selectableGroup()) {
                ModeOption(
                    selected = choice == TakeBackChoice.JustTheMove,
                    title = "Just the move",
                    subtitle = justTheMove,
                    onClick = { choice = TakeBackChoice.JustTheMove }
                )
                ModeOption(
                    selected = choice == TakeBackChoice.EverythingAfter,
                    title = "The move and everything after it",
                    subtitle = everythingAfter,
                    onClick = { choice = TakeBackChoice.EverythingAfter }
                )
            }
        }

        SheetFoot(above = scroll, lead = { FootLine(othersFor(choice)) }) {
            SecondaryAction("Don't take it back", enabled = true) {
                scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
            }
            PrimaryAction(
                if (choice == TakeBackChoice.EverythingAfter) "Reverse entries" else "Take back the move",
                enabled = choice != null
            ) {
                val chosen = choice ?: return@PrimaryAction
                // Closed first, so the history is not seen changing under a sheet still on screen.
                scope.launch { sheetState.hide() }.invokeOnCompletion { onConfirm(chosen) }
            }
        }
    }
}
