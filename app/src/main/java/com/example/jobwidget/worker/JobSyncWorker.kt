package com.example.jobwidget.worker

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.jobwidget.data.FirebaseFavoritesSync
import com.example.jobwidget.data.GovtSource
import com.example.jobwidget.data.JobRepository
import com.example.jobwidget.notifications.DeadlineNotificationScheduler
import java.util.concurrent.TimeUnit

class JobSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (FirebaseFavoritesSync.currentUser(applicationContext) != null) {
            FirebaseFavoritesSync.syncFromCloud(applicationContext)
        }
        val repo = JobRepository()
        val govtResult = repo.syncAllOrgs(applicationContext)
        val bpscResult = repo.syncGovtSource(applicationContext, GovtSource.BPSC)
        val ntrcaResult = repo.syncGovtSource(applicationContext, GovtSource.NTRCA)
        val armyResult = repo.syncGovtSource(applicationContext, GovtSource.ARMY)
        val navyResult = repo.syncGovtSource(applicationContext, GovtSource.NAVY)
        val privateResult = repo.syncPrivateCompanies(applicationContext)
        DeadlineNotificationScheduler.scheduleAll(applicationContext)
        return if (
            govtResult.isSuccess || bpscResult.isSuccess || ntrcaResult.isSuccess ||
            armyResult.isSuccess || navyResult.isSuccess ||
            privateResult.isSuccess
        ) {
            Result.success()
        } else {
            Result.retry()
        }
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "teletalk_periodic_job_sync"
        private const val ONE_TIME_WORK_NAME = "teletalk_immediate_job_sync"

        fun schedulePeriodic(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<JobSyncWorker>(6, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        fun enqueueImmediate(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = OneTimeWorkRequestBuilder<JobSyncWorker>()
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                ONE_TIME_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
