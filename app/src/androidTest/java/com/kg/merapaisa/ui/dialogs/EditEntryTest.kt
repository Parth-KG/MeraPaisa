package com.kg.merapaisa.ui.dialogs

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import com.kg.merapaisa.LocalAppTheme
import com.kg.merapaisa.data.Person
import com.kg.merapaisa.data.PersonWithBalance
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.themes
import com.kg.merapaisa.ui.theme.MeraPaisaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Editing one entry: what a save writes back, and what a long-press opens.
 *
 * The sheet keeps the stored figure while its amount field is left alone, because yen is kept in
 * hundredths and a split can leave ¥33.34 in one entry, which the field shows as 33. Saving a new
 * note once wrote back 33 and lost the rest. Nothing exercised the sheet at all until a long-press
 * made the note something people open it for.
 */
@RunWith(AndroidJUnit4::class)
class EditEntryTest {

    @get:Rule
    val compose = createComposeRule()

    private val lunch = Transaction(id = 7, personId = 1, amountMinor = 3334, note = "Lunch")

    /**
     * A sheet opens and closes over a few frames, and saving waits for it to close. One idle frame
     * was usually enough and sometimes not, so these wait for what they need instead.
     */
    private fun waitFor(matcher: SemanticsMatcher) =
        compose.waitUntil(5_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    private fun show(content: @Composable () -> Unit) {
        val theme = themes.first()
        compose.setContent {
            MeraPaisaTheme(theme) {
                CompositionLocalProvider(LocalAppTheme provides theme) { content() }
            }
        }
    }

    @Test
    fun changingOnlyTheNoteKeepsAYenEntrysHundredths() {
        var saved: Transaction? = null
        show {
            EditEntrySheet(
                entry = lunch,
                currency = "JPY",
                onSave = { saved = it },
                onDelete = {},
                onDismiss = {}
            )
        }

        waitFor(hasText("Lunch") and hasSetTextAction())
        compose.onNode(hasText("Lunch") and hasSetTextAction()).performTextReplacement("Lunch with Asha")
        // Pressed through its click action rather than a touch. Typing brings the keyboard up and
        // moves the sheet, and a touch aimed at where the button was could land on the keyboard:
        // the save never came, about one run in four.
        compose.onNodeWithText("Save entry").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { saved != null }

        assertEquals("Lunch with Asha", saved?.note)
        assertEquals("the amount must still be ¥33.34, kept in hundredths", 3334L, saved?.amountMinor)
    }

    @Test
    fun aLongPressOffersTheNoteAndTheAmountAndOpensTheOneChosen() {
        val asha = PersonWithBalance(Person(id = 1, name = "Asha", currency = "JPY"), 3334)
        show {
            EntryHistoryContent(
                person = asha,
                entries = listOf(lunch),
                onBack = {}, onEdit = {}, onDelete = {}, onReverse = {}, onClear = {}
            )
        }

        compose.onNodeWithText("Lunch").performTouchInput { longClick() }
        compose.onNodeWithText("Edit note").assertIsDisplayed()
        compose.onNodeWithText("Edit amount").performClick()
        // Focus is asked for once the sheet is up, a frame or two after the field first exists.
        waitFor(hasText("33") and hasSetTextAction() and isFocused())

        compose.onNode(hasText("33") and hasSetTextAction()).assertIsFocused()
    }

    private val move = Transaction(
        id = 9, personId = 1, amountMinor = -100_00, timestamp = 1_000, note = "Moved to Sasti", uid = "m", moveId = "m"
    )
    private val otherHalf = move.copy(id = 10, personId = 3, amountMinor = 100_00, note = "Moved from Rondu", uid = "n")
    private val rondu = PersonWithBalance(Person(id = 1, name = "Rondu", currency = "INR"), -100_00)
    private val sasti = PersonWithBalance(Person(id = 3, name = "Sasti", currency = "INR"), 100_00)

    private fun showMove(onEdit: (Transaction) -> Unit = {}, onDelete: (Transaction) -> Unit = {}, linked: List<Transaction>) = show {
        EntryHistoryContent(
            person = rondu, entries = listOf(move),
            onBack = {}, onEdit = onEdit, onDelete = onDelete, onReverse = {}, onClear = {},
            linked = linked, people = listOf(rondu, sasti)
        )
    }

    @Test
    fun aMoveOffersOnlyItsNote() {
        var saved: Transaction? = null
        showMove(onEdit = { saved = it }, linked = listOf(move, otherHalf))
        compose.onNodeWithText("Moved to Sasti").performTouchInput { longClick() }
        compose.onNodeWithText("Edit amount").assertDoesNotExist()
        compose.onNodeWithText("Edit note").performClick()
        waitFor(hasText("Moved to Sasti") and hasSetTextAction())

        compose.onNodeWithText("₹100 in their favour").assertExists()
        compose.onNodeWithText("Amount in ₹").assertDoesNotExist()
        compose.onNode(hasText("Moved to Sasti") and hasSetTextAction()).performTextReplacement("Cab")
        compose.onNodeWithText("Save entry").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { saved != null }
        assertEquals(move.copy(note = "Cab"), saved)
    }

    @Test
    fun deletingAMoveNamesTheOtherPersonFirst() {
        var deleted: Transaction? = null
        showMove(onDelete = { deleted = it }, linked = listOf(move, otherHalf))
        compose.onNodeWithText("Moved to Sasti").performClick()
        waitFor(hasText("Delete this move"))
        compose.onNodeWithText("Delete this move").performSemanticsAction(SemanticsActions.OnClick)
        waitFor(hasText("Delete this move?"))
        compose.onNodeWithText("₹100 from Sasti's", substring = true).assertIsDisplayed()
        assertEquals("asked first", null, deleted)
        compose.onNodeWithText("Delete from both").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { deleted != null }
        assertEquals(move, deleted)
    }

    /** With the other half gone it is an entry like any other, amount and all. */
    @Test
    fun aLoneHalfIsEditedLikeAnyEntry() {
        showMove(linked = listOf(move))
        compose.onNodeWithText("Moved to Sasti").performClick()
        waitFor(hasText("Delete this entry"))
        compose.onNodeWithText("Amount in ₹").assertExists()
    }
}
