package com.kg.merapaisa.sync

import com.kg.merapaisa.data.GroupDao
import com.kg.merapaisa.data.OPENING_UID_PREFIX
import com.kg.merapaisa.data.PersonDao
import com.kg.merapaisa.data.RETIRED_CLEARED
import com.kg.merapaisa.data.RetiredUid
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.repository.GroupRepository
import com.kg.merapaisa.repository.PersonRepository
import com.kg.merapaisa.sync.pairing.lastWith
import com.kg.merapaisa.sync.rules.Phone
import com.kg.merapaisa.sync.rules.Row
import com.kg.merapaisa.sync.rules.Side
import com.kg.merapaisa.sync.rules.Surroundings
import com.kg.merapaisa.sync.rules.following
import com.kg.merapaisa.sync.rules.with
import com.kg.merapaisa.sync.store.Book
import com.kg.merapaisa.sync.store.NOBODY
import com.kg.merapaisa.sync.store.toTransaction
import com.kg.merapaisa.sync.wire.Kind

/** How a test waits for what the database does, or doesn't, when there is none. */
interface Runner { fun <T> run(step: suspend () -> T): T }

/**
 * One phone in a test: its ledger, its groups and its connections, kept in memory or in a real database,
 * and the app's own repositories over them.
 */
class Home(
    val people: PersonDao,
    val groups: GroupDao,
    kept: Book,
    private val around: Surroundings,
    private val runner: Runner,
    private val close: suspend (channelId: String) -> Unit,
    private val open: suspend (channelId: String, personId: Long, inviter: Boolean) -> Unit
) {
    val book = CheckedBook(kept)
    var told: Outcome = Outcome.Done
    val gate = Gate(people, groups, book, around) { told = it }

    val ledger = PersonRepository(people, gate = gate)
    val trips = GroupRepository(groups, people, gate = gate)

    /** The same ledger as the app had it before anyone could connect. */
    private val unconnected = PersonRepository(people)

    fun <T> run(step: suspend () -> T): T = runner.run(step)

    fun load(): Phone = run { book.transaction { book.load() } }

    /** Every entry as it would be after [step] if nobody were connected. None of it is kept. */
    fun without(step: suspend PersonRepository.() -> Unit): List<Transaction> = run {
        try {
            book.transaction {
                unconnected.step()
                throw Undone(people.getAllTransactionsNow())
            }
        } catch (undone: Undone) {
            undone.entries
        }
    }

    fun connect(side: Side) = run {
        book.transaction {
            if (side.rows.isNotEmpty()) people.insertTransactions(side.rows.values.map { it.toTransaction(side.personId) })
            people.insertRetiredUids(side.cleared.map { RetiredUid(side.personId, it, RETIRED_CLEARED, 0) })
            open(side.channelId, side.personId, side.inviter)
        }
    }

    /** A new connection with someone takes the place of the last one, as [com.kg.merapaisa.sync.pairing.Pairing] does it. */
    fun connectAgain(channelId: String, personId: Long, inviter: Boolean, greet: (Side) -> Side) = run {
        book.transaction {
            val last = book.lastWith(personId, around)?.also { close(it.channelId) }
            open(channelId, personId, inviter)
            val phone = book.load()
            val side = phone.sides.getValue(channelId).let { if (last == null) it else it.following(last) }
            book.save(phone, phone.with(channelId, if (inviter) greet(side) else side))
        }
    }

    private class Undone(val entries: List<Transaction>) : Quiet()
}

/** The phone died with a step all written and nothing of it committed. */
class Died : Quiet()

abstract class Quiet : RuntimeException() {
    override fun fillInStackTrace(): Throwable = this
}

/** Reads back everything that is written, since a thing that isn't stored is forgotten when the app closes. */
class CheckedBook(private val kept: Book) : Book by kept {
    var dies = false

    override suspend fun save(before: Phone, after: Phone) {
        kept.save(before, after)
        val stored = kept.load()
        val expected = after.asStored()
        if (stored.asStored() != expected) throw AssertionError("not all of it was stored: ${firstDifference(expected, stored.asStored())}")
        if (dies) throw Died()
    }

    private fun firstDifference(wanted: Phone, stored: Phone): String {
        if (wanted.aside != stored.aside) return "aside ${wanted.aside}\nis ${stored.aside}"
        for ((person, rows) in wanted.ledgers) if (stored.ledgers[person] != rows) return "ledger $person $rows\nis ${stored.ledgers[person]}"
        for ((id, side) in wanted.sides) {
            val now = stored.sides[id] ?: return "$id is gone"
            if (side.rows != now.rows) return "rows of $id ${side.rows.values - now.rows.values.toSet()}\nis ${now.rows.values - side.rows.values.toSet()}"
            if (side.agreed != now.agreed) return "agreed on $id ${side.agreed.entries.values - now.agreed.entries.values.toSet()}\nis ${now.agreed.entries.values - side.agreed.entries.values.toSet()}"
            if (side != now) return "$side\nis $now"
        }
        for ((person, rows) in stored.ledgers) if (rows != wanted.ledgers[person]) {
            return "ledger $person ${wanted.ledgers[person]}\nis $rows"
        }
        return "$wanted\nis $stored"
    }
}

/**
 * What kind of entry a row is, is stored with the entries both phones have and nowhere else. For any other
 * row it shows by itself.
 */
private fun Phone.asStored(): Phone {
    fun Row.plainly() = copy(kind = if (moveId.isNotEmpty()) Kind.Move else if (uid.startsWith(OPENING_UID_PREFIX)) Kind.Opening else Kind.Plain)
    return copy(
        sides = sides.mapValues { (_, side) ->
            val shared = side.shown.rows.mapValues { it.value.kind }
            // Nothing is written for someone who has been deleted, whatever still arrives for them.
            if (side.personId == NOBODY) side.copy(rows = emptyMap())
            else side.copy(rows = side.rows.mapValues { (uid, row) -> shared[uid]?.let { row.copy(kind = it) } ?: row.plainly() })
        },
        ledgers = ledgers.filterValues { it.isNotEmpty() }.mapValues { (_, rows) -> rows.mapValues { it.value.plainly() } }
    )
}
