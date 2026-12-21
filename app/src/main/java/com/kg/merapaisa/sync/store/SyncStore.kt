package com.kg.merapaisa.sync.store

import androidx.room.withTransaction
import com.kg.merapaisa.data.AppDatabase
import com.kg.merapaisa.data.JsonArray
import com.kg.merapaisa.data.JsonNumber
import com.kg.merapaisa.data.JsonObject
import com.kg.merapaisa.data.JsonString
import com.kg.merapaisa.data.JsonValue
import com.kg.merapaisa.data.RETIRED_CLEARED
import com.kg.merapaisa.data.json
import com.kg.merapaisa.data.jsonArray
import com.kg.merapaisa.data.jsonObject
import com.kg.merapaisa.data.parseJson
import com.kg.merapaisa.data.writeCompactJson
import com.kg.merapaisa.sync.rules.Agreed
import com.kg.merapaisa.sync.rules.Aside
import com.kg.merapaisa.sync.rules.By
import com.kg.merapaisa.sync.rules.Compared
import com.kg.merapaisa.sync.rules.Dispute
import com.kg.merapaisa.sync.rules.Mark
import com.kg.merapaisa.sync.rules.Outgoing
import com.kg.merapaisa.sync.rules.Own
import com.kg.merapaisa.sync.rules.OwnHistory
import com.kg.merapaisa.sync.rules.Phone
import com.kg.merapaisa.sync.rules.Row
import com.kg.merapaisa.sync.rules.Shared
import com.kg.merapaisa.sync.rules.Side
import com.kg.merapaisa.sync.rules.Stage
import com.kg.merapaisa.sync.rules.Undone
import com.kg.merapaisa.sync.rules.Version
import com.kg.merapaisa.sync.wire.HistoryEntry
import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.Message
import com.kg.merapaisa.sync.wire.Op
import com.kg.merapaisa.sync.wire.Reading
import com.kg.merapaisa.sync.wire.Tally
import com.kg.merapaisa.sync.wire.What
import com.kg.merapaisa.sync.wire.decodeMessage
import com.kg.merapaisa.sync.wire.encodeMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * The [Book] in the app's database: the rules' plain data, put together from the tables and written back.
 *
 * The names of the rules' enums are what is stored, so renaming one needs a migration.
 */
class SyncStore(private val db: AppDatabase) : Book {

    private val dao = db.syncDao()
    private val people = db.personDao()
    private val ledger = LedgerKeeper(people, db.groupDao())

    override suspend fun <T> transaction(step: suspend () -> T): T = db.withTransaction { step() }

    override suspend fun hasAnyone(): Boolean = dao.hasAnyone()

    // -----------------------------------------------------------------------------------------
    // Reading
    // -----------------------------------------------------------------------------------------

    override suspend fun load(): Phone {
        ledger.nameApart()
        val channels = dao.channels()
        val transactions = people.getAllTransactionsNow().groupBy { it.personId }
        val cleared = people.getAllRetiredUidsForBackup().filter { it.reason == RETIRED_CLEARED }.groupBy({ it.personId }, { it.uid })
        val entries = dao.entries().groupBy { it.channelId }
        val marks = dao.marks().groupBy { it.channelId }
        val undone = dao.undone().groupBy { it.channelId }
        val history = dao.history().groupBy { it.channelId to it.mine }
        val outbox = dao.outbox().groupBy { it.channelId }

        val sides = channels.associate { row ->
            val id = row.channelId
            val shared = entries[id].orEmpty().associate { it.uid to it.toShared() }
            // One its own reader refuses could never be sent, and would stop every turn and every write for good.
            val waiting = outbox[id].orEmpty().mapNotNull { it.toOutgoing() }
            id to Side(
                channelId = id,
                personId = row.personId ?: NOBODY,
                inviter = row.inviter,
                stage = Stage.valueOf(row.stage),
                cleared = row.personId?.let { cleared[it] }.orEmpty().toSet(),
                agreed = Agreed(shared, row.squaredByMe, row.squaredByThem),
                marks = marks[id].orEmpty().filter { it.mark.isNotEmpty() }.associate { it.localUid to Mark.valueOf(it.mark) },
                names = marks[id].orEmpty().filter { it.name.isNotEmpty() }.associate { it.localUid to it.name },
                outbox = waiting,
                undone = undone[id].orEmpty().map { Undone(it.changeId, What.entries.first { what -> what.code == it.what }, it.uid, it.at) },
                cursor = row.cursorSeq,
                sent = row.sentCount,
                heard = row.peerCount,
                start = row.startSeq,
                ownHistory = history[id to true]?.let { parts -> readOwn(parts.map { it.body }) },
                peerHistory = history[id to false].orEmpty().associate { it.part to readOp(it.body) as Op.History },
                fresh = readNames(row.fresh).toSet(),
                tallies = readTallies(row.tallies),
                wantsCompare = row.wantsCompare,
                comparedAt = row.comparedAt,
                compared = readCompared(row.compared),
                heardAt = row.lastHeardAt,
                newer = row.newer
            ).withLedger(row.personId?.let { transactions[it] }.orEmpty())
        }
        return Phone(
            sides = sides,
            ledgers = ledgersOf(transactions.values.flatten(), channels.mapNotNull { it.personId }.toSet()),
            aside = dao.aside().associate { it.uid to Aside(it.personId, readRow(it.row)!!, it.turn) }
        )
    }

