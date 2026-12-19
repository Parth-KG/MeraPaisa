package com.kg.merapaisa.sync.wire

import com.kg.merapaisa.data.JsonArray
import com.kg.merapaisa.data.JsonNumber
import com.kg.merapaisa.data.JsonObject
import com.kg.merapaisa.data.JsonString
import com.kg.merapaisa.data.JsonValue
import com.kg.merapaisa.data.MAX_ENTRY_MINOR
import com.kg.merapaisa.data.MAX_NAME_CHARS
import com.kg.merapaisa.data.MAX_NOTE_CHARS
import com.kg.merapaisa.data.MAX_UID_CHARS
import com.kg.merapaisa.data.json
import com.kg.merapaisa.data.jsonArray
import com.kg.merapaisa.data.jsonObject
import com.kg.merapaisa.data.parseJson
import com.kg.merapaisa.data.writeCompactJson

/**
 * One message between two connected phones.
 *
 * [number] counts what this sender has written on this connection, so a missing one is noticed.
 * [tally] is what the sender counts as shared, for the other phone to check against its own.
 */
data class Message(val number: Long, val tally: Tally?, val op: Op)

/** How many entries both phones count and their sum, once everything up to [seq] was applied. */
data class Tally(val seq: Long, val count: Int, val sumMinor: Long)

/**
 * What a message says. Amounts are the sender's: positive is owed to the sender. [mirrored] is the one
 * place that turns them round.
 */
sealed interface Op {

    /** The inviter's phone holds the key, so the connection is open and both compare what they have. */
    data class Hello(val name: String, val currency: String) : Op

    /** Compare what both phones have, from here on. */
    data object Compare : Op

    /** Everything the sender has with the other person, in [of] parts. [start] is the seq that asked. */
    data class History(
        val start: Long,
        val part: Int,
        val of: Int,
        val entries: List<HistoryEntry>,
        /** Entries the sender folded into an opening balance, which counts them already. */
        val cleared: List<String>
    ) : Op

    /**
     * Which entries of the two histories are one debt, from the inviter's phone. Entries are named by
     * their place in each history: the inviter's first, then the joiner's.
     */
    data class Pairs(
        val start: Long,
        val same: List<Pair<Int, Int>>,
        /** Entries that aren't offered to the other person: declined before, or counted some other way. */
        val inviterKeeps: List<Int>,
        val joinerKeeps: List<Int>
    ) : Op

    /** Something to approve. */
    data class Change(
        val id: String,
        val what: What,
        val lines: List<Line>,
        val covers: List<Cover> = emptyList(),
        /** How many more people have to say yes before it counts. Never who they are. */
        val others: Int = 0
    ) : Op

    /** Approve and Decline. [had] are declined too: the sender has recorded the same thing already. */
    data class Answer(
        val yes: List<String> = emptyList(),
        val no: List<String> = emptyList(),
        val had: List<String> = emptyList()
    ) : Op

    /** The proposer takes a waiting change back. */
    data class Withdraw(val id: String) : Op

    /** The last word on a change that needed more than one person's yes. */
    data class Decide(val id: String, val apply: Boolean) : Op

    /** Two waiting entries are one debt: [keep] is approved and [drop] goes, in one step. */
    data class Same(val keep: String, val drop: String) : Op

    /** Remove connection. Nothing after it counts. */
    data object Leave : Op
}

data class HistoryEntry(
    val uid: String,
    val amountMinor: Long,
    val timestamp: Long,
    val note: String,
    val kind: Kind = Kind.Plain,
    /** The other person declined it before, or a Settle up closed it. It isn't offered again by itself. */
    val kept: Boolean = false,
    /** Half of a move that this phone made, so that only this phone knows where its other half is. */
    val made: Boolean = false
)

/** What a change does, for the words on the other phone. The lines say what is written. */
enum class What(val code: String) {
    Add("add"), Edit("edit"), Delete("delete"), Settle("settle"), Reverse("reverse"),
    Move("move"), TakeBack("take_back"), PutBack("put_back"),

    /** An entry only the proposer counts, offered to the other person. */
    Offer("offer")
}

enum class Kind(val code: String) {
    Plain(""),

