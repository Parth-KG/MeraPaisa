package com.kg.merapaisa.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface PersonDao {

    /**
     * Every person with their balance derived in one pass, for the list screen and widget.
     *
     * A balance is their direct entries and nothing else. Groups are kept apart: what anyone owes
     * inside a group is settled inside that group, and none of it reaches this list. Mixing the two
     * let a settled group leave debts on the main screen that nobody owed, and made the main screen
     * and the group screen disagree about the same money.
     */
    @Query(
        """
        SELECT persons.*, COALESCE(SUM(transactions.amountMinor), 0) AS balanceMinor
        FROM persons
        LEFT JOIN transactions ON transactions.personId = persons.id
        WHERE persons.isSelf = 0
        GROUP BY persons.id
        ORDER BY persons.sortOrder ASC
        """
    )
    fun getPersonsWithBalances(): Flow<List<PersonWithBalance>>

    /** One-shot version of the same query, for a snapshot such as an export. */
    @Query(
        """
        SELECT persons.*, COALESCE(SUM(transactions.amountMinor), 0) AS balanceMinor
        FROM persons
        LEFT JOIN transactions ON transactions.personId = persons.id
        WHERE persons.isSelf = 0
        GROUP BY persons.id
        ORDER BY persons.sortOrder ASC
        """
    )
    suspend fun getPersonsWithBalancesNow(): List<PersonWithBalance>

    @Query("SELECT * FROM transactions ORDER BY personId ASC, timestamp ASC")
    suspend fun getAllTransactionsNow(): List<Transaction>

    /** Which of [uids] an entry here has already. */
    @Query("SELECT uid FROM transactions WHERE uid IN (:uids)")
    suspend fun uidsTaken(uids: List<String>): List<String>

    @Query("SELECT * FROM transactions WHERE personId = :personId ORDER BY timestamp ASC")
    suspend fun getTransactionsForPersonNow(personId: Long): List<Transaction>

    @Query("SELECT COALESCE(SUM(amountMinor), 0) FROM transactions WHERE personId = :personId")
    suspend fun getBalanceNow(personId: Long): Long


    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPerson(person: Person): Long

    @Update
    suspend fun updatePerson(person: Person)

    /**
     * The bare row delete. **Call [deletePersonWithHistory] instead.**
     *
     * On its own this leaves a group inconsistent: `expense_shares` cascades on `personId`, so the
     * person's share of an expense somebody else paid for vanishes while the expense stays, and the
     * group's balances stop summing to zero. [deletePersonWithHistory] hands those shares to the
     * payer first. This is kept only because that method needs it.
     */
    @Delete
    suspend fun deletePerson(person: Person)

    @Insert
    suspend fun insertTransaction(transaction: Transaction)

    /** Room runs a list insert as a single transaction, so a split lands whole or not at all. */
    @Insert
    suspend fun insertTransactions(transactions: List<Transaction>)

    @Query("SELECT * FROM transactions WHERE personId = :personId ORDER BY timestamp DESC")
    fun getTransactionsForPerson(personId: Long): Flow<List<Transaction>>

    @Query("SELECT COUNT(*) FROM transactions WHERE personId = :personId")
    fun getTransactionCount(personId: Long): Flow<Int>

    @Query("DELETE FROM transactions WHERE personId = :personId")
    suspend fun deleteTransactionsForPerson(personId: Long)

    /** Entries typed on this phone after [since], which the other phone has not been sent. */
    @Query(
        "SELECT COALESCE(SUM(amountMinor), 0) FROM transactions " +
            "WHERE personId = :personId AND timestamp > :since AND fromShare = 0"
    )
    suspend fun sumTypedHereSince(personId: Long, since: Long): Long

    @Query("SELECT * FROM persons WHERE isSelf = 1 LIMIT 1")
    suspend fun getSelf(): Person?

    /**
     * Your own row's id, as it changes. A Replace restore deletes it and writes the backup's, or a
     * new one, so anything that works balances out against "you" has to follow this rather than
     * read it once.
     */
    @Query("SELECT id FROM persons WHERE isSelf = 1 LIMIT 1")
    fun selfIdFlow(): Flow<Long?>

    /**
     * Returns the row that represents you, creating it if absent. Migration 5 -> 6 makes one
     * for existing installs, but a fresh install builds the schema directly and never runs it.
     * A transaction, because on first launch several readers ask at once and each would
     * otherwise find no row and insert its own.
     */
    /** Everyone but you. Nobody else means a ledger nobody has used yet. */
    @Query("SELECT COUNT(*) FROM persons WHERE isSelf = 0")
    suspend fun countOthers(): Int

    @androidx.room.Transaction
    suspend fun ensureSelf(): Person {
        getSelf()?.let { return it }
        insertPerson(Person(name = "You", pfpValue = "You", sortOrder = -1, isSelf = true))
        return getSelf()!!
    }

    /**
     * The next free position. Counting the existing rows collided after any deletion: delete
     * the middle of three people and the next person added would reuse an order already taken.
     */
    @Query("SELECT COALESCE(MAX(sortOrder), -1) + 1 FROM persons WHERE isSelf = 0")
    suspend fun nextSortOrder(): Int

    /** Points a person at a photo file, for a restore giving a photo to someone who had none. */
    @Query("UPDATE persons SET pfpType = 'photo', pfpValue = :path WHERE id = :personId")
    suspend fun setPhoto(personId: Long, path: String)

    /**
     * Closes a debt out: records an entry for exactly what is outstanding, which brings the
     * balance to zero and so moves the person to Even. The balance is read inside the transaction
     * so two fast taps cannot both act on the same stale figure. At zero nothing is recorded.
     *
     * The settled flag is still set, and lifted again by the writes below, so backups and older
     * versions of the app see what they expect. Nothing reads it to place a person any more:
     * the balance does that (`PersonWithBalance.isEven`).
     *
     * Direct entries only. Groups are settled inside the group, and nothing here touches them.
     */
    @androidx.room.Transaction
    suspend fun settle(personId: Long, note: String = "Settled") {
        val outstanding = getBalanceNow(personId)
        if (outstanding != 0L) {
            insertTransaction(Transaction(personId = personId, amountMinor = -outstanding, note = note))
        }
    }

    /**
     * Records one entry. Money moving again means the debt is live again, so this also lifts
     * the settled flag, which backups and older versions of the app still carry.
     */
    @androidx.room.Transaction
    suspend fun recordEntry(transaction: Transaction) {
        insertTransaction(transaction)
    }

    /**
     * Moves an amount from the debt between you and [fromPersonId] onto [toPersonId], whichever way
     * it runs.
     *
     * If they owe you, [toPersonId] now owes you that much more. If you owe them, you now owe
     * [toPersonId] that much more, or they owe you that much less. Any amount: past the debt, the
     * rest of it runs the other way between you and [fromPersonId] (v3.9.0). Rondu owes you 624
     * and pays Sasti 1,000 for you, so Sasti owes you 1,000 and you owe Rondu 376.
     *
     * [youOwe] is the direction the sheet showed. The balance is read here, inside the transaction
     * that writes the move, and has to run that way still: past the debt it can change sign, and a
     * move written after that would go the opposite way to what was read before it was pressed.
     *
     * Two entries, equal and opposite, sharing one timestamp so they sort together and read as the
     * single event they are. One transaction, because half of this landing would invent or destroy
     * money: the whole point is that the total between you and everyone does not change, only who
     * it is with. Between two currencies each side moves in its own, [fromAmountMinor] and
     * [toAmountMinor], converted by the caller, and [conversion] says what became what.
     *
     * Each entry names the other person, so a year later the pair explains itself without needing
     * the other half in view, and both carry one [Transaction.moveId], so undoing one half undoes the
     * other (v3.9.1).
     */
    @androidx.room.Transaction
    suspend fun moveDebt(
        fromPersonId: Long,
        toPersonId: Long,
        fromAmountMinor: Long,
        toAmountMinor: Long,
        fromName: String,
        toName: String,
        youOwe: Boolean,
        conversion: String? = null,
        note: String = ""
    ): MoveDebtResult {
        val balance = getBalanceNow(fromPersonId)
        if (balance == 0L) return MoveDebtResult.NothingToMove(0L)
        if (youOwe != (balance < 0L)) return MoveDebtResult.DebtTurned
        val direction = if (youOwe) -1L else 1L

        val at = System.currentTimeMillis()
        val notes = moveNotes(fromName, toName, conversion, note)
        // The half the debt leaves names the move, and both halves carry it.
        val moveId = newEntryUid()
        insertTransactions(
            listOf(
                Transaction(
                    personId = fromPersonId,
                    amountMinor = -fromAmountMinor * direction,
                    timestamp = at,
                    note = notes.from,
                    uid = moveId,
                    moveId = moveId
                ),
                Transaction(
                    personId = toPersonId,
                    amountMinor = toAmountMinor * direction,
                    timestamp = at,
                    note = notes.onto,
                    moveId = moveId
                )
            )
        )
        return MoveDebtResult.Moved(fromAmountMinor)
    }

    /** As [recordEntry], for a split that touches several people at once. */
    @androidx.room.Transaction
    suspend fun recordEntries(transactions: List<Transaction>) {
        insertTransactions(transactions)
    }

    @Update
    suspend fun updateTransaction(transaction: Transaction)

    /** Room runs a list update as one transaction, so a currency conversion lands whole. */
    @Update
    suspend fun updateTransactions(transactions: List<Transaction>)

    /**
     * Rewrites every one of a person's entries at [rate], and relabels them.
     *
     * The balance is derived from these rows, so converting them *is* converting the balance:
     * there is no separate figure to keep in step. `convertAll` guarantees the rewritten entries
     * still sum to the converted total, which is what stops the log contradicting the balance it
     * produces.
     *
     * One transaction: a failure halfway would leave a history half in each currency, with no
     * record of which entries were which.
     *
     * [fromCurrency], when given, is the currency [rate] converts from. If the person is no longer
     * in it, nothing is converted and this returns false: a second Save of the same edit, landing
     * after the first had converted, multiplied the already converted entries by the rate again.
     */
    @androidx.room.Transaction
    suspend fun convertPersonCurrency(
        personId: Long,
        toCurrency: String,
        rate: Double,
        fromCurrency: String? = null
    ): Boolean {
        val person = getPersonNow(personId) ?: return false
        if (fromCurrency != null && normaliseCurrency(person.currency) != normaliseCurrency(fromCurrency)) return false
        val entries = getTransactionsForPersonNow(personId)
        if (entries.isNotEmpty()) {
            val converted = convertAll(entries.map { it.amountMinor }, rate, minorStep(toCurrency))
            updateTransactions(entries.mapIndexed { i, t -> t.copy(amountMinor = converted[i]) })
        }
        updatePerson(person.copy(currency = toCurrency))
        return true
    }

    @Query("DELETE FROM transactions WHERE id = :transactionId")
    suspend fun deleteTransaction(transactionId: Int)

    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE)
    suspend fun insertRetiredUids(retired: List<RetiredUid>)

    @Query("SELECT * FROM retired_uids WHERE personId = :personId")
    suspend fun getRetiredUidsNow(personId: Long): List<RetiredUid>

    @Query("SELECT * FROM retired_uids ORDER BY personId ASC, uid ASC")
    suspend fun getAllRetiredUidsForBackup(): List<RetiredUid>

    @Query("DELETE FROM retired_uids WHERE personId = :personId AND uid IN (:uids)")
    suspend fun unretireUids(personId: Long, uids: List<String>)

    /** Records [rows] as removed on purpose, so a later link does not quietly bring them back. */
    suspend fun retire(rows: List<Transaction>, reason: String, at: Long = System.currentTimeMillis()) {
        val retired = rows.filter { it.uid.isNotEmpty() }
            .map { RetiredUid(personId = it.personId, uid = it.uid, reason = reason, retiredAt = at) }
        if (retired.isNotEmpty()) insertRetiredUids(retired)
    }

    @Query("SELECT * FROM transactions WHERE id = :transactionId")
    suspend fun getTransactionNow(transactionId: Int): Transaction?

    /** Every entry that is part of a move, on anyone: what `wholeMoves` reads. */
    @Query("SELECT * FROM transactions WHERE moveId != ''")
    suspend fun getLinkedEntriesNow(): List<Transaction>

    @Query("SELECT * FROM transactions WHERE moveId != ''")
    fun getLinkedEntries(): Flow<List<Transaction>>

    @Query("UPDATE transactions SET moveId = '' WHERE id IN (:ids)")
    suspend fun unlink(ids: List<Int>)

    /**
     * Corrects a single entry in place, keeping its original timestamp.
     *
     * Half of a move keeps its amount, because the other half is on someone else and would no longer
     * match: only its note changes. A half whose other half is gone is an ordinary entry, and giving
     * it another amount ends its link, so a Merge bringing the other half back doesn't join them.
     */
    @androidx.room.Transaction
    suspend fun editTransaction(transaction: Transaction) {
        val stored = getTransactionNow(transaction.id) ?: return
        when {
            stored.moveId.isEmpty() || stored.amountMinor == transaction.amountMinor ->
                updateTransaction(transaction.copy(moveId = stored.moveId))

            stored.moveId in wholeMoves(getLinkedEntriesNow()) ->
                updateTransaction(stored.copy(note = transaction.note))

            else -> updateTransaction(transaction.copy(moveId = ""))
        }
    }

    /**
     * Removes one entry outright. A mistyped amount should not have to live in the history. Half of a
     * move goes with its other half, on the other person, and with whatever took it back since
     * ([planDelete]): "this was a mistake" is true of both or of neither.
     */
    @androidx.room.Transaction
    suspend fun removeTransaction(transaction: Transaction) {
        val stored = getTransactionNow(transaction.id) ?: return
        val plan = planDelete(stored, getTransactionsForPersonNow(stored.personId), getLinkedEntriesNow())
        retire(plan.rows, RETIRED_DELETED)
        plan.rows.forEach { deleteTransaction(it.id) }
        if (plan.unlinkIds.isNotEmpty()) unlink(plan.unlinkIds)
    }

    /**
     * Reverses everything at or after [since], worked out under the transaction ([planReverse]): one
     * entry for the ordinary ones, and for each move among them one entry here and one on the other
     * person, who is otherwise left alone.
     */
    @androidx.room.Transaction
    suspend fun rollbackTo(personId: Long, since: Long) {
        val plan = planReverse(personId, since, getTransactionsForPersonNow(personId), getLinkedEntriesNow())
        if (plan.unlinkIds.isNotEmpty()) unlink(plan.unlinkIds)
        if (plan.writesNothing) return
        insertTransactions(plan.entriesAt(personId, System.currentTimeMillis(), namesOf(plan.moves)))
    }

    /**
     * Takes back only the move [entry] is part of, on both people, and leaves everything newer. False
     * when there is nothing to take back any more: it was taken back already, perhaps by a second tap,
     * or its other half has gone since the history was read. Nothing is written then.
     */
    @androidx.room.Transaction
    suspend fun takeBackMove(entry: Transaction): Boolean {
        val stored = getTransactionNow(entry.id) ?: return false
        val undoing = planTakeBack(stored, getLinkedEntriesNow()) ?: return false
        insertTransactions(undoing.entriesAt(System.currentTimeMillis(), namesOf(listOf(undoing))))
        return true
    }

    /** What the people in [moves] are called now, for the notes undoing them writes. */
    suspend fun namesOf(moves: List<MoveUndoing>): (Long) -> String {
        val names = moves.flatMap { listOf(it.personId, it.otherId) }.distinct()
            .associateWith { getPersonNow(it)?.name.orEmpty() }
        return { names[it].orEmpty() }
    }

    /**
     * Clears the log without changing what is owed. Because the balance is derived from these
     * rows, the outstanding amount is carried across as a single opening entry.
     */
    @androidx.room.Transaction
    suspend fun clearTransactionsForPerson(personId: Long) {
        val outstanding = getBalanceNow(personId)
        val sharedUpTo = getPersonNow(personId)?.lastSharedAt ?: 0L
        // What the other phone already holds, and what it does not. A single opening entry
        // stamped now would ride out on the next update link as new, and their phone would add
        // the whole balance on top of the entries it already has. It holds everything up to the
        // watermark, and every entry that came from its own links whenever it arrived.
        val notYetShared = sumTypedHereSince(personId, sharedUpTo)
        val alreadyShared = outstanding - notYetShared
        // Their uids go with them, and a link matches on uids: keep them, so an entry the other
        // phone sends again is recognised as already counted in the opening balance.
        retire(getTransactionsForPersonNow(personId), RETIRED_CLEARED)
        deleteTransactionsForPerson(personId)
        val now = System.currentTimeMillis()
        if (alreadyShared != 0L) {
            insertTransaction(
                Transaction(
                    personId = personId,
                    amountMinor = alreadyShared,
                    timestamp = now,
                    note = "Opening balance",
                    uid = OPENING_UID_PREFIX + newEntryUid()
                )
            )
        }
        if (sharedUpTo > 0L || alreadyShared != 0L) setLastSharedAt(personId, now)
        if (notYetShared != 0L) {
            // One millisecond later, so it is past the watermark and still goes in the next link.
            insertTransaction(
                Transaction(
                    personId = personId,
                    amountMinor = notYetShared,
                    timestamp = now + 1,
                    note = if (alreadyShared == 0L) "Opening balance" else "Not yet shared",
                    uid = OPENING_UID_PREFIX + newEntryUid()
                )
            )
        }
    }

    @androidx.room.Transaction
    suspend fun deletePersonWithHistory(person: Person) {
        reassignGroupSharesToPayer(person.id)
        deleteTransactionsForPerson(person.id)
        deletePerson(person)
    }

    /**
     * Every expense this person had a share of, that somebody else paid for.
     *
     * Their own expenses are excluded because those cascade away with them, taking their shares
     * with them, so there is nothing left to be inconsistent about.
     */
    @Query(
        """
        SELECT expenses.id AS expenseId, expenses.paidByPersonId AS payerId, expense_shares.shareMinor AS shareMinor
        FROM expense_shares
        JOIN expenses ON expenses.id = expense_shares.expenseId
        WHERE expense_shares.personId = :personId AND expenses.paidByPersonId != :personId
        """
    )
    suspend fun orphanedSharesOf(personId: Long): List<OrphanedShare>

    @Query("SELECT shareMinor FROM expense_shares WHERE expenseId = :expenseId AND personId = :personId")
    suspend fun shareOf(expenseId: Long, personId: Long): Long?

    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE)
    suspend fun putShare(share: ExpenseShare)

    /**
     * Hands a departing member's share of other people's expenses to whoever fronted the money.
     *
     * `expense_shares` cascades on `personId`, so deleting someone used to silently remove their
     * share of an expense that stayed behind, leaving a ₹300 dinner with ₹200 of shares against
     * it. Every group balance is derived as *paid minus shared*, so the group stopped summing to
     * zero, and `settleUp` documents that sum as the reason it can square everyone. It produced a
     * plan that left somebody holding a figure nobody owed, and said nothing.
     *
     * Giving the share to the payer is the honest answer rather than a convenient one. The money
     * was really spent and can no longer be collected from someone who is no longer tracked, so
     * the person who put it up is the one out of pocket, which is what happens in life. It also
     * leaves every *other* member's position exactly where it was, so deleting one person cannot
     * quietly change what a third party owes.
     */
    @androidx.room.Transaction
    suspend fun reassignGroupSharesToPayer(personId: Long) {
        orphanedSharesOf(personId).forEach { orphan ->
            if (orphan.shareMinor == 0L) return@forEach
            val existing = shareOf(orphan.expenseId, orphan.payerId) ?: 0L
            putShare(
                ExpenseShare(
                    expenseId = orphan.expenseId,
                    personId = orphan.payerId,
                    shareMinor = existing + orphan.shareMinor
                )
            )
        }
    }

    // -----------------------------------------------------------------------------------------
    // Two-sided ledger over share links
    // -----------------------------------------------------------------------------------------

    /**
     * Everything for this person newer than the last share, which is what the next link carries.
     *
     * Strictly greater than, so the entry that ended the previous payload is not sent twice. The
     * watermark stores that entry's own timestamp rather than the moment of sharing, so an entry
     * back-dated between two shares is still picked up.
     */
    @Query(
        "SELECT * FROM transactions WHERE personId = :personId AND timestamp > :since " +
            "ORDER BY timestamp ASC"
    )
    suspend fun getTransactionsSinceNow(personId: Long, since: Long): List<Transaction>

    @Query("UPDATE persons SET lastSharedAt = :timestamp WHERE id = :personId")
    suspend fun setLastSharedAt(personId: Long, timestamp: Long)

    @Query("SELECT * FROM applied_payloads WHERE payloadId = :payloadId LIMIT 1")
    suspend fun getAppliedPayload(payloadId: String): AppliedPayload?

    @Insert
    suspend fun insertAppliedPayload(record: AppliedPayload)

    @Query("SELECT * FROM persons WHERE id = :personId LIMIT 1")
    suspend fun getPersonNow(personId: Long): Person?

    /**
     * Applies a decoded link to one person, or refuses and says why.
     *
     * The dedupe read and the writes share one transaction deliberately: without that, tapping a
     * forwarded link twice in quick succession could pass the "already applied?" check twice and
     * write the entries twice. The primary key on `applied_payloads` is the backstop if it ever
     * does, but the transaction is what makes the common case correct rather than lucky.
     *
     * [entries] arrives already mirrored and already bounded by the caller. This method does not
     * flip signs, so a caller that forgets to would write a debt pointing the wrong way. That is
     * why mirroring lives in one place, `SharePayload.mirrored()`, and is tested on its own.
     */
    @androidx.room.Transaction
    suspend fun applyPayload(
        personId: Long,
        payload: SharePayload,
        entries: List<Transaction>,
        now: Long
    ): ImportOutcome {
        getAppliedPayload(payload.payloadId)?.let { return ImportOutcome.AlreadyApplied(it.appliedAt) }

        val person = getPersonNow(personId)
        if (person != null && normaliseCurrency(person.currency) != payload.currency) {
            return ImportOutcome.CurrencyMismatch(payload.currency, normaliseCurrency(person.currency))
        }

        if (entries.isNotEmpty()) {
            insertTransactions(entries)
        }

        insertAppliedPayload(
            AppliedPayload(
                payloadId = payload.payloadId,
                appliedAt = now,
                personId = personId,
                senderName = payload.senderName,
                entryCount = entries.size,
                netMinor = entries.sumOf { it.amountMinor }
            )
        )

        return ImportOutcome.Applied(entries.size, entries.sumOf { it.amountMinor })
    }

    /**
     * Applies a reconciled link: the inserts, updates and deletions the user actually ticked.
     *
     * One transaction, for the same reason [applyPayload] is one: the dedupe read and the writes
     * have to be atomic or a link tapped twice in quick succession can pass the check twice. It
     * also means a plan that is half-applied cannot exist, which matters more here than it did
     * before: a reconcile that added three entries and then failed before removing one would
     * leave a ledger that matches neither phone.
     *
     * [write] is computed by `ReconcilePlan.writesFor` and arrives final: already mirrored, already
     * clamped, already filtered to what was chosen. Nothing is decided in here.
     */
    @androidx.room.Transaction
    suspend fun applyReconcile(
        personId: Long,
        payload: SharePayload,
        write: ReconcileWrite,
        now: Long
    ): ImportOutcome {
        getAppliedPayload(payload.payloadId)?.let { return ImportOutcome.AlreadyApplied(it.appliedAt) }

        val person = getPersonNow(personId)
        if (person != null && normaliseCurrency(person.currency) != payload.currency) {
            return ImportOutcome.CurrencyMismatch(payload.currency, normaliseCurrency(person.currency))
        }

        // The balance moves by more than the inserts: replacing an amount moves it by the
        // difference, and removing an entry moves it by the whole of what was there. Read before
        // anything is written, because afterwards the old rows are gone.
        var net = write.inserts.sumOf { it.amountMinor }
        if (write.updates.isNotEmpty() || write.deleteIds.isNotEmpty()) {
            val before = getTransactionsForPersonNow(personId).associateBy { it.id }
            write.updates.forEach { net += it.amountMinor - (before[it.id]?.amountMinor ?: 0L) }
            write.deleteIds.forEach { net -= before[it]?.amountMinor ?: 0L }
        }

        if (write.inserts.isNotEmpty()) {
            insertTransactions(write.inserts)
            // Anything ticked back in is live again, not retired.
            unretireUids(personId, write.inserts.map { it.uid })
        }
        if (write.updates.isNotEmpty()) updateTransactions(write.updates)
        write.deleteIds.forEach { deleteTransaction(it) }

        // Recorded as applied only when it actually wrote something. A link the user looked at and
        // ticked nothing on has not been applied, only considered, and filing it here
        // would make re-opening it report "already applied" and offer no way to change their mind.
        if (!write.isEmpty) {
            insertAppliedPayload(
                AppliedPayload(
                    payloadId = payload.payloadId,
                    appliedAt = now,
                    personId = personId,
                    senderName = payload.senderName,
                    entryCount = write.inserts.size,
                    netMinor = net
                )
            )
        }

        return ImportOutcome.Reconciled(
            added = write.inserts.size,
            updated = write.updates.size,
            removed = write.deleteIds.size,
            netMinor = net
        )
    }

    // -----------------------------------------------------------------------------------------
    // Backup and restore
    //
    // These read and write raw rows with their ids intact, which nothing else in this DAO does.
    // A backup is only a backup if the tables still join up afterwards, so restoring has to put
    // rows back exactly where they were rather than letting autoGenerate invent new keys.
    // -----------------------------------------------------------------------------------------

    /** Every person including the self row, which the list queries deliberately hide. */
    @Query("SELECT * FROM persons ORDER BY id ASC")
    suspend fun getAllPersonsForBackup(): List<Person>

    @Query("SELECT * FROM applied_payloads ORDER BY appliedAt ASC")
    suspend fun getAllAppliedPayloadsForBackup(): List<AppliedPayload>

    @Insert
    suspend fun insertPersons(persons: List<Person>)

    @Insert
    suspend fun insertAppliedPayloads(records: List<AppliedPayload>)

    /**
     * Everyone, self included, for a Replace restore.
     *
     * The self row goes too, because the backup carries its own and keeping both would leave two
     * rows claiming to be you, which `ensureSelf` would then pick between arbitrarily. Callers
     * must run `ensureSelf()` afterwards so a backup without a self row still ends up with one.
     *
     * Cascades take transactions, group memberships, expenses and shares with it.
     */
    @Query("DELETE FROM persons")
    suspend fun deleteAllPersons()

    /** Self keeps no transactions of their own, but a restored backup may have given them some. */
    @Query("DELETE FROM transactions")
    suspend fun deleteAllTransactions()

    @Query("DELETE FROM applied_payloads")
    suspend fun deleteAllAppliedPayloads()
}
