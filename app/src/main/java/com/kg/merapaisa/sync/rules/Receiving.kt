package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.sync.wire.Line
import com.kg.merapaisa.sync.wire.Message
import com.kg.merapaisa.sync.wire.Op
import com.kg.merapaisa.sync.wire.Tally
import com.kg.merapaisa.sync.wire.What
import com.kg.merapaisa.sync.wire.mirrored

/** A comparing that this phone starts by itself runs at most this often, so a fault can't make it go round. */
const val COMPARE_EVERY_MS = 24L * 60 * 60 * 1000

/** One message, as the relay hands it over. */
sealed interface Arrived {
    /** This phone's own, which comes back only to say where it fell. */
    data class Own(val envelopeId: String) : Arrived

    /** The other phone's. Null when it can't be opened, or isn't something the app writes. */
    data class Theirs(val message: Message?) : Arrived
}

/**
 * Halves of moves that this phone has taken out of this person's ledger. [held] are those that someone else in
 * the move disputes, and the rest were deleted.
 */
internal class Out(val rows: Map<String, Row> = emptyMap(), val held: Set<String> = emptySet())

/**
 * Applies the message the relay numbered [seq].
 *
 * Both phones apply the same messages in the same order, their own among them, so whatever is decided
 * here comes out the same on both. Nothing that only this phone knows may decide whether a message counts.
 *
 * A message from a later version of the app never gets here: see [waitForUpdate].
 */
internal fun Side.receive(seq: Long, arrived: Arrived, out: Out, around: Surroundings): Side {
    // The answer to an older request, or a channel that waits for the app to be updated.
    if (seq <= cursor || newer) return this
    // Some are gone, because this phone was away for longer than the relay keeps them.
    if (seq > cursor + 1) return missed(seq - 1, around).receive(seq, arrived, out, around)
    val here = copy(cursor = seq)
    if (ended) return here
    return when (arrived) {
        is Arrived.Own -> {
            val sent = outbox.firstOrNull { it.envelopeId == arrived.envelopeId }
                // This phone's data is older than what it has sent.
                ?: return here.cut(around).lose(around)
            // What was taken in already did here whatever it was going to do.
            if (sent.taken) here.copy(outbox = outbox - sent) else here.apply(sent.op, seq, sent, out, around)
        }
        is Arrived.Theirs -> here.copy(heardAt = around.now).hear(arrived.message, seq, out, around)
    }
}

private fun Side.hear(message: Message?, seq: Long, out: Out, around: Surroundings): Side {
    if (message == null) return copy(wantsCompare = true)
    // The relay could hand the same message over again under another number.
    if (message.number <= heard) return this
    val missing = heard != UNKNOWN && message.number > heard + 1
    return this
        .copy(
            heard = message.number,
            wantsCompare = wantsCompare || missing || disagreesWith(message.tally)
        )
        .forgetTalliesBefore(message.tally)
        .apply(message.op.mirrored(), seq, null, out, around)
}

/** [sent] is the message as this phone had written it, when it is its own. It leaves the outbox with this. */
private fun Side.apply(op: Op, seq: Long, sent: Outgoing?, out: Out, around: Surroundings): Side {
    val mine = sent != null
    val here = if (sent == null || sent.aboutEntries) this else copy(outbox = outbox - sent)
    return when (op) {
        is Op.Hello, is Op.Compare -> here.startMatching(seq, out, around)
        is Op.Leave -> here.end(if (mine) Stage.Left else Stage.PeerLeft, around)
        is Op.History -> if (mine || stage != Stage.Matching || op.start != start) here else here.hearHistory(op)
        is Op.Pairs -> if (stage != Stage.Matching || op.start != start || mine != inviter || leaving) here else here.match(op, seq, out, around)
        is Op.Change -> when {
            // What each phone sent before it heard of the comparing is in the histories.
            stage != Stage.Active && stage != Stage.Lost -> if (sent == null) here else here.changing { copy(outbox = outbox - sent) }
            sent != null -> here.numberOwn(op, seq, sent, around)
            else -> here.hearChange(op, seq, around)
        }.counted(seq, agreed)
    }
}

/** Stops at a message from a later version. The same message is read again once the app is updated. */
fun Side.waitForUpdate(): Side = copy(newer = true)

fun Side.updated(): Side = copy(newer = false)

// ---------------------------------------------------------------------------------------------
// Changes
// ---------------------------------------------------------------------------------------------

/** This phone's own change has its place now. If something came before it, it may have come to nothing. */
private fun Side.numberOwn(op: Op.Change, seq: Long, sent: Outgoing, around: Surroundings): Side =
    when (val next = agreed.apply(op, By.Me, seq, sent.own)) {
        null -> changing { copy(outbox = outbox - sent) }.tell(op, around)
        else -> changing { copy(agreed = next, outbox = outbox - sent) }
    }

private fun Side.hearChange(op: Op.Change, seq: Long, around: Surroundings): Side {
    val rows = op.lines.filterIsInstance<Line.Put>().associate { put ->
        put.uid to Row(rowFor(put.uid, around), put.amountMinor, put.timestamp, put.note, put.kind, fromPeer = true)
    }
    val closes = if (op.what == What.Settle) closingAll(agreed, rows.values.first(), around) else Own()
    val next = agreed.apply(op, By.Them, seq, closes.copy(rows = rows)) ?: return this
    return closing(closes).changing { copy(agreed = next) }
}

/**
 * This phone's own row for something new from the other one. Mostly it goes by the same name. But what
 * they call it can be the name of a row here that isn't theirs.
 */
private fun Side.rowFor(uid: String, around: Surroundings): String = if (uid in rows || uid in names || uid in everClosed) around.newUid() else uid

// ---------------------------------------------------------------------------------------------
// Counting
// ---------------------------------------------------------------------------------------------

internal fun Side.tallyAt(seq: Long): Tally = Tally(seq, agreed.entries.size, agreed.sumMinor)

/** Remembers what is counted from this message on, if it changed anything. */
private fun Side.counted(seq: Long, before: Agreed): Side =
    if (stage != Stage.Active || agreed === before) this else copy(tallies = tallies + tallyAt(seq))

/** Whether the other phone counted something else at the moment it speaks of. */
private fun Side.disagreesWith(theirs: Tally?): Boolean {
    if (theirs == null || stage != Stage.Active) return false
    val ours = tallies.lastOrNull { it.seq <= theirs.seq } ?: return false
    return ours.count != theirs.count || ours.sumMinor != -theirs.sumMinor
}

/** The other phone never speaks of an earlier moment than it already has. */
private fun Side.forgetTalliesBefore(theirs: Tally?): Side {
    if (theirs == null) return this
    val current = tallies.indexOfLast { it.seq <= theirs.seq }
    return if (current <= 0) this else copy(tallies = tallies.drop(current))
}

/**
 * Nothing counts after this. Each phone keeps its ledger as it stands, and an entry that is still disputed
 * stays marked, with nobody left to settle it with.
 */
internal fun Side.end(stage: Stage, around: Surroundings): Side = cut(around).run {
    copy(
        stage = stage, outbox = emptyList(), fresh = emptySet(),
        ownHistory = null, peerHistory = emptyMap(), tallies = emptyList(), wantsCompare = false, newer = false
    )
}
