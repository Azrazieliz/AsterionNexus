package com.asterion.nexus

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.util.Log
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import org.asterion.runtime.NativeAcceleration
import org.asterion.runtime.NexusCorpusClient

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
    private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null

    @Synchronized fun initialize(context: Context) {
        if (!initialized) {
            val app=context.applicationContext
            NativeAcceleration.initialize(app)
            // Preserve upstream automatic Android headroom admission. The
            // optional explicit configureProcessMemory override admits only
            // neutral files; invoking it here would break retained indexed
            // workspace documents. Both native formats share the runtime's
            // actual process ledger, including driver and SQLite reservations.
            if(Build.VERSION.SDK_INT>=29){
                val manager=app.getSystemService(PowerManager::class.java)
                if(manager!=null){
                    val listener=PowerManager.OnThermalStatusChangedListener{status->
                        try{NativeAcceleration.thermalStatus(status)}
                        catch(failure:Exception){Log.w("NexusNativeHost","Native thermal notification unavailable",failure)}
                    }
                    try{
                        manager.addThermalStatusListener(app.mainExecutor,listener)
                        thermalListener=listener
                        listener.onThermalStatusChanged(manager.currentThermalStatus)
                    }catch(failure:Exception){
                        // Native NDK thermal polling remains active. A failed
                        // Java listener must not disable ordinary inspection.
                        Log.w("NexusNativeHost","Android thermal listener unavailable",failure)
                    }
                }
            }
            initialized = true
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
