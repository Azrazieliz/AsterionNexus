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
    private fun approval(c:Context)=AtomicFile(File(root(c),"approval.json"))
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
        val body=row.getJSONObject("body");require(body.getString("schema")==APPROVAL&&body.getString("purpose")=="train_owned_candidate")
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
    @Synchronized fun request(c:Context,account:String?=null){
        val selected=account?.takeIf{it.isNotBlank()}?:singleAccount(c).orEmpty()
        require(selected.isEmpty()||p.uuid.matches(selected))
        if(selected.isNotEmpty())require(FgTeraboxClient.accounts(c).any{it.scope==selected}){"Reconnect your Library"}
        val prior=read(approval(c))?.let(::verified)
        if(prior!=null&&(prior.getString("account")==selected||selected.isEmpty()))return
        val body=JSONObject().put("schema",APPROVAL).put("account",selected).put("purpose","train_owned_candidate")
            .put("requestedAt",System.currentTimeMillis()).put("standingLibraryLearning",true).put("privateCandidateOnly",true)
        write(approval(c),signed(body))
    }
    @Synchronized private fun consent(c:Context,account:String):JSONObject?{
        require(p.uuid.matches(account))
        val envelope=read(approval(c))?:return null
        val body=verified(envelope)
        if(body.getString("account").isEmpty()){
            require(singleAccount(c)==account){"Connect your single Library account"}
            val bound=p.copy(body).put("account",account)
            val sealed=signed(bound);write(approval(c),sealed);return sealed
        }
        require(body.getString("account")==account){"Train is bound to the previously selected Library"}
        return envelope
    }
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
                      val sourceExtent:JSONArray,val dependencyCount:Int=0)
    /** Select a genuinely enrolled and exported E01 topology from an exact
     * signed E09 profile, not an arbitrary untrusted filename or a demo graph. */
    internal fun source(data:JSONObject,exports:JSONObject):Source{
        val profiles=data.optJSONObject("artworkCorpusTrainingProfiles")?:error("Creator does not yet contain a production Artwork acquisition profile")
        val architectureOps=data.getJSONObject("architectureProviderOperations").getJSONArray("E01")
        val portable=data.getJSONObject("portableProviderOperations").getJSONArray("E01")
        val acquisition=data.getJSONObject("nativeAcquisitionOperations").getJSONObject("asterion.acquire.architecture").getJSONObject("program")
        require(acquisition.getString("source")=="owned-architecture-corpus"&&acquisition.getBoolean("canonicalWrite")==false&&exports.has("asterion.acquire.architecture"))
        val admitted=acquisition.getJSONObject("architectureProviders").getJSONArray("E01")
        fun contains(a:JSONArray,s:String)=(0 until a.length()).any{a.getString(it)==s}
        val candidates=profiles.keys().asSequence().mapNotNull{op->
            val row=profiles.getJSONObject(op);val label=op.removePrefix("construct/architecture/E01/").removeSuffix("/artwork-corpus")
            if(!op.endsWith("/artwork-corpus")||!op.startsWith("construct/architecture/E01/")||!contains(architectureOps,op)||!contains(admitted,op)||!exports.has(op))return@mapNotNull null
            val construct="construct/file/E01/$label";val prep=row.getJSONObject("preparations").getString("artwork-texture");val metadata=row.getString("metadataPreparation")
            val extent=row.getJSONArray("sourceExtent")
            if(!contains(portable,construct)||!exports.has(construct)||!exports.has(prep)||!exports.has(metadata)||extent.length()!=3||extent.getInt(0)!=4||extent.getInt(1)<=0||extent.getInt(2)<=0)return@mapNotNull null
            val limits=row.getJSONObject("imageProfile").getJSONObject("architectureLimits")
            val offered=acquisition.getJSONObject("architectureLimits")
            for(k in listOf("maximum_nodes","maximum_parameters","maximum_tensor_elements","maximum_total_elements"))require(limits.getLong(k)>0&&limits.getLong(k)<=offered.getLong(k))
            Source(op,construct,prep,metadata,p.copy(limits),p.copy(acquisition.getJSONObject("policy").getJSONObject("optimizer")),
                profileContract(),p.copy(exports.getJSONObject("asterion.profile").getJSONObject("policy")),JSONArray(extent.toString()))
        }.sortedWith(compareByDescending<Source>{it.sourceExtent.getLong(1)*it.sourceExtent.getLong(2)}.thenBy{it.architecture}).toList()
        return candidates.firstOrNull()?:error("Creator does not yet contain a production Artwork acquisition profile")
    }
    /** Same ordinary E01 profile export contract generated by Files' owned
     * provider (the manifest projection exposes the policy and contract hash,
     * not the contract body). This is an E01 definition, not an E09 contract. */
    internal fun profileContract():JSONObject{
        val role=JSONObject().put("semantic_id","asterion:e01/native").put("native_type","e01:native")
            .put("schema_revision","asterion.native/1").put("shape",JSONArray()).put("unit",JSONObject.NULL)
            .put("frame",JSONObject.NULL).put("orientation",JSONObject.NULL).put("range",JSONObject().put("lower",JSONObject.NULL).put("upper",JSONObject.NULL))
            .put("statuses",JSONArray(listOf("known","unknown","conflicted","inapplicable")))
        return JSONObject().put("id","asterion.e01.profile/1").put("version",1).put("owner_revision","self")
            .put("inputs",JSONObject()).put("outputs",JSONObject().put("native",role)).put("effects",JSONArray())
            .put("preconditions",JSONArray()).put("postconditions",JSONArray()).put("numeric_policy","strict-reference-v1")
            .put("fidelity",JSONObject()).put("reference_checks",JSONArray()).put("applicability","owned-e01-profile")
    }
    private fun source(c:Context,e09:NexusIntegratedExecutables.Revision,signal:CancellationSignal):Source=NexusVisualKnowledge.read(c,e09.binding,signal){native->
        val binding=e09.binding
        fun query(op:String)=JSONObject().put("method","nativeQuery").put("namespace",binding.namespace).put("revision",binding.revision).put("operation",op)
        val m=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",e09.manifest).toString()))
        require(m.getBoolean("complete")&&m.getString("profile")=="E09"&&m.getString("revision")==binding.revision)
        val exports=m.getJSONObject("exports");val id=exports.getJSONObject("asterion.profile").getString("object")
        val rows=JSONObject(native.request(query("get").put("kind","objects").put("id",id).put("limit",1).toString())).getJSONArray("records")
        require(rows.length()==1&&rows.getJSONObject(0).getString("id")==id)
        source(rows.getJSONObject(0).getJSONObject("payload").getJSONObject("data"),exports).copy(dependencyCount=m.getJSONArray("dependencies").length())
    }
    internal fun binding(record:JSONObject):JSONObject{
        require(record.getString("state")=="prepared")
        val frontier=record.getJSONObject("frontier");val admission=frontier.getJSONObject("admission")
        require(frontier.getBoolean("complete")&&frontier.getString("stage")=="selection-admitted"&&admission.getBoolean("complete"))
        return JSONObject().put("jobId",record.getString("id")).put("inventoryId",frontier.getJSONObject("inventory").getString("inventoryId"))
            .put("snapshotId",frontier.getString("snapshotId")).put("selectionDigest",admission.getString("digest"))
            .put("selectionCount",admission.getLong("count")).put("snapshotRevision",admission.getString("revision"))
    }
    private fun partitions(c:Context,catalogue:NexusLibraryInventory.PreparedObservation,scope:NexusCorpusConsent.Scope):Map<String,JSONObject>?{
        val matching=NexusNativePreparation.records(c).filter{it.optString("collection")==scope.id&&it.optString("inventoryKey")==catalogue.key&&
            it.optString("reviewedInventoryId")==catalogue.id&&it.optString("state")=="prepared"&&it.optInt("artworkRecipeRevision")==NexusNativePreparation.ARTWORK_RECIPE_REVISION&&it.optString("artworkPartitionRole") in roles}
        val set=matching.groupBy{it.getJSONObject("frontier").getJSONObject("admission").getJSONObject("artworkPartition").getString("plan")}
            .values.firstOrNull{it.size==3&&it.map{r->r.getString("artworkPartitionRole")}.toSet()==roles.toSet()}?:return null
        for(row in set)require(NexusNativePreparation.requireLiveConnection(c,row,true,catalogue.id,catalogue.capture)==scope)
        return set.associateBy{it.getString("artworkPartitionRole")}
    }
    private fun trust(admission:NexusNativeTaskOptions.Admission)=p.copy(admission.trust).put("resources",p.copy(admission.resources))
        .put("maximumStoreBytes",admission.maximumStoreBytes).put("maximumScratchStorageBytes",admission.maximumScratchStorageBytes)
        .put("maximumScratchWriteBytes",admission.maximumScratchWriteBytes).apply{admission.accelerationQualifications?.let{put("accelerationQualifications",p.copy(it))}}
    /** The five native learning roles consume different actual objectives on
     * the same original population. Whole corpus visits, not the initial
     * proposal references, determine the numerical training schedule. */
    internal fun plan(s:Source,trust:JSONObject,namespace:String,revision:String,target:String,job:String,receipt:String,approvedAt:Long,
                      bound:Map<String,JSONObject>,seed:Long):JSONObject{
        require(bound.keys==roles.toSet()&&namespace!=target&&p.uuid.matches(namespace)&&p.uuid.matches(target)&&p.sha.matches(revision))
        val count=checkNotNull(bound["construction"]).getLong("selectionCount");require(count>0L)
        val res=trust.getJSONObject("resources");val mem=res.getLong("memory_bytes");val store=trust.getLong("maximumStoreBytes")
        val sampleBytes=mem/4;require(sampleBytes>0L)
        val steps=Math.multiplyExact(Math.multiplyExact(count,stages.size.toLong()),4L)
        val weights=JSONObject().also{j->stages.forEach{j.put(it,1)}}
        val corpora=JSONObject().also{j->stages.forEach{j.put(it,"artwork")}}
        val opt=s.optimizer;require(opt.getString("kind")=="adamw")
        val rate=opt.getDouble("learningRate");val decay=opt.getDouble("weightDecay");val clip=opt.getDouble("gradientClip")
        val objectives=JSONObject().put("schema","asterion.e01-native-corpus-objective/1").put("corpora",corpora).put("stageWeights",weights)
            .put("allowUnlabeled",true).put("selfSupervision",JSONObject().put("schema","asterion.e01-same-original-interventions/1").put("regions",true).put("contours",true))
            .put("steps",steps).put("numericalSeed",seed).put("stepsPerCheckpoint",1).put("learningRate",rate).put("weightDecay",decay)
            .put("gradientClip",clip).put("maximumSampleBytes",sampleBytes).put("device","native")
        val original=JSONObject().put("operation",s.preparation).put("source","original")
            .put("selection",JSONObject().put("window",0).put("artworkScale","mixed").put("artworkVisitSeed",seed).put("artworkVisitSchedule","per-corpus-epoch").put("textureScale",2))
            .put("fields",JSONObject().put("media","/media").put("media_extent_valid","/valid").put("texture_source","/textureSource").put("texture_residual","/textureResidual").put("texture_valid","/textureValid"))
        val meta=JSONObject().put("operation",s.metadata).put("source","metadata").put("selection",JSONObject()).put("fields",JSONObject().put("artwork_metadata","/native"))
        val declaration=JSONObject().put("kind","nexus-snapshot").put("rightsReceipt",receipt).put("purposes",JSONArray().put("train_owned_candidate"))
            .put("notBefore",approvedAt/1000).put("expires",Long.MAX_VALUE).put("preparations",JSONArray().put(original).put(meta))
        fun range(v:Double)=JSONArray().put(v).put(v)
        val graph=JSONObject().put("architectureLimits",p.copy(s.limits)).put("devices",JSONArray().put("native"))
            .put("maximumSteps",steps).put("maximumSampleBytes",sampleBytes).put("maximumStages",stages.size).put("maximumScheduleWeight",stages.size)
            .put("learningRateRange",range(rate)).put("weightDecayRange",range(decay)).put("gradientClipRange",range(clip))
        val configuration=JSONObject().put("executionAuthorized",true).put("acquisitionAuthorized",true).put("constructionGrant",true)
            .put("corpora",JSONObject().put("artwork",declaration)).put("protectedGroups",JSONArray()).put("graphAcquisition",graph)
            .put("derivatives",JSONArray().put("E01")).put("resourceCapabilities",JSONObject()).put("maximumStateBytes",minOf(64*MIB,store))
            .put("maximumJournalBytes",store).put("acquisitionRollbackGenerations",2)
        val evidence=JSONArray();val references=minOf(8L,count)
        for(i in 0 until references)evidence.put(JSONObject().put("corpus","artwork").put("ordinal",i*(count/references)+minOf(i,count%references)))
        val request=JSONObject().put("derivative","E01").put("namespace",target).put("identity","Artwork").put("mode","original")
            .put("architectureOperation",s.architecture).put("constructionOperation",s.construction).put("acquisitionOperation","asterion.acquire.architecture")
            .put("architectureObjective",JSONObject().put("goals",objectives).put("constraints",JSONObject()))
            .put("constructionObjective",JSONObject().put("namespace",target).put("identity","Artwork").put("profile_contract",p.copy(s.profileContract))
                .put("export_policy",p.copy(s.exportPolicy)).put("goals",JSONObject().put("profile","E01")).put("constraints",JSONObject()).put("nativeInputs",JSONObject()))
            .put("seed",seed).put("evidence",evidence)
        return JSONObject().put("trust",trust).put("namespace",namespace).put("revision",revision).put("acquisition",configuration)
            .put("preparedBindings",JSONObject().put("artwork",bound.getValue("construction"))).put("job",job).put("request",request)
            .put("pageSize",64).put("sourceChunkBytes",MIB).put("maximumOriginalCacheBytes",store).put("maximumOriginalReadWork",res.getLong("work"))
            .put("maximumOpenOriginals",1).put("evaluationBindings",JSONObject().put("development",JSONObject().put("artwork",bound.getValue("development")))
                .put("sealed",JSONObject().put("artwork",bound.getValue("sealed"))))
    }
    enum class State { WAITING_POPULATION, WAITING_CREATOR, WAITING_SIGNER, NO_CONSENT, PREPARED, ALREADY_STARTED }
    @Synchronized fun advance(c:Context,scope:NexusCorpusConsent.Scope,catalogue:NexusLibraryInventory.PreparedObservation,signal:CancellationSignal):State{
        require(NexusArtworkLearning.enabled(c));val approved=consent(c,scope.account)?:return State.NO_CONSENT
        val parts=partitions(c,catalogue,scope)?:return State.WAITING_POPULATION
        val e09=NexusIntegratedExecutables.current(c,"E09",signal)?:return State.WAITING_CREATOR
        val signer=NexusExecutableKeys.retainedPublicKey(c)?:return State.WAITING_SIGNER
        val keys=e09.admission.trust.getJSONObject("trustedKeys").optJSONArray(e09.binding.namespace)?:return State.WAITING_SIGNER
        if((0 until keys.length()).none{keys.getString(it).equals(signer,true)})return State.WAITING_SIGNER
        val s=source(c,e09,signal)
        val creatorUri=NexusPrivateReviewSource.uri(c,e09.binding)
        val dependencies=if(s.dependencyCount==0)emptyList()else{
            val retained=NexusNativeOpeningSettings.dependencies(c,creatorUri,e09.binding.revision,null)
            require(retained!=null&&retained.available&&retained.uris.size==s.dependencyCount){"Creator has an unavailable linked original"};retained.uris
        }
        val target=NexusIntegratedExecutables.identity(c,"E01")
        val bindings=parts.mapValues{binding(it.value)}
        val identity=JSONObject().put("schema",RECORD).put("approval",p.digest(approved)).put("account",scope.account)
            .put("capture",NexusLibraryPreparedTraining.capture(scope,catalogue).capturePin).put("creator",e09.binding.sha)
            .put("revision",e09.binding.revision).put("signer",signer).put("target",target)
            .put("construction",bindings.getValue("construction")).put("development",bindings.getValue("development")).put("sealed",bindings.getValue("sealed"))
        val id=p.digest(identity);val job="artwork-"+id
        val working=NexusNativeMigration.retainedBaseline(c,"E09",e09.binding.namespace,e09.binding.revision,e09.admission,signal)
            ?:NexusNativeMigration.importWorkingPackage(c,creatorUri,"E09",e09.binding.namespace,e09.binding.revision,e09.admission,signal)
        val family=NexusAcquisitionReceipts.identity(e09.binding.namespace,e09.binding.revision,job,working.name)
        if(NexusNativeAcquisitionJobs.hasTrainingHistory(c,family))return State.ALREADY_STARTED
        val grant=plan(s,trust(e09.admission),e09.binding.namespace,e09.binding.revision,target,job,p.digest(approved),verified(approved).getLong("requestedAt"),bindings,id.take(15).toLong(16))
        val targetTrust=JSONObject().put("trustedKeys",JSONObject().put(target,JSONArray().put(signer)))
        val material=JSONObject().put("privateMaterializationGrant",true).put("namespace",target).put("profile","E01").put("trust",targetTrust)
            .put("maximumCandidateBytes",e09.admission.maximumStoreBytes).put("authorityEpoch",verified(approved).getLong("requestedAt"))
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
