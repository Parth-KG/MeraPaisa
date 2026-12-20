package com.kg.merapaisa.ui.dialogs

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kg.merapaisa.LocalAppTheme
import com.kg.merapaisa.data.Person
import com.kg.merapaisa.data.PersonWithBalance
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.sync.rules.Refusal
import com.kg.merapaisa.themes
import com.kg.merapaisa.ui.connect.HistoryLine
import com.kg.merapaisa.ui.connect.HistoryNotice
import com.kg.merapaisa.ui.connect.LineAction
import com.kg.merapaisa.ui.connect.NoticeStep
import com.kg.merapaisa.ui.connect.SharedHistory
import com.kg.merapaisa.ui.connect.Step
import com.kg.merapaisa.ui.theme.MeraPaisaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** What can be tapped in the history of someone connected, and what each tap asks for. */
@RunWith(AndroidJUnit4::class)
class SharedHistoryTest {

    @get:Rule
    val compose = createComposeRule()

    private val asha = PersonWithBalance(Person(id = 1, name = "Asha", currency = "INR"), 500_00)
    private fun entry(id: Int, note: String, amount: Long = 200_00) = Transaction(id = id, personId = 1, amountMinor = amount, note = note, uid = "uid-$id")

    private val taken = ArrayList<LineAction>()
    private val fixed = ArrayList<Pair<String, Transaction>>()
    private val refused = ArrayList<Refusal>()
    private val answered = ArrayList<Pair<HistoryNotice, NoticeStep>>()

    private fun show(vararg lines: HistoryLine, notices: List<HistoryNotice> = emptyList()) {
        val theme = themes.first()
        compose.setContent {
            MeraPaisaTheme(theme) {
                CompositionLocalProvider(LocalAppTheme provides theme) {
                    EntryHistoryContent(
                        person = asha, entries = lines.filter { it.counts }.map { it.entry }, shared = SharedHistory(lines.toList(), notices),
                        onBack = {}, onEdit = {}, onDelete = {}, onReverse = {}, onClear = {},
                        onStep = { taken += it }, onFix = { uid, to -> fixed += uid to to }, onRefused = { refused += it }, onNotice = { notice, step -> answered += notice to step }
                    )
                }
            }
        }
    }

    private fun waitFor(matcher: SemanticsMatcher) =
        compose.waitUntil(5_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    private val disputeIt = LineAction(Step.Dispute, "uid-1", "Dispute this entry")
    private val theirs = HistoryLine(entry(1, "Dinner"), byThem = true, both = true, disputes = listOf(disputeIt))

    @Test
    fun anEntryOfTheirsIsDisputedFromItsMenu() {
        show(theirs)
        compose.onNodeWithText("Dinner").performTouchInput { longClick() }
        compose.onNodeWithText("Dispute this entry").performClick()
        compose.runOnIdle { assertEquals(listOf(disputeIt), taken) }
    }

    @Test
    fun andFromTheSheetThatATapOpens() {
        show(theirs)
        compose.onNodeWithText("Dinner").performClick()
        waitFor(hasText("Edit entry"))
        compose.onNodeWithText("Dispute this entry").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { taken.isNotEmpty() }
        assertEquals(listOf(disputeIt), taken)
    }

    private val withdraw = LineAction(Step.Withdraw, "uid-2", "Withdraw")
    private val fix = LineAction(Step.Fix, "uid-2", "Fix it")
    private val disputed = entry(2, "Cab").let {
        HistoryLine(it, counts = false, status = "Asha disputes this, so it doesn't count.", disputed = true, both = true, actions = listOf(fix, withdraw), toFix = it)
    }

    @Test
    fun aDisputedEntryHasNothingToEditOrReverseAndIsWithdrawnOnlyOnceAsked() {
        show(disputed)
        compose.onNodeWithText("0 entries, 1 disputed").assertExists()
        compose.onNodeWithContentDescription("Reverse this entry and the newer ones").assertDoesNotExist()
        compose.onNode(SemanticsMatcher("the entry's own line") { node ->
            node.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription) { null }.orEmpty().any { it.startsWith("Cab, ") && it.endsWith("doesn't count") }
        }).assertHasNoClickAction()
        compose.onNodeWithText("Withdraw").performClick()
        compose.onNodeWithText("Withdraw this entry?").assertExists()
        compose.onNodeWithText("Keep it").performClick()
        compose.runOnIdle { assertTrue(taken.isEmpty()) }
        compose.onNodeWithText("Withdraw").performClick()
        compose.onNode(hasText("Withdraw") and SemanticsMatcher("in the dialog") { node -> node.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription) { null } == null }).performClick()
        compose.runOnIdle { assertEquals(listOf(withdraw), taken) }
    }

    @Test
    fun fixingItSendsWhatWasTypedAndDeletesNothing() {
        show(disputed)
        compose.onNodeWithText("Fix it").performClick()
        waitFor(hasText("Fix this entry"))
        compose.onNodeWithText("It counts once Asha accepts it.").assertExists()
        compose.onNodeWithText("Delete this entry").assertDoesNotExist()
        compose.onNode(hasText("200") and hasSetTextAction()).performTextReplacement("150")
        compose.onNodeWithText("Send the fix").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { fixed.isNotEmpty() }
        assertEquals("uid-2" to 150_00L, fixed.single().let { it.first to it.second.amountMinor })
    }

    @Test
    fun whatCannotChangeSaysSoBeforeAnythingIsTyped() {
        show(HistoryLine(entry(3, "Parking"), status = "You dispute this, so it doesn't count.", stays = Refusal.Disputed))
        compose.onNodeWithText("Parking").performClick()
        compose.runOnIdle { assertEquals(listOf(Refusal.Disputed), refused) }
        compose.onNodeWithText("Edit entry").assertDoesNotExist()
    }

    @Test
    fun halfOfTheirMoveOffersOnlyYourNote() {
        show(HistoryLine(entry(4, "Moved from Jo"), byThem = true, both = true, stays = Refusal.HalfOfMove))
        compose.onNodeWithText("Moved from Jo").performClick()
        waitFor(hasText("Edit entry"))
        compose.onNodeWithText("Amount in ₹").assertDoesNotExist()
        compose.onNodeWithText("Delete this entry").assertDoesNotExist()
        compose.onNode(hasText("Moved from Jo") and hasSetTextAction()).assertExists()
    }

    @Test
    fun whatComparingDidStandsAboveTheDaysUntilItIsRead() {
        val notice = HistoryNotice(listOf("3 entries that only Asha had now count on both phones."), listOf(NoticeStep.ComparedRead))
        show(theirs, notices = listOf(notice))
        compose.onNodeWithText("3 entries that only Asha had now count on both phones.").assertExists()
        compose.onNodeWithText("Got it").performClick()
        compose.runOnIdle { assertEquals(listOf(notice to NoticeStep.ComparedRead), answered) }
    }

    @Test
    fun aConnectionThatIsOverCanBeMadeAgainOrRead() {
        val notice = HistoryNotice(listOf("The connection with Asha has ended."), listOf(NoticeStep.ConnectAgain, NoticeStep.EndRead))
        show(theirs, notices = listOf(notice))
        compose.onNodeWithText("Connect again").performClick()
        compose.onNodeWithText("Got it").performClick()
        compose.runOnIdle { assertEquals(listOf(notice to NoticeStep.ConnectAgain, notice to NoticeStep.EndRead), answered) }
    }
}
