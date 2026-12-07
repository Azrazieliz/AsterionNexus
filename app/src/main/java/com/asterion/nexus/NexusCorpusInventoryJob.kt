package com.asterion.nexus

import android.app.job.JobParameters
import android.app.job.JobService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class NexusCorpusInventoryJob:JobService(){
    private val executor=Executors.newSingleThreadExecutor()
    @Volatile private var stopped=AtomicBoolean()
    override fun onStartJob(params:JobParameters):Boolean{
        val token=AtomicBoolean();stopped=token
        executor.execute{
            var retry=true
            try{retry=NexusCorpusInventory.drain(applicationContext){token.get()}}
            finally{if(!token.get())jobFinished(params,retry)}
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{stopped.set(true);return true}
    override fun onDestroy(){stopped.set(true);executor.shutdownNow();super.onDestroy()}
}
