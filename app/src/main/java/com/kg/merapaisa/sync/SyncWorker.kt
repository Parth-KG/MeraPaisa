package com.kg.merapaisa.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/**
 * Takes a turn with the relay while the app is closed. Neither job exists until this phone is connected
 * with someone, and both go with the last connection.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result =
        when (SyncGraph.get(applicationContext).sync(ifWaiting = inputData.getBoolean(IF_WAITING, false))) {
            Ending.Offline, Ending.Busy -> Result.retry()
            // The next hour is soon enough for the rest, and trying again sooner changes nothing.
            else -> Result.success()
        }

    companion object {
        private const val HOURLY = "mera-paisa-connections"
        private const val WAITING = "mera-paisa-connections-send"
        private const val IF_WAITING = "ifWaiting"

        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** Fetches what came while the app was closed. The app fetches for itself each time it is opened. */
        fun everyHour(context: Context) {
            val request = PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.HOURS)
                .setConstraints(online)
                .setInitialDelay(1, TimeUnit.HOURS)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(HOURLY, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        /** For what is recorded and not sent yet, if the app is closed or offline before it can go. */
        fun onceOnline(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(online)
                .setInitialDelay(20, TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .setInputData(workDataOf(IF_WAITING to true))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WAITING, ExistingWorkPolicy.KEEP, request)
        }

        fun stop(context: Context) {
            WorkManager.getInstance(context).apply {
                cancelUniqueWork(HOURLY)
                cancelUniqueWork(WAITING)
            }
        }
    }
}
