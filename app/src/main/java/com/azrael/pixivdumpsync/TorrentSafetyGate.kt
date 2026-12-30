package com.azrael.pixivdumpsync

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import java.io.File

/** Persist per-process native lifetime markers. A reboot can suggest, but never
 * establish, causation. Retry automatically with conservative single-process
 * probation and increasing cooldown; ordinary same-boot process death resumes. */
internal object TorrentSafetyGate {
    data class Admission(val allowed:Boolean,val reason:String="")
    private fun directory(c:Context)=File(c.filesDir,"torrent-native-v11-incidents").also{it.mkdirs()}
    private fun marker(c:Context)=File(directory(c),android.app.Application.getProcessName().substringAfter(':',"main")+".running")
    private var nativeLease:java.io.RandomAccessFile?=null
    private var nativeLock:java.nio.channels.FileLock?=null
    private fun leaseFile(marker:File)=File(marker.parentFile,marker.name+".lease")
    private fun leased(marker:File):Boolean=java.io.RandomAccessFile(leaseFile(marker),"rw").use{file->
        val lock=try{file.channel.tryLock()}catch(_:java.nio.channels.OverlappingFileLockException){null}
        if(lock==null)true else {lock.release();false}
    }
    private fun boot(c:Context):String=runCatching{Settings.Global.getInt(c.contentResolver,Settings.Global.BOOT_COUNT).toString()}.getOrElse{
        runCatching{File("/proc/sys/kernel/random/boot_id").readText().trim().also{require(it.isNotBlank())}}.getOrElse{"unknown"}
    }
    private fun atomic(file:File,text:String){
        val a=android.util.AtomicFile(file);val out=a.startWrite()
        try{out.write(text.toByteArray());a.finishWrite(out)}catch(t:Throwable){a.failWrite(out);throw t}
    }
    private fun <T> locked(c:Context,block:()->T):T=com.asterion.nexus.NexusPublicationLock.withObjectLock(c.filesDir,"torrent-safety","native-life",{Thread.currentThread().isInterrupted}){block()}
    internal fun batterySafeForNative(low:Boolean,charging:Boolean)=!low||charging
    internal fun recoveryDelayMs(incidents:Int):Long=60_000L*(1L shl incidents.coerceIn(0,10))
    private fun resources(c:Context):Admission{
        val battery=c.registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val charging=(battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED,0)?:0)!=0
        val low=battery?.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW,false)==true
        if(!batterySafeForNative(low,charging))return Admission(false,"Android reports low battery; torrent will resume automatically")
        if(Build.VERSION.SDK_INT>=29&&c.getSystemService(PowerManager::class.java)?.currentThermalStatus?.let{it>=PowerManager.THERMAL_STATUS_SEVERE}==true)
            return Admission(false,"Device thermal status is severe; torrent deferred")
        val am=c.getSystemService(ActivityManager::class.java);val memory=ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memory)
        if(am!=null&&(memory.lowMemory||memory.availMem<=memory.threshold))return Admission(false,"Android reports memory pressure; torrent deferred")
        return Admission(true)
    }
    private fun state(c:Context):Pair<Int,Long>{
        val root=directory(c);val current=boot(c);val state=File(root,"recovery")
        val saved=runCatching{state.readText().split('|')}.getOrDefault(emptyList())
        var attempts=saved.getOrNull(1)?.toIntOrNull()?:0
        var due=if(saved.firstOrNull()==current)saved.getOrNull(2)?.toLongOrNull()?:0L else 0L
        val interrupted=root.listFiles().orEmpty().filter{it.name.endsWith(".running")}.filter{
            val old=runCatching{it.readText().trim()}.getOrDefault("")
            // Legacy epoch markers are migrated into the same cautious recovery.
            current!="unknown"&&old!=current
        }
        val legacy=c.getSharedPreferences("torrent_native_safety_v1",Context.MODE_PRIVATE)
        val oldEpoch=legacy.getLong("last_boot_epoch_ms",0L)
        val legacyReboot=legacy.getBoolean("suspected_device_restart",false)||
            (oldEpoch!=0L&&legacy.getBoolean("native_request_running",false)&&kotlin.math.abs(System.currentTimeMillis()-SystemClock.elapsedRealtime()-oldEpoch)>120_000L)
        if(interrupted.isNotEmpty()||legacyReboot){
            attempts=(attempts+1).coerceAtMost(30);due=SystemClock.elapsedRealtime()+recoveryDelayMs(attempts)
            atomic(state,"$current|$attempts|$due")
            interrupted.forEach{check(it.delete()||!it.exists())}
            if(legacyReboot)check(legacy.edit().remove("suspected_device_restart").remove("native_request_running").remove("last_boot_epoch_ms").commit())
        }else if(attempts>0&&saved.firstOrNull()!=current){
            due=SystemClock.elapsedRealtime()+recoveryDelayMs(attempts)
            atomic(state,"$current|$attempts|$due")
        }
        return attempts to due
    }
    private fun assessLocked(c:Context,begin:Boolean):Admission{
        val (attempts,due)=state(c)
        val resources=resources(c); if(!resources.allowed)return resources
        if(attempts>0&&SystemClock.elapsedRealtime()<due)return Admission(false,"Automatic native torrent recovery is cooling down after an interrupted boot; saved work is retained")
        if(attempts>0&&begin&&directory(c).listFiles().orEmpty().any{it.name.endsWith(".running")&&it!=marker(c)&&leased(it)})
            return Admission(false,"Another isolated torrent lane is performing the automatic recovery trial")
        if(begin){
            if(nativeLease!=null)return Admission(false,"A native torrent operation is already active in this process")
            val file=java.io.RandomAccessFile(leaseFile(marker(c)),"rw")
            val lease=try{file.channel.tryLock()}catch(_:java.nio.channels.OverlappingFileLockException){null}
            if(lease==null){file.close();return Admission(false,"Native torrent lane is still active")}
            try{atomic(marker(c),boot(c));nativeLease=file;nativeLock=lease}
            catch(t:Throwable){lease.release();file.close();throw t}
        }
        return Admission(true)
    }
    fun assess(c:Context):Admission=locked(c){assessLocked(c,false)}
    @Synchronized fun begin(c:Context):Admission=locked(c){assessLocked(c,true)}
    /** Retained API for older callers, with no owner acknowledgement requirement. */
    fun incidentHold(c:Context):Boolean=locked(c){state(c).first>0}
    fun ownerReviewedRetry(c:Context):Admission=assess(c)
    @Synchronized fun finished(c:Context)=locked(c){
        val active=marker(c);check(active.delete()||!active.exists())
        nativeLock?.release();nativeLock=null;nativeLease?.close();nativeLease=null
        val recovery=File(directory(c),"recovery")
        // A completed native shutdown is the end of probation, not proof of
        // the reboot cause. Subsequent interruptions create a new incident.
        if(recovery.exists())atomic(recovery,"${boot(c)}|0|0")
    }
}
