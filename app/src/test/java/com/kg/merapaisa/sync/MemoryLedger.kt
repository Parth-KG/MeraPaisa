package com.kg.merapaisa.sync

import com.kg.merapaisa.data.AppliedPayload
import com.kg.merapaisa.data.Expense
import com.kg.merapaisa.data.ExpenseShare
import com.kg.merapaisa.data.Group
import com.kg.merapaisa.data.GroupDao
import com.kg.merapaisa.data.GroupMember
import com.kg.merapaisa.data.GroupSummary
import com.kg.merapaisa.data.OrphanedShare
import com.kg.merapaisa.data.Person
import com.kg.merapaisa.data.PersonAmount
import com.kg.merapaisa.data.PersonDao
import com.kg.merapaisa.data.PersonWithBalance
import com.kg.merapaisa.data.RETIRED_CLEARED
import com.kg.merapaisa.data.RetiredUid
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.sync.rules.Aside
import com.kg.merapaisa.sync.rules.Phone
import com.kg.merapaisa.sync.rules.Side
import com.kg.merapaisa.sync.rules.Surroundings
import com.kg.merapaisa.sync.store.Book
import com.kg.merapaisa.sync.store.AsideRow
import com.kg.merapaisa.sync.store.ChannelRow
import com.kg.merapaisa.sync.store.HistoryPartRow
import com.kg.merapaisa.sync.store.InviteRow
import com.kg.merapaisa.sync.store.LedgerKeeper
import com.kg.merapaisa.sync.store.MarkRow
import com.kg.merapaisa.sync.store.NOBODY
import com.kg.merapaisa.sync.store.OutboxRow
import com.kg.merapaisa.sync.store.SharedEntryRow
import com.kg.merapaisa.sync.store.SyncDao
import com.kg.merapaisa.sync.store.UndoneRow
import com.kg.merapaisa.sync.store.ledgersOf
import com.kg.merapaisa.sync.store.withLedger
import kotlinx.coroutines.flow.Flow
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

/** The tables, as one value, so that a transaction that fails is undone by putting the old one back. */
data class Tables(
    val persons: Map<Long, Person> = emptyMap(),
    val entries: Map<Int, Transaction> = emptyMap(),
    val retired: Map<Pair<Long, String>, RetiredUid> = emptyMap(),
    val groups: Map<Long, Group> = emptyMap(),
    val members: Set<GroupMember> = emptySet(),
    val expenses: Map<Long, Expense> = emptyMap(),
    val shares: Map<Pair<Long, Long>, ExpenseShare> = emptyMap(),
    val sides: Map<String, Side> = emptyMap(),
    val aside: Map<String, Aside> = emptyMap(),
    /** What is kept of a connection beside what the rules know: its keys, and who it is with. */
    val channels: Map<String, ChannelRow> = emptyMap(),
    val invites: Map<String, InviteRow> = emptyMap(),
    val last: Int = 0
)

/**
 * The ledger without a database, for running it many thousands of times over. The DAOs' own functions run
 * as they are, and only the queries under them are written again here.
 *
 * With [around], an entry the app makes gets the test's time and name, so that a run can be repeated.
 */
class MemoryLedger(private val around: Surroundings? = null) : PersonDao {
    var now = Tables()

    val groups: GroupDao = MemoryGroups(this)
    val book: Book = MemoryBook(this)
    val connections: SyncDao = MemorySyncDao(this)

    fun next(): Int = (now.last + 1).also { now = now.copy(last = it) }

    private val names = HashMap<String, String>()

    /** Entries that keep the name the app gave them, which a group's receipt goes by. */
    val inGroups = HashSet<String>()

    private fun Transaction.named(): Transaction {
        if (around == null || id != 0 || fromShare || uid in inGroups || !FRESH.matches(uid)) return this
        val name = names.getOrPut(uid) { around.newUid() }
        return copy(uid = name, moveId = names[moveId] ?: moveId, timestamp = time(timestamp))
    }

    /** The app's clock says some day before the test's, unless it had to go past an entry that is there. */
    fun time(told: Long): Long = maxOf(told, around?.now ?: told)

    fun insert(rows: List<Transaction>) {
        rows.forEach { require(it.personId in now.persons) { "nobody to write $it for" } }
        val placed = rows.map { if (it.id == 0) it.copy(id = next()) else it }
        now = now.copy(entries = now.entries + placed.associateBy { it.id })
    }

    fun delete(gone: (Transaction) -> Boolean) { now = now.copy(entries = now.entries.filterValues { !gone(it) }) }

    private val order = compareBy<Transaction>({ it.personId }, { it.timestamp }, { it.id })

