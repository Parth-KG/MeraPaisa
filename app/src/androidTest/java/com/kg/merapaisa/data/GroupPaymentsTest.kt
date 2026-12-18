package com.kg.merapaisa.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kg.merapaisa.repository.GroupRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Any payment between two members, in the plan or not, part or over (v3.9.0). */
@RunWith(AndroidJUnit4::class)
class GroupPaymentsTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: GroupRepository
    private var me = 0L
    private var asha = 0L
    private var bilal = 0L
    private var group = 0L

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java).build()
        repo = GroupRepository(db.groupDao(), db.personDao())
        asha = db.personDao().insertPerson(Person(name = "Asha", currency = "INR"))
        bilal = db.personDao().insertPerson(Person(name = "Bilal", currency = "INR"))
        group = repo.createGroup("Goa", "INR", listOf(asha, bilal))
        me = repo.self().id
        // Asha is owed 600: 300 by you, 300 by Bilal.
        repo.addExpense(group, "Hotel", 900_00, asha, listOf(me, asha, bilal))
    }

    @After
    fun tearDown() = db.close()

    private suspend fun detail() = repo.groupDetail(group).first()
    private suspend fun positions() = detail().balances.associate { it.personId to it.amountMinor }
    private suspend fun plan(simplify: Boolean): Set<Transfer> {
        repo.setSimplifyDebts(group, simplify)
        return detail().transfers.toSet()
    }

    @Test
    fun aPartPaymentLeavesTheRestInBothPlans() = runBlocking {
        repo.recordTransfer(group, bilal, asha, 100_00)
        assertEquals(mapOf(me to -300_00L, asha to 500_00L, bilal to -200_00L), positions())
        val left = setOf(Transfer(me, asha, 300_00), Transfer(bilal, asha, 200_00))
        assertEquals(left, plan(simplify = true))
        assertEquals(left, plan(simplify = false))
    }

    @Test
    fun thePartsAddUpToTheWhole() = runBlocking {
        repo.recordTransfer(group, bilal, asha, 100_00)
        repo.recordTransfer(group, bilal, asha, 100_00)
        repo.recordTransfer(group, bilal, asha, 100_00)
        assertEquals(0L, positions()[bilal])
        assertEquals(setOf(Transfer(me, asha, 300_00)), plan(simplify = true))
    }

    @Test
    fun payingMoreThanIsOwedRunsTheOtherWay() = runBlocking {
        repo.recordTransfer(group, bilal, asha, 350_00)
        assertEquals(mapOf(me to -300_00L, asha to 250_00L, bilal to 50_00L), positions())
        assertTrue(Transfer(asha, bilal, 50_00) in plan(simplify = false))
        assertEquals(setOf(Transfer(me, asha, 250_00), Transfer(me, bilal, 50_00)), plan(simplify = true))
    }

    @Test
    fun aPaymentThePlanNeverHadCounts() = runBlocking {
        repo.recordTransfer(group, me, bilal, 40_00)
        assertEquals(mapOf(me to -260_00L, asha to 600_00L, bilal to -340_00L), positions())
        assertTrue(Transfer(bilal, me, 40_00) in plan(simplify = false))
    }

    @Test
    fun anEvenGroupTakesAPayment() = runBlocking {
        val flat = repo.createGroup("Flat", "INR", listOf(asha, bilal))
        repo.recordTransfer(flat, bilal, asha, 300_00)
        val after = repo.groupDetail(flat).first()
        assertEquals(listOf(Transfer(asha, bilal, 300_00)), after.transfers)
        assertEquals(0L, after.balances.sumOf { it.amountMinor })
    }

    @Test
    fun itIsStoredAsAPayment() = runBlocking {
        repo.recordTransfer(group, bilal, asha, 70_00)
        val row = detail().settlements.single()
        assertEquals(bilal, row.paidByPersonId)
        assertEquals("Settlement", row.description)
        assertEquals(listOf(ExpenseShare(row.id, asha, 70_00)), detail().shares.filter { it.expenseId == row.id })
    }

    @Test
    fun whatCouldNotBeAPaymentWritesNothing() = runBlocking {
        val stranger = db.personDao().insertPerson(Person(name = "Dev", currency = "INR"))
        val before = detail()
        repo.recordTransfer(group, bilal, asha, 0)
        repo.recordTransfer(group, bilal, asha, -50_00)
        repo.recordTransfer(group, bilal, bilal, 50_00)
        repo.recordTransfer(group, stranger, asha, 50_00)
        repo.recordTransfer(group, asha, stranger, 50_00)
        assertEquals(before.expenses, detail().expenses)
        assertEquals(before.balances, detail().balances)
    }
}
