package com.kg.merapaisa.sync

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import com.kg.merapaisa.BuildConfig
import com.kg.merapaisa.data.AppDatabase
import com.kg.merapaisa.sync.crypto.KeyVault
import com.kg.merapaisa.sync.relay.HttpCarrier
import com.kg.merapaisa.sync.relay.RelayClient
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

    val engine = SyncEngine(
        book = store,
        dao = db.syncDao(),
        keys = KeyVault(context),
        notifier = WidgetLedgerNotifier(context),
        alone = { SyncWorker.stop(context) },
        relayFor = { RelayClient(it, HttpCarrier(BuildConfig.RELAY, BuildConfig.VERSION_NAME)) }
    )

    private val _lastTurn = MutableStateFlow<Ending?>(null)

    /** How the last turn with the relay ended, for saying why something hasn't gone yet. */
    val lastTurn = _lastTurn.asStateFlow()

    /** Outlives the screens: what is being sent goes on when the app is left. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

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
        scope.launch { if (sync() != Ending.Nobody) SyncWorker.everyHour(context) }
    }

    suspend fun sync(ifWaiting: Boolean = false): Ending {
        val ending = try {
            engine.run(ifWaiting)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The ledger works without any of this, so a fault here must never close the app on someone.
            Log.e("MeraPaisa", "A turn with the relay failed", e)
            Ending.Busy
        }
        _lastTurn.value = ending
        return ending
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