    override suspend fun getAllTransactionsNow() = now.entries.values.sortedWith(order)
    override suspend fun uidsTaken(uids: List<String>) = now.entries.values.map { it.uid }.filter { it in uids }.distinct()
    override suspend fun getTransactionsForPersonNow(personId: Long) = now.entries.values.filter { it.personId == personId }.sortedWith(order)
    override suspend fun getBalanceNow(personId: Long) = now.entries.values.filter { it.personId == personId }.sumOf { it.amountMinor }
    override suspend fun insertTransaction(transaction: Transaction) = insertTransactions(listOf(transaction))
    override suspend fun insertTransactions(transactions: List<Transaction>) = insert(transactions.map { it.named() })
    override suspend fun deleteTransactionsForPerson(personId: Long) = delete { it.personId == personId }
    override suspend fun updateTransaction(transaction: Transaction) = updateTransactions(listOf(transaction))
    override suspend fun updateTransactions(transactions: List<Transaction>) {
        now = now.copy(entries = now.entries + transactions.filter { it.id in now.entries }.associateBy { it.id })
    }
    override suspend fun deleteTransaction(transactionId: Int) = delete { it.id == transactionId }
    override suspend fun getTransactionNow(transactionId: Int) = now.entries[transactionId]
    override suspend fun getLinkedEntriesNow() = now.entries.values.filter { it.moveId.isNotEmpty() }
    override suspend fun unlink(ids: List<Int>) = updateTransactions(ids.mapNotNull { now.entries[it] }.map { it.copy(moveId = "") })
    override suspend fun sumTypedHereSince(personId: Long, since: Long) =
        now.entries.values.filter { it.personId == personId && it.timestamp > since && !it.fromShare }.sumOf { it.amountMinor }

    override suspend fun insertRetiredUids(retired: List<RetiredUid>) {
        now = now.copy(retired = now.retired + retired.associateBy { it.personId to it.uid })
    }
    override suspend fun getRetiredUidsNow(personId: Long) = now.retired.values.filter { it.personId == personId }
    override suspend fun getAllRetiredUidsForBackup() = now.retired.values.sortedWith(compareBy({ it.personId }, { it.uid }))
    override suspend fun unretireUids(personId: Long, uids: List<String>) {
        now = now.copy(retired = now.retired - uids.map { personId to it }.toSet())
    }

    override suspend fun insertPerson(person: Person): Long {
        val id = if (person.id == 0L) next().toLong() + 100 else person.id
        now = now.copy(persons = now.persons + (id to person.copy(id = id)))
        return id
    }
    override suspend fun updatePerson(person: Person) { if (person.id in now.persons) now = now.copy(persons = now.persons + (person.id to person)) }
    override suspend fun deletePerson(person: Person) {
        val gone = now.expenses.values.filter { it.paidByPersonId == person.id }.map { it.id }.toSet()
        now = now.copy(
            persons = now.persons - person.id,
            entries = now.entries.filterValues { it.personId != person.id },
            retired = now.retired.filterValues { it.personId != person.id },
            members = now.members.filter { it.personId != person.id }.toSet(),
            expenses = now.expenses - gone,
            shares = now.shares.filterValues { it.personId != person.id && it.expenseId !in gone },
            aside = now.aside.filterValues { it.personId != person.id },
            sides = now.sides.mapValues { (_, side) -> if (side.personId == person.id) side.copy(personId = NOBODY) else side },
            invites = now.invites.filterValues { it.personId != person.id }
        )
    }
    override suspend fun getPersonNow(personId: Long) = now.persons[personId]
    override suspend fun getSelf() = now.persons.values.firstOrNull { it.isSelf }
    override suspend fun countOthers() = now.persons.values.count { !it.isSelf }
    override suspend fun nextSortOrder() = (now.persons.values.filter { !it.isSelf }.maxOfOrNull { it.sortOrder } ?: -1) + 1
    override suspend fun setLastSharedAt(personId: Long, timestamp: Long) { now.persons[personId]?.let { updatePerson(it.copy(lastSharedAt = timestamp)) } }

    override suspend fun orphanedSharesOf(personId: Long) = now.shares.values.filter { it.personId == personId }
        .map { it to now.expenses.getValue(it.expenseId) }.filter { it.second.paidByPersonId != personId }
        .map { (share, expense) -> OrphanedShare(expense.id, expense.paidByPersonId, share.shareMinor) }
    override suspend fun shareOf(expenseId: Long, personId: Long) = now.shares[expenseId to personId]?.shareMinor
    override suspend fun putShare(share: ExpenseShare) { now = now.copy(shares = now.shares + ((share.expenseId to share.personId) to share)) }

