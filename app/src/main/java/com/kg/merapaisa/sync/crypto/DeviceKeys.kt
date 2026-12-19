package com.kg.merapaisa.sync.crypto

import com.google.crypto.tink.Aead
import com.google.crypto.tink.HybridDecrypt
import com.google.crypto.tink.HybridEncrypt
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.PublicKeySign
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import com.google.crypto.tink.hybrid.HpkeParameters
import com.google.crypto.tink.hybrid.HpkePublicKey
import com.google.crypto.tink.hybrid.HybridConfig
import com.google.crypto.tink.signature.Ed25519Parameters
import com.google.crypto.tink.signature.Ed25519PublicKey
import com.google.crypto.tink.signature.SignatureConfig
import com.google.crypto.tink.subtle.Ed25519Verify
import com.google.crypto.tink.util.Bytes
import com.kg.merapaisa.data.base64UrlDecode
import com.kg.merapaisa.data.base64UrlEncode
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * This phone's own keys: one signs what it sends, one receives what is sealed for this phone alone,
 * and one seals the secrets it keeps in the database. None of them ever leaves it.
 *
 * [KeyVault] makes and keeps them. This class only uses them, so tests can run it off a phone.
 */
class DeviceKeys(signing: KeysetHandle, agreement: KeysetHandle, storage: KeysetHandle) {

    init {
        SignatureConfig.register()
        HybridConfig.register()
        AeadConfig.register()
    }

    /** The public halves, as the relay and other phones know them: 32 bytes in Base64URL. */
    val signingKey: String =
        base64UrlEncode((signing.publicKeysetHandle.primary.key as Ed25519PublicKey).publicKeyBytes.toByteArray())
    val agreementKey: String =
        base64UrlEncode((agreement.publicKeysetHandle.primary.key as HpkePublicKey).publicKeyBytes.toByteArray())

    /** What the relay calls this phone. It follows from the key, so nobody can claim another's. */
    val deviceId: String = deviceIdOf(signingKey)!!

    private val signer = signing.getPrimitive(RegistryConfiguration.get(), PublicKeySign::class.java)
    private val opener = agreement.getPrimitive(RegistryConfiguration.get(), HybridDecrypt::class.java)
    private val locker = storage.getPrimitive(RegistryConfiguration.get(), Aead::class.java)

    fun sign(bytes: ByteArray): ByteArray = signer.sign(bytes)

    /** Opens what [sealFor] sealed for this phone. Null if it was for another, or was changed. */
    fun open(sealed: ByteArray, about: String): ByteArray? =
        attempt { opener.decrypt(sealed, about.toByteArray()) }

    /** Seals a secret for this phone's own database. [about] ties it to where it is kept. */
    fun wrap(secret: ByteArray, about: String): String =
        base64UrlEncode(locker.encrypt(secret, about.toByteArray()))

    /** Null when these aren't the keys that sealed it, as after a restore onto another phone. */
    fun unwrap(wrapped: String, about: String): ByteArray? =
        base64UrlDecode(wrapped)?.let { attempt { locker.decrypt(it, about.toByteArray()) } }

    companion object {
        val SIGNING: Ed25519Parameters = Ed25519Parameters.create(Ed25519Parameters.Variant.NO_PREFIX)

        val AGREEMENT: HpkeParameters = HpkeParameters.builder()
            .setKemId(HpkeParameters.KemId.DHKEM_X25519_HKDF_SHA256)
            .setKdfId(HpkeParameters.KdfId.HKDF_SHA256)
            .setAeadId(HpkeParameters.AeadId.CHACHA20_POLY1305)
            .setVariant(HpkeParameters.Variant.NO_PREFIX)
            .build()

        val STORAGE = PredefinedAeadParameters.AES256_GCM

        fun register() {
            SignatureConfig.register()
            HybridConfig.register()
            AeadConfig.register()
        }
    }
}

/** Seals [secret] so that only the phone with this agreement key can read it. Null for a bad key. */
fun sealFor(agreementKey: String, secret: ByteArray, about: String): ByteArray? {
    val key = base64UrlDecode(agreementKey)?.takeIf { it.size == PUBLIC_KEY_BYTES } ?: return null
    return attempt {
        HybridConfig.register()
        val public = HpkePublicKey.create(DeviceKeys.AGREEMENT, Bytes.copyFrom(key), null)
        KeysetHandle.newBuilder()
            .addEntry(KeysetHandle.importKey(public).withRandomId().makePrimary())
            .build()
            .getPrimitive(RegistryConfiguration.get(), HybridEncrypt::class.java)
            .encrypt(secret, about.toByteArray())
    }
}

/** The id that belongs to a public signing key, or null if it isn't one. */
fun deviceIdOf(signingKey: String): String? {
    val key = base64UrlDecode(signingKey)?.takeIf { it.size == PUBLIC_KEY_BYTES } ?: return null
    return base32(sha256(key))
}

internal fun signedBy(signingKey: ByteArray, signature: ByteArray, bytes: ByteArray): Boolean =
    attempt { Ed25519Verify(signingKey).verify(signature, bytes); true } ?: false

/** 128 random bits as 22 characters: an invite, a connection, a message or a change. */
fun newRandomId(): String = base64UrlEncode(randomBytes(16))

fun randomBytes(count: Int): ByteArray = ByteArray(count).also { SecureRandom().nextBytes(it) }

internal fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

internal const val PUBLIC_KEY_BYTES = 32

/** Lower-case RFC 4648 Base32 without padding. */
private fun base32(bytes: ByteArray): String = buildString {
    var buffer = 0
    var bits = 0
    for (byte in bytes) {
        buffer = buffer shl 8 or (byte.toInt() and 0xFF)
        bits += 8
        while (bits >= 5) {
            bits -= 5
            append(BASE32[buffer ushr bits and 31])
        }
        buffer = buffer and ((1 shl bits) - 1)
    }
    if (bits > 0) append(BASE32[buffer shl (5 - bits) and 31])
}

private const val BASE32 = "abcdefghijklmnopqrstuvwxyz234567"

/** Tink says no by throwing, and so does a short or mangled input. Both are just "can't be opened". */
internal inline fun <T> attempt(work: () -> T): T? = try {
    work()
} catch (e: GeneralSecurityException) {
    null
} catch (e: IllegalArgumentException) {
    null
}
