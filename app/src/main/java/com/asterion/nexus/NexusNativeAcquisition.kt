package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.asterion.runtime.NexusAcquisition
import org.asterion.runtime.NexusCorpusClient
import org.asterion.runtime.NexusCorpusStore
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** Actual E09 acquisition using the upstream durable observed admission and
 * native acquisition continuation. The owner plan is a host grant, never a
 * source of synthetic labels, rights, architecture or training results. */
internal object NexusNativeAcquisition {
    private val hash=Regex("[0-9a-f]{64}")
    private val id=Regex("[A-Za-z0-9_-]{1,128}")
    private val execution=NexusNativeExecutionGate()
    data class Grant(val trust:NexusNativeTaskOptions.Admission,val namespace:String,val revision:String,
        val configuration:JSONObject,val bindings:JSONObject,val job:String,val request:JSONObject,
        val pageSize:Int,val chunkBytes:Long,val cacheBytes:Long,val readWork:Long,val originals:Int,
        val evaluationBindings:JSONObject=JSONObject(),val sourceProfile:String="E09")

    private fun positive(j:JSONObject,key:String):Long=NexusNativeTaskOptions.positiveInteger(j,key)
    fun parse(text:String):Grant{
        val j=JSONObject(text)
        val required=setOf("trust","namespace","revision","acquisition",
            "preparedBindings","job","request","pageSize","sourceChunkBytes","maximumOriginalCacheBytes",
            "maximumOriginalReadWork","maximumOpenOriginals")
        val supplied=j.keys().asSequence().toSet()
        require(supplied.containsAll(required)&&supplied.all{it in required||it=="evaluationBindings"||it=="sourceProfile"}){"Exact owner E09 acquisition opening grant required"}
        val trust=NexusNativeTaskOptions.parse(j.getJSONObject("trust").toString())
        val namespace=j.getString("namespace");val revision=j.getString("revision")
        val job=j.getString("job")
        require(namespace.isNotBlank()&&namespace.length<=256&&hash.matches(revision)&&id.matches(job))
        val config=j.getJSONObject("acquisition")
        require(config.keys().asSequence().toSet().all{it in setOf("executionAuthorized","acquisitionAuthorized","constructionGrant",
            "corpora","protectedGroups","graphAcquisition","derivatives","resourceCapabilities","maximumStateBytes","maximumJournalBytes",
            "acquisitionRollbackGenerations","acquisitionProtectedStates","artworkLocalizedReplay","preparedObservationCache",NexusArtworkFoundationTransfer.KEY)})
        for(key in listOf("executionAuthorized","acquisitionAuthorized","constructionGrant"))
            require(config.get(key)==true){"Explicit acquisition and construction authority required: "+key}
        val stateBytes=positive(config,"maximumStateBytes")
        // Durable native metadata is streamed to signed private storage;
        // it does not cross the fixed ordinary JNI response. Larger graphs
        // are admitted only by the actual signed memory and journal grants.
        val stateGrant=maxOf(64L*1024*1024,trust.resources.getLong("memory_bytes")/8)
        require(stateBytes<=stateGrant&&positive(config,"maximumJournalBytes")>=stateBytes)
        config.optJSONObject("preparedObservationCache")?.let{cache->
            require(cache.keys().asSequence().toSet() in setOf(setOf("maximumEntries","maximumBytes"),
                setOf("maximumEntries","maximumBytes","projectionIdentity")))
            if(cache.has("projectionIdentity"))require(cache.getString("projectionIdentity")=="standalone-image-export-content/1")
            // Identical limits to the native signed disposable cache; no
            // corpus or training population is limited by the slot count.
            NexusCorpusProtocol.integer(cache,"maximumEntries",1,minOf(8192L,stateBytes/2048))
            NexusCorpusProtocol.integer(cache,"maximumBytes",0,config.getLong("maximumJournalBytes")/4)
        }
        require(!config.has("preparedObservationCache")||config.optJSONObject("preparedObservationCache")!=null)
        if(config.has("acquisitionRollbackGenerations"))NexusCorpusProtocol.integer(config,"acquisitionRollbackGenerations",2,Long.MAX_VALUE)
        config.optJSONArray("acquisitionProtectedStates")?.let{pins->
            val values=(0 until pins.length()).map{pins.getString(it)}
            require(values.distinct().size==values.size&&values.all{hash.matches(it)}&&pins.toString().length.toLong()<=stateBytes/8)
        }
        require(!config.has("acquisitionProtectedStates")||config.optJSONArray("acquisitionProtectedStates")!=null)
        config.getJSONArray("protectedGroups")
        config.getJSONArray("derivatives")
        config.getJSONObject("graphAcquisition")
        val corpora=config.getJSONObject("corpora")
        val bindings=j.getJSONObject("preparedBindings")
        require(corpora.length() in 1..64&&corpora.keys().asSequence().toSet()==bindings.keys().asSequence().toSet()){
            "Every granted Nexus corpus needs its exact completed observed admission"
        }
        for(name in corpora.keys()){
            val declaration=corpora.getJSONObject(name)
            require(name.isNotBlank()&&name.length<=256&&declaration.getString("kind")=="nexus-snapshot")
            require(!declaration.has("source")&&!declaration.has("count")&&!declaration.has("indexDigest")){
                "Nexus source pins must come from the retained native admission"
            }
            // Match NexusAcquisition.openingOptions. Keep the entire selected
            // plan in configuration (and thus its receipt pin); the native
            // corpus validates exact types, original use and field coherence.
            val fixed=declaration.has("preparations")
            val routed=declaration.has("mimePreparations")
            require(declaration.getString("rightsReceipt").isNotBlank() && fixed!=routed &&
                (if(fixed)declaration.getJSONArray("preparations").length()>0
                 else declaration.getJSONObject("mimePreparations").length()>0)){
                "A rights receipt and exactly one nonempty preparation plan or MIME map are required"
            }
            val purposes=declaration.getJSONArray("purposes")
            require((0 until purposes.length()).any{purposes.getString(it)=="train_owned_candidate"})
            // Retained grant documents must remain selectable for historical
            // recovery after expiry. This is structural parsing, not admission.
            require(declaration.getLong("notBefore")<declaration.getLong("expires"))
            val binding=bindings.getJSONObject(name)
            require(binding.keys().asSequence().toSet()==setOf("jobId","inventoryId","snapshotId","selectionDigest","selectionCount","snapshotRevision"))
            require(hash.matches(binding.getString("selectionDigest"))&&positive(binding,"selectionCount")>0)
        }
        val evaluation=if(j.has("evaluationBindings"))j.getJSONObject("evaluationBindings")else JSONObject()
        if(j.has("evaluationBindings")){
            require(evaluation.keys().asSequence().toSet()==setOf("development","sealed")){"Separate development and sealed bindings required"}
            for(role in listOf("development","sealed")){
                val rows=evaluation.getJSONObject(role)
                require(rows.length() in 1..64)
                for(name in rows.keys()){
                    require(name.isNotBlank()&&name.length<=256)
                    val binding=rows.getJSONObject(name)
                    require(binding.keys().asSequence().toSet()==setOf("jobId","inventoryId","snapshotId","selectionDigest","selectionCount","snapshotRevision"))
                    require(hash.matches(binding.getString("selectionDigest"))&&positive(binding,"selectionCount")>0)
                }
            }
        }
        val page=positive(j,"pageSize");val chunk=positive(j,"sourceChunkBytes")
        val originals=positive(j,"maximumOpenOriginals")
        require(page<=512&&chunk>=4096&&originals<=3){"Original concurrency exceeds Nexus's three live descriptor permits"}
        val request=j.getJSONObject("request")
        val sourceProfile=j.optString("sourceProfile","E09")
        require(sourceProfile=="E09"||(sourceProfile in setOf("E01","E02","E03","E04","E05")&&sourceProfile==request.optString("derivative")&&
            config.getJSONArray("derivatives").length()==1&&config.getJSONArray("derivatives").getString(0)==sourceProfile))
        NexusArtworkFoundationTransfer.validate(config,request,sourceProfile)
        config.optJSONObject("artworkLocalizedReplay")?.let{plan->
            require(sourceProfile in setOf("E01","E02")&&plan.getString("schema")==NexusArtworkLocalizedReplay.POLICY&&
                plan.getString("sourceRevision")==revision&&plan.keys().asSequence().toSet().let{it==setOf("schema","sourceRevision","views","parent")||
                    it==setOf("schema","sourceRevision","views","parent","focus")&&plan.getString("focus")==NexusArtworkLocalizedReplay.FOCUS}&&
                request.optJSONObject("incrementalParent")?.let{NexusCorpusProtocol.same(it,plan.getJSONObject("parent"))}==true&&
                plan.toString().toByteArray(Charsets.UTF_8).size.toLong()<=trust.resources.getLong("memory_bytes")/32)
            val views=plan.getJSONObject("views");require(views.length()>0)
            for(sha in views.keys()){
                val row=views.getJSONObject(sha)
                require(row.getString("sourceRevision")==revision&&NexusArtworkLocalizedReplay.exact(row,listOf(sha),row.getString("preparedViewDigest"))&&
                    (!plan.has("focus")||row.optString("objectiveOutput")=="packed_texture_reconstruction"))
            }
        }
        require(!config.has("artworkLocalizedReplay")||config.optJSONObject("artworkLocalizedReplay")!=null)
        val goals=request.optJSONObject("constructionObjective")?.optJSONObject("goals")
        if(goals!=null&&goals.opt("writtenMethodology")==true){
            require(request.optString("derivative")=="K02"&&hash.matches(goals.optString("authoredDocumentSha256"))){
                "Written Methodology needs the exact original document in this acquisition approval."
            }
        }
        return Grant(trust,namespace,revision,config,bindings,job,request,page.toInt(),
            chunk,positive(j,"maximumOriginalCacheBytes"),positive(j,"maximumOriginalReadWork"),originals.toInt(),evaluation,sourceProfile)
    }
    internal fun requireLiveGrant(g:Grant,now:Long=System.currentTimeMillis()/1000){
        val corpora=g.configuration.getJSONObject("corpora")
        for(name in corpora.keys()){
            val declaration=corpora.getJSONObject(name)
            require(declaration.getLong("notBefore")<=now&&declaration.getLong("expires")>now){
                "The retained owner learning grant is not currently valid: "+name
            }
        }
    }
    fun frontiers(c:Context,g:Grant):JSONObject=frontiers(c,g.bindings)

