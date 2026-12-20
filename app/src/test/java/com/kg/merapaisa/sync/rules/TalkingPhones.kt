package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.Message

/** Three phones that talk through a relay with nothing wrong with it, for a test to make people do things on. */
abstract class TalkingPhones {

    protected var made = 0
    protected var clock = 1_800_000_000_000L
    protected val around = object : Surroundings {
        override val now get() = clock
        override fun newId() = "c${++made}"
        override fun newUid() = "u${++made}"
    }

    /** Phones that always reach each other, in order. Parth is connected with Rondu on "r" and Sasti on "s". */
    protected val phones = mutableMapOf("parth" to Phone(), "rondu" to Phone(), "sasti" to Phone())
    protected val members = mapOf("r" to listOf("parth", "rondu"), "s" to listOf("parth", "sasti"))
    protected val log = mapOf("r" to ArrayList<Triple<String, String, Message>>(), "s" to ArrayList())

    protected fun row(uid: String, amount: Long, note: String = "Lunch", at: Long = clock, kind: Kind = Kind.Plain, moveId: String = "") =
        Row(uid, amount, at, note, kind, moveId)

    protected fun connect(channel: String, mine: List<Row> = emptyList(), theirs: List<Row> = emptyList(), cleared: Set<String> = emptySet()) {
        val them = members.getValue(channel)[1]
        phones["parth"] = phones.getValue("parth").with(
            channel, Side(channel, if (channel == "r") 1 else 2, inviter = true, rows = mine.associateBy { it.uid }).greet("Parth", "INR", around)
        )
        phones[them] = Phone(mapOf(channel to Side(channel, 1, inviter = false, rows = theirs.associateBy { it.uid }, cleared = cleared)))
        talk()
    }

    /** Both remove it and [by] makes a new one, with [between] in the middle and [meanwhile] before either has heard of the other. */
    protected fun connectAgain(channel: String, by: String = "parth", meanwhile: () -> Unit = {}, between: () -> Unit = {}) {
        members.getValue(channel).forEach { change(it) { ended(channel, Stage.Left, around) } }
        between()
        log.getValue(channel).clear()
        members.getValue(channel).forEach { who ->
            change(who, channel) {
                Side(channel, personId, inviter = who == by, rows = rows, cleared = cleared).following(this).let { if (who == by) it.greet(by, "INR", around) else it }
            }
        }
        meanwhile()
        talk()
    }

    protected fun side(who: String, channel: String) = phones.getValue(who).sides.getValue(channel)
    protected fun change(who: String, step: Phone.() -> Phone) { phones[who] = phones.getValue(who).step() }
    protected fun change(who: String, channel: String, step: Side.() -> Side) = change(who) { with(channel, sides.getValue(channel).step()) }

    /** A tap that can be done, as the gate does it. */
    protected fun tap(who: String, step: Phone.() -> Asked) = change(who) { (step() as Asked.Ok).phone.settleMoves(around) }
    protected fun refused(who: String, step: Phone.() -> Asked): Refusal = (phones.getValue(who).step() as Asked.No).why

    protected fun post(who: String, channel: String) {
        change(who, channel) { stamped() }
        side(who, channel).toSend.filter { out -> log.getValue(channel).none { it.second == out.envelopeId } }
            .forEach { log.getValue(channel) += Triple(who, it.envelopeId, Message(it.number, it.tally, it.op)) }
    }

    protected fun read(who: String, channel: String) {
        val all = log.getValue(channel)
        while (side(who, channel).cursor < all.size && !side(who, channel).newer) {
            val seq = side(who, channel).cursor + 1
            val (from, id, message) = all[seq.toInt() - 1]
            change(who) { receive(channel, seq, if (from == who) Arrived.Own(id) else Arrived.Theirs(message), around) }
        }
    }

    protected fun talk() = repeat(8) {
        for ((channel, who) in members) who.filter { channel in phones.getValue(it).sides }.forEach { post(it, channel); read(it, channel) }
    }

    /** Both did something without having heard of the other, and the relay got these in this order. */
    protected fun atOnce(channel: String, vararg first: String) {
        first.forEach { post(it, channel) }
        talk()
    }

    protected fun Phone.change(person: Long, uid: String, to: Row?): List<Written> =
        listOf(Written(person, (sideOf(person)?.rows ?: ledgers.getValue(person)).getValue(uid), to))

    protected fun records(who: String, row: Row, person: Long = 1) = tap(who) { record(listOf(person to row), around) }
    protected fun edits(who: String, uid: String, amount: Long, note: String? = null) = tap(who) {
        val row = sideOf(1)!!.rows.getValue(uid)
        edit(change(1, uid, row.copy(amountMinor = amount, note = note ?: row.note)), around)
    }
    protected fun deletes(who: String, uid: String) = tap(who) { delete(change(1, uid, null), around) }
    protected fun settles(who: String, uid: String = "z") = tap(who) { settleUp(listOf(Written(1, null, row(uid, -sideOf(1)!!.balanceMinor, "Settled"))), around) }
    protected fun reversing(since: Long, uid: String = "z"): Phone.() -> Asked = {
        val sum = sideOf(1)!!.rows.values.filter { it.timestamp >= since }.sumOf { it.amountMinor }
        reverse(1, since, listOf(Written(1, null, row(uid, -sum, "Reversed", at = clock + 1_000))), around)
    }

    protected fun balances(channel: String) = members.getValue(channel).map { side(it, channel).balanceMinor }
    protected fun entry(who: String, uid: String, channel: String = "r") = side(who, channel).shown.entries[uid]
    protected fun offerTo(who: String, channel: String = "r") = side(who, channel).toAnswer().single()
    protected fun yes(who: String, vararg ids: String) = tap(who) { approve(1, ids.toSet(), around) }
    protected fun no(who: String, vararg ids: String) = tap(who) { decline(1, ids.toSet(), around) }

    // --- Moves ---

    protected fun half(uid: String, amount: Long, note: String, at: Long = clock) = row(uid, amount, note, at, Kind.Move, "m")

    /** Rondu's debt to Parth goes to Sasti, with words of its own for Sasti. */
    protected fun moves(sasti: Long = 2, at: Long = clock) = tap("parth") {
        move(
            listOf(Written(1, null, half("m1", -100, "Moved to Sasti", at)), Written(sasti, null, half("m2", 100, "Moved from Rondu", at))),
            mapOf(2L to "From a friend"), around
        )
    }

    protected fun takesBack(at: Long, sign: Long = 1, uids: Pair<String, String> = "t1" to "t2") = listOf(
        Written(1, null, half(uids.first, 100 * sign, "Move to Sasti taken back", at)), Written(2, null, half(uids.second, -100 * sign, "Move from Rondu taken back", at))
    )

    /** Deletes the move, as the ledger does: both halves of it and of everything that came after it. */
    protected fun deletesMove(sasti: Long = 2) = tap("parth") {
        delete(listOf(1L, sasti).flatMap { p -> (sideOf(p)?.rows ?: ledgers.getValue(p)).values.filter { it.moveId == "m" }.map { Written(p, it, null) } }, around)
    }

    protected fun everyone() = balances("r") + balances("s")
}

/** For asking whether something could be done, without doing it. */
object ThisTest : Surroundings {
    override val now = 1_800_000_000_000L
    private var made = 0
    override fun newId() = "t${++made}"
    override fun newUid() = "t${++made}"
}