    /** For the screens: everything again, each time any of it changes. Null with nobody connected. */
    fun watch(): Flow<Phone?> = db.invalidationTracker.createFlow(*WATCHED)
        .conflate()
        .map { if (hasAnyone()) transaction { load() } else null }
        .distinctUntilChanged()

    // -----------------------------------------------------------------------------------------
    // Writing
    // -----------------------------------------------------------------------------------------

    override suspend fun save(before: Phone, after: Phone) {
        ledger.save(before, after)
        for ((id, side) in after.sides) save(before.sides.getValue(id), side)
        (before.aside.keys - after.aside.keys).forEach { dao.deleteAside(it) }
        after.aside.filter { (uid, half) -> before.aside[uid] != half }
            .map { (uid, half) -> AsideRow(uid, half.personId, half.turn, writeRow(half.row)) }
            .ifSome { dao.putAside(it) }
    }

    override suspend fun forgetFinished() {
        val told = dao.channels().filter { it.stage == Stage.Left.name && it.wrappedKey.isEmpty() }
        if (told.isEmpty()) return
        val phone = load()
        told.filter { phone.sides.getValue(it.channelId).finished }.forEach { dao.deleteChannel(it.channelId) }
    }

    private suspend fun save(old: Side, new: Side) {
        if (old == new) return
        val id = new.channelId
        val row = dao.channel(id) ?: error("no connection $id")
        val kept = row.copy(
            stage = new.stage.name, cursorSeq = new.cursor, startSeq = new.start, sentCount = new.sent, peerCount = new.heard,
            tallies = writeTallies(new.tallies), wantsCompare = new.wantsCompare, comparedAt = new.comparedAt, newer = new.newer, compared = writeCompared(new.compared),
            lastHeardAt = new.heardAt, squaredByMe = new.agreed.squaredByMe, squaredByThem = new.agreed.squaredByThem, fresh = writeNames(new.fresh)
        )
        if (kept != row) dao.updateChannel(kept)

        (old.agreed.entries.keys - new.agreed.entries.keys).forEach { dao.deleteEntry(id, it) }
        new.agreed.entries.values.filter { old.agreed.entries[it.uid] != it }.map { it.toRow(id) }.ifSome { dao.putEntries(it) }

        (old.undone - new.undone.toSet()).forEach { dao.deleteUndone(id, it.id) }
        (new.undone - old.undone.toSet()).map { UndoneRow(id, it.id, it.what.code, it.uid, it.at) }.ifSome { dao.putUndone(it) }

        val marked = new.marks.keys + new.names.keys
        (old.marks.keys + old.names.keys - marked).forEach { dao.deleteMark(id, it) }
        marked.filter { old.marks[it] != new.marks[it] || old.names[it] != new.names[it] }
            .map { MarkRow(id, it, new.marks[it]?.name.orEmpty(), new.names[it].orEmpty()) }
            .ifSome { dao.putMarks(it) }

        val waiting = new.outbox.associateBy { it.envelopeId }
        val waited = old.outbox.associateBy { it.envelopeId }
        (waited.keys - waiting.keys).forEach { dao.deleteOutbox(it) }
        new.outbox.filter { out -> waited[out.envelopeId].let { it != null && it != out } }
            .forEach { dao.changeOutbox(it.envelopeId, writeOp(it.op), writeOwnRows(it.own), it.taken, it.number, writeTallies(listOfNotNull(it.tally))) }
        new.outbox.filter { it.envelopeId !in waited }.map {
            OutboxRow(
                channelId = id, envelopeId = it.envelopeId, body = writeOp(it.op), own = writeOwnRows(it.own), taken = it.taken,
                urgent = it.urgent, number = it.number,
                tally = writeTallies(listOfNotNull(it.tally)), createdAt = System.currentTimeMillis()
            )
        }.ifSome { dao.insertOutbox(it) }

        if (old.ownHistory != new.ownHistory) {
            dao.deleteHistory(id, mine = true)
            new.ownHistory?.let(::writeOwn)?.let { parts ->
                dao.putHistory(parts.mapIndexed { i, body -> HistoryPartRow(id, true, i + 1, parts.size, new.start, body) })
            }
        }
        if (old.peerHistory != new.peerHistory) {
            if (!new.peerHistory.entries.containsAll(old.peerHistory.entries)) dao.deleteHistory(id, mine = false)
            new.peerHistory.values.filter { old.peerHistory[it.part] != it || !new.peerHistory.entries.containsAll(old.peerHistory.entries) }
                .map { HistoryPartRow(id, false, it.part, it.of, it.start, writeOp(it)) }
                .ifSome { dao.putHistory(it) }
        }
    }
}