    /** Review an existing independently configured job from an actual Cloud
     * Library. All construction banks must address the same exact current
     * catalogue and observations; evaluation banks never join construction. */
    fun libraryFrontiers(c:Context,g:Grant,scope:NexusCorpusConsent.Scope,
                         catalogue:NexusLibraryInventory.PreparedObservation,signal:CancellationSignal):Long{
        require(scope.kind=="terabox"&&scope.inherited&&scope.root=="/"&&scope.account.isNotBlank())
        val construction=frontiers(c,g.bindings){actual,record,_->
            signal.throwIfCanceled()
            require(actual==scope&&record.getString("inventoryKey")==catalogue.key){
                "Training is bound to another Library source or catalogue"
            }
            NexusNativePreparation.requireLiveConnection(c,record,true,catalogue.id,catalogue.capture)
        }
        val count=if(g.sourceProfile=="E03")construction.keys().asSequence().map{construction.getJSONObject(it).getJSONObject("admission")}
            .distinctBy{listOf(it.getString("snapshotId"),it.getString("digest"))}.fold(0L){total,a->Math.addExact(total,a.getLong("count"))}
        else NexusLibraryNativeTraining.populationCount(construction,catalogue.id)
        requireLibraryEvaluation(c,g,catalogue.id,signal,construction)
        signal.throwIfCanceled()
        return count
    }

