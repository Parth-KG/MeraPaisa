package com.kg.merapaisa.sync.crypto

import com.kg.merapaisa.data.JsonArray
import com.kg.merapaisa.data.JsonObject
import com.kg.merapaisa.data.base64UrlEncode
import com.kg.merapaisa.data.parseJson
import com.kg.merapaisa.sync.keysSigningWith
import com.kg.merapaisa.sync.newKeys
import com.kg.merapaisa.sync.sharedCases
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceKeysTest {

    /** The relay's own tests check these very requests, so the two can't come to sign different things. */
    @Test
    fun `requests are signed the way the relay reads them`() {
        val cases = (parseJson(sharedCases("signatures.json")) as JsonArray).items.map { it as JsonObject }
        assertTrue(cases.size >= 3)
        cases.forEach { case ->
            fun text(key: String) = case.string(key)!!
            val keys = keysSigningWith(text("secretKey"), text("publicKey"))
            val body = text("body").toByteArray()
            val time = text("time").toLong()
            assertEquals(text("publicKey"), keys.signingKey)
            assertEquals(text("deviceId"), keys.deviceId)
            assertEquals(text("signedText"), signedRequest(text("method"), text("path"), time, body))
            assertEquals(
                mapOf("mp-device" to text("deviceId"), "mp-time" to text("time"), "mp-signature" to text("signature")),
                keys.requestHeaders(text("method"), text("path"), time, body)
            )
        }
    }

    @Test
    fun `what is sealed for one phone opens there and nowhere else`() {
        val asha = newKeys()
        val secret = randomBytes(200)
        val sealed = sealFor(asha.agreementKey, secret, "invite one")!!
        assertArrayEquals(secret, asha.open(sealed, "invite one"))
        assertNull("another phone", newKeys().open(sealed, "invite one"))
        assertNull("another invite", asha.open(sealed, "invite two"))
        for (i in sealed.indices step 5) {
            assertNull(asha.open(sealed.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }, "invite one"))
        }
        assertNull(asha.open(ByteArray(0), "invite one"))
    }

    @Test
    fun `a key that isn't one is refused`() {
        assertNull(sealFor("short", ByteArray(1), "x"))
        assertNull(sealFor("", ByteArray(1), "x"))
        assertNull(deviceIdOf("not base64!"))
        assertNull(deviceIdOf(base64UrlEncode(ByteArray(31))))
    }

    @Test
    fun `secrets kept in the database open only with this phone's keys, in their own place`() {
        val keys = newKeys()
        val secret = randomBytes(32)
        val kept = keys.wrap(secret, "channel one")
        assertArrayEquals(secret, keys.unwrap(kept, "channel one"))
        assertNull("moved to another row", keys.unwrap(kept, "channel two"))
        assertNull("restored onto another phone", newKeys().unwrap(kept, "channel one"))
        assertNull(keys.unwrap("", "channel one"))
        assertNull(keys.unwrap("not base64!", "channel one"))
    }

    @Test
    fun `ids have the shapes the relay takes`() {
        assertTrue(Regex("[a-z2-7]{52}").matches(newKeys().deviceId))
        val ids = List(1_000) { newRandomId() }
        assertTrue(ids.all { Regex("[A-Za-z0-9_-]{22}").matches(it) })
        assertEquals(1_000, ids.toSet().size)
        assertNotNull(newKeys())
    }
}
