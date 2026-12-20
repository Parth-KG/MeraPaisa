package com.kg.merapaisa.sync.push

import android.content.Context
import androidx.core.content.edit
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.kg.merapaisa.BuildConfig
import com.kg.merapaisa.sync.SyncGraph
import com.kg.merapaisa.sync.SyncWorker
import com.kg.merapaisa.sync.Waking

/**
 * Firebase wakes this phone when something waits for it at the relay, and does nothing else: it carries no name, no
 * amount, and not even what it is about. It starts with the first step of connecting with someone, never with the
 * app, and stops with the last connection.
 *
 * What it calls this phone stays out of the ledger and its backups, because another phone has a name of its own.
 */
class FirebaseWaking(private val context: Context) : Waking {

    private val kept = context.getSharedPreferences("mera_paisa_waking", Context.MODE_PRIVATE)
    private var asked = false

    override val id: String? get() = kept.getString(ID, null)
    override val toldAt: Long get() = kept.getLong(TOLD_AT, 0)
    override fun told(at: Long) = kept.edit { putLong(TOLD_AT, at) }

    /** Asks for this phone's id, which [PushService] gets. Where there is no Google Play it never comes. */
    @Synchronized
    fun start() {
        if (asked || !startFirebase(context)) return
        asked = true
        FirebaseMessaging.getInstance().register().addOnFailureListener { asked = false }
    }

    /** True when it is a new one, which the relay has to hear. */
    @Synchronized
    fun registered(now: String): Boolean {
        if (now == id) return false
        kept.edit { putString(ID, now).remove(TOLD_AT) }
        return true
    }

    @Synchronized
    fun stop() {
        asked = false
        if (id == null) return
        kept.edit { clear() }
        if (startFirebase(context)) FirebaseMessaging.getInstance().unregister()
    }

    private companion object {
        const val ID = "id"
        const val TOLD_AT = "told_at"
    }
}

/** False for a build that wasn't given a Firebase project. It looks for what is new by itself. */
private fun startFirebase(context: Context): Boolean {
    if (BuildConfig.FIREBASE_APP.isEmpty()) return false
    if (FirebaseApp.getApps(context).isEmpty()) FirebaseApp.initializeApp(
        context.applicationContext,
        FirebaseOptions.Builder().setApplicationId(BuildConfig.FIREBASE_APP).setApiKey(BuildConfig.FIREBASE_KEY)
            .setProjectId(BuildConfig.FIREBASE_PROJECT).setGcmSenderId(BuildConfig.FIREBASE_SENDER).build()
    )
    return true
}

/** Where a wake-up arrives, with the app open, in the background or closed. */
class PushService : FirebaseMessagingService() {

    override fun onCreate() {
        super.onCreate()
        // A wake-up can be what starts the app.
        startFirebase(this)
    }

    /** It says only that something is waiting. Fetching takes longer than this may. */
    override fun onMessageReceived(message: RemoteMessage) = SyncWorker.wake(this)

    /** Some were dropped, after a long time without a network. */
    override fun onDeletedMessages() = SyncWorker.wake(this)

    override fun onRegistered(installationId: String) {
        if (SyncGraph.get(this).waking.registered(installationId)) SyncWorker.wake(this)
    }
}
