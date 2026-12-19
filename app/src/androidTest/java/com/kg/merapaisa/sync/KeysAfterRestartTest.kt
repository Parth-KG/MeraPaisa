package com.kg.merapaisa.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kg.merapaisa.sync.crypto.KeyVault
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Whether a phone's Keystore still opens the keys after a restart, which no test can do by itself.
 * Run it by hand, with a restart between the two. Without `restart` it does nothing:
 *
 * `am instrument -w -e class …KeysAfterRestartTest -e restart before`, and then `-e restart after`.
 */
@RunWith(AndroidJUnit4::class)
class KeysAfterRestartTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val step = InstrumentationRegistry.getArguments().getString("restart")
    private val vault = KeyVault(context)

    /** Only this test writes it, so keys without it belong to a real connection. */
    private val note = File(context.cacheDir, "keys-after-restart")

    @Test
    fun before() {
        assumeTrue(step == "before")
        assumeTrue("this phone has connections", !vault.hasKeys())
        val keys = vault.getOrCreate()
        note.writeText(keys.deviceId + "\n" + keys.wrap(SECRET, "restart"))
    }

    @Test
    fun after() {
        assumeTrue(step == "after")
        assumeTrue("run it with `before` first", note.exists())
        val (deviceId, wrapped) = note.readLines()
        try {
            val keys = vault.existing()
            assertNotNull("the keys are still there", keys)
            assertEquals(deviceId, keys!!.deviceId)
            assertArrayEquals(SECRET, keys.unwrap(wrapped, "restart"))
        } finally {
            vault.delete()
            note.delete()
        }
    }

    private companion object {
        val SECRET = ByteArray(32) { it.toByte() }
    }
}