    /** Verify independently retained metadata; never open evaluator
     * originals or add evaluation to the construction population. */
    fun requireLibraryEvaluation(c:Context,g:Grant,construction:String,signal:CancellationSignal,constructionFrontiers:JSONObject?=null){
        require(g.evaluationBindings.keys().asSequence().toSet()==setOf("development","sealed")){
            "Independent development and sealed sources are required"
        }
        fun evaluator(role:String)=frontiers(c,g.evaluationBindings.getJSONObject(role)){_,_,_->signal.throwIfCanceled()}
        val development=evaluator("development");val sealed=evaluator("sealed")
        if(g.sourceProfile=="E03"){
            val train=constructionFrontiers?:frontiers(c,g.bindings)
            val fullRoles=setOf("geometry","reference-reconstruction","native-surface","solid-depth-construction","reference-correspondence","native-conditioning","surface-codec","surface-flow")
            val goals=g.request.getJSONObject("architectureObjective").getJSONObject("goals")
            val declaredSubset=goals.optJSONArray("geometryFocusedSourceRoles")
            val roles=if(declaredSubset==null)fullRoles else{
                require(goals.getString("geometryFocusedCourse")=="geometry-retained-bank-active-role-only/1"&&g.request.has("incrementalParent"))
                val focus=g.request.getJSONObject("geometryLabFocus")
                val expected=checkNotNull(NexusGeometryRoleAssignment.focusedCourseRoles(focus))
                require((0 until declaredSubset.length()).map{declaredSubset.getString(it)}==expected.sorted())
                expected
            }
            require(listOf(train,development,sealed).all{it.keys().asSequence().toSet()==roles})
            var group:String?=null
            for(role in roles){
                val witness=train.getJSONObject(role).getJSONObject("admission").getJSONObject("artworkPartition").getJSONObject("sourceSelection")
                require(witness.getString("kind")=="geometry-role"&&witness.getString("curriculum")==role&&witness.getString("sourceRevision")==g.revision)
                val plan=witness.getString("groupPlan");require(group==null||group==plan);group=plan
                fun only(x:JSONObject)=JSONObject().put(role,x.getJSONObject(role))
                NexusLibraryNativeTraining.requireIndependentInventories(construction,only(development),only(sealed),only(train))
            }
        }else NexusLibraryNativeTraining.requireIndependentInventories(construction,development,sealed,
            if(g.request.optString("derivative") in setOf("E01","E02","E04","E05"))constructionFrontiers?:frontiers(c,g.bindings) else null)
    }

