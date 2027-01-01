package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Ordinary E03 drives the full signed editable-surface producer itself.
 * The old measured strip remains an explicitly separate study; it is not
 * an acceptable substitute for unrestricted spatial construction. */
internal object NexusGeometryProduction {
    private val p=NexusCorpusProtocol
    val roles=listOf("K01","K02","K03","K04")
    data class ReferenceShape(val views:Int,val width:Int,val height:Int,val supplemental:Boolean=false)
    data class Edition(val operation:String,val defaults:JSONObject,val vertices:Long,val faces:Long,val constructionNodes:Long,
                       val referenceShape:ReferenceShape?=null)
    internal fun productionCard(card:JSONObject,exported:Set<String>):Edition? {
        val action=card.optJSONObject("actions")?.optJSONObject("produce")?:return null
        val op=action.optString("operation")
        val defaults=card.optJSONObject("inputDefaults")?:return null
        val profile=card.optJSONObject("resourceProfile")?:return null
        val limits=profile.optJSONObject("surface_limits")?:return null
        if(!op.startsWith("produce/")||op.count{it=='/'}!=1||op !in exported||
            action.optString("mode")!="creative"||!card.optBoolean("nativeStateRetained")||
            !defaults.has("nativeConstruction")||!defaults.has("referenceCameras")||
            profile.optJSONObject("surface_preparation")==null)return null
        val vertices=limits.optLong("vertices",0)
        val faces=limits.optLong("faces",0)
        val nodes=profile.optJSONObject("construction")?.optLong("nodes",0)?:0
        if(vertices<=0||faces<=0||nodes<=0)return null
        return Edition(op,p.copy(defaults),vertices,faces,nodes)
    }
    internal fun constructionNodes(value:Any?):Long=when(value){
        is JSONObject->value.keys().asSequence().fold(1L){n,key->Math.addExact(n,constructionNodes(value.get(key)))}
        is JSONArray->(0 until value.length()).fold(1L){n,i->Math.addExact(n,constructionNodes(value.get(i)))}
        else->1L
    }
    internal fun edition(native:NativePackage,pin:NexusPrivateReviewSource.Binding,need:Long,requireReference:Boolean=false):Edition{
        fun query(op:String)=JSONObject().put("method","nativeQuery").put("operation",op)
            .put("namespace",pin.namespace).put("revision",pin.revision)
        val closure=JSONObject(native.request("{\"method\":\"verifyClosure\",\"semanticTables\":true}"))
        require(closure.getBoolean("complete"))
        val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",
            closure.getJSONObject("report").getString("signedManifestChunk")).toString()))
        require(manifest.getBoolean("complete")&&manifest.getString("profile")=="E03")
        val exports=manifest.getJSONObject("exports")
        val names=exports.keys().asSequence().toSet()
        fun record(id:String):JSONObject{
            val rows=JSONObject(native.request(query("get").put("kind","objects").put("id",id).put("limit",1).toString())).getJSONArray("records")
            require(rows.length()==1&&rows.getJSONObject(0).getString("id")==id)
            return rows.getJSONObject(0).getJSONObject("payload")
        }
        val root=record(exports.getJSONObject("asterion.profile").getString("object"))
        val content=root.getJSONObject("content").get("executable.production")
        val references=when(content){
            is JSONArray->(0 until content.length()).map{content.get(it)}
            else->listOf(content)
        }
        val available=references.mapNotNull{reference->
            val id=when(reference){
                is String->reference
                is JSONObject->reference.optString("object").ifBlank{reference.getString("id")}
                else->error("Invalid geometry production reference")
            }
            productionCard(record(id),names)?.let{card->
                val role=exports.optJSONObject(card.operation)?.optJSONObject("contract")?.optJSONObject("inputs")?.optJSONObject("canonicalReferences")
                val shape=role?.optJSONArray("shape")
                if(shape==null)card else {
                    val axes=(0 until shape.length()).associate{index->val axis=shape.getJSONObject(index);axis.getString("name") to axis}
                    fun dimension(name:String)=checkNotNull(axes[name]).getInt("maximum").also{require(it>0)}
                    require(checkNotNull(role).getString("frame")=="uncalibrated-appearance"&&dimension("channel")==4)
                    val supplemental=exports.optJSONObject(card.operation)?.optJSONObject("contract")?.optJSONObject("inputs")?.optJSONObject("supplementalReferences")
                    val paged=supplemental?.let{extra->
                        val other=extra.getJSONArray("shape")
                        val dims=(0 until other.length()).associate{other.getJSONObject(it).getString("name") to other.getJSONObject(it)}
                        extra.getString("frame")=="uncalibrated-appearance"&&listOf("channel","width","height").all{n->
                            dims[n]?.getInt("maximum")==dimension(n)}
                    }==true
                    card.copy(referenceShape=ReferenceShape(dimension("view"),dimension("width"),dimension("height"),paged))
                }
            }
        }
        require(available.isNotEmpty()){
            "No full editable E03 edition is installed yet. The retained surface study is not a general model generator."
        }
        if(requireReference)require(available.any{it.referenceShape!=null}){"The retained Geometry producer does not have an acquired reference-image input. The selected originals remain retained."}
        return available.filter{it.constructionNodes>=need&&(!requireReference||it.referenceShape!=null)}.maxWithOrNull(
            compareBy<Edition>{it.vertices}.thenBy{it.faces}.thenBy{it.constructionNodes}.thenBy{it.operation})
            ?:error("The selected construction needs a larger acquired Geometry context. No selected Knowledge was discarded.")
    }
    internal fun selected(c:Context,rows:List<JSONObject>,project:String?):List<JSONObject>{
        require(rows.map{it.getString("namespace")}.distinct().size==rows.size)
        val exact=rows.map{row->
            require(row.getString("profile") in roles&&NexusArtworkKnowledge.compatibleGeometry(row))
            val pin=NexusKnowledgeFiles.requireStudySelection(c,row)
            val actual=NexusKnowledgeFiles.metadata(c,pin)
            require(actual.optString("project").let{it.isBlank()||it==project.orEmpty()})
            actual
        }
        for(role in listOf("K02","K04"))require(exact.count{it.getString("profile")==role}<=1)
        return exact
    }
    fun run(c:Context,project:String?,selectedRows:List<JSONObject>,seed:String,signal:CancellationSignal,
            pin:NexusPrivateReviewSource.Binding,outputId:String,requestDigest:String,
            progress:(String)->Unit,instruction:String="",originals:List<E04Original> = emptyList(),authoredReferenceSource:String?=null,observeReferenceFit:Boolean=false,referenceRefit:JSONObject?=null,themeSelections:Map<String,NexusArtworkPlan.ThemeSelection> = emptyMap()):NexusIntegratedResults.Saved{
        require(pin.profile=="E03"&&pin.kind=="integrated"&&p.uuid.matches(outputId)&&p.sha.matches(requestDigest))
        if(authoredReferenceSource!=null)require(p.sha.matches(authoredReferenceSource)&&originals.size==1)
        if(referenceRefit!=null)require(observeReferenceFit&&originals.isEmpty()&&authoredReferenceSource==null)
        val rows=selected(c,selectedRows,project)
        require(NexusOrdinaryVisualEdition.open(c,"E03",signal)==pin){"The selected Geometry edition changed"}
        return NexusIntegratedExecutables.learningLease(c,"E03"){
            fun current(){
                signal.throwIfCanceled()
                require(NexusControlAssetWork.general(c,"E03")==pin){"The approved model edition changed"}
                selected(c,rows,project)
            }
            current()
            progress("Resolving selected Character, Methodology, Theme and Style")
            val prepared=if(rows.isEmpty())null else NexusArtworkKnowledge.prepare(c,rows,seed,NexusArtworkPlan(themeSelections=themeSelections),signal,"E03")
            // The direction is composed from the actual selected source names;
            // structured construction and real acquired rules accompany it.
            // No technical prompt or authored mesh is required from the user.
            val direction=instruction.ifBlank{rows.joinToString(" · "){row->row.optString("title").ifBlank{row.getString("profile")}}
                .ifBlank{if(originals.isNotEmpty())"Construct editable geometry from the selected original illustrations, inventing coherent unseen surfaces." else
                    "Construct a new original editable three-dimensional design with coherent geometry, materials and functions."}}
            val delivery=NexusIntegratedResults.Delivery(pin,project,outputId=outputId)
            val saved=NexusVisualKnowledge.read(c,pin,signal){native->
                val procedure=prepared?.methodologySource?.let{source->
                    NexusMethodologyProduction.VisualExecution(source,checkNotNull(checkNotNull(prepared).construction.optJSONObject("methodologyProcedure")))
                }
                fun methodPlan(args:JSONObject):JSONObject=JSONObject(native.request(args.put("method","nativeMethodologyTask")
                    .put("expected",pin.revision).toString()))
                procedure?.let{state->checkNotNull(prepared).construction.put("methodologyProcedure",state.runBindings(::methodPlan))}
                val role=edition(native,pin,constructionNodes(prepared?.construction),originals.isNotEmpty())
                val inputs=p.copy(role.defaults).put("instruction",direction)
                    .put("nativeConstruction",prepared?.construction?:JSONObject.NULL)
                    .put("revision",pin.revision).put("seed",p.digest(seed)).put("deterministic",false)
                    .put("surfaceTexture","auto")
                // The selected Character's canonical original can now enter
                // the acquired reference graph directly. The signed decoder's
                // actual view page count controls this, never a UI limit.
                if(referenceRefit!=null)require(role.referenceShape!=null)
                if(originals.isNotEmpty())require(role.referenceShape!=null){"This retained Geometry edition has no acquired reference-image input. The selected originals remain retained; train or select a reference-capable edition."}
                val references=if(rows.isEmpty()&&originals.isEmpty())null else role.referenceShape?.let{shape->
                    NexusGeometryReferenceViews.prepare(c,rows,shape,signal,originals,pin,native,authoredReferenceSource,referenceRefit)}
                if(references!=null&&references.references.length()>0)inputs.put("canonicalReferences",references.references)
                if(references!=null&&references.supplemental.length()>0){
                    require(role.referenceShape?.supplemental==true)
                    inputs.put("supplementalReferences",references.supplemental)
                }
                val referenceRole=if(authoredReferenceSource==null)"owner-selected-original" else NexusProjectVisualReference.ROLE
                val supplied=references?.selected?.let{a->(0 until a.length()).count{a.getJSONObject(it).optString("sourceRole")==referenceRole}}?:0
                if(originals.isNotEmpty()&&supplied<originals.size)progress("Supplying $supplied of ${originals.size} originals to the current acquired reference slots")
                // Preserve the actual defaults and signed operation contract.
                // The native derivative invocation binds and validates every
                // named input, runs the model and retains native output handles.
                val wire=JSONObject().put("method","derivativeInvoke")
                    .put("namespace",pin.namespace).put("revision",pin.revision)
                    .put("operation",role.operation).put("creative",true).put("inputs",inputs)
                current()
                progress("Constructing and checking the model")
                var supplementalDeferred=false
                val response=try{JSONObject(native.request(wire.toString()))}
                    catch(stop:android.os.OperationCanceledException){throw stop}
                    catch(e:Exception){
                        signal.throwIfCanceled()
                        if(referenceRefit!=null||!inputs.has("supplementalReferences")||listOf("E_RESOURCE","E_BUDGET","E_LIMIT","E_CAPACITY").none{e.message.orEmpty().contains(it)})throw e
                        // The signed decoder's ordinary surface context
                        // remains viable even if actual supplemental
                        // observation/fit resources cannot complete today.
                        current();inputs.remove("supplementalReferences");supplementalDeferred=true
                        references?.decisions?.let{rows->for(i in 0 until rows.length())rows.getJSONObject(i).apply{
                            if(optBoolean("suppliedToSupplementalCorrespondence"))put("supplementalAttemptDeferred",true).put("suppliedToSupplementalCorrespondence",false)
                        }}
                        progress("Additional reference observations exceeded the current native grant; retaining the original surface route")
                        JSONObject(native.request(wire.toString()))
                    }
                current()
                val binding=response.getJSONObject("inputBinding")
                require(binding.getString("namespace")==pin.namespace&&binding.getString("revision")==pin.revision&&
                    p.sha.matches(binding.getString("inputsDigest")))
                val artifacts=response.getJSONArray("artifacts")
                require(artifacts.length()==1){"The model has no completed portable surface"}
                val artifact=artifacts.getJSONObject(0)
                require(artifact.getString("mime")==NexusGeometryRetained.MIME&&
                    artifact.getString("namespace")==pin.namespace&&artifact.getString("revision")==pin.revision&&
                    p.sha.matches(artifact.getString("sha256")))
                procedure?.advanceObserved("construct-model",JSONObject().put("artifactSha256",artifact.getString("sha256")).put("operation",role.operation),
                    JSONObject().put("artifactBytes",artifact.getLong("size")).put("modelAvailable",true),::methodPlan)
                fun observedConstruction(pointer:String):JSONObject?{
                    val objects=response.getJSONArray("objects")
                    val construction=(0 until objects.length()).map(objects::getJSONObject).singleOrNull{it.optString("type")=="owned:E03-construction"}?:return null
                    require(construction.getString("namespace")==pin.namespace&&construction.getString("revision")==pin.revision)
                    val objectId=construction.getString("object")
                    val query=JSONObject().put("method","nativeQuery").put("operation","get").put("kind","objects")
                        .put("namespace",pin.namespace).put("revision",pin.revision).put("id",objectId).put("pointer",pointer)
                    for(flag in listOf("hostView","outputView"))if(construction.has(flag))query.put(flag,construction.get(flag))
                    val reply=JSONObject(native.request(query.toString()));val records=reply.getJSONArray("records")
                    require(reply.getBoolean("complete")&&reply.getString("namespace")==pin.namespace&&reply.getString("revision")==pin.revision&&records.length()==1)
                    val record=records.getJSONObject(0)
                    require(record.getString("id")==objectId&&record.getString("pointer")==pointer)
                    if(!record.getBoolean("present"))return null
                    return JSONObject().put("object",objectId).put("namespace",pin.namespace).put("revision",pin.revision)
                        .put("observed",record.getJSONObject("value")).put("inputDigest",binding.getString("inputsDigest"))
                }
                val observedProjectReference=authoredReferenceSource?.let{sourceDigest->
                    val proof=checkNotNull(observedConstruction("/payload/canonicalAppearanceReferences"))
                    require(NexusProjectVisualReference.nativeGeometryMatches(proof.getJSONObject("observed"),checkNotNull(references).selected,sourceDigest)){
                        "The native editable construction did not observe the selected project source"}
                    proof
                }
                val supplementalWitness=if((references?.supplementalSelected?.length()?:0)>0&&!supplementalDeferred){
                    observedConstruction("/payload/supplementalReferenceObservation")?.also{proof->
                        val actual=proof.getJSONObject("observed")
                        val selectedExtra=checkNotNull(references).supplementalSelected
                        require(actual.getInt("sourceCount")==selectedExtra.length()&&
                            p.canonical(actual.getJSONArray("sourceUses"))==p.canonical(selectedExtra)&&
                            actual.get("independentGeometryVerified")==false)
                    }
                }else null
                val referenceFitWitness=if(observeReferenceFit&&originals.isEmpty()&&((references?.selected?.length()?:0)+(if(supplementalDeferred)0 else references?.supplementalSelected?.length()?:0))>=3){
                    try{observedConstruction("/payload/acquiredReferenceRefinement")}
                    catch(e:android.os.OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();null}
                }else null
                response.put("geometryStudio",JSONObject().put("schema","nexus.geometry-studio/2")
                    .put("operation",role.operation).put("seed",seed).put("knowledge",prepared?.evidence?:JSONArray())
                    .put("job",outputId).put("requestDigest",requestDigest)
                    .put("constructionDigest",prepared?.construction?.let{p.digest(it)}?:p.digest("null"))
                    .put("inputDigest",binding.getString("inputsDigest")).put("canonicalAppearanceReferences",references?.selected?:JSONArray())
                    .put("supplementalAppearanceReferences",references?.supplementalSelected?:JSONArray())
                    .put("supplementalResourceDeferred",supplementalDeferred)
                    .put("referenceCoverageDecisions",references?.decisions?:JSONArray()).apply{
                        supplementalWitness?.let{put("supplementalNativeReferenceProof",it)}
                        if(originals.isNotEmpty()){
                        val observedExtra=supplementalWitness?.getJSONObject("observed")
                        val suppliedExtra=if(supplementalDeferred||observedExtra==null||!observedExtra.optBoolean("actualRefinementAttempted")||
                            observedExtra.optString("actualRefinementState")=="incomplete-acquired-supplemental-view-pages")0 else observedExtra.getInt("sourceCount")
                        val exactReferenceSet=originals.map{it.sha}.toSet()
                        fun ownedReferences(a:JSONArray?):Set<String>{
                            if(a==null)return emptySet()
                            return (0 until a.length()).map(a::getJSONObject).filter{it.optString("sourceRole")==referenceRole}
                                .map{it.getString("sourceResourceSha256")}.toSet()
                        }
                        val primary=ownedReferences(references?.selected)
                        val extra=if(suppliedExtra>0)ownedReferences(references?.supplementalSelected)else emptySet()
                        val observed=primary+extra
                        require(exactReferenceSet.all{it in observed}){
                            "The current acquired Geometry route could not observe every selected original. The exact references remain retained for continuation; no partial model was published."
                        }
                        val use=JSONObject().put("selected",originals.size).put("supplied",supplied).put("signedViewSlots",checkNotNull(role.referenceShape).views)
                            .put("supplementalObserved",suppliedExtra).put("allSelectedOriginalsObserved",true)
                            .put("supplementalRefinementSelected",supplementalWitness?.getJSONObject("observed")?.optBoolean("actualRefinementSelected")==true)
                        if(authoredReferenceSource==null){
                            put("ownerOriginalReferences",JSONArray(originals.map{it.json()}));put("ownerReferenceUse",use)
                        }else{
                            put("projectOriginalReferences",JSONArray(originals.map{it.json()}))
                            put("projectReferenceUse",use.put("authoredReferenceSource",authoredReferenceSource).put("ownerSelected",false))
                            put("projectNativeReferenceProof",checkNotNull(observedProjectReference))
                        }
                    }
                        referenceFitWitness?.let{put("acquiredReferenceFitWitness",it)}
                        referenceRefit?.let{put("ownedViewRepair",it)}
                    }
                    .put("typedOnlyCharacterReferencesDueToViewCapacity",references?.typedOnly?:JSONArray()).put("independentQualityVerified",false))
                progress("Retaining the verified GLB")
                NexusIntegratedResults.retain(c,pin,native,response.toString(),signal,delivery,
                    observedGeometry={output:JSONObject,file:java.io.File,exact:JSONObject->
                        val readback=NexusGeometryRetained.observeEditable(file.canonicalFile,exact.getLong("bytes"),
                            exact.getString("sha256"),signal::throwIfCanceled)
                        output.getJSONObject("geometryStudio").put("editableGlbReadback",readback)
                        procedure?.let{state->
                            state.advanceObserved("verify-glb",JSONObject().put("artifactSha256",exact.getString("sha256")),
                                JSONObject().put("glbFramingVerified",true).put("artifactBytes",exact.getLong("bytes"))
                                    .put("editableGlbReadback",readback.getJSONObject("observation")),::methodPlan)
                            output.getJSONObject("geometryStudio").put("methodologyExecution",state.receipt())
                        }
                    })
                val uri=android.net.Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
                    .appendPath("E03").appendPath(delivery.outputId).appendPath(NexusGeometryRetained.FILE).build()
                val (item,file)=NexusIntegratedResults.resolve(c,uri)
                require(item.profile=="E03"&&item.producer==pin.sha&&item.revision==pin.revision&&
                    item.project.orEmpty()==project.orEmpty()&&item.sha==artifact.getString("sha256")&&
                    item.bytes==artifact.getLong("size"))
                NexusIntegratedResults.verify(file,item,signal)
                NexusGeometryRetained.checkGlb(file,item.bytes,signal::throwIfCanceled)
                val reopened=JSONObject(checkNotNull(NexusIntegratedResults.observationReceipt(c,item.id)).toString(Charsets.UTF_8))
                    .getJSONObject("nativeResult").getJSONObject("geometryStudio")
                NexusGeometryRetained.checkEditableReceipt(reopened,item)
                item
            }
            // Publication is a separate durable frontier. The worker can
            // recover this exact output after process death or pause.
            saved
        }
    }
}

