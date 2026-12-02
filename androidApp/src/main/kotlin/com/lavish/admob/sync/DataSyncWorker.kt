package com.lavish.admob.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.lavish.admob.RepositoryHolder
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/**
 * Periodic WorkManager job that syncs AdMob data in the background every 15 minutes
 * whenever the user is signed in and has network connectivity.
 */
class DataSyncWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    companion object {
        private const val WORK_NAME = "admob_periodic_data_sync"
        private const val SYNC_TIMEOUT_MS = 90_000L

        fun schedule(context: Context, intervalMinutes: Long = 15L, replace: Boolean = false) {
            val app = context.applicationContext
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<DataSyncWorker>(
                intervalMinutes.coerceAtLeast(15L),
                TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(app).enqueueUniquePeriodicWork(
                WORK_NAME,
                if (replace) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME)
        }
    }

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        GoogleSignIn.getLastSignedInAccount(ctx) ?: return Result.success()
        val repo = RepositoryHolder.get(ctx)
        if (!repo.session.value.isLoggedIn || !repo.backgroundSyncEnabled.value) return Result.success()

        val ok = runCatching {
            withTimeoutOrNull(SYNC_TIMEOUT_MS) { repo.refreshForBackground(source = "background") } ?: false
        }.getOrDefault(false)

        return if (ok || runAttemptCount >= 3) Result.success() else Result.retry()
    }
}
