package com.kg.merapaisa.sync

import com.kg.merapaisa.data.GroupDao
import com.kg.merapaisa.data.Person
import com.kg.merapaisa.data.PersonDao
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.data.normaliseCurrency
import com.kg.merapaisa.sync.rules.Agreed
import com.kg.merapaisa.sync.rules.Phone
import com.kg.merapaisa.sync.rules.Side
import com.kg.merapaisa.sync.rules.Stage
import com.kg.merapaisa.sync.rules.Surroundings
import com.kg.merapaisa.sync.rules.added
import com.kg.merapaisa.sync.rules.disputedCount
import com.kg.merapaisa.sync.rules.outside
import com.kg.merapaisa.sync.rules.remove
import com.kg.merapaisa.sync.rules.replaced
import com.kg.merapaisa.sync.rules.settleMoves
import com.kg.merapaisa.sync.rules.with
import com.kg.merapaisa.sync.store.Book
import com.kg.merapaisa.sync.store.ChannelRow
import com.kg.merapaisa.sync.store.GroupPayment
import com.kg.merapaisa.sync.store.NOBODY
import com.kg.merapaisa.sync.store.SyncDao
import com.kg.merapaisa.sync.store.toTransaction

/**
 * What a backup or a CSV means for the people this phone is connected with.
 *
 * The file is written as it always was. Then the two phones compare, so whatever it brought that the other one
 * hasn't got waits there for a yes, and whatever it left out is offered here.
 */
