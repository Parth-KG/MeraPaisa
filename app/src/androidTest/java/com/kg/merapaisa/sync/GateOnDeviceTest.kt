package com.kg.merapaisa.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kg.merapaisa.data.AppDatabase
import com.kg.merapaisa.sync.rules.Surroundings
import org.junit.After
import org.junit.runner.RunWith

/** The gate over the real database, with everything it says it stored read back from there. */
@RunWith(AndroidJUnit4::class)
class GateOnDeviceTest : GateChecks() {

    private lateinit var db: AppDatabase

    override fun home(around: Surroundings): Home {
        db = emptyDatabase()
        return databaseHome(db, around)
    }

    @After
    fun close() = db.close()
}
