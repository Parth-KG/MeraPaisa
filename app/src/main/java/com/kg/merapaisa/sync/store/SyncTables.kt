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
    /** The last message that changed what both phones count. */
    val effectSeq: Long = 0,
    /** How many messages each phone has written here. A number skipped means one was lost. */
    val sentCount: Long = 0,
    val peerCount: Long = 0,
    /** What was counted after recent messages, for checking against what the other phone says. */
    val tallies: String = "",
    val wantsCompare: Boolean = false,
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
    val timestamp: Long,
    /** The words the other phone has. This phone's row may say more, as both halves of a move do. */
    val note: String,
    val kind: String,
    /** For half of a move: whether this phone has the other half, and so gathers everyone's yes. */
    val hub: Boolean,
    /** Kept after a delete, so a late message about it isn't taken for something new. */
    val deleted: Boolean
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
    /** It comes from the first connection: the phone that has it counts it already. */
    val fromHistory: Boolean,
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
    val action: String,
    val uid: String,
    val baseVersion: Int,
    val amountMinor: Long,
    val timestamp: Long,
    /** This phone's words, and the words the other phone gets. They differ only for a move. */
    val note: String,
    val sentNote: String,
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
    /** Names this sending of it. A later one replaces it whole. */
    val setId: String,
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
