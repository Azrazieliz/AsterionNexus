package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.SystemClock
import android.util.AtomicFile
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Durable host scheduling of the existing signed E09 journals. Records hold
 * document references and exact public grant pins, never signing key bytes or
 * an alternate learning state. Every activation inspects the actual journal
 * before another advance. Publication is deliberately a separate owner action. */
internal object NexusNativeAcquisitionJobs {
    private val P=NexusCorpusProtocol
    private val ids=Regex("[0-9a-f]{64}")
    private val signals=ConcurrentHashMap<String,CancellationSignal>()
    private val activeStates=setOf("queued","running","waiting")
    fun changes(c:Context):Uri=Uri.parse("content://"+c.packageName+".download-events/native-continuation")
    private fun root(c:Context)=File(c.noBackupFilesDir,"nexus-native-continuations").also{
        check(it.isDirectory||it.mkdirs()||it.isDirectory)
    }
    private fun file(c:Context,id:String):AtomicFile{
        require(ids.matches(id));return AtomicFile(File(root(c),id+".json"))
    }
    @Synchronized fun read(c:Context,id:String):JSONObject?{
        val source=file(c,id)
        return try{source.openRead().use{input->
            val extent=input.channel.size();require(NexusJournalWire.admitLocal(extent,12)){"Invalid native continuation record extent"}
            NexusJournalWire.decode(input.readBytes(),NexusJournalWire.residentLimit(8))
        }}catch(e:java.io.FileNotFoundException){if(source.baseFile.exists())throw e else null}
    }
    private fun write(c:Context,record:JSONObject){
        val text=record.toString();val extent=NexusJournalWire.utf8Extent(text)
        val target=file(c,record.getString("id"));val out=target.startWrite()
        try{
            val stream=NexusJournalWire.Pending(out,extent,{NexusPhoneBudget.spendable(root(c))}){}
            val writer=java.io.OutputStreamWriter(stream,Charsets.UTF_8)
            writer.write(text);writer.flush();stream.finish();target.finishWrite(out)
        }catch(e:Throwable){target.failWrite(out);throw e}
        runCatching{c.contentResolver.notifyChange(changes(c),null)}
    }
    private fun rows(c:Context,display:Boolean):Sequence<JSONObject> {
        val directory=root(c).listFiles()
        if(display)check(directory!=null){"Could not read retained operations"}
        return directory.orEmpty().asSequence()
        .map{it.name.removeSuffix(".bak").removeSuffix(".new").removeSuffix(".json")}
        .filter{ids.matches(it)}.distinct().mapNotNull{id->
            if(display&&Thread.currentThread().isInterrupted)throw InterruptedException()
            try{read(c,id)?.also{row->
                if(display){
                    // A broken host record must never paint controls bound to
                    // a different file's ID. Leave the journal untouched.
                    require(row.opt("id")==id&&row.opt("state") is String&&
                        row.opt("namespace") is String&&row.opt("kind") is String&&
                        row.opt("family") is String){"Retained job identity or status unavailable"}
                    if(row.optString("kind")=="collection")require(ids.matches(row.optString("parentResearchId"))){
                        "Retained research reference unavailable"
                    }
                }
            }}catch(e:Exception){
                // One damaged host record must not hide independent jobs or
                // acquire enough authority to replace its signed native state.
                JSONObject().put("id",id).put("family",id).put("kind","Retained job").put("namespace","Unavailable")
                    .put("state","blocked").put("unreadable",true).put("error",e.message?:"Host record unavailable; original bytes retained")
            }
        }
    }
    @Synchronized fun records(c:Context):List<JSONObject> = rows(c,false).toList().sortedByDescending{it.optLong("updated")}
    @Synchronized fun displayRecords(c:Context):List<JSONObject> = rows(c,true).toList().sortedByDescending{it.optLong("updated")}
    // Each AtomicFile read holds its normal lock. Do not retain that lock
    // while selecting labels or checking a research summary for Home.
    fun homeWork(c:Context)=NexusNativeJobPresentation.shelf(rows(c,true))