private val WATCHED = arrayOf(
    "sync_channels", "sync_entries", "sync_marks", "sync_undone", "sync_outbox", "sync_aside", "transactions", "retired_uids"
)

private inline fun <T> List<T>.ifSome(write: (List<T>) -> Unit) { if (isNotEmpty()) write(this) }

// ---------------------------------------------------------------------------------------------
// One row at a time
// ---------------------------------------------------------------------------------------------

internal fun SharedEntryRow.toShared(): Shared {
    val kind = kindOf(kind)
    return Shared(
        uid = uid, localUid = localUid, kind = kind, maker = By.valueOf(maker),
        now = readVersion(version)!!, before = readVersion(before),
        dispute = Dispute.valueOf(dispute), fixed = fixed, held = held, touchedByMe = touchedByMe, touchedByThem = touchedByThem,
        turn = turn, closing = readRow(closing), closes = readAmounts(closes), payment = payment
    )
}

internal fun Shared.toRow(channelId: String) = SharedEntryRow(
    channelId = channelId, uid = uid, localUid = localUid, kind = kind.code, maker = maker.name,
    version = writeVersion(now), before = before?.let(::writeVersion).orEmpty(),
    dispute = dispute.name, fixed = fixed, held = held, touchedByMe = touchedByMe, touchedByThem = touchedByThem,
    turn = turn, closing = closing?.let(::writeRow).orEmpty(), closes = writeAmounts(closes), payment = payment
)

private fun OutboxRow.toOutgoing() = readOpOrNull(body)?.let { op -> Outgoing(
    envelopeId = envelopeId, op = op, own = readOwnRows(own), taken = taken, urgent = urgent, number = number,
    tally = readTallies(tally).firstOrNull()
) }

private fun rowJson(row: Row) = jsonObject(
    "uid" to row.uid.json(), "amount" to row.amountMinor.json(), "time" to row.timestamp.json(), "note" to row.note.json(),
    "kind" to row.kind.code.json(), "move" to row.moveId.json(), "upi" to row.byUpi.json(), "theirs" to row.fromPeer.json()
)

private fun JsonObject.toRow() = Row(
    uid = string("uid")!!, amountMinor = long("amount")!!, timestamp = long("time")!!, note = string("note")!!,
    kind = kindOf(string("kind")!!), moveId = string("move")!!, byUpi = bool("upi")!!, fromPeer = bool("theirs")!!
)

internal fun writeRow(row: Row): String = writeCompactJson(rowJson(row))
internal fun readRow(text: String): Row? = if (text.isEmpty()) null else (parseJson(text) as JsonObject).toRow()

internal fun writeVersion(version: Version): String = writeCompactJson(
    jsonObject(
        "by" to version.by.name.json(), "seq" to version.seq.json(), "words" to version.words.json(),
        *listOfNotNull(version.row?.let { "row" to rowJson(it) }).toTypedArray()
    )
)

internal fun readVersion(text: String): Version? = if (text.isEmpty()) null else (parseJson(text) as JsonObject).let {
    Version(By.valueOf(it.string("by")!!), it.long("seq")!!, (it.fields["row"] as? JsonObject)?.toRow(), it.string("words")!!)
}

