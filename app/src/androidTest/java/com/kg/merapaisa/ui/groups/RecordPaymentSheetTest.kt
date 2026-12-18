package com.kg.merapaisa.ui.groups

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kg.merapaisa.LocalAppTheme
import com.kg.merapaisa.data.MemberBalance
import com.kg.merapaisa.data.Person
import com.kg.merapaisa.data.Transfer
import com.kg.merapaisa.themes
import com.kg.merapaisa.ui.theme.MeraPaisaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Recording part of a payment, more than it, or one Settle up never listed (v3.9.0). */
@RunWith(AndroidJUnit4::class)
class RecordPaymentSheetTest {

    @get:Rule
    val compose = createComposeRule()

    private val you = Person(id = 1, name = "You", isSelf = true)
    private val asha = Person(id = 2, name = "Asha")
    private val bilal = Person(id = 3, name = "Bilal")
    private val recorded = mutableListOf<Transfer>()

    private fun show(
        members: List<Person> = listOf(you, asha, bilal),
        balances: List<MemberBalance> = listOf(MemberBalance(1, -200_00), MemberBalance(2, 500_00), MemberBalance(3, -300_00)),
        transfers: List<Transfer> = listOf(Transfer(3, 2, 300_00), Transfer(1, 2, 200_00))
    ) {
        val theme = themes.first()
        compose.setContent {
            MeraPaisaTheme(theme) {
                CompositionLocalProvider(LocalAppTheme provides theme) {
                    SettleUpSheet(transfers, members, balances, "INR", onRecord = { recorded += it }, onDismiss = {})
                }
            }
        }
        compose.waitForIdle()
    }

    // After typing, the keyboard can take a real touch, so buttons are pressed directly.
    private fun SemanticsNodeInteraction.press() {
        performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    private fun openFirstLine() = compose.onAllNodes(hasText("Record payment") and hasClickAction())[0].press()

    /** The sheet's own button: the last one, as Settle up's lines stay composed behind it. */
    private fun save() = compose.onAllNodes(hasText("Record payment") and hasClickAction())
        .let { it[it.fetchSemanticsNodes().lastIndex] }

    private fun type(text: String) {
        compose.onNode(hasSetTextAction()).performTextReplacement(text)
        compose.waitForIdle()
    }

    private fun member(name: String, list: Int) = compose.onAllNodes(hasText(name) and isSelectable())[list]

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
    }

    @Test
    fun aLineOpensWithItsAmountAndRecordsItWhole() {
        show()
        openFirstLine()
        compose.onNodeWithText("Bilal pays Asha. Change the amount if it was less or more.").assertExists()
        compose.onNodeWithText("Bilal will then be even. Asha will then be owed ₹200.").assertExists()
        compose.onNodeWithText("Who paid").assertDoesNotExist()
        save().press()
        settle()
        assertEquals(listOf(Transfer(3, 2, 300_00)), recorded)
    }

    @Test
    fun lessOrMoreCanBeRecordedAndTheLineFollows() {
        show()
        openFirstLine()
        type("120.50")
        compose.onNodeWithText("Bilal will then owe ₹179.50. Asha will then be owed ₹379.50.").assertExists()
        type("350")
        compose.onNodeWithText("Bilal will then be owed ₹50. Asha will then be owed ₹150.").assertExists()
        save().press()
        settle()
        assertEquals(listOf(Transfer(3, 2, 350_00)), recorded)
    }

    @Test
    fun anAmountOfNothingCannotBeRecorded() {
        show()
        openFirstLine()
        type("0")
        save().assertIsNotEnabled()
        type("")
        save().assertIsNotEnabled()
        type("1")
        save().assertIsEnabled()
    }

    @Test
    fun anotherPaymentIsBetweenAnyTwoDifferentMembers() {
        show()
        compose.onNodeWithText("Record another payment").press()
        type("40")
        save().assertIsNotEnabled()
        member("You", list = 0).performScrollTo().press()
        save().assertIsNotEnabled()
        // Whoever paid isn't offered as the one who got it.
        assertEquals(1, compose.onAllNodes(hasText("You") and isSelectable()).fetchSemanticsNodes().size)
        member("Bilal", list = 1).performScrollTo().press()
        compose.onNodeWithText("You'll then owe ₹160. Bilal will then owe ₹340.").assertExists()
        // Changing who paid to the one who got it clears the second choice rather than keeping both.
        member("Bilal", list = 0).performScrollTo().press()
        save().assertIsNotEnabled()
        member("You", list = 1).performScrollTo().press()
        save().press()
        settle()
        assertEquals(listOf(Transfer(3, 1, 40_00)), recorded)
    }

    @Test
    fun withTwoMembersNamingOneNamesTheOther() {
        show(listOf(you, asha), listOf(MemberBalance(1, 0), MemberBalance(2, 0)), emptyList())
        compose.onNodeWithText("Everyone is even, so there is nothing to pay.").assertExists()
        compose.onNodeWithText("Record another payment").press()
        type("300")
        member("Asha", list = 0).performScrollTo().press()
        compose.onAllNodes(hasText("You") and isSelectable())[1].assertIsSelected()
        compose.onNodeWithText("Asha will then be owed ₹300. You'll then owe ₹300.").assertExists()
        save().press()
        settle()
        assertEquals(listOf(Transfer(2, 1, 300_00)), recorded)
    }

    @Test
    fun twoQuickTapsRecordOnePayment() {
        show()
        openFirstLine()
        compose.mainClock.autoAdvance = false
        val button = save()
        button.performSemanticsAction(SemanticsActions.OnClick)
        button.performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.autoAdvance = true
        settle()
        assertEquals(1, recorded.size)
    }

    @Test
    fun notRecordingWritesNothing() {
        show()
        openFirstLine()
        compose.onNodeWithText("Don't record").press()
        settle()
        assertEquals(emptyList<Transfer>(), recorded)
        compose.onNodeWithText("Record another payment").assertExists()
    }
}
