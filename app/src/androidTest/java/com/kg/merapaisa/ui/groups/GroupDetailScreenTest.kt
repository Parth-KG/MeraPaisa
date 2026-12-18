package com.kg.merapaisa.ui.groups

import com.kg.merapaisa.data.MOVED_TO_LEDGER
import com.kg.merapaisa.data.ExpenseShare
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kg.merapaisa.data.Expense
import com.kg.merapaisa.data.Group
import com.kg.merapaisa.data.MemberBalance
import com.kg.merapaisa.data.Transfer
import com.kg.merapaisa.data.Person
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Balances and expenses share one LazyColumn, so they share one key space. Person ids and
 * expense ids both count from 1, so keying either on a bare id made Compose throw
 * "Key 1 was already used" the moment a group's first expense was added.
 */
@RunWith(AndroidJUnit4::class)
class GroupDetailScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val members = listOf(
        Person(id = 1, name = "Asha", currency = "INR"),
        Person(id = 2, name = "Bilal", currency = "INR")
    )

    @Test
    fun rendersWhenAnExpenseIdCollidesWithAPersonId() {
        compose.setContent {
            GroupDetailScreen(
                group = Group(id = 1, name = "Goa", currency = "INR"),
                members = members,
                expenses = listOf(
                    Expense(id = 1, groupId = 1, description = "Hotel", amountMinor = 500_00, paidByPersonId = 1),
                    Expense(id = 2, groupId = 1, description = "Cab", amountMinor = 200_00, paidByPersonId = 2)
                ),
                balances = listOf(MemberBalance(1, 250_00), MemberBalance(2, -250_00)),
                transfers = listOf(Transfer(fromPersonId = 2, toPersonId = 1, amountMinor = 250_00)),
                simplifyDebts = true,
                onBack = {},
                onAddExpense = {},
                onSettleUp = {},
                onDeleteExpense = {},
                onSimplifyChange = {}
            )
        }

        compose.onNodeWithText("Hotel").assertIsDisplayed()
        compose.onNodeWithText("Asha").assertIsDisplayed()
        // The settle-up plan is the headline of this screen since v2.4, not a buried sheet.
        compose.onNodeWithText("Who pays whom").assertIsDisplayed()
        compose.onNodeWithText("Bilal pays Asha").assertIsDisplayed()
    }

    @Test
    fun anEmptyGroupSaysSoRatherThanShowingNothing() {
        compose.setContent {
            GroupDetailScreen(
                group = Group(id = 1, name = "Goa", currency = "INR"),
                members = members,
                expenses = emptyList(),
                balances = listOf(MemberBalance(1, 0), MemberBalance(2, 0)),
                transfers = emptyList(),
                simplifyDebts = true,
                onBack = {},
                onAddExpense = {},
                onSettleUp = {},
                onDeleteExpense = {},
                onSimplifyChange = {}
            )
        }

        // Renamed with the screen: the glossary word for a zero balance is "even".
        compose.onNodeWithText("Everyone is even").assertIsDisplayed()
    }

    private fun showYou(balances: List<MemberBalance>, transfers: List<Transfer>) {
        compose.setContent {
            GroupDetailScreen(
                group = Group(id = 1, name = "Goa", currency = "INR", simplifyDebts = false),
                members = listOf(
                    Person(id = 1, name = "You", currency = "INR", isSelf = true),
                    Person(id = 2, name = "Asha", currency = "INR"),
                    Person(id = 3, name = "Ravi", currency = "INR")
                ),
                expenses = listOf(
                    Expense(id = 1, groupId = 1, description = "Stay", amountMinor = 200_00, paidByPersonId = 1),
                    Expense(id = 2, groupId = 1, description = "Fuel", amountMinor = 200_00, paidByPersonId = 3)
                ),
                balances = balances,
                transfers = transfers,
                simplifyDebts = false,
                onBack = {},
                onAddExpense = {},
                onSettleUp = {},
                onDeleteExpense = {},
                onSimplifyChange = {},
                onMoveToLedger = {}
            )
        }
    }

    @Test
    fun moveIsOfferedWhenSettleUpListsYouThoughYouAreEvenOverall() {
        // Audit run 6: Asha owes you 100 and you owe Ravi 100, so you are even overall, but Settle
        // up lists both payments, and the move takes what it lists (v3.7.1).
        showYou(
            balances = listOf(MemberBalance(1, 0), MemberBalance(2, -100_00), MemberBalance(3, 100_00)),
            transfers = listOf(Transfer(2, 1, 100_00), Transfer(1, 3, 100_00))
        )
        compose.onNodeWithText("Move to your ledger").assertExists()
    }

    @Test
    fun noMoveWhenSettleUpHasNothingOfYours() {
        showYou(
            balances = listOf(MemberBalance(1, 0), MemberBalance(2, -100_00), MemberBalance(3, 100_00)),
            transfers = listOf(Transfer(2, 3, 100_00))
        )
        compose.onNodeWithText("Move to your ledger").assertDoesNotExist()
    }

    private fun showPayments(members: List<Person>, expenses: List<Expense> = emptyList(), shares: List<ExpenseShare> = emptyList()) {
        compose.setContent {
            GroupDetailScreen(
                group = Group(id = 1, name = "Goa", currency = "INR"),
                members = members,
                expenses = expenses,
                shares = shares,
                balances = members.map { MemberBalance(it.id, 0) },
                transfers = emptyList(),
                simplifyDebts = true,
                onBack = {},
                onAddExpense = {},
                onSettleUp = {},
                onDeleteExpense = {},
                onSimplifyChange = {}
            )
        }
    }

    private val threeOfUs = listOf(
        Person(id = 1, name = "You", currency = "INR", isSelf = true),
        Person(id = 2, name = "Asha", currency = "INR"),
        Person(id = 3, name = "Ravi", currency = "INR")
    )

    @Test
    fun aPaymentNamesWhoPaidAndWhoGotIt() {
        fun payment(id: Long, from: Long, description: String = "Settlement") = Expense(
            id = id, groupId = 1, description = description, amountMinor = 100_00, paidByPersonId = from, isSettlement = true
        )
        showPayments(
            threeOfUs,
            // Written as every version has written them, so old payments read the same way.
            expenses = listOf(payment(1, 3), payment(2, 1), payment(3, 2), payment(4, 2, MOVED_TO_LEDGER), payment(5, 3)),
            shares = listOf(
                ExpenseShare(1, 2, 100_00), ExpenseShare(2, 2, 100_00), ExpenseShare(3, 1, 100_00), ExpenseShare(4, 1, 100_00)
            )
        )
        val list = compose.onNode(androidx.compose.ui.test.hasScrollToNodeAction())
        listOf("Ravi paid Asha", "You paid Asha", "Asha paid you", "Moved to your ledger", "Ravi paid someone").forEach {
            list.performScrollToNode(androidx.compose.ui.test.hasText(it))
            compose.onNodeWithText(it).assertExists()
        }
    }

    /** Cut short, a payment would lose who got the money, which is what its row is for. */
    @Test
    fun longNamesInAPaymentWrapAndAreNeverCut() {
        val long = listOf(
            Person(id = 1, name = "You", currency = "INR", isSelf = true),
            Person(id = 2, name = "Chaitanya Venkataraman", currency = "INR"),
            Person(id = 3, name = "Anantharaman Subramaniam", currency = "INR")
        )
        showPayments(
            long,
            expenses = listOf(Expense(
                id = 1, groupId = 1, description = "Settlement", amountMinor = 12_34_567_50, paidByPersonId = 2, isSettlement = true
            )),
            shares = listOf(ExpenseShare(1, 3, 12_34_567_50))
        )
        val row = "Chaitanya Venkataraman paid Anantharaman Subramaniam"
        compose.onNode(androidx.compose.ui.test.hasScrollToNodeAction())
            .performScrollToNode(androidx.compose.ui.test.hasText(row))
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        compose.onNodeWithText(row, useUnmergedTree = true).fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(layouts)
        val layout = layouts.single()
        assertFalse("no line may end in an ellipsis", (0 until layout.lineCount).any { layout.isLineEllipsized(it) })
        assertFalse(layout.didOverflowHeight)
    }

    @Test
    fun settleUpOpensInAnEvenGroupButNotInOneWithOnlyYou() {
        val members = androidx.compose.runtime.mutableStateOf(threeOfUs)
        compose.setContent {
            GroupDetailScreen(
                group = Group(id = 1, name = "Goa", currency = "INR"),
                members = members.value,
                expenses = emptyList(),
                balances = members.value.map { MemberBalance(it.id, 0) },
                transfers = emptyList(),
                simplifyDebts = true,
                onBack = {}, onAddExpense = {}, onSettleUp = {}, onDeleteExpense = {}, onSimplifyChange = {}
            )
        }
        compose.onNodeWithText("Settle up").assertIsEnabled()
        members.value = threeOfUs.take(1)
        compose.waitForIdle()
        compose.onNodeWithText("Settle up").assertIsNotEnabled()
    }
}
