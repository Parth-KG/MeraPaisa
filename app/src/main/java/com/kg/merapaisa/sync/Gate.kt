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
import com.kg.merapaisa.sync.rules.Row
import com.kg.merapaisa.sync.rules.Side
import com.kg.merapaisa.sync.rules.Surroundings
import com.kg.merapaisa.sync.rules.Written
import com.kg.merapaisa.sync.rules.accept
import com.kg.merapaisa.sync.rules.addForBoth
import com.kg.merapaisa.sync.rules.askToCompare
import com.kg.merapaisa.sync.rules.comparedRead
import com.kg.merapaisa.sync.rules.delete
import com.kg.merapaisa.sync.rules.dispute
import com.kg.merapaisa.sync.rules.disputeSeen
import com.kg.merapaisa.sync.rules.endRead
import com.kg.merapaisa.sync.rules.fix
import com.kg.merapaisa.sync.rules.heardOf
import com.kg.merapaisa.sync.rules.letGo
import com.kg.merapaisa.sync.rules.record
import com.kg.merapaisa.sync.rules.remove
import com.kg.merapaisa.sync.rules.rewritten
import com.kg.merapaisa.sync.rules.sayTheSame
import com.kg.merapaisa.sync.rules.settleHere
import com.kg.merapaisa.sync.rules.settleMoves
import com.kg.merapaisa.sync.rules.tied
import com.kg.merapaisa.sync.rules.with
import com.kg.merapaisa.sync.rules.withdraw
import com.kg.merapaisa.sync.store.Book
import com.kg.merapaisa.sync.store.GroupPayment
import com.kg.merapaisa.sync.store.toRow

/** What became of a tap on someone's ledger. */
sealed interface Outcome {
    /** It counts, as it always did for someone who isn't connected. */
    data object Done : Outcome

    /** Nothing was written and nobody will hear of it, because of something about [personId]. */
    data class Refused(val personId: Long, val why: Refusal) : Outcome
}

/**
 * The one way into the ledger for anything a person does, so that someone connected hears of everything
 * that is theirs too.
 *
 * The ledger's own code runs as it always has, and decides what it would write. With nobody connected that
 * is all. Otherwise what it did is read back, undone, and given to the rules, which say what it means for
 * the other phone. It is one database transaction, so no screen ever sees the step in between.
 */
