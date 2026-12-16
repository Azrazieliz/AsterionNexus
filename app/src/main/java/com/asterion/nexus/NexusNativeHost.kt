package com.asterion.nexus

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.util.Log
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import org.asterion.runtime.NativeAcceleration
import org.asterion.runtime.NexusCorpusClient
import java.util.concurrent.atomic.AtomicBoolean

/** Application-owned bridge to the actual shared runtime. The runtime
 * selects and admits its own compute resources; Nexus supplies the installed
 * native library directory and private cache through the upstream API.
 * The historical workspace owns native handles on its private worker and
 * does not expose a handle-closed callback. Its one shared Library client
 * therefore belongs to the application process, not to an Activity that
 * can be destroyed before its queued native close has completed.
 */
internal object NexusNativeHost {
    private var initialized = false
    private var workspaceClient: NexusCorpusClient? = null

    @Synchronized fun initialize(context: Context) {
        if (!initialized) {
            val app=context.applicationContext
            NativeAcceleration.initialize(app)
            // Preserve upstream automatic Android headroom admission. The
            // optional explicit configureProcessMemory override admits only
            // neutral files; invoking it here would break retained indexed
            // workspace documents. Both native formats share the runtime's
            // actual process ledger, including driver and SQLite reservations.
            if(Build.VERSION.SDK_INT>=29)listenForThermalStatus(app)
            initialized = true
        }
    }

    @androidx.annotation.RequiresApi(29)
    private fun listenForThermalStatus(app:Context){
        val manager=app.getSystemService(PowerManager::class.java)?:return
        val available=AtomicBoolean(true)
        fun detach(listener:PowerManager.OnThermalStatusChangedListener){
            try{manager.removeThermalStatusListener(listener)}
            catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
            catch(_:RuntimeException){Log.w("NexusNativeHost","Optional thermal listener could not be removed")}
        }
        val listener=object:PowerManager.OnThermalStatusChangedListener{
            override fun onThermalStatusChanged(status:Int){
                if(!available.get())return
                try{NativeAcceleration.thermalStatus(status)}
                catch(failure:LinkageError){
                    // The initial notification and later main-executor callbacks
                    // are optional; the native NDK monitor remains authoritative.
                    // Do not change runtime initialization or waive thermal gates.
                    if(available.compareAndSet(true,false)){
                        Log.e("NexusNativeHost","Unavailable optional thermal JNI callback: "+failure.javaClass.simpleName)
                        detach(this)
                    }
                }catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
                catch(failure:Exception){Log.w("NexusNativeHost","Native thermal notification unavailable",failure)}
            }
        }
        var registered=false
        try{
            manager.addThermalStatusListener(app.mainExecutor,listener)
            registered=true
            listener.onThermalStatusChanged(manager.currentThermalStatus)
        }catch(cancelled:kotlinx.coroutines.CancellationException){
            if(available.getAndSet(false)&&registered)detach(listener)
            throw cancelled
        }catch(failure:Exception){
            if(available.getAndSet(false)&&registered)detach(listener)
            Log.w("NexusNativeHost","Android thermal listener unavailable",failure)
        }
    }

    /** Existing native aggregate ledger, not Java heap size or RSS. This
     * is an observed host receipt and must never be treated as qualification. */
    fun observedProcessMemory():JSONObject{
        val value=NativePackage.processMemoryUsage()
        check(value.size==3&&value[0]>0&&value[1] in 0..value[0]&&value[2] in value[1]..value[0]){
            "Invalid native process memory counters"
        }
        return JSONObject().put("maximumBytes",value[0]).put("liveBytes",value[1])
            .put("peakBytes",value[2]).put("scope","native-accounted-process")
    }

    /** Only an already authorized host compute opening may use this helper.
     * The runtime exclusively owns scratch locking, metering and recovery. */
    fun configureTrustedCompute(context:Context,options:JSONObject,admission:NexusNativeTaskOptions.Admission){
        check(options.optBoolean("compute")&&!options.optBoolean("inspectUntrusted"))
        require(!options.has("inferenceScratch")){"Scratch paths are host-owned"}
        NexusNativeTaskOptions.applyOpeningGrant(options,admission)
        NexusResidentBudget.requireOpening(context,options)
        val scratch=NexusNativeTaskOptions.scratchGrant(admission,context.noBackupFilesDir.usableSpace)
        if(scratch!=null)NativeAcceleration.configureInferenceScratch(context.applicationContext,options,
            scratch.storageBytes,scratch.writeBytes)
    }

    @Synchronized fun workspaceLibrary(context: Context): NexusCorpusClient {
        initialize(context)
        workspaceClient?.let { return it }
        val client = NexusCorpusClient.embedded(context.applicationContext)
        try {
            client.capabilities()
            workspaceClient = client
            return client
        } catch (failure: Throwable) {
            client.close()
            throw failure
        }
    }
}