    override fun getPersonsWithBalances(): Flow<List<PersonWithBalance>> = unused()
    override suspend fun getPersonsWithBalancesNow(): List<PersonWithBalance> = unused()
    override fun getTransactionsForPerson(personId: Long): Flow<List<Transaction>> = unused()
    override fun getTransactionCount(personId: Long): Flow<Int> = unused()
    override fun selfIdFlow(): Flow<Long?> = unused()
    override suspend fun setPhoto(personId: Long, path: String): Unit = unused()
    override fun getLinkedEntries(): Flow<List<Transaction>> = unused()
    override suspend fun getTransactionsSinceNow(personId: Long, since: Long): List<Transaction> = unused()
    override suspend fun getAppliedPayload(payloadId: String): AppliedPayload? = unused()
    override suspend fun insertAppliedPayload(record: AppliedPayload): Unit = unused()
    override suspend fun getAllPersonsForBackup() = now.persons.values.sortedBy { it.id }
    override suspend fun getAllAppliedPayloadsForBackup(): List<AppliedPayload> = emptyList()
    override suspend fun insertPersons(persons: List<Person>) = persons.forEach { insertPerson(it) }
    override suspend fun insertAppliedPayloads(records: List<AppliedPayload>): Unit = unused()
    override suspend fun deleteAllPersons() = now.persons.values.toList().forEach { deletePerson(it) }
    override suspend fun deleteAllTransactions() = delete { true }
    override suspend fun deleteAllAppliedPayloads() {}

    private companion object {
        /** What `newEntryUid` gives. */
        val FRESH = Regex("[0-9a-f]{16}")
    }
}

private fun unused(): Nothing = error("no test asks for this")

private class MemoryGroups(private val ledger: MemoryLedger) : GroupDao {
    private var now by ledger::now

    override suspend fun insertGroup(group: Group): Long {
        val id = if (group.id == 0L) ledger.next().toLong() else group.id
        now = now.copy(groups = now.groups + (id to group.copy(id = id)))
        return id
    }
    override suspend fun updateGroup(group: Group) { now = now.copy(groups = now.groups + (group.id to group)) }
    override suspend fun deleteGroup(groupId: Long) {
        deleteExpenses(now.expenses.values.filter { it.groupId == groupId }.map { it.id })
        now = now.copy(groups = now.groups - groupId, members = now.members.filter { it.groupId != groupId }.toSet())
    }
    override suspend fun addMembers(members: List<GroupMember>) { now = now.copy(members = now.members + members) }
    override suspend fun removeMember(groupId: Long, personId: Long) { now = now.copy(members = now.members - GroupMember(groupId, personId)) }
    override suspend fun getMemberIds(groupId: Long) = memberIdsNow(groupId)
    override suspend fun memberIdsNow(groupId: Long) = now.members.filter { it.groupId == groupId }.map { it.personId }.sorted()
    override suspend fun currencyNow(groupId: Long) = now.groups[groupId]?.currency
    override suspend fun simplifyNow(groupId: Long) = now.groups[groupId]?.simplifyDebts
    override suspend fun insertExpense(expense: Expense): Long {
        val id = ledger.next().toLong()
        now = now.copy(expenses = now.expenses + (id to expense.copy(id = id)))
        return id
    }
    override suspend fun insertShares(shares: List<ExpenseShare>) {
        now = now.copy(shares = now.shares + shares.associateBy { it.expenseId to it.personId })
    }
    override suspend fun updateExpenseRow(expense: Expense) { now = now.copy(expenses = now.expenses + (expense.id to expense)) }
    override suspend fun deleteExpense(expenseId: Long) = deleteExpenses(listOf(expenseId))
    override suspend fun deleteExpenses(expenseIds: List<Long>) {
        now = now.copy(expenses = now.expenses - expenseIds.toSet(), shares = now.shares.filterValues { it.expenseId !in expenseIds })
    }
    override suspend fun deleteSharesFor(expenseId: Long) { now = now.copy(shares = now.shares.filterValues { it.expenseId != expenseId }) }
    override suspend fun deleteShare(expenseId: Long, personId: Long) { now = now.copy(shares = now.shares - (expenseId to personId)) }
    override suspend fun expenseNow(expenseId: Long) = now.expenses[expenseId]
    override suspend fun countExpenses(uid: String) = now.expenses.values.count { it.uid == uid }
    override suspend fun deleteExpenseByUid(uid: String) = deleteExpenses(now.expenses.values.filter { it.uid == uid }.map { it.id })
    override suspend fun expensesNow(groupId: Long) = now.expenses.values.filter { it.groupId == groupId }
    override suspend fun sharesNow(groupId: Long) = now.shares.values.filter { now.expenses.getValue(it.expenseId).groupId == groupId }
    override suspend fun paidCountInGroup(groupId: Long, personId: Long) = expensesNow(groupId).count { it.paidByPersonId == personId }
    override suspend fun shareCountInGroup(groupId: Long, personId: Long) = sharesNow(groupId).count { it.personId == personId }
    override suspend fun insertLedgerEntries(entries: List<Transaction>) {
        ledger.inGroups += entries.map { it.uid }
        ledger.insert(entries.map { it.copy(timestamp = ledger.time(it.timestamp)) })
    }
    override suspend fun deleteLedgerEntries(uids: List<String>) = ledger.delete { it.uid in uids }

