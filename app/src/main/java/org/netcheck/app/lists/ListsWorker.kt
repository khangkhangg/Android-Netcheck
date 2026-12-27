package org.netcheck.app.lists

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import org.netcheck.app.core.Graph

class ListsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val ok = (Graph.lists as ListsImpl).refresh(force = false)
        // After 6 tries the next daily run takes over.
        return if (ok || runAttemptCount >= 5) Result.success() else Result.retry()
    }
}
