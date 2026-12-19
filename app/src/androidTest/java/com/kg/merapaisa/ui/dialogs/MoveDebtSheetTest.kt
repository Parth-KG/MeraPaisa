package com.kg.merapaisa.ui.dialogs

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kg.merapaisa.LocalAppTheme
import com.kg.merapaisa.data.Person
import com.kg.merapaisa.data.PersonWithBalance
import com.kg.merapaisa.themes
import com.kg.merapaisa.ui.MoveDebtFlowState
import com.kg.merapaisa.ui.theme.MeraPaisaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The line above the buttons says where both people end up, whatever the amount (v3.9.0). */
@RunWith(AndroidJUnit4::class)
class MoveDebtSheetTest {

    @get:Rule
    val compose = createComposeRule()

    private fun person(id: Long, name: String, balanceMinor: Long, currency: String = "INR") =
        PersonWithBalance(Person(id = id, name = name, currency = currency), balanceMinor)

    // Enough people that the list runs past the foot: the line has to be on screen all the same.
    private val people = listOf(person(1, "Rondu", 624_00), person(2, "Sasti", 0), person(3, "Diego", 50_00, "USD")) +
        (4L..20L).map { person(it, "Person $it", it * 100_00) }

    private var state by mutableStateOf(MoveDebtFlowState(1, "Rondu", "INR", 624_00))
    private var connected by mutableStateOf(emptySet<Long>())
    private var retries = 0
    private var confirmed = 0

    private fun show() {
        val theme = themes.first()
        compose.setContent {
            MeraPaisaTheme(theme) {
                CompositionLocalProvider(LocalAppTheme provides theme) {
                    MoveDebtDialog(
                        state = state, people = people,
                        onKey = {}, onTargetChange = {}, onNoteChange = {},
                        onConfirm = { confirmed++ }, onDismiss = {}, onRetryRate = { retries++ },
                        connected = connected, onSaysChange = { id, words -> state = state.copy(says = state.says + (id to words)) }
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun becomes(next: MoveDebtFlowState) {
        state = next
        compose.waitForIdle()
    }

    @Test
    fun theLineFollowsTheAmountPastTheDebt() {
        show()
        compose.onNodeWithText("Move the debt").assertIsNotEnabled()
        becomes(state.copy(amount = "100").picking(2, "INR"))
        compose.onNodeWithText("Rondu will then owe you ₹524. Sasti will then owe you ₹100.").assertIsDisplayed()
        becomes(state.copy(amount = "1000"))
        compose.onNodeWithText("You'll then owe Rondu ₹376. Sasti will then owe you ₹1,000.").assertIsDisplayed()
        compose.onNodeWithText("Move the debt").assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, confirmed)
    }

    @Test
    fun someoneInDollarsWaitsForTheRate() {
        show()
        becomes(state.copy(amount = "1000").picking(3, "USD"))
        compose.onNodeWithText("Getting today's rate").assertIsDisplayed()
        compose.onNodeWithText("Move the debt").assertIsNotEnabled()
        becomes(state.withRate("USD", 0.0117))
        compose.onNodeWithText("You'll then owe Rondu ₹376. Diego will then owe you $61.70.").assertIsDisplayed()
        compose.onNodeWithText("Move the debt").assertIsEnabled()
    }

    @Test
    fun whoeverIsConnectedGetsABoxWithWhatTheyWillRead() {
        show()
        becomes(state.copy(amount = "100", note = "Sasti covered it").picking(2, "INR", "Sasti"))
        compose.onNodeWithText("Sasti will see").assertDoesNotExist()
        connected = setOf(2L)
        compose.waitForIdle()
        compose.onNodeWithText("Rondu will see").assertDoesNotExist()
        compose.onNodeWithText("See what Sasti will read").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.onNodeWithText("Sasti will see").assertIsDisplayed()
        compose.onNodeWithText("See what Sasti will read").assertDoesNotExist()
        compose.onNodeWithText("Moved from Rondu: Sasti covered it").performTextReplacement("For the cab")
        compose.waitForIdle()
        assertEquals(mapOf(2L to "For the cab"), state.told(connected))
        compose.onNodeWithText("For the cab").assertExists()
    }

    @Test
    fun noRateHoldsTheMoveAndOffersToTryAgain() {
        show()
        becomes(state.copy(amount = "1000").picking(3, "USD").withRate("USD", null))
        compose.onNodeWithText(
            "Couldn't get today's INR to USD rate, so this can't move yet. Try again once you're online."
        ).assertIsDisplayed()
        compose.onNodeWithText("Move the debt").assertIsNotEnabled()
        compose.onNodeWithText("Try again").assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, retries)
    }
}
