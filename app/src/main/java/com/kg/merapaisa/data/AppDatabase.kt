package com.kg.merapaisa.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.kg.merapaisa.sync.store.AsideRow
import com.kg.merapaisa.sync.store.ChannelRow
import com.kg.merapaisa.sync.store.HistoryPartRow
import com.kg.merapaisa.sync.store.InviteRow
import com.kg.merapaisa.sync.store.MarkRow
import com.kg.merapaisa.sync.store.OfferRow
import com.kg.merapaisa.sync.store.OutboxRow
import com.kg.merapaisa.sync.store.SharedEntryRow
import com.kg.merapaisa.sync.store.SyncDao
import com.kg.merapaisa.sync.store.UndoneRow

@Database(
    entities = [
        Person::class,
        Transaction::class,
        Group::class,
        GroupMember::class,
        Expense::class,
        ExpenseShare::class,
        AppliedPayload::class,
        RetiredUid::class,
        ChannelRow::class,
        SharedEntryRow::class,
        MarkRow::class,
        OfferRow::class,
        UndoneRow::class, AsideRow::class,
        HistoryPartRow::class,
        OutboxRow::class,
        InviteRow::class
    ],
    version = 15,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun personDao(): PersonDao

    abstract fun groupDao(): GroupDao

    abstract fun syncDao(): SyncDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "mera_paisa_db"
                ).addMigrations(
                    MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8,
                    MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12,
                    MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15
                ).build()
                INSTANCE = instance
                instance
            }
        }
    }
}