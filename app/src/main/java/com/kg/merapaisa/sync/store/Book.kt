package com.kg.merapaisa.sync.store

import com.kg.merapaisa.data.Expense
import com.kg.merapaisa.data.GroupDao
import com.kg.merapaisa.data.JsonObject
import com.kg.merapaisa.data.OPENING_UID_PREFIX
import com.kg.merapaisa.data.PersonDao
import com.kg.merapaisa.data.RETIRED_DELETED
import com.kg.merapaisa.data.RetiredUid
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.data.json
import com.kg.merapaisa.data.jsonObject
import com.kg.merapaisa.data.newEntryUid
import com.kg.merapaisa.data.parseJson
import com.kg.merapaisa.data.writeCompactJson
import com.kg.merapaisa.sync.rules.Dispute
import com.kg.merapaisa.sync.rules.Phone
import com.kg.merapaisa.sync.rules.Row
import com.kg.merapaisa.sync.rules.Side
import com.kg.merapaisa.sync.wire.Kind

/**
 * Where this phone keeps what it knows about connections: the database, or a test's memory.
 *
 * A step is always the same: load, let a rule make the next [Phone] of it, and save what is different,
 * all in one [transaction]. A phone that dies in between is left with the whole step or none of it.
 */
interface Book {
    suspend fun <T> transaction(step: suspend () -> T): T

    /** False until the first connection, and then nothing below is ever asked for. */
    suspend fun hasAnyone(): Boolean

    /** Everything, the ledgers of people who aren't connected included. */
    suspend fun load(): Phone

    suspend fun save(before: Phone, after: Phone)

    /** Lets go of every connection that is [Side.finished], once the relay knows that it is over. */
    suspend fun forgetFinished()
}

/** A connection whose person is gone: deleted, or replaced by a backup. Nothing is written for it. */
const val NOBODY = -1L

/** The rules' side of the ledger itself: `transactions`, `retired_uids`, and a group's payment. */
class LedgerKeeper(private val people: PersonDao, private val groups: GroupDao) {

    /**
     * Gives a second entry with the same uid on one person a new one. An old backup restored twice can
     * leave two, and everything about a connection goes by uid.
     */
    suspend fun nameApart() {
        val seen = HashSet<Pair<Long, String>>()
        people.getAllTransactionsNow()
            .filter { it.uid.isEmpty() || !seen.add(it.personId to it.uid) }
            .forEach { people.updateTransaction(it.copy(uid = newEntryUid())) }
    }

    /** Writes the ledgers as they are in [after], where that isn't how they are in [before]. */
    suspend fun save(before: Phone, after: Phone) {
        val was = before.byPerson()
        for ((personId, rows) in after.byPerson()) {
            val old = was[personId].orEmpty()
            if (personId == NOBODY || rows == old || people.getPersonNow(personId) == null) continue
            val gone = old.keys - rows.keys
            val changed = rows.values.filter { old[it.uid].let { row -> row != null && row != it } }
            val new = rows.values.filter { it.uid !in old }
            if (gone.isNotEmpty() || changed.isNotEmpty()) {
                val stored = people.getTransactionsForPersonNow(personId).associateBy { it.uid }
                val left = gone.mapNotNull { stored[it] }
                // A link sent later must not bring it back, and one that counts it as cleared stays so.
                val retired = people.getRetiredUidsNow(personId).map { it.uid }.toSet()
                people.retire(left.filter { it.uid !in retired }, RETIRED_DELETED)
                left.forEach { people.deleteTransaction(it.id) }
                people.updateTransactions(changed.mapNotNull { row -> stored[row.uid]?.let { row.toTransaction(personId, it.id) } })
            }
            if (new.isNotEmpty()) {
                // One that stopped counting and counts again was retired when it went.
                val back = people.getRetiredUidsNow(personId).filter { it.reason == RETIRED_DELETED }.map { it.uid }.intersect(new.map { it.uid }.toSet())
                if (back.isNotEmpty()) people.unretireUids(personId, back.toList())
                people.insertTransactions(new.map { it.toTransaction(personId) })
            }
        }
        payGroups(before, after)
        after.sides.values.filter { it.ended }.forEach { side -> before.sides[side.channelId]?.takeIf { !it.ended }?.let { sharedUpTo(it) } }
    }

