package com.asterion.nexus

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.azrael.pixivdumpsync.AppPower
import com.azrael.pixivdumpsync.NduSettings
import com.openlocal.office.core.FgTeraboxClient
import java.util.concurrent.TimeUnit

/** Also runs when the existing publication scheduler has no usable binding.
 * No session, account identifier or path is serialized into worker inputs. */
class NexusFilesystemRecovery(c:Context,parameters:WorkerParameters):Worker(c,parameters){
    companion object {
        internal fun schedule(app:Context){
            val request=OneTimeWorkRequestBuilder<NexusFilesystemRecovery>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(2,TimeUnit.MINUTES)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,2,TimeUnit.MINUTES).build()
            WorkManager.getInstance(app).enqueueUniqueWork("nexus-filesystem-recovery",ExistingWorkPolicy.KEEP,request)
        }
    }
    override fun doWork():Result{
        if(isStopped||!AppPower.enabled(applicationContext))return Result.success()
        return try{
            NexusCloudPublication.restore(applicationContext)
            Result.success()
        }catch(_:FgTeraboxClient.AccountUnproved){
            Result.failure()
        }catch(_:Exception){
            if(NduSettings.expired(applicationContext))Result.success() else Result.retry()
        }
    }
}