class Gate(
    private val people: PersonDao,
    private val groups: GroupDao,
    private val book: Book,
    private val around: Surroundings = ThisPhone,
    /** Told of everything that couldn't be done, once nothing of it is in the database. */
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
        // Between people who were never connected it stands just as it was written. A step that wrote nothing can
        // still leave something to do: a Reverse comes to nothing in all, and not for each phone.
        if (asked is Asked.Ok && written.isNotEmpty() && written.none { phone.sideOf(it.personId) != null } && onlyLedgers(phone, asked.phone)) {
            return@transaction result to Outcome.Done
        }
        undo(rows, after, retired)
        result to keep(phone, asked)
    }

    /** It reached nobody else: not even someone in the same move. */
    private fun onlyLedgers(before: Phone, after: Phone) = before.copy(ledgers = after.ledgers) == after

    private suspend fun keep(before: Phone, asked: Asked): Outcome = when (asked) {
        is Asked.No -> Outcome.Refused(asked.personId, asked.why)
        is Asked.Ok -> {
            val after = asked.phone.settleMoves(around)
            if (after != before) book.save(before, after)
            Outcome.Done
        }
    }

    /** Whose ledger can't be rewritten here alone, and why. */
    suspend fun tied(): Map<Long, Refusal> = book.transaction {
        if (!book.hasAnyone()) return@transaction emptyMap()
        val phone = book.load()
        (phone.sides.values.map { it.personId } + phone.aside.values.map { it.personId }).toSet().mapNotNull { id -> phone.tied(id)?.let { id to it } }.toMap()
    }

    /**
     * For what would rewrite one side alone: clearing a history, another currency, an update link. The last only
     * adds and corrects entries, so [rewrites] is false for it.
     */
    suspend fun <T : Any> unlessConnected(personId: Long, rewrites: Boolean = true, step: suspend () -> T): T? {
        var why: Refusal? = null
        val done = book.transaction {
            if (!book.hasAnyone()) return@transaction step()
            val phone = book.load()
            why = phone.tied(personId)
            if (why != null) return@transaction null
            val after = if (rewrites) phone.rewritten(personId) else phone
            if (after != phone) book.save(phone, after)
            step()
        }
        why?.let { report(Outcome.Refused(personId, it)) }
        return done
    }

    /** Deleting someone ends the connection with them. Nothing changes on their phone. */
    suspend fun lettingGo(personId: Long, step: suspend () -> Unit) = book.transaction {
        if (book.hasAnyone()) {
            val phone = book.load()
            val without = phone.letGo(personId, around)
            // Their rows go with them, below. Until then they are nobody's to write.
            keep(phone, Asked.Ok(without.copy(ledgers = without.ledgers + (personId to phone.ledgers[personId].orEmpty()))))
        }
        step()
    }

    /** Move to your ledger. The group's payment is kept with the entry, and goes with it if that is taken back. */
    suspend fun moveToLedger(groupId: Long, lines: List<MoveLine>, step: suspend () -> MoveReceipt?): MoveReceipt? {
        val (receipt, outcome) = book.transaction {
            if (!book.hasAnyone()) return@transaction step() to Outcome.Done
            var payments = emptyMap<String, String>()
            val (receipt, outcome) = transaction({ step()?.also { payments = paymentsOf(groupId, it, lines) } }) { written, around ->
                record(written.filter { it.before == null }.map { it.personId to it.after!! }, around, payments)
            }
            if (outcome == Outcome.Done) receipt to outcome
            else {
                receipt?.let { groups.deleteExpenses(it.expenseIds) }
                null to outcome
            }
        }
        report(outcome)
        return receipt
    }

    /** What was written in the group for each entry, by the entry's uid. */
    private suspend fun paymentsOf(groupId: Long, receipt: MoveReceipt, lines: List<MoveLine>): Map<String, String> {
        val payees = groups.sharesNow(groupId).associate { it.expenseId to it.personId }
        val uids = receipt.entryUids.iterator()
        return lines.zip(receipt.expenseIds).filter { (line, _) -> line.ledgerAmountMinor != 0L }.associate { (_, id) ->
            uids.next() to GroupPayment(groups.expenseNow(id)!!, payees.getValue(id)).write()
        }
    }

    /** Undo for it. An entry that was disputed in the meantime is taken back. */
    suspend fun undoMove(receipt: MoveReceipt, step: suspend () -> Unit) {
        val outcome = book.transaction {
            if (!book.hasAnyone()) return@transaction Outcome.Done.also { step() }
            val phone = book.load()
            val there = people.getAllTransactionsNow().filter { it.uid in receipt.entryUids }
            val rows = there.map { Written(it.personId, phone.rowOf(it), null) }
            val disputed = phone.sides.values.flatMap { side -> side.shown.entries.values.filter { it.open && it.localUid in receipt.entryUids }.map { side.personId to it.uid } }
            val asked = disputed.fold(phone.delete(rows, around)) { asked, (person, uid) -> if (asked is Asked.Ok) asked.phone.withdraw(person, uid, around) else asked }
            if (asked is Asked.Ok) step()
            keep(phone, asked)
        }
        report(outcome)
    }

    // --- Disputes ------------------------------------------------------------------------------

    suspend fun addForBoth(personId: Long, localUid: String): Outcome = tap { it.addForBoth(personId, localUid, around) }

    suspend fun dispute(personId: Long, uid: String, whole: Boolean): Outcome = tap { it.dispute(personId, uid, whole, around) }

    /** Dispute from a notification, about the entry as message [seq] had left it. The notification says what came of it. */
    suspend fun disputeSeen(personId: Long, uid: String, whole: Boolean, seq: Long): Outcome = quietly { it.disputeSeen(personId, uid, whole, seq, around) }

    suspend fun accept(personId: Long, uid: String): Outcome = tap { it.accept(personId, uid, around) }

    suspend fun withdraw(personId: Long, uid: String): Outcome = tap { it.withdraw(personId, uid, around) }

    suspend fun fix(personId: Long, uid: String, to: Row): Outcome = tap { it.fix(personId, uid, to, around) }

    suspend fun sayTheSame(personId: Long, theirs: String, mine: String): Outcome = tap { it.sayTheSame(personId, theirs, mine, around) }

    suspend fun settleHere(personId: Long, uid: String, count: Boolean): Outcome = tap { it.settleHere(personId, uid, count, around) }

    // --- The connection itself -----------------------------------------------------------------

    /** They have read what came to nothing. */
    suspend fun heardOf(personId: Long, changes: Set<String>): Outcome = about(personId) { it.heardOf(changes) }

    /** They have read what comparing did. */
    suspend fun comparedRead(personId: Long): Outcome = about(personId) { it.comparedRead() }

    /** They have read that the connection is over. */
    suspend fun endRead(personId: Long): Outcome = about(personId) { it.endRead() }

    /** Compare again. */
    suspend fun compare(personId: Long): Outcome = about(personId) { it.askToCompare(around) }

    /** Remove connection. */
    suspend fun remove(personId: Long): Outcome = tap { phone -> Asked.Ok(phone.sideOf(personId)?.let { phone.remove(it.channelId, around) } ?: phone) }

    private suspend fun about(personId: Long, step: (Side) -> Side): Outcome = tap { phone ->
        Asked.Ok(phone.sideOf(personId)?.let { phone.with(it.channelId, step(it)) } ?: phone)
    }

    private suspend fun tap(rule: (Phone) -> Asked): Outcome = quietly(rule).also(::report)

    private suspend fun quietly(rule: (Phone) -> Asked): Outcome = book.transaction {
        if (!book.hasAnyone()) return@transaction Outcome.Done
        val phone = book.load()
        keep(phone, rule(phone)).also { book.forgetFinished() }
    }

    // --- The rows ------------------------------------------------------------------------------

    private fun Phone.rowOf(it: Transaction): Row = sideOf(it.personId)?.rows?.get(it.uid)?.let { row -> it.toRow(row.kind) } ?: it.toRow()

    /** What a step did, row by row. An edited row keeps its uid: the screen may have read it before it got one. */
    private fun differences(phone: Phone, before: List<Transaction>, after: List<Transaction>): List<Written> {
        val old = before.associateBy { it.id }
        val new = after.associateBy { it.id }
        return (old.keys - new.keys).map { id -> Written(old.getValue(id).personId, phone.rowOf(old.getValue(id)), null) } +
            new.values.filter { old[it.id] != it }.sortedBy { it.id }.map { now ->
                val was = old[now.id]
                Written(now.personId, was?.let { phone.rowOf(it) }, phone.rowOf(if (was == null) now else now.copy(uid = was.uid)))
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