    /** Part of a move between three people. Only the mover's phone knows the rest of it. */
    Move("move"),

    /** An opening balance, which stands for entries that are gone. */
    Opening("opening")
}

/** One entry a change writes or deletes. */
sealed interface Line {
    val uid: String

    /** The version it changes, or 0 for an entry that is new to both phones. */
    val base: Int

    /**
     * [note] and [timestamp] are null where a change leaves them alone. Two people who had typed the
     * same debt each keep their own words for it, and changing the amount mustn't replace them.
     */
    data class Put(
        override val uid: String,
        override val base: Int,
        val amountMinor: Long,
        val timestamp: Long?,
        val note: String?,
        val kind: Kind = Kind.Plain
    ) : Line

    data class Remove(override val uid: String, override val base: Int) : Line
}

/** An entry that a Reverse cancels, and which version of it. It can't change while that waits. */
data class Cover(val uid: String, val version: Int)

/** The same thing seen from the other side: what was owed to them is owed by you. */
fun Op.mirrored(): Op = when (this) {
    is Op.Change -> copy(lines = lines.map { if (it is Line.Put) it.copy(amountMinor = -it.amountMinor) else it })
    is Op.History -> copy(entries = entries.map { it.copy(amountMinor = -it.amountMinor) })
    else -> this
}

/** Whether an entry is within what a message may carry. An old backup or a CSV can hold one that isn't. */
fun isSendable(amountMinor: Long, timestamp: Long, note: String): Boolean =
    amountMinor in -MAX_ENTRY_MINOR..MAX_ENTRY_MINOR && timestamp in 0..MAX_TIME && note.length <= MAX_NOTE_CHARS

sealed interface Reading {
    data class Ok(val message: Message) : Reading

    /** From a later version of the app. Nothing after it can be read either, until this phone updates. */
    data object Newer : Reading

    /** Not something any version of the app writes. */
    data object Damaged : Reading
}

// ---------------------------------------------------------------------------------------------
// Writing
// ---------------------------------------------------------------------------------------------

const val MESSAGE_VERSION = 1

/** The most a message may hold. Past these it is refused, so the sender has to keep to them too. */
const val MAX_LINES = 500
const val MAX_IDS = 500
const val MAX_HISTORY_PART = 1_000
const val MAX_COVERS = 5_000
const val MAX_PAIRS = 10_000
private const val MAX_PARTS = 100
private const val MAX_ID_CHARS = 96
private const val MAX_TIME = 9_999_999_999_999L

fun encodeMessage(message: Message): ByteArray {
    val fields = linkedMapOf<String, JsonValue>(
        "v" to MESSAGE_VERSION.json(),
        "n" to message.number.json()
    )
    message.tally?.let { fields["c"] = jsonArray(listOf(it.seq.json(), it.count.json(), it.sumMinor.json())) }
    fields += message.op.toJson().fields
    return writeCompactJson(JsonObject(fields)).toByteArray(Charsets.UTF_8)
}

private fun Op.toJson(): JsonObject = when (this) {
    is Op.Hello -> typed("hello", "name" to name.json(), "currency" to currency.json())
    is Op.Compare -> typed("compare")
    is Op.History -> typed(
        "history",
        "start" to start.json(), "part" to part.json(), "of" to of.json(),
        "entries" to jsonArray(entries.map { it.toJson() }),
        "cleared" to strings(cleared)
    )
    is Op.Pairs -> typed(
        "pairs",
        "start" to start.json(),
        "same" to jsonArray(same.flatMap { listOf(it.first.json(), it.second.json()) }),
        "keepA" to jsonArray(inviterKeeps.map { it.json() }),
        "keepB" to jsonArray(joinerKeeps.map { it.json() })
    )
    is Op.Change -> typed(
        "change",
        "id" to id.json(), "what" to what.code.json(),
        "lines" to jsonArray(lines.map { it.toJson() }),
        "covers" to jsonArray(covers.map { jsonArray(listOf(it.uid.json(), it.version.json())) }),
        "others" to others.json()
    )
    is Op.Answer -> typed("answer", "yes" to strings(yes), "no" to strings(no), "had" to strings(had))
    is Op.Withdraw -> typed("withdraw", "id" to id.json())
    is Op.Decide -> typed("decide", "id" to id.json(), "apply" to apply.json())
    is Op.Same -> typed("same", "keep" to keep.json(), "drop" to drop.json())
    is Op.Leave -> typed("leave")
}