    /** An update link sent after a connection has ended starts where that stopped, so it leaves out what they have. */
    private suspend fun sharedUpTo(side: Side) {
        val person = people.getPersonNow(side.personId) ?: return
        val newest = side.shown.rows.values.maxOfOrNull { it.timestamp } ?: return
        if (newest > person.lastSharedAt) people.setLastSharedAt(person.id, newest)
    }

    private fun Phone.byPerson(): Map<Long, Map<String, Row>> = ledgers + sides.values.associate { it.personId to it.rows }

    /**
     * What Move to your ledger wrote in the group goes with its entry. When that is disputed and then taken
     * back, the payment goes too, so the debt is in the group again instead of nowhere.
     */
    private suspend fun payGroups(before: Phone, after: Phone) {
        for (side in after.sides.values.filter { it.personId != NOBODY }) {
            val was = before.sides[side.channelId]?.shown?.entries.orEmpty().filterValues { it.payment.isNotEmpty() }
            val now = side.shown.entries.filterValues { it.payment.isNotEmpty() }
            (was - now.keys).values.filter { it.dispute == Dispute.Entry && it.localUid !in side.rows }
                .mapNotNull { GroupPayment.read(it.payment) }
                .forEach { groups.deleteExpenseByUid(it.expense.uid) }
            (now - was.keys).values.mapNotNull { GroupPayment.read(it.payment) }
                // Nothing is left to pay where the group, or someone's place in it, has gone meanwhile.
                .filter { groups.countExpenses(it.expense.uid) == 0 && groups.currencyNow(it.expense.groupId) != null }
                .forEach { groups.recordPayment(it.expense, it.toPersonId) }
        }
    }
}

fun Row.toTransaction(personId: Long, id: Int = 0) = Transaction(
    id = id, personId = personId, amountMinor = amountMinor, timestamp = timestamp, note = note, uid = uid,
    fromShare = fromPeer, paidByUpi = byUpi, moveId = moveId
)

/** [shared] is what both phones agreed it is, for an entry they both count. Otherwise it shows by itself. */
fun Transaction.toRow(shared: Kind? = null) = Row(
    uid = uid, amountMinor = amountMinor, timestamp = timestamp, note = note,
    kind = shared ?: when {
        moveId.isNotEmpty() -> Kind.Move
        uid.startsWith(OPENING_UID_PREFIX) -> Kind.Opening
        else -> Kind.Plain
    },
    moveId = moveId, byUpi = paidByUpi, fromPeer = fromShare
)

/** The payment that cancels one pair in a group, kept with the entry it belongs to. */
data class GroupPayment(val expense: Expense, val toPersonId: Long) {

    fun write(): String = writeCompactJson(
        jsonObject(
            "group" to expense.groupId.json(), "uid" to expense.uid.json(), "for" to expense.description.json(),
            "amount" to expense.amountMinor.json(), "by" to expense.paidByPersonId.json(), "to" to toPersonId.json(),
            "time" to expense.timestamp.json()
        )
    )

    companion object {
        fun read(text: String): GroupPayment? {
            val json = if (text.isEmpty()) return null else parseJson(text) as? JsonObject ?: return null
            return GroupPayment(
                Expense(
                    groupId = json.long("group") ?: return null,
                    description = json.string("for").orEmpty(),
                    amountMinor = json.long("amount") ?: return null,
                    paidByPersonId = json.long("by") ?: return null,
                    timestamp = json.long("time") ?: return null,
                    isSettlement = true,
                    uid = json.string("uid") ?: return null
                ),
                json.long("to") ?: return null
            )
        }
    }
}

/** The rows of [transactions] that aren't a connected person's, by whose they are. */
internal fun ledgersOf(transactions: List<Transaction>, connected: Set<Long>): Map<Long, Map<String, Row>> =
    transactions.filter { it.personId !in connected }.groupBy { it.personId }
        .mapValues { (_, theirs) -> theirs.associate { it.uid to it.toRow() } }

/**
 * The connection with the ledger under it. What an entry is doesn't always show by itself: the other
 * person's half of a move looks like any other.
 */
internal fun Side.withLedger(entries: List<Transaction>): Side =
    shown.rows.let { shown -> copy(rows = entries.associate { it.uid to it.toRow(shown[it.uid]?.kind) }) }
