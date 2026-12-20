package com.kg.merapaisa.sync.store

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.kg.merapaisa.data.Person

/*
 * What this phone keeps about the people it is connected with. Every table here is empty until the
 * first connection, and none of them is ever added up: a balance is the sum of `transactions`, and
 * a disputed entry is here instead, where no total can reach it.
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
    /** The last message in which each person settled or undid a stretch of the history. */
    val squaredByMe: Long = 0,
    val squaredByThem: Long = 0,
    /** Entries changed here that the other phone may not have heard of when the two compare, as JSON. */
    val fresh: String = "",
    /** A message came that only a later version of the app can read, so everything after it waits. */
    val newer: Boolean = false,
    val notify: Boolean = true,
    val createdAt: Long,
    val lastHeardAt: Long = 0
)

/** One entry both phones have, after the last message about it. Deleted ones stay, to be disputed. */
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
    val kind: String,
    /** Who recorded it. */
    val maker: String,
    /** What it is, and what it was before the last change, each as JSON. */
    val version: String,
    val before: String,
    val dispute: String,
    /** Changed by its maker since it was disputed, and waiting to be accepted. */
    val fixed: Boolean,
    /** For half of a move: whether it counts, as the phone that made the move says. Null until it does. */
    val held: Boolean?,
    val touchedByMe: Long,
    val touchedByThem: Long,
    /** For half of a move made here: which turn of it this is. The other half has the same. */
    val turn: String,
    /** The line that closed what only this phone counts, beside a Settle up or a Reverse, and what it closed. */
    val closing: String,
    val closes: String,
    /** What Move to your ledger wrote in the group, as JSON. */
    val payment: String
)

/** An entry that a comparing left over, or that was offered again, until the other person answers. */
@Entity(
    tableName = "sync_offers",
    primaryKeys = ["channelId", "offerId"],
    foreignKeys = [ForeignKey(ChannelRow::class, ["channelId"], ["channelId"], onDelete = ForeignKey.CASCADE)]
)
data class OfferRow(
    val channelId: String,
    val offerId: String,
    val mine: Boolean,
    /** What both phones call the entry. */
    val uid: String,
    /** This phone's row for it, as JSON. */
    val row: String,
    val words: String,
    val state: String,
    val seq: Long
)

/** Something this person did that came to nothing, because the other one was first. Kept until they have read it. */
@Entity(
    tableName = "sync_undone",
    primaryKeys = ["channelId", "changeId"],
    foreignKeys = [ForeignKey(ChannelRow::class, ["channelId"], ["channelId"], onDelete = ForeignKey.CASCADE)]
)
data class UndoneRow(
    val channelId: String,
    val changeId: String,
    val what: String,
    val uid: String,
    val at: Long
)

/** Half of a move with someone whose phone doesn't have it, out of the ledger while the other half is disputed. */
@Entity(
    tableName = "sync_aside",
    indices = [Index("personId")],
    foreignKeys = [ForeignKey(Person::class, ["id"], ["personId"], onDelete = ForeignKey.CASCADE)]
)
data class AsideRow(
    @PrimaryKey
    val uid: String,
    val personId: Long,
    /** The turn of the move that it goes with. */
    val turn: String,
    /** The row, as JSON. */
    val row: String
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
    /** What only this phone knows about it, as JSON: its own rows for the entries in it, and what goes with them. */
    val own: String = "",
    /** What it does is in [SharedEntryRow] already, so it only has to be sent. */
    val taken: Boolean = false,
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