internal fun writeOwnRows(own: Own): String = if (own == Own()) "" else writeCompactJson(
    jsonObject(
        "rows" to jsonArray(own.rows.map { (uid, row) -> jsonArray(listOf(uid.json(), rowJson(row))) }),
        "closing" to own.closing?.let(::writeRow).orEmpty().json(),
        "closes" to writeAmounts(own.closes).json(),
        "payment" to own.payment.json()
    )
)

internal fun readOwnRows(text: String): Own = if (text.isEmpty()) Own() else (parseJson(text) as JsonObject).let { own ->
    Own(
        rows = own.array("rows")!!.associate { pair -> (pair as JsonArray).items.let { (uid, row) -> (uid as JsonString).value to (row as JsonObject).toRow() } },
        closing = readRow(own.string("closing")!!),
        closes = readAmounts(own.string("closes")!!),
        payment = own.string("payment")!!
    )
}

internal fun writeNames(names: Collection<String>): String = if (names.isEmpty()) "" else writeCompactJson(jsonArray(names.map { it.json() }))
internal fun readNames(text: String): List<String> = items(text).map { (it as JsonString).value }

/** Each uid with its amount, one after the other. */
internal fun writeAmounts(amounts: Map<String, Long>): String =
    if (amounts.isEmpty()) "" else writeCompactJson(jsonArray(amounts.flatMap { (uid, amount) -> listOf(uid.json(), amount.json()) }))
internal fun readAmounts(text: String): Map<String, Long> =
    items(text).chunked(2).associate { (uid, amount) -> (uid as JsonString).value to (amount as JsonNumber).value }

private fun kindOf(code: String): Kind = Kind.entries.first { it.code == code }

private fun items(json: String): List<JsonValue> = if (json.isEmpty()) emptyList() else (parseJson(json) as JsonArray).items

private fun longs(value: JsonValue): List<Long> = (value as JsonArray).items.map { (it as JsonNumber).value }

/** A message is kept as it is sent, only without its number, which it is given at the last moment. */
internal fun writeOp(op: Op): String = String(encodeMessage(Message(1, null, op)), Charsets.UTF_8)

internal fun readOp(body: String): Op = readOpOrNull(body)!!

internal fun readOpOrNull(body: String): Op? = (decodeMessage(body.toByteArray(Charsets.UTF_8)) as? Reading.Ok)?.message?.op

internal fun writeTallies(tallies: List<Tally>): String =
    if (tallies.isEmpty()) "" else writeCompactJson(jsonArray(tallies.map { jsonArray(listOf(it.seq.json(), it.count.json(), it.sumMinor.json())) }))

internal fun readTallies(json: String): List<Tally> =
    items(json).map { longs(it).let { (seq, count, sum) -> Tally(seq, count.toInt(), sum) } }

internal fun writeCompared(it: Compared?): String =
    if (it == null) "" else writeCompactJson(jsonArray(listOf(it.matched, it.theirs, it.mine, it.keptHere, it.keptThere, it.gone).map { n -> n.toLong().json() }))

internal fun readCompared(json: String): Compared? =
    if (json.isEmpty()) null else items(json).map { (it as JsonNumber).value.toInt() }.let { Compared(it[0], it[1], it[2], it[3], it[4], it[5]) }

/** This phone's own history while comparing, in pieces a database row can hold. */
internal fun writeOwn(history: OwnHistory): List<String> {
    val entries = history.entries.zip(history.localUids).chunked(OWN_PART).ifEmpty { listOf(emptyList()) }
    val gone = history.gone.chunked(OWN_PART)
    val cleared = history.cleared.chunked(OWN_PART)
    return (0 until maxOf(entries.size, gone.size, cleared.size)).map { i ->
        val part = entries.getOrElse(i) { emptyList() }
        writeCompactJson(
            jsonObject(
                "history" to writeOp(Op.History(0, 1, 1, part.map { it.first }, gone.getOrElse(i) { emptyList() }, cleared.getOrElse(i) { emptyList() })).json(),
                "local" to jsonArray(part.map { it.second.json() })
            )
        )
    }
}

internal fun readOwn(parts: List<String>): OwnHistory {
    val entries = ArrayList<HistoryEntry>()
    val local = ArrayList<String>()
    val gone = ArrayList<String>()
    val cleared = ArrayList<String>()
    parts.map { parseJson(it) as JsonObject }.forEach { part ->
        val history = readOp(part.string("history")!!) as Op.History
        entries += history.entries
        gone += history.gone
        cleared += history.cleared
        local += part.array("local")!!.map { (it as JsonString).value }
    }
    return OwnHistory(entries, local, gone, cleared)
}

private const val OWN_PART = 500