class Restoring(
    private val book: Book,
    private val dao: SyncDao,
    private val people: PersonDao,
    private val groups: GroupDao,
    private val around: Surroundings = ThisPhone
) {

    /** The entries that are out of the ledger because they are disputed. No file saved now has them. */
    suspend fun outside(): List<Transaction> = book.transaction {
        if (book.hasAnyone()) book.load().outside().map { (person, row) -> row.toTransaction(person) } else emptyList()
    }

    suspend fun disputedCount(): Int = book.transaction { if (book.hasAnyone()) book.load().disputedCount() else 0 }

    /** Who this phone is connected with, and so whose phone is asked about what a file brings. */
    suspend fun connected(): Set<Long> = book.transaction {
        if (book.hasAnyone()) book.load().sides.values.filter { it.connected && it.personId != NOBODY }.map { it.personId }.toSet() else emptySet()
    }

    /** [step] adds to the ledger, and changes nothing that was in it. */
    suspend fun adding(step: suspend () -> Unit) = book.transaction {
        if (!book.hasAnyone()) return@transaction step()
        val before = book.load()
        step()
        val written = book.load()
        val after = written.added(before, around)
        if (after != written) book.save(written, after)
    }

    /** [step] puts another ledger in the place of this one. Gives back who has nobody in it, as their phones call them. */
    suspend fun replacing(step: suspend () -> Unit): List<String> = book.transaction {
        if (!book.hasAnyone()) {
            step()
            return@transaction emptyList()
        }
        val before = book.load()
        val peopleBefore = people.getAllPersonsForBackup().associate { it.id to it.lasting }
        val groupsBefore = groups.getAllGroupsForBackup().associate { it.id to it.uid }
        step()
        findEveryone(before)

        val peopleNow = people.getAllPersonsForBackup().associate { it.lasting to it.id }
        val groupsNow = groups.getAllGroupsForBackup().associate { it.uid to it.id }
        val loaded = book.load()
        // Half of a disputed move stays out of the ledger, and comes back with the move, whoever it belongs to here.
        val aside = before.aside.values.mapNotNull { half -> peopleNow[peopleBefore[half.personId]]?.let { half.copy(personId = it) } }
        val written = loaded.copy(aside = aside.filter { half -> !loaded.has(half.personId, half.row.uid) }.associateBy { it.row.uid })
        val after = written.sides.values.fold(written) { phone, side ->
            phone.with(side.channelId, when {
                side.personId != NOBODY -> side.replaced(side.rows, side.cleared, around)
                    .paying { it.over({ id -> peopleNow[peopleBefore[id]] }, { id -> groupsNow[groupsBefore[id]] }) }
                // Nobody is left to settle it with, or to tell.
                !side.connected -> side.copy(stage = if (side.ended) Stage.Left else side.stage, agreed = Agreed(), undone = emptyList())
                // It waits until this person has said who they are. Until then nothing is applied or sent.
                else -> side
            })
        }.settleMoves(around)
        if (after != loaded) book.save(loaded, after)
        book.forgetFinished()
        dao.channels().filter { it.waitsForSomeone(after) }.map { it.peerName }
    }

    /**
     * Says who a connection is with, after a Replace left it with nobody. False when [personId] can't be them:
     * kept in another currency, or connected already.
     */
    suspend fun link(channelId: String, personId: Long): Boolean = book.transaction {
        val row = dao.channel(channelId) ?: return@transaction false
        val person = people.getPersonNow(personId) ?: return@transaction false
        if (!row.waitsForSomeone(book.load()) || person.isSelf || !row.fits(person) || dao.channels().any { it.personId == personId }) return@transaction false
        dao.updateChannel(row.copy(personId = personId, personUid = person.uid))
        val written = book.load()
        val side = written.sides.getValue(channelId)
        book.save(written, written.with(channelId, side.replaced(side.rows, side.cleared, around)).settleMoves(around))
        true
    }

    /** Removes a connection that waits like that, without anyone having been chosen. */
    suspend fun remove(channelId: String) = book.transaction {
        val phone = book.load()
        val row = dao.channel(channelId) ?: return@transaction
        if (!row.waitsForSomeone(phone)) return@transaction
        val side = phone.sides.getValue(channelId)
        book.save(phone, phone.with(channelId, side.copy(agreed = Agreed(), undone = emptyList(), outbox = side.outbox.filter { it.number > 0 })).remove(channelId, around))
    }

    /**
     * Finds everyone again in the ledger that has just been written: by the person's own lasting id, or in a file
     * from before there were any, by the entries they had.
     */
    private suspend fun findEveryone(before: Phone) {
        val free = people.getAllPersonsForBackup().filter { !it.isSelf }.associateBy { it.id }.toMutableMap()
        val waiting = dao.channels().filter { it.personId == null }.associateBy { it.channelId }.toMutableMap()
        suspend fun ChannelRow.isWith(person: Person) {
            dao.updateChannel(copy(personId = person.id, personUid = person.uid))
            free -= person.id
            waiting -= channelId
        }
        for (row in waiting.values.toList()) free.values.firstOrNull { it.uid == row.personUid && row.fits(it) }?.let { row.isWith(it) }

        val signs = people.getAllTransactionsNow().groupBy({ it.personId }, { it.uid to java.lang.Long.signum(it.amountMinor) })
        waiting.values.flatMap { row ->
            val had = before.sides.getValue(row.channelId).let { it.rows + it.shown.rows }.mapValues { java.lang.Long.signum(it.value.amountMinor) }
            free.values.filter { row.fits(it) }.map { person -> Triple(row, person, signs[person.id].orEmpty().count { (uid, sign) -> had[uid] == sign }) }
        }.filter { it.third > 0 }.sortedByDescending { it.third }.forEach { (row, person) ->
            if (row.channelId in waiting && person.id in free) row.isWith(person)
        }
    }

    private fun Phone.has(personId: Long, uid: String) = uid in (sideOf(personId)?.rows ?: ledgers[personId].orEmpty())

    private fun ChannelRow.fits(person: Person) = normaliseCurrency(currency) == normaliseCurrency(person.currency)
}

/** A connection that goes on, and has nobody in this ledger since a Replace. */
fun ChannelRow.waitsForSomeone(phone: Phone): Boolean = personId == null && phone.sides[channelId]?.waitsForSomeone == true

val Side.waitsForSomeone: Boolean get() = personId == NOBODY && connected

/** You are the same person in every ledger. */
private val Person.lasting: String get() = if (isSelf) "you" else uid

private fun Side.paying(change: (GroupPayment) -> GroupPayment?): Side = copy(
    agreed = agreed.copy(entries = agreed.entries.mapValues { (_, entry) ->
        if (entry.payment.isEmpty()) entry else entry.copy(payment = GroupPayment.read(entry.payment)?.let(change)?.write().orEmpty())
    })
)

/** The same payment where its group and its people have other ids now, or null where one of them is gone. */
private fun GroupPayment.over(person: (Long) -> Long?, group: (Long) -> Long?): GroupPayment? {
    return GroupPayment(
        expense.copy(groupId = group(expense.groupId) ?: return null, paidByPersonId = person(expense.paidByPersonId) ?: return null),
        person(toPersonId) ?: return null
    )
}
