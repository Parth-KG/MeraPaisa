package com.kg.merapaisa.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** One member's share of a group, as stored. Summed into balances by [groupBalances]. */
data class PersonAmount(val personId: Long, val amountMinor: Long)

/** A group as the list screen needs it: who is in it, and where you stand. */
data class GroupSummary(
    @androidx.room.Embedded val group: Group,
    val memberCount: Int,
    /** Your own net position: what you fronted, less your share. Positive means you are owed. */
    val yourBalanceMinor: Long
)

@Dao
interface GroupDao {

    @Query("SELECT * FROM expense_groups WHERE archived = 0 ORDER BY createdAt DESC")
    fun getGroups(): Flow<List<Group>>

    /**
     * Every live group with your position in it, computed rather than stored: what you paid
     * into the group, less what you were assigned.
     */
    @Query(
        """
        SELECT expense_groups.*,
            (SELECT COUNT(*) FROM group_members WHERE group_members.groupId = expense_groups.id) AS memberCount,
            COALESCE((SELECT SUM(e.amountMinor) FROM expenses e
                      WHERE e.groupId = expense_groups.id AND e.paidByPersonId = :selfId), 0)
            - COALESCE((SELECT SUM(s.shareMinor) FROM expense_shares s
                        JOIN expenses e2 ON e2.id = s.expenseId
                        WHERE e2.groupId = expense_groups.id AND s.personId = :selfId), 0) AS yourBalanceMinor
        FROM expense_groups
        WHERE archived = 0
        ORDER BY createdAt DESC
        """
    )
    fun getGroupSummaries(selfId: Long): Flow<List<GroupSummary>>

    /**
     * Every archived group with your position in it (v3.7.0), for the
     * Groups tab's Archived section. The same figures as the live list, computed rather than stored: what you paid
     * into the group, less what you were assigned.
     */
    @Query(
        """
        SELECT expense_groups.*,
            (SELECT COUNT(*) FROM group_members WHERE group_members.groupId = expense_groups.id) AS memberCount,
            COALESCE((SELECT SUM(e.amountMinor) FROM expenses e
                      WHERE e.groupId = expense_groups.id AND e.paidByPersonId = :selfId), 0)
            - COALESCE((SELECT SUM(s.shareMinor) FROM expense_shares s
                        JOIN expenses e2 ON e2.id = s.expenseId
                        WHERE e2.groupId = expense_groups.id AND s.personId = :selfId), 0) AS yourBalanceMinor
        FROM expense_groups
        WHERE archived = 1
        ORDER BY createdAt DESC
        """
    )
    fun getArchivedGroupSummaries(selfId: Long): Flow<List<GroupSummary>>

    /** Archives a group or brings it back (v3.7.0). Nothing in it changes. */
    @Query("UPDATE expense_groups SET archived = :archived WHERE id = :groupId")
    suspend fun setArchived(groupId: Long, archived: Boolean)

    @Query("SELECT * FROM expense_groups WHERE id = :groupId")
    fun getGroup(groupId: Long): Flow<Group?>

    /**
     * Flips how this group's settle-up plan is worked out.
     *
     * Writes one column and nothing else. Switching between simplified and unsimplified changes
     * what the plan *says*, not what happened, so it leaves no trace in the expense list, and must
     * not, or the log would fill with entries recording that somebody changed their mind about a
     * view.
     */
    @Query("UPDATE expense_groups SET simplifyDebts = :simplify WHERE id = :groupId")
    suspend fun setSimplifyDebts(groupId: Long, simplify: Boolean)

    @Insert
    suspend fun insertGroup(group: Group): Long

    @Update
    suspend fun updateGroup(group: Group)

