package com.kg.merapaisa.sync

import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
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
}
