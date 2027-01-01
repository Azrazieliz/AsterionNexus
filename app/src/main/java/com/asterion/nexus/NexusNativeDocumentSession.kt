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
    val cooperationNotice:String?=null,
    private val catalogPins:Map<Pair<String,String>,NexusPrivateReviewSource.Binding> = emptyMap()
):Closeable{
    val runtime:NativePackage get()=document.runtime()
    val revision:String get()=inspection.getString("revision")
    fun observedProcessMemory():JSONObject=NexusNativeHost.observedProcessMemory()

    private val catalogSignal=java.util.concurrent.atomic.AtomicReference<CancellationSignal?>()
    private val closed=java.util.concurrent.atomic.AtomicBoolean(false)
    val hasLazyCatalog:Boolean get()=catalogPins.isNotEmpty()
    fun cancelCatalog(){catalogSignal.get()?.cancel()}
    fun isCatalogSource(namespace:String,revision:String)=catalogPins.containsKey(namespace to revision)
    fun prepareCatalogSource(c:Context,namespace:String,revision:String){
        val pin=catalogPins[namespace to revision]?:return
        require(!closed.get())
        val signal=CancellationSignal()
        check(catalogSignal.compareAndSet(null,signal)){"Another exact catalogue original is being prepared"}
        try{
            if(closed.get())signal.cancel()
            signal.throwIfCanceled()
            // Fetch only this explicitly selected, exact original if its verified
            // cloud custody is not currently materialized. Native checks it again.
            if(pin.kind=="knowledge")NexusKnowledgeFiles.file(c,pin,signal)
            else NexusIntegratedExecutables.file(c,pin,signal)
        }finally{catalogSignal.compareAndSet(signal,null)}
    }
    override fun close(){
        closed.set(true);cancelCatalog()
        try{document.close()}finally{try{dependencyPins?.close()}finally{library.close()}}
    }

    companion object{
        private const val STAGING_LIMIT=64L*1024*1024
        fun open(context:Context,uri:Uri,grant:NexusNativeTaskOptions.Admission?,expectedRevision:String?,
                 signal:CancellationSignal,durable:Boolean=false,dependencies:List<Uri> = emptyList(),
                 inspectionTrust:JSONObject?=null,productionProject:String?=null,ownedArtistVoice:Boolean=false,lazyCatalog:Boolean=false,
                 catalogSelection:Set<Pair<String,String>>?=null):NexusNativeDocumentSession{
            val integrated=if(uri.authority==context.packageName+".native-review")
                NexusPrivateReviewSource.parse(context,uri).takeIf{it.kind in setOf("integrated","knowledge")} else null
            if(ownedArtistVoice){
                require(!durable&&integrated?.kind=="integrated"&&integrated.profile=="E06"&&dependencies.size==1)
                val voice=NexusPrivateReviewSource.parse(context,dependencies.single())
                require(voice.kind=="knowledge"&&voice.profile in setOf("K01","K05"))
            }
            val methodologyLab=durable&&integrated?.kind=="knowledge"&&integrated.profile=="K02"
            val themeWorkspace=durable&&integrated?.kind=="knowledge"&&integrated.profile=="K03"
            val styleWorkspace=durable&&integrated?.kind=="knowledge"&&integrated.profile=="K04"
            val artistWorkspace=durable&&integrated?.kind=="knowledge"&&integrated.profile=="K05"
            val motionWorkspace=durable&&integrated?.kind=="knowledge"&&integrated.profile=="K06"
            val creativeWorkspace=methodologyLab||themeWorkspace||styleWorkspace||artistWorkspace||motionWorkspace
            val ordinaryRetention=integrated?.kind=="integrated"&&!durable
            require(!lazyCatalog||creativeWorkspace&&dependencies.all{it.authority==context.packageName+".native-review"})
            require(catalogSelection==null||lazyCatalog&&creativeWorkspace)
            val owner=if(integrated!=null){
                require(grant==null&&inspectionTrust==null&&(!durable||creativeWorkspace)&&expectedRevision==integrated.revision)
                if(integrated.kind=="knowledge")NexusKnowledgeFiles.admission(context,integrated)
                else NexusIntegratedExecutables.retained(context,integrated).admission
            }else grant
            require(inspectionTrust==null||owner==null&&!durable&&dependencies.isEmpty()&&
                uri.authority==context.packageName+".native-review"&&expectedRevision!=null){"Private review is inspection-only"}
            require(!durable||(grant!=null||creativeWorkspace)&&expectedRevision!=null){"Inspect and explicitly authorize the exact task receiver first"}
            val catalog=if(lazyCatalog)NexusMethodologyCooperators.catalog(context,checkNotNull(integrated),dependencies,signal)else null
            val options=if(inspectionTrust!=null)validatedTrust(inspectionTrust.toString())
                else if(owner==null)JSONObject().put("inspectUntrusted",true)
                else (if(creativeWorkspace||ownedArtistVoice)NexusMethodologyCooperators.trust(context,owner,catalog?.availableUris?:dependencies,lazyCatalog,signal)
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
            if(owner!=null){
                // The authored Methodology task uses actual work budget as
                // its traversal ceiling, not the small inspection default.
                if(methodologyLab)options.put("budget",NexusNativeTaskOptions.acquisitionBudget(owner))
                NexusNativeHost.configureTrustedCompute(context,options,owner)
            }
            val client=NexusCorpusClient.embedded(context.applicationContext)
            var document:DocumentPackage?=null
            var pins:NexusNativeTaskOptions.DependencyPins?=null
            try{
                signal.throwIfCanceled()
                client.capabilities()
                if(catalog!=null){
                    options.put("lazyDependencies",catalog.descriptors)
                    options.put("lazyContextGrants",NexusStyleCooperationGrants.catalogGrants(context,checkNotNull(integrated),catalog.availableUris,signal))
                }
                if(owner!=null&&dependencies.isNotEmpty()&&!lazyCatalog){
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
                    DocumentPackage.openRetainedMethodology(NexusKnowledgeFiles.file(context,checkNotNull(integrated),signal),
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
                    val cooperationNotice=if(lazyCatalog){
                        val pending=catalogSelection?:NexusNativeOpeningSettings.catalogActive(context,uri,checkNotNull(expectedRevision),productionProject)
                        var deferred=0
                        for(key in pending){
                            signal.throwIfCanceled()
                            val pin=catalog?.pins?.get(key)
                            if(pin==null){deferred++;continue}
                            try{
                                if(pin.kind=="knowledge")NexusKnowledgeFiles.file(context,pin,signal)
                                else NexusIntegratedExecutables.file(context,pin,signal)
                                val response=JSONObject(native.request(JSONObject().put("method","nativeContextClips").put("operation","select")
                                    .put("expected",expectedRevision).put("sourceNamespace",pin.namespace).put("sourceRevision",pin.revision).toString()))
                                require(response.getBoolean("attached")&&response.getString("namespace")==pin.namespace&&
                                    response.getString("revision")==pin.revision&&response.getJSONObject("recipient").getString("revision")==expectedRevision)
                            }catch(failure:Exception){signal.throwIfCanceled();deferred++}
                        }
                        if(catalogSelection!=null&&deferred>0)throw IOException("The exact task's previously active cooperating source remains unavailable")
                        "Retained source catalogue. Select exact signed sources in Context as needed."+
                            (if(deferred>0)" $deferred previously active source(s) could not be verified and remain pending." else "")+
                            (if((catalog?.unavailable?:0)>0)" ${catalog?.unavailable} retained source(s) are unavailable." else "")
                    }
                    else if(creativeWorkspace||ownedArtistVoice)NexusStyleCooperationGrants.restore(context,native,
                        checkNotNull(integrated),dependencies,signal) else null
                    return NexusNativeDocumentSession(client,opened,pins,inspection,capabilities.optBoolean("compute"),durable,owner?.resources?.getLong("read_bytes")?:0L,cooperationNotice,catalog?.pins.orEmpty())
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
        fun validatedTrust(raw:String,catalog:Boolean=false):JSONObject{
            if(catalog)require(NexusJournalWire.admitLocal(NexusJournalWire.utf8Extent(raw)))
            val value=JSONObject(raw)
            val allowed=setOf("trustedKeys","revokedKeys","minimumEpochs")
            require(value.keys().asSequence().all{it in allowed}){"Only public trust-root fields are accepted"}
            val keys=value.getJSONObject("trustedKeys")
            require(keys.length()>0&&(catalog||keys.length()<=256)){"Supply at least one approved namespace"}
            val hex=Regex("^[0-9a-fA-F]{64}$")
            for(namespace in keys.keys()){
                require(namespace.length in 1..256)
                val entries=keys.getJSONArray(namespace)
                require(entries.length()>0&&(catalog||entries.length()<=64))
                for(i in 0 until entries.length())require(hex.matches(entries.getString(i))){"Expected public Ed25519 keys"}
            }
            if(value.has("revokedKeys")){
                val entries=value.getJSONArray("revokedKeys")
                require(catalog||entries.length()<=4096)
                for(i in 0 until entries.length())require(hex.matches(entries.getString(i)))
            }
            if(value.has("minimumEpochs")){
                val epochs=value.getJSONObject("minimumEpochs")
                require(catalog||epochs.length()<=256)
                for(namespace in epochs.keys()){
                    require(namespace.length in 1..256)
                    require(epochs.getLong(namespace)>=0)
                }
            }
            return value
        }
    }
}