/** Single ordinary E03 entry. Native preparation, exact custody and
 * publication remain in GeometryJobs; the current result is not a work wall. */
@Composable
internal fun NexusGeometryStudio(activity:Activity,project:String?,hostIdle:Boolean){
    val app=activity.applicationContext
    val scope=rememberCoroutineScope()
    val draft=remember(app,project){NexusSpatialDraft(app,"E03",project)}
    val labels=linkedMapOf("K01" to "Character","K03" to "Theme","K04" to "Art Style")
    var knowledge by remember(project){mutableStateOf<List<JSONObject>?>(null)}
    var selected by remember(project){mutableStateOf<List<JSONObject>>(emptyList())}
    var originals by remember(project){mutableStateOf(draft.array("originals").let{a->List(a.length()){E04Original.read(a.getJSONObject(it))}})}
    var selectionUnavailable by remember(project){mutableStateOf(draft.choices().isNotEmpty())}
    var missingSelections by remember(project){mutableStateOf<List<Pair<JSONObject,String>>>(emptyList())}
    var picker by androidx.compose.runtime.saveable.rememberSaveable(project){mutableStateOf<String?>(null)}
    var outputEditor by remember(project){mutableStateOf(false)}
    var inspection by remember(project){mutableStateOf("")}
    var busy by remember{mutableStateOf<CancellationSignal?>(null)}
    var status by remember{mutableStateOf("")}
    var result by remember(project){mutableStateOf<NexusIntegratedResults.Saved?>(null)}
    var contents by remember(project){mutableStateOf<JSONObject?>(null)}
    var job by androidx.compose.runtime.saveable.rememberSaveable(project){mutableStateOf(draft.text("job").ifBlank{null})}
    var state by remember(project){mutableStateOf("restoring")}
    var refresh by remember{mutableIntStateOf(0)}
    val form=draft.text("form","Model")
    val running=state in setOf("queued","running")
    val idle=busy==null&&!running&&state!="restoring"&&hostIdle
    val read=remember(project){CancellationSignal()}
    DisposableEffect(read){onDispose{read.cancel();busy?.cancel()}}
    LaunchedEffect(project,job,refresh){
        if(job==null)job=withContext(Dispatchers.IO){NexusGeometryJobs.latest(app,project)?.getString("id")}
        val id=job
        if(id==null){state="";return@LaunchedEffect}
        while(true){
            val row=withContext(Dispatchers.IO){NexusGeometryJobs.read(app,id)}
            if(row==null){state="";status="The retained geometry request is unavailable";break}
            state=row.getString("state");status=row.optString("message")
            if(state in setOf("complete","paused","blocked")){
                val recovered=withContext(Dispatchers.IO){runCatching{NexusGeometryJobs.result(app,row,read,cleanup=false)}}
                result=recovered.getOrNull()
                contents=result?.let{saved->withContext(Dispatchers.IO){runCatching{
                    val stored=NexusIntegratedResults.observationReceipt(app,saved.id)?.let{
                        JSONObject(it.toString(Charsets.UTF_8)).getJSONObject("nativeResult").getJSONObject("geometryStudio")
                    }
                    val readback=stored?.optJSONObject("editableGlbReadback")
                    if(stored!=null&&readback!=null){
                        NexusGeometryRetained.checkEditableReceipt(stored,saved)
                        readback.getJSONObject("observation")
                    }else{
                        val (_,file)=NexusIntegratedResults.resolve(app,NexusIntegratedResults.uri(app,saved))
                        NexusGeometryRetained.observeEditable(file,saved.bytes,saved.sha,read::throwIfCanceled).getJSONObject("observation")
                    }
                }.getOrNull()}}
                if(state=="complete"&&result==null)status=recovered.exceptionOrNull()?.message?:"Completed model cannot be reopened"
                break
            }
            delay(700)
        }
    }
    suspend fun reload(){
        try{
            val retained=withContext(Dispatchers.IO){draft.restoreKnowledge(app,read)}
            selected=retained.available;missingSelections=retained.missing
            selectionUnavailable=missingSelections.isNotEmpty()
            knowledge=withContext(Dispatchers.IO){NexusKnowledgeFiles.entries(app,read).filter{
                NexusArtworkKnowledge.compatibleGeometry(it)&&it.optString("profile") in labels&&it.optString("project").let{p->p.isBlank()||p==project.orEmpty()}
            }.sortedBy{it.optString("title").lowercase(java.util.Locale.ROOT)}}
        }catch(e:CancellationException){throw e}
        catch(e:Exception){status=e.message?:"Exact selected Knowledge is unavailable"}
    }
    LaunchedEffect(read){reload()}
    val images=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
        if(uris.isNotEmpty()&&idle){
            val signal=CancellationSignal();busy=signal
            scope.launch{try{
                val retained=withContext(Dispatchers.IO){uris.map{signal.throwIfCanceled();E04Original.capture(app,it,signal)}}
                originals=(originals+retained).distinctBy{it.sha}
                draft.put("originals",JSONArray(originals.map{it.json()}));status="Original illustrations retained"
            }catch(cancel:CancellationException){signal.cancel();throw cancel}
            catch(e:Exception){status=e.message?:"Illustration unavailable"}finally{if(busy===signal)busy=null}}
        }
    }
    fun open(saved:NexusIntegratedResults.Saved){
        runCatching{check(NexusFileOpen.openNative(activity,NexusIntegratedResults.uri(app,saved),saved.mime,saved.name+".glb",-1L))}
            .onFailure{status=it.message?:"The exact model viewer is unavailable"}
    }
    fun create(){
        if(!idle||selectionUnavailable)return
        val signal=CancellationSignal();busy=signal;result=null;contents=null;status="Preparing E03"
        val exact=selected;val references=originals
        // Scene is an actual production purpose. No user-authored placeholder,
        // instruction editor or fixed model prompt is required.
        val purpose=if(form=="Scene")"Construct a new original editable three-dimensional environment with coherent objects, geometry and materials." else ""
        scope.launch{try{
            val id=withContext(Dispatchers.IO){NexusGeometryJobs.enqueue(app,project,exact,signal,instruction=purpose,originals=references,themeSelections=draft.themeSelections(exact))}
            job=id;draft.put("job",id);state="queued";status="Model production queued";refresh++
        }catch(cancel:CancellationException){signal.cancel();throw cancel}
        catch(e:Exception){status=e.message?:"Model unavailable"}
        catch(_:LinkageError){status="The native Geometry runtime could not be opened"}
        finally{if(busy===signal)busy=null}}
    }
    val contextual=LocalNexusContextualChrome.current
    LaunchedEffect(picker,outputEditor,inspection){contextual(picker!=null||outputEditor||inspection.isNotEmpty())}
    DisposableEffect(Unit){onDispose{contextual(false)}}
    picker?.let{role->
        NexusSpatialKnowledgePicker(activity,role,labels.getValue(role),knowledge,selected,{row->
            run{
                val id=row.getString("namespace")
                selected=if(selected.any{it.getString("sha256")==row.getString("sha256")})selected.filterNot{it.getString("namespace")==id}
                    else selected.filterNot{it.getString("namespace")==id||(role !in setOf("K01","K03")&&it.getString("profile")==role)}+row
                missingSelections=missingSelections.filterNot{it.first.optString("namespace")==id}
                draft.choose(selected+missingSelections.map{it.first})
                selectionUnavailable=missingSelections.isNotEmpty()
            }
        },{picker=null})
        return
    }
    androidx.activity.compose.BackHandler(enabled=outputEditor||inspection.isNotEmpty()){
        if(inspection.isNotEmpty())inspection="" else outputEditor=false
    }
    Column(Modifier.fillMaxSize().padding(horizontal=24.dp).verticalScroll(rememberScrollState()).padding(bottom=100.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        if(outputEditor){
            Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){Text("Model output",Modifier.weight(1f),fontSize=25.sp,color=NexusVisual.text)
                NexusFloatingAction("Close","Close model output"){outputEditor=false}}
            Text("GLB",fontSize=26.sp,color=NexusVisual.text)
            val actual=contents
            if(actual==null)Text("Editable geometry and materials. Model contents become available from the independently reopened result.",color=NexusVisual.muted)
            else{
                Text("Mesh and materials",fontSize=17.sp,color=NexusVisual.text)
                Text("${actual.optLong("vertices")} vertices · ${actual.optLong("triangles")} triangles",color=NexusVisual.muted)
                Text("${actual.optLong("materials")} materials · ${actual.optLong("embeddedImages")} embedded images",color=NexusVisual.muted)
                if(actual.has("animations"))Text("${actual.optLong("animations")} animation clips · ${actual.optLong("skins")} skins",color=NexusVisual.muted)
                Text("Skin and deformation",fontSize=17.sp,color=NexusVisual.text)
                Text("${actual.optLong("riggedPrimitives")} rigged primitives",color=NexusVisual.muted)
                val assembly=actual.optJSONObject("assemblyReadback")
                assembly?.let{Text("${it.optLong("completeMorphPrimitives")} complete morph primitives",color=NexusVisual.muted)}
                result?.let{saved->NexusSpatialAction("Inspect model contents"){open(saved)}}
            }
            NexusSpatialPrimary("Done"){outputEditor=false}
        }else if(inspection.isNotEmpty()){
            Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                Text(if(inspection=="materials")"Model surfaces" else "Editable animation",Modifier.weight(1f),fontSize=23.sp,color=NexusVisual.text)
                NexusFloatingAction("Close","Return to creation"){inspection=""}
            }
            if(inspection=="materials")NexusGeometryMaterialPanel(activity,project,idle,result) else NexusGeometryMotionPanel(activity,project,idle,result)
        }else{
            Text("E03",fontSize=11.sp,letterSpacing=1.sp,color=NexusVisual.muted)
            Text("3D creation",fontSize=27.sp,color=NexusVisual.text)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(24.dp)){
                for(option in listOf("Model","Scene","Animation"))Text(option,Modifier.clickable(enabled=idle){draft.put("form",option)}.padding(vertical=10.dp),
                    color=if(form==option)NexusVisual.accent else NexusVisual.muted,fontSize=15.sp)
            }
            if(form=="Animation"){
                result?.let{saved->NexusSpatialAction(saved.name,"Inspect"){open(saved)}}
                NexusSpatialAction("Editable model motion","Choose model and motion",idle){inspection="motion"}
            }else{
                originals.firstOrNull()?.let{NexusSpatialOriginalPreview(app,it,Modifier.fillMaxWidth().heightIn(max=300.dp))}
                NexusSpatialAction("Illustration",if(originals.isEmpty())"Choose" else "${originals.size} selected",idle){images.launch(arrayOf("image/*"))}
                originals.forEach{ref->NexusSpatialAction("${ref.width} × ${ref.height}","Remove",idle){
                    originals=originals.filterNot{it.sha==ref.sha};draft.put("originals",JSONArray(originals.map{it.json()}))
                }}
                NexusSpatialAction("Existing model","Edit surfaces",idle){inspection="materials"}
                for((role,title) in labels){
                    val chosen=selected.filter{it.optString("profile")==role}
                    NexusSpatialAction(title,chosen.joinToString(" · "){it.optString("title")}.ifBlank{"Choose"},idle){picker=role}
                    if(role=="K03")chosen.forEach{theme->NexusSpatialThemeControls(app,draft,theme,idle)}
                    if(role=="K01")chosen.forEach{character->NexusSpatialAction(character.optString("title").ifBlank{"Selected Character"},"Inspect model"){
                        runCatching{activity.startActivity(NexusKnowledgeFiles.opening(activity,character))}
                            .onFailure{status=it.message?:"Exact Character file unavailable"}
                    }}
                }
            }
            if(selectionUnavailable){
                Text(status,color=NexusVisual.error)
                NexusSpatialAction("Retry exact selection",enabled=idle){scope.launch{reload()}}
                missingSelections.forEach{(choice,reason)->
                    Text(reason,color=NexusVisual.muted,fontSize=12.sp)
                    NexusSpatialAction(choice.optString("title").ifBlank{"Unavailable Knowledge"},"Remove",idle){
                        missingSelections=missingSelections.filterNot{it.first.optString("sha256")==choice.optString("sha256")}
                        draft.choose(selected+missingSelections.map{it.first});selectionUnavailable=missingSelections.isNotEmpty()
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            Text("OUTPUT",fontSize=11.sp,letterSpacing=1.sp,color=NexusVisual.muted)
            NexusSpatialAction("GLB · Editable ${if(form=="Scene")"scene" else "model"}","",idle){outputEditor=true}
            if(running)NexusSpatialPrimary("Pause"){job?.let{id->scope.launch{withContext(Dispatchers.IO){NexusGeometryJobs.pause(app,id)};refresh++}}}
            else if(busy!=null)NexusSpatialPrimary("Stop"){busy?.cancel()}
            else if(form!="Animation")NexusSpatialPrimary("Create",idle&&!selectionUnavailable){create()}
            if(state in setOf("paused","blocked")&&job!=null)NexusSpatialAction("Resume same model",enabled=idle){
                val id=checkNotNull(job);scope.launch{withContext(Dispatchers.IO){NexusGeometryJobs.resume(app,id)};state="queued";refresh++}
            }
            if(status.isNotBlank())Text(status,color=NexusVisual.muted,fontSize=13.sp)
            result?.let{saved->
                NexusSpatialAction("Open current model","GLB",idle){open(saved)}
                NexusSpatialAction("Inspect editable contents",enabled=idle){outputEditor=true}
                NexusSpatialAction("Edit model surfaces",enabled=idle){inspection="materials"}
                NexusSpatialAction("Animate editable model",enabled=idle){inspection="motion"}
            }
        }
    }
}
