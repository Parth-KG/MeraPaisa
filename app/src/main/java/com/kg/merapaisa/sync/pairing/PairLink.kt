package com.kg.merapaisa.sync.pairing

import com.kg.merapaisa.data.MAX_NAME_CHARS
import com.kg.merapaisa.data.base64UrlDecode
import com.kg.merapaisa.data.base64UrlEncode
import com.kg.merapaisa.sync.crypto.PUBLIC_KEY_BYTES
import java.nio.ByteBuffer

/**
 * What a QR or a one-time link says: which invite it is, the secret that proves it was read, and who made it.
 *
 * All of it comes after the `#`, which no browser sends to a server. So neither the page behind the link nor
 * the relay ever sees the secret, and a chat app that looks a link up can't use it.
 */
data class PairLink(
    val inviteId: String,
    val secret: String,
    /** The two public keys of the phone that made it. */
    val signingKey: String,
    val agreementKey: String,
    /** What its owner calls themself. Anyone can write anything here. */
    val name: String,
    val currency: String,
    /** When the relay stops taking it. */
    val expiresAt: Long
) {
    /** Kept in bytes and not in words, since every character makes the QR harder to scan. */
    fun write(prefix: String): String {
        val name = name.toByteArray()
        val bytes = ByteBuffer.allocate(FIXED_BYTES + name.size)
            .put(FORMAT)
            .put(base64UrlDecode(inviteId)!!).put(base64UrlDecode(secret)!!)
            .put(base64UrlDecode(signingKey)!!).put(base64UrlDecode(agreementKey)!!)
            .putLong(expiresAt)
            .put(currency.toByteArray())
            .putShort(name.size.toShort()).put(name)
        return prefix + base64UrlEncode(bytes.array())
    }

    companion object {
        private const val FORMAT: Byte = 1
        private const val ID_BYTES = 16
        private const val SECRET_BYTES = 32
        private const val FIXED_BYTES = 1 + ID_BYTES + SECRET_BYTES + 2 * PUBLIC_KEY_BYTES + 8 + 3 + 2

        /** The longest name there can be, all of it in four-byte characters, and room for a later format. */
        private const val MAX_CHARS = 2_048

        /**
         * Reads the link out of whatever was tapped or pasted, with any words around it. Null when there is none
         * with this build's own [prefix]: a test build's link must never open the app people use, or the other way round.
         */
        fun read(text: String, prefix: String): LinkRead? {
            val at = text.indexOf(prefix, ignoreCase = true)
            if (at < 0) return null
            val blob = text.substring(at + prefix.length).takeWhile { it.isLetterOrDigit() && it.code < 128 || it == '-' || it == '_' }
            if (blob.length > MAX_CHARS) return LinkRead.Damaged
            val bytes = base64UrlDecode(blob)?.takeIf { it.isNotEmpty() } ?: return LinkRead.Damaged
            if (bytes[0] > FORMAT) return LinkRead.Newer
            if (bytes[0] != FORMAT || bytes.size < FIXED_BYTES) return LinkRead.Damaged
            val from = ByteBuffer.wrap(bytes, 1, bytes.size - 1)
            fun next(count: Int) = ByteArray(count).also { from.get(it) }
            val link = PairLink(
                inviteId = base64UrlEncode(next(ID_BYTES)),
                secret = base64UrlEncode(next(SECRET_BYTES)),
                signingKey = base64UrlEncode(next(PUBLIC_KEY_BYTES)),
                agreementKey = base64UrlEncode(next(PUBLIC_KEY_BYTES)),
                expiresAt = from.long,
                currency = String(next(3), Charsets.US_ASCII),
                // The length comes first, so a link that lost its end never reads as one with a shorter name.
                name = from.short.toInt().let { length -> if (length != from.remaining()) return LinkRead.Damaged else String(next(length), Charsets.UTF_8) }
            )
            val sound = link.currency.all { it in 'A'..'Z' } && link.name.isNotBlank() && link.name.length <= MAX_NAME_CHARS && link.expiresAt > 0
            return if (sound) LinkRead.Ok(link) else LinkRead.Damaged
        }
    }
}

sealed interface LinkRead {
    data class Ok(val link: PairLink) : LinkRead

    /** It was cut short, or changed. */
    data object Damaged : LinkRead

    /** Only a later version of the app can read it. */
    data object Newer : LinkRead
}
