package com.kg.merapaisa.sync.rules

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
 *
 * A phone keeps what is agreed, which is what every message the relay has numbered made of it, and its
 * own changes that have no number yet. What it shows is the one with the other on top, worked out again
 * each time. So what someone records counts at once, and still gives way to whatever came first.
 */

/** What a rule needs from outside: the time, and names for new things. */
interface Surroundings {
    val now: Long

    /** For a change or a message. */
    fun newId(): String

    /** For an entry. */
    fun newUid(): String
}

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

/** Why an entry that only this phone counts stays here. */
enum class Mark {
    /** The two balances were the same without it, or it is half of a move that came back. It can be added for the other person too. */
    Kept,

    /** They folded it into an opening balance, or this is one and they have what went into it. It can't be added. */
    CountedThere,

    /** A Settle up or a Reverse has closed it on this phone, so it can never count on the other. */
    Closed
}

enum class Stage {
    /** Waiting for the other phone to show that it holds the key. */
    Pairing,

    /** Both phones are comparing what they have. Only new entries can be recorded. */
    Matching,
    Active,

    /** This phone missed something, or its ledger was replaced. It has asked to compare. */
    Lost,

    /** Ended by this person, or by the other one and this person has read it. */
    Left,

    /** The other person removed it. */
    PeerLeft,

    /** The other phone is gone without a word: not seen for months, or another one of theirs took its place. */
    Gone,

    /** This phone has lost the keys to it, as after moving to a new one. */
    Cut;

    val over: Boolean get() = this >= Left
}

/** A message waiting to be sent. [number] and [tally] are given when it is first sent, and then kept. */
data class Outgoing(
    val envelopeId: String,
    val op: Op,
    val own: Own = Own(),
    /** What it does is in [Side.agreed] already, so it only has to be sent. */
    val taken: Boolean = false,
    val urgent: Boolean = false,
    val number: Long = 0,
    val tally: Tally? = null
) {
    /** It says something about the ledger, and not only about the connection. */
    val aboutEntries: Boolean get() = op is Op.Change
}

/** Something this person did that came to nothing, because somebody else was first. They are told of it. */
data class Undone(val id: String, val what: What, val uid: String, val at: Long)

/** What this phone said it has, while comparing. [localUids] runs beside the entries. */
data class OwnHistory(
    val entries: List<HistoryEntry>,
    val localUids: List<String>,
    val gone: List<String>,
    val cleared: List<String>
)

/** What a comparing has done on this phone, for its person to read. */
data class Compared(
    /** What both had, and so counts once. Only said of the first. */
    val matched: Int = 0,
    /** What only the other one had and counts here too from then on, and the other way round. */
    val theirs: Int = 0,
    val mine: Int = 0,
    /** Where the two balances were the same without them, what each has kept to itself instead. */
    val keptHere: Int = 0,
    val keptThere: Int = 0,
    /** What the other one had deleted. */
    val gone: Int = 0
)

