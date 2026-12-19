package com.kg.merapaisa.sync.crypto

import com.kg.merapaisa.data.base64UrlDecode
import com.kg.merapaisa.data.base64UrlEncode
import com.kg.merapaisa.sync.newKeys
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class EnvelopeTest {

    private val asha = newKeys()
    private val bilal = newKeys()
    private val secret = randomBytes(32)
    private val channel = newRandomId()
    private val box = ChannelBox(channel, secret)
    private val message = """{"v":1,"n":1,"t":"leave"}""".toByteArray()

    @Test
    fun `what one phone seals the other opens, and knows who wrote it`() {
        val sealed = box.seal(message, asha)!!
        assertArrayEquals(message, ChannelBox(channel, secret).open(sealed, asha.signingKey))
        assertNull("not as if Bilal wrote it", box.open(sealed, bilal.signingKey))
    }

    @Test
    fun `nothing else opens it`() {
        val sealed = box.seal(message, asha)!!
        assertNull("another key", ChannelBox(channel, randomBytes(32)).open(sealed, asha.signingKey))
        assertNull("another connection", ChannelBox(newRandomId(), secret).open(sealed, asha.signingKey))
        assertNull("another numbering of the key", ChannelBox(channel, secret, epoch = 2).open(sealed, asha.signingKey))
    }

    @Test
    fun `any changed byte is refused`() {
        val sealed = base64UrlDecode(box.seal(message, asha)!!)!!
        for (i in sealed.indices) {
            val changed = sealed.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertNull("byte $i", box.open(base64UrlEncode(changed), asha.signingKey))
        }
    }

    @Test
    fun `anything cut short, empty or random is refused without a crash`() {
        val sealed = box.seal(message, asha)!!
        for (length in 0 until sealed.length step 7) assertNull(box.open(sealed.take(length), asha.signingKey))
        val random = Random(1)
        repeat(500) { assertNull(box.open(base64UrlEncode(random.nextBytes(random.nextInt(700))), asha.signingKey)) }
        assertNull(box.open("not base64 at all!", asha.signingKey))
        assertNull(box.open(sealed, "not a key"))
    }

    /** Both phones hold the key, so only the signature stops one of them writing as the other. */
    @Test
    fun `someone holding the key still can't write as the other person`() {
        val sealed = box.seal(message, bilal)!!
        assertNull(box.open(sealed, asha.signingKey))
    }

    @Test
    fun `the same message never looks the same twice`() {
        assertNotEquals(box.seal(message, asha), box.seal(message, asha))
    }

    @Test
    fun `sizes say almost nothing`() {
        val random = Random(2)
        fun size(length: Int) = base64UrlDecode(box.seal(random.nextBytes(length), asha)!!)!!.size
        assertEquals("a short note and a long one look alike", size(20), size(300))
        val sizes = (1..60_000 step 997).map(::size).toSet()
        assertEquals(listOf(512, 2_048, 8_192, 32_768, 65_536).map { it + 45 }.toSet(), sizes)
    }

    @Test
    fun `the largest fits what the relay takes, and more is refused rather than cut`() {
        val random = Random(3)
        assertTrue(box.seal(random.nextBytes(65_400), asha)!!.length <= 90_000)
        assertNull(box.seal(random.nextBytes(66_000), asha))
        val long = ByteArray(900_000) { 'a'.code.toByte() }
        assertArrayEquals("it compresses first", long, box.open(box.seal(long, asha)!!, asha.signingKey))
    }

    @Test
    fun `a small message can't unpack into a huge one`() {
        val bomb = box.seal(ByteArray(MAX_MESSAGE_BYTES + 1), asha)
        assertNotNull(bomb)
        assertNull(box.open(bomb!!, asha.signingKey))
    }

    /**
     * Sealed by the first version that could. If this stops opening, phones that update and phones
     * that haven't can no longer read each other.
     */
    @Test
    fun `a message sealed by v4_0_0 still opens`() {
        val opened = ChannelBox("AAAAAAAAAAAAAAAAAAAAAA", ByteArray(32) { it.toByte() }).open(PINNED, PINNED_KEY)
        assertEquals("""{"v":1,"n":1,"t":"compare"}""", opened?.toString(Charsets.UTF_8))
    }

    private companion object {
        const val PINNED_KEY = "11qYAYKxCrfVS_7TyWQHOg7hcvPapiMlrwIaaPcHURo"
        const val PINNED =
            "AQAAAAEcYMH7oZ1nO6a_mYMDP1-b6kwbcc893wmbFmyJyVDWZIKeWNbQNzscGx8NdMp5gbd43iX1BLw_aoforki6Ui-_EKFRVnwMIJO-" +
            "u5y0KoY6XeHX_UxN0cR4Ff17RNOvBVifqQ0JDQanlHopoyK7NRDPma7IF19Pmj_ZZn5iuKvbaAtRf_aANsJWIpKvUbI4Ysn8C-" +
            "iWr13vkc6IGWvMHCQRXHyFZG9LBw9AvbeMPPG2-bmmqLfkaMqf9570gwDhWwn2XNQz1_xcjBcFXklnAjyicL-NHFrsCRlHAch3i_s8stB1Hzj_" +
            "uIWHeo-1FqCf7eGfu5OnvXJOU1RCwcNs87P1YK0Xqz95BjGkJD5qp-" +
            "0oUUnbQCzM7mIGyKNUUeycjISqzUXxrGK4EjyJHGcxYsq8FATCup6pkVz2H4EjHeR9DaZP7DJUDYMrKJdFPI8zYp0cWKdMZ_UFkux5Tem6wawR" +
            "_HG-KFoEWvAAhHijOKoq9QCQ6kGfJn8nUOBxI9sp_B4UYwmU1e0MWrnWo0lo10a7lrF60-" +
            "M3htcnaARZwBLsqIaHlCdwun6bvBYEwaxPfMnxhJbzWFS9FUlpO4nfzBSzVh7irOlnxuIdKA9BaymHbok6qVfcZJjj367_EhD4xn2V1yQGPMK8" +
            "8x9rAasLakAwVu6e7WnVtrHf9FWtV3g3-bZ5rw87AtOshT6p8DMqgjtn2XNcWQegGpHpxTtugbfB4tOB1Cd_JM8"
    }
}
