package com.kg.merapaisa.sync

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.firebase.FirebaseApp
import com.kg.merapaisa.sync.crypto.KeyVault
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith

/** Nothing about connecting may run on a phone that has connected with nobody. */
@RunWith(AndroidJUnit4::class)
class AsleepTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun firebaseDoesNotStartWithTheApp() {
        assertEquals(emptyList<FirebaseApp>(), FirebaseApp.getApps(context))
        assertThrows(PackageManager.NameNotFoundException::class.java) {
            context.packageManager.getProviderInfo(
                ComponentName(context, "com.google.firebase.provider.FirebaseInitProvider"),
                0
            )
        }
    }

    @Test
    fun firebaseRegistersNothingByItself() {
        val info = context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
        assertFalse(info.metaData.getBoolean("firebase_messaging_auto_init_enabled", true))
        assertFalse(info.metaData.getBoolean("firebase_analytics_collection_enabled", true))
    }

    @Test
    fun keysWithNobodyToUseThemWakeNothingWhenTheAppOpens() = runBlocking {
        // What a QR that nobody answered leaves: keys, and nobody connected or waited for.
        context.getSharedPreferences("mera_paisa_waking", Context.MODE_PRIVATE).edit().clear().commit()
        val keys = KeyVault(context).also { it.getOrCreate() }
        val graph = SyncGraph.get(context)
        assumeFalse("somebody is connected on this phone", graph.engine.isNeeded())
        val work = WorkManager.getInstance(context)
        val jobs = listOf("mera-paisa-connections", "mera-paisa-connections-sometimes")
        try {
            graph.onStart()
            // A turn with the relay, or finding it out of reach, and whatever follows it.
            val until = SystemClock.elapsedRealtime() + 30_000
            while (graph.lastTurn.value == null && SystemClock.elapsedRealtime() < until) delay(100)
            delay(3_000)
            assertEquals(emptyList<WorkInfo>(), jobs.flatMap { work.getWorkInfosForUniqueWork(it).get() }.filter { !it.state.isFinished })
            assertEquals(emptyList<FirebaseApp>(), FirebaseApp.getApps(context))
        } finally {
            keys.delete()
            jobs.forEach { work.cancelUniqueWork(it) }
        }
    }
}
