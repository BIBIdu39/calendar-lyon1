package com.lyon1.calendar.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.Constraints
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.lyon1.calendar.security.SecureVault
import com.lyon1.calendar.security.SafeLog
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

class LaDouappSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            val outcome = SyncEngine.syncAll(applicationContext, isManual = false)
            when {
                outcome.retryable -> {
                    SafeLog.d("Worker synchronization retry eligible")
                    retryOrDefer()
                }
                outcome.skippedQuietHours -> Result.success()
                outcome.error != null -> {
                    SafeLog.d("Worker synchronization completed with a deferred service")
                    Result.success()
                }
                else -> Result.success()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            SafeLog.d("Worker synchronization temporarily unavailable")
            retryOrDefer()
        }
    }

    private fun retryOrDefer(): Result = if (runAttemptCount < 3) Result.retry() else Result.failure()

    companion object {
        private const val WORK_NAME = "ladouapp_periodic_sync"

        fun schedule(context: Context, forceUpdate: Boolean = false) {
            val intervalMin = runCatching { SecureVault(context).syncIntervalMinutes.toLong() }
                .getOrDefault(SecureVault.DEFAULT_SYNC_INTERVAL_MIN.toLong()).coerceIn(15L, 120L)
            val flexMin = (intervalMin / 3L).coerceIn(5L, 15L)

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<LaDouappSyncWorker>(
                intervalMin, TimeUnit.MINUTES,
                flexMin, TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                WORK_NAME,
                if (forceUpdate) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
