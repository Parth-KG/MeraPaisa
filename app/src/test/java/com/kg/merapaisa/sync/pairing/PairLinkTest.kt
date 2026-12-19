package com.kg.merapaisa.sync.pairing

import com.kg.merapaisa.data.base64UrlDecode
import com.kg.merapaisa.data.base64UrlEncode
import com.kg.merapaisa.sync.crypto.newRandomId
import com.kg.merapaisa.sync.crypto.randomBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairLinkTest {
    private val prefix = "https://parth-kg.github.io/MeraPaisa/p#"
    private fun key() = base64UrlEncode(randomBytes(32))
    private val link = PairLink(newRandomId(), key(), key(), key(), "Asha Rao", "INR", 1_797_000_000_000)

    @Test
    fun `what is written is read back, with the message around it`() {
        val names = listOf("Asha Rao", "A", "आशा", "\uD83D\uDE00".repeat(50), "x".repeat(100), "Asha \"the\" Rao\\")
        for (name in names) for (currency in listOf("INR", "USD")) {
            val one = link.copy(name = name, currency = currency)
            val text = one.write(prefix)
            assertEquals(LinkRead.Ok(one), PairLink.read(text, prefix))
            assertEquals(LinkRead.Ok(one), PairLink.read("Hi Asha, open this: $text\n\nIt works once, until 6:40 pm.", prefix))
            assertEquals(LinkRead.Ok(one), PairLink.read("($text).", prefix))
            assertEquals(LinkRead.Ok(one), PairLink.read(text.replace("https", "HTTPS"), prefix))
        }
    }

    @Test
    fun `it stays short enough for a camera to read off a screen`() {
        assertTrue("${link.write(prefix).length}", link.write(prefix).length < 260)
    }

    @Test
    fun `a link that lost any of its end is damaged and never read as another`() {
        val text = link.write(prefix)
        for (length in prefix.length until text.length) {
            assertEquals("$length of ${text.length}", LinkRead.Damaged, PairLink.read(text.take(length), prefix))
        }
    }

    @Test
    fun `one from a later version says so`() {
        val bytes = base64UrlDecode(link.write(""))!!.also { it[0] = 2 }
        assertEquals(LinkRead.Newer, PairLink.read(prefix + base64UrlEncode(bytes), prefix))
    }

    @Test
    fun `what isn't a link for this build is none at all`() {
        assertNull(PairLink.read("merapaisa-debug://pair#" + link.write(""), prefix))
        assertNull(PairLink.read(link.write(prefix), "merapaisa-debug://pair#"))
        assertNull("an update link is something else", PairLink.read("https://parth-kg.github.io/MeraPaisa/s#abcdef", prefix))
        assertNull(PairLink.read("", prefix))
    }

    @Test
    fun `nothing that can't be shown or used gets through`() {
        fun read(one: PairLink) = PairLink.read(one.write(prefix), prefix)
        assertEquals(LinkRead.Damaged, read(link.copy(name = "  ")))
        assertEquals(LinkRead.Damaged, read(link.copy(name = "x".repeat(101))))
        assertEquals(LinkRead.Damaged, read(link.copy(currency = "in1")))
        assertEquals(LinkRead.Damaged, read(link.copy(expiresAt = -1)))
        assertEquals(LinkRead.Damaged, PairLink.read(prefix + "A".repeat(100_000), prefix))
        assertEquals(LinkRead.Damaged, PairLink.read(prefix + "x.y", prefix))
    }
}
