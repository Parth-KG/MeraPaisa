package com.kg.merapaisa.sync.crypto

import android.content.Context
import androidx.core.content.edit
import com.google.crypto.tink.KeyTemplate
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.Parameters
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore

/** Where this phone's keys come from. The app's are in [KeyVault], and a test's in memory. */
interface Keys {
    /** Whether keys were ever made here. They may still fail to open, after which only [delete] helps. */
    fun hasKeys(): Boolean

    /** This phone's keys. Null before the first connection, or if they can't be read. */
    fun existing(): DeviceKeys?

    /**
     * The same, made now if there are none. Throws when the phone can't keep a key, and when it has
     * keys that can't be read: making new ones over them would end every connection without a word.
     */
    fun getOrCreate(): DeviceKeys

    /** Forgets the keys. Whatever they had sealed can't be opened after this. */
    fun delete()
}

/**
 * Where this phone's keys are kept: in their own preferences file, sealed by a key that Android's
 * Keystore holds and never hands out.
 *
 * They are made the first time someone connects and never before, and deleted with the last
 * connection. The file is in no backup (`res/xml/backup_rules.xml`), and a copy of it would be of no
 * use: the Keystore's key can't leave the phone. So a new phone, or this one after a reinstall, has
 * new keys and connects again.
 */
class KeyVault(context: Context) : Keys {

    private val context = context.applicationContext

    override fun hasKeys(): Boolean = prefs().contains(SIGNING)

    @Synchronized
    override fun existing(): DeviceKeys? = if (!hasKeys()) null else try {
        load()
    } catch (e: GeneralSecurityException) {
        null
    } catch (e: IOException) {
        null
    }

    @Synchronized
    override fun getOrCreate(): DeviceKeys = load()

    @Synchronized
    override fun delete() {
        prefs().edit(commit = true) { clear() }
        try {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(MASTER_ALIAS)
        } catch (e: GeneralSecurityException) {
            // Without the file above, the key left behind opens nothing.
        } catch (e: IOException) {
            // The same.
        }
    }

    private fun load(): DeviceKeys {
        DeviceKeys.register()
        return DeviceKeys(
            signing = keyset(SIGNING, DeviceKeys.SIGNING),
            agreement = keyset(AGREEMENT, DeviceKeys.AGREEMENT),
            storage = keyset(STORAGE, DeviceKeys.STORAGE)
        )
    }

    private fun keyset(name: String, parameters: Parameters): KeysetHandle =
        AndroidKeysetManager.Builder()
            .withSharedPref(context, name, PREFS)
            .withKeyTemplate(KeyTemplate.createFrom(parameters))
            .withMasterKeyUri("android-keystore://$MASTER_ALIAS")
            .build()
            .keysetHandle

    private fun prefs() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    companion object {
        const val PREFS = "mp_sync_keys"
        const val MASTER_ALIAS = "mp_sync_master"
        private const val SIGNING = "signing"
        private const val AGREEMENT = "agreement"
        private const val STORAGE = "storage"
    }
}
