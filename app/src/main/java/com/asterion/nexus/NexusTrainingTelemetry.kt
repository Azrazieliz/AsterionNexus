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
    /** Distinguish active routes and actual optimizer participation from
     * allocated architecture and observed numerical memory. A 50B bank does
     * not imply 50B resident, active, or updated; participation counts do not
     * establish effective learning or bitwise parameter changes. */
    private fun learningCost(observation:JSONObject,result:JSONObject){
        result.optJSONObject("actualOptimizerUpdates")?.takeIf{it.optString("schema")=="asterion.optimizer-slice-observation/1"}?.let{u->
            for(key in listOf("optimizerStepsExecuted","optimizerTensorSteps","optimizerElementSteps","updatedDistinctParameterElements")){
                u.optLong(key,-1).takeIf{it>=0}?.let{observation.put(key,it)}
            }
        }
        result.optJSONObject("specialistCapacity")?.takeIf{it.optString("schema")=="asterion.specialist-capacity/1"}?.let{cap->
            for(key in listOf("declaredElements","declaredTrainableElements","selectedTrainableElements","measuredNumericalPeakBytes")){
                cap.optLong(key,-1).takeIf{it>=0}?.let{observation.put(key,it)}
            }
            result.optJSONObject("last")?.optString("stage")?.takeIf{it.isNotBlank()}?.let{stage->
                cap.optJSONObject("stages")?.optJSONObject(stage)?.let{actual->
                    for(key in listOf("activeElements","trainableElements","dormantElements")){
                        actual.optLong(key,-1).takeIf{it>=0}?.let{observation.put("terminalStage"+key.replaceFirstChar{v->v.uppercaseChar()},it)}
                    }
                }
            }
            observation.put("residentParameterElementsKnown",false)
        }
    }
    /** Attach authenticated native I/O counters. These count the native
     * session's observed bytes, not total phone or Internet traffic. */
    fun privateCost(observation:JSONObject,result:JSONObject,request:JSONObject):JSONObject {
        for((target,source) in listOf("nativeReadBytes" to "bytesRead","nativeWriteBytes" to "bytesWritten","nativeWork" to "work")){
            result.optLong(source,-1).takeIf{it>=0}?.let{observation.put(target,it)}
        }
        learningCost(observation,result)
        if(result.optBoolean("complete")){
            val roots=request.getJSONObject("authority").getJSONArray("originals")
            val allowed=(0 until roots.length()).map{roots.getString(it)}.toSet()
            val samples=request.getJSONArray("samples")
            val seen=HashSet<String>()
            val visits=result.getJSONObject("checkpoint").getJSONObject("cursors")
            val remaining=visits.keys().asSequence().associateWith{visits.getLong(it)}.toMutableMap()
            for(i in 0 until samples.length()){
                val sample=samples.getJSONObject(i);val stage=sample.getString("stage")
                val count=remaining[stage]?:0L
                if(count<=0)continue
                remaining[stage]=count-1
                val evidence=sample.getJSONArray("evidence")
                for(j in 0 until evidence.length())evidence.getString(j).takeIf{it in allowed}?.let(seen::add)
            }
            observation.put("distinctOriginalsStudied",seen.size.toLong())
        }
        return observation
    }
    fun corpusCost(observation:JSONObject,progress:JSONObject):JSONObject {
        progress.optJSONObject("resourceObservation")?.let{resource->
            for((target,source) in listOf("nativeReadBytes" to "readBytes","nativeWriteBytes" to "outputBytes","nativeWork" to "work")){
                resource.optLong(source,-1).takeIf{it>=0}?.let{observation.put(target,it)}
            }
        }
        learningCost(observation,progress)
        progress.optJSONObject("coverage")?.optJSONObject("corpora")?.let{corpora->
            val total=corpora.keys().asSequence().fold(0L){n,id->Math.addExact(n,corpora.getJSONObject(id).getLong("distinctOccurrences"))}
            observation.put("authenticatedCorpusOccurrences",total)
        }
        return observation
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
            val io=observation.has("nativeReadBytes")&&observation.has("nativeWriteBytes")
            result.put("nativeIoObservedIntervals",total("nativeIoObservedIntervals",if(io)1 else 0))
            for(field in listOf("nativeReadBytes","nativeWriteBytes","nativeWork"))
                result.put(field,total(field,observation.optLong(field,0L)))
            val actualOptimizer=observation.has("optimizerElementSteps")&&observation.has("optimizerStepsExecuted")
            result.put("actualOptimizerObservedIntervals",total("actualOptimizerObservedIntervals",if(actualOptimizer)1 else 0))
            for(field in listOf("optimizerStepsExecuted","optimizerTensorSteps","optimizerElementSteps"))
                result.put(field,total(field,observation.optLong(field,0L)))
            result.put("optimizerCountsParticipatingElementsNotBitwiseChange",true)
            for(field in listOf("updatedDistinctParameterElements","declaredElements","declaredTrainableElements",
                "selectedTrainableElements","measuredNumericalPeakBytes","terminalStageActiveElements","terminalStageTrainableElements","terminalStageDormantElements")){
                val key="maximum"+field.replaceFirstChar{it.uppercaseChar()}
                val value=maxOf(old.optLong(key,-1L),observation.optLong(field,-1L))
                if(value>=0)result.put(key,value)
            }
            for(field in listOf("distinctOriginalsStudied","authenticatedCorpusOccurrences")){
                val value=observation.optLong(field,old.optLong(field,-1L))
                if(value>=0)result.put(field,value)
            }
            prefs.edit().putString(key,result.toString()).apply()
        }
    }
    /** All actual acquisition attempts (including a cancelled, failed or
     * preparation-only opening) have a separate resource denominator.
     * Successful optimizer observations remain independently counted. */
    fun <T> attempt(context:Context,profile:String,job:String,kind:String,enabled:Boolean=true,block:()->T):T{
        if(!enabled)return block()
        val before=runCatching{sample(context)}.getOrNull()
        var completed=false
        try{
            return block().also{completed=true}
        }finally{
            if(before!=null)runCatching{retainAttempt(context,profile,job,kind,completed,interval(before,sample(context),0L))}
        }
    }
    @Synchronized private fun retainAttempt(context:Context,profile:String,job:String,kind:String,completed:Boolean,observation:JSONObject){
        val prefs=context.applicationContext.getSharedPreferences("nexus-training-telemetry",Context.MODE_PRIVATE)
        val key="$profile:$job:attempts"
        val prior=prefs.getString(key,null)?.let(::JSONObject)?:JSONObject()
        fun total(field:String,n:Long)=Math.addExact(prior.optLong(field,0L),n)
        val measured=observation.optLong("deviceBatteryDischargeNwh",-1L)
        val phases=prior.optJSONObject("phases")?:JSONObject()
        val phase=phases.optJSONObject(kind)?:JSONObject()
        phase.put("attempts",Math.addExact(phase.optLong("attempts",0L),1L))
            .put("wallNanoseconds",Math.addExact(phase.optLong("wallNanoseconds",0L),observation.getLong("wallNanoseconds")))
        phases.put(kind,phase)
        val out=JSONObject().put("schema","nexus.ordinary-training-attempt-aggregate/1")
            .put("attempts",total("attempts",1L)).put("failedOrInterrupted",total("failedOrInterrupted",if(completed)0 else 1))
            .put("wallNanoseconds",total("wallNanoseconds",observation.getLong("wallNanoseconds")))
            .put("batteryObservedIntervals",total("batteryObservedIntervals",if(measured>=0)1 else 0))
            .put("deviceBatteryDischargeNwh",total("deviceBatteryDischargeNwh",measured.coerceAtLeast(0)))
            .put("phases",phases).put("scope","actual acquisition openings including preparation, verification and failures; upstream library acquisition before opening not measured")
        prefs.edit().putString(key,out.toString()).apply()
    }
    fun attempts(context:Context,profile:String,job:String):JSONObject?=
        context.applicationContext.getSharedPreferences("nexus-training-telemetry",Context.MODE_PRIVATE)
            .getString("$profile:$job:attempts",null)?.let(::JSONObject)
    /** Independent paired competence is kept separate from optimization
     * loss. Only an exact completed job with complete timing observations
     * receives acquisition-efficiency denominators. Each metric retains
     * its original units and confidence bounds, not a fabricated universal score. */
    fun efficiency(context:Context,profile:String,job:String,certificate:JSONObject,verified:JSONObject):JSONObject? {
        val device=retained(context,profile,job)?:return null
        if(verified.optString("schema")!="asterion.verified-competence/1"||verified.optString("profile")!=profile||
            device.getLong("steps")!=device.getLong("lastStep"))return null
        val metrics=certificate.getJSONObject("body").getJSONObject("review").getJSONObject("body")
            .getJSONObject("decision").getJSONArray("metrics")
        val attempts=attempts(context,profile,job)?:return null
        val seconds=attempts.getLong("wallNanoseconds")/1e9
        if(seconds<=0.0||attempts.getLong("wallNanoseconds")<device.getLong("wallNanoseconds"))return null
        val intervals=device.getLong("observations")
        val joules=if(attempts.optLong("batteryObservedIntervals")==attempts.getLong("attempts"))
            attempts.getLong("deviceBatteryDischargeNwh")*3.6e-6 else 0.0
        // Native byte counts are known for successful committed slices.
        // Unmeasured failure/preparation I/O is not presumed to be zero.
        val bytes=if(device.optLong("nativeIoObservedIntervals")==intervals)
            device.getLong("nativeReadBytes").toDouble()+device.getLong("nativeWriteBytes").toDouble() else 0.0
        val originals=device.optLong("distinctOriginalsStudied",0L)
        val occurrences=device.optLong("authenticatedCorpusOccurrences",0L)
        val elementSteps=if(device.optLong("actualOptimizerObservedIntervals",-1)==intervals)device.optLong("optimizerElementSteps",0L) else 0L
        val rows=org.json.JSONArray()
        for(i in 0 until metrics.length()){
            val metric=metrics.getJSONObject(i)
            val gain=-metric.getDouble("pairedMean");val lower=-metric.getDouble("upperBound")
            if(!gain.isFinite()||!lower.isFinite())continue
            val row=JSONObject().put("metric",metric.getString("metric")).put("stratum",metric.getString("stratum"))
                .put("independentGroups",metric.getLong("groups")).put("pairedGain",gain).put("conservativeGain",lower)
                .put("gainPerTrainingSecond",gain/seconds).put("conservativeGainPerTrainingSecond",lower/seconds)
            if(joules>0)row.put("gainPerObservedDeviceJoule",gain/joules)
            if(bytes>0)row.put("gainPerObservedCommittedNativeIoByte",gain/bytes)
            if(originals>0)row.put("gainPerDistinctOriginalStudied",gain/originals)
            if(occurrences>0)row.put("gainPerAuthenticatedCorpusOccurrence",gain/occurrences)
            if(elementSteps>0)row.put("gainPerObservedOptimizerElementStep",gain/elementSteps)
            rows.put(row)
        }
        return JSONObject().put("schema","nexus.independently-measured-learning-efficiency/1")
            .put("certificateDigest",verified.getString("certificateDigest")).put("job",job)
            .put("candidateSha256",verified.getString("candidateSha256")).put("device",device)
            .put("attempts",attempts).put("metrics",rows).put("byteScope","committed native slices only; unmeasured failed/preparation I/O is not included").put("energyScope","whole-device battery discharge between observed training boundaries")
    }
    fun retained(context:Context,profile:String,job:String):JSONObject?=
        context.applicationContext.getSharedPreferences("nexus-training-telemetry",Context.MODE_PRIVATE)
            .getString("$profile:$job",null)?.let(::JSONObject)
}