    /** Includes every admitted resource and authority field; changing a public
     * document after authorization never retargets a retained continuation. */
    internal fun grantPin(g:NexusNativeAcquisition.Grant):String=P.digest(JSONObject()
        .put("namespace",g.namespace).put("revision",g.revision).put("job",g.job)
        .put("trust",g.trust.trust).put("resources",g.trust.resources)
        .put("maximumStoreBytes",g.trust.maximumStoreBytes)
        .put("maximumScratchStorageBytes",g.trust.maximumScratchStorageBytes)
        .put("maximumScratchWriteBytes",g.trust.maximumScratchWriteBytes)
        .put("accelerationQualifications",g.trust.accelerationQualifications?:JSONObject.NULL)
        .put("configuration",g.configuration).put("bindings",g.bindings)
        .put("evaluationBindings",g.evaluationBindings).put("request",g.request)
        .put("pageSize",g.pageSize).put("chunkBytes",g.chunkBytes).put("cacheBytes",g.cacheBytes)
        .put("readWork",g.readWork).put("originals",g.originals).also{if(g.sourceProfile!="E09")it.put("sourceProfile",g.sourceProfile)})
    private fun references(j:JSONObject,includeMaterialization:Boolean=true):List<Uri> = buildList{
        for(key in listOf("grantUri","keyUri","creatorGrantUri","creatorKeyUri","reviewerUri","researchHostKeyUri","researchCalibrationUri","receiverUri","collectionAuthorityUri"))
            if(j.has(key))add(Uri.parse(j.getString(key)))
        val rows=j.getJSONArray("dependencies")
        for(i in 0 until rows.length())add(Uri.parse(rows.getString(i)))
        if(includeMaterialization)j.optJSONObject("materialization")?.let{
            val selection=NexusLibraryPreparedTraining.Materialization.read(it);add(selection.grantUri);add(selection.keyUri)
        }
    }.distinct()
    private fun retain(c:Context,uri:Uri){
        NexusRetainedRead.retain(c,uri)
    }
    private fun requirePermissions(c:Context,j:JSONObject){
        require(references(j,includeMaterialization=false).all{NexusRetainedRead.has(c,it)}){"A retained document permission was revoked; restore it before resuming"}
    }
    data class AccessRepair(val id:String,val generation:Long,val missing:List<Uri>)
    fun accessRepair(c:Context,id:String):AccessRepair{
        val j=read(c,id)?:error("Retained job unavailable")
        require(j.optString("state") in setOf("paused","blocked","waiting")){"Pause the job before restoring its document access"}
        return AccessRepair(id,j.getLong("generation"),references(j).filterNot{NexusRetainedRead.has(c,it)})
    }
    /** Restore only existing references. Never change the retained URI,
     * public grant pin, signing selection, job generation or native state. */
    fun repairAccess(c:Context,id:String,generation:Long,selected:List<Uri>,treeSelection:Boolean):AccessRepair{
        val request=accessRepair(c,id)
        require(request.generation==generation){"Job changed; inspect its current access requirements"}
        require(selected.isNotEmpty()&&selected.size<=260)
        require(selected.all{uri->request.missing.any{required->NexusRetainedRead.repairMatches(required,uri,treeSelection)}}){
            "Select only the exact missing original documents or their recorded folder. No replacement is permitted."
        }
        selected.distinct().forEach{NexusRetainedRead.retain(c,it)}
        return accessRepair(c,id)
    }
    private fun workingFile(c:Context,j:JSONObject):File{
        val root=File(c.filesDir,"asterion-documents").canonicalFile
        val f=File(root,j.getString("workingName")).canonicalFile
        require(f.parentFile==root&&f.isFile&&f.name==j.getString("workingName")){"The exact private working native file is unavailable"}
        if(j.has("workingSourcePin"))require(NexusNativeWorkingSource.pin(c,f,j.getString("namespace"),j.getString("revision"))==j.getString("workingSourcePin")){
            "Retained working URI admission changed or is unavailable"
        }
        return f
    }
    internal fun workerName(id:String,generation:Long)="nexus-native-continuation:$id:$generation"
    private fun schedule(c:Context,j:JSONObject,replaceWaiting:Boolean=false){
        val constraints=Constraints.Builder().setRequiresStorageNotLow(true).setRequiresBatteryNotLow(true)
        if(j.has("localLab")&&j.optString("mode")!="cancel"){
            val opening=NexusSelfTraining.workerOpening(c,j.getString("targetDerivative"),j.getString("localLab"))?:run{pause(c,j.getString("id"));return}
            constraints.setRequiresCharging(opening.automatic).setRequiresDeviceIdle(opening.automatic)
        }
        val request=OneTimeWorkRequestBuilder<NexusNativeAcquisitionWorker>()
            .setInputData(workDataOf("id" to j.getString("id"),"generation" to j.getLong("generation")))
            .setConstraints(constraints.build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build()
        // Every caller is on an IO or recovery thread. Await the actual
        // WorkManager enqueue transaction; a thrown or interrupted enqueue
        // does not erase the already durable exact host record.
        WorkManager.getInstance(c).enqueueUniqueWork(workerName(j.getString("id"),j.getLong("generation")),
            if(replaceWaiting)ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,request).result.get(30,TimeUnit.SECONDS)
    }
    /** Screen-off or completion of a foreground Create may wake the same
     * exact waiting optimizer generation without changing its authorization.
     * Never replace an active worker or revive an owner-paused operation. */
    @Synchronized fun wakeYieldedLearning(c:Context){
        for(j in records(c)){
            if(j.optString("kind")!="acquisition"||j.optString("state")!="waiting"||j.optString("mode")=="cancel"||
                j.optString("error") !in setOf(NexusBackgroundLearningDemand.INTERACTIVE,NexusBackgroundLearningDemand.PRODUCTION))continue
            val key=workerName(j.getString("id"),j.getLong("generation"))
            if(!signals.containsKey(key))schedule(c,j,replaceWaiting=true)
        }
    }
    internal fun recoverable(j:JSONObject):Boolean= !j.optBoolean("unreadable")&&
        ids.matches(j.optString("id"))&&ids.matches(j.optString("family"))&&j.optLong("generation",0L)>0L&&
        (j.optString("mode") in setOf("start","advance","cancel")||
            j.optString("kind")=="collection"&&j.optString("mode")=="retain")&&j.optString("state") in activeStates

    /** Repair the AtomicFile-to-WorkManager transaction gap on main-process
     * restart or explicit owner recovery. KEEP preserves any still-enqueued
     * activation. Never change a generation, revive paused/terminal jobs, or
     * bypass the worker's live authority and signed-journal inspection. */
    @Synchronized fun recover(c:Context):List<String>{
        val retained=records(c)
        val active=retained.filter(::recoverable).filter{j->
            if(j.has("localLab")&&j.optString("mode")!="cancel"&&!NexusSelfTraining.localChildAllowed(c,j.getString("targetDerivative"),j.getString("localLab"))){pause(c,j.getString("id"));false}else true
        }
        val failures=ArrayList<String>()
        for(j in active){
            val id=j.getString("id")
            if(active.count{it.getString("family")==j.getString("family")}>1){
                failures.add("$id: conflicting retained active continuations; pause one before recovery")
                continue
            }
            try{schedule(c,j)}catch(e:InterruptedException){
                Thread.currentThread().interrupt()
                failures.add("$id: scheduling recovery interrupted")
                break
            }catch(e:Exception){failures.add("$id: "+(e.message?:"WorkManager scheduling unavailable"))}
        }
        return failures
    }
    /** An explicit Stop remains history, even if dispatch never began.
     * Ordinary prepared work cannot replace or restart either family strand. */
    @Synchronized fun hasTrainingHistory(c:Context,family:String):Boolean{
        require(P.sha.matches(family))
        return listOf("acquisition","creator").any{read(c,P.digest(family+":"+it))!=null}
    }
    @Synchronized fun enqueue(c:Context,f:File,g:NexusNativeAcquisition.Grant,grantUri:Uri,key:Uri,dependencies:List<Uri>,
                              creatorGrantUri:Uri?=null,creator:NexusNativeCreator.Selection?=null,startInBackground:Boolean=false,
                              reviewed:NexusNativeRosterReview.Review,signal:CancellationSignal,
                              preparedLibrary:NexusLibraryPreparedTraining.Choice?=null,
                              localMaterialization:NexusLibraryPreparedTraining.Materialization?=null,localLab:String?=null):String{
        signal.throwIfCanceled()
        require((creatorGrantUri==null)==(creator==null))
        require((localMaterialization==null)==(localLab==null))
        if(localLab!=null){
            require(P.uuid.matches(localLab)&&preparedLibrary==null&&creator==null&&startInBackground&&g.sourceProfile in setOf("E01","E02","E03","E04","E05")&&
                NexusSelfTraining.localChildAllowed(c,g.sourceProfile,localLab))
            require(grantUri.authority==c.packageName+".artwork-training"&&grantUri.pathSegments.size==2)
            val setup=NexusArtworkTrainingSetup.stored(c,grantUri.pathSegments.first())
            val identity=setup.getJSONObject("identity")
            require(identity.optString("trainingSource")=="local-self-laboratory"&&identity.optString("lab")==localLab)
            if(g.sourceProfile in setOf("E01","E02"))require(identity.optString("neutralVisualCorpus")==NexusNeutralVisualDataset.SHA)
            if(g.sourceProfile=="E05")require(identity.optString("neutralSoundCorpus")==NexusNeutralSoundDataset.SHA)
            checkNotNull(localMaterialization).publicGrant(c,g,signal)
        }
        require(dependencies.size<=256&&dependencies.distinct().size==dependencies.size)
        NexusNativeAcquisition.requireLiveGrant(g)
        require(g.evaluationBindings.length()>0){"Independent development and sealed populations are required"}
        val family=NexusAcquisitionReceipts.identity(g.namespace,g.revision,g.job,f.name)
        val kind=if(creator==null)"acquisition" else "creator"
        val id=P.digest(family+":"+kind)
        val previous=read(c,id)
        fun requirePrepared(){
            if(preparedLibrary==null)return
            require(startInBackground&&creator==null&&id==preparedLibrary.id&&reviewed==preparedLibrary.roster&&
                !hasTrainingHistory(c,family)&&NexusAcquisitionReceipts.retained(c,f,g,dependencies)==null){
                "Only a never-started prepared training can start here. Existing runs remain in Jobs."
            }
            val saved=checkNotNull(NexusLibraryPreparedTraining.read(c,id))
            require(P.digest(saved)==preparedLibrary.identity&&
                NexusNativeWorkingSource.pin(c,f,g.namespace,g.revision)==saved.optString("workingSourcePin").takeIf{it.isNotBlank()})
            NexusLibraryPreparedTraining.requireBinding(c,preparedLibrary.binding)
            signal.throwIfCanceled()
        }
        requirePrepared()
        require(records(c).none{it.getString("family")==family&&it.getString("id")!=id&&
            it.getString("state") in setOf("queued","running","waiting")}){"Pause the other continuation for this exact native job first"}
        require(previous==null||previous.optString("mode")=="advance"||previous.optString("state")=="withdrawn"){
            "Recover the exact retained start or cancellation instead of replacing its request"
        }
        require(previous==null||previous.optString("state") !in activeStates){"This exact native continuation is already scheduled; recover its activation instead"}
        val selected=NexusNativeAcquisition.parse(NexusNativeMigration.readText(c,grantUri,signal))
        require(grantPin(selected)==grantPin(g)&&grantPin(g)==reviewed.grantPin){"The selected acquisition grant changed after authorization"}
        reviewed.requireSame(NexusNativeAcquisition.reviewRoster(c,selected,signal))
        val retained=NexusAcquisitionReceipts.retained(c,f,g,dependencies)
        val exactStart=retained?.optBoolean("exactNativeStartConfirmed")==true
        require((startInBackground&&creator==null)||exactStart){"Start the exact signed native acquisition before scheduling continuation"}
        val mode=if(startInBackground&&(creator!=null||!exactStart))"start" else "advance"
        val j=JSONObject().put("id",id).put("family",family).put("kind",kind)
            .put("workingName",f.name).put("namespace",g.namespace).put("revision",g.revision).put("job",g.job).also{if(g.sourceProfile!="E09")it.put("sourceProfile",g.sourceProfile)}
            .put("targetNamespace",creator?.grant?.namespace?:g.request.getString("namespace"))
            .put("targetDerivative",creator?.grant?.profile?:g.request.getString("derivative"))
            .put("evidenceSummary",reviewed.summary()).put("reviewedRosterPin",reviewed.pin)
            .put("grantUri",grantUri.toString()).put("grantPin",grantPin(g)).put("keyUri",key.toString())
            .put("dependencies",JSONArray(dependencies.map{it.toString()}))
            .put("generation",Math.addExact(previous?.optLong("generation",0L)?:0L,1L))
            .put("mode",mode).put("startAttempted",false).put("state","queued").put("updated",System.currentTimeMillis())
        NexusNativeWorkingSource.pin(c,f,g.namespace,g.revision)?.let{j.put("workingSourcePin",it)}
        preparedLibrary?.let{
            j.put("preparedLibrary",it.binding.json())
            val saved=checkNotNull(NexusLibraryPreparedTraining.read(c,id))
            require(P.digest(saved)==it.identity)
            saved.optJSONObject("materialization")?.let{target->
                require(NexusLibraryPreparedTraining.supportsPrivateMaterialization(g.request.getString("derivative"),g.request.getString("mode"))&&creator==null)
                NexusLibraryPreparedTraining.Materialization.read(target)
                j.put("materialization",target)
            }
        }
        if(localMaterialization!=null)j.put("materialization",localMaterialization.json()).put("localLab",localLab)
        if(mode!="start"&&previous?.optString("grantPin")==j.optString("grantPin"))
            previous?.optJSONObject("materialization")?.let{j.put("materialization",it)}
        if(previous?.has("workingSourcePin")==true)require(j.optString("workingSourcePin")==previous.getString("workingSourcePin")){
            "Cannot replace the previous continuation's bound original"
        }
        workingFile(c,j)
        if(creator!=null){
            val parsed=NexusNativeCreator.parse(NexusNativeMigration.readText(c,checkNotNull(creatorGrantUri),signal),g)
            require(P.same(parsed.raw,creator.grant.raw)){"The selected Creator grant changed after authorization"}
            j.put("creatorGrantUri",creatorGrantUri.toString()).put("creatorGrantPin",P.digest(parsed.raw))
                .put("creatorKeyUri",creator.targetKey.toString()).put("reviewerUri",creator.reviewerFile.toString())
        }
        references(j,includeMaterialization=false).forEach{retain(c,it)}
        if(mode!="start"&&previous?.optString("grantPin")==j.optString("grantPin")&&
            previous?.optString("creatorGrantPin")==j.optString("creatorGrantPin")){
            previous?.optJSONObject("receipt")?.let{j.put("receipt",it)}
        }
        signal.throwIfCanceled()
        NexusNativeAcquisition.requireLiveGrant(g)
        requirePrepared()
        write(c,j)
        previous?.let{cancelActivation(c,it)}
        schedule(c,j);return id
    }
    /** Research uses the same durable record, generation and WorkManager
     * activation as acquisition/Creator. The run identity is generated before
     * dispatch, and its exact objective survives process death. No research
     * findings, owner decisions or signing secrets are invented here. */
    @Synchronized fun enqueueResearch(c:Context,file:File,g:NexusNativeResearch.Grant,grantUri:Uri,
        packageKey:Uri,hostKey:Uri,dependencies:List<Uri>,calibrationUri:Uri?,calibration:JSONArray?,
        objective:NexusNativeResearchContinuation.Objective,rosterWatch:String?=null):String{
        require((calibrationUri==null)==(calibration==null))
        require(dependencies.size<=256&&dependencies.distinct().size==dependencies.size)
        val signal=CancellationSignal()
        val actual=NexusNativeResearch.parse(NexusNativeMigration.readText(c,grantUri,signal))
        require(actual.identity==g.identity){"Selected research grant changed"}
        if(objective.usesCharacterSubject){
            require(NexusNativeResearchContinuation.characterWebOnly(actual.sources.isEmpty(),actual.research)){
                "The Character needs a retained HTTPS-only research approval, not private Library access."
            }
        }
        val family=P.digest("research:"+g.identity)
        require(records(c).none{it.optString("family")==family&&it.optString("state") in activeStates}){
            "Pause the active investigation for this exact research opening first"
        }
        val run="research-"+java.util.UUID.randomUUID().toString()
        val id=P.digest(family+":"+run)
        val row=JSONObject().put("id",id).put("family",family).put("kind","research")
            .put("workingName",file.name).put("namespace",g.namespace).put("revision",g.revision).put("job",run)
            .put("targetNamespace",objective.reference).put("targetDerivative",if(objective.usesCharacterSubject)"Character reference research" else "Series and Character research")
            .put("researchObjective",objective.json()).put("grantUri",grantUri.toString()).put("grantPin",g.identity)
            .put("canonicalAdmissionGranted",g.research.optBoolean("canonicalAdmissionGrant"))
            .put("keyUri",packageKey.toString()).put("researchHostKeyUri",hostKey.toString())
            .put("dependencies",JSONArray(dependencies.map{it.toString()}))
            .put("generation",1L).put("mode","start").put("startAttempted",false)
            .put("state","queued").put("updated",System.currentTimeMillis())
        if(rosterWatch!=null){require(P.sha.matches(rosterWatch)&&objective.mode=="update-characters");row.put("rosterWatch",rosterWatch)}
        NexusNativeWorkingSource.pin(c,file,g.namespace,g.revision)?.let{row.put("workingSourcePin",it)}
        require(file.name==NexusNativeMigration.exactWorkingName("E09",g.revision)&&workingFile(c,row)==file.canonicalFile)
        if(calibrationUri!=null){
            val selected=JSONArray(NexusNativeMigration.readText(c,calibrationUri,signal,2*1024*1024))
            require(P.canonical(selected)==P.canonical(checkNotNull(calibration))){"Calibration rights changed"}
            row.put("researchCalibrationUri",calibrationUri.toString()).put("researchCalibrationPin",P.digest(P.canonical(selected)))
        }
        references(row).forEach{retain(c,it)}
        write(c,row);schedule(c,row);return id
    }
    data class ResearchOpening(val file:File,val grant:NexusNativeResearch.Grant,val grantUri:Uri,
        val packageKey:Uri,val hostKey:Uri,val dependencies:List<Uri>,val calibrationUri:Uri?,val calibration:JSONArray?,
        val objective:NexusNativeResearchContinuation.Objective,val run:String)
    data class ResearchSetup(val file:File,val grant:NexusNativeResearch.Grant,val grantUri:Uri,
        val packageKey:Uri,val hostKey:Uri,val dependencies:List<Uri>,val calibrationUri:Uri?,val calibration:JSONArray?)
    fun saveResearchSetup(c:Context,file:File,g:NexusNativeResearch.Grant,grantUri:Uri,
        packageKey:Uri,hostKey:Uri,dependencies:List<Uri>,calibrationUri:Uri?,calibration:JSONArray?,signal:CancellationSignal):String{
        require((calibrationUri==null)==(calibration==null)&&dependencies.size<=256&&dependencies.distinct().size==dependencies.size)
        val actual=NexusNativeResearch.parse(NexusNativeMigration.readText(c,grantUri,signal))
        require(actual.identity==g.identity&&actual.namespace==g.namespace&&actual.revision==g.revision){"Selected research grant changed"}
        val row=JSONObject().put("kind","research-setup").put("workingName",file.name).put("namespace",g.namespace)
            .put("revision",g.revision).put("grantUri",grantUri.toString()).put("grantPin",g.identity)
            .put("keyUri",packageKey.toString()).put("researchHostKeyUri",hostKey.toString())
            .put("dependencies",JSONArray(dependencies.map{it.toString()}))
        NexusNativeWorkingSource.pin(c,file,g.namespace,g.revision)?.let{row.put("workingSourcePin",it)}
        require(file.name==NexusNativeMigration.exactWorkingName("E09",g.revision)&&workingFile(c,row)==file.canonicalFile)
        if(calibrationUri!=null){
            val selected=JSONArray(NexusNativeMigration.readText(c,calibrationUri,signal,2*1024*1024))
            require(P.canonical(selected)==P.canonical(checkNotNull(calibration))){"Calibration rights changed"}
            row.put("researchCalibrationUri",calibrationUri.toString()).put("researchCalibrationPin",P.digest(P.canonical(selected)))
        }
        references(row).forEach{signal.throwIfCanceled();retain(c,it)}
        signal.throwIfCanceled()
        return NexusNativeResearchSetups.save(c,row)
    }
    private fun researchGrant(c:Context,j:JSONObject,signal:CancellationSignal):Pair<Uri,NexusNativeResearch.Grant>{
        require(j.optString("kind") in setOf("research","research-setup"))
        requirePermissions(c,j)
        val grantUri=Uri.parse(j.getString("grantUri"))
        val g=NexusNativeResearch.parse(NexusNativeMigration.readText(c,grantUri,signal))
        require(g.identity==j.getString("grantPin")&&g.namespace==j.getString("namespace")&&g.revision==j.getString("revision")){
            "The retained research authorization changed"
        }
        return grantUri to g
    }

    /** Inspect only retained approvals, never package bytes, signing keys,
     * provider data or a Library source. An unavailable or inappropriate
     * historical approval cannot become the first-Character default. */
    fun characterResearchSetups(c:Context,rows:List<JSONObject>,signal:CancellationSignal):List<JSONObject>{
        val checked=hashMapOf<Triple<String,String,String>,NexusNativeResearch.Grant>()
        val now=System.currentTimeMillis()
        return rows.filter{row->
            signal.throwIfCanceled()
            try{
                requirePermissions(c,row)
                val key=Triple(row.getString("grantUri"),row.getString("grantPin"),row.getString("revision"))
                val grant=checked[key]?:researchGrant(c,row,signal).second.also{checked[key]=it}
                val providers=grant.research.optJSONObject("webOriginalCapture")?.optJSONArray("providers")
                grant.namespace==row.getString("namespace")&&
                    NexusNativeResearchContinuation.characterWebOnly(grant.sources.isEmpty(),grant.research)&&
                    providers!=null&&(0 until providers.length()).any{
                        providers.getJSONObject(it).optLong("expiresAtEpochMs",0L)>now
                    }
            }catch(_:Exception){signal.throwIfCanceled();false}
        }
    }

    private fun researchRunIdentity(j:JSONObject,g:NexusNativeResearch.Grant):String{
        val run=j.getString("job")
        require(run.matches(Regex("research-[a-f0-9-]{36}"))&&j.getString("family")==P.digest("research:"+g.identity)&&
            j.getString("id")==P.digest(j.getString("family")+":"+run)){"Retained research identity changed"}
        return run
    }
    fun researchSetupOpening(c:Context,j:JSONObject,signal:CancellationSignal):ResearchSetup{
        val (grantUri,g)=researchGrant(c,j,signal)
        if(j.optString("kind")=="research"){
            researchRunIdentity(j,g)
            val objective=NexusNativeResearchContinuation.Objective.parse(j.getJSONObject("researchObjective"))
            if(objective.usesCharacterSubject)require(NexusNativeResearchContinuation.characterWebOnly(g.sources.isEmpty(),g.research)){
                "The exact Character research opening lacks HTTPS-only provider authority."
            }
        }
        val rows=j.getJSONArray("dependencies")
        val deps=(0 until rows.length()).map{Uri.parse(rows.getString(it))}
        require(deps.size<=256&&deps.distinct().size==deps.size)
        val calibrationUri=j.optString("researchCalibrationUri").takeIf{it.isNotBlank()}?.let(Uri::parse)
        val calibration=calibrationUri?.let{
            JSONArray(NexusNativeMigration.readText(c,it,signal,2*1024*1024)).also{selected->
                require(P.digest(P.canonical(selected))==j.getString("researchCalibrationPin")){"Retained calibration rights changed"}
            }
        }
        val file=workingFile(c,j)
        require(file.name==NexusNativeMigration.exactWorkingName("E09",g.revision))
        return ResearchSetup(file,g,grantUri,Uri.parse(j.getString("keyUri")),Uri.parse(j.getString("researchHostKeyUri")),deps,calibrationUri,calibration)
    }
    fun researchOpening(c:Context,j:JSONObject,signal:CancellationSignal):ResearchOpening{
        require(j.optString("kind")=="research")
        val setup=researchSetupOpening(c,j,signal)
        val g=setup.grant;val run=researchRunIdentity(j,g)
        val objective=NexusNativeResearchContinuation.Objective.parse(j.getJSONObject("researchObjective"))
        if(objective.usesCharacterSubject)require(NexusNativeResearchContinuation.characterWebOnly(g.sources.isEmpty(),g.research)){
            "The exact Character research opening lacks HTTPS-only provider authority."
        }
        return ResearchOpening(setup.file,g,setup.grantUri,setup.packageKey,setup.hostKey,
            setup.dependencies,setup.calibrationUri,setup.calibration,objective,run)
    }
    @Synchronized fun continueReviewedResearch(c:Context,choice:NexusNativeResearchContinuation.ReviewedRequest){
        val row=read(c,choice.id)?:error("Retained investigation unavailable")
        choice.requireCurrent(row)
        val action=choice.action
        val opening=researchOpening(c,row,CancellationSignal())
        require(opening.grant.research.optBoolean("ownerSubmissionGrant")){"Owner submission authority required"}
        if(action=="admit")NexusNativeResearch.requireCanonicalAdmissionOpening(c,opening.grant)
        require(records(c).none{it.optString("family")==row.getString("family")&&it.optString("state") in activeStates}){
            "Pause the active investigation for this exact opening first"
        }
        val old=P.copy(row)
        row.put("researchReviewedAction",action).put("researchSubmissionPin",choice.submissionPin)
            .put("mode","advance").put("state","queued").put("generation",Math.addExact(row.getLong("generation"),1L))
            .put("updated",System.currentTimeMillis()).remove("error")
        write(c,row);cancelActivation(c,old);schedule(c,row)
    }
    /** Separate owner-authorized construction policy is retained once and
     * reused for exact compatible research openings. No roster or signer is
     * manufactured by a host job. */
    @Synchronized fun enqueueCharacterCollection(c:Context,choice:NexusNativeResearchContinuation.ConstructionRequest,authorityUri:Uri):String{
        val parentId=choice.id
        val parent=checkNotNull(read(c,parentId)){"Retained research unavailable"}
        choice.requireCurrent(parent)
        val source=researchOpening(c,parent,CancellationSignal())
        val policy=NexusNativeCharacterCollection.authority(c,authorityUri,source.grant,CancellationSignal())
        val retained=records(c).filter{it.optString("kind")=="collection"&&it.optString("grantPin")==source.grant.identity&&
            it.optString("collectionAuthorityUri")==authorityUri.toString()}
        require(retained.all{it.optString("collectionAuthorityPin")==policy.pin}){"Previously retained construction authorization changed"}
        val family=parent.getString("family")
        require(records(c).none{it.optString("family")==family&&it.optString("state") in activeStates}){
            "Pause the active native work for this opening first"
        }
        // One deterministic child per admitted investigation; changed grants
        // cannot silently create duplicate construction or replace its work.
        val run="collection-"+P.digest(parentId).take(48)
        val id=P.digest(family+":"+run)
        val prior=read(c,id)
        if(prior!=null){
            require(prior.opt("parentResearchId")==parentId&&prior.opt("constructionQueuePin")==choice.queuePin){
                "Existing construction belongs to a different or unverified queue. Reopen the retained job."
            }
            require(prior.getString("collectionAuthorityPin")==policy.pin&&prior.getString("collectionAuthorityUri")==authorityUri.toString()){
                "The retained construction policy changed; preserve its original authority"
            }
            return id
        }
        val row=P.copy(parent).put("id",id).put("kind","collection").put("job",run)
            .put("parentResearchId",parentId).put("targetDerivative","Approved Character construction")
            .put("collectionAuthorityUri",authorityUri.toString()).put("collectionAuthorityPin",policy.pin)
            .put("constructionQueuePin",choice.queuePin)
            .put("generation",1L).put("mode","start").put("startAttempted",false)
            .put("state","queued").put("updated",System.currentTimeMillis())
        for(key in listOf("receipt","error","researchReviewedAction","researchSubmissionPin"))row.remove(key)
        references(row).forEach{retain(c,it)}
        write(c,row);schedule(c,row);return id
    }
    fun collectionAuthorities(c:Context,parentId:String):List<Uri>{
        val parent=checkNotNull(read(c,parentId))
        return records(c).filter{it.optString("kind")=="collection"&&it.optString("grantPin")==parent.optString("grantPin")}
            .map{Uri.parse(it.getString("collectionAuthorityUri"))}.distinct()
    }
    private fun reviewedCollection(c:Context,id:String,generation:Long,pin:String):JSONObject{
        val row=checkNotNull(read(c,id))
        require(row.getLong("generation")==generation&&NexusNativeCollectionContinuation.reviewedPage(row).pin==pin){
            "The reviewed Collection page changed; reopen its current entries."
        }
        return row
    }
    fun collectionEntryPage(c:Context,id:String,generation:Long,pin:String,first:Boolean,signal:CancellationSignal){
        val row=reviewedCollection(c,id,generation,pin)
        requirePermissions(c,row)
        val previous=NexusNativeCollectionContinuation.reviewedPage(row)
        val after=if(first){require(previous.start!=null);null}
            else checkNotNull(previous.next){"The complete approved roster has been shown."}
        fun current():Boolean = runCatching { reviewedCollection(c,id,generation,pin);true }.getOrDefault(false)
        val page=withCollection(c,row,signal,::current,{queuePin->
            require(row.getString("constructionQueuePin")==queuePin)
        }){scope,invoke->NexusNativeCollectionContinuation.readPage(scope,after,invoke)}
        synchronized(this){
            signal.throwIfCanceled()
            val current=reviewedCollection(c,id,generation,pin)
            requirePermissions(c,current)
            val receipt=current.getJSONObject("receipt")
            receipt.put("entryPage",page.raw).put("entryPageStartAfter",page.start?:JSONObject.NULL)
            signal.throwIfCanceled()
            write(c,current)
        }
    }
    @Synchronized fun retryCollectionEntry(c:Context,id:String,generation:Long,pin:String,identity:String){
        val row=reviewedCollection(c,id,generation,pin)
        require(NexusNativeCollectionContinuation.reviewedPage(row).retryable(identity)){
            "Select an actual retained incomplete native entry."
        }
        requirePermissions(c,row)
        require(records(c).none{it.optString("family")==row.getString("family")&&it.optString("state") in activeStates})
        val old=P.copy(row)
        row.put("collectionRetryIdentity",identity).put("collectionRetryAttempted",false)
            .put("generation",Math.addExact(row.getLong("generation"),1L))
            .put("state","queued").put("updated",System.currentTimeMillis()).remove("error")
        write(c,row);cancelActivation(c,old);schedule(c,row)
    }
    @Synchronized fun beginCollectionRetry(c:Context,id:String,generation:Long,identity:String):Boolean{
        val row=read(c,id)?:return false
        if(!active(row,generation))return false
        require(row.getString("collectionRetryIdentity")==identity&&!row.optBoolean("collectionRetryAttempted"))
        row.put("collectionRetryAttempted",true);write(c,row);return true
    }
    @Synchronized fun clearCollectionRetry(c:Context,id:String,generation:Long):Boolean{
        val row=read(c,id)?:return false
        if(!active(row,generation))return false
        row.remove("collectionRetryIdentity");row.remove("collectionRetryAttempted");write(c,row);return true
    }
    @Synchronized fun bindConstructionQueue(c:Context,id:String,generation:Long,pin:String):Boolean{
        val row=read(c,id)?:return false
        if(!active(row,generation))return false
        require(row.getString("kind")=="collection"&&P.sha.matches(pin))
        require(row.optString("constructionQueuePin").isBlank()||row.getString("constructionQueuePin")==pin){
            "The retained construction queue changed"
        }
        row.put("constructionQueuePin",pin);write(c,row);return true
    }
    data class ProductionOpening(val source:Uri,val grant:NexusNativeTaskOptions.Admission?,
        val namespace:String,val revision:String,val project:String?,val dependencies:List<Uri>,
        val task:String,val spec:String,val profile:String,val lazyCatalog:Boolean=false,
        val catalogSelection:Set<Pair<String,String>>?=null)
    internal fun productionFamily(namespace:String,revision:String,project:String?):String{
        val journal=NexusNativeTaskOptions.journalRelativePath(revision,project)
        return P.digest(P.canonical(JSONArray().put("production").put(namespace).put(journal)))
    }
    fun productionActive(c:Context,namespace:String,revision:String,project:String?):Boolean{
        val family=productionFamily(namespace,revision,project)
        return records(c).any{it.optString("family")==family&&it.optString("state") in activeStates}
    }
    /** The caller has drained its PackageView and inspected this actual native
     * task. Retain the immutable task specification, not a second request. */
    private val retainedProductionProfiles=setOf("K02","K03","K04","K05","K06")
    /** Use exactly the immutable, independently retained Knowledge opening.
     * This is not a new public grant or an inferred signing authority. */
    private fun ownedProductionOpening(c:Context,source:Uri,namespace:String,revision:String,profile:String):JSONObject{
        require(source.authority==c.packageName+".native-review"&&profile in retainedProductionProfiles)
        val pin=NexusPrivateReviewSource.parse(c,source)
        require(pin.kind=="knowledge"&&pin.namespace==namespace&&pin.revision==revision&&pin.profile==profile)
        return retainedProductionPin(pin,NexusKnowledgeFiles.metadata(c,pin))
    }
    internal fun retainedProductionPin(pin:NexusPrivateReviewSource.Binding,row:JSONObject):JSONObject{
        require(pin.kind=="knowledge"&&pin.profile in retainedProductionProfiles&&row.getString("profile")==pin.profile&&
            row.getString("namespace")==pin.namespace&&row.getString("revision")==pin.revision&&row.getString("sha256")==pin.sha&&
            row.getLong("bytes")==pin.bytes&&P.sha.matches(row.getString("manifestChunk")))
        require(NexusKnowledgeWorkspace.available(row)){"The exact retained Knowledge has no admitted production workspace"}
        return JSONObject().put("schema","nexus.retained-knowledge-production-opening/1")
            .put("sha256",pin.sha).put("bytes",pin.bytes).put("manifest",row.getString("manifestChunk"))
            .put("admissionDigest",P.digest(row.getJSONObject("opening")))
    }
    internal fun catalogSelection(rows:JSONArray):Set<Pair<String,String>>{
        val result=linkedSetOf<Pair<String,String>>()
        for(i in 0 until rows.length()){
            val row=rows.getJSONArray(i);require(row.length()==2)
            val namespace=row.getString(0);val revision=row.getString(1)
            require(P.uuid.matches(namespace)&&P.sha.matches(revision)&&result.add(namespace to revision)){"Invalid retained catalogue source"}
        }
        return result
    }
    internal fun catalogWire(selection:Set<Pair<String,String>>)=JSONArray(selection.sortedWith(compareBy({it.first},{it.second}))
        .map{JSONArray().put(it.first).put(it.second)})
    internal fun retainProductionRoster(previous:JSONObject,j:JSONObject){
        for(key in listOf("receiverUri","grantUri","grantPin","retainedOpening","productionProject"))
            require(P.canonical(previous.opt(key))==P.canonical(j.opt(key))){"Retained production opening changed"}
        require(previous.optString("mode")!="cancel"&&previous.optString("state")!="cancelled"){"Cancelled work cannot resume"}
        if(j.has("retainedOpening")&&previous.optBoolean("lazyCatalog")){
            j.put("dependencies",previous.getJSONArray("dependencies"))
                .put("lazyCatalog",true).put("catalogSelection",previous.getJSONArray("catalogSelection"))
        }else{
            require(previous.optBoolean("lazyCatalog")==j.optBoolean("lazyCatalog")&&
                P.canonical(previous.opt("dependencies"))==P.canonical(j.opt("dependencies"))){"Retained production source selection changed"}
        }
    }
    @Synchronized fun enqueueProduction(c:Context,source:Uri,trust:NexusNativeOpeningSettings.Saved?,
        namespace:String,revision:String,profile:String,project:String?,dependencies:List<Uri>,report:JSONObject,
        lazyCatalog:Boolean=false,exactCatalogSelection:Set<Pair<String,String>>?=null):String{
        require(trust==null||trust.durable)
        require(!lazyCatalog||trust==null)
        require(exactCatalogSelection==null||lazyCatalog)
        val state=NexusNativeProductionContinuation.state(report)
        require(state.status in setOf("queued","paused","running")){"Select an unfinished native production task"}
        val family=productionFamily(namespace,revision,project)
        val id=P.digest(family+":"+state.id+":"+state.spec)
        val previous=read(c,id)
        require(!productionActive(c,namespace,revision,project)){"Pause existing background work in this native journal first"}
        val j=JSONObject().put("id",id).put("family",family).put("kind","production")
            .put("namespace",namespace).put("revision",revision).put("targetNamespace",namespace)
            .put("targetDerivative",profile).put("receiverUri",source.toString())
            .put("productionProject",project?:JSONObject.NULL).put("job",state.id).put("taskSpec",state.spec)
            .put("dependencies",JSONArray(dependencies.map{it.toString()}))
            .put("generation",Math.addExact(previous?.optLong("generation",0L)?:0L,1L))
            .put("mode","advance").put("state","queued").put("receipt",report)
            .put("updated",System.currentTimeMillis())
        if(trust!=null){
            j.put("grantUri",trust.uri.toString()).put("grantPin",trust.digest)
        }else{
            j.put("retainedOpening",ownedProductionOpening(c,source,namespace,revision,profile))
                .put("lazyCatalog",lazyCatalog)
            if(lazyCatalog)j.put("catalogSelection",catalogWire(exactCatalogSelection?:NexusNativeOpeningSettings.catalogActive(c,source,revision,project)))
        }
        // A requeue must use the previous task's exact authority and source
        // roster. In a saved automatic catalogue, new specialist editions
        // may become available for *new* tasks; never let those retarget old.
        if(previous!=null)retainProductionRoster(previous,j)
        references(j).forEach{retain(c,it)}
        productionOpening(c,j,CancellationSignal())
        write(c,j);previous?.let{cancelActivation(c,it)};schedule(c,j);return id
    }
    fun productionOpening(c:Context,j:JSONObject,signal:CancellationSignal):ProductionOpening{
        require(j.optString("kind")=="production");requirePermissions(c,j)
        val namespace=j.getString("namespace");val revision=j.getString("revision")
        val profile=j.getString("targetDerivative")
        val project=if(j.isNull("productionProject"))null else j.getString("productionProject")
        val family=productionFamily(namespace,revision,project)
        val task=j.getString("job");val spec=j.getString("taskSpec")
        NexusNativeProductionContinuation.requireIdentity(task,spec)
        require(j.getString("family")==family&&j.getString("id")==P.digest(family+":"+task+":"+spec)){"Retained production identity changed"}
        val source=Uri.parse(j.getString("receiverUri"))
        val rows=j.getJSONArray("dependencies")
        val lazy=j.optBoolean("lazyCatalog")
        val retained=j.optJSONObject("retainedOpening")
        val grant=if(retained!=null){
            require(!j.has("grantUri")&&!j.has("grantPin")&&P.same(retained,ownedProductionOpening(c,source,namespace,revision,profile))){"Exact retained Knowledge admission changed"}
            null
        }else{
            require(!lazy&&!j.has("catalogSelection"))
            val raw=NexusNativeMigration.readText(c,Uri.parse(j.getString("grantUri")),signal,256*1024)
            require(NexusNativeOpeningSettings.digest(raw.toByteArray(Charsets.UTF_8))==j.getString("grantPin")){"Retained public trust changed"}
            NexusNativeTaskOptions.parse(raw)
        }
        if(lazy)require(NexusJournalWire.admitLocal(Math.multiplyExact(maxOf(1,rows.length()).toLong(),768L),2))
        val deps=(0 until rows.length()).map{Uri.parse(rows.getString(it))}
        require(source.scheme=="content"&&(lazy||deps.size<=256)&&deps.distinct().size==deps.size&&deps.all{it.scheme=="content"&&it!=source})
        val active=if(lazy)catalogSelection(j.getJSONArray("catalogSelection")).also{selection->
            val pins=deps.map{uri->
                signal.throwIfCanceled()
                require(uri.authority==c.packageName+".native-review")
                NexusPrivateReviewSource.parse(c,uri).let{it.namespace to it.revision}
            }.toSet()
            require(selection.all{it in pins}){"A retained active catalogue source is outside the task's original selection"}
        }else null
        return ProductionOpening(source,grant,namespace,revision,project,deps,task,spec,profile,lazy,active)
    }
    internal fun evidenceSummary(g:NexusNativeAcquisition.Grant):JSONObject{
        fun count(bindings:JSONObject):Long=bindings.keys().asSequence().fold(0L){n,name->
            Math.addExact(n,bindings.getJSONObject(name).getLong("selectionCount"))
        }
        return JSONObject().put("construction",count(g.bindings))
            .put("development",count(g.evaluationBindings.optJSONObject("development")?:JSONObject()))
            .put("sealed",count(g.evaluationBindings.optJSONObject("sealed")?:JSONObject()))
    }
    internal fun batchEligible(j:JSONObject,operation:String):Boolean=
        !j.optBoolean("unreadable")&&ids.matches(j.optString("id"))&&ids.matches(j.optString("family"))&&
            when(operation){
                "resume"->j.optString("mode") in setOf("start","advance")&&j.optString("state") in setOf("paused","blocked","waiting")
                "pause"->j.optString("state") in activeStates
                else->false
            }
    internal fun batchRoster(rows:List<JSONObject>,selected:List<String>,operation:String):List<JSONObject>{
        require(operation in setOf("resume","pause"))
        val wanted=selected.toHashSet()
        require(selected.isNotEmpty()&&wanted.size==selected.size&&selected.all{ids.matches(it)}){
            "Select distinct retained jobs"
        }
        val found=HashMap<String,JSONObject>()
        for(row in rows){
            val id=row.optString("id")
            if(id in wanted)require(found.put(id,row)==null){"Ambiguous retained job"}
        }
        val roster=selected.map{id->found[id]?:error("Selected retained job unavailable")}
        require(roster.all{batchEligible(it,operation)}){"One selected job changed state; inspect the current selection"}
        if(operation=="resume")require(roster.map{it.getString("family")}.distinct().size==roster.size){
            "Select only one continuation per exact signed job"
        }
        return roster
    }
    /** An explicit batch action over existing host records. Each activation
     * remains independently pinned, verified and bounded by the existing
     * native worker. A partial failure never relabels other jobs successful. */
    fun applyBatch(c:Context,selected:List<String>,operation:String):JSONObject{
        val roster=batchRoster(records(c),selected,operation)
        val results=JSONObject()
        for(row in roster){
            val id=row.getString("id")
            try{
                // Authorize each explicitly selected activation against its
                // exact current row. Do not retain the global monitor across
                // the entire arbitrary-size batch; unrelated jobs progress.
                synchronized(this){
                val current=read(c,id)?:error("Selected retained job unavailable")
                require(P.same(current,row)&&batchEligible(current,operation)){"Selected retained activation changed"}
                if(operation=="resume"){
                    // Verify the live public grant and retained dependencies
                    // before scheduling; the worker independently reopens it.
                    when(row.optString("kind")){
                        "research"->researchOpening(c,row,CancellationSignal())
                        "production"->productionOpening(c,row,CancellationSignal())
                        else->opening(c,row,CancellationSignal())
                    }
                    resume(c,id)
                }else pause(c,id)
                results.put(id,JSONObject().put("requested",operation).put("state",read(c,id)?.optString("state")?:"unavailable"))
                }
            }catch(e:Exception){
                if(e is InterruptedException){Thread.currentThread().interrupt();throw e}
                results.put(id,JSONObject().put("requested",operation).put("error",e.message?:"Retained activation unavailable"))
            }
        }
        return results
    }
    private fun cancelActivation(c:Context,j:JSONObject){
        val name=workerName(j.getString("id"),j.getLong("generation"))
        signals[name]?.cancel();WorkManager.getInstance(c).cancelUniqueWork(name)
    }
    @Synchronized fun pause(c:Context,id:String){
        val j=read(c,id)?:return
        if(j.getString("state") !in setOf("queued","running","waiting"))return
        val old=P.copy(j)
        j.put("generation",Math.addExact(j.getLong("generation"),1L)).put("state","paused")
            .put("updated",System.currentTimeMillis())
        write(c,j);cancelActivation(c,old)
    }
    /** The user's Library review is still the exact paused job when the
     * existing queue is resumed. Other controls keep their existing route. */
    @Synchronized fun resumeFromCloudLibrary(c:Context,review:NexusLibraryNativeTraining.Review,
                                             signal:CancellationSignal){
        val row=read(c,review.job.id)?:error("The reviewed training run is no longer available")
        NexusLibraryNativeTraining.requireCurrent(c,row,review,signal)
        signal.throwIfCanceled()
        resume(c,review.job.id)
    }

    @Synchronized fun resume(c:Context,id:String){
        val j=read(c,id)?:error("Retained native continuation unavailable")
        if(j.has("localLab")&&j.optString("mode")!="cancel"&&!NexusSelfTraining.localChildAllowed(c,j.getString("targetDerivative"),j.getString("localLab"))){pause(c,id);return}
        require(j.getString("state") in setOf("paused","blocked","waiting"))
        require(records(c).none{it.getString("family")==j.getString("family")&&it.getString("id")!=id&&
            it.getString("state") in setOf("queued","running","waiting")}){"Pause the other continuation for this exact native job first"}
        requirePermissions(c,j)
        val next=resumedRow(j,System.currentTimeMillis())
        write(c,next);cancelActivation(c,j);schedule(c,next)
    }
    /** Reopen a previously completed native collection only for its ordinary
     * published Knowledge shelf. This cannot start or advance construction. */
    @Synchronized fun retainCompletedCollection(c:Context,id:String){
        val row=read(c,id)?:error("Retained Character collection unavailable")
        val receipt=row.getJSONObject("receipt")
        require(row.getString("kind")=="collection"&&row.getString("state")=="boundary"&&
            receipt.getBoolean("approvedSubsetComplete")&&!receipt.optBoolean("publishedKnowledgeRetained"))
        require(records(c).none{it.getString("family")==row.getString("family")&&it.getString("state") in activeStates}){
            "Wait for the other operation on this exact Character collection."
        }
        requirePermissions(c,row)
        val next=P.copy(row).put("generation",Math.addExact(row.getLong("generation"),1L)).put("state","queued")
            .put("mode","retain").put("updated",System.currentTimeMillis())
        next.remove("error");write(c,next);schedule(c,next)
    }
    /** Requeue only its host activation. Retain the exact source binding,
     * job and numerical receipt even if the current Library has changed. */
    internal fun resumedRow(previous:JSONObject,now:Long):JSONObject{
        require(previous.getString("state") in setOf("paused","blocked","waiting"))
        return P.copy(previous).put("generation",Math.addExact(previous.getLong("generation"),1L))
            .put("state","queued").put("updated",now).also{it.remove("error")}
    }
    /** Stop scheduling advances immediately. Only an actual native cancel
     * receipt changes the visible state to cancelled. Expired authority can
     * therefore block cancellation without being described as a success. */
    @Synchronized fun stop(c:Context,id:String){
        val j=read(c,id)?:return
        if(j.getString("state") in setOf("cancelled","withdrawn"))return
        require(j.optString("kind")!="research"||(!j.has("researchReviewedAction")&&
            j.optJSONObject("receipt")?.has("submissionPin")!=true)){"Pause reviewed research instead; its signed owner submission cannot be silently cancelled"}
        if(j.optString("mode")=="cancel"&&j.getString("state") in activeStates)return
        require(records(c).none{it.getString("family")==j.getString("family")&&it.getString("id")!=id&&
            it.getString("state") in activeStates}){"Pause the other continuation for this exact native job before requesting cancellation"}
        val old=P.copy(j)
        if(canWithdrawStart(j)){
            j.put("generation",Math.addExact(j.getLong("generation"),1L)).put("state","withdrawn")
                .put("updated",System.currentTimeMillis()).remove("error")
            write(c,j);cancelActivation(c,old);return
        }
        j.put("generation",Math.addExact(j.getLong("generation"),1L)).put("state","queued")
            .put("mode","cancel").put("updated",System.currentTimeMillis()).remove("error")
        write(c,j);cancelActivation(c,old);schedule(c,j)
    }
    // Withdrawal means this host start request was never dispatched, not
    // that any previously existing native journal has been cancelled.
    internal fun canWithdrawStart(j:JSONObject):Boolean=j.optString("mode")=="start"&&
        j.has("startAttempted")&&!j.optBoolean("startAttempted",true)
    @Synchronized fun beginStart(c:Context,id:String,generation:Long):Boolean{
        val j=read(c,id)?:return false
        if(!active(j,generation)||j.optString("mode")!="start")return false
        j.put("startAttempted",true).put("updated",System.currentTimeMillis());write(c,j);return true
    }
    @Synchronized fun confirmStart(c:Context,id:String,generation:Long,receipt:JSONObject):Boolean{
        val j=read(c,id)?:return false
        if(!active(j,generation)||j.optString("mode")!="start"||!j.optBoolean("startAttempted"))return false
        j.put("mode","advance").put("receipt",receipt).put("updated",System.currentTimeMillis()).remove("error")
        write(c,j);return true
    }
    /** Reopen exactly the same approved queue, producer, retained authority
     * and native junction for worker operations or an owner-requested page. */
    fun <T> withCollection(c:Context,job:JSONObject,signal:CancellationSignal,current:()->Boolean,
        acceptQueue:(String)->Unit,beforeDispatch:(JSONObject)->Unit={},block:(NexusNativeCollectionContinuation.Scope,(JSONObject)->JSONObject)->T):T{
        val id=job.getString("id")
        val parentId=job.getString("parentResearchId")
        val parent=checkNotNull(read(c,parentId))
        val source=researchOpening(c,parent,signal)
        val g=source.grant
        val run=job.getString("job")
        require(run=="collection-"+NexusCorpusProtocol.digest(parentId).take(48)&&
            id==NexusCorpusProtocol.digest(parent.getString("family")+":"+run)&&
            job.getString("grantPin")==g.identity)
        val uri=Uri.parse(job.getString("collectionAuthorityUri"))
        require(NexusRetainedRead.has(c,uri)){"Restore the exact retained Character construction authority"}
        val policy=NexusNativeCharacterCollection.authority(c,uri,g,signal)
        require(policy.pin==job.getString("collectionAuthorityPin")){"Character construction authority changed"}
        val researchScope=NexusNativeResearchContinuation.Scope(source.run,g.namespace,g.revision,source.objective)
        val queue=NexusNativeResearch.open(c,source.file,g,source.packageKey,source.hostKey,source.dependencies,source.calibration,signal).use{session->
            signal.setOnCancelListener(session.runtime::cancel)
            try{
                signal.throwIfCanceled();check(current())
                val report=JSONObject(session.runtime.request(researchScope.request("inspect").toString()))
                NexusNativeCharacterCollection.queue(researchScope,report,job.optString("constructionQueuePin").takeIf{it.isNotBlank()})
            }finally{signal.setOnCancelListener(null)}
        }
        acceptQueue(queue.pin)
        val scope=NexusNativeCollectionContinuation.Scope(run,g.namespace,g.revision,queue.taxonomy,queue.count)
        return NexusNativeCharacterCollection.opening(c,source,policy,queue,signal).use{opening->
            NexusNativeResearch.open(c,source.file,g,source.packageKey,source.hostKey,source.dependencies,source.calibration,signal,opening).use{session->
                signal.setOnCancelListener(session.runtime::cancel)
                try{
                    fun request(q:JSONObject):JSONObject{
                        signal.throwIfCanceled();check(current()){"Character construction activation superseded"}
                        NexusResearchWebAuthority.requireLive(c,g)
                        beforeDispatch(q)
                        return JSONObject(session.runtime.request(q.toString())).also(scope::check)
                    }
                    block(scope,::request)
                }finally{signal.setOnCancelListener(null)}
            }
        }
    }

    /** Refresh a historical host observation after the native owner pane
     * has inspected its signed run. Do not overwrite active generations. */
    fun observeResearch(c:Context,previous:JSONObject,report:JSONObject):Boolean{
        if(!saveResearchObservation(c,previous,report))return false
        runCatching{NexusResearchReviewNotice.changed(c)}
        return true
    }
    @Synchronized private fun saveResearchObservation(c:Context,previous:JSONObject,report:JSONObject):Boolean{
        val id=previous.getString("id")
        val j=read(c,id)?:return false
        if(j.getString("kind")!="research"||j.getLong("generation")!=previous.getLong("generation")||
            j.getString("state") in activeStates)return false
        val scope=NexusNativeResearchContinuation.Scope(j.getString("job"),j.getString("namespace"),j.getString("revision"),
            NexusNativeResearchContinuation.Objective.parse(j.getJSONObject("researchObjective")))
        scope.check(report)
        val receipt=NexusNativeResearchContinuation.summary(report)
        // A misbound host summary must not prevent recovery from the actual signed run.
        if(receipt.getLong("sequence")<(NexusNativeResearchContinuation.retainedSummary(j)?.getLong("sequence")?:-1L))return false
        val phase=receipt.getString("phase")
        j.put("receipt",receipt).put("updated",System.currentTimeMillis()).put("state",when{
            phase=="cancelled"->"cancelled"
            NexusNativeResearchContinuation.continues(report)->"paused"
            else->"boundary"
        }).put("mode","advance").remove("error")
        write(c,j);return true
    }
    internal fun active(j:JSONObject?,generation:Long):Boolean=j!=null&&j.getLong("generation")==generation&&
        j.getString("state") in activeStates
    @Synchronized fun update(c:Context,id:String,generation:Long,state:String,receipt:JSONObject?=null,error:String?=null):Boolean{
        val j=read(c,id)
        if(!active(j,generation))return false
        checkNotNull(j).put("state",state).put("updated",System.currentTimeMillis())
        if(receipt!=null)j.put("receipt",receipt)
        if(error==null)j.remove("error") else j.put("error",error)
        write(c,j);return true
    }
    @Synchronized fun attach(c:Context,id:String,generation:Long,signal:CancellationSignal):Boolean{
        if(!active(read(c,id),generation))return false
        return signals.putIfAbsent(workerName(id,generation),signal)==null
    }
    fun detach(id:String,generation:Long,signal:CancellationSignal){signals.remove(workerName(id,generation),signal)}

    internal fun reusableOpening(j:JSONObject,pin:String):Boolean=
        !j.optBoolean("unreadable")&&j.optString("kind")=="acquisition"&&
            j.optString("grantPin")==pin&&j.optString("mode")!="cancel"&&
            j.optString("state") !in setOf("cancelled","withdrawn")
    /** Reuse exactly the same explicitly selected owner configuration, not
     * an inferred signer, another target's evidence or newly granted rights.
     * A native start still requires explicit confirmation and live authority. */
    fun retainedOpening(c:Context,g:NexusNativeAcquisition.Grant,signal:CancellationSignal):Opening?{
        val pin=grantPin(g)
        val opened=ArrayList<Opening>()
        for(row in records(c).filter{reusableOpening(it,pin)}){
            signal.throwIfCanceled()
            try{opened.add(opening(c,row,signal,requireLive=false))}
            catch(e:android.os.OperationCanceledException){throw e}
            catch(e:Exception){signal.throwIfCanceled()}
        }
        // Do not guess between different retained signing/dependency choices.
        return opened.distinctBy{Triple(it.file.canonicalPath,it.key.toString(),it.dependencies.map{uri->uri.toString()})}.singleOrNull()
    }
    data class Opening(val file:File,val grant:NexusNativeAcquisition.Grant,val key:Uri,val dependencies:List<Uri>,
                       val creator:NexusNativeCreator.Selection?)
    /** Reopen just the pinned plan to locate existing progress even when a
     * separate key/read lease or reviewer has expired. No activation here. */
    fun retainedAcquisitionGrant(c:Context,j:JSONObject,signal:CancellationSignal):NexusNativeAcquisition.Grant{
        require(j.optString("kind") in setOf("acquisition","creator")){"Wrong retained native operation"}
        val uri=Uri.parse(j.getString("grantUri"))
        require(NexusRetainedRead.has(c,uri)){"The saved acquisition approval is unavailable"}
        val g=NexusNativeAcquisition.parse(NexusNativeMigration.readText(c,uri,signal))
        require(grantPin(g)==j.getString("grantPin")){"The retained public acquisition grant changed; no new authority was inferred"}
        return g
    }
    fun opening(c:Context,j:JSONObject,signal:CancellationSignal,requireLive:Boolean=true):Opening{
        requirePermissions(c,j)
        val g=retainedAcquisitionGrant(c,j,signal)
        if(requireLive)NexusNativeAcquisition.requireLiveGrant(g)
        val rows=j.getJSONArray("dependencies")
        val dependencies=(0 until rows.length()).map{Uri.parse(rows.getString(it))}
        val creator=if(j.getString("kind")!="creator")null else{
            val grant=NexusNativeCreator.parse(NexusNativeMigration.readText(c,Uri.parse(j.getString("creatorGrantUri")),signal),g)
            require(P.digest(grant.raw)==j.getString("creatorGrantPin")){"The frozen Creator grant changed"}
            NexusNativeCreator.Selection(grant,Uri.parse(j.getString("creatorKeyUri")),Uri.parse(j.getString("reviewerUri")))
        }
        return Opening(workingFile(c,j),g,Uri.parse(j.getString("keyUri")),dependencies,creator)
    }
}

/** Bounded continuations, rather than a screen coroutine or periodic training
 * watchdog. WorkManager retains each exact activation across process death. */
class NexusNativeAcquisitionWorker(context:Context,parameters:WorkerParameters):Worker(context,parameters){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext
        val id=inputData.getString("id")?:return Result.failure()
        val generation=inputData.getLong("generation",0L)
        if(!NexusNativeAcquisitionJobs.attach(c,id,generation,signal))return Result.success()
        val timer=Executors.newSingleThreadScheduledExecutor()
        val deadline=SystemClock.elapsedRealtime()+4*60*1000L
        fun current():Boolean{
            val row=NexusNativeAcquisitionJobs.read(c,id)?:return false
            if(!NexusNativeAcquisitionJobs.active(row,generation)||isStopped)return false
            if(row.has("localLab")&&row.optString("mode")!="cancel"&&!NexusSelfTraining.localChildAllowed(c,row.getString("targetDerivative"),row.getString("localLab"))){
                NexusNativeAcquisitionJobs.pause(c,id);return false
            }
            if(row.has("localLab")&&row.optString("mode")!="cancel"&&row.optString("targetDerivative") in setOf("E01","E02")&&!NexusInitialVisualCourse.live(c,row.getString("targetDerivative"),row.getString("localLab"))){
                NexusNativeAcquisitionJobs.pause(c,id);return false
            }
            if(row.has("localLab")&&row.optString("mode")!="cancel"&&row.optString("targetDerivative")=="E05"&&!NexusInitialSoundCourse.live(c,row.getString("localLab"))){
                NexusNativeAcquisitionJobs.pause(c,id);return false
            }
            return true
        }
        var learning:NexusBackgroundLearningDemand.Watch?=null
        var localPower:java.io.Closeable?=null
        try{
            if(!NexusNativeAcquisitionJobs.update(c,id,generation,"running")||!current())return Result.success()
            val job=checkNotNull(NexusNativeAcquisitionJobs.read(c,id))
            if(job.has("localLab")&&job.optString("mode")!="cancel"){
                val parent=NexusSelfTraining.workerOpening(c,job.getString("targetDerivative"),job.getString("localLab"))?:return Result.success()
                if(parent.automatic){
                    if(!NexusInitiativePower.intensiveReady(c)){
                        NexusNativeAcquisitionJobs.update(c,id,generation,"waiting",error="Waiting for charging and device idle.");return Result.retry()
                    }
                    localPower=NexusInitiativePower.watch(c,signal)
                }
            }
            val numericLearning=job.optString("kind")=="acquisition"&&job.optString("targetDerivative") in NexusIntegratedExecutables.profiles&&job.optString("mode")!="cancel"
            // Retain the scheduling boundary between durable updates, but
            // never hard-cancel a large numeric update solely because an
            // activation's old four-minute target elapsed. OS stop, actual
            // pressure and foreground demand still interrupt cooperatively.
            if(!numericLearning)timer.schedule({signal.cancel()},250,TimeUnit.SECONDS)
            if(job.optString("kind")=="production"){
                return NexusBackgroundLearningDemand.production(c).use{complete(c,id,generation,runProduction(c,job,id,generation,deadline,::current))}
            }
            if(job.optString("kind")=="collection"){
                return complete(c,id,generation,runCollection(c,job,id,generation,deadline,::current))
            }
            if(job.optString("kind")=="research"){
                val outcome=runResearch(c,job,id,generation,deadline,::current)
                return complete(c,id,generation,outcome)
            }
            if(numericLearning){
                learning=NexusBackgroundLearningDemand.observe(c,signal);signal.throwIfCanceled()
                // Older Android policies or revoked service access may
                // prevent foreground promotion. Fall back to the existing
                // WorkManager stop signal; do not fail the signed job.
                learning?.promoteIfLong{setForegroundAsync(NexusBackgroundLearningDemand.foreground(c,id,job.getString("targetDerivative")))}
                signal.throwIfCanceled()
            }
            val opening=NexusNativeAcquisitionJobs.opening(c,job,signal)
            fun invoke(operation:String):JSONObject{
                signal.throwIfCanceled()
                check(current()){"Native continuation was paused or superseded"}
                val creator=opening.creator
                return if(creator==null)NexusNativeAcquisition.operation(c,opening.file,opening.grant,opening.key,
                    opening.dependencies,operation,signal)
                else NexusNativeAcquisition.creatorOperation(c,opening.file,opening.grant,opening.key,
                    opening.dependencies,creator,operation,signal)
            }
            // Persist dispatch intent before the first native call. An uncertain
            // start is retried only for the same pinned request; the native
            // start operation is idempotent and verifies its binding.
            if(job.getString("mode")=="start"){
                if(job.has("reviewedRosterPin")){
                    val roster=NexusNativeAcquisition.reviewRoster(c,opening.grant,signal)
                    require(roster.pin==job.getString("reviewedRosterPin")){"The reviewed native roster changed before start"}
                }
                if(job.has("preparedLibrary")){
                    NexusLibraryPreparedTraining.requireBinding(c,
                        NexusLibraryPreparedTraining.Binding.read(job.getJSONObject("preparedLibrary")))
                    if(!job.getBoolean("startAttempted"))require(
                        NexusAcquisitionReceipts.retained(c,opening.file,opening.grant,opening.dependencies)==null){
                        "A prior native attempt must be recovered without starting it again"
                    }
                }
                if(!NexusNativeAcquisitionJobs.beginStart(c,id,generation))return Result.success()
                val started=invoke("start")
                if(!NexusNativeAcquisitionJobs.confirmStart(c,id,generation,started))return Result.success()
            }
            val outcome=NexusNativeContinuation.run(opening.creator!=null,job.getString("mode")=="cancel",
                {SystemClock.elapsedRealtime()<deadline},::invoke){receipt->
                NexusNativeAcquisitionJobs.update(c,id,generation,"running",receipt)
            }
            // The owner selected the exact private target approval when
            // saving the Artwork Library setup. Stage its actual learned
            // closure only when the signed numerical acquisition ends.
            // No evaluator outcome, current edition or publication is made.
            if(opening.creator==null&&outcome.end==NexusNativeContinuation.End.BOUNDARY&&
                outcome.receipt.optString("phase")=="complete"&&job.getString("mode")!="cancel"&&job.has("materialization")){
                signal.throwIfCanceled();check(current())
                if(SystemClock.elapsedRealtime()>=deadline)
                    return complete(c,id,generation,NexusNativeContinuation.Outcome(NexusNativeContinuation.End.CONTINUE,outcome.receipt))
                val materialization=NexusLibraryPreparedTraining.Materialization.read(job.getJSONObject("materialization")).open(c,opening.grant,signal)
                val result=NexusNativeAcquisition.operation(c,opening.file,opening.grant,opening.key,opening.dependencies,
                    "candidate",signal,materialization)
                val candidate=result.getJSONObject("privateCandidate")
                require(candidate.getBoolean("signedCandidateReopened")&&!candidate.getBoolean("published")&&!candidate.getBoolean("accepted"))
                val receipt=JSONObject(outcome.receipt.toString()).put("privateCandidate",candidate).put("candidateMaterialized",true)
                val done=complete(c,id,generation,NexusNativeContinuation.Outcome(NexusNativeContinuation.End.BOUNDARY,receipt))
                if(job.optString("targetDerivative") in setOf("E01","E02")&&NexusArtworkLearning.enabled(c,job.getString("targetDerivative")))
                    runCatching{NexusArtworkLocalizerConstruction.enqueue(c,id)}
                return done
            }
            return complete(c,id,generation,outcome)
        }catch(e:Exception){
            if(!current())return Result.success()
            if(signal.isCanceled){
                NexusNativeAcquisitionJobs.update(c,id,generation,"waiting",error=learning?.reason()?:"The bounded activation ended; the next activation will inspect the signed journal before advancing.")
                return Result.retry()
            }
            val message=e.message?:"Native continuation unavailable"
            if(NexusResidentBudget.retryablePressure(e)||message.startsWith("E_PARTNER_PENDING:")||message.startsWith("E_PENDING:")||message.startsWith("E_CONFLICT: metadata store is already owned")){
                NexusNativeAcquisitionJobs.update(c,id,generation,"waiting",error=message);return Result.retry()
            }
            NexusNativeAcquisitionJobs.update(c,id,generation,"blocked",error=message)
            return Result.success()
        }finally{
            val yielded=learning?.reason();learning?.close();localPower?.close();timer.shutdownNow()
            NexusNativeAcquisitionJobs.detach(id,generation,signal)
            NexusBackgroundLearningDemand.afterDetached(c,yielded)
        }
    }
    private fun complete(c:Context,id:String,generation:Long,outcome:NexusNativeContinuation.Outcome):Result =
        when(outcome.end){
            NexusNativeContinuation.End.PAUSED->Result.success()
            NexusNativeContinuation.End.CANCELLED->{
                NexusNativeAcquisitionJobs.update(c,id,generation,"cancelled",outcome.receipt);Result.success()
            }
            NexusNativeContinuation.End.BOUNDARY->{
                val incomplete=outcome.receipt.optString("protocol")=="asterion.native-collection/1"&&outcome.receipt.optBoolean("incomplete")
                val saved=NexusNativeAcquisitionJobs.update(c,id,generation,if(incomplete)"blocked" else "boundary",outcome.receipt,
                    if(incomplete)outcome.receipt.optString("lastNativeReason","Native Character construction remains incomplete") else null)
                if(saved&&outcome.receipt.optString("protocol")=="asterion.native-research/1")
                    runCatching{NexusResearchReviewNotice.changed(c)}
                if(saved&&!incomplete&&outcome.receipt.optJSONObject("privateCandidate")?.optString("profile")=="E05"&&
                    NexusNativeAcquisitionJobs.read(c,id)?.has("localLab")!=true)
                    runCatching{NexusSoundEnsembleHeldoutTrial.enqueue(c,id)}
                if(saved&&!incomplete&&outcome.receipt.optJSONObject("privateCandidate")?.optString("profile")=="E03")
                    runCatching{NexusGeometryHeldoutTrial.enqueue(c,id)}
                if(saved&&!incomplete&&outcome.receipt.optJSONObject("privateCandidate")?.optString("profile")=="E04")
                    if(NexusNativeAcquisitionJobs.read(c,id)?.has("localLab")!=true)runCatching{NexusAnimationHeldoutTrial.enqueue(c,id)}
                if(saved&&!incomplete&&outcome.receipt.optJSONObject("privateCandidate")?.optString("profile") in setOf("E01","E02"))
                    runCatching{NexusArtworkPackedHeldoutTrial.enqueue(c,id)}
                Result.success()
            }
            NexusNativeContinuation.End.WAITING->{
                NexusNativeAcquisitionJobs.update(c,id,generation,"waiting",outcome.receipt,
                    "The native journal made no new progress; continuation is backed off.");Result.retry()
            }
            NexusNativeContinuation.End.CONTINUE->{
                NexusNativeAcquisitionJobs.update(c,id,generation,"queued",outcome.receipt);Result.retry()
            }
        }
    private fun runProduction(c:Context,job:JSONObject,id:String,generation:Long,deadline:Long,current:()->Boolean):NexusNativeContinuation.Outcome{
        val opening=NexusNativeAcquisitionJobs.productionOpening(c,job,signal)
        return NexusNativeDocumentSession.open(c,opening.source,opening.grant,opening.revision,signal,true,
            opening.dependencies,productionProject=opening.project,lazyCatalog=opening.lazyCatalog,catalogSelection=opening.catalogSelection).use{session->
            require(session.inspection.getString("namespace")==opening.namespace&&
                session.inspection.getString("profile")==opening.profile){"Retained production receiver changed"}
            signal.setOnCancelListener(session.runtime::cancel)
            try{
                fun request(operation:String):JSONObject{
                    signal.throwIfCanceled();check(current()){"Production activation superseded"}
                    return JSONObject(session.runtime.request(JSONObject().put("method","derivativeTask")
                        .put("operation",operation).put("task",opening.task).toString()))
                }
                val outcome=NexusNativeProductionContinuation.run(opening.task,opening.spec,job.getString("mode")=="cancel",
                    {SystemClock.elapsedRealtime()<deadline},::request){receipt->
                    NexusNativeAcquisitionJobs.update(c,id,generation,"running",receipt.put("authoritativeLiveState",false))
                }
                // Complete Character Creation in the same authenticated
                // journal after background continuation, not only when the
                // owner opens a completed TaskPanel. A stopped activation
                // reopens the existing result rather than rerunning E01.
                if(outcome.end==NexusNativeContinuation.End.BOUNDARY&&
                    outcome.receipt.optJSONObject("task")?.optString("status")=="completed"&&
                    opening.profile=="K02"&&opening.source.authority==c.packageName+".native-review"){
                    val pin=NexusPrivateReviewSource.parse(c,opening.source)
                    if(NexusMethodologyCharacterRetention.eligible(pin)){
                        NexusMethodologyCharacterReplay.observedExisting(c,pin,opening.project,outcome.receipt)
                        NexusMethodologyCharacterRetention.accept(c,pin,opening.project,session.runtime,request("result").toString(),signal)
                    }
                }
                outcome
            }finally{signal.setOnCancelListener(null)}
        }
    }
    private fun runCollection(c:Context,job:JSONObject,id:String,generation:Long,deadline:Long,current:()->Boolean):NexusNativeContinuation.Outcome=
        NexusNativeAcquisitionJobs.withCollection(c,job,signal,current,{pin->
            check(NexusNativeAcquisitionJobs.bindConstructionQueue(c,id,generation,pin))
        },{q->
            if(q.getString("operation")=="retry")
                check(NexusNativeAcquisitionJobs.beginCollectionRetry(c,id,generation,q.getString("identity")))
        }){scope,request->
            if(job.getString("mode")=="start"){
                if(!NexusNativeAcquisitionJobs.beginStart(c,id,generation))
                    return@withCollection NexusNativeContinuation.Outcome(NexusNativeContinuation.End.PAUSED,JSONObject())
                val started=scope.inspect(request(scope.request("start")))
                if(!NexusNativeAcquisitionJobs.confirmStart(c,id,generation,started))
                    return@withCollection NexusNativeContinuation.Outcome(NexusNativeContinuation.End.PAUSED,JSONObject())
            }
            val attempted=job.optBoolean("collectionRetryAttempted")
            val retry=job.optString("collectionRetryIdentity").takeIf{it.isNotBlank()&&!attempted}
            val prior=job.optJSONObject("receipt")
            fun save(receipt:JSONObject):Boolean{
                // Once the final native sweep is complete, preserve the exact
                // app-retention cursor even across a killed worker activation.
                if(receipt.optBoolean("approvedSubsetComplete")&&prior!=null&&prior.has("retentionSweepRevision")&&
                    prior.optString("retentionSweepRevision")==receipt.optString("sweepRevision")&&
                    prior.optString("retentionIdentityPin")==receipt.optString("approvedResearchIdentities")&&!receipt.has("retentionSweepRevision")){
                    for(field in listOf("retentionSweepRevision","retentionIdentityPin","retainedAfter","retainedCharacterFiles","retainedCharacterFile","publishedKnowledgeRetained"))
                        if(prior.has(field))receipt.put(field,prior.get(field))
                }
                val saved=NexusNativeAcquisitionJobs.update(c,id,generation,"running",receipt)
                return if(saved&&(attempted||receipt.has("lastRetry")))NexusNativeAcquisitionJobs.clearCollectionRetry(c,id,generation) else saved
            }
            val outcome=if(job.getString("mode")=="retain"){
                val inspected=scope.inspect(request(scope.request("inspect")))
                require(inspected.getBoolean("approvedSubsetComplete")){"The exact prior Character collection is no longer independently complete"}
                NexusNativeContinuation.Outcome(NexusNativeContinuation.End.BOUNDARY,inspected)
            }else NexusNativeCollectionContinuation.run(scope,job.getString("mode")=="cancel",
                {SystemClock.elapsedRealtime()<deadline},request,::save,retry,prior)
            if(outcome.end==NexusNativeContinuation.End.BOUNDARY&&outcome.receipt.optBoolean("approvedSubsetComplete")&&job.getString("mode")!="cancel"){
                NexusNativeCollectionContinuation.retainPublished(scope,outcome.receipt,prior,{SystemClock.elapsedRealtime()<deadline},request,
                    {published->signal.throwIfCanceled();check(current());NexusKnowledgeFiles.retainPublishedCharacter(c,published,signal)},::save)
            }else outcome
        }
    private fun runResearch(c:Context,job:JSONObject,id:String,generation:Long,deadline:Long,current:()->Boolean):NexusNativeContinuation.Outcome{
        val opening=NexusNativeAcquisitionJobs.researchOpening(c,job,signal)
        val mode=job.getString("mode")
        signal.throwIfCanceled();check(current())
        // This is the explicitly confirmed Start research request. Recovery
        // reuses the already authorized source snapshots and rejects revocation.
        if(mode=="start")NexusNativeResearch.prepare(c,opening.grant,signal)
        signal.throwIfCanceled();check(current())
        return NexusNativeResearch.open(c,opening.file,opening.grant,opening.packageKey,opening.hostKey,
            opening.dependencies,opening.calibration,signal).use{session->
            signal.setOnCancelListener(session.runtime::cancel)
            try{
                val scope=NexusNativeResearchContinuation.Scope(opening.run,opening.grant.namespace,opening.grant.revision,opening.objective)
                fun request(q:JSONObject):JSONObject{
                    signal.throwIfCanceled();check(current()){"Research activation superseded"}
                    NexusResearchWebAuthority.requireLive(c,opening.grant)
                    if(q.getString("operation")=="admit")NexusNativeResearch.requireCanonicalAdmissionOpening(c,opening.grant)
                    return JSONObject(session.runtime.request(q.toString())).also{report->
                        scope.check(report)
                        if(job.has("rosterWatch")&&NexusNativeResearchContinuation.reviewReady(report)){
                            val delta = try {
                                NexusK07Transfer.rosterDelta(c, opening.grant.research.getJSONObject("taxonomy").getString("namespace"), opening.objective.reference, report, signal)
                            } catch (e: android.os.OperationCanceledException) {
                                throw e
                            } catch (e: Exception) {
                                JSONObject().put("unavailable", e.message ?: "Current canonical delta unavailable")
                            }
                            report.put("rosterWatchDelta", delta)
                            val notice = if (delta.has("unavailable")) delta.getString("unavailable") else {
                                val newCount = delta.getJSONArray("newCandidates").length()
                                val knownCount = delta.getInt("known")
                                val ambiguousCount = delta.getInt("ambiguous")
                                "$newCount new candidates · $knownCount known · $ambiguousCount ambiguous"
                            }
                            NexusK07RosterWatch.state(c, job.getString("rosterWatch"), notice, id)
                        }
                    }
                }
                if(mode=="start"){
                    if(!NexusNativeAcquisitionJobs.beginStart(c,id,generation))
                        return@use NexusNativeContinuation.Outcome(NexusNativeContinuation.End.PAUSED,JSONObject())
                    val started=NexusNativeResearchContinuation.startOrInspect(scope,job.optBoolean("startAttempted"),::request)
                    if(!NexusNativeAcquisitionJobs.confirmStart(c,id,generation,NexusNativeResearchContinuation.summary(started)))
                        return@use NexusNativeContinuation.Outcome(NexusNativeContinuation.End.PAUSED,JSONObject())
                }
                val persist:(JSONObject)->Boolean={receipt->NexusNativeAcquisitionJobs.update(c,id,generation,"running",receipt)}
                if(job.has("researchReviewedAction")){
                    require(mode=="advance"&&opening.grant.research.optBoolean("ownerSubmissionGrant"))
                    NexusNativeResearchContinuation.runReviewed(scope,job.getString("researchReviewedAction"),job.getString("researchSubmissionPin"),
                        {SystemClock.elapsedRealtime()<deadline},::request,persist)
                }else NexusNativeResearchContinuation.run(scope,mode=="cancel",{SystemClock.elapsedRealtime()<deadline},::request,persist)
            }finally{signal.setOnCancelListener(null)}
        }
    }

}