    override fun getGroups(): Flow<List<Group>> = unused()
    override fun getGroupSummaries(selfId: Long): Flow<List<GroupSummary>> = unused()
    override fun getArchivedGroupSummaries(selfId: Long): Flow<List<GroupSummary>> = unused()
    override suspend fun setArchived(groupId: Long, archived: Boolean): Unit = unused()
    override fun getGroup(groupId: Long): Flow<Group?> = unused()
    override suspend fun setSimplifyDebts(groupId: Long, simplify: Boolean): Unit = unused()
    override fun getMembers(groupId: Long): Flow<List<Person>> = unused()
    override fun getSharesForGroup(groupId: Long): Flow<List<ExpenseShare>> = unused()
    override fun getExpenses(groupId: Long): Flow<List<Expense>> = unused()
    override fun expenseCountPaidBy(personId: Long): Flow<Int> = unused()
    override suspend fun countGroups(): Int = unused()
    override fun expenseCountSharedBy(personId: Long): Flow<Int> = unused()
    override suspend fun paidByMember(groupId: Long): List<PersonAmount> = unused()
    override suspend fun owedByMember(groupId: Long): List<PersonAmount> = unused()
    override suspend fun getAllGroupsForBackup() = now.groups.values.toList()
    override suspend fun getAllGroupMembersForBackup() = now.members.toList()
    override suspend fun getAllExpensesForBackup() = now.expenses.values.toList()
    override suspend fun getAllExpenseSharesForBackup() = now.shares.values.toList()
    override suspend fun insertGroups(groups: List<Group>) = groups.forEach { insertGroup(it) }
    override suspend fun insertExpenses(expenses: List<Expense>) { now = now.copy(expenses = now.expenses + expenses.associateBy { it.id }) }
    override suspend fun deleteAllGroups() = now.groups.keys.toList().forEach { deleteGroup(it) }
}

/** The connections as plain data. The entries are in the ledger and nowhere else, as they are in the app. */
private class MemoryBook(private val ledger: MemoryLedger) : Book {
    private var now by ledger::now
    private val keeper = LedgerKeeper(ledger, ledger.groups)

    override suspend fun <T> transaction(step: suspend () -> T): T {
        val before = now
        try {
            return step()
        } catch (e: Throwable) {
            now = before
            throw e
        }
    }

    override suspend fun hasAnyone() = now.sides.isNotEmpty()

    override suspend fun load(): Phone {
        keeper.nameApart()
        val entries = ledger.getAllTransactionsNow().groupBy { it.personId }
        val sides = now.sides.mapValues { (_, side) ->
            val person = side.personId.takeIf { it in now.persons } ?: NOBODY
            side.copy(
                personId = person,
                cleared = now.retired.values.filter { it.personId == person && it.reason == RETIRED_CLEARED }.map { it.uid }.toSet()
            ).withLedger(entries[person].orEmpty())
        }
        return Phone(sides, ledgersOf(entries.values.flatten(), sides.values.map { it.personId }.toSet()), now.aside)
    }

    override suspend fun save(before: Phone, after: Phone) {
        keeper.save(before, after)
        now = now.copy(sides = after.sides.mapValues { it.value.copy(rows = emptyMap(), cleared = emptySet()) }, aside = after.aside)
    }

    override suspend fun forgetFinished() {
        val finished = now.channels.filter { (id, row) -> row.wrappedKey.isEmpty() && now.sides.getValue(id).finished }.keys
        now = now.copy(channels = now.channels - finished, sides = now.sides - finished)
    }
}

/** What the engine asks for directly. The rest goes through [MemoryBook]. */
private class MemorySyncDao(private val ledger: MemoryLedger) : SyncDao {
    private var now by ledger::now

