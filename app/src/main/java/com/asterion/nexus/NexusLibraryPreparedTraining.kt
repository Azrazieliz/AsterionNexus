package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

/** An explicitly saved setup, not an acquisition job or a teaching grant.
 * Retains references only; a separate Library confirmation is needed to run. */
internal object NexusLibraryPreparedTraining {
    private val p=NexusCorpusProtocol
    private const val schema="nexus.library-prepared-native-training/1"
    private const val maximum=2L*1024*1024
    internal fun supportsPrivateMaterialization(derivative:String,mode:String)=
        derivative in setOf("E01","E02","E03","E04","E05")&&mode=="original"
    /** The optional separate file-owner approval stages a private candidate
     * after the numerical run. It is not a publication or evaluation grant. */
    data class Materialization(val grantUri:Uri,val keyUri:Uri,val grantPin:String){
        init{require(p.sha.matches(grantPin))}
        fun json()=JSONObject().put("grantUri",grantUri.toString()).put("keyUri",keyUri.toString()).put("grantPin",grantPin)
        companion object{
            fun read(row:JSONObject):Materialization{
                require(row.keys().asSequence().toSet()==setOf("grantUri","keyUri","grantPin"))
                return Materialization(Uri.parse(row.getString("grantUri")),Uri.parse(row.getString("keyUri")),row.getString("grantPin"))
            }
        }
        fun publicGrant(c:Context,g:NexusNativeAcquisition.Grant,signal:CancellationSignal):NexusPrivateAcquiredCandidate.Grant{
            require(supportsPrivateMaterialization(g.request.getString("derivative"),g.request.getString("mode")))
            require(NexusRetainedRead.has(c,grantUri)){"Restore the selected Artwork candidate approval"}
            val text=NexusNativeMigration.readText(c,grantUri,signal)
            require(p.digest(JSONObject(text))==grantPin){"The selected Artwork candidate approval changed"}
            return NexusPrivateAcquiredCandidate.parse(text,g)
        }
        fun open(c:Context,g:NexusNativeAcquisition.Grant,signal:CancellationSignal):NexusPrivateAcquiredCandidate.Authorization{
            require(NexusRetainedRead.has(c,keyUri)){"Restore the selected Artwork candidate signing document"}
            return NexusPrivateAcquiredCandidate.Authorization(publicGrant(c,g,signal),keyUri)
        }
    }
    fun materialization(c:Context,g:NexusNativeAcquisition.Grant,grantUri:Uri,keyUri:Uri,signal:CancellationSignal):Materialization{
        val text=NexusNativeMigration.readText(c,grantUri,signal)
        require(supportsPrivateMaterialization(g.request.getString("derivative"),g.request.getString("mode")))
        NexusPrivateAcquiredCandidate.parse(text,g)
        return Materialization(grantUri,keyUri,p.digest(JSONObject(text)))
    }
    data class Choice(val id:String,val identity:String,val name:String,val derivative:String,val originals:Long,
                      val roster:NexusNativeRosterReview.Review,val binding:Binding)
    data class Binding(val account:String,val capturePin:String){
        init{require(p.uuid.matches(account)&&p.sha.matches(capturePin))}
        fun json()=JSONObject().put("account",account).put("capturePin",capturePin)
        companion object{
            fun read(row:JSONObject)=Binding(row.get("account") as String,row.get("capturePin") as String)
        }
    }

    internal fun capture(source:NexusCorpusConsent.Scope,catalogue:NexusLibraryInventory.PreparedObservation):Binding{
        require(NexusLibraryNativeTraining.exactSource(source.account,listOf(source))==source)
        val witness=checkNotNull(catalogue.capture){"Complete the original Library catalogue first"}
        return Binding(source.account,p.digest(JSONObject().put("source",source.json()).put("inventory",catalogue.id)
            .put("key",catalogue.key).put("capture",witness.json())))
    }

    internal fun matches(row:JSONObject,binding:Binding,knownHistory:Boolean):Boolean=
        !knownHistory&&row.optString("schema")==schema&&row.optString("kind")=="acquisition"&&
            !row.has("mode")&&!row.has("state")&&!row.has("startAttempted")&&!row.has("receipt")&&
            row.optString("id").let(p.sha::matches)&&row.optString("family").let(p.sha::matches)&&
            p.same(row.optJSONObject("libraryBinding")?:JSONObject(),binding.json())

    private fun root(c:Context)=File(c.noBackupFilesDir,"nexus-library-prepared-training").also{
        require(it.canonicalFile==it&&(!it.exists()||it.isDirectory))
    }
    private fun file(c:Context,id:String):AtomicFile{
        require(p.sha.matches(id))
        return AtomicFile(File(root(c),id+".json"))
    }

