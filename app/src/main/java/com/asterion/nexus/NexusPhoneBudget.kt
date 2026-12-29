package com.asterion.nexus

import android.app.ActivityManager
import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.CancellationSignal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow

/** Existing volumes and immutable checkpoints are already reflected in usableSpace.
 * No disk estimate is used to size a native tensor or enable a backend. */
internal object NexusPhoneBudget {
    private const val MIB=1L shl 20
    private val busy=AtomicBoolean(false)
    private val versions=MutableStateFlow<Map<String,Long>>(emptyMap())
    @Synchronized fun changed(profile:String){
        versions.value=versions.value+(profile to ((versions.value[profile]?:0L)+1L))
    }
    @Composable fun version(profile:String):Long=versions.collectAsState().value[profile]?:0L
    internal fun generation(profile:String):Long=versions.value[profile]?:0L

    // Fail without waiting while a caller holds a profile or draft lease.
    // The local guard also prevents closing a competing descriptor for
    // this process's POSIX lock. Process death releases both reservations.
    fun <T> exclusive(c:Context,signal:CancellationSignal,action:()->T):T {
        signal.throwIfCanceled()
        val message="Another learning or preparation job is using the phone. Resume when it finishes."
        check(busy.compareAndSet(false,true)){message}
        try{
            val file=File(c.noBackupFilesDir.canonicalFile,"nexus-learning-capacity.lock")
            require(file.canonicalFile==file&&(!file.exists()||file.isFile))
            return RandomAccessFile(file,"rw").use { handle ->
                checkNotNull(handle.channel.tryLock()){message}.use {
                    ready(c,signal)
                    action()
                }
            }
        }finally{busy.set(false)}
    }
    fun beforeSlice(c:Context,signal:CancellationSignal,job:String,maximum:Long,parent:NexusCreatorSpans.ParentCapacity?=null){
        ready(c,signal)
        NexusCreatorSpans.admit(c.noBackupFilesDir.canonicalFile,job,maximum,signal,parent)
        signal.throwIfCanceled()
    }
    internal fun reserveFor(usable:Long)=maxOf(64*MIB,usable.coerceAtLeast(0L)/20)
    internal fun spendableFrom(usable:Long)=(usable.coerceAtLeast(0L)-reserveFor(usable)).coerceAtLeast(0L)
    fun reserve(base:File)=reserveFor(base.usableSpace)
    fun spendable(base:File)=spendableFrom(base.usableSpace)
    /** New automatic studies use measured available storage, not the historic
     * 128 MiB lesson envelope. Keep room for non-span metadata, receipts and
     * other filesystem overhead in addition to the recovery reserve. The
     * selected allowance is frozen by each caller before enrollment. */
    internal fun automaticStudyMaximumFrom(spendable:Long):Long {
        val available=minOf(spendable,NexusCreatorSpans.STORAGE_LIMIT)
        if(available<NexusCreatorSpans.MIN_BYTES)throw NexusCreatorSpans.StorageUnavailable()
        val overhead=minOf(available/8,maxOf(64*MIB,available/20))
        return NexusCreatorSpans.range(maxOf(NexusCreatorSpans.MIN_BYTES,available-overhead))
    }
    fun automaticStudyMaximum(base:File)=automaticStudyMaximumFrom(spendable(base))
    fun samePrivateVolume(c:Context):Boolean=try{
        android.system.Os.stat(c.filesDir.canonicalPath).st_dev==
            android.system.Os.stat(c.noBackupFilesDir.canonicalPath).st_dev
    }catch(_:Exception){false}
    internal fun privateAudioPeak(working:Long,metadata:Long,sameVolume:Boolean):Long{
        require(working>0&&metadata>=0L)
        return Math.addExact(Math.multiplyExact(working,if(sameVolume)1L else 2L),metadata)
    }
    data class Edition(val source:Long,val candidate:Long,val work:Long=1_000_000_000L,
                       val memory:Long=256*MIB,val output:Long=256*MIB,
                       val scratch:Long=minOf(candidate,256*MIB)) {
        // The private writer already durably stages its result. Installation
        // independently reopens that inode, then links it without overwriting.
        // A smaller disk peak must NOT lower the separate verification grant:
        // parent materialization, closure walks and candidate rehash still run.
        val peak=Math.addExact(source,candidate)
        private val verificationVolume=Math.addExact(peak,candidate)
        val reads=maxOf(1024*MIB,Math.multiplyExact(verificationVolume,4L))
        // A retained parent can occupy nearly all of the candidate. Planning,
        // copying and committing it precede the two new closure passes. This
        // bounds what an owner can choose, not a larger automatic grant.
        private val meteredVolume=Math.addExact(verificationVolume,Math.multiplyExact(3L,candidate))
        val workCeiling=minOf(NexusCreatorSpans.STORAGE_LIMIT,Math.addExact(1_000_000_000L,Math.multiplyExact(64L,meteredVolume)))
        init {
            NexusCreatorSpans.range(source)
            NexusCreatorSpans.range(candidate)
            NexusCreatorSpans.range(memory)
            NexusCreatorSpans.range(output)
            NexusCreatorSpans.range(scratch)
            require(reads<=NexusCreatorSpans.STORAGE_LIMIT)
            require(work in 1..workCeiling)
        }
        // These are independent per-session limits, not reservations. No
        // session gets RAM proportional to a package, journal or result.
        fun resources()=NexusNativeTaskOptions.defaultResources().put("read_bytes",reads).put("work",work)
            .put("memory_bytes",memory).put("output_bytes",output)
        // The staging meter charges the retained file AND its receipt.
        // Do not confer that extra output on a reopened production session.
        fun stagingBudget(admission:NexusNativeTaskOptions.Admission,workingMemory:Long=memory):JSONObject {
            require(admission.maximumStoreBytes==candidate&&admission.resources.getLong("work")==work&&
                admission.resources.getLong("memory_bytes")==memory&&admission.resources.getLong("output_bytes")==output&&
                admission.resources.getLong("read_bytes")==reads)
            require(workingMemory in NexusCreatorSpans.MIN_BYTES..memory)
            return NexusNativeTaskOptions.sessionBudget(admission).put("memory_bytes",workingMemory)
                .put("output_bytes",Math.addExact(candidate,2*MIB))
        }
        internal fun physicalRoom(spendable:Long):Long{
            require(spendable>candidate){"Insufficient space for the candidate and the phone reserve"}
            // Only the actual literal bytes and checked back-reference table
            // consume disk. Neither logical source nor candidate grant grows.
            return minOf(source,spendable-candidate)
        }
        fun sourceRoom(dir:File)=physicalRoom(spendable(dir))
        fun check(dir:File){
            require(peak<=spendable(dir)){"Need up to ${peak/MIB} MiB in addition to retained editions and the recovery reserve"}
        }
    }
    enum class Readiness(val explanation:String){
        MEMORY("Memory pressure. Resume from the last signed checkpoint."),
        HEAT("Phone too warm for another learning slice. Resume after it cools."),
        POWER("Connect power to continue learning.")
    }
    class NotReady(val reason:Readiness):IllegalStateException(reason.explanation)
    fun ready(c:Context,signal:CancellationSignal) {
        signal.throwIfCanceled()
        val info=ActivityManager.MemoryInfo()
        requireNotNull(c.getSystemService(ActivityManager::class.java)).getMemoryInfo(info)
        if(info.lowMemory||info.availMem-info.threshold<128*MIB)throw NotReady(Readiness.MEMORY)
        val power=requireNotNull(c.getSystemService(PowerManager::class.java))
        if(Build.VERSION.SDK_INT>=29&&power.currentThermalStatus>=PowerManager.THERMAL_STATUS_SEVERE)
            throw NotReady(Readiness.HEAT)
        val battery=requireNotNull(c.getSystemService(BatteryManager::class.java))
        val level=battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if(!battery.isCharging&&level in 0..10)throw NotReady(Readiness.POWER)
        signal.throwIfCanceled()
    }
    fun estimate(request:JSONObject):String {
        val parameters=request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("parameters")
        var count=0L
        for(name in parameters.keys()){
            val dims=parameters.getJSONObject(name).getJSONArray("shape")
            var n=1L
            for(i in 0 until dims.length())n=Math.multiplyExact(n,dims.getLong(i).also{require(it>0)})
            count=Math.addExact(count,n)
        }
        val weight=Math.multiplyExact(count,4L)
        val slots=Math.multiplyExact(count,16L)
        val overlap=Math.multiplyExact(Math.addExact(weight,slots),2L)
        val roundedMiB = overlap / MIB + (if (overlap % MIB >= MIB / 2) 1L else 0L)
        val size = if (overlap < MIB) "under 1 MiB" else "about $roundedMiB MiB"
        return "Preparing on this phone · two full saves would take $size before reusing unchanged data. Working space is separate."
    }
}

