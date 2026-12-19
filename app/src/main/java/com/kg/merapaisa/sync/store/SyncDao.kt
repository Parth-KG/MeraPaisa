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

    @Query("SELECT * FROM sync_changes ORDER BY createdAt ASC, seq ASC, rowid ASC")
    suspend fun changes(): List<ChangeRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putChanges(changes: List<ChangeRow>)

    @Query("DELETE FROM sync_changes WHERE channelId = :channelId AND changeId = :changeId")
    suspend fun deleteChange(channelId: String, changeId: String)

    @Query("SELECT * FROM sync_change_lines ORDER BY changeId ASC, channelId ASC, line ASC")
    suspend fun lines(): List<ChangeLineRow>

    @Insert
    suspend fun insertLines(lines: List<ChangeLineRow>)

    @Query("DELETE FROM sync_change_lines WHERE channelId = :channelId AND changeId = :changeId")
    suspend fun deleteLines(channelId: String, changeId: String)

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

    @Query("UPDATE sync_outbox SET number = :number, tally = :tally WHERE envelopeId = :envelopeId")
    suspend fun numberOutbox(envelopeId: String, number: Long, tally: String)

    @Query("DELETE FROM sync_outbox WHERE envelopeId = :envelopeId")
    suspend fun deleteOutbox(envelopeId: String)
}