    @Synchronized fun read(c:Context,id:String):JSONObject?{
        val record=file(c,id)
        return try{
            record.openRead().use{
                require(it.channel.size() in 1..maximum)
                JSONObject(it.readBytes().toString(Charsets.UTF_8)).also{row->require(row.getString("id")==id)}
            }
        }catch(e:FileNotFoundException){if(record.baseFile.exists())throw e else null}
    }
    @Synchronized private fun retain(c:Context,row:JSONObject,signal:CancellationSignal){
        val id=row.getString("id")
        read(c,id)?.let{previous->
            require(p.same(previous,row)){"This preparation already pins another exact setup"}
            return
        }
        val payload=p.utf8(row.toString()).also{require(it.size.toLong()<=maximum)}
        val directory=root(c)
        signal.throwIfCanceled()
        require(directory.isDirectory||directory.mkdirs()||directory.isDirectory)
        val target=file(c,id)
        val out=target.startWrite()
        try{
            out.write(payload)
            signal.throwIfCanceled()
            target.finishWrite(out)
        }catch(e:Throwable){target.failWrite(out);throw e}
    }

    private fun current(c:Context,account:String):Pair<NexusCorpusConsent.Scope,NexusLibraryInventory.PreparedObservation>{
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val source=checkNotNull(NexusLibraryNativeTraining.exactSource(account,NexusCorpusConsent.scopes(c,owner))){
            "This exact TeraBox account is not available"
        }
        val catalogue=checkNotNull(NexusLibraryInventory.preparedObservation(c,source.id)){
            "Complete the verified Library catalogue first"
        }
        return source to catalogue
    }

    /** Recheck before dispatch; a same-name account or successor observation
     * does not inherit the approved prepared population. No cloud reads here. */
    fun requireBinding(c:Context,binding:Binding){
        val (observed,inventory)=current(c,binding.account)
        require(capture(observed,inventory)==binding){"The approved TeraBox connection or catalogue changed"}
    }

    private fun exactOpening(c:Context,row:JSONObject,binding:Binding,signal:CancellationSignal):NexusNativeAcquisitionJobs.Opening{
        val family=row.getString("family")
        require(matches(row,binding,NexusNativeAcquisitionJobs.hasTrainingHistory(c,family))){
            "This setup was superseded or belongs to a different Library"
        }
        val opening=NexusNativeAcquisitionJobs.opening(c,row,signal)
        val g=opening.grant
        require(NexusNativeWorkingSource.pin(c,opening.file,g.namespace,g.revision)==
            row.optString("workingSourcePin").takeIf{it.isNotBlank()})
        require(opening.creator==null&&g.namespace==row.getString("namespace")&&g.revision==row.getString("revision")&&
            g.job==row.getString("job")&&g.request.getString("namespace")==row.getString("targetNamespace")&&
            g.request.getString("derivative")==row.getString("targetDerivative")&&
            family==NexusAcquisitionReceipts.identity(g.namespace,g.revision,g.job,opening.file.name)&&
            row.getString("id")==p.digest(family+":acquisition"))
        require(NexusAcquisitionReceipts.retained(c,opening.file,g,opening.dependencies)==null){
            "An existing or interrupted native run must be recovered in Jobs"
        }
        return opening
    }

    fun save(c:Context,f:File,g:NexusNativeAcquisition.Grant,grantUri:Uri,key:Uri,dependencies:List<Uri>,
             reviewed:NexusNativeRosterReview.Review,signal:CancellationSignal,materialization:Materialization?=null){
        signal.throwIfCanceled()
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val construction=g.bindings.keys().asSequence().map{name->
            signal.throwIfCanceled()
            checkNotNull(NexusNativePreparation.read(c,g.bindings.getJSONObject(name).getString("jobId"))).getString("collection")
        }.toSet().singleOrNull()?:error("The preparation must use one exact TeraBox catalogue")
        val source=checkNotNull(NexusCorpusConsent.scopes(c,owner).singleOrNull{it.id==construction}){
            "The original TeraBox connection for this preparation is unavailable"
        }
        val (now,catalogue)=current(c,source.account)
        require(now==source)
        val binding=capture(source,catalogue)
        val family=NexusAcquisitionReceipts.identity(g.namespace,g.revision,g.job,f.name)
        val row=JSONObject().put("schema",schema).put("kind","acquisition").put("id",p.digest(family+":acquisition"))
            .put("family",family).put("workingName",f.name).put("namespace",g.namespace).put("revision",g.revision).put("job",g.job)
            .put("targetNamespace",p.text(g.request,"namespace",256)).put("targetDerivative",g.request.getString("derivative"))
            .put("grantUri",grantUri.toString()).put("grantPin",NexusNativeAcquisitionJobs.grantPin(g)).put("keyUri",key.toString())
            .put("dependencies",JSONArray(dependencies.map(Uri::toString))).put("roster",reviewed.pin)
            .put("libraryBinding",binding.json())
        require(row.getString("targetDerivative").matches(Regex("[EK][0-9]{2}"))&&row.getString("targetDerivative")!="K07")
        require(dependencies.size<=256&&dependencies.distinct().size==dependencies.size)
        require(!NexusNativeAcquisitionJobs.hasTrainingHistory(c,family))
        require(NexusNativeMigration.retainedBaseline(c,g.sourceProfile,g.namespace,g.revision,g.trust,signal)==f.canonicalFile){
            "Choose the exact independently authorized working file"
        }
        NexusNativeWorkingSource.pin(c,f,g.namespace,g.revision)?.let{row.put("workingSourcePin",it)}
        // Existing explicitly selected SAF read leases only. No signing key
        // bytes, new grants, native edits, optimizers or workers are used here.
        (listOf(grantUri,key)+dependencies+listOfNotNull(materialization?.grantUri,materialization?.keyUri)).distinct().forEach{signal.throwIfCanceled();NexusRetainedRead.retain(c,it)}
        materialization?.let{it.open(c,g,signal);row.put("materialization",it.json())}
        val opening=exactOpening(c,row,binding,signal)
        val count=NexusNativeAcquisition.libraryFrontiers(c,opening.grant,source,catalogue,signal)
        reviewed.requireSame(NexusNativeAcquisition.reviewRoster(c,opening.grant,signal))
        require(count==reviewed.construction)
        requireBinding(c,binding)
        require(!NexusNativeAcquisitionJobs.hasTrainingHistory(c,family))
        retain(c,row,signal)
    }

