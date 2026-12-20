package com.kg.merapaisa.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kg.merapaisa.data.AppDatabase
import com.kg.merapaisa.sync.rules.Stage
import com.kg.merapaisa.sync.rules.Surroundings
import com.kg.merapaisa.sync.store.Book
import com.kg.merapaisa.sync.store.ChannelRow
import com.kg.merapaisa.sync.store.SyncStore
import kotlinx.coroutines.runBlocking

object OnDevice : Runner {
    override fun <T> run(step: suspend () -> T): T = runBlocking { step() }
}

/** The app's own database, empty, and gone once it is closed. */
fun emptyDatabase(): AppDatabase =
    Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).build()

/** A phone whose ledger and connections are in [db]. */
fun databaseHome(db: AppDatabase, around: Surroundings, kept: Book = SyncStore(db)) =
    Home(db.personDao(), db.groupDao(), kept, around, OnDevice, close = { db.syncDao().deleteChannel(it) }) { channelId, personId, inviter ->
        db.syncDao().insertChannel(
            ChannelRow(
                channelId = channelId, personId = personId, personUid = "", inviter = inviter, stage = Stage.Pairing.name,
                peerDeviceId = "", peerSignKey = "", peerName = "", currency = "INR", wrappedKey = "a key", createdAt = 0
            )
        )
    }
