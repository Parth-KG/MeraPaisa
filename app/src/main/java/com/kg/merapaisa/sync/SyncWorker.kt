package com.kg.merapaisa.sync

import android.content.Context
import android.os.SystemClock
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.kg.merapaisa.notify.Notifications
import java.util.concurrent.TimeUnit

/**
 * Takes a turn with the relay while the app is closed. None of these jobs exists until this phone is connected
 * with someone, and all of them go with the last connection.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val graph = SyncGraph.get(applicationContext)
        val wokenAt = inputData.getLong(WOKEN_AT, 0)
        // A few wake-ups in a row need one turn, as long as it began after the last of them.
        if (wokenAt in 1 until graph.fetchedAt) return Result.success()
        return when (graph.sync(ifWaiting = inputData.getBoolean(IF_WAITING, false))) {
            // The next wake-up waits behind this one, so it mustn't go on for hours.
            Ending.Offline, Ending.Busy -> if (wokenAt > 0 && runAttemptCount >= WAKE_TRIES) Result.success() else Result.retry()
            // The next time is soon enough for the rest, and trying again sooner changes nothing.
            else -> Result.success()
        }
    }

    /** Asked for before Android 12, where a job can only run at once with a notification for as long as it does. */
    override suspend fun getForegroundInfo() =
        ForegroundInfo(Notifications.FETCHING, SyncGraph.get(applicationContext).notifications.checking())

    companion object {
        private const val HOURLY = "mera-paisa-connections"
        private const val SOMETIMES = "mera-paisa-connections-sometimes"
        private const val WOKEN = "mera-paisa-connections-woken"
        private const val WAITING = "mera-paisa-connections-send"
        private const val IF_WAITING = "ifWaiting"
        private const val WOKEN_AT = "wokenAt"
        private const val WAKE_TRIES = 3

        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /**
         * Fetches what came while the app was closed: every hour, or every six where this phone can be woken, in case
         * a wake-up didn't get through. The app fetches for itself each time it is opened.
         */
        fun nowAndThen(context: Context, canBeWoken: Boolean) {
            val hours = if (canBeWoken) 6L else 1L
            val request = PeriodicWorkRequestBuilder<SyncWorker>(hours, TimeUnit.HOURS)
                .setConstraints(online)
                .setInitialDelay(hours, TimeUnit.HOURS)
                .build()
            WorkManager.getInstance(context).apply {
                cancelUniqueWork(if (canBeWoken) HOURLY else SOMETIMES)
                enqueueUniquePeriodicWork(if (canBeWoken) SOMETIMES else HOURLY, ExistingPeriodicWorkPolicy.KEEP, request)
            }
        }

        /** Something waits at the relay. One that comes during a turn gets another after it, which may have missed it. */
        fun wake(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(online)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
                .setInputData(workDataOf(WOKEN_AT to SystemClock.elapsedRealtime()))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WOKEN, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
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
                cancelUniqueWork(SOMETIMES)
                cancelUniqueWork(WOKEN)
                cancelUniqueWork(WAITING)
            }
        }
    }
}
