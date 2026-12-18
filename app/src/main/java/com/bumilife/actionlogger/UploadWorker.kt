package com.bumilife.actionlogger

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** WorkManager 주기 작업: 네트워크가 연결돼 있을 때 15분마다 큐를 Worker로 전송한다. */
class UploadWorker(appContext: Context, params: WorkerParameters) : Worker(appContext, params) {

    override fun doWork(): Result {
        val result = LogUploader.uploadPending(applicationContext)
        return when {
            result.ok -> Result.success()
            // URL 미설정 상태면 재시도 의미 없음
            Prefs.getWorkerUrl(applicationContext).isBlank() -> Result.success()
            else -> Result.retry()
        }
    }

    companion object {
        private const val WORK_NAME = "action_logger_upload"

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<UploadWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
