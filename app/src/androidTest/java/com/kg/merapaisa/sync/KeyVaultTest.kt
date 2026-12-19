package com.kg.merapaisa.sync

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import com.kg.merapaisa.sync.crypto.ChannelBox
import com.kg.merapaisa.sync.crypto.KeyVault
import com.kg.merapaisa.sync.crypto.newRandomId
import com.kg.merapaisa.sync.crypto.randomBytes
import com.kg.merapaisa.sync.crypto.sealFor
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The keys on a real phone, with its own Keystore. */
@RunWith(AndroidJUnit4::class)
class KeyVaultTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val vault = KeyVault(context)

    private var keysAreTheTests = false

    /**
     * A debug app that has really connected with someone keeps its keys. The tidying up runs even when
     * this stops a test, so it has to know as well.
     */
    @Before
    fun onlyOnAPhoneWithNoConnections() {
        assumeTrue("this phone has connections", !vault.hasKeys())
        keysAreTheTests = true
    }

    @After
    fun tidy() {
        if (keysAreTheTests) vault.delete()
    }

    @Test
    fun lookingForKeysMakesNone() {
        assertNull(vault.existing())
        assertFalse(vault.hasKeys())
    }

    @Test
    fun theSameKeysComeBack() {
        val made = vault.getOrCreate()
        val again = KeyVault(context).existing()!!
        assertEquals(made.deviceId, again.deviceId)
        assertEquals(made.agreementKey, again.agreementKey)

        val secret = randomBytes(32)
        assertArrayEquals(secret, again.unwrap(made.wrap(secret, "channel"), "channel"))
        assertArrayEquals(secret, again.open(sealFor(made.agreementKey, secret, "invite")!!, "invite"))
        val channel = newRandomId()
        val sealed = ChannelBox(channel, secret).seal("hello".toByteArray(), made)!!
        assertArrayEquals("hello".toByteArray(), ChannelBox(channel, secret).open(sealed, again.signingKey))
    }

    @Test
    fun theyAreSealedByTheKeystoreAndNotReadableInTheFile() {
        val keys = vault.getOrCreate()
        val sealedByKeystore = AndroidKeysetManager.Builder()
            .withSharedPref(context, "signing", KeyVault.PREFS)
            .withMasterKeyUri("android-keystore://${KeyVault.MASTER_ALIAS}")
            .build()
            .isUsingKeystore
        assertTrue("the Keystore is in use on this phone", sealedByKeystore)
        val stored = context.getSharedPreferences(KeyVault.PREFS, Context.MODE_PRIVATE).all.values.joinToString()
        assertFalse(stored.contains(keys.signingKey))
    }

    @Test
    fun deletingThemIsForGood() {
        val first = vault.getOrCreate()
        val kept = first.wrap(randomBytes(32), "channel")
        vault.delete()
        assertNull(vault.existing())
        val second = vault.getOrCreate()
        assertNotEquals(first.deviceId, second.deviceId)
        assertNull(second.unwrap(kept, "channel"))
    }
}
