package com.kg.merapaisa.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kg.merapaisa.data.AppDatabase
import org.junit.After
import org.junit.runner.RunWith

/** Backups of a phone that is connected with somebody, over the real database. */
@RunWith(AndroidJUnit4::class)
class RestoringOnDeviceTest : RestoringChecks() {
    private val open = ArrayList<AppDatabase>()

    override fun handset(name: String): Handset {
        val db = emptyDatabase().also { open += it }
        val around = TestTime(network)
        return Handset(name, databaseHome(db, around), db.syncDao(), network, around)
    }

    @After
    fun close() = open.forEach { it.close() }
}
