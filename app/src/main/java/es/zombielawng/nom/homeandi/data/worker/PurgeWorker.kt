package es.zombielawng.nom.homeandi.data.worker

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import es.zombielawng.nom.homeandi.HomeAndIApplication
import es.zombielawng.nom.homeandi.data.repository.ChatRepository
import es.zombielawng.nom.homeandi.util.NetworkResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Phase 4.4: iOS `HomeAIApp.purgeExpiredTrashedChats` parity — hard-deletes
 * sessions that have sat in the trash longer than 30 days.
 *
 * Scheduled two ways from [HomeAndIApplication.onCreate]:
 *  - a one-time run at every launch (iOS runs the purge from `MainView.task`),
 *  - a daily [PeriodicWorkRequest] so trashed chats expire even when the app
 *    is not opened for weeks.
 */
class PurgeWorker(
    context: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as HomeAndIApplication
        val purged = app.repository.purgeExpiredTrashedChats()
        if (purged > 0) {
            Log.i(TAG, "Purged $purged trashed session(s) older than 30 days")
        }
        Result.success()
    }

    companion object {
        private const val TAG = "PurgeWorker"
        private const val UNIQUE_PERIODIC_NAME = "purge_trashed_chats_periodic"
        private const val UNIQUE_STARTUP_NAME = "purge_trashed_chats_startup"

        /** Enqueue the launch-time purge + the daily periodic purge (idempotent). */
        fun schedule(context: Context) {
            val workManager = WorkManager.getInstance(context)
            workManager.enqueueUniqueWork(
                UNIQUE_STARTUP_NAME,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<PurgeWorker>().build()
            )
            val periodic = PeriodicWorkRequestBuilder<PurgeWorker>(1, TimeUnit.DAYS)
                .setInitialDelay(0, TimeUnit.MILLISECONDS)
                .build()
            workManager.enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                periodic
            )
        }
    }
}