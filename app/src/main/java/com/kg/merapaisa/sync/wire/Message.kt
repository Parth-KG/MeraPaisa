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
        /** Entries the sender deleted, which the other phone may not have heard of. */
        val gone: List<String>,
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

    /**
     * Anything either person does to the ledger. It counts at once, unless somebody did something to the
     * same entry first: [seen] is the last message the sender had applied, so both phones can tell.
     */
    data class Change(
        val id: String,
        val what: What,
        val seen: Long,
        val lines: List<Line>,
        /** Entries it goes by, which have to count as the sender saw them: what a Reverse cancels. */
        val covers: List<String> = emptyList()
    ) : Op

    /**
     * Approve and Decline, for entries that a comparing left over. A no from the person who has the entry
     * takes the offer back.
     */
    data class Answer(val yes: List<String> = emptyList(), val no: List<String> = emptyList()) : Op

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
    /** The sender made it. For half of a move, only the sender's phone knows where its other half is. */
    val made: Boolean = false,
    /** It was recorded or changed here, and the other phone may not have heard of it. */
    val fresh: Boolean = false,
    val standing: Standing = Standing.Counts
)

/** Whether an entry counts, for both phones alike. */
enum class Standing(val code: String) {
    Counts(""),

    /** The person who didn't make it has disputed it. */
    Disputed("disputed"),

    /** Disputed, and changed by its maker since. It waits to be accepted. */
    Fixed("fixed"),

    /** Half of a move that someone else in it has disputed. */
    Held("held"),

    /** The same, and the sender doesn't know whether the other phone has it. It matters only where that does. */
    Out("out"),

    /** The sender deleted it, and it counts only for as long as the other person says that it should. */
    Deleted("deleted"),

    /** The sender deleted this half of a move, and it counts because someone else in it says that it should. */
    Back("back"),

    /** The sender deleted this half of a move, and tells it in case the other person has just disputed that. */
    Gone("gone");

    val disputed: Boolean get() = this == Disputed || this == Fixed
}

/** What a change does, for the words on the other phone. The lines say what is written. */
enum class What(val code: String) {
    Add("add"), Edit("edit"), Delete("delete"), Settle("settle"), Reverse("reverse"),
    Move("move"), TakeBack("take_back"), PutBack("put_back"),

    /** "It's the same one": the sender had recorded the same thing, and deletes their own. */
    Same("same"),

    /** An entry only the sender counts, offered to the other person. This one waits for an answer. */
    Offer("offer"),
    Dispute("dispute"), Accept("accept"), Withdraw("withdraw"),

    /** From the phone that made a move: whether it counts, now that someone else in it has spoken. */
    Count("count")
}

enum class Kind(val code: String) {
    Plain(""),

    /** Part of a move between three people. Only the mover's phone knows the rest of it. */
    Move("move"),

    /** An opening balance, which stands for entries that are gone. */
    Opening("opening")
}

/** What a change does to one entry. */
sealed interface Line {
    val uid: String

    /** An entry that is new to both phones. */
    data class Put(
        override val uid: String,
        val amountMinor: Long,
        val timestamp: Long,
        val note: String,
        val kind: Kind = Kind.Plain
    ) : Line

    /**
     * A correction. [note] and [timestamp] are null where it leaves them alone. Two people who had typed
     * the same debt each keep their own words for it, and changing the amount mustn't replace them.
     */
    data class Edit(
        override val uid: String,
        val amountMinor: Long,
        val timestamp: Long? = null,
        val note: String? = null
    ) : Line

    data class Remove(override val uid: String) : Line

    /** It stops counting. Without [whole], only the last change to it does, and what was before it counts. */
    data class Dispute(override val uid: String, val whole: Boolean) : Line

    /** It counts after all, as it is now. */
    data class Accept(override val uid: String) : Line

    /** Whoever made what is disputed takes it back. */
    data class Withdraw(override val uid: String) : Line

    /** Half of a move, from the phone that has the other half. */
    data class Count(override val uid: String, val counts: Boolean) : Line
}

/** The same thing seen from the other side: what was owed to them is owed by you. */
fun Op.mirrored(): Op = when (this) {
    is Op.Change -> copy(lines = lines.map { it.mirrored() })
    is Op.History -> copy(entries = entries.map { it.copy(amountMinor = -it.amountMinor) })
    else -> this
}

