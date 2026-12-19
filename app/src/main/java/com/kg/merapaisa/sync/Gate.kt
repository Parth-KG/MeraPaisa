package com.kg.merapaisa.sync

import com.kg.merapaisa.data.GroupDao
import com.kg.merapaisa.data.MoveLine
import com.kg.merapaisa.data.MoveReceipt
import com.kg.merapaisa.data.PersonDao
import com.kg.merapaisa.data.RetiredUid
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.data.newEntryUid
import com.kg.merapaisa.sync.crypto.newRandomId
import com.kg.merapaisa.sync.rules.Asked
import com.kg.merapaisa.sync.rules.Phone
import com.kg.merapaisa.sync.rules.Refusal
import com.kg.merapaisa.sync.rules.Surroundings
import com.kg.merapaisa.sync.rules.Written
import com.kg.merapaisa.sync.rules.approve
import com.kg.merapaisa.sync.rules.answer
import com.kg.merapaisa.sync.rules.isTiedTo
import com.kg.merapaisa.sync.rules.letGo
import com.kg.merapaisa.sync.rules.record
import com.kg.merapaisa.sync.rules.waitingGroupPayments
import com.kg.merapaisa.sync.rules.withdraw
import com.kg.merapaisa.sync.store.Book
import com.kg.merapaisa.sync.store.GroupPayment
import com.kg.merapaisa.sync.store.toRow

/** What became of a tap on someone's ledger. */
sealed interface Outcome {
    /** It counts, as it always did for someone who isn't connected. */
    data object Done : Outcome

    /** It counts once the other people in it approve. */
    data class Waits(val changes: List<String>) : Outcome

    /** Nothing was written and nobody was asked, because of something about [personId]. */
    data class Refused(val personId: Long, val why: Refusal) : Outcome
}

/**
 * The one way into the ledger for anything a person does, so that nothing of someone connected counts
 * before they have approved it.
 *
 * The ledger's own code runs as it always has, and decides what it would write. With nobody connected that
 * is all. Otherwise what it did is read back, undone, and given to the rules, which say what counts at once
 * and what waits for whom. It is one database transaction, so no screen ever sees the step in between.
 */
