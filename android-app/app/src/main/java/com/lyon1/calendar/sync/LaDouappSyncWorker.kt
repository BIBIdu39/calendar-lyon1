package com.lyon1.calendar.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.Constraints
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.lyon1.calendar.security.SecureVault
import java.util.concurrent.TimeUnit

class LaDouappSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        SyncEngine.syncAll(applicationContext, isManual = false)
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "ladouapp_periodic_sync"

        fun schedule(context: Context, forceUpdate: Boolean = false) {
            val intervalMin = SecureVault(context).syncIntervalMinutes.toLong().coerceIn(15L, 120L)
            val flexMin = (intervalMin / 3L).coerceIn(5L, 15L)

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<LaDouappSyncWorker>(
                intervalMin, TimeUnit.MINUTES,
                flexMin, TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                WORK_NAME,
                if (forceUpdate) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