/** Additional storage is approved once for a specific completed checkpoint.
 * The temporary approval is never persisted as a future acquisition grant. */
@Composable
internal fun NexusEditionBudgetUi(profile:String){
    val c=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var checkpoint by remember(profile){mutableStateOf<String?>(null)}
    var pack by remember(profile,checkpoint){mutableStateOf("128")}
    var size by remember(profile,checkpoint){mutableStateOf("256")}
    var work by remember(profile,checkpoint){mutableStateOf("1000000000")}
    var memory by remember(profile,checkpoint){mutableStateOf("256")}
    var output by remember(profile,checkpoint){mutableStateOf("256")}
    var scratch by remember(profile,checkpoint){mutableStateOf("256")}
    var advanced by remember(profile,checkpoint){mutableStateOf(false)}
    var status by remember(profile,checkpoint){mutableStateOf("")}
    var measured by remember(profile,checkpoint){mutableStateOf<NexusEditionEstimate.Suggestion?>(null)}
    var unavailable by remember(profile){mutableStateOf<String?>(null)}
    var task by remember(profile){mutableStateOf<CancellationSignal?>(null)}
    DisposableEffect(profile){onDispose{task?.cancel()}}
    LaunchedEffect(profile,NexusPhoneBudget.version(profile)){
        try{
            checkpoint=withContext(Dispatchers.IO){
                NexusIntegratedExecutables.acquisition(c,profile)?.takeIf{it.optBoolean("complete")}?.getString("checkpointSha256")
                    ?.takeUnless{NexusIntegratedExecutables.isCurrentCheckpoint(c,profile,it)||
                        NexusIntegratedExecutables.candidates(c,profile).isNotEmpty()}
            }
            unavailable=null
        }catch(cancel:CancellationException){throw cancel}
        catch(failure:Exception){
            checkpoint=null;unavailable=failure.message?:"Checkpoint metadata unavailable"
        }
    }
    unavailable?.let{Text(it)}
    val digest=checkpoint?:return
    val fixed=runCatching{NexusPhoneBudget.Edition(requireNotNull(NexusCreatorSpans.fromMiB(pack)),
        requireNotNull(NexusCreatorSpans.fromMiB(size)))}.getOrNull()
    val budget=runCatching {
        requireNotNull(fixed).copy(work=work.toLong(),memory=requireNotNull(NexusCreatorSpans.fromMiB(memory)),
            output=requireNotNull(NexusCreatorSpans.fromMiB(output)),scratch=requireNotNull(NexusCreatorSpans.fromMiB(scratch)))
    }.getOrNull()
    val capacity=NexusResidentBudget.capacity(c)
    Text("Prepare retained checkpoint "+digest.take(12))
    TextButton(enabled=task==null,onClick={
        val signal=CancellationSignal()
        task=signal
        scope.launch{
            try{
                val estimate=withContext(Dispatchers.IO){
                    NexusIntegratedExecutables.learningLease(c,profile){
                        NexusEditionEstimate.inspect(c,profile,digest,signal)
                    }
                }
                signal.throwIfCanceled()
                if(checkpoint==digest){
                    measured=estimate
                    pack=(estimate.limits.source shr 20).toString()
                    size=(estimate.limits.candidate shr 20).toString()
                    work=estimate.limits.work.toString()
                    memory=(estimate.limits.memory shr 20).toString()
                    status="Review the proposed limits below. Output and scratch settings are unchanged. Nothing has been authorized."
                }
            }catch(cancel:CancellationException){throw cancel}
            catch(_:android.os.OperationCanceledException){status="Estimate stopped. Your limits are unchanged."}
            catch(_:LinkageError){status="The native memory meter is unavailable."}
            catch(failure:Exception){status=failure.message?:"Sizing unavailable"}
            finally{task=null}
        }
    }){Text("Suggest limits from this checkpoint")}
    measured?.let{estimate->
        val pair=if(estimate.basis.resolver!=null)" including Writing" else ""
        Text("Signed weights$pair: ${estimate.measured.weights} bytes in ${estimate.measured.pages} spans. Parent: ${estimate.parentBytes} bytes. Optimizer history stays in the learning journal.")
        Text("Estimated limits, not measured output. ${estimate.available shr 20} MiB was available after the reserve. A changed parent or interpreter requires a new estimate.")
    }
    TextButton(enabled=task==null,onClick={
        val check=CancellationSignal()
        task=check
        scope.launch{
            try{
                status=withContext(Dispatchers.IO){
                    val local=NexusIntegratedExecutables.learningLease(c,profile){
                        val learned=checkNotNull(NexusIntegratedExecutables.acquisition(c,profile))
                        require(learned.getString("checkpointSha256")==digest){"The checkpoint changed"}
                        val base=c.noBackupFilesDir.canonicalFile
                        val selected=NexusCreatorSpans.allocation(base,learned.getString("job"),check)
                        // The existing explicit measurement also reports the
                        // complete shared local physical footprint. Never use
                        // its snapshot as an admission or a cloud usage claim.
                        selected+"\n"+NexusLearningPhysicalFootprint.measure(base,check).label()
                    }
                    val cloud=try{NexusLearningCloudArchive.measure(c,check)?.label()}
                    catch(e:Exception){check.throwIfCanceled();"TeraBox learning archive measurement unavailable; local result is independent."}
                    local+(cloud?.let{"\n"+it}?:"")
                }
            }catch(e:Exception){status=e.message?:"Storage measurement unavailable"}
            finally{task=null}
        }
    }){Text("Measure retained tensor storage")}
    OutlinedTextField(pack,{pack=it.take(10)},label={Text("Temporary source pack (MiB)")},enabled=task==null)
    OutlinedTextField(size,{size=it.take(10)},label={Text("Signed candidate including parent (MiB)")},enabled=task==null)
    OutlinedTextField(work,{work=it.take(16)},label={Text("Work units per native session")},enabled=task==null)
    TextButton(onClick={advanced=!advanced},enabled=task==null){
        Text(if(advanced)"Hide session limits" else "Adjust memory, output and scratch")
    }
    if(advanced){
        OutlinedTextField(memory,{memory=it.take(10)},label={Text("Working memory (MiB)")},enabled=task==null)
        OutlinedTextField(output,{output=it.take(10)},label={Text("Production output (MiB)")},enabled=task==null)
        OutlinedTextField(scratch,{scratch=it.take(10)},label={Text("Scratch space and cumulative writes (MiB)")},enabled=task==null)
    }
    if(fixed!=null){
        if(work!=fixed.workCeiling.toString())TextButton(enabled=task==null,onClick={work=fixed.workCeiling.toString()}){
            Text("Set work for full parent verification (${fixed.workCeiling})")
        }
        Text("Work range 1–${fixed.workCeiling}. Staging also allows a 2 MiB receipt. Current working memory estimate: ${capacity shr 20} MiB. The runtime checks available resources again at use.")
    }
    if(budget!=null){
        Text("This edition only: ${budget.memory shr 20} MiB working memory, ${budget.output shr 20} MiB production output and ${budget.scratch shr 20} MiB scratch per session. Limits are not preallocated.")
        if(budget.memory>capacity)Text("Reduce the working memory limit or free memory, then retry.")
        Text("Up to ${budget.peak shr 20} MiB extra for one independently checked candidate and its source. Repeated and zero pages can reduce temporary storage. Keep ${NexusPhoneBudget.reserve(c.noBackupFilesDir) shr 20} MiB free. Read limit ${budget.reads shr 20} MiB per session. Existing editions stay retained.")
        Button(enabled=task==null&&budget.memory<=capacity,onClick={
            val signal=CancellationSignal()
            val basis=measured?.basis
            task=signal
            scope.launch {
                try{
                    status=withContext(Dispatchers.IO){
                        NexusIntegratedExecutables.learningLease(c,profile){
                            NexusIntegratedLearning.reconcile(c,profile,signal,budget,digest,basis)
                            when{
                                NexusIntegratedExecutables.isCurrentCheckpoint(c,profile,digest)->"The retained checkpoint is current."
                                NexusIntegratedExecutables.candidates(c,profile).isNotEmpty()->"Review the retained candidate and its independent comparison."
                                else->"Checkpoint retained. Check learning status for the next preparation step."
                            }
                        }
                    }
                    NexusPhoneBudget.changed(profile)
                }catch(cancel:CancellationException){throw cancel}
                catch(_:LinkageError){status="Native preparation unavailable. The checkpoint is retained."}
                catch(e:Exception){status=e.message?:"Preparation stopped"}
                finally{task=null}
            }
        }){Text("Authorize preparation and edition limits")}
    }else Text("Enter whole MiB limits of at least 4 and a work value within the displayed range.")
    if(task!=null)TextButton(onClick={task?.cancel()}){Text("Stop preparation")}
    if(status.isNotBlank())Text(status)
}