/** One connection, as this phone sees it, with its person's ledger. */
data class Side(
    val channelId: String,
    /** Whose ledger it is, on this phone. */
    val personId: Long,
    /** This phone made the QR or link. It is the one that matches the two histories. */
    val inviter: Boolean,
    val stage: Stage = Stage.Pairing,
    /** The ledger as this person sees it. What is [shown] is in it, and what only this phone counts. */
    val rows: Map<String, Row> = emptyMap(),
    /** Entries folded into an opening balance here, by uid. */
    val cleared: Set<String> = emptySet(),
    val agreed: Agreed = Agreed(),
    /** By the uid of this phone's own row. */
    val marks: Map<String, Mark> = emptyMap(),
    /**
     * What both phones call a row that only this one counts, by the row's own uid, where the two differ.
     * The other phone can have some other entry under that uid, which mustn't be taken for this row.
     */
    val names: Map<String, String> = emptyMap(),
    val outbox: List<Outgoing> = emptyList(),
    val undone: List<Undone> = emptyList(),
    /** The last message applied. */
    val cursor: Long = 0,
    /** How many messages each phone has written. [heard] is [UNKNOWN] after this phone missed some. */
    val sent: Long = 0,
    val heard: Long = 0,
    /** While comparing, the message that asked for it, and the histories so far. */
    val start: Long = 0,
    val ownHistory: OwnHistory? = null,
    val peerHistory: Map<Int, Op.History> = emptyMap(),
    /** Entries changed here that the other phone may not have heard of when the histories are compared. */
    val fresh: Set<String> = emptySet(),
    /** What was counted after each recent message that changed it. */
    val tallies: List<Tally> = emptyList(),
    /** The two phones disagree, or a message is missing. */
    val wantsCompare: Boolean = false,
    val comparedAt: Long = 0,
    /** Null once this person has read it. */
    val compared: Compared? = null,
    val heardAt: Long = 0,
    /** A message came that only a later version of the app can read. Everything after it waits. */
    val newer: Boolean = false
) {
    val ended: Boolean get() = stage.over

    /** Ended, and this person has still to read it. */
    val endUnread: Boolean get() = ended && stage != Stage.Left

    /** Ended, with nothing left to say or to settle. */
    val finished: Boolean get() = stage == Stage.Left && agreed.entries.isEmpty() && undone.isEmpty()

    /** The other phone is being asked what it has, or is about to be. */
    val comparing: Boolean get() = connected && (stage != Stage.Active || outbox.any { it.op is Op.Compare })

    /** Removed here, and the relay hasn't heard yet. */
    val leaving: Boolean get() = outbox.any { it.op is Op.Leave }

    /** What is recorded for this person goes to their phone too. */
    val connected: Boolean get() = !ended && !leaving

    val balanceMinor: Long get() = rows.values.sumOf { it.amountMinor }

    /** What this phone has done and the relay hasn't numbered. */
    val pending: List<Outgoing> get() = outbox.filter { it.aboutEntries && !it.taken }

    /** What this phone shows: what is agreed, with its own changes on top. */
    val shown: Agreed by lazy {
        pending.fold(agreed) { agreed, out ->
            when (val op = out.op) {
                is Op.Change -> agreed.apply(op, By.Me, UNNUMBERED, out.own) ?: agreed
                else -> agreed
            }
        }
    }

    /** Rows that only this phone counts, for good or for now. */
    val alone: Map<String, Row> get() = rows - shown.rows.keys

    /** Rows that this phone has and doesn't count, because they are disputed, by their own uid. */
    val outside: Map<String, Row>
        get() = shown.entries.values.filter { it.isOutside }.flatMap { listOfNotNull(it.now.row, it.closing) }.associateBy { it.uid }

    /** A Settle up or a Reverse has closed it here, and nothing about it is left to settle. */
    fun isClosed(localUid: String): Boolean = marks[localUid] == Mark.Closed || localUid in shown.closed

    /** All that a Settle up or a Reverse closed here along with it, even where that doesn't count now. */
    internal val everClosed: Set<String> get() = shown.entries.values.flatMap { it.closes.keys }.toSet()
}

/** Half of a move with someone whose phone doesn't have it, taken out of the ledger while the move doesn't count. */
data class Aside(
    val personId: Long,
    val row: Row,
    /** The turn it goes with, as [Shared.turn] names it: its own, or the one before where nobody else has its own. */
    val turn: String
)

const val UNKNOWN = -1L

/**
 * The whole phone, for what reaches past one person: a move, whose halves count together or not at all.
 */
data class Phone(
    val sides: Map<String, Side> = emptyMap(),
    /** The ledgers of people who aren't connected. */
    val ledgers: Map<Long, Map<String, Row>> = emptyMap(),
    /** By the uid of the row. */
    val aside: Map<String, Aside> = emptyMap()
) {
    fun sideOf(personId: Long): Side? = sides.values.firstOrNull { it.personId == personId }
}