    private fun frontiers(c:Context,bindings:JSONObject,
                          inspect:(NexusCorpusConsent.Scope,JSONObject,JSONObject)->Unit={_,_,_->}):JSONObject{
        val result=JSONObject()
        for(name in bindings.keys()){
            val binding=bindings.getJSONObject(name)
            val record=NexusNativePreparation.read(c,binding.getString("jobId"))?:throw IOException("Prepared source unavailable: "+name)
            require(record.getString("state")=="prepared"){"Evidence preparation is not complete: "+name}
            val scope=NexusNativePreparation.requireLiveConnection(c,record,true)
            val f=record.getJSONObject("frontier")
            val inventory=f.getJSONObject("inventory")
            val admission=f.getJSONObject("admission")
            require(f.getString("protocol")=="asterion.embedded-selection-frontier/1"&&f.getBoolean("complete")&&
                f.getString("stage")=="selection-admitted"&&!f.getBoolean("intelligenceExecuted")&&
                inventory.getString("inventoryId")==binding.getString("inventoryId")&&
                f.getString("snapshotId")==binding.getString("snapshotId")&&
                admission.getString("digest")==binding.getString("selectionDigest")&&
                admission.getLong("count")==binding.getLong("selectionCount")&&
                admission.getString("revision")==binding.getString("snapshotRevision")){
                "Prepared evidence differs from the exact owner learning grant: "+name
            }
            inspect(scope,record,f)
            result.put(name,f)
        }
        return result
    }
    /** Local, cancellable preflight of a selected owner plan. Verifies the
     * actual durable admitted metadata, without invoking native computation,
     * opening a protected original, reading a key, or creating a grant. */
    fun reviewRoster(c:Context,g:Grant,signal:CancellationSignal):NexusNativeRosterReview.Review{
        signal.throwIfCanceled()
        requireLiveGrant(g)
        val construction=frontiers(c,g)
        val evaluation=JSONObject()
        for(role in g.evaluationBindings.keys()){
            signal.throwIfCanceled()
            evaluation.put(role,frontiers(c,g.evaluationBindings.getJSONObject(role)))
        }
        NexusNativeHost.initialize(c)
        val entries=NexusCorpusClient.embedded(c).use{client->
            NexusCorpusStorage.open(c).use{store->
                NexusCorpusPartition.reviewAdmissions(construction,evaluation,true,signal::throwIfCanceled){inventory,snapshot->
                    store.requireObservedAdmission(client,inventory,snapshot)
                }
            }
        }
        // Verify leases/retained source frontiers at both boundaries. This
        // does not claim that the actual independent audit has run yet.
        signal.throwIfCanceled()
        requireLiveGrant(g)
        require(NexusCorpusProtocol.same(frontiers(c,g),construction)){"Construction catalogue changed during review"}
        for(role in evaluation.keys())
            require(NexusCorpusProtocol.same(frontiers(c,g.evaluationBindings.getJSONObject(role)),evaluation.getJSONObject(role))){
                "Independent review catalogue changed during review"
            }
        signal.throwIfCanceled()
        return NexusNativeRosterReview.projection(NexusNativeAcquisitionJobs.grantPin(g),entries)
    }