    @Query("DELETE FROM expense_groups WHERE id = :groupId")
    suspend fun deleteGroup(groupId: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addMembers(members: List<GroupMember>)

    @Query("DELETE FROM group_members WHERE groupId = :groupId AND personId = :personId")
    suspend fun removeMember(groupId: Long, personId: Long)

    @Query(
        """
        SELECT persons.* FROM persons
        JOIN group_members ON group_members.personId = persons.id
        WHERE group_members.groupId = :groupId
        ORDER BY persons.isSelf DESC, persons.name COLLATE NOCASE ASC
        """
    )
    fun getMembers(groupId: Long): Flow<List<Person>>

    @Query("SELECT personId FROM group_members WHERE groupId = :groupId")
    suspend fun getMemberIds(groupId: Long): List<Long>

    /** Rows in this group a member paid: expenses and payments both. */
    @Query("SELECT COUNT(*) FROM expenses WHERE groupId = :groupId AND paidByPersonId = :personId")
    suspend fun paidCountInGroup(groupId: Long, personId: Long): Int

    /** Shares this member holds in this group's expenses and payments. */
    @Query(
        "SELECT COUNT(*) FROM expense_shares s JOIN expenses e ON e.id = s.expenseId " +
            "WHERE e.groupId = :groupId AND s.personId = :personId"
    )
    suspend fun shareCountInGroup(groupId: Long, personId: Long): Int

    /**
     * Takes someone out of a group only if nothing in it involves them (v3.7.0): they paid no
     * expense or payment and hold no share. Checked here, inside the write, so a sheet opened
     * before an expense was added cannot remove someone that expense now names. False if refused.
     */
    @androidx.room.Transaction
    suspend fun removeMemberIfUninvolved(groupId: Long, personId: Long): Boolean {
        if (paidCountInGroup(groupId, personId) > 0 || shareCountInGroup(groupId, personId) > 0) return false
        removeMember(groupId, personId)
        return true
    }

    /** Every share in the group, so balances can be derived without a query per expense. */
    @Query(
        """
        SELECT expense_shares.* FROM expense_shares
        JOIN expenses ON expenses.id = expense_shares.expenseId
        WHERE expenses.groupId = :groupId
        """
    )
    fun getSharesForGroup(groupId: Long): Flow<List<ExpenseShare>>

    @Query("SELECT * FROM expenses WHERE groupId = :groupId ORDER BY timestamp DESC")
    fun getExpenses(groupId: Long): Flow<List<Expense>>

    @Insert
    suspend fun insertExpense(expense: Expense): Long

    @Insert
    suspend fun insertShares(shares: List<ExpenseShare>)

    @Query("DELETE FROM expenses WHERE id = :expenseId")
    suspend fun deleteExpense(expenseId: Long)

    /**
     * How many group expenses this person fronted. Deleting them cascades those expenses away,
     * which moves every other member's position, so the confirmation has to say so.
     */
    @Query("SELECT COUNT(*) FROM expenses WHERE paidByPersonId = :personId")
    fun expenseCountPaidBy(personId: Long): Flow<Int>

    /** Every group, archived ones too. */
    @Query("SELECT COUNT(*) FROM expense_groups")
    suspend fun countGroups(): Int

    /**
     * Expenses this person has a share of but did not pay for.
     *
     * Deleting them hands those shares to whoever fronted the money (see
     * [PersonDao.reassignGroupSharesToPayer]), so the payer ends up absorbing what can no longer be
     * collected. That changes what somebody else is owed, which belongs in the sentence asking for
     * confirmation just as much as the expenses being removed outright do.
     */
    @Query(
        """
        SELECT COUNT(*) FROM expense_shares
        JOIN expenses ON expenses.id = expense_shares.expenseId
        WHERE expense_shares.personId = :personId
          AND expenses.paidByPersonId != :personId
          AND expense_shares.shareMinor != 0
        """
    )
    fun expenseCountSharedBy(personId: Long): Flow<Int>

    /** What each member has fronted for the group. */
    @Query(
        """
        SELECT paidByPersonId AS personId, COALESCE(SUM(amountMinor), 0) AS amountMinor
        FROM expenses WHERE groupId = :groupId GROUP BY paidByPersonId
        """
    )
    suspend fun paidByMember(groupId: Long): List<PersonAmount>

    /** What each member has been assigned to cover. */
    @Query(
        """
        SELECT expense_shares.personId AS personId, COALESCE(SUM(expense_shares.shareMinor), 0) AS amountMinor
        FROM expense_shares
        JOIN expenses ON expenses.id = expense_shares.expenseId
        WHERE expenses.groupId = :groupId
        GROUP BY expense_shares.personId
        """
    )
    suspend fun owedByMember(groupId: Long): List<PersonAmount>

    /**
     * Records an expense and its shares together. A half-written expense would stop the
     * group's balances netting to zero, and settle-up would produce nonsense.
     */
    @androidx.room.Transaction
    suspend fun recordExpense(expense: Expense, sharesByPerson: Map<Long, Long>) {
        val id = insertExpense(expense)
        insertShares(sharesByPerson.map { (personId, share) ->
            ExpenseShare(expenseId = id, personId = personId, shareMinor = share)
        })
    }

    /**
     * Records a payment between two members, or nothing: false when the amount is not above zero,
     * when it is one person twice, or when either is not in the group. The group's balances only
     * list members, so a payment naming anyone else would leave them adding up to something
     * other than zero.
     */
    @androidx.room.Transaction
    suspend fun recordPayment(payment: Expense, toPersonId: Long): Boolean {
        if (payment.amountMinor <= 0L || payment.paidByPersonId == toPersonId) return false
        if (!memberIdsNow(payment.groupId).containsAll(listOf(payment.paidByPersonId, toPersonId))) return false
        recordExpense(payment, mapOf(toPersonId to payment.amountMinor))
        return true
    }

    @androidx.room.Update
    suspend fun updateExpenseRow(expense: Expense)

    @Query("DELETE FROM expense_shares WHERE expenseId = :expenseId")
    suspend fun deleteSharesFor(expenseId: Long)

    /** One member's share of one expense, for a Merge giving a share back to someone restored. */
    @Query("DELETE FROM expense_shares WHERE expenseId = :expenseId AND personId = :personId")
    suspend fun deleteShare(expenseId: Long, personId: Long)

    @Query("SELECT * FROM expenses WHERE id = :expenseId")
    suspend fun expenseNow(expenseId: Long): Expense?

    /**
     * Rewrites an expense and its shares together (v3.7.0), for the same reason [recordExpense]
     * writes them together: half an edit would stop the group's balances netting to zero. The date
     * and the settlement flag stay as they were. False if the expense has gone meanwhile.
     */
    @androidx.room.Transaction
    suspend fun updateExpense(
        expenseId: Long,
        description: String,
        amountMinor: Long,
        paidByPersonId: Long,
        sharesByPerson: Map<Long, Long>
    ): Boolean {
        val old = expenseNow(expenseId) ?: return false
        updateExpenseRow(old.copy(description = description, amountMinor = amountMinor, paidByPersonId = paidByPersonId))
        deleteSharesFor(expenseId)
        insertShares(sharesByPerson.map { (personId, share) ->
            ExpenseShare(expenseId = expenseId, personId = personId, shareMinor = share)
        })
        return true
    }

    // --- Moving your part of a group to your ledger (v3.7.0) ---

    @Query("SELECT * FROM expenses WHERE groupId = :groupId")
    suspend fun expensesNow(groupId: Long): List<Expense>

    @Query(
        "SELECT s.* FROM expense_shares s JOIN expenses e ON e.id = s.expenseId WHERE e.groupId = :groupId"
    )
    suspend fun sharesNow(groupId: Long): List<ExpenseShare>

    @Query("SELECT personId FROM group_members WHERE groupId = :groupId")
    suspend fun memberIdsNow(groupId: Long): List<Long>

    @Query("SELECT currency FROM expense_groups WHERE id = :groupId")
    suspend fun currencyNow(groupId: Long): String?

    @Query("SELECT simplifyDebts FROM expense_groups WHERE id = :groupId")
    suspend fun simplifyNow(groupId: Long): Boolean?

    @Insert
    suspend fun insertLedgerEntries(entries: List<Transaction>)

    @Query("DELETE FROM expenses WHERE id IN (:expenseIds)")
    suspend fun deleteExpenses(expenseIds: List<Long>)

    @Query("SELECT COUNT(*) FROM expenses WHERE uid = :uid")
    suspend fun countExpenses(uid: String): Int

    @Query("DELETE FROM expenses WHERE uid = :uid")
    suspend fun deleteExpenseByUid(uid: String)

    @Query("DELETE FROM transactions WHERE uid IN (:uids)")
    suspend fun deleteLedgerEntries(uids: List<String>)

    /**
     * Moves your part of a group to your ledger: for each pair, a payment row in the group that
     * cancels it and an entry in that person's ledger, all in one transaction, so neither side can
     * exist without the other.
     *
     * The lines are worked out again here, from Settle up's plan as it stands ([moveLinesFor]), and
     * must still be the ones the confirm sheet showed; if the group or its switch changed meanwhile,
     * nothing is written and null comes back, so a stale sheet can never move a figure that is no
     * longer true.
     */
    @androidx.room.Transaction
    suspend fun moveToLedger(
        groupId: Long,
        selfId: Long,
        lines: List<MoveLine>,
        note: String,
        now: Long
    ): MoveReceipt? {
        val plan = settlePlan(memberIdsNow(groupId), expensesNow(groupId), sharesNow(groupId), simplify = simplifyNow(groupId) != false)
        val current = moveLinesFor(plan.transfers, selfId)
        if (lines.isEmpty() || current != lines.associate { it.personId to it.groupAmountMinor }) return null
        val expenseIds = lines.map { line ->
            val (row, share) = cancellingPayment(groupId, selfId, line, now)
            val id = insertExpense(row)
            insertShares(listOf(ExpenseShare(expenseId = id, personId = share.first, shareMinor = share.second)))
            id
        }
        val entries = lines.filter { it.ledgerAmountMinor != 0L }.map {
            Transaction(personId = it.personId, amountMinor = it.ledgerAmountMinor, timestamp = now, note = note)
        }
        insertLedgerEntries(entries)
        return MoveReceipt(groupId, expenseIds, entries.map { it.uid })
    }

    /** Takes a move back out, both sides together. */
    @androidx.room.Transaction
    suspend fun undoMove(receipt: MoveReceipt) {
        if (receipt.expenseIds.isNotEmpty()) deleteExpenses(receipt.expenseIds)
        if (receipt.entryUids.isNotEmpty()) deleteLedgerEntries(receipt.entryUids)
    }

    // -----------------------------------------------------------------------------------------
    // Backup and restore
    //
    // Raw reads and writes with ids intact. Every other query here is scoped to one group; a
    // backup needs all of them at once, and needs them to still join up after being written back.
    // -----------------------------------------------------------------------------------------

    @Query("SELECT * FROM expense_groups ORDER BY id ASC")
    suspend fun getAllGroupsForBackup(): List<Group>

    @Query("SELECT * FROM group_members ORDER BY groupId ASC, personId ASC")
    suspend fun getAllGroupMembersForBackup(): List<GroupMember>

    @Query("SELECT * FROM expenses ORDER BY id ASC")
    suspend fun getAllExpensesForBackup(): List<Expense>

    @Query("SELECT * FROM expense_shares ORDER BY expenseId ASC, personId ASC")
    suspend fun getAllExpenseSharesForBackup(): List<ExpenseShare>

    @Insert
    suspend fun insertGroups(groups: List<Group>)

    @Insert
    suspend fun insertExpenses(expenses: List<Expense>)

    /**
     * Deleting the groups is enough: members, expenses and shares all cascade from
     * `expense_groups`, which is exactly the behaviour MigrationTest pins down.
     */
    @Query("DELETE FROM expense_groups")
    suspend fun deleteAllGroups()
}