class Gate(
    private val people: PersonDao,
    private val groups: GroupDao,
    private val book: Book,
    private val around: Surroundings = ThisPhone,
    /** Told of everything that didn't simply count, once it is settled in the database. */
    private val tell: (Outcome) -> Unit = {}
) {

    /** Runs [step], and lets [ask] say what becomes of the rows it wrote. */
    suspend fun <T> through(step: suspend () -> T, ask: Phone.(List<Written>, Surroundings) -> Asked): Pair<T, Outcome> =
        transaction(step, ask).also { (_, outcome) -> report(outcome) }

    private fun report(outcome: Outcome) {
        if (outcome != Outcome.Done) tell(outcome)
    }

    private suspend fun <T> transaction(step: suspend () -> T, ask: Phone.(List<Written>, Surroundings) -> Asked): Pair<T, Outcome> = book.transaction {
        if (!book.hasAnyone()) return@transaction step() to Outcome.Done
        val phone = book.load()
        val rows = people.getAllTransactionsNow()
        val retired = people.getAllRetiredUidsForBackup()
        val result = step()
        val after = people.getAllTransactionsNow()
        val written = differences(phone, rows, after)
        val asked = phone.ask(written, around)
        // Between people who aren't connected it stands just as it was written. A step that wrote nothing can
        // still leave something to do: a Reverse comes to nothing in all, and not for each phone.
        if (asked is Asked.Ok && asked.changes.isEmpty() && written.isNotEmpty() && written.none { phone.sideOf(it.personId) != null }) {
            return@transaction result to Outcome.Done
        }
        undo(rows, after, retired)
        result to when (asked) {
            is Asked.No -> Outcome.Refused(asked.personId, asked.why)
            is Asked.Ok -> {
                book.save(phone, asked.phone)
                if (asked.changes.isEmpty()) Outcome.Done else Outcome.Waits(asked.changes)
            }
        }
    }

    /** For what would rewrite one side alone: clearing a history, another currency, an update link. */
    suspend fun <T : Any> unlessConnected(personId: Long, step: suspend () -> T): T? = book.transaction {
        if (book.hasAnyone() && book.load().isTiedTo(personId)) null else step()
    }.also { if (it == null) report(Outcome.Refused(personId, Refusal.NotWhileConnected)) }

    /** Deleting someone ends the connection with them. It asks nobody, since it changes nothing on their phone. */
    suspend fun lettingGo(personId: Long, step: suspend () -> Unit) = book.transaction {
        if (book.hasAnyone()) change { it.letGo(personId, around) }
        step()
    }

    /**
     * Move to your ledger. For someone connected the group's payment and the entry wait together. With only
     * the entry waiting, a No would have taken the debt out of the group and put it nowhere.
     *
     * [step] is given the people whose part of this group is waiting already, to leave out.
     */
    suspend fun moveToLedger(groupId: Long, lines: List<MoveLine>, step: suspend (Set<Long>) -> MoveReceipt?): MoveReceipt? =
        bothSides(groupId, lines, step).also { receipt ->
            if (receipt != null && receipt.waiting.isNotEmpty()) report(Outcome.Waits(receipt.waiting))
        }

    private suspend fun bothSides(groupId: Long, lines: List<MoveLine>, step: suspend (Set<Long>) -> MoveReceipt?): MoveReceipt? = book.transaction {
        if (!book.hasAnyone()) return@transaction step(emptySet())
        val phone = book.load()
        val waiting = phone.waitingGroupPayments().filter { GroupPayment.read(it.second)?.expense?.groupId == groupId }.map { it.first }
        val receipt = step(waiting.toSet()) ?: return@transaction null

        val connected = lines.map { phone.sideOf(it.personId)?.connected == true && it.ledgerAmountMinor != 0L }
        if (connected.none { it }) return@transaction receipt
        val uids = receipt.entryUids.iterator()
        val entryUids = lines.map { if (it.ledgerAmountMinor == 0L) null else uids.next() }
        val entries = people.getAllTransactionsNow().associateBy { it.uid }
        val payees = groups.sharesNow(groupId).associate { it.expenseId to it.personId }
        val held = lines.indices.filter { connected[it] }
        val payments = held.associate { i ->
            val id = receipt.expenseIds[i]
            entryUids[i]!! to GroupPayment(groups.expenseNow(id)!!, payees.getValue(id)).write()
        }
        groups.deleteExpenses(held.map { receipt.expenseIds[it] })
        groups.deleteLedgerEntries(held.map { entryUids[it]!! })
        val here = book.load()
        when (val asked = here.record(held.map { lines[it].personId to entries.getValue(entryUids[it]!!).toRow() }, around, payments)) {
            is Asked.No -> {
                groups.undoMove(receipt)
                null
            }
            is Asked.Ok -> {
                book.save(here, asked.phone)
                MoveReceipt(
                    groupId,
                    expenseIds = receipt.expenseIds.filterIndexed { i, _ -> !connected[i] },
                    entryUids = entryUids.filterIndexed { i, _ -> !connected[i] }.filterNotNull(),
                    waiting = asked.changes
                )
            }
        }
    }

    /** Undo for it. What is still waiting is withdrawn. Someone who connected meanwhile would have to agree. */
    suspend fun undoMove(receipt: MoveReceipt, step: suspend () -> Unit) = book.transaction {
        if (!book.hasAnyone()) return@transaction step()
        change { it.withdraw(receipt.waiting.toSet(), around) }
        val phone = book.load()
        val theirs = people.getAllTransactionsNow().filter { it.uid in receipt.entryUids }
        if (theirs.none { phone.isTiedTo(it.personId) }) step()
    }

    // --- Answering -----------------------------------------------------------------------------

    suspend fun approve(personId: Long, changes: Set<String>): Outcome = yes(personId, changes).also(::report)

    private suspend fun yes(personId: Long, changes: Set<String>): Outcome = book.transaction {
        if (!book.hasAnyone()) return@transaction Outcome.Done
        val phone = book.load()
        when (val asked = phone.approve(personId, changes, around)) {
            is Asked.No -> Outcome.Refused(asked.personId, asked.why)
            is Asked.Ok -> Outcome.Done.also { book.save(phone, asked.phone) }
        }
    }

    suspend fun decline(personId: Long, changes: Set<String>) = book.transaction {
        if (book.hasAnyone()) change { phone -> phone.sideOf(personId)?.let { phone.answer(it.channelId, emptySet(), changes, around) } ?: phone }
    }

    suspend fun withdraw(changes: Set<String>) = book.transaction {
        if (book.hasAnyone()) change { it.withdraw(changes, around) }
    }

    private suspend fun change(rule: (Phone) -> Phone) {
        val before = book.load()
        val after = rule(before)
        if (after != before) book.save(before, after)
    }

    // --- The rows ------------------------------------------------------------------------------

    /** What a step did, row by row. An edited row keeps its uid: the screen may have read it before it got one. */
    private fun differences(phone: Phone, before: List<Transaction>, after: List<Transaction>): List<Written> {
        val old = before.associateBy { it.id }
        val new = after.associateBy { it.id }
        fun Transaction.row() = phone.sideOf(personId)?.rows?.get(uid)?.let { toRow(it.kind) } ?: toRow()
        return (old.keys - new.keys).map { id -> Written(old.getValue(id).personId, old.getValue(id).row(), null) } +
            new.values.filter { old[it.id] != it }.sortedBy { it.id }.map { now ->
                val was = old[now.id]
                Written(now.personId, was?.row(), (if (was == null) now else now.copy(uid = was.uid)).row())
            }
    }

    /** Puts the ledger back exactly as it was, ids included. */
    private suspend fun undo(before: List<Transaction>, after: List<Transaction>, retired: List<RetiredUid>) {
        val old = before.associateBy { it.id }
        val new = after.associateBy { it.id }
        (new.keys - old.keys).forEach { people.deleteTransaction(it) }
        before.filter { it.id !in new }.let { if (it.isNotEmpty()) people.insertTransactions(it) }
        before.filter { new[it.id].let { now -> now != null && now != it } }.let { if (it.isNotEmpty()) people.updateTransactions(it) }

        val now = people.getAllRetiredUidsForBackup()
        if (now == retired) return
        val names = retired.map { it.personId to it.uid }.toSet()
        now.filter { (it.personId to it.uid) !in names }.groupBy { it.personId }.forEach { (person, them) -> people.unretireUids(person, them.map { it.uid }) }
        (retired - now.toSet()).let { if (it.isNotEmpty()) people.insertRetiredUids(it) }
    }
}

/** The time and the names this phone gives. */
object ThisPhone : Surroundings {
    override val now: Long get() = System.currentTimeMillis()
    override fun newId(): String = newRandomId()
    override fun newUid(): String = newEntryUid()
}
