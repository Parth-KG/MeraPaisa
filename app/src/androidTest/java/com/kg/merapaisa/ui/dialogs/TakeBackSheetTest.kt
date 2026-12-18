package com.kg.merapaisa.ui.dialogs

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.test.ext.junit.runners.AndroidJUnit4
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

/** The arrow beside a move, from the history: what it asks, and which of the two things it then does. */
@RunWith(AndroidJUnit4::class)
class TakeBackSheetTest {

    @get:Rule
    val compose = createComposeRule()

    private val rondu = PersonWithBalance(Person(id = 2, name = "Rondu", currency = "INR"), 400_00)
    private val sasti = PersonWithBalance(Person(id = 3, name = "Sasti", currency = "INR"), 100_00)
    private val move = Transaction(id = 1, personId = 2, amountMinor = -100_00, timestamp = 1_000, note = "Moved to Sasti", uid = "m", moveId = "m")
    private val other = Transaction(id = 2, personId = 3, amountMinor = 100_00, timestamp = 1_000, note = "Moved from Rondu", uid = "n", moveId = "m")
    private val dinner = Transaction(id = 3, personId = 2, amountMinor = 500_00, timestamp = 2_000, note = "Dinner")

    private val done = mutableListOf<String>()

    private fun show(entries: List<Transaction>, fontScale: Float = 1f) {
        val theme = themes.first()
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(fontScale)) {
                MeraPaisaTheme(theme) {
                    CompositionLocalProvider(LocalAppTheme provides theme) {
                        EntryHistoryContent(
                            person = rondu,
                            entries = entries,
                            onBack = {}, onEdit = {}, onDelete = {}, onClear = {},
                            onReverse = { done += "reverse ${it.id}" },
                            linked = listOf(move, other),
                            people = listOf(rondu, sasti),
                            onTakeBack = { done += "take back ${it.id}" }
                        )
                    }
                }
            }
        }
    }

    private fun SemanticsNodeInteraction.press() = performSemanticsAction(SemanticsActions.OnClick)

    private fun ask() {
        compose.onNodeWithContentDescription("Take back this move").performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Take back this move?")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    private val partnerLine = "Sasti's ₹100 from this move is taken back too."

    @Test
    fun nothingIsChosenAtFirstAndTheButtonWaits() {
        show(listOf(dinner, move))
        ask()
        compose.onNodeWithText("Just the move").assertIsNotSelected()
        compose.onNodeWithText("The move and everything after it").assertIsNotSelected()
        compose.onNodeWithText("Take back the move").assertIsNotEnabled()
        compose.onNodeWithText(partnerLine).assertIsDisplayed()
    }

    @Test
    fun justTheMoveTakesBackOnlyTheMove() {
        show(listOf(dinner, move))
        ask()
        compose.onNodeWithText("Just the move").press()
        compose.onNodeWithText("Take back the move").assertIsEnabled().press()
        compose.waitUntil(5_000) { done.isNotEmpty() }
        assertEquals(listOf("take back 1"), done)
    }

    @Test
    fun everythingAfterIsTodaysReverse() {
        show(listOf(dinner, move))
        ask()
        compose.onNodeWithText("The move and everything after it").press()
        compose.onNodeWithText(partnerLine).assertIsDisplayed()
        compose.onNodeWithText("Reverse entries").assertIsEnabled().press()
        compose.waitUntil(5_000) { done.isNotEmpty() }
        assertEquals(listOf("reverse 1"), done)
    }

    @Test
    fun withNothingNewerThereIsNoChoice() {
        show(listOf(move))
        ask()
        compose.onNodeWithText("Just the move").assertDoesNotExist()
        compose.onNodeWithText("Take back the move").press()
        compose.waitForIdle()
        assertEquals(listOf("take back 1"), done)
    }

    @Test
    fun anOrdinaryEntryIsReversedAsBefore() {
        show(listOf(dinner, move))
        assertEquals(1, compose.onAllNodesWithContentDescription("Reverse this entry and the newer ones").fetchSemanticsNodes().size)
        compose.onNodeWithContentDescription("Reverse this entry and the newer ones").performClick()
        compose.onNodeWithText("Reverse this entry?").assertIsDisplayed()
        compose.onNodeWithText("Reverse entries").press()
        compose.waitForIdle()
        assertEquals(listOf("reverse 3"), done)
    }

    @Test
    fun theOtherPersonsLineStaysInSightAtDoubleType() {
        show(listOf(dinner, move), fontScale = 2f)
        ask()
        compose.onNodeWithText(partnerLine).assertIsDisplayed()
        compose.onNodeWithText("Take back the move").assertIsDisplayed()
    }
}
