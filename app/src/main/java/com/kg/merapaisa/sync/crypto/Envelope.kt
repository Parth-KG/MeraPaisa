package com.kg.merapaisa.sync.crypto

import com.google.crypto.tink.subtle.Hkdf
import com.google.crypto.tink.subtle.XChaCha20Poly1305
import com.kg.merapaisa.data.base64UrlDecode
import com.kg.merapaisa.data.base64UrlEncode
import com.kg.merapaisa.data.deflate
import com.kg.merapaisa.data.inflate
import java.nio.ByteBuffer

/**
 * Seals and opens what two connected phones send each other.
 *
 * Inside: the length of the compressed message, the message, the sender's signature, then zeros up to
 * one of five sizes, so that the size of what passes through the relay says almost nothing. Outside:
 * a format byte, the key's number, and XChaCha20-Poly1305 over the rest.
 *
 * The key seals for both phones, so on its own it can't say which of them wrote something. The
 * signature does, and it covers the connection and the sender too: a message can't be moved to
 * another connection, or handed back to its writer as if the other person had sent it.
 */
class ChannelBox(private val channelId: String, secret: ByteArray, private val epoch: Int = 1) {

    private val box = XChaCha20Poly1305(
        Hkdf.computeHkdf("HMACSHA256", secret, ByteArray(0), "mp/v1/channel/$channelId/epoch/$epoch".toByteArray(), KEY_BYTES)
    )

    /** Null when [message] is too long to send even compressed. */
    fun seal(message: ByteArray, keys: DeviceKeys): String? {
        val packed = deflate(message)
        val size = 4 + packed.size + SIGNATURE_BYTES
        val padded = SIZES.firstOrNull { it >= size } ?: return null
        val inside = ByteBuffer.allocate(padded)
            .putInt(packed.size)
            .put(packed)
            .put(keys.sign(signed(keys.deviceId, message)))
            .array()
        val header = header()
        return base64UrlEncode(header + box.encrypt(inside, header + keys.deviceId.toByteArray()))
    }

    /**
     * What [senderKey]'s phone sent, or null if it didn't send this, or it was changed on the way.
     */
    fun open(sealed: String, senderKey: String): ByteArray? {
        val bytes = base64UrlDecode(sealed) ?: return null
        val header = header()
        if (bytes.size <= header.size || !bytes.copyOf(header.size).contentEquals(header)) return null
        val sender = deviceIdOf(senderKey) ?: return null
        val inside = attempt { box.decrypt(bytes.copyOfRange(header.size, bytes.size), header + sender.toByteArray()) } ?: return null
        if (inside.size < 4 + SIGNATURE_BYTES) return null
        val length = ByteBuffer.wrap(inside).int
        if (length < 0 || length > inside.size - 4 - SIGNATURE_BYTES) return null
        val message = inflate(inside.copyOfRange(4, 4 + length), MAX_MESSAGE_BYTES) ?: return null
        val signature = inside.copyOfRange(4 + length, 4 + length + SIGNATURE_BYTES)
        val key = base64UrlDecode(senderKey) ?: return null
        return message.takeIf { signedBy(key, signature, signed(sender, message)) }
    }

    private fun header(): ByteArray = ByteBuffer.allocate(5).put(FORMAT).putInt(epoch).array()

    private fun signed(sender: String, message: ByteArray): ByteArray =
        "mp/v1/message\n$channelId\n$epoch\n$sender\n".toByteArray() + message

    companion object {
        const val KEY_BYTES = 32
        private const val FORMAT: Byte = 1
        private const val SIGNATURE_BYTES = 64
        private val SIZES = listOf(512, 2_048, 8_192, 32_768, 65_536)
    }
}

/** What a message may expand to, so a small one can't fill a phone's memory. */
internal const val MAX_MESSAGE_BYTES = 1_048_576
