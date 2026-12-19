package com.kg.merapaisa.sync.store

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.kg.merapaisa.data.Person

/*
 * What this phone keeps about the people it is connected with. Every table here is empty until the
 * first connection, and none of them is ever added up: a balance is the sum of `transactions`, and
 * something still waiting for a yes is here instead, where no total can reach it.
 *
 * What the words mean is in `sync/rules`.
 */

/** A connection with one person's phone. */
@Entity(
    tableName = "sync_channels",
    indices = [Index("personId", unique = true)],
    foreignKeys = [ForeignKey(Person::class, ["id"], ["personId"], onDelete = ForeignKey.SET_NULL)]
)
data class ChannelRow(
    @PrimaryKey
    val channelId: String,
    /** Null when a restore replaced the people, until the connection finds its person by [personUid]. */
    val personId: Long?,
    val personUid: String,
    /** This phone made the QR or link, so it is the one that matches the two histories. */
    val inviter: Boolean,
    val stage: String,
    /** The other phone: its id at the relay, the key that signs what it sends, and its owner's chosen name. */
    val peerDeviceId: String,
    val peerSignKey: String,
    val peerName: String,
    val currency: String,
    /** The connection's key, sealed by this phone's own. A copy restored to another phone can't be opened. */
    val wrappedKey: String,
    /** The last message applied. Written with what it changed, in one transaction. */
    val cursorSeq: Long = 0,
    /** While the two phones compare, the message that asked for it. */
    val startSeq: Long = 0,
    /** How many messages each phone has written here. [peerCount] is -1 after this phone missed some. */
    val sentCount: Long = 0,
    val peerCount: Long = 0,
    /** What was counted after recent messages, as JSON, for checking against what the other phone says. */
    val tallies: String = "",
    val wantsCompare: Boolean = false,
    val comparedAt: Long = 0,
    /** A message came that only a later version of the app can read, so everything after it waits. */
    val newer: Boolean = false,
    val notify: Boolean = true,
    val createdAt: Long,
    val lastHeardAt: Long = 0
)

/** One entry both phones count, as they agreed it. */
@Entity(
    tableName = "sync_entries",
    primaryKeys = ["channelId", "uid"],
    foreignKeys = [ForeignKey(ChannelRow::class, ["channelId"], ["channelId"], onDelete = ForeignKey.CASCADE)]
)
data class SharedEntryRow(
    val channelId: String,
    /** What both phones call it. */
    val uid: String,
    /** The uid of this phone's own row for it, which differs where two people had typed the same debt. */
    val localUid: String,
    val version: Int,
    val amountMinor: Long,
    /** The words the other phone has. This phone's row may say more, as both halves of a move do. */
    val note: String,
    val kind: String,
    /** For half of a move: whether this phone has the other half, and so gathers everyone's yes. */
    val hub: Boolean,
    /** Kept after a delete, so a late message about it isn't taken for something new. */
    val deleted: Boolean
)

/**
 * What is particular about an entry that only this phone counts. Apart from [SharedEntryRow] because
 * the two can have the same uid: what both phones call one entry, and this phone's own row for another.
 */
@Entity(
    tableName = "sync_marks",
    primaryKeys = ["channelId", "localUid"],
    foreignKeys = [ForeignKey(ChannelRow::class, ["channelId"], ["channelId"], onDelete = ForeignKey.CASCADE)]
)
data class MarkRow(
    val channelId: String,
    val localUid: String,
    /** Why it isn't offered to the other person by itself. Empty while it is. */
    val mark: String,
    /** What both phones call it, where that isn't its own uid. Otherwise empty. */
    val name: String
)

