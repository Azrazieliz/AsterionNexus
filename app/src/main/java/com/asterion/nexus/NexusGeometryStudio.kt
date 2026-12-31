package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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
        for(role in roles.drop(1))require(exact.count{it.getString("profile")==role}<=1)
        return exact
    }
    fun run(c:Context,project:String?,selectedRows:List<JSONObject>,seed:String,signal:CancellationSignal,
            pin:NexusPrivateReviewSource.Binding,outputId:String,requestDigest:String,
            progress:(String)->Unit,instruction:String="",originals:List<E04Original> = emptyList(),authoredReferenceSource:String?=null,observeReferenceFit:Boolean=false,referenceRefit:JSONObject?=null):NexusIntegratedResults.Saved{
        require(pin.profile=="E03"&&pin.kind=="integrated"&&p.uuid.matches(outputId)&&p.sha.matches(requestDigest))
        if(authoredReferenceSource!=null)require(p.sha.matches(authoredReferenceSource)&&originals.size==1)
        if(referenceRefit!=null)require(observeReferenceFit&&originals.isEmpty()&&authoredReferenceSource==null)
        val rows=selected(c,selectedRows,project)
        require(rows.isNotEmpty()||instruction.isNotBlank()||originals.isNotEmpty())
        require(NexusOrdinaryVisualEdition.open(c,"E03",signal)==pin){"The selected Geometry edition changed"}
        return NexusIntegratedExecutables.learningLease(c,"E03"){
            fun current(){
                signal.throwIfCanceled()
                require(NexusControlAssetWork.general(c,"E03")==pin){"The approved model edition changed"}
                selected(c,rows,project)
            }
            current()
            progress("Resolving selected Character, Methodology, Theme and Style")
            val prepared=if(rows.isEmpty())null else NexusArtworkKnowledge.prepare(c,rows,seed,NexusArtworkPlan(),signal,"E03")
            // The direction is composed from the actual selected source names;
            // structured construction and real acquired rules accompany it.
            // No technical prompt or authored mesh is required from the user.
            val direction=instruction.ifBlank{rows.joinToString(" · "){row->row.optString("title").ifBlank{row.getString("profile")}}
                .ifBlank{"Construct an editable 3D model from the selected original references."}}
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

/** No manual sculpting controls. Creation uses the existing signed producer;
 * all modeling decisions and repair occur inside E03. The viewer is for
 * inspection and playback of articulated results. */
@Composable
internal fun NexusGeometryStudio(activity:Activity,project:String?,hostIdle:Boolean){
    val app=activity.applicationContext
    val scope=rememberCoroutineScope()
    val labels=linkedMapOf("K01" to "Character","K02" to "Methodology","K03" to "Theme","K04" to "Art Style")
    var knowledge by remember(project){mutableStateOf<List<JSONObject>?>(null)}
    var selected by remember(project){mutableStateOf<Map<String,JSONObject>>(emptyMap())}
    var originals by remember(project){mutableStateOf<List<E04Original>>(emptyList())}
    var instruction by androidx.compose.runtime.saveable.rememberSaveable(project){mutableStateOf("")}
    var picker by remember{mutableStateOf<String?>(null)}
    var training by remember{mutableStateOf(false)}
    var filter by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf<CancellationSignal?>(null)}
    var status by remember{mutableStateOf("")}
    var result by remember(project){mutableStateOf<NexusIntegratedResults.Saved?>(null)}
    var trial by remember(project){mutableStateOf<NexusGeometryPrivateTrial.Result?>(null)}
    val candidate by produceState<String?>(null,project,training){while(true){value=withContext(Dispatchers.IO){NexusGeometryPrivateTrial.latest(app)};delay(1500)}}
    val heldoutStatus by produceState<JSONObject?>(null,candidate){val id=candidate?:return@produceState
        withContext(Dispatchers.IO){NexusGeometryHeldoutTrial.enqueue(app,id)}
        while(true){value=withContext(Dispatchers.IO){runCatching{NexusGeometryHeldoutTrial.status(app,id)}.getOrNull()};delay(1600)}
    }
    var job by androidx.compose.runtime.saveable.rememberSaveable(project){mutableStateOf<String?>(null)}
    var state by remember(project){mutableStateOf("")}
    var refresh by remember{mutableIntStateOf(0)}
    val running=state in setOf("queued","running")
    val idle=busy==null&&!running&&hostIdle
    val images=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
        if(uris.isNotEmpty()&&idle){
            val signal=CancellationSignal();busy=signal
            scope.launch{try{
                val retained=withContext(Dispatchers.IO){uris.map{signal.throwIfCanceled();E04Original.capture(app,it,signal)}}
                originals=(originals+retained).distinctBy{it.sha};status="Original illustrations retained"
            }catch(cancel:CancellationException){signal.cancel();throw cancel}
            catch(e:Exception){status=e.message?:"Original illustration unavailable"}finally{if(busy===signal)busy=null}}
        }
    }
    val read=remember(project){CancellationSignal()}
    DisposableEffect(read){onDispose{read.cancel();busy?.cancel()}}
    LaunchedEffect(project,job,refresh){
        if(job==null)job=withContext(Dispatchers.IO){NexusGeometryJobs.latest(app,project)?.getString("id")}
        val id=job?:return@LaunchedEffect
        while(true){
            val row=withContext(Dispatchers.IO){NexusGeometryJobs.read(app,id)}?:break
            state=row.getString("state");status=row.optString("message")
            if(state in setOf("complete","paused","blocked")){
                result=withContext(Dispatchers.IO){runCatching{NexusGeometryJobs.result(app,row,read,cleanup=false)}.getOrNull()}
                trial=withContext(Dispatchers.IO){runCatching{NexusGeometryJobs.privateResult(app,row,read)}.getOrNull()}
                break
            }
            delay(700)
        }
    }
    LaunchedEffect(read){
        knowledge=try{withContext(Dispatchers.IO){
            NexusKnowledgeFiles.entries(app,read).filter{NexusArtworkKnowledge.compatibleGeometry(it)&&
                it.optString("profile") in labels&&it.optString("project").let{p->p.isBlank()||p==project.orEmpty()}}
                .sortedBy{it.optString("title").lowercase(java.util.Locale.ROOT)}
        }}catch(cancel:CancellationException){throw cancel}catch(_:Exception){emptyList()}
    }
    fun label(row:JSONObject)=row.optString("title").ifBlank{labels.getValue(row.getString("profile"))}
    fun create(reviewJob:String?=null){
        if(!idle||selected.isEmpty()&&(reviewJob!=null||instruction.isBlank()&&originals.isEmpty()))return
        val exact=selected.values.toList();val prompt=instruction;val references=originals
        val signal=CancellationSignal();busy=signal;result=null;trial=null;status="Preparing E03"
        scope.launch{
            try{
                val id=withContext(Dispatchers.IO){NexusGeometryJobs.enqueue(app,project,exact,signal,reviewJob,prompt,references)}
                signal.throwIfCanceled();job=id;state="queued";status="Model production queued";refresh++
            }catch(cancel:CancellationException){signal.cancel();throw cancel}
            catch(e:Exception){status=if(signal.isCanceled)"Stopped. Previously completed models are retained." else e.message?:"Model unavailable"}
            catch(_:LinkageError){status="The native Geometry runtime could not be opened."}
            finally{if(busy===signal)busy=null}
        }
    }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(10.dp)){
        Text("3D Studio",style=MaterialTheme.typography.headlineSmall)
        Text("Describe a model, choose original illustrations or Knowledge. E03 constructs and corrects it.",style=MaterialTheme.typography.bodyMedium)
        OutlinedTextField(instruction,{instruction=it},label={Text("Describe your model")},enabled=idle,modifier=Modifier.fillMaxWidth())
        OutlinedButton(enabled=idle,onClick={images.launch(arrayOf("image/*"))},modifier=Modifier.fillMaxWidth()){Text("Choose reference illustrations · ${originals.size}")}
        for((i,original)in originals.withIndex())Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text("${i+1} · ${original.width} × ${original.height}");TextButton(enabled=idle,onClick={originals=originals.filterNot{it.sha==original.sha}}){Text("Remove")}
        }
        for((role,title) in labels){
            val chosen=selected.values.filter{it.getString("profile")==role}
            OutlinedButton(onClick={picker=role;filter=""},enabled=idle,modifier=Modifier.fillMaxWidth()){
                Column(Modifier.fillMaxWidth()){
                    Text(title,style=MaterialTheme.typography.labelLarge)
                    Text(chosen.joinToString(", ",transform=::label).ifBlank{"Choose"},style=MaterialTheme.typography.bodyMedium)
                }
            }
        }
        if(running)OutlinedButton(onClick={
            val id=job?:return@OutlinedButton
            scope.launch{withContext(Dispatchers.IO){NexusGeometryJobs.pause(app,id)};refresh++}
        },modifier=Modifier.fillMaxWidth()){Text("Pause")}
        else if(busy==null){
            Button(onClick={create()},enabled=idle&&(selected.isNotEmpty()||instruction.isNotBlank()||originals.isNotEmpty()),modifier=Modifier.fillMaxWidth()){Text("Create model")}
            candidate?.let{review->OutlinedButton(onClick={create(review)},enabled=idle&&selected.isNotEmpty()&&originals.isEmpty(),modifier=Modifier.fillMaxWidth()){Text("Test learned model")}}
        }
        else OutlinedButton(onClick={busy?.cancel()},modifier=Modifier.fillMaxWidth()){Text("Stop")}
        if(state in setOf("paused","blocked")&&job!=null)TextButton(enabled=idle,onClick={
            val id=job?:return@TextButton
            scope.launch{withContext(Dispatchers.IO){NexusGeometryJobs.resume(app,id)};state="queued";refresh++}
        }){Text("Continue same model")}
        if(status.isNotBlank())Text(status,style=MaterialTheme.typography.bodyMedium)
        result?.let{saved->
            Button(enabled=idle,onClick={
                try{
                    check(NexusFileOpen.openNative(activity,NexusIntegratedResults.uri(app,saved),saved.mime,saved.name+".glb",-1L))
                }catch(_:Exception){activity.startActivity(NexusExecutableResultsActivity.focus(activity,NexusResultIndex.media(saved)))}
            },modifier=Modifier.fillMaxWidth()){Text("Inspect model in 3D")}
        }
        heldoutStatus?.let{held->
            Text(held.optString("message"),style=MaterialTheme.typography.bodySmall)
            if(held.optString("state")=="blocked"&&candidate!=null)TextButton(enabled=idle,onClick={
                val id=checkNotNull(candidate);val signal=CancellationSignal();busy=signal
                scope.launch{try{withContext(Dispatchers.IO){NexusGeometryHeldoutTrial.enqueue(app,id,retryBlocked=true)}}catch(e:Exception){status=e.message?:"Could not continue the review"}finally{if(busy===signal)busy=null}}
            }){Text("Continue the same review")}
            if(held.optString("state")=="complete"&&candidate!=null)TextButton(enabled=idle,onClick={
                val id=checkNotNull(candidate);val signal=CancellationSignal();busy=signal
                scope.launch{try{trial=withContext(Dispatchers.IO){NexusGeometryHeldoutTrial.result(app,id,signal)}}catch(e:Exception){status=e.message?:"Held-out model unavailable"}finally{if(busy===signal)busy=null}}
            }){Text("Inspect automatic review model")}
        }
        trial?.let{review->
            Text("Actual private trial · independent structural readback. Artistic quality is not yet accepted.",style=MaterialTheme.typography.bodySmall)
            Button(enabled=idle,onClick={activity.startActivity(android.content.Intent(activity,NexusGltfActivity::class.java).setData(NexusGeometryPrivateTrial.uri(app,review)).putExtra("title","Private Geometry review"))},modifier=Modifier.fillMaxWidth()){Text("Inspect learned model in 3D")}
        }
        TextButton(enabled=idle,onClick={activity.startActivity(NexusExecutableResultsActivity.intent(activity,"E03",project))}){
            Text("Saved models")
        }
        var showMotion by remember(project){mutableStateOf(false)}
        TextButton(enabled=idle,onClick={showMotion=!showMotion}){Text(if(showMotion)"Hide editable model motion" else "Editable model motion")}
        if(showMotion)NexusGeometryMotionPanel(activity,project,idle)
        var showMaterials by remember(project){mutableStateOf(false)}
        TextButton(enabled=idle,onClick={showMaterials=!showMaterials}){Text(if(showMaterials)"Hide surface materials" else "Edit surface materials")}
        if(showMaterials)NexusGeometryMaterialPanel(activity,project,idle)
        TextButton(enabled=idle,onClick={training=true}){Text("Train")}
    }
    if(training)NexusSelfTrainingAction(activity,"E03",""){training=false}
    picker?.let{role->
        AlertDialog(onDismissRequest={picker=null},title={Text(labels.getValue(role))},text={
            Column(verticalArrangement=Arrangement.spacedBy(7.dp)){
                OutlinedTextField(filter,{filter=it},singleLine=true,label={Text("Find Knowledge")})
                val rows=knowledge.orEmpty().filter{it.getString("profile")==role&&label(it).contains(filter,ignoreCase=true)}
                if(rows.isEmpty())Text(if(knowledge==null)"Loading Knowledge…" else "No matching saved Knowledge")
                LazyColumn(Modifier.heightIn(max=360.dp)){
                    items(rows,key={it.getString("namespace")}){row->
                        val id=row.getString("namespace")
                        TextButton(onClick={
                            selected=if(id in selected)selected-id
                                else if(role=="K01") selected+(id to row)
                                else selected.filterValues{it.getString("profile")!=role}+(id to row)
                            if(role!="K01")picker=null
                        },modifier=Modifier.fillMaxWidth()){
                            Text((if(id in selected)"✓ " else "")+label(row),modifier=Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        },confirmButton={TextButton(onClick={picker=null}){Text("Done")}})
    }
}
