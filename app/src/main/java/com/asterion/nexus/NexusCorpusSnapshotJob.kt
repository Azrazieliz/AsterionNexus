package com.asterion.nexus

import android.app.job.JobParameters
import android.app.job.JobService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** The OS owns the worker lifecycle. Pending preparations are persisted
 * before admission, and partial metadata transactions cannot be published. */
class NexusCorpusSnapshotJob:JobService(){
    private val executor=Executors.newSingleThreadExecutor()
    @Volatile private var stopped=AtomicBoolean()
    override fun onStartJob(params:JobParameters):Boolean{
        val token=AtomicBoolean();stopped=token
        executor.execute{
            var retry=true
            try{retry=NexusCorpusSnapshots.drain(applicationContext){token.get()}}
            finally{if(!token.get())jobFinished(params,retry)}
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{stopped.set(true);return true}
    override fun onDestroy(){stopped.set(true);executor.shutdownNow();super.onDestroy()}
}