    private fun choice(c:Context,row:JSONObject,source:NexusCorpusConsent.Scope,
                       catalogue:NexusLibraryInventory.PreparedObservation,signal:CancellationSignal):Choice{
        val binding=capture(source,catalogue)
        val g=exactOpening(c,row,binding,signal).grant
        // The acquired target approval is checked at its own staging
        // boundary, not as a prerequisite to independent numerical learning.
        row.optJSONObject("materialization")?.let{Materialization.read(it)}
        val count=NexusNativeAcquisition.libraryFrontiers(c,g,source,catalogue,signal)
        val roster=NexusNativeAcquisition.reviewRoster(c,g,signal)
        require(roster.pin==row.getString("roster")&&roster.grantPin==row.getString("grantPin")&&roster.construction==count){
            "The exact approved training populations changed"
        }
        return Choice(row.getString("id"),p.digest(row),row.getString("targetNamespace"),
            row.getString("targetDerivative"),count,roster,binding)
    }

    data class Available(val ready:List<Choice> = emptyList(),val needsReview:Boolean=false)
    fun choices(c:Context,source:NexusCorpusConsent.Scope,catalogue:NexusLibraryInventory.PreparedObservation,
                signal:CancellationSignal,profile:String?=null):Available{
        require(profile==null||NexusExecutableTraining.supports(profile))
        val binding=capture(source,catalogue)
        var needsReview=false
        val rows=root(c).listFiles().orEmpty().asSequence()
            .map{it.name.removeSuffix(".bak").removeSuffix(".new").removeSuffix(".json")}.filter(p.sha::matches)
            .distinct().mapNotNull{id->
                signal.throwIfCanceled()
                var sameAccountDraft=false
                try{
                    val row=read(c,id)?:return@mapNotNull null
                    if(!NexusExecutableTraining.matches(profile,row.optString("targetDerivative")))return@mapNotNull null
                    val original=Binding.read(row.getJSONObject("libraryBinding"))
                    if(original.account!=binding.account||
                        !matches(row,original,NexusNativeAcquisitionJobs.hasTrainingHistory(c,row.getString("family"))))
                        return@mapNotNull null
                    sameAccountDraft=true
                    choice(c,row,source,catalogue,signal)
                }catch(e:OperationCanceledException){throw e}
                catch(_:Exception){signal.throwIfCanceled();needsReview=needsReview||sameAccountDraft;null}
            }.toList().sortedWith(compareBy({it.name},{it.derivative},{it.id}))
        return Available(rows,needsReview)
    }

    fun dispatch(c:Context,shown:Choice,signal:CancellationSignal):String{
        val row=checkNotNull(read(c,shown.id)){"The exact saved setup is no longer available"}
        val (source,catalogue)=current(c,shown.binding.account)
        require(choice(c,row,source,catalogue,signal)==shown){"The prepared training changed; review it again"}
        val o=exactOpening(c,row,shown.binding,signal)
        require(NexusNativeMigration.retainedBaseline(c,o.grant.sourceProfile,o.grant.namespace,o.grant.revision,o.grant.trust,signal)==o.file)
        return NexusNativeAcquisitionJobs.enqueue(c,o.file,o.grant,Uri.parse(row.getString("grantUri")),o.key,o.dependencies,
            startInBackground=true,reviewed=shown.roster,signal=signal,preparedLibrary=shown)
    }
}
