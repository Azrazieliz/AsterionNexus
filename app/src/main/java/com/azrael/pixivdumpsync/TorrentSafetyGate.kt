package com.azrael.pixivdumpsync

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import kotlin.math.abs

/**
 * Safety admission before any native BitTorrent JNI initialization.
 * An owner-reported FULL DEVICE crash makes unbounded repeated native
 * attempts unacceptable. Existing descriptor/partial files are untouched.
 *
 * Torrent processing is deferred while battery, thermal or RAM conditions
 * cannot support a meaningful isolated native transfer. A suspected reboot
 * DURING a native request puts future JNI attempts on explicit safety hold.
 * This cannot diagnose the reboot cause; it records an attribution lead.
 */
internal object TorrentSafetyGate {
    private const val PREFS="torrent_native_safety_v1"
    private fun prefs(c:Context)=c.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
    private fun bootEpoch()=System.currentTimeMillis()-SystemClock.elapsedRealtime()
    // Each isolated V11 process owns its own crash marker. A successful
    // shutdown of one transfer must never clear another running transfer's
    // interrupted-boot evidence.
    private fun v11Markers(c:Context)=java.io.File(c.filesDir,"torrent-native-v11-incidents").also{it.mkdirs()}
    private fun v11Marker(c:Context):java.io.File?{
        val suffix=android.app.Application.getProcessName().substringAfter(':',"")
        return if(suffix in setOf("torrent_v11a","torrent_v11b"))java.io.File(v11Markers(c),suffix+".running") else null
    }
    private fun interruptedV11(c:Context):List<java.io.File> = v11Markers(c).listFiles().orEmpty().filter{
        it.name in setOf("torrent_v11a.running","torrent_v11b.running")&&
            runCatching{abs(bootEpoch()-it.readText().trim().toLong())>120_000L}.getOrDefault(true)
    }
    data class Admission(val allowed:Boolean,val reason:String="")

    internal fun batterySafeForNative(level:Int?,scale:Int):Boolean =
        level!=null && scale>0 && level in 0..scale &&
            level.toLong()*100L >= scale.toLong()*30L

    fun assess(c:Context):Admission {
        val p=prefs(c)
        val boot=bootEpoch()
        val previous=p.getLong("last_boot_epoch_ms",0L)
        if(interruptedV11(c).isNotEmpty()||previous!=0L && abs(boot-previous)>120_000L &&
            p.getBoolean("native_request_running",false)){
            p.edit().putBoolean("suspected_device_restart",true).apply()
        }
        if(p.getBoolean("suspected_device_restart",false))
            return Admission(false,
                "A device reboot occurred during a prior native torrent "+
                "request. Native processing is suspended pending a reviewed "+
                "incident; saved metadata and partial files are retained.")
        val battery=c.registerReceiver(null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val percent=battery?.getIntExtra(
            BatteryManager.EXTRA_LEVEL,-1)?.takeIf{it>=0}
        val scale=battery?.getIntExtra(
            BatteryManager.EXTRA_SCALE,-1)?:-1
        // Native torrent JNI previously coincided with a whole-device reboot.
        // Charging alone does not establish thermal or power stability.
        // Keep the metadata and partials intact; defer any native attempt
        // until the owner's battery is at least 30 percent.
        if(!batterySafeForNative(percent,scale))
            return Admission(false,
                "Native torrent requires a verified battery level of at least "+
                    "30% after a reported device reboot; charge and retry.")
        if(Build.VERSION.SDK_INT>=29){
            val power=c.getSystemService(PowerManager::class.java)
            if(power!=null &&
                power.currentThermalStatus>=
                    PowerManager.THERMAL_STATUS_SEVERE)
                return Admission(false,
                    "Device thermal status is severe; torrent JNI deferred")
        }
        val am=c.getSystemService(ActivityManager::class.java)
        val memory=ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memory)
        if(am!=null && memory.lowMemory)
            return Admission(false,
                "Android reports low memory; native torrent processing deferred")
        if(am!=null && memory.availMem<768L*1024*1024)
            return Admission(false,
                "Less than 768 MiB available RAM; native torrent deferred")
        return Admission(true)
    }

    /** Only a deliberate on-screen retry may acknowledge the previous
     * suspected device restart. Background workers never clear this hold.
     * Recheck battery, thermal state and available memory before rearming;
     * a further interrupted native request will trip the hold again.
     */
    fun incidentHold(c:Context):Boolean {
        assess(c) // persist an interrupted-boot observation if present
        return prefs(c).getBoolean("suspected_device_restart",false)
    }
    @Synchronized fun ownerReviewedRetry(c:Context):Admission {
        if(!incidentHold(c))return assess(c)
        val p=prefs(c)
        for(marker in interruptedV11(c))check(marker.delete()||!marker.exists()){"Cannot clear the reviewed torrent incident marker"}
        check(p.edit()
            .putBoolean("suspected_device_restart",false)
            .putBoolean("native_request_running",false)
            .putLong("last_boot_epoch_ms",bootEpoch())
            .commit()){"Cannot persist torrent incident recovery"}
        val admission=assess(c)
        if(!admission.allowed)
            p.edit().putBoolean("suspected_device_restart",true).commit()
        return admission
    }

    @Synchronized fun begin(c:Context):Admission{
        val admission=assess(c)
        val marker=v11Marker(c)
        if(marker!=null){
            if(!admission.allowed)return admission
            val atomic=android.util.AtomicFile(marker)
            val out=atomic.startWrite()
            try{out.write(bootEpoch().toString().toByteArray());atomic.finishWrite(out)}
            catch(t:Throwable){atomic.failWrite(out);throw t}
            return admission
        }
        if(admission.allowed && !prefs(c).edit()
            .putLong("last_boot_epoch_ms",bootEpoch())
            .putBoolean("native_request_running",true).commit())
            return Admission(false,"Unable to persist native incident marker; retry later")
        return admission
    }
    @Synchronized fun finished(c:Context){
        // Call only after native shutdown returns. A reboot during JNI
        // cleanup must still be observed as an interrupted native request.
        v11Marker(c)?.let{marker->
            check(marker.delete()||!marker.exists()){"Unable to persist native shutdown completion"}
            return
        }
        check(prefs(c).edit()
            .putBoolean("native_request_running",false).commit()){
            "Unable to persist native shutdown completion"
        }
    }
}
