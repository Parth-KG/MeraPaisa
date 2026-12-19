package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.sync.wire.Cover
import com.kg.merapaisa.sync.wire.HistoryEntry
import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.Op
import com.kg.merapaisa.sync.wire.Tally
import com.kg.merapaisa.sync.wire.What

/*
 * What a phone knows about the people it is connected with, as plain data.
 *
 * The rules in this package take one of these and something that happened, and give back the next one.
 * They read no database, no clock and no network, which is what lets a test run them thousands of
 * times over with phones that die at the worst moment. The app loads a state, applies a rule, and
 * stores what is different, all in one database transaction.
 */

/** A line of one person's ledger, as `transactions` has it. Amounts are this phone's. */
data class Row(
    val uid: String,
    val amountMinor: Long,
    val timestamp: Long,
    val note: String,
    val kind: Kind = Kind.Plain,
    val moveId: String = "",
    val byUpi: Boolean = false,
    /** It came from the other person, by a link or a connection. */
    val fromPeer: Boolean = false
)

/** An entry both phones count. */
data class Shared(
    val uid: String,
    /** This phone's own row for it. Two people who had typed the same debt each keep their own. */
    val localUid: String,
    val version: Int,
    val amountMinor: Long,
    /** The words the other phone has for it. */
    val note: String,
    val kind: Kind,
    /** For part of a move: whether this phone made the move, and so knows everyone in it. */
    val hub: Boolean,
    val deleted: Boolean = false
)

/** Why an entry that only this phone counts isn't offered to the other person by itself. */
enum class Mark {
    /** They declined it. It can be offered again. */
    Kept,

    /** They folded it into an opening balance, which counts it there. It can't be offered. */
    CountedThere,

    /** A Settle up or a Reverse has closed it on this phone, so it can never count on the other. */
    Closed
}

/** One entry that a change writes or deletes. */
data class ChangeLine(
    val uid: String,
    /** This phone's row for it, where that has a uid of its own. */
    val localUid: String = uid,
    /** The version it changes, or 0 for something new. */
    val base: Int = 0,
    val remove: Boolean = false,
    val amountMinor: Long = 0,
    /** Null where the change leaves the time or the words alone. */
    val timestamp: Long? = null,
    val note: String? = null,
    /** What the other person gets to read, which differs from [note] only in a move. */
    val sentNote: String? = note,
    val kind: Kind = Kind.Plain,
    val moveId: String = "",
    val byUpi: Boolean = false,
    /** What Move to your ledger writes in the group at the same moment. The rules only carry it. */
    val groupPayment: String = ""
)

enum class ChangeState(val open: Boolean) {
    /** Not numbered by the relay yet, so the other phone may not have it. */
    Unsent(true),

    /** Waits on this phone for the yes of the person who started it. Only for a move. */
    Later(true),
    Waiting(true),

    /** This yes is in, and someone else's is still needed. */
    Approved(true),

    /** This phone has the last word and has given it. The relay hasn't numbered it yet. */
    Decided(true),

    Applied(false),
    Declined(false),
    Withdrawn(false),

    /** Someone else in it said no, or it turned out to be the same as another entry. */
    Dropped(false),

    /** Something else changed the same entry first, or the histories were compared again. */
    Void(false),

    /** The connection was removed while it waited. */
    Cancelled(false)
}

/** Who has the last word. With [Nobody] it is the answer itself. */
enum class Decider { Nobody, Me, Them }

/** Something that counts once the other person approves it. */
data class Change(
    val id: String,
    val what: What,
    val mine: Boolean,
    val lines: List<ChangeLine>,
    val state: ChangeState = ChangeState.Unsent,
    val decider: Decider = Decider.Nobody,
    val others: Int = 0,
    /** What a Reverse cancels. Version 0 is an entry only this phone counts. */
    val covers: List<Cover> = emptyList(),
    /**
     * The entry that closes what a Reverse covers on this phone alone. Its amount is worked out when it
     * is written, because a Settle up may have closed some of that by then.
     */
    val closing: ChangeLine? = null,
    /** Its place in the relay's order, or 0. */
    val seq: Long = 0,
    val createdAt: Long = 0,
    val endedAt: Long = 0
) {
    val open: Boolean get() = state.open

    /** Open, and the relay has put it in order, so both phones know of it. */
    val standing: Boolean get() = open && seq > 0
}

enum class Stage {
    /** Waiting for the other phone to show that it holds the key. */
    Pairing,

    /** Both phones are comparing what they have. The ledger stands still for this person. */
    Matching,
    Active,

