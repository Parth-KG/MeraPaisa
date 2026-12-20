package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.Line
import com.kg.merapaisa.sync.wire.Op
import com.kg.merapaisa.sync.wire.What
import com.kg.merapaisa.sync.wire.mirrored

/** How an entry stands for both phones after some message. Amounts are as you see them. */
data class Look(
    val maker: String?,
    val counts: Long?,
    /** As it was left last, and null when that was a delete. */
    val latest: Long?,
    val disputed: String,
    val fixed: Boolean,
    val held: Boolean?
)

/**
 * The same rules a second time, from the design and not from the app: what two phones should make of the
 * messages the relay has numbered. It starts where a comparing ended, and goes on until the next.
 */
class Reference(private val you: String, private val them: String, entries: Map<String, Look>, moves: Set<String>, waiting: Map<String, Pair<String, Long>>, offerers: Map<String, String>) {

    private class Said(val by: String?, val seq: Long, val amount: Long?)

    private class Thing(val maker: String?, val move: Boolean, first: Said) {
        val said = mutableListOf(first)
        var disputed = ""
        var fixed = false
        var held: Boolean? = null
        val touched = HashMap<String, Long>()

        fun counts(): Long? = when {
            held == false || disputed == "whole" -> null
            disputed == "change" || (held == true && said.last().amount == null) -> said.getOrNull(said.size - 2)?.amount
            else -> said.last().amount
        }

        /** The one who can put right what is disputed. */
        fun answers() = if (disputed == "change" && !move) said.last().by else maker
    }

    private val things = HashMap<String, Thing>()
    private class Waits(val owner: String, val uid: String, val amount: Long, val since: Long)

    private val offers = HashMap<String, Waits>()
    private val squared = HashMap<String, Long>()

    init {
        entries.forEach { (uid, look) ->
            things[uid] = Thing(look.maker, uid in moves, Said(look.maker, 0, look.latest)).also {
                it.disputed = look.disputed
                it.fixed = look.fixed
                it.held = look.held
                if (look.latest == null && look.counts != null) it.said.add(0, Said(look.maker, 0, look.counts))
            }
        }
        waiting.forEach { (id, offer) -> offers[id] = Waits(offerers.getValue(id), offer.first, offer.second, 0) }
    }

    fun looks(): Map<String, Look> = things.mapValues { (_, t) -> Look(t.maker, t.counts(), t.said.last().amount, t.disputed, t.fixed, t.held) }

    private fun other(who: String) = if (who == you) them else you

    /** Whether the message did anything at all. */
    fun read(seq: Long, who: String, told: Op): Boolean = when (val op = if (who == you) told else told.mirrored()) {
        is Op.Answer -> answered(seq, who, op)
        is Op.Change -> changed(seq, who, op)
        else -> true
    }

    private fun answered(seq: Long, who: String, op: Op.Answer): Boolean {
        for (id in op.yes) {
            val offer = offers[id] ?: continue
            val uid = offer.uid
            if (offer.owner == who || uid in things) continue
            things[uid] = Thing(offer.owner, id in movesOffered, Said(offer.owner, offer.since, offer.amount)).also { it.touched[who] = seq }
            offers.values.removeAll { it.uid == uid }
        }
        op.no.forEach { offers.remove(it) }
        return true
    }

    /** Those of them that are part of a move. */
    val movesOffered = HashSet<String>()

    private fun changed(seq: Long, who: String, op: Op.Change): Boolean {
        if (op.what == What.Offer) {
            val put = op.lines.single() as Line.Put
            if (put.uid in things || offers.values.any { it.owner == who && it.uid == put.uid }) return false
            if (put.kind == Kind.Move) movesOffered += op.id
            offers[op.id] = Waits(who, put.uid, put.amountMinor, seq)
            return true
        }
        val balance = op.what == What.Settle || op.what == What.Reverse
        if (balance && (squared[other(who)] ?: 0) > op.seen) return false
        for (uid in op.covers) {
            val thing = things[uid] ?: return false
            if (thing.counts() == null || (thing.touched[other(who)] ?: 0) > op.seen) return false
        }
        val done = op.lines.count { line -> line(seq, who, op.seen, line).also { if (it) things[line.uid]?.let { t -> t.touched[who] = seq } } }
        if (done > 0 && (balance || op.what == What.TakeBack || op.what == What.PutBack)) squared[who] = seq
        return done > 0
    }

    private fun line(seq: Long, who: String, seen: Long, line: Line): Boolean {
        if (line is Line.Put) {
            if (line.uid in things) return false
            things[line.uid] = Thing(who, line.kind == Kind.Move, Said(who, seq, line.amountMinor))
            return true
        }
        val thing = things[line.uid] ?: return false
        val last = thing.said.last()
        val crossed = last.by == other(who) && last.seq > seen
        when (line) {
            is Line.Edit -> {
                if (crossed || last.amount == null || (thing.move && thing.maker != who)) return false
                // New words for a move leave it the same move.
                if (thing.move && line.amountMinor == last.amount) { if (thing.disputed != "") thing.fixed = true; return true }
                if (thing.disputed != "" && thing.answers() != who) return false
                if (thing.disputed != "") { thing.said[thing.said.size - 1] = Said(who, seq, line.amountMinor); thing.fixed = true }
                else thing.said += Said(who, seq, line.amountMinor)
            }
            is Line.Remove -> {
                if (crossed || (thing.move && thing.maker != who)) return false
                if (last.amount == null) return thing.move && things.remove(line.uid) != null
                when {
                    thing.disputed == "" || (thing.move && thing.disputed == "whole") -> {
                        thing.said += Said(who, seq, null)
                        thing.disputed = ""; thing.fixed = false; thing.held = null
                    }
                    thing.answers() != who -> return false
                    thing.disputed == "whole" -> things.remove(line.uid)
                    else -> { thing.said[thing.said.size - 1] = Said(who, seq, null); thing.fixed = true }
                }
            }
            is Line.Dispute -> {
                if (thing.disputed != "" || (thing.move && last.amount == null && crossed)) return false
                val whole = if (thing.move) last.amount != null else line.whole
                if (thing.move || whole) { if (thing.maker != other(who) || (whole && last.amount == null)) return false }
                else if (crossed || last.by != other(who) || thing.said.size < 2) return false
                thing.disputed = if (whole) "whole" else "change"
                thing.fixed = false
            }
            is Line.Accept -> {
                if (thing.disputed == "" || thing.answers() != other(who) || crossed) return false
                thing.disputed = ""; thing.fixed = false
            }
            is Line.Withdraw -> {
                if (thing.answers() != who || (thing.disputed == "" && !thing.move)) return false
                if (thing.disputed == "whole" || (thing.move && last.amount != null)) things.remove(line.uid)
                else {
                    val back = thing.said[thing.said.size - 2]
                    // What came before that isn't known any more, so it can't be disputed as a change again.
                    thing.said.clear()
                    thing.said += back
                    thing.disputed = ""; thing.fixed = false
                    if (thing.move) thing.held = null
                }
            }
            is Line.Count -> {
                if (!thing.move || thing.maker != who) return false
                thing.held = line.counts
            }
            is Line.Put -> error("above")
        }
        return true
    }
}
