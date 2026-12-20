package com.kg.merapaisa.notify

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.kg.merapaisa.sync.Ending
import com.kg.merapaisa.sync.SyncGraph
import com.kg.merapaisa.sync.SyncWorker
import com.kg.merapaisa.widget.WidgetLedgerNotifier
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** A tap on a notification's Dispute button, whether or not the app is open. */
class DisputeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val offer = Offer.read(intent) ?: return
        val graph = SyncGraph.get(context)
        val phoneIsLocked = context.getSystemService(KeyguardManager::class.java).isDeviceLocked
        val done = goAsync()
        graph.scope.launch {
            try {
                graph.notifications.dispute(offer, graph.gate, phoneIsLocked) { graph.sends(context.applicationContext) }
            } finally {
                done.finish()
            }
        }
    }

    private suspend fun SyncGraph.sends(context: Context): Boolean {
        WidgetLedgerNotifier(context).onLedgerChanged()
        SyncWorker.onceOnline(context)
        // It goes on by itself where this takes too long to wait for.
        val sending = scope.async { sync(ifWaiting = true) }
        return withTimeoutOrNull(PATIENCE_MS) { sending.await() } == Ending.CaughtUp
    }

    private companion object {
        /** Android gives a receiver ten seconds. */
        const val PATIENCE_MS = 6_000L
    }
}