    /** This phone missed something, or its ledger was replaced. It has asked to compare. */
    Lost,

    /** Ended, by this person or the other. */
    Left,
    PeerLeft
}

/** A message waiting to be sent. [number] and [tally] are given when it is first sent, and then kept. */
data class Outgoing(
    val envelopeId: String,
    val op: Op,
    val urgent: Boolean = false,
    val number: Long = 0,
    val tally: Tally? = null
)

/** What this phone said it has, while comparing. [localUids] runs beside the entries. */
data class OwnHistory(val entries: List<HistoryEntry>, val localUids: List<String>, val cleared: List<String>)

/** One connection, as this phone sees it, with its person's ledger. */
data class Side(
    val channelId: String,
    /** Whose ledger it is, on this phone. */
    val personId: Long,
    /** This phone made the QR or link. It is the one that matches the two histories. */
    val inviter: Boolean,
    val stage: Stage = Stage.Pairing,
    val rows: Map<String, Row> = emptyMap(),
    /** Entries folded into an opening balance here, by uid. */
    val cleared: Set<String> = emptySet(),
    val entries: Map<String, Shared> = emptyMap(),
    /** By the uid of this phone's own row. */
    val marks: Map<String, Mark> = emptyMap(),
    /**
     * What both phones call a row that only this one counts, by the row's own uid, where the two differ.
     * The other phone can have some other entry under that uid, which mustn't be taken for this row.
     */
    val names: Map<String, String> = emptyMap(),
    val changes: Map<String, Change> = emptyMap(),
    val outbox: List<Outgoing> = emptyList(),
    /** The last message applied. */
    val cursor: Long = 0,
    /** How many messages each phone has written. [heard] is [UNKNOWN] after this phone missed some. */
    val sent: Long = 0,
    val heard: Long = 0,
    /** While comparing, the message that asked for it, and the histories so far. */
    val start: Long = 0,
    val ownHistory: OwnHistory? = null,
    val peerHistory: Map<Int, Op.History> = emptyMap(),
    /** What was counted after each recent message that changed it. */
    val tallies: List<Tally> = emptyList(),
    /** The two phones disagree, or a message is missing. */
    val wantsCompare: Boolean = false,
    val comparedAt: Long = 0,
    val heardAt: Long = 0,
    /** A message came that only a later version of the app can read. Everything after it waits. */
    val newer: Boolean = false
) {
    val ended: Boolean get() = stage == Stage.Left || stage == Stage.PeerLeft

    /** Ended by this person, who needn't be told of it. */
    val endedHere: Boolean get() = stage == Stage.Left

    /** Removed here, and the relay hasn't heard yet. */
    val leaving: Boolean get() = outbox.any { it.op is Op.Leave }

    /** What is recorded for this person waits for their yes. Otherwise it is written at once, as ever. */
    val connected: Boolean get() = !ended && !leaving

    val balanceMinor: Long get() = rows.values.sumOf { it.amountMinor }
}

/**
 * A line of a change that nobody else has to approve, and that still waits with the rest: half of a
 * move with someone who isn't connected, or whose phone never had that half.
 */
data class Loose(val personId: Long, val line: ChangeLine)

const val UNKNOWN = -1L

/**
 * The whole phone, for what reaches past one person: a move, whose halves count together or not at all.
 */
data class Phone(
    val sides: Map<String, Side> = emptyMap(),
    /** The ledgers of people who aren't connected, as far as a waiting move touches them. */
    val ledgers: Map<Long, Map<String, Row>> = emptyMap(),
    /** By the id of the change they belong to. */
    val loose: Map<String, List<Loose>> = emptyMap()
) {
    fun sideOf(personId: Long): Side? = sides.values.firstOrNull { it.personId == personId }

    /**
     * Rows of one person that can't be changed until something is answered, by uid: for someone who isn't
     * connected too, when their entries are part of a Reverse or of a move that waits for another person.
     */
    fun heldRows(personId: Long): Set<String> {
        val waiting = loose.values.flatten().map { it.line }
        val moves = waiting.map { it.moveId }.filter { it.isNotEmpty() }.toSet()
        val rows = (sideOf(personId)?.rows ?: ledgers[personId].orEmpty()).values
        return sideOf(personId)?.heldRows().orEmpty() +
            sides.values.flatMap { side -> side.changes.values.filter { it.open }.flatMap { it.covers } }.filter { it.version == 0 }.map { it.uid } +
            waiting.map { it.localUid } +
            rows.filter { it.moveId in moves }.map { it.uid }
    }
}
