package com.asterion.nexus

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.security.Signature
import com.openlocal.office.core.FgTeraboxClient

/** First-use Artwork enrollment. A normal Train action is the owner's explicit
 * instruction to learn from the selected, already connected Nexus Library.
 * Nothing is inferred from a browser/read lease alone. The exact native plans,
 * originals, source partitions and signing identity are reopened before dispatch.
 * Private output is never a qualification or a canonical publication. */
internal object NexusArtworkTrainingSetup {
    private val p=NexusCorpusProtocol
    private val roles=listOf("construction","development","sealed")
    private val stages=listOf("codec","image-flow","analytic-drawing","native-conditioning","edit-localization")
    private const val APPROVAL="nexus.e01-library-training-approval/1"
    private const val RECORD="nexus.e01-host-training-setup/1"
    private const val MIB=1024L*1024L
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-artwork-first-use").also{
        check(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    private fun approval(c:Context,profile:String)=AtomicFile(File(root(c),when(profile){"E01"->"approval.json";"E02"->"approval-e02.json";"E03"->"approval-e03.json";"E04"->"approval-e04.json";"E05"->"approval-e05.json";"E06"->"approval-e06.json";"E07"->"approval-e07.json";else->error("Unknown training source")}))
    private fun read(f:AtomicFile):JSONObject?=try{f.openRead().use{input->
        require(input.channel.size() in 1..8*MIB);JSONObject(input.readBytes().toString(Charsets.UTF_8))
    }}catch(e:FileNotFoundException){if(f.baseFile.exists())throw e else null}
    private fun write(f:AtomicFile,value:JSONObject){
        val bytes=p.utf8(value.toString());require(bytes.size.toLong()<=8*MIB)
        val out=f.startWrite();try{out.write(bytes);f.finishWrite(out)}catch(t:Throwable){f.failWrite(out);throw t}
    }
    private fun payload(body:JSONObject)=p.utf8("Nexus Artwork owner training approval\n"+p.canonical(body))
    private fun signed(body:JSONObject)=JSONObject().put("body",body).put("operator",p.hex(NexusExecutableKeys.operator().encoded))
        .put("signature",p.hex(NexusExecutableKeys.sign(payload(body))))
    private fun verified(row:JSONObject):JSONObject{
        val body=row.getJSONObject("body");require(body.getString("schema")==APPROVAL&&body.getString("purpose")=="train_owned_candidate"&&body.optString("profile","E01") in setOf("E01","E02","E03","E04","E05","E06","E07"))
        val operator=NexusExecutableKeys.retainedOperator();require(row.getString("operator")==p.hex(operator.encoded))
        val hex=row.getString("signature");require(hex.length in 2..512&&hex.length%2==0&&hex.all{it in "0123456789abcdef"})
        val sig=ByteArray(hex.length/2){hex.substring(it*2,it*2+2).toInt(16).toByte()}
        require(Signature.getInstance("SHA256withECDSA").run{initVerify(operator);update(payload(body));verify(sig)})
        return body
    }
    private fun singleAccount(c:Context)=FgTeraboxClient.accounts(c).map{it.scope}.distinct().singleOrNull()
    /** Only UI Train/enable calls this method; automatic recovery cannot grant
     * new teaching authority. An absent account may be connected later once;
     * an existing exact account is never silently switched. */
    @Synchronized fun request(c:Context,account:String?=null,profile:String="E01"){
        require(profile in setOf("E01","E02","E03","E04","E05","E06","E07"))
        val selected=account?.takeIf{it.isNotBlank()}?:singleAccount(c).orEmpty()
        require(selected.isEmpty()||p.uuid.matches(selected))
        if(selected.isNotEmpty())require(FgTeraboxClient.accounts(c).any{it.scope==selected}){"Reconnect your Library"}
        val prior=read(approval(c,profile))?.let(::verified)?.also{require(it.optString("profile","E01")==profile)}
        if(prior!=null&&(prior.getString("account")==selected||selected.isEmpty()))return
        val body=JSONObject().put("schema",APPROVAL).put("account",selected).put("purpose","train_owned_candidate")
            .put("requestedAt",System.currentTimeMillis()).put("standingLibraryLearning",true).put("privateCandidateOnly",true).also{if(profile!="E01")it.put("profile",profile)}
        write(approval(c,profile),signed(body))
    }
    @Synchronized private fun consent(c:Context,account:String,profile:String):JSONObject?{
        require(p.uuid.matches(account))
        val envelope=read(approval(c,profile))?:return null
        val body=verified(envelope);require(body.optString("profile","E01")==profile)
        if(body.getString("account").isEmpty()){
            require(singleAccount(c)==account){"Connect your single Library account"}
            val bound=p.copy(body).put("account",account)
            val sealed=signed(bound);write(approval(c,profile),sealed);return sealed
        }
        require(body.getString("account")==account){"Train is bound to the previously selected Library"}
        return envelope
    }
    /** Owner Train's separate local laboratory authority. */
    internal fun geometryLabApproval(requestedAt:Long,lab:String,profile:String="E03",autonomousBasis:String?=null):JSONObject{
        require(requestedAt>0&&p.uuid.matches(lab)&&profile in setOf("E03","E04"))
        return signed(JSONObject().put("schema",APPROVAL).put("account","").put("profile",profile)
            .put("purpose","train_owned_candidate").put("requestedAt",requestedAt).put("privateCandidateOnly",true)
            .put("source","local-self-laboratory").put("lab",lab).apply{
                if(profile=="E03")put(NexusNeutralGeometryDataset.APPROVAL,NexusNeutralGeometryDataset.SHA)
                if(profile=="E04")put(NexusNeutralAnimationDataset.APPROVAL,NexusNeutralAnimationDataset.SHA)
                // Same previously authorized local exercise scope, not a
                // newly manufactured owner approval or external corpus grant.
                autonomousBasis?.let{require(p.sha.matches(it));put("continuation","autonomous-observed-deficit").put("deficitBasis",it)}
            })
    }
    /** A local initial learning authority over the pinned public corpus only.
     * It is not a permission to learn any personal Library original, nor a
     * fabricated owner annotation or artistic judgement. */
    internal fun neutralVisualApproval(requestedAt:Long,lab:String,profile:String):JSONObject{
        require(requestedAt>0&&p.uuid.matches(lab)&&profile in setOf("E01","E02"))
        return signed(JSONObject().put("schema",APPROVAL).put("account","").put("profile",profile)
            .put("purpose","train_owned_candidate").put("requestedAt",requestedAt).put("privateCandidateOnly",true)
            .put("source","local-self-laboratory").put("lab",lab).put("neutralVisualCorpus",NexusNeutralVisualDataset.SHA))
    }

    internal fun neutralSoundApproval(requestedAt:Long,lab:String):JSONObject{
        require(requestedAt>0&&p.uuid.matches(lab))
        return signed(JSONObject().put("schema",APPROVAL).put("account","").put("profile","E05")
            .put("purpose","train_owned_candidate").put("requestedAt",requestedAt).put("privateCandidateOnly",true)
            .put("source","local-self-laboratory").put("lab",lab).put("neutralSoundCorpus",NexusNeutralSoundDataset.SHA))
    }

    /** Same explicit owner Train consent as the other independently
     * acquired Library components. The E06 scope is distinct from Sound. */
    /** Scheduled work inherits only a previously signed owner Train scope. */
    internal fun hasStandingSourceConsent(c:Context,account:String,profile:String):Boolean{
        require(profile in setOf("E01","E02","E03","E04","E05","E06","E07"))
        return consent(c,account,profile)?.let{verified(it).optBoolean("standingLibraryLearning")}==true
    }
    internal fun voiceAcousticConsent(c:Context,account:String):JSONObject?=consent(c,account,"E06")
    internal fun writingConsent(c:Context,account:String):JSONObject?=consent(c,account,"E07")
    private fun directory(c:Context,id:String)=File(root(c),id).also{require(p.sha.matches(id)&&it.canonicalFile==it.absoluteFile)}
    private fun record(c:Context,id:String)=AtomicFile(File(directory(c,id),"record.json"))
    private fun uri(c:Context,id:String,part:String)=Uri.Builder().scheme("content").authority(c.packageName+".artwork-training")
        .appendPath(id).appendPath(part).build()
    internal fun stored(c:Context,id:String):JSONObject=checkNotNull(read(record(c,id))).also{row->
        require(row.getString("schema")==RECORD&&row.getString("id")==id&&p.digest(row.getJSONObject("identity"))==id)
        require(p.digest(row.getJSONObject("grant"))==row.getString("grantDigest")&&p.digest(row.getJSONObject("target"))==row.getString("targetDigest"))
        verified(row.getJSONObject("approval"))
    }
    private fun partFile(c:Context,id:String,part:String)=File(directory(c,id),part+".json").also{require(part in setOf("grant","target")&&it.canonicalFile==it.absoluteFile)}
    internal fun document(c:Context,id:String,part:String):File{
        val row=stored(c,id);val file=partFile(c,id,part)
        require(file.isFile&&p.same(checkNotNull(read(AtomicFile(file))),row.getJSONObject(part))){"Artwork training setup changed"}
        return file
    }
    internal fun signer(c:Context,id:String):ParcelFileDescriptor{
        val row=stored(c,id);val expected=row.getJSONObject("identity").getString("signer")
        require(NexusExecutableKeys.retainedPublicKey(c)==expected){"The original Nexus signing identity is unavailable"}
        // Same private key handling already used by integrated Executables:
        // the descriptor is unlinked; no raw signing file persists or leaves Nexus.
        return NexusExecutableKeys.withSigner(c){file->ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY)}
    }
    data class Source(val architecture:String,val construction:String,val preparation:String,val metadata:String,
                      val limits:JSONObject,val optimizer:JSONObject,val profileContract:JSONObject,val exportPolicy:JSONObject,
                      val sourceExtent:JSONArray,val dependencyCount:Int=0,val profile:String="E01",val enrollmentLimits:JSONObject=limits)
    /** Select a genuinely enrolled and exported E01 topology from an exact
     * signed E09 profile, not an arbitrary untrusted filename or a demo graph. */
    internal fun source(data:JSONObject,exports:JSONObject,profile:String="E01",reopenedProgram:JSONObject?=null):Source{
        require(profile in setOf("E01","E02"))
        val profiles=data.optJSONObject("artworkCorpusTrainingProfiles")?:error("Independent image source does not contain its actual production acquisition profile")
        val architectureOps=data.getJSONObject("architectureProviderOperations").getJSONArray(profile)
        val portable=data.getJSONObject("portableProviderOperations").getJSONArray(profile)
        val acquisition=reopenedProgram?:data.getJSONObject("nativeAcquisitionOperations").getJSONObject("asterion.acquire.architecture").getJSONObject("program")
        require(acquisition.getString("source")=="owned-architecture-corpus"&&acquisition.getBoolean("canonicalWrite")==false&&exports.has("asterion.acquire.architecture"))
        val admitted=acquisition.getJSONObject("architectureProviders").getJSONArray(profile)
        fun contains(a:JSONArray,s:String)=(0 until a.length()).any{a.getString(it)==s}
        val candidates=profiles.keys().asSequence().mapNotNull{op->
            val row=profiles.getJSONObject(op);val label=op.removePrefix("construct/architecture/$profile/").removeSuffix("/artwork-corpus")
            if(!op.endsWith("/artwork-corpus")||!op.startsWith("construct/architecture/$profile/")||!contains(architectureOps,op)||!contains(admitted,op)||!exports.has(op))return@mapNotNull null
            val construct="construct/file/$profile/$label";val prep=row.getJSONObject("preparations").getString("artwork-texture");val metadata=row.getString("metadataPreparation")
            val extent=row.getJSONArray("sourceExtent")
            if(!contains(portable,construct)||!exports.has(construct)||!exports.has(prep)||!exports.has(metadata)||extent.length()!=3||extent.getInt(0)!=4||extent.getInt(1)<=0||extent.getInt(2)<=0)return@mapNotNull null
            val limits=row.getJSONObject("imageProfile").getJSONObject("architectureLimits")
            val offered=acquisition.getJSONObject("architectureLimits")
            for(k in listOf("maximum_nodes","maximum_parameters","maximum_tensor_elements","maximum_total_elements"))require(limits.getLong(k)>0&&limits.getLong(k)<=offered.getLong(k))
            Source(op,construct,prep,metadata,p.copy(limits),p.copy(acquisition.getJSONObject("policy").getJSONObject("optimizer")),
                profileContract(profile),p.copy(exports.getJSONObject("asterion.profile").getJSONObject("policy")),JSONArray(extent.toString()),profile=profile,enrollmentLimits=p.copy(offered))
        }.sortedWith(compareByDescending<Source>{it.sourceExtent.getLong(1)*it.sourceExtent.getLong(2)}.thenBy{it.architecture}).toList()
        return candidates.firstOrNull()?:error("Independent image source does not contain its actual production acquisition profile")
    }
    /** Same ordinary E01 profile export contract generated by Files' owned
     * provider (the manifest projection exposes the policy and contract hash,
     * not the contract body). This is an E01 definition, not an E09 contract. */
    internal fun profileContract(profile:String="E01"):JSONObject{
        require(profile in setOf("E01","E02"));val code=profile.lowercase(java.util.Locale.ROOT)
        val role=JSONObject().put("semantic_id","asterion:$code/native").put("native_type","$code:native")
            .put("schema_revision","asterion.native/1").put("shape",JSONArray()).put("unit",JSONObject.NULL)
            .put("frame",JSONObject.NULL).put("orientation",JSONObject.NULL).put("range",JSONObject().put("lower",JSONObject.NULL).put("upper",JSONObject.NULL))
            .put("statuses",JSONArray(listOf("known","unknown","conflicted","inapplicable")))
        return JSONObject().put("id","asterion.$code.profile/1").put("version",1).put("owner_revision","self")
            .put("inputs",JSONObject()).put("outputs",JSONObject().put("native",role)).put("effects",JSONArray())
            .put("preconditions",JSONArray()).put("postconditions",JSONArray()).put("numeric_policy","strict-reference-v1")
            .put("fidelity",JSONObject()).put("reference_checks",JSONArray()).put("applicability","owned-$code-profile")
    }
    internal fun binding(record:JSONObject):JSONObject{
        require(record.getString("state")=="prepared")
        val frontier=record.getJSONObject("frontier");val admission=frontier.getJSONObject("admission")
        require(frontier.getBoolean("complete")&&frontier.getString("stage")=="selection-admitted"&&admission.getBoolean("complete"))
        return JSONObject().put("jobId",record.getString("id")).put("inventoryId",frontier.getJSONObject("inventory").getString("inventoryId"))
            .put("snapshotId",frontier.getString("snapshotId")).put("selectionDigest",admission.getString("digest"))
            .put("selectionCount",admission.getLong("count")).put("snapshotRevision",admission.getString("revision"))
    }
    /** The last successfully acquired sibling and exact previously learned
     * population. It can be an independently retained candidate; never invent
     * a cursor from scheduler progress or silently restart if it is missing. */
    internal data class Prior(val proof:JSONObject,val candidateSha:String?=null,val capturePin:String?=null,val targetedCourse:Boolean=true,val soundCurriculum:String?=null,val visualCurriculum:JSONObject?=null,val curriculumDeferred:Boolean=false){
        val job get()=proof.getString("job")
        val requestDigest get()=proof.getString("requestDigest")
        val creator get()=proof.getString("creatorSha")
        val namespace get()=proof.getString("sourceNamespace")
        val revision get()=proof.getString("sourceRevision")
        val target get()=proof.getString("targetNamespace")
        val inventory get()=proof.getJSONObject("construction").getString("inventoryId")
        val snapshot get()=proof.getJSONObject("construction").getString("snapshotId")
        val count get()=proof.getJSONObject("construction").getLong("selectionCount")
        val digest get()=proof.getJSONObject("construction").getString("selectionDigest")
        fun request()=JSONObject().put("job",job).put("requestDigest",requestDigest)
    }
    private fun recordedSelection(c:Context,row:JSONObject):JSONObject?=runCatching{
        val uri=Uri.parse(row.getString("grantUri"))
        if(uri.authority!=c.packageName+".artwork-training"||uri.pathSegments.size!=2)null
        else stored(c,uri.pathSegments.first()).getJSONObject("identity").optJSONObject("trainingSource")
    }.getOrNull()
    internal fun soundSelection()=JSONObject().put("kind","sound-curriculum").put("originalMimes",JSONArray(NexusNativePreparation.soundMimes)).put("eligibilityPolicy","actual-original-audio-packet-clock")
    internal fun animationSelection(c:Context)=JSONObject().put("kind","animation-curriculum").put("originalMimes",JSONArray(NexusNativePreparation.animationMimes(c))).put("eligibilityPolicy","actual-original-presentation-clock")
    private fun sameSelection(c:Context,row:JSONObject,profile:String,account:String):Boolean=
        row.optString("sourceProfile","E09")==profile&&recordedSelection(c,row)?.let{p.same(it,if(profile=="E04")animationSelection(c)else if(profile=="E05")soundSelection()else NexusArtworkTrainingFolder.selection(c,profile,account))}==true
    internal fun matchesSelection(c:Context,g:NexusNativeAcquisition.Grant,profile:String,account:String):Boolean{
        if(g.request.optString("derivative")!=profile||g.sourceProfile!=profile)return false
        val expected=if(profile=="E04")animationSelection(c)else if(profile=="E05")soundSelection()else NexusArtworkTrainingFolder.selection(c,profile,account)
        val frontiers=NexusNativeAcquisition.frontiers(c,g)
        return frontiers.length()>0&&frontiers.keys().asSequence().all{name->
            frontiers.getJSONObject(name).getJSONObject("admission").optJSONObject("artworkPartition")
                ?.optJSONObject("sourceSelection")?.let{selection->val stable=p.copy(selection);if(profile in setOf("E04","E05"))stable.remove("census");stable.remove(NexusTrainingEvidencePriority.FIELD);if(profile=="E05")stable.remove(NexusSoundReplayFocus.FIELD);if(profile=="E04"){stable.remove(NexusAnimationReplayFocus.FIELD);stable.remove("spatialTravelCurriculum");stable.remove("spatialTravelReplayCount")};p.same(stable,expected)}==true
        }
    }
    internal fun animationPriorForJob(c:Context,job:String,signal:CancellationSignal):Prior{
        val row=checkNotNull(NexusNativeAcquisitionJobs.read(c,job));require(row.optString("targetDerivative")=="E04"&&row.optString("state")=="boundary")
        val candidate=row.getJSONObject("receipt").getJSONObject("privateCandidate");require(candidate.getBoolean("signedCandidateReopened")&&candidate.getString("profile")=="E04")
        val b=candidate.getJSONObject("binding");val g=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,row,signal)
        require(b.getString("job")==g.job&&b.getString("sourceNamespace")==g.namespace&&b.getString("sourceRevision")==g.revision&&b.getString("targetNamespace")==g.request.getString("namespace"))
        val u=Uri.parse(row.getString("grantUri"));require(u.authority==c.packageName+".artwork-training"&&u.pathSegments.size==2)
        val identity=stored(c,u.pathSegments.first()).getJSONObject("identity")
        return Prior(JSONObject().put("job",g.job).put("requestDigest",b.getString("requestDigest")).put("creatorSha",identity.getString("creator"))
            .put("sourceNamespace",g.namespace).put("sourceRevision",g.revision).put("targetNamespace",g.request.getString("namespace"))
            .put("construction",p.copy(g.bindings.getJSONObject("animation"))),candidate.getString("sha256"),row.optJSONObject("preparedLibrary")?.optString("capturePin"))
    }
    internal fun prior(c:Context,account:String,capturePin:String,signal:CancellationSignal,profile:String="E01",includeCurrent:Boolean=false):Prior?{
        require(profile in setOf("E01","E02","E04","E05"))
        val latest=NexusNativeAcquisitionJobs.records(c).firstOrNull{
            it.optString("targetDerivative")==profile&&it.optJSONObject("preparedLibrary")?.optString("account")==account&&
            (includeCurrent||it.optJSONObject("preparedLibrary")?.optString("capturePin")!=capturePin||!sameSelection(c,it,profile,account))&&it.optString("state")=="boundary"&&
            it.optJSONObject("receipt")?.optString("phase")=="complete"
        }?:return if(profile=="E04")NexusSelfTraining.animationIncumbent(c)?.optString("nativeJob")?.takeIf{it.isNotBlank()}?.let{animationPriorForJob(c,it,signal)}
            else if(profile in setOf("E01","E02"))NexusInitialVisualCourse.numericalPrior(c,profile,signal)
            else if(profile=="E05")NexusInitialSoundCourse.numericalPrior(c,signal)else null
        signal.throwIfCanceled()
        val row=if(profile=="E04")NexusAnimationReplayFocus.retainedParent(c,latest,signal)else latest
        val candidate=row.getJSONObject("receipt").optJSONObject("privateCandidate")?:error("The earlier Artwork learning is retained; finish its candidate recovery before adding more originals")
        require(candidate.optBoolean("signedCandidateReopened")&&candidate.optString("profile")==profile)
        val b=candidate.getJSONObject("binding");val g=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,row,signal)
        require(b.getString("sourceNamespace")==g.namespace&&b.getString("sourceRevision")==g.revision&&b.getString("job")==g.job&&
            b.getString("targetNamespace")==g.request.getString("namespace")&&p.sha.matches(b.getString("requestDigest")))
        val u=Uri.parse(row.getString("grantUri"));val identity=if(u.authority==c.packageName+".artwork-training"&&u.pathSegments.size==2){
            stored(c,u.pathSegments.first()).getJSONObject("identity")
        }else{
            error("The previously completed training was bound to an imported source. Its actual checkpoint is retained; migrate it to the independent image source before continuing.")
        }
        val construction=g.bindings.optJSONObject("artwork")?:g.bindings.keys().asSequence().map{g.bindings.getJSONObject(it)}.distinctBy{it.getString("selectionDigest")}.singleOrNull()
            ?:error("The earlier Artwork learning has no single retained construction population")
        return Prior(JSONObject().put("job",g.job).put("requestDigest",b.getString("requestDigest")).put("creatorSha",identity.getString("creator"))
            .put("sourceNamespace",g.namespace).put("sourceRevision",g.revision).put("targetNamespace",g.request.getString("namespace"))
            .put("construction",p.copy(construction)),candidate.getString("sha256"),row.getJSONObject("preparedLibrary").getString("capturePin"),identity.has("targetedReplayCount"),row.getJSONObject("receipt").optString("soundCurriculum").takeIf{it.isNotEmpty()},
            row.getJSONObject("receipt").optJSONObject("visualCurriculum"),row.getJSONObject("receipt").optString("specialistCapacityDeferred").isNotEmpty())
    }
    /** Reuse the same exact parent at census, preparation and dispatch.
     * Ordinary background training never takes an unaccepted same-capture
     * candidate as its incumbent. An explicit Train retains its existing
     * review pathway. */
    private fun artworkAutomaticReplayCount(c:Context,prior:Prior,count:Long):Long?{
        val visual=prior.visualCurriculum
        // An actual accepted new decoder has a demonstrably new flow
        // objective; one targeted course is warranted even before this
        // different objective has comparable paired losses. Do not retry
        // a deferred resource grant or replay the completed objective.
        if(!prior.curriculumDeferred&&visual?.optString("latentSubpixelDecoder")=="exact-original-latent-subpixel-decoder/1"&&
            (visual.optString("latentDetailEndpoint")!="exact-flow-original-latent-detail-endpoint/1"||
                visual.optString("independentDetailFlow")!="exact-original-independent-detail-flow/1"||
                visual.optString("detailConditionCourse")!="exact-original-detail-coarse-condition-course/1"||
                visual.optString("detailSemanticCondition")!="exact-reviewed-semantic-detail-conditioning/1"||
                visual.optString("detailRadianceEndpoint")!="exact-original-highband-linear-light-opponent-endpoint/1"||
                visual.optString("ordinaryCompositionControls")!=NexusArtworkCompositionControls.SCHEMA||
                visual.optString("spatialRefinementCourse")!="exact-observed-spatial-parent-course/1"||
                visual.optString("detailGlobalCoordinates")!="exact-observed-global-local-detail-position/1"))
            return NexusTrainingEvidencePriority.targetedReplayCount(c,prior.job,count)
        return NexusTrainingEvidencePriority.automaticReplayCount(c,prior.job,count,!prior.targetedCourse)
    }
    private fun automaticParent(c:Context,profile:String,capture:String,prior:Prior?):Boolean{
        if(prior==null||prior.capturePin!=capture||prior.candidateSha==null||!NexusArtworkLearning.enabled(c,profile))return false
        val head=runCatching{NexusIntegratedExecutables.acceptedCorpusHead(c,profile)}.getOrNull()?:return false
        return head.sha==prior.candidateSha&&artworkAutomaticReplayCount(c,prior,prior.count)!=null
    }
    internal fun artworkCourseParent(c:Context,account:String,capture:String,signal:CancellationSignal,profile:String):Prior?{
        val explicit=NexusArtworkLearning.explicitTrain(c,profile)
        val latest=prior(c,account,capture,signal,profile,includeCurrent=true)
        if(explicit||automaticParent(c,profile,capture,latest))return latest
        return prior(c,account,capture,signal,profile)
    }
    internal fun automaticCorpusParent(c:Context,profile:String,prior:Prior):Boolean=
        prior.candidateSha!=null&&runCatching{NexusIntegratedExecutables.acceptedCorpusHead(c,profile)?.sha==prior.candidateSha}.getOrDefault(false)
    internal fun soundCurriculumNeedsUpgrade(c:Context,prior:Prior):Boolean{
        val selected=prior.soundCurriculum?:NexusIndependentSoundSeed.declaredTier(c)
        return selected in setOf("nexus.sound.studio.v7","nexus.sound.concert.v7","nexus.sound.symphonic.v7","nexus.sound.orchestral.v7",
            "nexus.sound.studio.v8","nexus.sound.concert.v8","nexus.sound.symphonic.v8","nexus.sound.orchestral.v8",
            "nexus.sound.studio.v9","nexus.sound.concert.v9","nexus.sound.symphonic.v9","nexus.sound.orchestral.v9",
            "nexus.sound.studio.v10","nexus.sound.concert.v10","nexus.sound.symphonic.v10","nexus.sound.orchestral.v10")
    }
    internal fun soundAutomaticReplayCount(c:Context,prior:Prior,count:Long,group:String?=null):Long?=
        if(soundCurriculumNeedsUpgrade(c,prior))NexusTrainingEvidencePriority.targetedReplayCount(c,prior.job,count)
        else NexusTrainingEvidencePriority.automaticReplayCount(c,prior.job,count,!prior.targetedCourse,soundGroup=group)
    internal fun exactPreparedParent(c:Context,choice:NexusLibraryPreparedTraining.Choice,prior:Prior?,signal:CancellationSignal):Boolean{
        val row=NexusLibraryPreparedTraining.read(c,choice.id)?:return false
        val grant=NexusNativeAcquisition.parse(NexusNativeMigration.readText(c,Uri.parse(row.getString("grantUri")),signal))
        val parent=grant.request.optJSONObject("incrementalParent")
        return if(prior==null)parent==null else parent!=null&&p.same(parent,prior.request())
    }
    internal fun learnedDirection(asset:JSONObject):String{
        // Match the source-derived literal direction consumed by native E01.
        // Rating, path and inventory timestamps alone do not retrain an original.
        val terms=linkedSetOf<String>()
        fun add(category:String,raw:Any?){val text=(raw as? String)?.trim()?:return;if(text.isNotEmpty()&&text.none{it.isISOControl()})terms.add("$category $text")}
        val exactTyped=asset.optJSONObject("metadata")?.optString("knowledgeStatus")=="exact-source-and-digest-bound"
        val canonical=asset.optJSONArray("canonicalAssociations")?:JSONArray()
        for((table,field,category) in listOf(Triple("fusion_image_characters","character_id","character"),Triple("fusion_image_series","series_code","series"),
            Triple("fusion_image_outfits","outfit_id","outfit"),Triple("fusion_image_artists","artist_id","artist"),Triple("fusion_image_weapons","weapon_id","object"))){
            for(i in 0 until canonical.length()){
                val r=canonical.optJSONObject(i)?:continue
                if(r.optString("scope")=="image"&&r.optString("sourceTable")==table){
                    val value=r.optJSONObject("record")?.opt(field);add(category,value)
                    if(exactTyped&&table=="fusion_image_characters")add("typed character",value)
                }
            }
        }
        val observations=asset.optJSONArray("observations")?:JSONArray()
        for(i in 0 until observations.length()){val r=observations.optJSONObject(i)?:continue
            val v=r.optJSONObject("record")?:continue
            if(NexusReviewedVisualRegion.isObservation(r)){
                val support=v.optJSONObject("source_support_json")?:continue
                if(v.optInt("positive")!=1||support.optString("sourceSha256")!=asset.optString("originalSha256"))continue
                // New or corrected exact localized owner evidence is another
                // meaningful reason to revisit this source, unlike timestamps.
                add("reviewed-region",v.optString("term")+":"+v.optString("proof")+":"+support.optString("runDigest"));continue
            }
            if(r.optString("scope")!="image")continue
            if(r.optString("sourceTable")=="fusion_image_canonical_tags"){
                add("observed tag",v.opt("tag_name"))
                // Native typed construction consumes illustration tags, not
                // character-level attributes as if they described the scene.
                // A scope correction must revisit this original even when
                // the observed literal tag spelling stays identical.
                if(exactTyped&&v.optString("tag_scope")=="illustration")add("typed scene tag",v.opt("tag_name"))
            }else if(r.optString("sourceTable")=="fusion_image_subjects"&&v.optString("status") in setOf("resolved","confirmed")){
                add("character",v.opt("resolved_character_id"))
                if(exactTyped)add("typed character",v.opt("resolved_character_id"))
            }
        }
        return p.digest(JSONArray(terms.toList()).toString())
    }
    private fun partitions(c:Context,catalogue:NexusLibraryInventory.PreparedObservation,scope:NexusCorpusConsent.Scope,prior:Prior?,profile:String):Map<String,JSONObject>?{
        val matching=NexusNativePreparation.records(c).filter{it.optString("collection")==scope.id&&it.optString("inventoryKey")==catalogue.key&&
            it.optString("reviewedInventoryId")==catalogue.id&&it.optString("state")=="prepared"&&it.optInt("artworkRecipeRevision")==NexusNativePreparation.ARTWORK_RECIPE_REVISION&&it.optString("artworkPartitionRole") in roles}
        val set=matching.groupBy{it.getJSONObject("frontier").getJSONObject("admission").getJSONObject("artworkPartition").getString("plan")}
            .values.firstOrNull{rows->rows.size==3&&rows.map{r->r.getString("artworkPartitionRole")}.toSet()==roles.toSet()&&rows.all{r->
                val witness=r.getJSONObject("frontier").getJSONObject("admission").getJSONObject("artworkPartition")
                val parent=witness.optJSONObject("incrementalParent")
                witness.optJSONObject("sourceSelection")?.let{p.same(p.copy(it).apply{remove(NexusTrainingEvidencePriority.FIELD)},NexusArtworkTrainingFolder.selection(c,profile,scope.account))}==true&&
                    (if(prior==null)parent==null else parent!=null&&p.same(parent,prior.proof))
            }}?:return null
        for(row in set)require(NexusNativePreparation.requireLiveConnection(c,row,true,catalogue.id,catalogue.capture)==scope)
        return set.associateBy{it.getString("artworkPartitionRole")}
    }
    /** A crash between retaining an approved training plan and starting
     * the native job must reopen that exact plan, not regenerate a different
     * approval from the device's now-changed storage snapshot. */
    private fun resumePrepared(c:Context,id:String,identity:JSONObject,approved:JSONObject,source:File,sourceNamespace:String,signal:CancellationSignal):Boolean{
        if(read(record(c,id))==null)return false
        val row=stored(c,id)
        require(p.same(row.getJSONObject("identity"),identity)&&p.same(row.getJSONObject("approval"),approved))
        for(part in listOf("grant","target"))document(c,id,part)
        val parsed=NexusNativeAcquisition.parse(row.getJSONObject("grant").toString())
        require(parsed.namespace==sourceNamespace&&
            parsed.revision==identity.getString("revision")&&parsed.request.getString("namespace")==identity.getString("target")&&
            parsed.request.getString("derivative")==identity.getString("sourceProfile"))
        val roster=NexusNativeAcquisition.reviewRoster(c,parsed,signal)
        val key=uri(c,id,"key");val grantUri=uri(c,id,"grant")
        val candidate=NexusLibraryPreparedTraining.materialization(c,parsed,uri(c,id,"target"),key,signal)
        if(identity.optString("trainingSource")=="local-self-laboratory"){
            NexusNativeAcquisitionJobs.enqueue(c,source,parsed,grantUri,key,emptyList(),startInBackground=true,
                reviewed=roster,signal=signal,localMaterialization=candidate,localLab=identity.getString("lab"))
        }else NexusLibraryPreparedTraining.save(c,source,parsed,grantUri,key,emptyList(),roster,signal,candidate)
        return true
    }
    /** Count the retained logical span names without reading any model bytes.
     * The native predecessor proof still validates the exact current tensor
     * and optimizer roster and hard-links only those verified bytes. Physical
     * new writes remain separately limited to actual device headroom. */
    private fun parentJournalSpanBytes(c:Context,revision:String,job:String,signal:CancellationSignal):Long{
        require(p.sha.matches(revision)&&job.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        val base=File(c.noBackupFilesDir,"asterion-native-acquisition-work").canonicalFile
        val directory=File(File(base,revision),job)
        require(directory.canonicalFile==directory.absoluteFile&&directory.isDirectory){"The actual retained numerical journal is unavailable"}
        var bytes=0L
        java.nio.file.Files.newDirectoryStream(directory.toPath(),"acquisition-span-*").use{entries->
            for(path in entries){
                signal.throwIfCanceled()
                val name=path.fileName.toString();require(name.matches(Regex("acquisition-span-[0-9a-f]{64}")))
                val file=path.toFile();require(file.canonicalFile==file.absoluteFile&&file.isFile)
                bytes=Math.addExact(bytes,file.length())
            }
        }
        return bytes
    }
    /** The exact original/media preparation is reusable across compatible
     * stage teachers and subsequent signed incremental courses. The cache
     * uses the native journal's actual metadata and physical private-storage
     * grants, never determines which originals or roles may be learned. */
    private fun preparationCache(configuration:JSONObject,store:Long,originals:Long,roles:Int,standaloneImage:Boolean=false){
        require(store>0&&originals>0&&roles>0)
        val metadata=configuration.getLong("maximumStateBytes")/2048
        // 8192 is the existing signed disposable cache wire extent. It is
        // not a corpus limit; misses/evictions execute the original teacher.
        val useful=maxOf(32L,minOf(originals,8192L)*minOf(roles,8192).toLong())
        val entries=minOf(8192L,metadata,useful)
        val bytes=store/8
        if(entries>0&&bytes>0)configuration.put("preparedObservationCache",JSONObject()
            .put("maximumEntries",entries).put("maximumBytes",bytes).apply{
                if(standaloneImage)put("projectionIdentity","standalone-image-export-content/1")
            })
    }
    private fun domainArchitectureGrant(profile:JSONObject,resources:JSONObject,store:Long):JSONObject{
        val offered=profile.getJSONObject("architectureLimits")
        val base=profile.optJSONObject("baseArchitectureLimits")?:offered
        return NexusArtworkArchitectureGrant.admitted(base,offered,resources.getLong("memory_bytes"),store)
    }
    private fun progressiveDomainGrowth(profile:JSONObject,resources:JSONObject,request:JSONObject){
        if(profile.has("baseArchitectureLimits"))
            request.put("specialistCapacityGrowth",JSONObject().put("schema","asterion.progressive-domain-specialist/2")
                .put("maximumTrainingWork",resources.getLong("work")))
    }
    private fun trust(admission:NexusNativeTaskOptions.Admission)=p.copy(admission.trust).put("resources",p.copy(admission.resources))
        .put("maximumStoreBytes",admission.maximumStoreBytes).put("maximumScratchStorageBytes",admission.maximumScratchStorageBytes)
        .put("maximumScratchWriteBytes",admission.maximumScratchWriteBytes).apply{admission.accelerationQualifications?.let{put("accelerationQualifications",p.copy(it))}}
    /** The five native learning roles consume different actual objectives on
     * the same original population. Whole corpus visits, not the initial
     * proposal references, determine the numerical training schedule. */
    internal fun plan(s:Source,trust:JSONObject,namespace:String,revision:String,target:String,job:String,receipt:String,approvedAt:Long,
                      bound:Map<String,JSONObject>,seed:Long,prior:Prior?=null,fresh:Long?=null,standalone:Boolean=false,enrollmentSuccessor:JSONObject?=null,retainedParentBytes:Long=0L,targetedReplay:Long?=null,localizedReplay:JSONObject?=null):JSONObject{
        require(bound.keys==roles.toSet()&&namespace!=target&&p.uuid.matches(namespace)&&p.uuid.matches(target)&&p.sha.matches(revision))
        val profile=s.profile;require(profile in setOf("E01","E02"));val code=profile.lowercase(java.util.Locale.ROOT)
        val stages=if(profile=="E01")this.stages else listOf("codec","realistic-image-flow","native-conditioning","edit-localization")
        val count=checkNotNull(bound["construction"]).getLong("selectionCount");require(count>0L)
        val res=trust.getJSONObject("resources");val mem=res.getLong("memory_bytes");val store=trust.getLong("maximumStoreBytes")
        val sampleBytes=mem/4;require(sampleBytes>0L&&retainedParentBytes>=0L&&(prior!=null||retainedParentBytes==0L))
        val logicalJournal=Math.addExact(store,retainedParentBytes)
        val trainingCount=if(prior==null){require(fresh==null&&targetedReplay==null);count}else{
            require(prior.namespace==namespace&&prior.target==target&&fresh!=null&&fresh in 0..count)
            require(if(fresh==0L)targetedReplay!=null&&targetedReplay in 1..count else targetedReplay==null)
            if(prior.revision!=revision){
                require(standalone&&enrollmentSuccessor!=null&&NexusImageEnrollmentSuccessor.matches(enrollmentSuccessor,profile,namespace,prior.revision,prior.creator,revision,enrollmentSuccessor.getString("successorSha")))
            }
            // Every changed/new original is first; bounded old-work replay
            // preserves existing abilities without a whole-library restart.
            if(fresh==0L)checkNotNull(targetedReplay) else Math.addExact(fresh,minOf(count-fresh,(fresh/4).coerceAtLeast(1L)))
        }
        val packedFocus=localizedReplay?.optString("focus")==NexusArtworkLocalizedReplay.FOCUS
        // Each mixed role in the signed scale-rotation/3 schedule alternates
        // overview and detail for an original by its committed epoch. An
        // initial single pass leaves half of that original's scale evidence
        // unseen by the very codec later used to create its flow targets.
        // First acquisition covers both actual scales, while fixed-scale
        // roles, retained incremental courses and focused corrections keep
        // their exact visit policies. This is coverage, not a workload cap.
        val weights=NexusArtworkVisitCoverage.weights(stages,trainingCount,prior==null,packedFocus)
        val steps=stages.fold(0L){total,role->Math.addExact(total,weights.getLong(role))}
        val corpora=JSONObject().also{j->stages.forEach{j.put(it,"artwork")}}
        val opt=s.optimizer;require(opt.getString("kind")=="adamw")
        val rate=opt.getDouble("learningRate");val decay=opt.getDouble("weightDecay");val clip=opt.getDouble("gradientClip")
        val objectives=JSONObject().put("schema","asterion.$code-native-corpus-objective/1").put("corpora",corpora).put("stageWeights",weights)
            .put("allowUnlabeled",true).put("selfSupervision",JSONObject().put("schema","asterion.$code-same-original-interventions/1").put("regions",true).put("contours",profile=="E01")
                .put("localDetail","observed-texture-residual-priority/1")
                .put("reviewedRegions","exact-owner-reviewed-region-priority/1")
                .put("orientedDetail","exact-observed-grid-dihedral/1"))
            .put("steps",steps).put("numericalSeed",seed).put("stepsPerCheckpoint",1).put("learningRate",rate).put("weightDecay",decay)
            .put("gradientClip",clip).put("maximumSampleBytes",sampleBytes).put("device","native")
        // The native preparation already combines this signed seed with
        // the actual original SHA. Keep the first view stable across
        // incremental jobs for exact reuse; later corpus epochs deliberately
        // choose other views. Numerical initialization retains the job seed.
        val visitRevision=enrollmentSuccessor?.let{proof->
            require(standalone&&proof.getString("successorRevision")==revision&&NexusImageEnrollmentSuccessor.matches(proof,profile,namespace,
                proof.getString("parentRevision"),proof.getString("parentSha"),revision,proof.getString("successorSha")))
            proof.getString("parentRevision")
        }?:revision
        val visitSeed=p.digest(JSONObject().put("schema","nexus.original-study-view/1").put("profile",profile).put("sourceRevision",visitRevision)).take(15).toLong(16)
        // The frozen codec must learn the same overview scale used by the
        // foundation flow, rather than only local detail. For each original
        // the codec and native conditioning study opposite scales, rotating
        // on the next visit. Contours/localization retain native detail.
        // No extra corpus traversal or learned model is introduced.
        val roleScales=JSONObject().also{j->stages.forEach{role->
            j.put(role,when(role){"codec","native-conditioning"->"mixed";"image-flow","realistic-image-flow"->"overview";else->"detail"})
        }}
        val original=JSONObject().put("operation",s.preparation).put("source","original")
            .put("selection",JSONObject().put("window",0).put("artworkScale","mixed").put("artworkVisitSeed",visitSeed)
                .put("artworkVisitSchedule","role-scale-rotation/3").put("artworkRoleScales",roleScales)
                .put("artworkTextureRoles",JSONArray().put("codec")).put("textureScale",2))
            .put("fields",JSONObject().put("media","/media").put("media_extent_valid","/valid").put("texture_source","/textureSource").put("texture_residual","/textureResidual").put("texture_valid","/textureValid"))
        val meta=JSONObject().put("operation",s.metadata).put("source","metadata").put("selection",JSONObject()).put("fields",JSONObject().put("artwork_metadata","/native"))
        val declaration=JSONObject().put("kind","nexus-snapshot").put("rightsReceipt",receipt).put("purposes",JSONArray().put("train_owned_candidate"))
            .put("notBefore",approvedAt/1000).put("expires",Long.MAX_VALUE).put("preparations",JSONArray().put(original).put(meta))
        fun range(v:Double)=JSONArray().put(v).put(v)
        val graph=JSONObject().put("architectureLimits",NexusArtworkArchitectureGrant.admitted(s.limits,s.enrollmentLimits,mem,store)).put("devices",JSONArray().put("native")).put(NexusTrainingAcceleration.FIELD,NexusTrainingAcceleration.MODE)
            .put("maximumSteps",steps).put("maximumSampleBytes",sampleBytes).put("maximumStages",stages.size).put("maximumScheduleWeight",steps)
            .put("learningRateRange",range(rate)).put("weightDecayRange",range(decay)).put("gradientClipRange",range(clip))
        val configuration=JSONObject().put("executionAuthorized",true).put("acquisitionAuthorized",true).put("constructionGrant",true)
            .put("corpora",JSONObject().put("artwork",declaration)).put("protectedGroups",JSONArray()).put("graphAcquisition",graph)
            .put("derivatives",JSONArray().put(profile)).put("resourceCapabilities",JSONObject()).put("maximumStateBytes",minOf(maxOf(64*MIB,mem/8),store))
            .put("maximumJournalBytes",logicalJournal).put("acquisitionRollbackGenerations",2)
        preparationCache(configuration,store,trainingCount,stages.size,standaloneImage=standalone)
        localizedReplay?.let{require(targetedReplay!=null&&it.getString("schema")==NexusArtworkLocalizedReplay.POLICY&&it.getString("sourceRevision")==revision);configuration.put("artworkLocalizedReplay",p.copy(it))}
        val evidence=JSONArray();val initialCount=if(fresh==0L)trainingCount else fresh?:count;val references=minOf(8L,initialCount)
        for(i in 0 until references)evidence.put(JSONObject().put("corpus","artwork").put("ordinal",i*(initialCount/references)+minOf(i,initialCount%references)))
        val request=JSONObject().put("derivative",profile).put("namespace",target).put("identity","Artwork").put("mode","original")
            .put("architectureOperation",s.architecture).put("constructionOperation",s.construction).put("acquisitionOperation","asterion.acquire.architecture")
            .put("architectureObjective",JSONObject().put("goals",objectives).put("constraints",JSONObject()))
            .put("constructionObjective",JSONObject().put("namespace",target).put("identity","Artwork").put("profile_contract",p.copy(s.profileContract))
                .put("export_policy",p.copy(s.exportPolicy)).put("goals",JSONObject().put("profile",profile)).put("constraints",JSONObject()).put("nativeInputs",JSONObject()))
            .put("seed",seed).put("evidence",evidence)
        prior?.let{request.put("incrementalParent",it.request())}
        if(standalone&&localizedReplay==null)request.put("specialistCapacityGrowth",JSONObject().put("schema","asterion.progressive-image-specialist/2")
            .put("maximumTrainingWork",res.getLong("work")))
        return JSONObject().put("trust",trust).put("namespace",namespace).put("revision",revision).put("acquisition",configuration).also{if(standalone)it.put("sourceProfile",profile)}
            .put("preparedBindings",JSONObject().put("artwork",bound.getValue("construction"))).put("job",job).put("request",request)
            .put("pageSize",64).put("sourceChunkBytes",MIB).put("maximumOriginalCacheBytes",store).put("maximumOriginalReadWork",res.getLong("work"))
            .put("maximumOpenOriginals",1).put("evaluationBindings",JSONObject().put("development",JSONObject().put("artwork",bound.getValue("development")))
                .put("sealed",JSONObject().put("artwork",bound.getValue("sealed"))))
    }
    /** Exact geometry role declarations are taken from the reopened signed
     * independent source, never constructed from a caller-authored graph. */
    @Synchronized fun prepareGeometry(c:Context,scope:NexusCorpusConsent.Scope,catalogue:NexusLibraryInventory.PreparedObservation?,
        seed:NexusIndependentGeometrySeed.Edition,bound:Map<String,Map<String,JSONObject>>,signal:CancellationSignal,lab:JSONObject?=null,labApproval:JSONObject?=null,labPrior:JSONObject?=null,labFocus:JSONObject?=null):State{
        require((lab==null)==(labApproval==null))
        if(labFocus!=null)require(lab!=null&&labPrior!=null&&labFocus.getString("schema")=="e03.source-bound-local-defect-focus/1"&&
            labFocus.getString("parentJob")==labPrior.getString("job")&&labFocus.getString("parentRequest")==labPrior.getString("requestDigest")&&
            labFocus.getBoolean("developmentOnly")&&!labFocus.getBoolean("sealedUsedForTraining"))
        val approved=if(lab==null)consent(c,scope.account,"E03")?:return State.NO_CONSENT else checkNotNull(labApproval).also{
            val body=verified(it);require(scope.kind=="registry-all"&&body.getString("source")=="local-self-laboratory"&&
                body.getString("profile")=="E03"&&lab.getString("approval")==p.digest(body))
        }
        val requestedAt=verified(approved).getLong("requestedAt")
        val recipes=seed.profile.getJSONObject("rolePreparations");val stages=listOf("geometry","reference-reconstruction","native-surface","solid-depth-construction","reference-correspondence","native-conditioning","surface-codec","surface-flow")
        val courseRoles=NexusGeometryRoleAssignment.focusedCourseRoles(labFocus)?:stages.toSet()
        require(bound.keys==courseRoles&&recipes.keys().asSequence().toSet()==stages.toSet()&&bound.values.all{it.keys==roles.toSet()})
        val keys=seed.admission.trust.getJSONObject("trustedKeys").getJSONArray(seed.namespace);require(keys.length()==1)
        val signer=keys.getString(0);require(NexusExecutableKeys.retainedPublicKey(c)==signer)
        val target=NexusIntegratedExecutables.identity(c,"E03")
        // A source curriculum upgrade is not a new numerical model.
        // Prefer the explicitly accepted self-lab parent; otherwise use
        // an actually completed retained acquisition from this source lineage.
        val bridge=seed.enrollmentSuccessor
        val candidates=NexusNativeAcquisitionJobs.records(c).filter{
            it.optString("targetDerivative")=="E03"&&it.optString("state")=="boundary"&&it.optJSONObject("receipt")?.optString("phase")=="complete"
        }
        // Every ordinary Geometry continuation must preserve its best
        // actual prior numerical state, not only one-time source migrations.
        // Match the exact accepted serving artifact to the retained native
        // candidate journal; never substitute an unrelated newer attempt.
        val accepted=if(labPrior==null)NexusIntegratedExecutables.acceptedCorpusHead(c,"E03")else null
        val acceptedParent=accepted?.let{head->
            val old=candidates.firstOrNull{r->r.optJSONObject("receipt")?.optJSONObject("privateCandidate")?.let{candidate->
                candidate.optBoolean("signedCandidateReopened")&&candidate.optString("profile")=="E03"&&
                    candidate.optString("sha256")==head.sha
            }==true}?:error("The accepted Geometry numerical journal is unavailable. Recover the exact parent before continuing learning.")
            val binding=old.getJSONObject("receipt").getJSONObject("privateCandidate").getJSONObject("binding")
            JSONObject().put("job",binding.getString("job")).put("requestDigest",binding.getString("requestDigest"))
        }
        var parentRequest=labPrior?:acceptedParent?:NexusSelfTraining.geometryIncumbent(c)?.optJSONObject("acquisition")
        var parentRevision:String?=null
        if(parentRequest!=null||bridge!=null){
            val old=if(parentRequest!=null)candidates.firstOrNull{r->
                r.optJSONObject("receipt")?.optJSONObject("privateCandidate")?.optJSONObject("binding")?.let{
                    it.optString("job")==parentRequest?.optString("job")&&it.optString("requestDigest")==parentRequest?.optString("requestDigest")
                }==true
            }?:error("The actual retained Geometry numerical parent is unavailable")else candidates.firstOrNull{r->
                r.optJSONObject("receipt")?.optJSONObject("privateCandidate")?.optJSONObject("binding")?.let{
                    it.optString("sourceNamespace")==seed.namespace&&it.optString("sourceRevision") in setOf(seed.revision,bridge?.optString("parentRevision"))
                }==true
            }
            if(old!=null){
                val binding=old.getJSONObject("receipt").getJSONObject("privateCandidate").getJSONObject("binding")
                val g=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,old,signal)
                require(g.namespace==seed.namespace&&g.sourceProfile=="E03"&&g.request.getString("namespace")==target&&
                    binding.getString("job")==g.job&&binding.getString("sourceRevision")==g.revision&&binding.getString("sourceNamespace")==g.namespace)
                if(g.revision!=seed.revision){
                    val u=Uri.parse(old.getString("grantUri"));require(u.authority==c.packageName+".artwork-training"&&u.pathSegments.size==2)
                    val previousSha=stored(c,u.pathSegments.first()).getJSONObject("identity").getString("creator")
                    require(bridge!=null&&NexusIndependentGeometrySeed.matchesEnrollment(bridge,seed.namespace,g.revision,previousSha,seed.revision,seed.sha))
                }
                parentRevision=g.revision
                parentRequest=JSONObject().put("job",g.job).put("requestDigest",binding.getString("requestDigest"))
            }
        }
        val sourceTransition=parentRevision!=null&&parentRevision!=seed.revision
        require(!sourceTransition||labFocus==null){"A new original hierarchy curriculum needs the full role course; previous local correction remains retained"}
        val bindings=JSONObject();val development=JSONObject();val sealed=JSONObject();val declarations=JSONObject();val corpora=JSONObject();val evidence=JSONArray()
        for(stage in stages)corpora.put(stage,stage) // complete signed graph vocabulary, not a grant to omitted sources
        for(stage in stages.filter{it in courseRoles}){val banks=bound.getValue(stage);val construction=banks.getValue("construction");bindings.put(stage,construction);development.put(stage,banks.getValue("development"));sealed.put(stage,banks.getValue("sealed"))
            evidence.put(JSONObject().put("corpus",stage).put("ordinal",0))
            declarations.put(stage,JSONObject().put("kind","nexus-snapshot").put("rightsReceipt",p.digest(approved)).put("purposes",JSONArray().put("train_owned_candidate"))
                .put("notBefore",requestedAt/1000).put("expires",Long.MAX_VALUE).put("preparations",JSONArray(recipes.getJSONArray(stage).toString())))
        }
        val identity=JSONObject().put("schema",RECORD).put("sourceProfile","E03").put("approval",p.digest(approved)).put("account",scope.account)
            .put("capture",if(lab==null)NexusLibraryPreparedTraining.capture(scope,checkNotNull(catalogue)).capturePin else p.digest(lab)).put("creator",seed.sha).put("revision",seed.revision).put("signer",signer).put("target",target)
            .put("construction",bindings).put("development",development).put("sealed",sealed)
        if(lab!=null)identity.put("trainingSource","local-self-laboratory").put("lab",verified(approved).getString("lab"))
        if(parentRequest!=null)identity.put("incrementalParent",parentRequest)
        if(sourceTransition)identity.put("sourceEnrollmentSuccessor",bridge)
        if(labFocus!=null)identity.put("geometryLabFocus",labFocus).put("geometryFocusedCourse","geometry-retained-bank-active-role-only/1").put("geometryFocusedSourceRoles",JSONArray(courseRoles.sorted()))
        val roleBalanced=lab==null&&labFocus==null
        if(roleBalanced)identity.put("geometryRoleCoverage","exact-role-population-single-pass/1")
        if(roleBalanced&&parentRequest!=null)identity.put("geometryRetainedMaterialFlow","geometry-retained-material-codec/1")
        val id=p.digest(identity);val job="geometry-"+id;val family=NexusAcquisitionReceipts.identity(seed.namespace,seed.revision,job,seed.file.name)
        if(NexusNativeAcquisitionJobs.hasTrainingHistory(c,family))return State.ALREADY_STARTED
        if(resumePrepared(c,id,identity,approved,seed.file,seed.namespace,signal))return State.PREPARED
        val trust=trust(seed.admission);val resources=trust.getJSONObject("resources");val store=trust.getLong("maximumStoreBytes");val sampleBytes=resources.getLong("memory_bytes")/4
        val logicalJournal=Math.addExact(store,parentRequest?.getString("job")?.let{parentJournalSpanBytes(c,checkNotNull(parentRevision),it,signal)}?:0L)
        // An ordinary original course visits each independently admitted
        // role's actual source population once. Previously the largest
        // population forced smaller texture/rig roles to repeat many times.
        // Authored local exercises and diagnosed corrective work retain
        // their independently qualified course policy.
        val steps=if(roleBalanced)stages.fold(0L){sum,stage->Math.addExact(sum,bindings.getJSONObject(stage).getLong("selectionCount"))}
            else Math.multiplyExact(Math.multiplyExact(courseRoles.maxOf{bindings.getJSONObject(it).getLong("selectionCount")},stages.size.toLong()),if(labFocus!=null)1L else 4L)
        val optimizer=seed.profile.getJSONObject("optimizer");require(optimizer.getString("kind")=="adamw")
        val rate=optimizer.getDouble("learningRate");val decay=optimizer.getDouble("weightDecay");val clip=optimizer.getDouble("gradientClip");val numericalSeed=id.take(15).toLong(16)
        fun range(v:Double)=JSONArray().put(v).put(v)
        val configuration=JSONObject().put("executionAuthorized",true).put("acquisitionAuthorized",true).put("constructionGrant",true).put("corpora",declarations).put("protectedGroups",JSONArray())
            .put("graphAcquisition",JSONObject().put("architectureLimits",domainArchitectureGrant(seed.profile,resources,store)).put("devices",JSONArray().put("native")).put(NexusTrainingAcceleration.FIELD,NexusTrainingAcceleration.MODE)
                .put("maximumSteps",steps).put("maximumSampleBytes",sampleBytes).put("maximumStages",stages.size).put("maximumScheduleWeight",if(seed.profile.has("baseArchitectureLimits")||labFocus!=null||roleBalanced)steps else stages.size.toLong())
                .put("learningRateRange",range(rate)).put("weightDecayRange",range(decay)).put("gradientClipRange",range(clip)))
            .put("derivatives",JSONArray().put("E03")).put("resourceCapabilities",JSONObject()).put("maximumStateBytes",minOf(maxOf(64*MIB,resources.getLong("memory_bytes")/8),store)).put("maximumJournalBytes",logicalJournal).put("acquisitionRollbackGenerations",2)
        preparationCache(configuration,store,courseRoles.maxOf{bindings.getJSONObject(it).getLong("selectionCount")},stages.size)
        val goals=JSONObject().put("schema","asterion.e03-native-corpus-objective/1").put("corpora",corpora).put("steps",steps).put("numericalSeed",numericalSeed).put("stepsPerCheckpoint",1)
            .put("learningRate",rate).put("weightDecay",decay).put("gradientClip",clip).put("maximumSampleBytes",sampleBytes).put("device","native")
        if(roleBalanced)goals.put("geometryRoleCoverage","exact-role-population-single-pass/1")
        if(roleBalanced&&parentRequest!=null)goals.put("geometryRetainedMaterialFlow","geometry-retained-material-codec/1")
        if(labFocus!=null)goals.put("geometryFocusedCourse","geometry-retained-bank-active-role-only/1").put("geometryFocusedSourceRoles",JSONArray(courseRoles.sorted()))
        val request=JSONObject().put("derivative","E03").put("namespace",target).put("identity","Geometry").put("mode","original")
            .put("architectureOperation",seed.profile.getString("architecture")).put("constructionOperation",seed.profile.getString("construction")).put("acquisitionOperation","asterion.acquire.architecture")
            .put("architectureObjective",JSONObject().put("goals",goals).put("constraints",JSONObject())).put("constructionObjective",JSONObject().put("namespace",target).put("identity","Geometry")
                .put("profile_contract",seed.profile.getJSONObject("profileContract")).put("export_policy",seed.profile.getJSONObject("exportPolicy")).put("goals",JSONObject().put("profile","E03")).put("constraints",JSONObject()).put("nativeInputs",JSONObject()))
            .put("seed",numericalSeed).put("evidence",evidence)
        if(parentRequest!=null)request.put("incrementalParent",parentRequest)
        if(labFocus!=null)request.put("geometryLabFocus",labFocus)else progressiveDomainGrowth(seed.profile,resources,request)
        val grant=JSONObject().put("trust",trust).put("namespace",seed.namespace).put("revision",seed.revision).put("acquisition",configuration).put("sourceProfile","E03")
            .put("preparedBindings",bindings).put("job",job).put("request",request).put("pageSize",64).put("sourceChunkBytes",MIB)
            .put("maximumOriginalCacheBytes",store).put("maximumOriginalReadWork",resources.getLong("work")).put("maximumOpenOriginals",1)
            .put("evaluationBindings",JSONObject().put("development",development).put("sealed",sealed))
        val material=JSONObject().put("privateMaterializationGrant",true).put("namespace",target).put("profile","E03").put("trust",JSONObject().put("trustedKeys",JSONObject().put(target,JSONArray().put(signer))))
            .put("maximumCandidateBytes",seed.admission.maximumStoreBytes).put("authorityEpoch",requestedAt)
        val row=JSONObject().put("schema",RECORD).put("id",id).put("identity",identity).put("approval",approved).put("grant",grant).put("grantDigest",p.digest(grant)).put("target",material).put("targetDigest",p.digest(material))
        val dir=directory(c,id);check(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        val previous=read(record(c,id));if(previous!=null)require(p.same(previous,row))else{write(AtomicFile(partFile(c,id,"grant")),grant);write(AtomicFile(partFile(c,id,"target")),material);write(record(c,id),row)}
        val parsed=NexusNativeAcquisition.parse(grant.toString());val roster=NexusNativeAcquisition.reviewRoster(c,parsed,signal);val key=uri(c,id,"key");val grantUri=uri(c,id,"grant")
        val candidate=NexusLibraryPreparedTraining.materialization(c,parsed,uri(c,id,"target"),key,signal)
        if(lab==null)NexusLibraryPreparedTraining.save(c,seed.file,parsed,grantUri,key,emptyList(),roster,signal,candidate)
        else NexusNativeAcquisitionJobs.enqueue(c,seed.file,parsed,grantUri,key,emptyList(),startInBackground=true,
            reviewed=roster,signal=signal,localMaterialization=candidate,localLab=verified(approved).getString("lab"))
        return State.PREPARED
    }

    @Synchronized fun prepareAnimation(c:Context,scope:NexusCorpusConsent.Scope,catalogue:NexusLibraryInventory.PreparedObservation?,
        seed:NexusIndependentAnimationSeed.Edition,bound:Map<String,JSONObject>,signal:CancellationSignal,prior:Prior?=null,automatic:Boolean=false,lab:JSONObject?=null,labApproval:JSONObject?=null):State{
        require((lab==null)==(labApproval==null))
        val approved=if(lab==null)consent(c,scope.account,"E04")?:return State.NO_CONSENT else checkNotNull(labApproval).also{
            val body=verified(it);require(scope.kind=="registry-all"&&body.getString("source")=="local-self-laboratory"&&
                body.getString("profile")=="E04"&&lab.getString("approval")==p.digest(body))
        }
        val requestedAt=verified(approved).getLong("requestedAt")
        val stages=listOf("temporal-codec","temporal-flow","native-conditioning","spatial-motion","spatial-construction","artwork-correspondence","edit-localization")
        require(bound.keys==roles.toSet())
        val keys=seed.admission.trust.getJSONObject("trustedKeys").getJSONArray(seed.namespace);require(keys.length()==1)
        val signer=keys.getString(0);require(NexusExecutableKeys.retainedPublicKey(c)==signer)
        val bridge=seed.enrollmentSuccessor?.takeIf{prior!=null&&prior.revision!=seed.revision}
        if(prior!=null)require(prior.namespace==seed.namespace&&(
            prior.revision==seed.revision&&prior.creator==seed.sha||bridge!=null&&NexusIndependentAnimationSeed.matchesEnrollment(
                bridge,seed.namespace,prior.revision,prior.creator,seed.revision,seed.sha))){"The earlier animation checkpoint has a different signed topology"}
        val target=prior?.target?:NexusIntegratedExecutables.identity(c,"E04")
        val bindings=JSONObject().put("animation",bound.getValue("construction"))
        val development=JSONObject().put("animation",bound.getValue("development"))
        val sealed=JSONObject().put("animation",bound.getValue("sealed"))
        val corpora=JSONObject().also{j->stages.forEach{j.put(it,"animation")}}
        val count=bound.getValue("construction").getLong("selectionCount");require(count>0)
        val partition=checkNotNull(NexusNativePreparation.read(c,bound.getValue("construction").getString("jobId")))
            .getJSONObject("frontier").getJSONObject("admission").getJSONObject("artworkPartition")
        val fresh=if(prior==null)count else partition.getLong("freshConstructionCount")
        val sourceSelection=partition.optJSONObject("sourceSelection")
        val travelCourse=bridge!=null&&sourceSelection?.optBoolean("spatialTravelCurriculum")==true
        val spatialReplay=if(travelCourse)sourceSelection!!.getLong("spatialTravelReplayCount").also{require(it in 0..count-fresh)}else 0L
        val focus=if(lab==null&&fresh==0L&&prior!=null&&bridge==null)partition.optJSONObject("sourceSelection")?.optJSONObject(NexusAnimationReplayFocus.FIELD)else null
        if(focus!=null){val parent=checkNotNull(prior);require(focus.getString("parentJob")==parent.job&&focus.getString("parentRequestDigest")==parent.requestDigest)}
        val group=focus?.getString("group")
        val targeted=if(lab!=null&&fresh==0L)count else if(fresh==0L&&spatialReplay>0)spatialReplay else if(fresh==0L)prior?.let{if(automatic)NexusTrainingEvidencePriority.automaticReplayCount(c,it.job,count,!it.targetedCourse,animationGroup=group) else NexusTrainingEvidencePriority.targetedReplayCount(c,it.job,count,animationGroup=group)}?:return State.NO_NEW_ORIGINALS else null
        val observedCount=targeted?:fresh
        val evidence=JSONArray();val references=minOf(8L,observedCount)
        for(i in 0 until references)evidence.put(JSONObject().put("corpus","animation").put("ordinal",i*(observedCount/references)+minOf(i,observedCount%references)))
        val original=JSONObject().put("operation",seed.profile.getString("preparation")).put("source","original")
            .put("selection",JSONObject().put("animationVisit",0).put("animationVisitSchedule","per-corpus-epoch").apply{if(travelCourse)put("animationTravelCourse",true)})
            .put("fields",JSONObject().put("media","/media").put("valid","/valid"))
        val metadata=JSONObject().put("operation",seed.profile.getString("metadataPreparation")).put("source","metadata")
            .put("selection",JSONObject()).put("fields",JSONObject().put("animation_metadata","/native"))
        val declarations=JSONObject().put("animation",JSONObject().put("kind","nexus-snapshot").put("rightsReceipt",p.digest(approved))
            .put("purposes",JSONArray().put("train_owned_candidate")).put("notBefore",requestedAt/1000).put("expires",Long.MAX_VALUE)
            .put("preparations",JSONArray().put(original).put(metadata)))
        val identity=JSONObject().put("schema",RECORD).put("sourceProfile","E04").put("approval",p.digest(approved)).put("account",scope.account)
            .put("capture",if(lab==null)NexusLibraryPreparedTraining.capture(scope,checkNotNull(catalogue)).capturePin else p.digest(lab)).put("creator",seed.sha).put("revision",seed.revision).put("signer",signer).put("target",target)
            .put("construction",bindings).put("development",development).put("sealed",sealed).put("trainingSource",animationSelection(c)).put("animationCurriculumRevision",3)
        if(lab!=null)identity.put("trainingSource","local-self-laboratory").put("lab",verified(approved).getString("lab"))
        if(prior!=null)identity.put("incrementalParent",prior.proof).put("freshConstructionCount",fresh)
        if(bridge!=null)identity.put("sourceEnrollmentSuccessor",bridge)
        if(travelCourse)identity.put("spatialTravelReplayCount",spatialReplay)
        if(targeted!=null)identity.put("targetedReplayCount",targeted)
        if(focus!=null)identity.put(NexusAnimationReplayFocus.FIELD,focus)
        val id=p.digest(identity);val job="animation-"+id;val family=NexusAcquisitionReceipts.identity(seed.namespace,seed.revision,job,seed.file.name)
        if(NexusNativeAcquisitionJobs.hasTrainingHistory(c,family))return State.ALREADY_STARTED
        if(resumePrepared(c,id,identity,approved,seed.file,seed.namespace,signal))return State.PREPARED
        val trust=trust(seed.admission);val resources=trust.getJSONObject("resources");val store=trust.getLong("maximumStoreBytes");val sampleBytes=resources.getLong("memory_bytes")/4
        val logicalJournal=Math.addExact(store,prior?.job?.let{parentJournalSpanBytes(c,prior?.revision?:seed.revision,it,signal)}?:0L)
        // Continue the learned Adam state with every newly admitted work and
        // bounded replay from the existing construction population. Do not
        // revisit the whole video library on every incremental training run.
        val trainingCount=if(prior==null)count else targeted?:Math.addExact(fresh,if(travelCourse)spatialReplay else minOf(count-fresh,(fresh/4).coerceAtLeast(1L)))
        val steps=if(group==null)Math.multiplyExact(Math.multiplyExact(trainingCount,stages.size.toLong()),if(lab!=null)2L else 1L)else NexusAnimationReplayFocus.steps(trainingCount,group)
        val optimizer=seed.profile.getJSONObject("optimizer");require(optimizer.getString("kind")=="adamw")
        val rate=optimizer.getDouble("learningRate");val decay=optimizer.getDouble("weightDecay");val clip=optimizer.getDouble("gradientClip");val numericalSeed=id.take(15).toLong(16)
        fun range(v:Double)=JSONArray().put(v).put(v)
        val configuration=JSONObject().put("executionAuthorized",true).put("acquisitionAuthorized",true).put("constructionGrant",true).put("corpora",declarations).put("protectedGroups",JSONArray())
            .put("graphAcquisition",JSONObject().put("architectureLimits",domainArchitectureGrant(seed.profile,resources,store)).put("devices",JSONArray().put("native")).put(NexusTrainingAcceleration.FIELD,NexusTrainingAcceleration.MODE)
                .put("maximumSteps",steps).put("maximumSampleBytes",sampleBytes).put("maximumStages",stages.size).put("maximumScheduleWeight",if(focus!=null||seed.profile.has("baseArchitectureLimits"))steps else stages.size.toLong())
                .put("learningRateRange",range(rate)).put("weightDecayRange",range(decay)).put("gradientClipRange",range(clip)))
            .put("derivatives",JSONArray().put("E04")).put("resourceCapabilities",JSONObject()).put("maximumStateBytes",minOf(maxOf(64*MIB,resources.getLong("memory_bytes")/8),store)).put("maximumJournalBytes",logicalJournal).put("acquisitionRollbackGenerations",2)
        // A stage-major video course revisits the same prepared original in
        // several independent teachers. Allocate a disposable signed cache
        // according to the actual course, metadata and retained disk grant.
        // Missing/evicted slots still execute the original full teacher.
        preparationCache(configuration,store,trainingCount,stages.size+1)
        val goals=JSONObject().put("schema","asterion.e04-native-corpus-objective/1")
            .put("animationCausalMotionGraph","observed-reciprocal-causal-motion-regions/1").put("corpora",corpora).put("steps",steps).put("numericalSeed",numericalSeed).put("stepsPerCheckpoint",1)
            .put("learningRate",rate).put("weightDecay",decay).put("gradientClip",clip).put("maximumSampleBytes",sampleBytes).put("device","native")
        val request=JSONObject().put("derivative","E04").put("namespace",target).put("identity","Animation").put("mode","original")
            .put("architectureOperation",seed.profile.getString("architecture")).put("constructionOperation",seed.profile.getString("construction")).put("acquisitionOperation","asterion.acquire.architecture")
            .put("architectureObjective",JSONObject().put("goals",goals).put("constraints",JSONObject())).put("constructionObjective",JSONObject().put("namespace",target).put("identity","Animation")
                .put("profile_contract",seed.profile.getJSONObject("profileContract")).put("export_policy",seed.profile.getJSONObject("exportPolicy")).put("goals",JSONObject().put("profile","E04")).put("constraints",JSONObject()).put("nativeInputs",JSONObject()))
            .put("seed",numericalSeed).put("evidence",evidence)
        prior?.let{request.put("incrementalParent",it.request())}
        if(focus==null)progressiveDomainGrowth(seed.profile,resources,request)
        else request.put(NexusAnimationReplayFocus.FIELD,p.copy(focus).put("replayOriginals",checkNotNull(targeted)).put("freshOriginals",fresh)
            .put("constructionSelectionDigest",bound.getValue("construction").getString("selectionDigest")))
        val grant=JSONObject().put("trust",trust).put("namespace",seed.namespace).put("revision",seed.revision).put("acquisition",configuration).put("sourceProfile","E04")
            .put("preparedBindings",bindings).put("job",job).put("request",request).put("pageSize",64).put("sourceChunkBytes",MIB)
            .put("maximumOriginalCacheBytes",store).put("maximumOriginalReadWork",resources.getLong("work")).put("maximumOpenOriginals",1)
            .put("evaluationBindings",JSONObject().put("development",development).put("sealed",sealed))
        val material=JSONObject().put("privateMaterializationGrant",true).put("namespace",target).put("profile","E04").put("trust",JSONObject().put("trustedKeys",JSONObject().put(target,JSONArray().put(signer))))
            .put("maximumCandidateBytes",seed.admission.maximumStoreBytes).put("authorityEpoch",requestedAt)
        val row=JSONObject().put("schema",RECORD).put("id",id).put("identity",identity).put("approval",approved).put("grant",grant).put("grantDigest",p.digest(grant)).put("target",material).put("targetDigest",p.digest(material))
        val dir=directory(c,id);check(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        val previous=read(record(c,id));if(previous!=null)require(p.same(previous,row))else{write(AtomicFile(partFile(c,id,"grant")),grant);write(AtomicFile(partFile(c,id,"target")),material);write(record(c,id),row)}
        val parsed=NexusNativeAcquisition.parse(grant.toString());val roster=NexusNativeAcquisition.reviewRoster(c,parsed,signal);val key=uri(c,id,"key");val grantUri=uri(c,id,"grant")
        val candidate=NexusLibraryPreparedTraining.materialization(c,parsed,uri(c,id,"target"),key,signal)
        if(lab==null)NexusLibraryPreparedTraining.save(c,seed.file,parsed,grantUri,key,emptyList(),roster,signal,candidate)
        else NexusNativeAcquisitionJobs.enqueue(c,seed.file,parsed,grantUri,key,emptyList(),startInBackground=true,
            reviewed=roster,signal=signal,localMaterialization=candidate,localLab=verified(approved).getString("lab"))
        return State.PREPARED
    }

    @Synchronized fun prepareSound(c:Context,scope:NexusCorpusConsent.Scope,catalogue:NexusLibraryInventory.PreparedObservation?,
        seed:NexusIndependentSoundSeed.Edition,bound:Map<String,JSONObject>,signal:CancellationSignal,prior:Prior?=null,automatic:Boolean=false,lab:JSONObject?=null,labApproval:JSONObject?=null):State{
        require((lab==null)==(labApproval==null))
        val approved=if(lab==null)consent(c,scope.account,"E05")?:return State.NO_CONSENT else checkNotNull(labApproval).also{
            val body=verified(it);require(prior==null&&scope.kind=="registry-all"&&body.getString("source")=="local-self-laboratory"&&
                body.getString("profile")=="E05"&&body.getString("neutralSoundCorpus")==NexusNeutralSoundDataset.SHA&&
                lab.getString("approval")==p.digest(body)&&NexusNeutralSoundDataset.matches(c,lab))
        }
        val requestedAt=verified(approved).getLong("requestedAt")
        val stages=listOf("sound-structure","long-form-sound","audio-codec","audio-flow","audio-continuation","native-conditioning")
        require(bound.keys==roles.toSet())
        val keys=seed.admission.trust.getJSONObject("trustedKeys").getJSONArray(seed.namespace);require(keys.length()==1)
        val signer=keys.getString(0);require(NexusExecutableKeys.retainedPublicKey(c)==signer)
        if(prior!=null)require(prior.namespace==seed.namespace&&prior.revision==seed.revision&&prior.creator==seed.sha){"The earlier sound checkpoint has a different signed topology"}
        val target=prior?.target?:NexusIntegratedExecutables.identity(c,"E05")
        val bindings=JSONObject().put("sound",bound.getValue("construction"))
        val development=JSONObject().put("sound",bound.getValue("development"))
        val sealed=JSONObject().put("sound",bound.getValue("sealed"))
        val corpora=JSONObject().also{j->stages.forEach{j.put(it,"sound")}}
        val count=bound.getValue("construction").getLong("selectionCount");require(count>0)
        val partition=checkNotNull(NexusNativePreparation.read(c,bound.getValue("construction").getString("jobId")))
            .getJSONObject("frontier").getJSONObject("admission").getJSONObject("artworkPartition")
        if(lab!=null){
            val expected=NexusNeutralSoundDataset.selection(lab)
            for(role in roles){
                val job=checkNotNull(NexusNativePreparation.read(c,bound.getValue(role).getString("jobId")))
                require(job.optString("artworkPartitionRole")==role&&p.same(job.getJSONObject("neutralSoundPopulation"),lab))
                val selection=job.getJSONObject("frontier").getJSONObject("admission").getJSONObject("artworkPartition").getJSONObject("sourceSelection")
                require(p.same(p.copy(selection).apply{remove("census")},expected)&&p.sha.matches(selection.getString("census")))
            }
        }
        val fresh=if(prior==null)count else partition.getLong("freshConstructionCount")
        // The exact partition pin preserves the selected replay ordering; no
        // focused optimizer course when new recordings still need all roles.
        val focus=if(fresh==0L&&prior!=null)partition.optJSONObject("sourceSelection")?.optJSONObject(NexusSoundReplayFocus.FIELD)else null
        val group=focus?.getString("group")
        val targeted=if(fresh==0L)prior?.let{if(automatic)soundAutomaticReplayCount(c,it,count,group) else NexusTrainingEvidencePriority.targetedReplayCount(c,it.job,count,group)}?:return State.NO_NEW_ORIGINALS else null
        val observedCount=targeted?:fresh
        val evidence=JSONArray();val references=minOf(8L,observedCount)
        for(i in 0 until references)evidence.put(JSONObject().put("corpus","sound").put("ordinal",i*(observedCount/references)+minOf(i,observedCount%references)))
        val original=JSONObject().put("operation",seed.profile.getString("preparation")).put("source","original")
            .put("selection",JSONObject().put("soundVisit",0).put("soundVisitSchedule","per-corpus-epoch"))
            .put("fields",JSONObject().put("media","/media").put("valid","/valid"))
        val metadata=JSONObject().put("operation",seed.profile.getString("metadataPreparation")).put("source","metadata")
            .put("selection",JSONObject()).put("fields",JSONObject().put("sound_metadata","/native"))
        val declarations=JSONObject().put("sound",JSONObject().put("kind","nexus-snapshot").put("rightsReceipt",p.digest(approved))
            .put("purposes",JSONArray().put("train_owned_candidate")).put("notBefore",requestedAt/1000).put("expires",Long.MAX_VALUE)
            .put("preparations",JSONArray().put(original).put(metadata)))
        val identity=JSONObject().put("schema",RECORD).put("sourceProfile","E05").put("approval",p.digest(approved)).put("account",scope.account)
            .put("capture",if(lab==null)NexusLibraryPreparedTraining.capture(scope,checkNotNull(catalogue)).capturePin else p.digest(lab)).put("creator",seed.sha).put("revision",seed.revision).put("signer",signer).put("target",target)
            .put("construction",bindings).put("development",development).put("sealed",sealed).put("trainingSource",if(lab==null)soundSelection() else "local-self-laboratory").put("soundCurriculumRevision",2)
        if(lab!=null)identity.put("lab",verified(approved).getString("lab")).put("neutralSoundCorpus",NexusNeutralSoundDataset.SHA)
        if(prior!=null)identity.put("incrementalParent",prior.proof).put("freshConstructionCount",fresh)
        if(targeted!=null)identity.put("targetedReplayCount",targeted)
        if(focus!=null)identity.put(NexusSoundReplayFocus.FIELD,focus)
        val id=p.digest(identity);val job="sound-"+id;val family=NexusAcquisitionReceipts.identity(seed.namespace,seed.revision,job,seed.file.name)
        if(NexusNativeAcquisitionJobs.hasTrainingHistory(c,family))return State.ALREADY_STARTED
        if(resumePrepared(c,id,identity,approved,seed.file,seed.namespace,signal))return State.PREPARED
        val trust=trust(seed.admission);val resources=trust.getJSONObject("resources");val store=trust.getLong("maximumStoreBytes");val sampleBytes=resources.getLong("memory_bytes")/4
        val logicalJournal=Math.addExact(store,prior?.job?.let{parentJournalSpanBytes(c,prior?.revision?:seed.revision,it,signal)}?:0L)
        // Continue the learned Adam state with every newly admitted work and
        // bounded replay from the existing construction population. Do not
        // revisit the whole audio library on every incremental training run.
        val trainingCount=if(prior==null)count else targeted?:Math.addExact(fresh,minOf(count-fresh,(fresh/4).coerceAtLeast(1L)))
        val steps=if(group==null)Math.multiplyExact(trainingCount,stages.size.toLong())else NexusSoundReplayFocus.steps(trainingCount,group)
        val optimizer=seed.profile.getJSONObject("optimizer");require(optimizer.getString("kind")=="adamw")
        val rate=optimizer.getDouble("learningRate");val decay=optimizer.getDouble("weightDecay");val clip=optimizer.getDouble("gradientClip");val numericalSeed=id.take(15).toLong(16)
        fun range(v:Double)=JSONArray().put(v).put(v)
        val configuration=JSONObject().put("executionAuthorized",true).put("acquisitionAuthorized",true).put("constructionGrant",true).put("corpora",declarations).put("protectedGroups",JSONArray())
            .put("graphAcquisition",JSONObject().put("architectureLimits",domainArchitectureGrant(seed.profile,resources,store)).put("devices",JSONArray().put("native")).put(NexusTrainingAcceleration.FIELD,NexusTrainingAcceleration.MODE)
                .put("maximumSteps",steps).put("maximumSampleBytes",sampleBytes).put("maximumStages",stages.size).put("maximumScheduleWeight",if(focus!=null||seed.profile.has("baseArchitectureLimits"))steps else stages.size.toLong())
                .put("learningRateRange",range(rate)).put("weightDecayRange",range(decay)).put("gradientClipRange",range(clip)))
            .put("derivatives",JSONArray().put("E05")).put("resourceCapabilities",JSONObject()).put("maximumStateBytes",minOf(maxOf(64*MIB,resources.getLong("memory_bytes")/8),store)).put("maximumJournalBytes",logicalJournal).put("acquisitionRollbackGenerations",2)
        preparationCache(configuration,store,trainingCount,stages.size)
        val goals=JSONObject().put("schema","asterion.e05-native-corpus-objective/1").put("corpora",corpora).put("steps",steps).put("numericalSeed",numericalSeed).put("stepsPerCheckpoint",1)
            .put("learningRate",rate).put("weightDecay",decay).put("gradientClip",clip).put("maximumSampleBytes",sampleBytes).put("device","native")
        val request=JSONObject().put("derivative","E05").put("namespace",target).put("identity","Sound").put("mode","original")
            .put("architectureOperation",seed.profile.getString("architecture")).put("constructionOperation",seed.profile.getString("construction")).put("acquisitionOperation","asterion.acquire.architecture")
            .put("architectureObjective",JSONObject().put("goals",goals).put("constraints",JSONObject())).put("constructionObjective",JSONObject().put("namespace",target).put("identity","Sound")
                .put("profile_contract",seed.profile.getJSONObject("profileContract")).put("export_policy",seed.profile.getJSONObject("exportPolicy")).put("goals",JSONObject().put("profile","E05")).put("constraints",JSONObject()).put("nativeInputs",JSONObject()))
            .put("seed",numericalSeed).put("evidence",evidence)
        prior?.let{request.put("incrementalParent",it.request())}
        if(focus==null)progressiveDomainGrowth(seed.profile,resources,request)
        else request.put(NexusSoundReplayFocus.FIELD,p.copy(focus).put("replayOriginals",checkNotNull(targeted)).put("freshOriginals",fresh)
            .put("constructionSelectionDigest",bound.getValue("construction").getString("selectionDigest")))
        val grant=JSONObject().put("trust",trust).put("namespace",seed.namespace).put("revision",seed.revision).put("acquisition",configuration).put("sourceProfile","E05")
            .put("preparedBindings",bindings).put("job",job).put("request",request).put("pageSize",64).put("sourceChunkBytes",MIB)
            .put("maximumOriginalCacheBytes",store).put("maximumOriginalReadWork",resources.getLong("work")).put("maximumOpenOriginals",1)
            .put("evaluationBindings",JSONObject().put("development",development).put("sealed",sealed))
        val material=JSONObject().put("privateMaterializationGrant",true).put("namespace",target).put("profile","E05").put("trust",JSONObject().put("trustedKeys",JSONObject().put(target,JSONArray().put(signer))))
            .put("maximumCandidateBytes",seed.admission.maximumStoreBytes).put("authorityEpoch",requestedAt)
        val row=JSONObject().put("schema",RECORD).put("id",id).put("identity",identity).put("approval",approved).put("grant",grant).put("grantDigest",p.digest(grant)).put("target",material).put("targetDigest",p.digest(material))
        val dir=directory(c,id);check(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        val previous=read(record(c,id));if(previous!=null)require(p.same(previous,row))else{write(AtomicFile(partFile(c,id,"grant")),grant);write(AtomicFile(partFile(c,id,"target")),material);write(record(c,id),row)}
        val parsed=NexusNativeAcquisition.parse(grant.toString());val roster=NexusNativeAcquisition.reviewRoster(c,parsed,signal);val key=uri(c,id,"key");val grantUri=uri(c,id,"grant")
        val candidate=NexusLibraryPreparedTraining.materialization(c,parsed,uri(c,id,"target"),key,signal)
        if(lab==null)NexusLibraryPreparedTraining.save(c,seed.file,parsed,grantUri,key,emptyList(),roster,signal,candidate)
        else NexusNativeAcquisitionJobs.enqueue(c,seed.file,parsed,grantUri,key,emptyList(),startInBackground=true,
            reviewed=roster,signal=signal,localMaterialization=candidate,localLab=verified(approved).getString("lab"))
        return State.PREPARED
    }

    /** The same actual source-only acquired graph used by ordinary visual
     * Library learning, but with a separately frozen public local population
     * and no owner Library authorization or invented image annotations. */
    @Synchronized fun prepareNeutralVisual(c:Context,scope:NexusCorpusConsent.Scope,population:JSONObject,approved:JSONObject,
                                           bound:Map<String,JSONObject>,seed:NexusIndependentArtworkSeed.Edition,signal:CancellationSignal):State{
        val body=verified(approved);val profile=seed.profile;val lab=body.getString("lab")
        require(profile in setOf("E01","E02")&&scope.kind=="registry-all"&&body.getString("source")=="local-self-laboratory"&&
            body.getString("neutralVisualCorpus")==NexusNeutralVisualDataset.SHA&&body.getString("profile")==profile&&p.uuid.matches(lab)&&
            population.getString("approval")==p.digest(body)&&population.getString("profile")==profile&&NexusNeutralVisualDataset.matches(c,population)&&bound.keys==roles.toSet())
        val selection=NexusNeutralVisualDataset.selection(population)
        for(role in roles){val pinned=bound.getValue(role);val retained=checkNotNull(NexusNativePreparation.read(c,pinned.getString("jobId")))
            val observed=retained.getJSONObject("frontier").getJSONObject("admission").getJSONObject("artworkPartition")
            require(NexusNativePreparation.requireLiveConnection(c,retained,true)==scope&&p.same(pinned,binding(retained))&&
                observed.getString("role")==role&&p.same(observed.getJSONObject("sourceSelection"),selection)&&pinned.getLong("selectionCount")>0)
        }
        val signer=seed.publicKey;require(NexusExecutableKeys.retainedPublicKey(c)==signer)
        val target=NexusIntegratedExecutables.identity(c,profile)
        val identity=JSONObject().put("schema",RECORD).put("sourceProfile",profile).put("approval",p.digest(approved)).put("account","")
            .put("capture",p.digest(population)).put("creator",seed.sha).put("revision",seed.revision).put("signer",signer).put("target",target)
            .put("construction",bound.getValue("construction")).put("development",bound.getValue("development")).put("sealed",bound.getValue("sealed"))
            .put("trainingSource","local-self-laboratory").put("lab",lab).put("neutralVisualCorpus",NexusNeutralVisualDataset.SHA)
        val id=p.digest(identity);val job="artwork-neutral-"+id
        val family=NexusAcquisitionReceipts.identity(seed.namespace,seed.revision,job,seed.file.name)
        if(NexusNativeAcquisitionJobs.hasTrainingHistory(c,family))return State.ALREADY_STARTED
        if(resumePrepared(c,id,identity,approved,seed.file,seed.namespace,signal))return State.PREPARED
        val grant=plan(seed.source,trust(seed.admission),seed.namespace,seed.revision,target,job,p.digest(approved),body.getLong("requestedAt"),bound,
            id.take(15).toLong(16),standalone=true)
        val targetTrust=JSONObject().put("trustedKeys",JSONObject().put(target,JSONArray().put(signer)))
        val material=JSONObject().put("privateMaterializationGrant",true).put("namespace",target).put("profile",profile).put("trust",targetTrust)
            .put("maximumCandidateBytes",seed.admission.maximumStoreBytes).put("authorityEpoch",body.getLong("requestedAt"))
        val row=JSONObject().put("schema",RECORD).put("id",id).put("identity",identity).put("approval",approved)
            .put("grant",grant).put("grantDigest",p.digest(grant)).put("target",material).put("targetDigest",p.digest(material))
        val dir=directory(c,id);check(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        val previous=read(record(c,id));if(previous!=null)require(p.same(previous,row))
        else{write(AtomicFile(partFile(c,id,"grant")),grant);write(AtomicFile(partFile(c,id,"target")),material);write(record(c,id),row)}
        val parsed=NexusNativeAcquisition.parse(grant.toString());val roster=NexusNativeAcquisition.reviewRoster(c,parsed,signal)
        val key=uri(c,id,"key");val grantUri=uri(c,id,"grant")
        val candidate=NexusLibraryPreparedTraining.materialization(c,parsed,uri(c,id,"target"),key,signal)
        NexusNativeAcquisitionJobs.enqueue(c,seed.file,parsed,grantUri,key,emptyList(),startInBackground=true,reviewed=roster,signal=signal,localMaterialization=candidate,localLab=lab)
        return State.PREPARED
    }

    enum class State { WAITING_POPULATION, NO_CONSENT, PREPARED, ALREADY_STARTED, NO_NEW_ORIGINALS }
    @Synchronized fun advance(c:Context,scope:NexusCorpusConsent.Scope,catalogue:NexusLibraryInventory.PreparedObservation,signal:CancellationSignal,profile:String="E01"):State{
        require(NexusArtworkLearning.enabled(c,profile));val approved=consent(c,scope.account,profile)?:return State.NO_CONSENT
        val capture=NexusLibraryPreparedTraining.capture(scope,catalogue).capturePin
        val explicit=NexusArtworkLearning.explicitTrain(c,profile)
        if(!explicit&&NexusArtworkLearning.pendingCandidate(c,profile)!=null)return State.ALREADY_STARTED
        val parent=artworkCourseParent(c,scope.account,capture,signal,profile)
        val automatic=automaticParent(c,profile,capture,parent)
        val canTarget=(explicit||automatic)&&parent?.let{NexusTrainingEvidencePriority.targetedReplayCount(c,it.job,Long.MAX_VALUE)!=null}==true
        if(NexusNativeAcquisitionJobs.records(c).any{it.optString("targetDerivative")==profile&&it.optJSONObject("preparedLibrary")?.optString("account")==scope.account&&
                it.optJSONObject("preparedLibrary")?.optString("capturePin")==capture&&sameSelection(c,it,profile,scope.account)&&it.optString("state") in setOf("boundary","cancelled","paused","blocked")&&
                !(canTarget&&it.optString("state")=="boundary"&&it.optJSONObject("receipt")?.optString("phase")=="complete")})return State.ALREADY_STARTED
        val parts=partitions(c,catalogue,scope,parent,profile)?:return State.WAITING_POPULATION
        NexusArtworkTrainingFolder.revalidate(c,NexusArtworkTrainingFolder.selection(c,profile,scope.account))
        val fresh=if(parent==null)null else parts.getValue("construction").getJSONObject("frontier").getJSONObject("admission").getJSONObject("artworkPartition").getLong("freshConstructionCount")
        val targeted=if(fresh==0L){
            if(!explicit&&!automatic)return State.NO_NEW_ORIGINALS
            val available=NexusArtworkTrainingSetup.binding(parts.getValue("construction")).getLong("selectionCount")
            parent?.let{if(explicit)NexusTrainingEvidencePriority.targetedReplayCount(c,it.job,available)
                else artworkAutomaticReplayCount(c,it,available)}?:return State.NO_NEW_ORIGINALS
        }else null
        // Independently signed source-only image executable. Train acquires
        // its own weights from the real Library, never invokes File Creator.
        val seed=NexusIndependentArtworkSeed.open(c,profile,signal,parent)
        val bridge=seed.enrollmentSuccessor?.takeIf{parent!=null&&parent.revision!=seed.revision}
        if(parent!=null)require(parent.namespace==seed.namespace&&(parent.revision==seed.revision&&parent.creator==seed.sha||
            bridge!=null&&NexusImageEnrollmentSuccessor.matches(bridge,profile,seed.namespace,parent.revision,parent.creator,seed.revision,seed.sha))){
            "The previous learned edition belongs to a different signed topology. Its actual checkpoint is retained; migrate it before continuing."
        }
        val signer=seed.publicKey
        val s=seed.source
        val dependencies=emptyList<Uri>()
        val target=parent?.target?:NexusIntegratedExecutables.identity(c,profile)
        val bindings=parts.mapValues{binding(it.value)}
        val identity=JSONObject().put("schema",RECORD).put("sourceProfile",profile).put("approval",p.digest(approved)).put("account",scope.account)
            .put("capture",NexusLibraryPreparedTraining.capture(scope,catalogue).capturePin).put("creator",seed.sha)
            .put("revision",seed.revision).put("signer",signer).put("target",target)
            .put("construction",bindings.getValue("construction")).put("development",bindings.getValue("development")).put("sealed",bindings.getValue("sealed"))
            .put("trainingSource",NexusArtworkTrainingFolder.selection(c,profile,scope.account))
        if(parent!=null)identity.put("incrementalParent",parent.proof).put("freshConstructionCount",fresh)
        val targetPlan=parts.getValue("construction").getJSONObject("frontier").getJSONObject("admission").getJSONObject("artworkPartition").getString("plan")
        val visualFoundation=if(parent==null)NexusArtworkFoundationTransfer.choose(c,seed,target,scope.account,capture,targetPlan,signal)else null
        visualFoundation?.let{identity.put(NexusArtworkFoundationTransfer.KEY,it)}
        val localized=if(targeted!=null&&parent!=null&&parent.revision==seed.revision){
            val current=bindings.getValue("construction")
            NexusArtworkPartitions.withConstructionCensus(c,current.getString("selectionDigest"),current.getLong("selectionCount")){eligible->
                NexusArtworkLocalizedReplay.plan(c,parent.job,seed.revision,targeted,seed.admission.resources.getLong("memory_bytes")/64,eligible)
            }
        }else null
        val correctiveCount=localized?.takeIf{it.optString("focus")==NexusArtworkLocalizedReplay.FOCUS}?.let{it.getJSONObject("views").length().toLong()}?:targeted
        if(correctiveCount!=null)identity.put("targetedReplayCount",correctiveCount)
        localized?.let{it.put("parent",checkNotNull(parent).request());identity.put("localizedReplayDigest",p.digest(it))}
        if(bridge!=null)identity.put("sourceEnrollmentSuccessor",p.copy(bridge))
        val id=p.digest(identity);val job="artwork-"+id
        val working=seed.file
        val family=NexusAcquisitionReceipts.identity(seed.namespace,seed.revision,job,working.name)
        if(NexusNativeAcquisitionJobs.hasTrainingHistory(c,family))return State.ALREADY_STARTED
        if(resumePrepared(c,id,identity,approved,seed.file,seed.namespace,signal))return State.PREPARED
        val grant=plan(s,trust(seed.admission),seed.namespace,seed.revision,target,job,p.digest(approved),verified(approved).getLong("requestedAt"),bindings,id.take(15).toLong(16),parent,fresh,standalone=true,enrollmentSuccessor=seed.enrollmentSuccessor,
            retainedParentBytes=parent?.let{parentJournalSpanBytes(c,it.revision,it.job,signal)}?:0L,targetedReplay=correctiveCount,localizedReplay=localized)
        visualFoundation?.let{NexusArtworkFoundationTransfer.bind(grant.getJSONObject("trust"),grant.getJSONObject("acquisition"),grant.getJSONObject("request"),it,signer)}
        val targetTrust=JSONObject().put("trustedKeys",JSONObject().put(target,JSONArray().put(signer)))
        val material=JSONObject().put("privateMaterializationGrant",true).put("namespace",target).put("profile",profile).put("trust",targetTrust)
            .put("maximumCandidateBytes",seed.admission.maximumStoreBytes).put("authorityEpoch",verified(approved).getLong("requestedAt"))
        val row=JSONObject().put("schema",RECORD).put("id",id).put("identity",identity).put("approval",approved)
            .put("grant",grant).put("grantDigest",p.digest(grant)).put("target",material).put("targetDigest",p.digest(material))
        val dir=directory(c,id);check(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        val previous=read(record(c,id));if(previous!=null)require(p.same(previous,row))
        else{
            write(AtomicFile(partFile(c,id,"grant")),grant);write(AtomicFile(partFile(c,id,"target")),material);write(record(c,id),row)
        }
        val parsed=NexusNativeAcquisition.parse(grant.toString());val roster=NexusNativeAcquisition.reviewRoster(c,parsed,signal)
        val key=uri(c,id,"key");val grantUri=uri(c,id,"grant");val targetUri=uri(c,id,"target")
        val candidate=NexusLibraryPreparedTraining.materialization(c,parsed,targetUri,key,signal)
        NexusLibraryPreparedTraining.save(c,working,parsed,grantUri,key,dependencies,roster,signal,candidate)
        return State.PREPARED
    }
}

/** Private, same-UID adapter to the existing native document ABI. No exports,
 * writable path, raw stored key, or public sharing grant. */
class NexusArtworkTrainingProvider:ContentProvider(){
    override fun onCreate()=true
    override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor{
        require(Binder.getCallingUid()==Process.myUid()&&mode=="r")
        val c=checkNotNull(context);require(uri.authority==c.packageName+".artwork-training"&&uri.pathSegments.size==2)
        val (id,part)=uri.pathSegments
        return if(part=="key")NexusArtworkTrainingSetup.signer(c,id)else ParcelFileDescriptor.open(NexusArtworkTrainingSetup.document(c,id,part),ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun getType(uri:Uri):String?=null
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor?=null
    override fun insert(uri:Uri,values:ContentValues?):Uri?=throw UnsupportedOperationException()
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
}
