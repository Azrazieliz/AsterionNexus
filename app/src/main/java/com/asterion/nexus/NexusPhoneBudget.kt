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
    fun beforeSlice(c:Context,signal:CancellationSignal,job:String,maximum:Long){
        ready(c,signal)
        NexusCreatorSpans.admit(c.noBackupFilesDir.canonicalFile,job,maximum,signal)
        signal.throwIfCanceled()
    }
    fun reserve(base:File)=maxOf(64*MIB,base.usableSpace/20)
    fun spendable(base:File)=(base.usableSpace-reserve(base)).coerceAtLeast(0)
    data class Edition(val source:Long,val candidate:Long,val work:Long=1_000_000_000L) {
        // Source pack, signed staging file, independent verified install copy.
        val peak=Math.addExact(source,Math.multiplyExact(candidate,2L))
        val reads=maxOf(1024*MIB,Math.multiplyExact(peak,4L))
        val workCeiling=minOf(NexusCreatorSpans.STORAGE_LIMIT,Math.addExact(1_000_000_000L,Math.multiplyExact(64L,peak)))
        init {
            NexusCreatorSpans.range(source)
            NexusCreatorSpans.range(candidate)
            require(reads<=NexusCreatorSpans.STORAGE_LIMIT)
            require(work in 1..workCeiling)
        }
        fun resources()=NexusNativeTaskOptions.defaultResources().put("read_bytes",reads).put("work",work)
        // The staging meter charges the retained file AND its receipt.
        // Do not confer that extra output on a reopened production session.
        fun stagingBudget(admission:NexusNativeTaskOptions.Admission):JSONObject {
            require(admission.maximumStoreBytes==candidate && admission.resources.getLong("work")==work)
            return NexusNativeTaskOptions.sessionBudget(admission).put("output_bytes",Math.addExact(candidate,2*MIB))
        }
        fun check(dir:File){
            require(peak<=spendable(dir)){"Need up to ${peak/MIB} MiB in addition to retained editions and the recovery reserve"}
        }
    }
    fun ready(c:Context,signal:CancellationSignal) {
        signal.throwIfCanceled()
        val info=ActivityManager.MemoryInfo()
        requireNotNull(c.getSystemService(ActivityManager::class.java)).getMemoryInfo(info)
        check(!info.lowMemory && info.availMem-info.threshold>=128*MIB){"Memory pressure. Resume from the last signed checkpoint."}
        val power=requireNotNull(c.getSystemService(PowerManager::class.java))
        if(Build.VERSION.SDK_INT>=29)check(power.currentThermalStatus<PowerManager.THERMAL_STATUS_SEVERE){
            "Phone too warm for another learning slice. Resume after it cools."
        }
        val battery=requireNotNull(c.getSystemService(BatteryManager::class.java))
        val level=battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        check(battery.isCharging || level !in 0..10){"Connect power to continue learning."}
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
        val overlap=Math.multiplyExact(count,40L)
        return "Dense estimate · weights $weight B · Adam moments $slots B · two generations $overlap B before deduplication. Evidence and scratch share the job cap."
    }
}

/** Additional storage is approved once for a specific completed checkpoint.
 * The temporary approval is never persisted as a future acquisition grant. */
@Composable
internal fun NexusEditionBudgetUi(profile:String){
    val c=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var checkpoint by remember(profile){mutableStateOf<String?>(null)}
    var pack by remember(profile){mutableStateOf("128")}
    var size by remember(profile){mutableStateOf("256")}
    var work by remember(profile){mutableStateOf("1000000000")}
    var status by remember(profile){mutableStateOf("")}
    var task by remember(profile){mutableStateOf<CancellationSignal?>(null)}
    DisposableEffect(profile){onDispose{task?.cancel()}}
    LaunchedEffect(profile,NexusPhoneBudget.version(profile)){
        checkpoint=withContext(Dispatchers.IO){
            NexusIntegratedExecutables.acquisition(c,profile)?.takeIf{it.optBoolean("complete")}?.getString("checkpointSha256")
        }
    }
    val digest=checkpoint?:return
    val fixed=runCatching{NexusPhoneBudget.Edition(requireNotNull(NexusCreatorSpans.fromMiB(pack)),
        requireNotNull(NexusCreatorSpans.fromMiB(size)))}.getOrNull()
    val budget=runCatching { requireNotNull(fixed).copy(work=work.toLong()) }.getOrNull()
    Text("Prepare retained checkpoint "+digest.take(12))
    OutlinedTextField(pack,{pack=it.take(10)},label={Text("Temporary source pack (MiB)")},enabled=task==null)
    OutlinedTextField(size,{size=it.take(10)},label={Text("Candidate per copy (MiB)")},enabled=task==null)
    OutlinedTextField(work,{work=it.take(16)},label={Text("Work units per native session")},enabled=task==null)
    if(fixed!=null){
        Text("Work range 1–${fixed.workCeiling}. Staging also allows a 2 MiB receipt. The installed edition retains its work and read limits. Production output stays at 256 MiB.")
    }
    if(budget!=null){
        Text("Peak extra ${budget.peak shr 20} MiB including the verified copy. Keep ${NexusPhoneBudget.reserve(c.noBackupFilesDir) shr 20} MiB free. Read limit ${budget.reads shr 20} MiB per session. Existing editions stay retained.")
        Button(enabled=task==null,onClick={
            val signal=CancellationSignal()
            task=signal
            scope.launch {
                try{
                    withContext(Dispatchers.IO){
                        NexusIntegratedExecutables.learningLease(c,profile){
                            NexusIntegratedLearning.reconcile(c,profile,signal,budget,digest)
                        }
                    }
                    status="Preparation checked. Review the retained edition and qualification status."
                }catch(e:Exception){status=e.message?:"Preparation stopped"}
                finally{task=null}
            }
        }){Text("Authorize preparation and edition limits")}
    }
    if(task!=null)TextButton(onClick={task?.cancel()}){Text("Stop preparation")}
    if(status.isNotBlank())Text(status)
}
