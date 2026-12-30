package com.asterion.nexus

import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import android.os.CancellationSignal
import java.io.Closeable

/** Intensive independent work may wait for charging and actual idle phone
 * use. Ordinary evidence, accounting and explicit owner actions don't share
 * this gate. Android stop signals and actual memory/thermal checks still
 * govern every producer. */
internal object NexusInitiativePower {
    fun permitsIntensive(interactive:Boolean?,charging:Boolean?)=interactive==false&&charging==true
    fun intensiveReady(c:Context)=permitsIntensive(
        c.getSystemService(PowerManager::class.java)?.isInteractive,
        c.getSystemService(BatteryManager::class.java)?.isCharging)
    /** A cancellation signal reaches actual long native operations even if
     * Android does not interrupt WorkManager immediately on unplug/wakeup. */
    fun watch(c:Context,signal:CancellationSignal):Closeable{
        val thread=Thread({
            try{while(!signal.isCanceled&&!Thread.currentThread().isInterrupted){
                if(!intensiveReady(c)){signal.cancel();break}
                Thread.sleep(1000L)
            }}catch(_:InterruptedException){ }
            catch(_:Exception){signal.cancel()}
        },"nexus-intensive-power").apply{isDaemon=true;start()}
        return Closeable{thread.interrupt()}
    }
}
