package com.asterion.nexus

import android.app.ActivityManager
import android.content.Context
import android.os.BatteryManager
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import org.json.JSONObject

/** Device observations from the actual ordinary training entry point.
 * Neither charging battery readings nor wall time alone prove accelerator
 * energy or throughput; retain the independently signed native dispatch
 * receipt separately. One aggregate per job, not millions of log rows. */
internal object NexusTrainingTelemetry {
    data class Reading(
        val elapsedNs: Long, val cpuMs: Long, val batteryNwh: Long?,
        val charging: Boolean?, val thermal: Int?, val pssBytes: Long?, val availableBytes: Long?
    )
    fun sample(context: Context): Reading {
        val c=context.applicationContext
        val battery=c.getSystemService(BatteryManager::class.java)
        val power=c.getSystemService(PowerManager::class.java)
        val energy=runCatching{battery?.getLongProperty(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER)}
            .getOrNull()?.takeIf{it>=0}
        val available=runCatching{
            ActivityManager.MemoryInfo().also{c.getSystemService(ActivityManager::class.java)?.getMemoryInfo(it)}.availMem
        }.getOrNull()?.takeIf{it>0}
        return Reading(SystemClock.elapsedRealtimeNanos(),Process.getElapsedCpuTime(),energy,
            runCatching{battery?.isCharging}.getOrNull(),
            runCatching{if(android.os.Build.VERSION.SDK_INT>=29)power?.currentThermalStatus else null}.getOrNull(),
            runCatching{Debug.getPss().toLong()*1024L}.getOrNull()?.takeIf{it>0},available)
    }
    fun interval(start: Reading, end: Reading, completedSteps: Long): JSONObject {
        val wall=(end.elapsedNs-start.elapsedNs).coerceAtLeast(0)
        val battery=if(start.charging==false&&end.charging==false&&start.batteryNwh!=null&&
            end.batteryNwh!=null&&start.batteryNwh>=end.batteryNwh)
            start.batteryNwh-end.batteryNwh else null
        return JSONObject().put("schema","nexus.ordinary-training-device-observation/1")
            .put("wallNanoseconds",wall).put("processCpuMilliseconds",(end.cpuMs-start.cpuMs).coerceAtLeast(0))
            .put("completedSteps",completedSteps)
            .put("deviceBatteryDischargeNwh",battery?:JSONObject.NULL)
            .put("batteryScope","whole device, boundary samples only; no accelerator-specific energy attribution")
            .put("boundaryThermalStatus",listOfNotNull(start.thermal,end.thermal).maxOrNull()?:JSONObject.NULL)
            .put("boundaryProcessPssBytes",listOfNotNull(start.pssBytes,end.pssBytes).maxOrNull()?:JSONObject.NULL)
            .put("boundaryAvailableBytes",listOfNotNull(start.availableBytes,end.availableBytes).minOrNull()?:JSONObject.NULL)
    }
    @Synchronized fun retain(context: Context,profile:String,job:String,step:Long,observation:JSONObject) {
        if(observation.getLong("completedSteps")<=0)return
        // Measured observations are auxiliary: an unavailable sensor or
        // storage error must not roll back a verified learned checkpoint.
        runCatching {
            val prefs=context.applicationContext.getSharedPreferences("nexus-training-telemetry",Context.MODE_PRIVATE)
            val key="$profile:$job"
            val old=prefs.getString(key,null)?.let(::JSONObject)?:JSONObject()
            if(step<=old.optLong("lastStep",-1L))return@runCatching
            fun total(field:String,added:Long)=Math.addExact(old.optLong(field,0L),added)
            val measured=observation.optLong("deviceBatteryDischargeNwh",-1L)
            val result=JSONObject().put("schema","nexus.ordinary-training-device-aggregate/1")
                .put("profile",profile).put("job",job).put("lastStep",step).put("observations",total("observations",1))
                .put("steps",total("steps",observation.getLong("completedSteps")))
                .put("wallNanoseconds",total("wallNanoseconds",observation.getLong("wallNanoseconds")))
                .put("processCpuMilliseconds",total("processCpuMilliseconds",observation.getLong("processCpuMilliseconds")))
                .put("batteryObservedIntervals",total("batteryObservedIntervals",if(measured>=0)1 else 0))
                .put("deviceBatteryDischargeNwh",total("deviceBatteryDischargeNwh",measured.coerceAtLeast(0)))
                .put("maximumBoundaryThermalStatus",maxOf(old.optInt("maximumBoundaryThermalStatus",-1),observation.optInt("boundaryThermalStatus",-1)))
                .put("maximumBoundaryProcessPssBytes",maxOf(old.optLong("maximumBoundaryProcessPssBytes",0),observation.optLong("boundaryProcessPssBytes",0)))
                .put("last",observation)
            prefs.edit().putString(key,result.toString()).apply()
        }
    }
    fun retained(context:Context,profile:String,job:String):JSONObject?=
        context.applicationContext.getSharedPreferences("nexus-training-telemetry",Context.MODE_PRIVATE)
            .getString("$profile:$job",null)?.let(::JSONObject)
}
