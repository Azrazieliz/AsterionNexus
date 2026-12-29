package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.asterion.runtime.DocumentPackage
import org.asterion.runtime.NativePackage
import org.asterion.runtime.NexusCorpusClient
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException

/** Nexus hosts the shared runtime, never an alternate interpreter. A client
 * is owned by each package session and dies after the last native handle.
 * Library reads inherit Nexus permissions; trust and native computation
 * remain distinct owner-controlled capabilities. */
internal class NexusNativeDocumentSession private constructor(
    private val library:NexusCorpusClient,
    private val document:DocumentPackage,
    private val dependencyPins:NexusNativeTaskOptions.DependencyPins?,
    val inspection:JSONObject,
    val compute:Boolean,
    val durableTasks:Boolean,
    val reviewReadBytes:Long,
    val cooperationNotice:String?=null
):Closeable{
    val runtime:NativePackage get()=document.runtime()
    val revision:String get()=inspection.getString("revision")
    fun observedProcessMemory():JSONObject=NexusNativeHost.observedProcessMemory()

    override fun close(){
        try{document.close()}finally{try{dependencyPins?.close()}finally{library.close()}}
    }

    companion object{
        private const val STAGING_LIMIT=64L*1024*1024
        fun open(context:Context,uri:Uri,grant:NexusNativeTaskOptions.Admission?,expectedRevision:String?,
                 signal:CancellationSignal,durable:Boolean=false,dependencies:List<Uri> = emptyList(),
                 inspectionTrust:JSONObject?=null,productionProject:String?=null,ownedArtistVoice:Boolean=false):NexusNativeDocumentSession{
            val integrated=if(uri.authority==context.packageName+".native-review")
                NexusPrivateReviewSource.parse(context,uri).takeIf{it.kind in setOf("integrated","knowledge")} else null
            if(ownedArtistVoice){
                require(!durable&&integrated?.kind=="integrated"&&integrated.profile=="E06"&&dependencies.size==1)
                val voice=NexusPrivateReviewSource.parse(context,dependencies.single())
                require(voice.kind=="knowledge"&&voice.profile=="K05")
            }
            val methodologyLab=durable&&integrated?.kind=="knowledge"&&integrated.profile=="K02"
            val themeWorkspace=durable&&integrated?.kind=="knowledge"&&integrated.profile=="K03"
            val styleWorkspace=durable&&integrated?.kind=="knowledge"&&integrated.profile=="K04"
            val artistWorkspace=durable&&integrated?.kind=="knowledge"&&integrated.profile=="K05"
            val motionWorkspace=durable&&integrated?.kind=="knowledge"&&integrated.profile=="K06"
            val creativeWorkspace=methodologyLab||themeWorkspace||styleWorkspace||artistWorkspace||motionWorkspace
            val ordinaryRetention=integrated?.kind=="integrated"&&!durable
            val owner=if(integrated!=null){
                require(grant==null&&inspectionTrust==null&&(!durable||creativeWorkspace)&&expectedRevision==integrated.revision)
                if(integrated.kind=="knowledge")NexusKnowledgeFiles.admission(context,integrated)
                else NexusIntegratedExecutables.retained(context,integrated).admission
            }else grant
            require(inspectionTrust==null||owner==null&&!durable&&dependencies.isEmpty()&&
                uri.authority==context.packageName+".native-review"&&expectedRevision!=null){"Private review is inspection-only"}
            require(!durable||(grant!=null||creativeWorkspace)&&expectedRevision!=null){"Inspect and explicitly authorize the exact task receiver first"}
            val options=if(inspectionTrust!=null)validatedTrust(inspectionTrust.toString())
                else if(owner==null)JSONObject().put("inspectUntrusted",true)
                else (if(creativeWorkspace||ownedArtistVoice)NexusMethodologyCooperators.trust(context,owner,dependencies)
                    else JSONObject(owner.trust.toString())).put("compute",true)
            if(expectedRevision!=null)options.put("revision",expectedRevision)
            if(uri.authority==context.packageName+".native-review"){
                val b=NexusPrivateReviewSource.parse(context,uri)
                require(inspectionTrust!=null || (b.kind=="pack" && owner!=null && !durable) || integrated!=null) {
                    "Private documents require explicit inspection or a separate pack computation grant"
                }
                if(b.kind in setOf("first","pack","integrated","knowledge")){
                    require(expectedRevision==b.revision)
                    options.put("preservedBaselineSha256",b.sha)
                    if(b.kind=="pack"&&inspectionTrust!=null)
                        options.put("budget",NexusExecutablePack.inspectionBudget(context,b,inspectionTrust))
                }
            }
            signal.throwIfCanceled()
            NexusNativeHost.initialize(context)
            if(owner!=null)NexusNativeHost.configureTrustedCompute(context,options,owner)
            val client=NexusCorpusClient.embedded(context.applicationContext)
            var document:DocumentPackage?=null
            var pins:NexusNativeTaskOptions.DependencyPins?=null
            try{
                signal.throwIfCanceled()
                client.capabilities()
                if(owner!=null&&dependencies.isNotEmpty()){
                    pins=NexusNativeTaskOptions.DependencyPins.open(context,dependencies,signal,retainedMethodology=creativeWorkspace||ownedArtistVoice)
                    options.put("dependencies",pins.bindings)
                }
                if(durable||ordinaryRetention)options.put("taskRuntime",NexusNativeTaskOptions.durable(context,
                    checkNotNull(expectedRevision),checkNotNull(owner),productionProject,ordinaryRetention=ordinaryRetention))
                val opened=if(ordinaryRetention){
                    options.put("edit",false).put("preservedExecutableRetention",true)
                    DocumentPackage.openRetainedExecutable(NexusIntegratedExecutables.file(context,checkNotNull(integrated),signal),
                        options.toString(),client,signal)
                }else if(creativeWorkspace){
                    options.put("edit",false).put(when{methodologyLab->"preservedMethodologyLaboratory";themeWorkspace->"preservedThemeWorkspace";styleWorkspace->"preservedStyleWorkspace";artistWorkspace->"preservedArtistWorkspace";else->"preservedMotionWorkspace"},true)
                    DocumentPackage.openRetainedMethodology(NexusKnowledgeFiles.file(context,checkNotNull(integrated)),
                        options.toString(),client,signal)
                }else DocumentPackage.openEmbedded(context.applicationContext,uri,options.toString(),
                    client,STAGING_LIMIT,signal)
                document=opened
                val native=opened.runtime()
                // Inspection and capability requests may traverse actual
                // native objects. Connect cancellation until opening finishes.
                signal.setOnCancelListener(native::cancel)
                try{
                    signal.throwIfCanceled()
                    val capabilities=JSONObject(native.request("{\"method\":\"capabilities\"}"))
                    if(capabilities.optString("protocol")!="asterion.native/1")
                        throw IOException("Current neutral native package required")
                    val inspection=JSONObject(native.request("{\"method\":\"inspect\"}"))
                    if(expectedRevision!=null&&inspection.getString("revision")!=expectedRevision)
                        throw IOException("The original changed. Reopen it before enabling computation.")
                    if(owner!=null&&(!capabilities.optBoolean("compute")||capabilities.optString("authority")!="Authorized"))
                        throw IOException("Native runtime did not grant independently trusted computation")
                    if(options.has("preservedBaselineSha256"))require(
                        capabilities.get("preservedBaselineSha256")==options.get("preservedBaselineSha256")&&
                        capabilities.getBoolean("tasks")==creativeWorkspace&&
                        capabilities.optBoolean("ordinaryOutputRetention")==ordinaryRetention&&!capabilities.getBoolean("edit")
                    ){"Preserved original was not opened read-only"}
                    if(inspectionTrust!=null&&(capabilities.optString("authority")!="Authorized"||
                        capabilities.optBoolean("edit")||capabilities.optBoolean("compute")))
                        throw IOException("Private review requires exact trusted read-only native inspection")
                    signal.throwIfCanceled()
                    val cooperationNotice=if(creativeWorkspace||ownedArtistVoice)NexusStyleCooperationGrants.restore(context,native,
                        checkNotNull(integrated),dependencies,signal) else null
                    return NexusNativeDocumentSession(client,opened,pins,inspection,capabilities.optBoolean("compute"),durable,owner?.resources?.getLong("read_bytes")?:0L,cooperationNotice)
                }finally{signal.setOnCancelListener(null)}
            }catch(failure:Throwable){
                try{document?.close()}catch(cleanup:Throwable){failure.addSuppressed(cleanup)}
                try{pins?.close()}catch(cleanup:Throwable){failure.addSuppressed(cleanup)}
                try{client.close()}catch(cleanup:Throwable){failure.addSuppressed(cleanup)}
                throw failure
            }
        }

        /** Only owner-selected public trust roots, never package-provided host
         * options, executable grants, file paths or private signing material. */
        fun validatedTrust(raw:String):JSONObject{
            val value=JSONObject(raw)
            val allowed=setOf("trustedKeys","revokedKeys","minimumEpochs")
            require(value.keys().asSequence().all{it in allowed}){"Only public trust-root fields are accepted"}
            val keys=value.getJSONObject("trustedKeys")
            require(keys.length() in 1..256){"Supply at least one approved namespace"}
            val hex=Regex("^[0-9a-fA-F]{64}$")
            for(namespace in keys.keys()){
                require(namespace.length in 1..256)
                val entries=keys.getJSONArray(namespace)
                require(entries.length() in 1..64)
                for(i in 0 until entries.length())require(hex.matches(entries.getString(i))){"Expected public Ed25519 keys"}
            }
            if(value.has("revokedKeys")){
                val entries=value.getJSONArray("revokedKeys")
                require(entries.length()<=4096)
                for(i in 0 until entries.length())require(hex.matches(entries.getString(i)))
            }
            if(value.has("minimumEpochs")){
                val epochs=value.getJSONObject("minimumEpochs")
                require(epochs.length()<=256)
                for(namespace in epochs.keys()){
                    require(namespace.length in 1..256)
                    require(epochs.getLong(namespace)>=0)
                }
            }
            return value
        }
    }
}
