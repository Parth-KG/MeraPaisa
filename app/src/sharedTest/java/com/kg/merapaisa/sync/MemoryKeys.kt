package com.kg.merapaisa.sync

import com.google.crypto.tink.KeysetHandle
import com.kg.merapaisa.sync.crypto.DeviceKeys
import com.kg.merapaisa.sync.crypto.Keys

/** A phone's keys without a phone: the same keysets KeyVault makes, kept in memory. */
fun newKeys(signing: KeysetHandle = KeysetHandle.generateNew(DeviceKeys.SIGNING.also { DeviceKeys.register() })) = DeviceKeys(
    signing = signing,
    agreement = KeysetHandle.generateNew(DeviceKeys.AGREEMENT),
    storage = KeysetHandle.generateNew(DeviceKeys.STORAGE)
)

class MemoryKeys(private var keys: DeviceKeys? = null) : Keys {
    /** As when the phone's own store won't open them. */
    var unreadable = false
    override fun hasKeys() = keys != null
    override fun existing() = keys.takeIf { !unreadable }
    override fun getOrCreate() = keys ?: newKeys().also { keys = it }
    override fun delete() { keys = null; unreadable = false }
}
