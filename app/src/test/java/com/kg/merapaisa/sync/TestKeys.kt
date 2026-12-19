package com.kg.merapaisa.sync

import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.Key
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.signature.Ed25519PrivateKey
import com.google.crypto.tink.signature.Ed25519PublicKey
import com.google.crypto.tink.util.Bytes
import com.google.crypto.tink.util.SecretBytes
import com.kg.merapaisa.data.base64UrlDecode
import com.kg.merapaisa.sync.crypto.DeviceKeys
import java.io.File

/** A phone's keys without a phone: the same keysets KeyVault makes, kept in memory. */
fun newKeys(signing: KeysetHandle = KeysetHandle.generateNew(DeviceKeys.SIGNING.also { DeviceKeys.register() })) = DeviceKeys(
    signing = signing,
    agreement = KeysetHandle.generateNew(DeviceKeys.AGREEMENT),
    storage = KeysetHandle.generateNew(DeviceKeys.STORAGE)
)

/** Keys with a published signing key, so what they sign can be checked to the byte. */
fun keysSigningWith(secretHex: String, publicKey: String): DeviceKeys {
    DeviceKeys.register()
    val public = Ed25519PublicKey.create(Bytes.copyFrom(base64UrlDecode(publicKey)!!))
    val secret = SecretBytes.copyFrom(hex(secretHex), InsecureSecretKeyAccess.get())
    return newKeys(keyset(Ed25519PrivateKey.create(public, secret)))
}

fun keyset(key: Key): KeysetHandle = KeysetHandle.newBuilder()
    .addEntry(KeysetHandle.importKey(key).withRandomId().makePrimary())
    .build()

fun hex(text: String): ByteArray = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

/** One of the files in `relay/cases`, which the relay's own tests read too. */
fun sharedCases(name: String): String =
    listOf(File("../relay/cases/$name"), File("relay/cases/$name")).first { it.isFile }.readText()