    private fun requireCurrentEvaluation(c:Context,g:Grant,audit:NexusCorpusPartition.Stamp,
                                         client:NexusCorpusClient,store:NexusCorpusStore,signal:CancellationSignal){
        signal.throwIfCanceled()
        // Refresh each independently prepared scope from its exact retained
        // job and owner binding. This neither renews nor opens evaluator originals.
        for(role in g.evaluationBindings.keys()){
            signal.throwIfCanceled()
            frontiers(c,g.evaluationBindings.getJSONObject(role))
        }
        NexusCorpusPartition.checkEvaluationAdmissions(audit,signal::throwIfCanceled){inventory,snapshot->
            store.requireObservedAdmission(client,inventory,snapshot)
        }
    }

    fun importWorking(c:Context,uri:Uri,g:Grant,s:CancellationSignal)=
        NexusNativeMigration.importWorkingPackage(c,uri,g.sourceProfile,g.namespace,g.revision,g.trust,s)

    /** Same exact acquisition opening, with separately selected native
     * Creator review and target capabilities. No host model or validator. */
    fun creatorOperation(c:Context,file:File,g:Grant,key:Uri,dependencies:List<Uri>,
                            selection:NexusNativeCreator.Selection,operation:String,signal:CancellationSignal,
                            continueUntilBoundary:Boolean=false,onProgress:(JSONObject)->Unit={}):JSONObject=execution.admit{
        signal.throwIfCanceled()
        require(!continueUntilBoundary||operation=="advance")
        require(operation in setOf("start","advance","inspect","publish","cancel"))
        val producer=file.canonicalFile
        require(producer.parentFile==File(c.filesDir,"asterion-documents").canonicalFile&&producer.isFile)
        NexusNativeWorkingSource.source(c,producer,g.namespace,g.revision)
        requireLiveGrant(g)
        require(g.evaluationBindings.length()>0)
        val history=NexusAcquisitionReceipts.retained(c,producer,g,dependencies)
        require(history?.optBoolean("exactNativeStartConfirmed")==true){"Recover the exact signed acquisition start first"}
        val prepared=frontiers(c,g)
        val evaluation=JSONObject()
        for(role in g.evaluationBindings.keys())evaluation.put(role,frontiers(c,g.evaluationBindings.getJSONObject(role)))
        NexusNativeHost.initialize(c)
        val result=NexusNativeCreator.withOpening(c,g,selection,dependencies,signal){creator,target->
            NexusNativeMigration.pinned(c,key,signal,32){keyPath->
                require(keyPath.length()==32L)
                val owner=NexusPartnerBridge.embeddedOwner(c)
                val work=File(c.noBackupFilesDir,"asterion-native-acquisition-work/"+g.revision).canonicalFile
                check(work.isDirectory||work.mkdirs()||work.isDirectory)
                val config=JSONObject(g.configuration.toString()).put("journal",work.path)
                val runtimeOptions=NexusNativeTaskOptions.durable(c,g.revision,g.trust)
                    .put("taskGrant",false).put("executionAuthorized",false).put("acquisition",config).put("creator",creator)
                val options=JSONObject(g.trust.trust.toString()).put("compute",true).put("edit",true)
                    .put("revision",g.revision).put("signingKeyFile",keyPath.path).put("taskRuntime",runtimeOptions)
                    .put("budget",selection.grant.sessionBudget)
                options.put("budget",NexusNativeTaskOptions.acquisitionBudget(g.trust))
                NexusNativeHost.configureTrustedCompute(c,options,g.trust)
                NexusNativeTaskOptions.DependencyPins.open(c,dependencies,signal).use{pins->
                    if(dependencies.isNotEmpty())options.put("dependencies",pins.bindings)
                    NexusCorpusClient.embedded(c).use{client->
                        NexusCorpusStorage.open(c).use{store->
                            val partition=NexusCorpusPartition.audit(c,client,store,prepared,
                                g.configuration.getJSONArray("protectedGroups"),signal,evaluation)
                            NexusAcquisition.openPreparedEmbedded(producer,options,client,store,prepared,
                                owner.pkg,owner.signer,g.pageSize,g.chunkBytes,g.cacheBytes,g.readWork,g.originals).use{runtime->
                                val actual=JSONObject(runtime.request("{\"method\":\"capabilities\"}"))
                                require(actual.getString("profile")==g.sourceProfile&&actual.getString("namespace")==g.namespace&&
                                    actual.getString("revision")==g.revision&&actual.getBoolean("edit")&&actual.getBoolean("compute"))
                                signal.throwIfCanceled();signal.setOnCancelListener(runtime::cancel)
                                try{
                                    NexusNativeCreator.run(c,runtime,g,selection,target,operation,partition,signal,
                                        creator.getString("nexusHostBinding"),continueUntilBoundary,onProgress,
                                        requireEvaluation={requireCurrentEvaluation(c,g,partition,client,store,signal)})
                                }
                                finally{signal.setOnCancelListener(null)}
                            }
                        }
                    }
                }
            }
        }
        // Save the independently reviewed K01 after closing the live E09
        // runtime, not after K07 canonical admission. If retention is
        // interrupted, the original publication and journal remain intact.
        if(selection.grant.profile in setOf("K01","K02","K03","K04","K05","K06")&&result.optBoolean("published")&&
            result.optBoolean("publicationReadbackVerified")&&result.optString("phase")=="complete"){
            try{
                val row=NexusNativeCreator.retainPublishedKnowledge(c,g,selection.grant,dependencies,result,signal)
                // The selected target key is the file owner's future local
                // signing capability. No E09 grant is needed for subsequent
                // edits or observation-driven learning.
                runCatching{NexusKnowledgeEvolution.rememberSigner(c,row,selection.targetKey)}
                result.put("knowledgeFile",JSONObject().put("namespace",row.getString("namespace"))
                    .put("revision",row.getString("revision")).put("sha256",row.getString("sha256")))
                if(selection.grant.profile=="K01")result.put("identificationRegistrationPending",
                    row.optJSONObject("identificationRegistration")?.optString("state")=="pending-k07-association")
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(error:Exception){signal.throwIfCanceled();result.put(
                when(selection.grant.profile){"K01"->"characterRetentionPending";"K03"->"themeRetentionPending";"K04"->"styleRetentionPending";"K05"->"artistRetentionPending";"K06"->"motionRetentionPending";else->"methodologyRetentionPending"},
                error.message?:"Saved Knowledge needs library retention")}
        }
        result
    }

    /** Only the typed upstream acquisition methods are available here. Each
     * activation reopens the signed source and the actual retained index;
     * interruption does not start a different population or job. */
    fun operation(c:Context,file:File,g:Grant,key:Uri,dependencies:List<Uri>,operation:String,
                  signal:CancellationSignal,materialization:NexusPrivateAcquiredCandidate.Authorization?=null,
                  continueUntilBoundary:Boolean=false,onProgress:(JSONObject)->Unit={}):JSONObject=
        NexusTrainingTelemetry.attempt(c,g.request.getString("derivative"),g.job,"corpus-"+operation,operation in setOf("start","advance")){
        execution.admit{
        signal.throwIfCanceled()
        require(!continueUntilBoundary||operation=="advance")
        require(operation in setOf("start","advance","inspect","candidate","cancel","subject-localizer"))
        require(materialization==null||operation=="candidate")
        val target=file.canonicalFile
        require(target.parentFile==File(c.filesDir,"asterion-documents").canonicalFile&&target.isFile)
        NexusNativeWorkingSource.source(c,target,g.namespace,g.revision)
        signal.throwIfCanceled()
        // The current upstream opening path still requires live corpus
        // admission even for native inspect/cancel. Do not renew rights
        // or pretend a historical host receipt grants those operations.
        requireLiveGrant(g)
        require(operation !in setOf("advance","candidate")||g.evaluationBindings.length()>0){
            "Bind independently prepared development and sealed populations before native acquisition advances"
        }
        NexusAcquisitionReceipts.checkOperation(c,target,g,dependencies,if(operation=="subject-localizer")"inspect" else operation)
        val prepared=frontiers(c,g)
        val evaluation=JSONObject()
        if(operation in setOf("start","advance","candidate","subject-localizer")){
            for(role in g.evaluationBindings.keys())evaluation.put(role,frontiers(c,g.evaluationBindings.getJSONObject(role)))
        }
        NexusNativeHost.initialize(c)
        NexusNativeMigration.pinned(c,key,signal,32){keyPath->
            require(keyPath.length()==32L){"Exact owner signing key required"}
            val owner=NexusPartnerBridge.embeddedOwner(c)
            val work=File(c.noBackupFilesDir,"asterion-native-acquisition-work/"+g.revision).canonicalFile
            check(work.isDirectory||work.mkdirs()||work.isDirectory)
            val config=JSONObject(g.configuration.toString()).put("journal",work.path)
            // Separately admitted private numerical write capacity already
            // exists for every automatic standalone source. Preserve the
            // authored job/configuration/signature and the original response
            // budget; fix only how the opening host meters disk scratch.
            val physicalWrites=minOf(g.trust.maximumScratchWriteBytes,NexusPhoneBudget.spendable(work))
            val writes=if(g.sourceProfile=="E09"||physicalWrites==0L&&operation in setOf("inspect","index-plan"))null else {
                require(physicalWrites>0){"Actual device storage is exhausted; the signed numerical bank remains retained."}
                NexusCorpusWriteBudget.plan(g.trust.resources.getLong("output_bytes"),physicalWrites,config.getLong("maximumJournalBytes"))
            }
            val opening=if(writes==null)g.trust else g.trust.copy(resources=JSONObject(g.trust.resources.toString())
                .put("output_bytes",writes.totalOutput))
            val runtimeOptions=NexusNativeTaskOptions.durable(c,g.revision,opening)
                .put("taskGrant",false).put("executionAuthorized",false).put("acquisition",config)
            writes?.let{runtimeOptions.put("retainedAcquisitionWriteBytes",it.retainedWrites)}
            val options=JSONObject(g.trust.trust.toString()).put("compute",true).put("edit",true)
                .put("revision",g.revision).put("signingKeyFile",keyPath.path).put("taskRuntime",runtimeOptions)
            options.put("budget",NexusNativeTaskOptions.acquisitionBudget(opening))
            NexusNativeHost.configureTrustedCompute(c,options,opening)
            NexusNativeTaskOptions.DependencyPins.open(c,dependencies,signal).use{pins->
                if(dependencies.isNotEmpty())options.put("dependencies",pins.bindings)
                NexusCorpusClient.embedded(c).use{client->
                    NexusCorpusStorage.open(c).use{store->
                        val partition=if(operation in setOf("start","advance","candidate","subject-localizer"))
                            NexusCorpusPartition.audit(c,client,store,prepared,g.configuration.getJSONArray("protectedGroups"),signal,evaluation) else null
                        NexusAcquisition.openPreparedEmbedded(target,options,client,store,prepared,
                            owner.pkg,owner.signer,g.pageSize,g.chunkBytes,g.cacheBytes,g.readWork,g.originals).use{runtime->
                            val actual=JSONObject(runtime.request("{\"method\":\"capabilities\"}"))
                            require(actual.getString("profile")==g.sourceProfile&&actual.getString("namespace")==g.namespace&&
                                actual.getString("revision")==g.revision&&actual.getBoolean("edit")&&actual.getBoolean("compute")){
                                "Exact signed E09 source and separate construction capability required"
                            }
                            signal.throwIfCanceled()
                            signal.setOnCancelListener(runtime::cancel)
                            try{
                                fun live(){
                                    signal.throwIfCanceled()
                                    requireLiveGrant(g)
                                }
                                fun checkPartition(){
                                    live()
                                    partition?.let{
                                        NexusCorpusPartition.assertCurrent(c,it,signal)
                                        requireCurrentEvaluation(c,g,it,client,store,signal)
                                    }
                                    live()
                                }
                                // Only the existing exact, admitted runtime can
                                // produce a new result. A late reply remains
                                // recoverable through signed inspect, not a host success.
                                fun invoke(op:String):JSONObject=NexusAcquisitionReceipts.invokeCurrent(
                                    requireCurrent=::checkPartition,
                                    begin={NexusAcquisitionReceipts.begin(c,target,g,dependencies,op)},
                                    dispatch={
                                        val q=JSONObject().put("method","nativeAcquisition").put("operation",op).put("job",g.job)
                                        if(op=="start")q.put("request",g.request)
                                        val encoded=q.toString()
                                        live()
                                        runtime.request(encoded)
                                    },
                                    validate={returned->
                                        val result=JSONObject(returned)
                                        val native=if(materialization==null||op!="candidate")null else result.getJSONObject("nativeCandidate")
                                        val validated=NexusAcquisitionReceipts.validate(result,op,g.job,g.namespace,g.revision,
                                            g.request,g.bindings,g.pageSize,owner.pkg,owner.signer)
                                        partition?.let{validated.put("hostPartitionAudit",it.receipt)}
                                        if(materialization!=null&&op=="candidate"){
                                            val audit=checkNotNull(partition)
                                            checkPartition()
                                            val candidate=NexusPrivateAcquiredCandidate.stage(c,runtime,g,materialization,
                                                checkNotNull(native),validated,work,audit.receipt,signal,::checkPartition)
                                            validated.put("privateCandidate",candidate).put("candidateMaterialized",true)
                                        }
                                        validated
                                    },
                                    finish={id,validated->NexusAcquisitionReceipts.finish(c,target,g,id,validated,::checkPartition)},
                                    uncertain={id,failure->NexusAcquisitionReceipts.uncertain(c,target,g,id,failure)}
                                )
                                if(operation=="subject-localizer"){
                                    checkPartition()
                                    val profile=g.request.getString("derivative")
                                    require(profile in setOf("E01","E02")&&g.evaluationBindings.length()>0)
                                    NexusArtworkLocalizerConstruction.advance(c,g,runtime,client,store,signal){
                                        checkPartition()
                                        if(!NexusArtworkLearning.enabled(c,profile))throw android.os.OperationCanceledException("Artwork learning was stopped")
                                    }
                                }else if(!continueUntilBoundary)invoke(operation)
                                else{
                                    // One admitted runtime for the active foreground
                                    // continuation. Inspect the signed state, then
                                    // advance only while actual durable progress is made.
                                    var latest=invoke("inspect")
                                    onProgress(JSONObject(latest.toString()))
                                    while(NexusNativeAdvancePolicy.acquisitionContinues(latest)){
                                        signal.throwIfCanceled()
                                        val deviceStart=NexusTrainingTelemetry.sample(c)
                                        val next=invoke("advance")
                                        val previousStep=latest.optJSONObject("progress")?.optLong("step",0L)?:0L
                                        val currentStep=next.optJSONObject("progress")?.optLong("step",0L)?:0L
                                        if(currentStep>previousStep){
                                            next.optJSONObject("progress")?.let{NexusTrainingEvidencePriority.observe(c,g.job,it,g.request.optJSONObject("incrementalParent")?.optString("job")?.takeIf(String::isNotBlank))}
                                            NexusTrainingTelemetry.retain(c,g.request.getString("derivative"),g.job,currentStep,
                                                NexusTrainingTelemetry.corpusCost(NexusTrainingTelemetry.interval(deviceStart,NexusTrainingTelemetry.sample(c),currentStep-previousStep),next.getJSONObject("progress")))
                                        }
                                        val progressed=NexusNativeAdvancePolicy.acquisitionProgress(latest,next)
                                        latest=next
                                        NexusTrainingTelemetry.retained(c,g.request.getString("derivative"),g.job)?.let{
                                            latest.put("hostDeviceObservations",it)
                                        }
                                        onProgress(JSONObject(latest.toString()))
                                        if(!progressed)break
                                    }
                                    latest
                                }
                            }finally{signal.setOnCancelListener(null)}
                        }
                    }
                }
            }
        }
     }
    }
}