private fun Line.mirrored(): Line = when (this) {
    is Line.Put -> copy(amountMinor = -amountMinor)
    is Line.Edit -> copy(amountMinor = -amountMinor)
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
        "gone" to strings(gone),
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
        "id" to id.json(), "what" to what.code.json(), "seen" to seen.json(),
        "lines" to jsonArray(lines.map { it.toJson() }),
        "covers" to strings(covers)
    )
    is Op.Answer -> typed("answer", "yes" to strings(yes), "no" to strings(no))
    is Op.Leave -> typed("leave")
}

private fun HistoryEntry.toJson(): JsonObject = jsonObject(
    "uid" to uid.json(), "amount" to amountMinor.json(), "time" to timestamp.json(), "note" to note.json(),
    *listOfNotNull(
        if (kind != Kind.Plain) "kind" to kind.code.json() else null,
        if (kept) "kept" to true.json() else null,
        if (made) "made" to true.json() else null,
        if (fresh) "fresh" to true.json() else null,
        if (standing != Standing.Counts) "standing" to standing.code.json() else null
    ).toTypedArray()
)

private fun Line.toJson(): JsonObject = when (this) {
    is Line.Put -> jsonObject(
        "put" to uid.json(), "amount" to amountMinor.json(), "time" to timestamp.json(), "note" to note.json(),
        *listOfNotNull(if (kind != Kind.Plain) "kind" to kind.code.json() else null).toTypedArray()
    )
    is Line.Edit -> jsonObject(
        "edit" to uid.json(), "amount" to amountMinor.json(),
        *listOfNotNull(timestamp?.let { "time" to it.json() }, note?.let { "note" to it.json() }).toTypedArray()
    )
    is Line.Remove -> jsonObject("remove" to uid.json())
    is Line.Dispute -> jsonObject("dispute" to uid.json(), "whole" to whole.json())
    is Line.Accept -> jsonObject("accept" to uid.json())
    is Line.Withdraw -> jsonObject("withdraw" to uid.json())
    is Line.Count -> jsonObject("count" to uid.json(), "counts" to counts.json())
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
        gone = uids("gone", MAX_COVERS),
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
        seen = place("seen"),
        lines = items("lines", MAX_LINES).map { it.toLine() }.also { check(it.isNotEmpty()) },
        covers = uids("covers", MAX_COVERS)
    )
    "answer" -> Op.Answer(ids("yes"), ids("no"))
    "leave" -> Op.Leave
    else -> throw Unreadable(newer = true)
}

private fun JsonObject.toHistoryEntry() = HistoryEntry(
    uid = need { string("uid") }.also { check(it.isUid()) },
    amountMinor = amount(),
    timestamp = place("time").also { check(it <= MAX_TIME) },
    note = need { string("note") }.also { check(it.length <= MAX_NOTE_CHARS) },
    kind = kind(),
    kept = flag("kept"),
    made = flag("made"),
    fresh = flag("fresh"),
    standing = if (get("standing") == null) Standing.Counts
    else need { string("standing") }.let { code -> Standing.entries.find { it.code == code } ?: throw Unreadable(newer = true) }
)

private fun JsonObject.flag(key: String): Boolean = if (get(key) == null) false else need { bool(key) }

private fun JsonObject.toLine(): Line {
    fun uid(key: String): String? = string(key)?.also { check(it.isUid()) }
    fun time() = place("time").also { check(it <= MAX_TIME) }
    fun note() = need { string("note") }.also { check(it.length <= MAX_NOTE_CHARS) }
    uid("put")?.let { return Line.Put(it, amount(), time(), note(), kind()) }
    uid("edit")?.let { return Line.Edit(it, amount(), if (get("time") == null) null else time(), if (get("note") == null) null else note()) }
    uid("remove")?.let { return Line.Remove(it) }
    uid("dispute")?.let { uid -> return Line.Dispute(uid, need { bool("whole") }) }
    uid("accept")?.let { return Line.Accept(it) }
    uid("withdraw")?.let { return Line.Withdraw(it) }
    uid("count")?.let { uid -> return Line.Count(uid, need { bool("counts") }) }
    throw Unreadable(newer = false)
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