    override suspend fun hasAnyone() = now.sides.isNotEmpty()
    override suspend fun channels() = now.channels.values.map { it.asOf(now.sides.getValue(it.channelId)) }
    override suspend fun channel(channelId: String) = channels().firstOrNull { it.channelId == channelId }
    private fun ChannelRow.asOf(side: Side) = copy(personId = side.personId.takeIf { it in now.persons }, stage = side.stage.name)
    override suspend fun insertChannel(channel: ChannelRow) {
        now = now.copy(
            channels = now.channels + (channel.channelId to channel),
            sides = now.sides + (channel.channelId to Side(channel.channelId, channel.personId!!, channel.inviter))
        )
    }
    override suspend fun setNotify(personId: Long, on: Boolean) {
        now = now.copy(channels = now.channels.mapValues { (id, it) -> if (now.sides.getValue(id).personId == personId) it.copy(notify = on) else it })
    }
    override suspend fun updateChannel(channel: ChannelRow) {
        val side = now.sides.getValue(channel.channelId).copy(personId = channel.personId ?: NOBODY)
        now = now.copy(channels = now.channels + (channel.channelId to channel), sides = now.sides + (channel.channelId to side))
    }
    override suspend fun deleteChannel(channelId: String) { now = now.copy(channels = now.channels - channelId, sides = now.sides - channelId) }
    override suspend fun invites() = now.invites.values.filter { it.personId in now.persons }
    override suspend fun invite(inviteId: String) = invites().firstOrNull { it.inviteId == inviteId }
    override suspend fun insertInvite(invite: InviteRow) {
        check(invite.personId in now.persons && invite.inviteId !in now.invites)
        now = now.copy(invites = now.invites + (invite.inviteId to invite))
    }
    override suspend fun updateInvite(invite: InviteRow) { if (invite(invite.inviteId) != null) now = now.copy(invites = now.invites + (invite.inviteId to invite)) }
    override suspend fun deleteInvite(inviteId: String) { now = now.copy(invites = now.invites - inviteId) }
    override fun watchInvites(): Flow<List<InviteRow>> = unused()
    override fun watchChannels(): Flow<List<ChannelRow>> = unused()
    override suspend fun outboxCount() = now.sides.values.sumOf { it.outbox.size }
    override suspend fun outbox() = now.sides.values.flatMap { side ->
        side.outbox.map { OutboxRow(channelId = side.channelId, envelopeId = it.envelopeId, body = "", urgent = it.urgent, createdAt = 0) }
    }

    override fun outboxCounts(): Flow<Int> = unused()
    override suspend fun entries(): List<SharedEntryRow> = unused()
    override suspend fun putEntries(entries: List<SharedEntryRow>): Unit = unused()
    override suspend fun deleteEntry(channelId: String, uid: String): Unit = unused()
    override suspend fun marks(): List<MarkRow> = unused()
    override suspend fun putMarks(marks: List<MarkRow>): Unit = unused()
    override suspend fun deleteMark(channelId: String, localUid: String): Unit = unused()
    override suspend fun undone(): List<UndoneRow> = unused()
    override suspend fun putUndone(undone: List<UndoneRow>): Unit = unused()
    override suspend fun deleteUndone(channelId: String, changeId: String): Unit = unused()
    override suspend fun aside(): List<AsideRow> = unused()
    override suspend fun putAside(halves: List<AsideRow>): Unit = unused()
    override suspend fun deleteAside(uid: String): Unit = unused()
    override suspend fun history(): List<HistoryPartRow> = unused()
    override suspend fun putHistory(parts: List<HistoryPartRow>): Unit = unused()
    override suspend fun deleteHistory(channelId: String, mine: Boolean): Unit = unused()
    override suspend fun insertOutbox(messages: List<OutboxRow>): Unit = unused()
    override suspend fun changeOutbox(envelopeId: String, body: String, own: String, taken: Boolean, number: Long, tally: String): Unit = unused()
    override suspend fun deleteOutbox(envelopeId: String): Unit = unused()
}

/** Nothing in memory ever waits, so a step is done as soon as it has begun. */
object AtOnce : Runner {
    override fun <T> run(step: suspend () -> T): T {
        var result: Result<T>? = null
        step.startCoroutine(Continuation(EmptyCoroutineContext) { result = it })
        return result!!.getOrThrow()
    }
}

/** A phone whose ledger and connections are in memory. */
fun memoryHome(around: Surroundings): Home {
    val ledger = MemoryLedger(around)
    return Home(ledger, ledger.groups, ledger.book, around, AtOnce, close = { ledger.connections.deleteChannel(it) }) { channelId, personId, inviter ->
        ledger.now = ledger.now.copy(sides = ledger.now.sides + (channelId to Side(channelId, personId, inviter)))
    }
}