private fun HistoryEntry.toJson(): JsonObject = jsonObject(
    "uid" to uid.json(), "amount" to amountMinor.json(), "time" to timestamp.json(), "note" to note.json(),
    *listOfNotNull(
        if (kind != Kind.Plain) "kind" to kind.code.json() else null,
        if (kept) "kept" to true.json() else null,
        if (made) "made" to true.json() else null
    ).toTypedArray()
)

private fun Line.toJson(): JsonObject = when (this) {
    is Line.Remove -> jsonObject("remove" to uid.json(), "base" to base.json())
    is Line.Put -> jsonObject(
        "put" to uid.json(), "base" to base.json(), "amount" to amountMinor.json(),
        *listOfNotNull(
            timestamp?.let { "time" to it.json() },
            note?.let { "note" to it.json() },
            if (kind != Kind.Plain) "kind" to kind.code.json() else null
        ).toTypedArray()
    )
}

private fun typed(type: String, vararg fields: Pair<String, JsonValue>) = jsonObject("t" to type.json(), *fields)
private fun strings(values: List<String>) = jsonArray(values.map { it.json() })

// ---------------------------------------------------------------------------------------------
// Reading
// ---------------------------------------------------------------------------------------------

/**
 * Reads a message, refusing whatever the app couldn't have written.
 *
 * The other phone has already signed it, so this isn't the only guard. It is what keeps a modified app
 * on the other side from writing an amount the sign can't be turned on, or a note the size of a book.
 */
fun decodeMessage(bytes: ByteArray): Reading {
    val root = parseJson(bytes.toString(Charsets.UTF_8)) as? JsonObject ?: return Reading.Damaged
    val version = root.long("v") ?: return Reading.Damaged
    if (version > MESSAGE_VERSION) return Reading.Newer
    if (version < 1) return Reading.Damaged
    return try {
        val number = root.need { long("n") }.also { check(it >= 1) }
        val tally = root.array("c")?.let { c ->
            check(c.size == 3)
            val (seq, count, sum) = c.map { (it as? JsonNumber)?.value ?: throw Unreadable(newer = false) }
            check(seq >= 0 && count in 0..Int.MAX_VALUE)
            Tally(seq, count.toInt(), sum)
        }
        Reading.Ok(Message(number, tally, root.toOp()))
    } catch (e: Unreadable) {
        if (e.newer) Reading.Newer else Reading.Damaged
    }
}

private class Unreadable(val newer: Boolean) : Exception() {
    override fun fillInStackTrace(): Throwable = this
}

private fun JsonObject.toOp(): Op = when (need { string("t") }) {
    "hello" -> Op.Hello(
        name = need { string("name") }.also { check(it.length <= MAX_NAME_CHARS) },
        currency = need { string("currency") }.also { check(it.length in 1..8) }
    )
    "compare" -> Op.Compare
    "history" -> Op.History(
        start = place("start"),
        part = int("part"),
        of = int("of"),
        entries = items("entries", MAX_HISTORY_PART).map { it.toHistoryEntry() },
        cleared = uids("cleared", MAX_COVERS)
    ).also { check(it.of in 1..MAX_PARTS && it.part in 1..it.of) }
    "pairs" -> {
        val same = ints("same", 2 * MAX_PAIRS)
        check(same.size % 2 == 0)
        Op.Pairs(place("start"), same.chunked(2) { it[0] to it[1] }, ints("keepA", MAX_PAIRS), ints("keepB", MAX_PAIRS))
    }
    "change" -> Op.Change(
        id = id("id"),
        what = need { string("what") }.let { code -> What.entries.find { it.code == code } ?: throw Unreadable(newer = true) },
        lines = items("lines", MAX_LINES).map { it.toLine() }.also { check(it.isNotEmpty()) },
        covers = need { array("covers") }.also { check(it.size <= MAX_COVERS) }.map { item ->
            val pair = (item as? JsonArray)?.items.orEmpty()
            check(pair.size == 2)
            val uid = (pair[0] as? JsonString)?.value ?: throw Unreadable(newer = false)
            val of = (pair[1] as? JsonNumber)?.value ?: throw Unreadable(newer = false)
            check(uid.isUid() && of in 1..Int.MAX_VALUE)
            Cover(uid, of.toInt())
        },
        others = int("others").also { check(it in 0..MAX_LINES) }
    )
    "answer" -> Op.Answer(ids("yes"), ids("no"), ids("had"))
    "withdraw" -> Op.Withdraw(id("id"))
    "decide" -> Op.Decide(id("id"), need { bool("apply") })
    "same" -> Op.Same(id("keep"), id("drop"))
    "leave" -> Op.Leave
    else -> throw Unreadable(newer = true)
}