/** A change waiting for a yes, or how it ended, for one connection. A move has one row for each. */
@Entity(
    tableName = "sync_changes",
    primaryKeys = ["changeId", "channelId"],
    indices = [Index("channelId")],
    foreignKeys = [ForeignKey(ChannelRow::class, ["channelId"], ["channelId"], onDelete = ForeignKey.CASCADE)]
)
data class ChangeRow(
    val changeId: String,
    val channelId: String,
    val what: String,
    val mine: Boolean,
    val state: String,
    /** Whose phone has the last word once everyone has answered. Empty when the answer is the last word. */
    val decider: String,
    /** How many more people have to say yes. */
    val others: Int,
    /** The entries a Reverse cancels, and the version of each, as JSON. */
    val covers: String,
    /** Its place in the relay's order, or 0 until the relay has numbered it. */
    val seq: Long,
    val createdAt: Long,
    val endedAt: Long = 0
)

/** One entry a change would write or delete. Lines with no channel are for this phone alone. */
@Entity(
    tableName = "sync_change_lines",
    primaryKeys = ["changeId", "channelId", "line"],
    indices = [Index("personId")],
    foreignKeys = [ForeignKey(Person::class, ["id"], ["personId"], onDelete = ForeignKey.CASCADE)]
)
data class ChangeLineRow(
    val changeId: String,
    /** Empty for someone who isn't connected, whose half of a move waits with the rest. */
    val channelId: String,
    val line: Int,
    val personId: Long?,
    /** What both phones call it, and the uid of this phone's own row for it. */
    val uid: String,
    val localUid: String,
    val baseVersion: Int,
    val remove: Boolean,
    /** Closes what only this phone counts, beside a Reverse. The other phone never hears of it. */
    val closing: Boolean = false,
    val amountMinor: Long,
    /** Null where the change leaves the time or the words alone. */
    val timestamp: Long?,
    /** This phone's words, and the words the other phone gets. They differ only for a move. */
    val note: String?,
    val sentNote: String?,
    val kind: String,
    val moveId: String = "",
    val paidByUpi: Boolean = false,
    /** What Move to your ledger writes in the group once it is approved, as JSON. */
    val groupPayment: String = ""
)

/** A history sent or received in parts, while two phones compare what they have. */
@Entity(
    tableName = "sync_history",
    primaryKeys = ["channelId", "mine", "part"],
    foreignKeys = [ForeignKey(ChannelRow::class, ["channelId"], ["channelId"], onDelete = ForeignKey.CASCADE)]
)
data class HistoryPartRow(
    val channelId: String,
    val mine: Boolean,
    val part: Int,
    val parts: Int,
    /** The message that asked for it. A later one replaces the whole of it. */
    val startSeq: Long,
    val body: String
)

/** What is still to be sent, in order. A row goes once the relay has numbered it. */
@Entity(
    tableName = "sync_outbox",
    indices = [Index("channelId"), Index("envelopeId", unique = true)],
    foreignKeys = [ForeignKey(ChannelRow::class, ["channelId"], ["channelId"], onDelete = ForeignKey.CASCADE)]
)
data class OutboxRow(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val channelId: String,
    val envelopeId: String,
    val body: String,
    /** Something the other person should hear about now. */
    val urgent: Boolean,
    /** Its number and what was counted then, given before it is first sent and kept for every try. */
    val number: Long = 0,
    val tally: String = "",
    val attempts: Int = 0,
    val createdAt: Long
)

/** A QR or link this phone made, or one it has used and is waiting on. */
@Entity(
    tableName = "sync_invites",
    indices = [Index("personId")],
    foreignKeys = [ForeignKey(Person::class, ["id"], ["personId"], onDelete = ForeignKey.CASCADE)]
)
data class InviteRow(
    @PrimaryKey
    val inviteId: String,
    val mine: Boolean,
    val personId: Long,
    /** "qr" or "link". */
    val kind: String,
    val state: String,
    val channelId: String = "",
    /** The invite's secret, or the key the joiner made, sealed by this phone's own key. */
    val wrappedSecret: String,
    /** What is known of the other phone so far, as JSON. */
    val peer: String = "",
    val createdAt: Long,
    val expiresAt: Long
)
