package com.kg.merapaisa.sync.store

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** Plain reads and writes of the connection tables. What they mean is for `sync/rules` to say. */
@Dao
interface SyncDao {

    /** Asked before every write to the ledger, so that a phone connected with nobody does nothing else. */
    @Query("SELECT EXISTS(SELECT 1 FROM sync_channels)")
    suspend fun hasAnyone(): Boolean

    @Query("SELECT * FROM sync_channels ORDER BY createdAt ASC, channelId ASC")
    suspend fun channels(): List<ChannelRow>

    @Query("SELECT * FROM sync_channels WHERE channelId = :channelId")
    suspend fun channel(channelId: String): ChannelRow?

    @Insert
    suspend fun insertChannel(channel: ChannelRow)

    @Update
    suspend fun updateChannel(channel: ChannelRow)

    @Query("DELETE FROM sync_channels WHERE channelId = :channelId")
    suspend fun deleteChannel(channelId: String)

    /** For the screens, which show what each connection is doing. */
    @Query("SELECT * FROM sync_channels ORDER BY createdAt ASC, channelId ASC")
    fun watchChannels(): Flow<List<ChannelRow>>

    @Query("SELECT * FROM sync_invites ORDER BY createdAt ASC, inviteId ASC")
    suspend fun invites(): List<InviteRow>

    @Query("SELECT * FROM sync_invites ORDER BY createdAt ASC, inviteId ASC")
    fun watchInvites(): Flow<List<InviteRow>>

    @Query("SELECT * FROM sync_invites WHERE inviteId = :inviteId")
    suspend fun invite(inviteId: String): InviteRow?

    @Insert
    suspend fun insertInvite(invite: InviteRow)

    @Update
    suspend fun updateInvite(invite: InviteRow)

    @Query("DELETE FROM sync_invites WHERE inviteId = :inviteId")
    suspend fun deleteInvite(inviteId: String)

    @Query("SELECT * FROM sync_entries")
    suspend fun entries(): List<SharedEntryRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putEntries(entries: List<SharedEntryRow>)

    @Query("DELETE FROM sync_entries WHERE channelId = :channelId AND uid = :uid")
    suspend fun deleteEntry(channelId: String, uid: String)

    @Query("SELECT * FROM sync_marks")
    suspend fun marks(): List<MarkRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putMarks(marks: List<MarkRow>)

    @Query("DELETE FROM sync_marks WHERE channelId = :channelId AND localUid = :localUid")
    suspend fun deleteMark(channelId: String, localUid: String)

    @Query("SELECT * FROM sync_offers ORDER BY seq ASC, rowid ASC")
    suspend fun offers(): List<OfferRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putOffers(offers: List<OfferRow>)

    @Query("DELETE FROM sync_offers WHERE channelId = :channelId AND offerId = :offerId")
    suspend fun deleteOffer(channelId: String, offerId: String)

    @Query("SELECT * FROM sync_undone ORDER BY at ASC, rowid ASC")
    suspend fun undone(): List<UndoneRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putUndone(undone: List<UndoneRow>)

    @Query("DELETE FROM sync_undone WHERE channelId = :channelId AND changeId = :changeId")
    suspend fun deleteUndone(channelId: String, changeId: String)

    @Query("SELECT * FROM sync_aside")
    suspend fun aside(): List<AsideRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAside(halves: List<AsideRow>)

    @Query("DELETE FROM sync_aside WHERE turn = :turn")
    suspend fun deleteAside(turn: String)

    @Query("SELECT * FROM sync_history ORDER BY channelId ASC, part ASC")
    suspend fun history(): List<HistoryPartRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putHistory(parts: List<HistoryPartRow>)

    @Query("DELETE FROM sync_history WHERE channelId = :channelId AND mine = :mine")
    suspend fun deleteHistory(channelId: String, mine: Boolean)

    @Query("SELECT * FROM sync_outbox ORDER BY id ASC")
    suspend fun outbox(): List<OutboxRow>

    @Query("SELECT COUNT(*) FROM sync_outbox")
    suspend fun outboxCount(): Int

    /** For sending what waits as soon as something does. */
    @Query("SELECT COUNT(*) FROM sync_outbox")
    fun outboxCounts(): Flow<Int>

    @Insert
    suspend fun insertOutbox(messages: List<OutboxRow>)

    @Query("UPDATE sync_outbox SET body = :body, own = :own, taken = :taken, number = :number, tally = :tally WHERE envelopeId = :envelopeId")
    suspend fun changeOutbox(envelopeId: String, body: String, own: String, taken: Boolean, number: Long, tally: String)

    @Query("DELETE FROM sync_outbox WHERE envelopeId = :envelopeId")
    suspend fun deleteOutbox(envelopeId: String)
}
