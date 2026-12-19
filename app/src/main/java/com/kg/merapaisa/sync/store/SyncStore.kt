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
import com.kg.merapaisa.sync.rules.Change
import com.kg.merapaisa.sync.rules.ChangeLine
import com.kg.merapaisa.sync.rules.ChangeState
import com.kg.merapaisa.sync.rules.Decider
import com.kg.merapaisa.sync.rules.Loose
import com.kg.merapaisa.sync.rules.Mark
import com.kg.merapaisa.sync.rules.Outgoing
import com.kg.merapaisa.sync.rules.OwnHistory
import com.kg.merapaisa.sync.rules.Phone
import com.kg.merapaisa.sync.rules.Shared
import com.kg.merapaisa.sync.rules.Side
import com.kg.merapaisa.sync.rules.Stage
import com.kg.merapaisa.sync.wire.Cover
import com.kg.merapaisa.sync.wire.HistoryEntry
import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.Message
import com.kg.merapaisa.sync.wire.Op
import com.kg.merapaisa.sync.wire.Reading
import com.kg.merapaisa.sync.wire.Tally
import com.kg.merapaisa.sync.wire.What
import com.kg.merapaisa.sync.wire.decodeMessage
import com.kg.merapaisa.sync.wire.encodeMessage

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
        val changes = dao.changes().groupBy { it.channelId }
        val lines = dao.lines().groupBy { it.channelId to it.changeId }
        val history = dao.history().groupBy { it.channelId to it.mine }
        val outbox = dao.outbox().groupBy { it.channelId }

        val sides = channels.associate { row ->
            val id = row.channelId
            val shared = entries[id].orEmpty().associate { it.uid to it.toShared() }
            val kinds = shared.values.filter { !it.deleted }.associate { it.localUid to it.kind }
            id to Side(
                channelId = id,
                personId = row.personId ?: NOBODY,
                inviter = row.inviter,
                stage = Stage.valueOf(row.stage),
                rows = row.personId?.let { transactions[it] }.orEmpty().associate { it.uid to it.toRow(kinds[it.uid]) },
                cleared = row.personId?.let { cleared[it] }.orEmpty().toSet(),
                entries = shared,
                marks = marks[id].orEmpty().filter { it.mark.isNotEmpty() }.associate { it.localUid to Mark.valueOf(it.mark) },
                names = marks[id].orEmpty().filter { it.name.isNotEmpty() }.associate { it.localUid to it.name },
                changes = changes[id].orEmpty().associate { it.changeId to it.toChange(lines[id to it.changeId].orEmpty()) },
                outbox = outbox[id].orEmpty().map { Outgoing(it.envelopeId, readOp(it.body), it.urgent, it.number, readTallies(it.tally).firstOrNull()) },
                cursor = row.cursorSeq,
                sent = row.sentCount,
                heard = row.peerCount,
                start = row.startSeq,
                ownHistory = history[id to true]?.let { parts -> readOwn(parts.map { it.body }) },
                peerHistory = history[id to false].orEmpty().associate { it.part to readOp(it.body) as Op.History },
                tallies = readTallies(row.tallies),
                wantsCompare = row.wantsCompare,
                comparedAt = row.comparedAt,
                heardAt = row.lastHeardAt,
                newer = row.newer
            )
        }
        return Phone(
            sides = sides,
            ledgers = ledgersOf(transactions.values.flatten(), channels.mapNotNull { it.personId }.toSet()),
            loose = lines.filterKeys { it.first.isEmpty() }.entries.associate { (key, rows) ->
                key.second to rows.map { Loose(it.personId ?: NOBODY, it.toLine()) }
            }
        )
    }

    // -----------------------------------------------------------------------------------------
    // Writing
    // -----------------------------------------------------------------------------------------

    override suspend fun save(before: Phone, after: Phone) {
        ledger.save(before, after)
        for ((id, side) in after.sides) save(before.sides.getValue(id), side)
        for (id in (before.loose.keys + after.loose.keys).filter { before.loose[it] != after.loose[it] }) {
            dao.deleteLines("", id)
            after.loose[id]?.let { loose -> dao.insertLines(loose.mapIndexed { i, (personId, line) -> line.toRow(id, "", i, personId) }) }
        }
    }

    private suspend fun save(old: Side, new: Side) {
        if (old == new) return
        val id = new.channelId
        val row = dao.channel(id) ?: error("no connection $id")
        val kept = row.copy(
            stage = new.stage.name, cursorSeq = new.cursor, startSeq = new.start, sentCount = new.sent, peerCount = new.heard,
            tallies = writeTallies(new.tallies), wantsCompare = new.wantsCompare, comparedAt = new.comparedAt, newer = new.newer,
            lastHeardAt = new.heardAt
        )
        if (kept != row) dao.updateChannel(kept)

        (old.entries.keys - new.entries.keys).forEach { dao.deleteEntry(id, it) }
        new.entries.values.filter { old.entries[it.uid] != it }.map { it.toRow(id) }.ifSome { dao.putEntries(it) }

        val marked = new.marks.keys + new.names.keys
        (old.marks.keys + old.names.keys - marked).forEach { dao.deleteMark(id, it) }
        marked.filter { old.marks[it] != new.marks[it] || old.names[it] != new.names[it] }
            .map { MarkRow(id, it, new.marks[it]?.name.orEmpty(), new.names[it].orEmpty()) }
            .ifSome { dao.putMarks(it) }

        (old.changes.keys - new.changes.keys).forEach { dao.deleteChange(id, it); dao.deleteLines(id, it) }
        val changed = new.changes.values.filter { old.changes[it.id] != it }
        changed.map { it.toRow(id) }.ifSome { dao.putChanges(it) }
        changed.filter { c -> old.changes[c.id].let { it == null || it.lines != c.lines || it.closing != c.closing } }.forEach { c ->
            dao.deleteLines(id, c.id)
            dao.insertLines(c.lines.mapIndexed { i, line -> line.toRow(c.id, id, i) } +
                listOfNotNull(c.closing?.toRow(c.id, id, c.lines.size)?.copy(closing = true)))
        }

        val waiting = new.outbox.associateBy { it.envelopeId }
        val waited = old.outbox.associateBy { it.envelopeId }
        (waited.keys - waiting.keys).forEach { dao.deleteOutbox(it) }
        new.outbox.filter { out -> waited[out.envelopeId].let { it != null && it != out } }
            .forEach { dao.numberOutbox(it.envelopeId, it.number, writeTallies(listOfNotNull(it.tally))) }
        new.outbox.filter { it.envelopeId !in waited }.map {
            OutboxRow(
                channelId = id, envelopeId = it.envelopeId, body = writeOp(it.op), urgent = it.urgent, number = it.number,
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

private inline fun <T> List<T>.ifSome(write: (List<T>) -> Unit) { if (isNotEmpty()) write(this) }

// ---------------------------------------------------------------------------------------------
// One row at a time
// ---------------------------------------------------------------------------------------------

internal fun SharedEntryRow.toShared() = Shared(uid, localUid, version, amountMinor, note, kindOf(kind), hub, deleted)

internal fun Shared.toRow(channelId: String) = SharedEntryRow(channelId, uid, localUid, version, amountMinor, note, kind.code, hub, deleted)

internal fun Change.toRow(channelId: String) = ChangeRow(
    changeId = id, channelId = channelId, what = what.code, mine = mine, state = state.name,
    decider = if (decider == Decider.Nobody) "" else decider.name, others = others,
    covers = if (covers.isEmpty()) "" else writeCompactJson(jsonArray(covers.map { jsonArray(listOf(it.uid.json(), it.version.json())) })),
    seq = seq, createdAt = createdAt, endedAt = endedAt
)

internal fun ChangeRow.toChange(lines: List<ChangeLineRow>) = Change(
    id = changeId,
    what = What.entries.first { it.code == what },
    mine = mine,
    lines = lines.filter { !it.closing }.map { it.toLine() },
    state = ChangeState.valueOf(state),
    decider = if (decider.isEmpty()) Decider.Nobody else Decider.valueOf(decider),
    others = others,
    covers = items(covers).map { (it as JsonArray).items.let { (uid, version) -> Cover((uid as JsonString).value, (version as JsonNumber).value.toInt()) } },
    closing = lines.firstOrNull { it.closing }?.toLine(),
    seq = seq,
    createdAt = createdAt,
    endedAt = endedAt
)

/**
 * [personId] only for someone with no connection, or whose phone never had this entry. A connected person's
 * line goes by its channel, and has to outlive them: an approval can still be on its way when they are deleted.
 */
internal fun ChangeLine.toRow(changeId: String, channelId: String, line: Int, personId: Long? = null) = ChangeLineRow(
    changeId = changeId, channelId = channelId, line = line, personId = personId, uid = uid, localUid = localUid, baseVersion = base,
    remove = remove, amountMinor = amountMinor, timestamp = timestamp, note = note, sentNote = sentNote, kind = kind.code,
    moveId = moveId, paidByUpi = byUpi, groupPayment = groupPayment
)

internal fun ChangeLineRow.toLine() = ChangeLine(
    uid = uid, localUid = localUid, base = baseVersion, remove = remove, amountMinor = amountMinor, timestamp = timestamp,
    note = note, sentNote = sentNote, kind = kindOf(kind), moveId = moveId, byUpi = paidByUpi, groupPayment = groupPayment
)

private fun kindOf(code: String): Kind = Kind.entries.first { it.code == code }

private fun items(json: String): List<JsonValue> = if (json.isEmpty()) emptyList() else (parseJson(json) as JsonArray).items

private fun longs(value: JsonValue): List<Long> = (value as JsonArray).items.map { (it as JsonNumber).value }

/** A message is kept as it is sent, only without its number, which it is given at the last moment. */
internal fun writeOp(op: Op): String = String(encodeMessage(Message(1, null, op)), Charsets.UTF_8)

internal fun readOp(body: String): Op = (decodeMessage(body.toByteArray(Charsets.UTF_8)) as Reading.Ok).message.op

internal fun writeTallies(tallies: List<Tally>): String =
    if (tallies.isEmpty()) "" else writeCompactJson(jsonArray(tallies.map { jsonArray(listOf(it.seq.json(), it.count.json(), it.sumMinor.json())) }))

internal fun readTallies(json: String): List<Tally> =
    items(json).map { longs(it).let { (seq, count, sum) -> Tally(seq, count.toInt(), sum) } }

/** This phone's own history while comparing, in pieces a database row can hold. */
internal fun writeOwn(history: OwnHistory): List<String> {
    val entries = history.entries.zip(history.localUids).chunked(OWN_PART).ifEmpty { listOf(emptyList()) }
    val cleared = history.cleared.chunked(OWN_PART)
    return (0 until maxOf(entries.size, cleared.size)).map { i ->
        val part = entries.getOrElse(i) { emptyList() }
        writeCompactJson(
            jsonObject(
                "history" to writeOp(Op.History(0, 1, 1, part.map { it.first }, cleared.getOrElse(i) { emptyList() })).json(),
                "local" to jsonArray(part.map { it.second.json() })
            )
        )
    }
}

internal fun readOwn(parts: List<String>): OwnHistory {
    val entries = ArrayList<HistoryEntry>()
    val local = ArrayList<String>()
    val cleared = ArrayList<String>()
    parts.map { parseJson(it) as JsonObject }.forEach { part ->
        val history = readOp(part.string("history")!!) as Op.History
        entries += history.entries
        cleared += history.cleared
        local += part.array("local")!!.map { (it as JsonString).value }
    }
    return OwnHistory(entries, local, cleared)
}

private const val OWN_PART = 500