private fun JsonObject.toHistoryEntry() = HistoryEntry(
    uid = need { string("uid") }.also { check(it.isUid()) },
    amountMinor = amount(),
    timestamp = place("time").also { check(it <= MAX_TIME) },
    note = need { string("note") }.also { check(it.length <= MAX_NOTE_CHARS) },
    kind = kind(),
    kept = if (get("kept") == null) false else need { bool("kept") },
    made = if (get("made") == null) false else need { bool("made") }
)

private fun JsonObject.toLine(): Line {
    val base = int("base").also { check(it >= 0) }
    string("remove")?.let { uid ->
        check(uid.isUid() && base >= 1)
        return Line.Remove(uid, base)
    }
    val put = Line.Put(
        uid = need { string("put") }.also { check(it.isUid()) },
        base = base,
        amountMinor = amount(),
        timestamp = if (get("time") == null) null else place("time").also { check(it <= MAX_TIME) },
        note = if (get("note") == null) null else need { string("note") }.also { check(it.length <= MAX_NOTE_CHARS) },
        kind = kind()
    )
    // A new entry has nothing to leave alone.
    check(base > 0 || (put.timestamp != null && put.note != null))
    return put
}

private fun JsonObject.kind(): Kind {
    if (get("kind") == null) return Kind.Plain
    val code = need { string("kind") }
    return Kind.entries.find { it.code == code } ?: throw Unreadable(newer = true)
}

private fun JsonObject.amount(): Long =
    need { long("amount") }.also { check(it in -MAX_ENTRY_MINOR..MAX_ENTRY_MINOR) }

private fun String.isUid(): Boolean = isNotBlank() && length <= MAX_UID_CHARS
private fun String.isId(): Boolean = isNotBlank() && length <= MAX_ID_CHARS

private fun check(ok: Boolean) {
    if (!ok) throw Unreadable(newer = false)
}

private inline fun <T : Any> JsonObject.need(read: JsonObject.() -> T?): T = read() ?: throw Unreadable(newer = false)

private fun JsonObject.place(key: String): Long = need { long(key) }.also { check(it >= 0) }

private fun JsonObject.int(key: String): Int =
    need { long(key) }.also { check(it in Int.MIN_VALUE..Int.MAX_VALUE) }.toInt()

private fun JsonObject.id(key: String): String = need { string(key) }.also { check(it.isId()) }

private fun JsonObject.items(key: String, max: Int): List<JsonObject> = need { objects(key) }.also { check(it.size <= max) }

private fun JsonObject.ints(key: String, max: Int): List<Int> =
    need { array(key) }.also { check(it.size <= max) }.map { item ->
        val value = (item as? JsonNumber)?.value ?: throw Unreadable(newer = false)
        check(value in 0..Int.MAX_VALUE)
        value.toInt()
    }

private fun JsonObject.words(key: String, max: Int, ok: (String) -> Boolean): List<String> =
    need { array(key) }.also { check(it.size <= max) }.map { item ->
        (item as? JsonString)?.value?.takeIf(ok) ?: throw Unreadable(newer = false)
    }

private fun JsonObject.uids(key: String, max: Int) = words(key, max) { it.isUid() }
private fun JsonObject.ids(key: String) = words(key, MAX_IDS) { it.isId() }
