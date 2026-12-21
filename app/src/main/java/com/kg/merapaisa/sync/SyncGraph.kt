package com.kg.merapaisa.sync

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.kg.merapaisa.BuildConfig
import com.kg.merapaisa.data.AppDatabase
import com.kg.merapaisa.notify.Notifications
import com.kg.merapaisa.sync.crypto.KeyVault
import com.kg.merapaisa.sync.pairing.Device
import com.kg.merapaisa.sync.pairing.PairLink
import com.kg.merapaisa.sync.pairing.Pairing
import com.kg.merapaisa.sync.push.FirebaseWaking
import com.kg.merapaisa.sync.relay.HttpCarrier
import com.kg.merapaisa.sync.relay.RelayClient
import com.kg.merapaisa.sync.rules.Refusal
import com.kg.merapaisa.sync.store.SyncStore
import com.kg.merapaisa.widget.WidgetLedgerNotifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch

/**
 * Everything that talks to other phones, put together once for the whole app, as the database is.
 *
 * With nobody connected it looks at two empty tables when the app opens and does nothing else: no keys,
 * no jobs, no requests.
 */
class SyncGraph private constructor(private val context: Context) {

    private val db = AppDatabase.getDatabase(context)
    val store = SyncStore(db)

    private val _refused = MutableStateFlow<Outcome.Refused?>(null)

    /** The last tap that couldn't be done because of someone connected, until it has been read. */
    val refused = _refused.asStateFlow()

    /** The app's one way into the ledger. */
    val gate = Gate(db.personDao(), db.groupDao(), store, tell = { _refused.value = it as? Outcome.Refused })

    val restoring = Restoring(store, db.syncDao(), db.personDao(), db.groupDao())

    fun readRefusal() { _refused.value = null }

    /** For a tap that is known to come to nothing before it is tried. */
    fun refuse(personId: Long, why: Refusal) { _refused.value = Outcome.Refused(personId, why) }

    val notifications = Notifications(context, db)
    val waking = FirebaseWaking(context)

    val engine = SyncEngine(
        book = store,
        dao = db.syncDao(),
        people = db.personDao(),
        keys = KeyVault(context),
        notifier = WidgetLedgerNotifier(context),
        waking = waking,
        tell = { news -> guarded({}) { notifications.tell(news) } },
        alone = {
            SyncWorker.stop(context)
            waking.stop()
        },
        relayFor = { RelayClient(it, HttpCarrier(BuildConfig.RELAY, BuildConfig.VERSION_NAME), wakeId = { waking.id }) }
    )

    private val _lastTurn = MutableStateFlow<Ending?>(null)

    /** How the last turn with the relay ended, for saying why something hasn't gone yet. */
    val lastTurn = _lastTurn.asStateFlow()

    /** When the last turn that got through began, in time since the phone started. Whatever came before that is here. */
    @Volatile
    var fetchedAt = 0L
        private set

    /** Outlives the screens: what is being sent goes on when the app is left. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Sends what is recorded, a moment later, so that a few entries in a row go together. */
    private val sending by lazy {
        scope.launch {
            db.syncDao().outboxCounts().conflate().collect { waiting ->
                if (waiting == 0) return@collect
                SyncWorker.onceOnline(context)
                delay(TOGETHER_MS)
                sync(ifWaiting = true)
            }
        }
    }

    /** The app has come to the front. */
    fun onStart() {
        sending
        scope.launch {
            sync()
            // The turn can have ended the last connection, or forgotten keys that nobody needed: then nothing is woken.
            if (guarded({ false }) { engine.isNeeded() }) stayInTouch()
        }
    }

    /** With the app closed: this phone can be woken from here on, and looks for itself now and then. */
    private fun stayInTouch() {
        waking.start()
        SyncWorker.nowAndThen(context, canBeWoken = waking.id != null)
    }

    suspend fun sync(ifWaiting: Boolean = false): Ending {
        val began = SystemClock.elapsedRealtime()
        return guarded({ Ending.Busy }) { engine.run(ifWaiting) }.also {
            _lastTurn.value = it
            if (it == Ending.CaughtUp && !ifWaiting) fetchedAt = began
        }
    }

    /** A step of connecting with someone. From the first one on, this phone stays in touch. */
    suspend fun <T> pair(step: suspend Pairing.(Device) -> T): Stepped<T> {
        val stepped = guarded<Stepped<T>>({ Stepped.No(Ending.Busy) }) { engine.pair(step) }
        if (engine.isNeeded()) stayInTouch()
        return stepped
    }

    /** What became of a QR or a link, for a screen that waits for it. */
    suspend fun look(): Ending = guarded({ Ending.Busy }) { engine.look() }

    suspend fun linkOf(inviteId: String): PairLink? = guarded({ null }) { engine.linkOf(inviteId) }

    suspend fun isOwn(link: PairLink): Boolean = guarded({ false }) { engine.isOwn(link) }

    /** The ledger works without any of this, so a fault here must never close the app on someone. */
    private inline fun <T> guarded(instead: () -> T, work: () -> T): T = try {
        work()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e("MeraPaisa", "A turn with the relay failed", e)
        instead()
    }

    companion object {
        private const val TOGETHER_MS = 300L

        // The application's context, which lives as long as the app does.
        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var instance: SyncGraph? = null

        fun get(context: Context): SyncGraph = instance ?: synchronized(this) {
            instance ?: SyncGraph(context.applicationContext).also { instance = it }
        }
    }
}
