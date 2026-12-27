package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/** Host review of actual native results. The native runtime owns recognition,
 * protected comparisons, evidence resources and inference. This class merely
 * consumes its authenticated retained task and review interfaces. */
internal class NexusNativeRecognitionReview(private val namespace:String,private val revision:String,
                                             private val request:(JSONObject)->JSONObject){
    data class Original(val sourceKey:String,val sha256:String,val bytes:Long,
                        val location:NexusNativeReviewEvidence.Location?=null,val sourceRevision:String?=null,
                        val legacyKey:String=sourceKey){
        init{require(hex.matches(sourceKey)&&hex.matches(legacyKey)&&hex.matches(sha256)&&bytes>0&&
            (location==null||location.key==sourceKey)&&(sourceRevision==null||hex.matches(sourceRevision)))}
    }
    data class Page<T>(val items:List<T>,val next:Long?)
    data class Task(val id:String,val label:String)
    data class Output(val task:Task,val witness:JSONObject,val id:String,val source:JSONObject,val reinspection:JSONObject?=null)
    data class Subject(val index:Long,val offer:JSONObject)
    data class Subjects(val reading:Int,val readingCount:Int,val page:Page<Subject>)
    data class Decision(val output:Output,val reading:Int,val subject:Subject,val index:Int?,val value:JSONObject?)
    data class Candidate(val index:Int,val pageIndex:Int?,val descriptor:JSONObject?,val row:JSONObject)
    data class Scope(val kind:String,val family:String?=null){
        init{require(kind in setOf("region","hypothesis","attribute")&&((kind=="attribute")==!family.isNullOrBlank()))}
        fun requireSubject(subject:Subject){
            if(kind=="hypothesis")require(subject.offer.getBoolean("hasDecision")){"No retained identity decision"}
            if(kind=="attribute"){
                val families=subject.offer.getJSONArray("families")
                require((0 until families.length()).any{families.getString(it)==family}){"No such retained observation family"}
            }
        }
        fun label()=if(family==null)kind else "$kind · $family"
    }
    data class Comparison(val baseline:Decision,val scope:Scope,val alternative:Output,val reading:Int,
                          val proof:JSONObject,val reinspection:JSONObject?)
    companion object{
        /** Explicit selected identity is the only negative teaching source.
         * Unknown/abstained classifications do not assert every CH absent.
         * A confirmed replacement disproves only a complete previously
         * identified CH on this same revalidated region. */
        fun identityTeachingLabels(choice:String,selected:String,baseline:JSONObject?):List<Pair<String,Boolean>>{
            val valid=Regex("CH[0-9]+")
            if(!selected.matches(valid))return emptyList()
            if(choice=="reject")return listOf(selected to false)
            if(choice!="propose-candidate")return emptyList()
            val old=baseline?.optString("identity")?.takeIf{it.matches(valid)&&it!=selected&&
                baseline.optString("status")=="identified-inferred"&&baseline.opt("complete")==true}
            return listOf(selected to true)+listOfNotNull(old?.let{it to false})
        }

        private val hex=Regex("[0-9a-f]{64}")
        internal fun validateTaxonomyTermPin(value:JSONObject){
            val term=value.getString("term");val family=value.getString("family")
            require(value.getString("schema")=="nexus.signed-k07-subject-term/1"&&value.getString("scope")=="subject"&&
                value.get("canonicalWrite")==false&&value.getString("namespace").isNotBlank()&&
                hex.matches(value.getString("revision"))&&hex.matches(value.getString("sha256"))&&hex.matches(value.getString("entryDigest"))&&
                (!value.has("semanticDigest")||hex.matches(value.getString("semanticDigest")))&&
                family.matches(Regex("[A-Za-z]+"))&&family!="CH"&&family!="SE"&&term.startsWith(family)&&
                term.matches(Regex("[A-Za-z][A-Za-z0-9._:-]*"))&&value.getString("name").isNotBlank())
        }
        internal val correctionChoices=setOf("propose-protected-correction","reject-protected-correction","abstain-protected-correction")
        internal fun validateComparison(proof:JSONObject,namespace:String,revision:String,
                                        objectId:String,reading:Int,subject:String,scope:Scope,
                                        alternativeId:String,alternativeReading:Int,newInference:Boolean){
            require(proof.getString("schema")=="asterion.retained-recognition-correction/1"&&
                proof.getString("namespace")==namespace&&proof.getString("revision")==revision&&
                proof.getString("object")==objectId&&proof.getInt("reading")==reading&&
                proof.getString("alternativeObject")==alternativeId&&proof.getInt("alternativeReading")==alternativeReading&&
                proof.getString("subject")==subject&&proof.getString("kind")==scope.kind&&
                (if(scope.family==null)proof.isNull("family") else proof.getString("family")==scope.family)&&
                proof.has("before")&&!proof.isNull("before")&&proof.has("after")&&!proof.isNull("after")){
                "Native correction scope changed"
            }
            val selection=proof.getJSONObject("selection")
            val v=proof.getJSONObject("verification")
            require(selection.getString("namespace")==namespace&&selection.getString("revision")==revision&&
                selection.getString("object")==alternativeId&&selection.getString("nativePath").isNotBlank()&&
                v.getString("sourceEvidence")=="exact"&&v.getString("unselectedSemanticFields")=="exact"&&
                v.getString("rawProposals")=="separately-retained"&&v.get("canonicalPublication")==false&&
                v.get("newInference")==newInference&&v.getString("independentAcceptance")=="pending"&&
                v.getLong("actualSemanticChanges")>0&&v.getLong("protectedFieldsCompared")>0&&
                v.getLong("selectedProjectionsCompared")>0&&v.getLong("verifiedActualEvidencePages")>=0&&
                v.get("pageTransportIdentityIsNotSemanticEquality")==true){
                "Native protected comparison was not established"
            }
        }
        private fun canonical(v:Any?):String=when(v){
            null,JSONObject.NULL->"null"
            is JSONObject->v.keys().asSequence().sorted().joinToString(",","{","}"){JSONObject.quote(it)+":"+canonical(v.get(it))}
            is JSONArray->(0 until v.length()).joinToString(",","[","]"){canonical(v.get(it))}
            is String->JSONObject.quote(v)
            is Boolean,is Number->v.toString()
            else->throw IllegalArgumentException("Unsupported native evidence value")
        }
        fun digest(v:Any?):String=MessageDigest.getInstance("SHA-256").digest(canonical(v).toByteArray(Charsets.UTF_8))
            .joinToString(""){"%02x".format(it.toInt() and 255)}
        fun sourceMatches(source:JSONObject,original:Original):Boolean=
            source.optString("sha256")==original.sha256&&
                (source.opt("size") as? Number)?.let{it.toLong()==original.bytes&&it.toDouble()==original.bytes.toDouble()}==true
        fun witness(result:JSONObject,task:String,namespace:String,revision:String):JSONObject{
            require(result.getString("namespace")==namespace&&result.getString("revision")==revision&&result.get("published")==false){"Foreign or published result cannot enter local recognition review"}
            val w=result.getJSONObject("taskCheckpoint")
            require(w.getString("task")==task&&w.getString("checkpoint").isNotBlank()&&w.getLong("stage")>=0&&
                w.get("recoveredActualBytes")==true&&w.get("newExecution")==false){"Actual completed checkpoint required"}
            return JSONObject(w.toString())
        }
        fun candidateRows(reply:JSONObject,descriptor:JSONObject,namespace:String,revision:String,id:String,path:String):JSONArray{
            val s=reply.getJSONObject("selection");val e=s.getJSONObject("evidenceResource")
            require(reply.getString("schema")=="asterion.recognition-evidence-read/1"&&reply.get("readOnly")==true&&
                s.getString("namespace")==namespace&&s.getString("revision")==revision&&s.getString("object")==id&&
                s.getString("nativePath")==path&&e.getString("pointer")=="/content/candidates"&&
                e.getString("object")==descriptor.getString("resource")&&hex.matches(descriptor.getString("sha256"))&&
                e.getString("sha256")==descriptor.getString("sha256")&&digest(reply.getJSONObject("page"))==digest(descriptor)){
                "Recognition candidate page changed"
            }
            return reply.getJSONArray("value")
        }
    }
    private fun call(method:String,operation:String,configure:JSONObject.()->Unit):JSONObject=
        request(JSONObject().put("method",method).put("operation",operation).put("namespace",namespace).put("revision",revision).apply(configure))
    private fun pointer(id:String,path:String):Any?{
        val value=call("nativeQuery","get"){put("kind","objects");put("id",id);put("pointer",path)}
        require(value.getString("namespace")==namespace&&value.getString("revision")==revision&&value.get("complete")==true){"Native object scope changed"}
        val rows=value.getJSONArray("records")
        if(rows.length()==0)return null
        require(rows.length()==1)
        val row=rows.getJSONObject(0)
        require(row.getString("id")==id&&row.getString("pointer")==path)
        return if(row.getBoolean("present"))row.get("value") else null
    }
    fun tasks(after:Long?):Page<Task>{
        val value=call("derivativeTask","list"){put("limit",16);if(after!=null)put("after",after)}
        require(value.getString("protocol")=="asterion.action-task-list/1")
        val rows=value.getJSONArray("tasks");require(rows.length()<=16)
        val items=(0 until rows.length()).mapNotNull{index->
            val row=rows.getJSONObject(index);val t=row.getJSONObject("task")
            if(t.getString("status")!="completed")null
            else Task(t.getString("id"),row.optString("action",t.getString("id")))
        }
        val next=if(value.getBoolean("complete")||value.isNull("after"))null else value.getLong("after")
        require(next==null||next>(after?:-1L)){"Task pagination made no progress"}
        return Page(items,next)
    }
    fun outputs(task:Task,original:Original):List<Output>{
        val result=call("derivativeTask","result"){put("task",task.id)}
        val w=witness(result,task.id,namespace,revision)
        val rows=result.getJSONArray("outputs")
        val found=ArrayList<Output>()
        val seen=HashSet<String>()
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            if(!row.has("object")||row.optString("namespace")!=namespace||row.optString("revision")!=revision||row.opt("outputView")!=false)continue
            val id=row.getString("object")
            if(!seen.add(id))continue
            if(pointer(id,"/payload/role")!="executable.results"||pointer(id,"/payload/canonical_write")!=false)continue
            val source=pointer(id,"/payload/source") as? JSONObject?:continue
            if(sourceMatches(source,original))found.add(Output(task,w,id,source,result.optJSONObject("recognitionCorrection")))
        }
        return found
    }
    fun subjects(output:Output,reading:Int,after:Long):Subjects{
        require(reading>=0&&after>=0)
        val result=call("nativeRecognitionCorrection","prepare"){put("object",output.id);put("reading",reading);put("after",after);put("limit",24)}
        require(result.getString("namespace")==namespace&&result.getString("revision")==revision&&result.getString("object")==output.id&&
            result.getInt("reading")==reading&&result.getString("scope")=="actual-retained-alternative-selection")
        val count=result.getInt("readingCount");require(reading<count)
        val rows=result.getJSONArray("subjects");require(rows.length()<=24)
        val page=(0 until rows.length()).map{Subject(Math.addExact(after,it.toLong()),rows.getJSONObject(it))}
        val next=if(result.isNull("next"))null else result.getLong("next")
        require(next==null||next==Math.addExact(after,rows.length().toLong())&&next>after){"Native subject pagination changed"}
        return Subjects(reading,count,Page(page,next))
    }
    fun decision(output:Output,reading:Int,subject:Subject):Decision{
        val identity=subject.offer.getString("subject")
        if(!subject.offer.getBoolean("hasDecision"))return Decision(output,reading,subject,null,null)
        val prefix="/payload/interpretations/$reading/identifications"
        // Usually the actual subject and decision share the same index.
        // Fall back to the admitted native array if their ordering differs.
        val indexed=pointer(output.id,"$prefix/${subject.index}") as? JSONObject
        val selected=if(indexed!=null&&indexed.optString("subject")==identity&&subject.index<=Int.MAX_VALUE)
            Pair(subject.index.toInt(),indexed)
        else{
            val rows=pointer(output.id,prefix) as? JSONArray?:error("Native decision unavailable")
            val matches=(0 until rows.length()).mapNotNull{index->rows.getJSONObject(index).takeIf{it.optString("subject")==identity}?.let{index to it}}
            require(matches.size==1){"Missing or ambiguous native subject decision"};matches.single()
        }
        require(selected.second.get("canonical_write")==false){"Canonical effect must not enter host review"}
        return Decision(output,reading,subject,selected.first,selected.second)
    }
    /** Read actual subject observations through the same revision-pinned query
     * used for decisions. No classification or probability is computed here. */
    fun observations(decision:Decision):JSONObject{
        val prefix="/payload/interpretations/"+decision.reading+"/subjects/"+decision.subject.index
        require(pointer(decision.output.id,prefix+"/identity")==decision.subject.offer.getString("subject")){"Native subject changed"}
        val region=pointer(decision.output.id,prefix+"/region") as? Number
        require(region!=null&&region.toLong()==decision.subject.offer.getLong("region")){"Native region changed"}
        require(pointer(decision.output.id,prefix+"/canonical_write")==false){"Subject observation is not an ordinary retained result"}
        val actual=pointer(decision.output.id,prefix+"/observations") as? JSONObject?:error("Native observations unavailable")
        val families=decision.subject.offer.getJSONArray("families")
        val expected=(0 until families.length()).map{families.getString(it)}.toSet()
        require(actual.keys().asSequence().toSet()==expected){"Native observation families changed"}
        return actual
    }
    fun subjectView(decision:Decision):JSONObject=
        JSONObject().put("method","derivativeSelect").put("namespace",namespace).put("revision",revision)
            .put("object",decision.output.id).put("nativePath","/interpretations/"+decision.reading+"/subjects/"+decision.subject.index)
    fun alternativeView(comparison:Comparison):JSONObject{
        val selected=comparison.proof.getJSONObject("selection")
        require(selected.getString("namespace")==namespace&&selected.getString("revision")==revision&&
            selected.getString("object")==comparison.alternative.id)
        // The native certificate addresses the selected semantic field.
        // Render the corresponding actual subject instead: a hypothesis
        // field path alone does not establish a retained mask selection.
        val subjectIdentity=comparison.baseline.subject.offer.getString("subject")
        var cursor=0L
        while(true){
            val page=subjects(comparison.alternative,comparison.reading,cursor).page
            val matches=page.items.filter{it.offer.getString("subject")==subjectIdentity}
            require(matches.size<=1){"Ambiguous retained alternative subject"}
            if(matches.size==1)return subjectView(Decision(comparison.alternative,comparison.reading,matches.single(),null,null))
            cursor=page.next?:error("Alternative subject unavailable")
        }
    }
    fun candidates(decision:Decision,page:Int?):List<Candidate>{
        val value=checkNotNull(decision.value)
        val rows:JSONArray
        val descriptor:JSONObject?
        if(page==null){
            rows=value.optJSONArray("candidates")?:JSONArray();descriptor=null
        }else{
            descriptor=value.getJSONArray("candidatePages").getJSONObject(page)
            val selection=descriptor.getJSONObject("selection")
            require(descriptor.getString("kind")=="candidate-comparisons"&&selection.getString("subject")==decision.subject.offer.getString("subject")&&
                selection.getInt("reading")==decision.reading&&selection.getInt("ordinal")==page)
            val path="/interpretations/${decision.reading}/identifications/${checkNotNull(decision.index)}/candidatePages/$page"
            val reply=call("viewRecognitionEvidence","read"){put("object",decision.output.id);put("pagePath",path);put("pointer","/content/candidates")}
            rows=candidateRows(reply,descriptor,namespace,revision,decision.output.id,path)
        }
        return (0 until rows.length()).map{Candidate(it,page,descriptor,rows.getJSONObject(it))}
    }
    private fun exactOutput(prior:Output,original:Original):Output{
        val actual=outputs(prior.task,original).singleOrNull{it.id==prior.id}?:error("Exact original-bound native result unavailable")
        require(digest(actual.witness)==digest(prior.witness)&&digest(actual.source)==digest(prior.source)){"Native checkpoint or original changed"}
        return actual
    }
    private fun exactDecision(prior:Decision,original:Original):Decision{
        val output=exactOutput(prior.output,original)
        val current=subjects(output,prior.reading,prior.subject.index).page.items.firstOrNull()?:error("Native subject unavailable")
        require(current.index==prior.subject.index&&digest(current.offer)==digest(prior.subject.offer)){"Native subject changed"}
        val fresh=decision(output,prior.reading,current)
        require(fresh.index==prior.index&&digest(fresh.value)==digest(prior.value)){"Native decision changed"}
        return fresh
    }
    /** Both results are recovered from their actual completed native task
     * checkpoints. Native compares all protected semantic fields and actual
     * evidence pages; the host never constructs a correction certificate. */
    fun compare(original:Original,baseline:Decision,scope:Scope,alternative:Output,reading:Int):Comparison{
        require(reading>=0)
        val first=exactDecision(baseline,original)
        scope.requireSubject(first.subject)
        val second=exactOutput(alternative,original)
        require(first.output.id!=second.id||first.reading!=reading){"Choose a distinct retained alternative"}
        val subject=first.subject.offer.getString("subject")
        val proof=call("nativeRecognitionCorrection","compare"){
            put("object",first.output.id);put("reading",first.reading);put("subject",subject)
            put("kind",scope.kind);scope.family?.let{put("family",it)}
            put("alternativeObject",second.id);put("alternativeReading",reading)
        }
        validateComparison(proof,namespace,revision,first.output.id,first.reading,subject,scope,second.id,reading,false)
        var inference:JSONObject?=null
        second.reinspection?.let{native->
            val actualScope=native.getJSONObject("scope")
            val scoped=actualScope.optString("object")==first.output.id&&actualScope.optInt("reading",-1)==first.reading&&
                actualScope.optString("subject")==subject&&actualScope.optString("kind")==scope.kind&&
                (if(scope.family==null)actualScope.isNull("family")else actualScope.optString("family")==scope.family)
            if(scoped){
                require(native.getString("schema")=="asterion.scoped-recognition-reinspection/1"&&native.get("originalRetained")==true&&
                    native.get("canonicalPublication")==false&&digest(native.getJSONObject("originalTask"))==digest(first.output.witness)&&
                    digest(actualScope.getJSONObject("sourceTask"))==digest(first.output.witness)&&
                    digest(native.getJSONObject("candidateTask"))==digest(second.witness)){"Native reinspection checkpoint binding changed"}
                val proofs=native.getJSONArray("verified")
                val matches=(0 until proofs.length()).map{proofs.getJSONObject(it)}.filter{
                    it.optString("alternativeObject")==second.id&&it.optInt("alternativeReading",-1)==reading
                }
                require(matches.size==1&&native.getString("status")=="verified-protected-candidates"){"No verified reinspection for this alternative"}
                val actual=matches.single()
                validateComparison(actual,namespace,revision,first.output.id,first.reading,subject,scope,second.id,reading,true)
                require(digest(actual.getJSONObject("verification").getJSONObject("actualReinspectionCheckpoint"))==digest(second.witness))
                val withoutInference=JSONObject(actual.toString())
                withoutInference.getJSONObject("verification").apply{put("newInference",false);remove("actualReinspectionCheckpoint")}
                require(digest(withoutInference)==digest(proof)){"Reinspection certificate no longer matches actual protected evidence"}
                inference=JSONObject(actual.toString())
            }
        }
        return Comparison(first,scope,second,reading,proof,inference)
    }
    fun reviewComparison(original:Original,selected:Comparison,choice:String,event:String,reviewedAt:Long):JSONObject{
        require(choice in correctionChoices)
        val actual=compare(original,selected.baseline,selected.scope,selected.alternative,selected.reading)
        require(digest(actual.proof)==digest(selected.proof)&&digest(actual.reinspection)==digest(selected.reinspection)){"Reviewed native correction changed"}
        val base=review(original,actual.baseline,"confirm-observation",null,event,reviewedAt)
        return base.put("choice",choice).put("protectedCorrection",JSONObject()
            .put("alternativeTask",actual.alternative.witness).put("alternativeObject",actual.alternative.id)
            .put("alternativeReading",actual.reading).put("certificate",actual.proof)
            .put("nativeReinspectionCertificate",actual.reinspection?:JSONObject.NULL)
            .put("certificateDigest",digest(actual.proof)).put("independentAcceptance",false))
    }
    /** A genuine native scoped task is submitted only from an explicit
     * owner request, against the original completed task. The operation has
     * no idempotency key in this runtime; an uncertain reply is never replayed. */
    fun reinspect(original:Original,baseline:Decision,scope:Scope,instruction:String):JSONObject{
        require(instruction.isNotBlank()&&instruction.length<=8192)
        val first=exactDecision(baseline,original);scope.requireSubject(first.subject)
        val selection=JSONObject().put("object",first.output.id).put("reading",first.reading)
            .put("subject",first.subject.offer.getString("subject")).put("kind",scope.kind)
            .put("sourceTask",first.output.witness)
        scope.family?.let{selection.put("family",it)}
        val result=call("derivativeTask","reinspect"){
            put("task",first.output.task.id);put("instruction",instruction.trim());put("scope",selection)
        }
        require(result.getString("protocol")=="asterion.action-task/1"&&result.get("canonicalPublication")==false)
        val task=result.getJSONObject("task");val id=task.getString("id")
        require(id.isNotBlank()&&id!=first.output.task.id&&task.getString("status")=="queued"){"No new exact native reinspection task"}
        // Only a locator to the native task; state remains native-owned.
        return JSONObject().put("schema","nexus.native-reinspection-link/1").put("namespace",namespace).put("revision",revision)
            .put("task",id).put("sourceKey",original.sourceKey).put("sha256",original.sha256).put("bytes",original.bytes)
            .put("sourceRevision",original.sourceRevision?:JSONObject.NULL).put("selection",selection)
            .put("instruction",instruction.trim()).put("canonicalWrite",false).put("learningAuthorized",false)
    }
    fun taskState(link:JSONObject,operation:String):JSONObject{
        require(link.getString("schema")=="nexus.native-reinspection-link/1"&&link.getString("namespace")==namespace&&
            link.getString("revision")==revision&&link.get("canonicalWrite")==false&&link.get("learningAuthorized")==false)
        require(operation in setOf("state","recover","resume","run","pause","cancel"))
        val id=link.getString("task")
        if(operation=="run"){
            val before=taskState(link,"state")
            require(before.getJSONObject("task").getString("status")=="queued"){"Native task must be queued before executing a stage"}
            call("derivativeTask","run"){put("task",id)}
            return taskState(link,"state")
        }
        val state=call("derivativeTask",operation){put("task",id)}
        require(state.getString("protocol")=="asterion.action-task/1"&&state.getJSONObject("task").getString("id")==id&&
            state.get("canonicalPublication")==false){"Native task identity changed"}
        return state
    }

    private data class TeachingProjection(val key:String,val vector:String,val support:String?,val raster:String?)
    // Disposable same-dialog exact aperture reuse. Only one current
    // projection is retained; no ceiling is placed on owner teaching.
    private var teachingProjection:TeachingProjection?=null
    /** A selected native subject is pinned by its concrete region, not
     * a legacy UI array position. Export only the actual acquired numerical
     * representation for local reviewed-concept learning. */
    @Synchronized private fun teachingRows(fresh:Decision,original:Original,receipt:JSONObject,terms:List<Pair<String,Boolean>>):List<JSONObject>{
        if(terms.isEmpty())return emptyList()
        val region=fresh.subject.offer.getInt("region")
        val aperture=fresh.subject.offer.getString("subject")
        // The caller has just reopened this exact checkpoint, subject and
        // source. Reuse its numerical representation for another explicit
        // label without rereading the entire feature tensor or reprojecting.
        val key=digest(JSONObject().put("namespace",namespace).put("revision",revision).put("checkpoint",fresh.output.witness)
            .put("object",fresh.output.id).put("source",original.sha256).put("location",original.sourceKey)
            .put("sourceRevision",original.sourceRevision?:JSONObject.NULL).put("region",region).put("subject",aperture))
        val retained=teachingProjection?.takeIf{it.key==key}
        val vector=retained?.vector?:run{
            val features=pointer(fresh.output.id,"/payload/observations/features") as? JSONObject?:return emptyList()
            val measurements=JSONArray()
            for(i in 0 until features.getJSONArray("shape").getInt(1)){
                val fields=JSONObject()
                if(i==region)for(field in listOf("color","shape","texture")){
                    runCatching{pointer(fresh.output.id,"/payload/measurements/measurements/$i/$field")}.getOrNull()?.let{fields.put(field,it)}
                }
                measurements.put(fields)
            }
            val projection=request(JSONObject().put("method","nativeRecognitionConcepts").put("mode","project")
                .put("expected",revision).put("features",features).put("regions",JSONArray(listOf(region))).put("measurements",measurements))
            projection.optJSONArray("embedding")?.toString()?:return emptyList()
        }
        // Only a reviewed aperture's exact original-coordinate run list may
        // enter later visual generation learning. Legacy/projected masks and
        // untransportable evidence remain unavailable, never approximated.
        val support=retained?.support?:try{
            val root="/payload/measurements/measurements/$region"
            val source=pointer(fresh.output.id,"$root/source") as? JSONObject
            require(source?.optString("sha256")==original.sha256)
            require(pointer(fresh.output.id,"$root/support/sourcePixelIndexEncoding")=="sorted-half-open-source-pixel-runs")
            val extent=pointer(fresh.output.id,"$root/support/sourceExtent") as JSONArray
            val runs=pointer(fresh.output.id,"$root/support/sourcePixelRuns") as JSONArray
            val count=(pointer(fresh.output.id,"$root/support/sourcePixelCount") as Number).toLong()
            NexusReviewedVisualRegion.capture(original.sha256,extent,runs,count,region,aperture).toString()
        }catch(cancel:android.os.OperationCanceledException){throw cancel}
        catch(_:Exception){null}
        val raster=if(retained!=null)retained.raster else try{
            val witness=pointer(fresh.output.id,"/payload/measurements/decodedRasterWitness") as? JSONObject
            witness?.takeIf{com.ailm.android.runtime.CoreE08RasterWitness.key(it,original.sha256)!=null}?.toString()
        }catch(cancel:android.os.OperationCanceledException){throw cancel}catch(_:Exception){null}
        teachingProjection=TeachingProjection(key,vector,support,raster)
        return terms.distinct().map{(term,positive)->JSONObject().put("schema","nexus.e08-region-review-teaching/1")
            .put("namespace",namespace).put("revision",revision).put("source",original.sha256)
            .put("sourceLocation",original.sourceKey)
            .put("aperture",fresh.subject.offer.getString("subject")).put("term",term).put("scope","subject")
            .put("positive",positive).put("embedding",JSONArray(vector)).put("reviewReceipt",digest(receipt))
            .put("event",receipt.getString("event")).put("canonicalWrite",false)
            .also{row->support?.let{row.put("sourceSupport",JSONObject(it))};raster?.let{row.put("decodedRasterWitness",JSONObject(it))}}}
    }
    fun teaching(original:Original,decision:Decision,receipt:JSONObject):List<JSONObject>{
        val choice=receipt.getString("choice")
        if(choice !in setOf("propose-candidate","reject")||receipt.optJSONObject("candidate")==null)return emptyList()
        val fresh=exactDecision(decision,original)
        val selected=receipt.getJSONObject("candidate")
        val page=if(selected.isNull("pageIndex"))null else selected.getInt("pageIndex")
        val actual=candidates(fresh,page).getOrNull(selected.getInt("index"))?:error("Exact reviewed candidate unavailable")
        require(receipt.getString("sourceKey")==original.sourceKey&&receipt.getString("sha256")==original.sha256&&
            receipt.getLong("bytes")==original.bytes&&(if(original.sourceRevision==null)receipt.isNull("sourceRevision") else receipt.getString("sourceRevision")==original.sourceRevision)&&
            receipt.get("canonicalWrite")==false&&receipt.get("independentAcceptance")==false&&receipt.get("learningAuthorized")==false&&
            receipt.getString("namespace")==namespace&&receipt.getString("revision")==revision&&
            receipt.getString("decisionDigest")==digest(fresh.value)&&digest(receipt.getJSONObject("taskCheckpoint"))==digest(fresh.output.witness)&&
            digest(receipt.getJSONObject("subject"))==digest(fresh.subject.offer)&&receipt.getString("object")==fresh.output.id&&
            selected.getString("candidateDigest")==digest(actual.row)&&selected.getString("identity")==actual.row.getString("identity")&&
            digest(selected.optJSONObject("descriptor"))==digest(actual.descriptor)){"Exact candidate teaching receipt changed"}
        val labels=identityTeachingLabels(choice,selected.getString("identity"),fresh.value)
        return teachingRows(fresh,original,receipt,labels)
    }
    /** An explicit owner confirms a single currently visible native term.
     * Do not interpret generic subject confirmation as accepting every
     * proposed label, and never turn a missing observation into a negative. */
    fun observedAttributeTerms(family:String,row:JSONObject):List<String>{
        if(row.optString("family")!=family||row.optString("status")!="accepted"||
            row.optString("visibility")!="visible"||row.optString("applicability")!="applicable")return emptyList()
        val values=row.optJSONArray("values")?:return emptyList()
        return (0 until values.length()).mapNotNull{values.opt(it) as? String}
            .filter{it.matches(Regex("[A-Za-z][A-Za-z0-9._:-]*"))&&!it.matches(Regex("CH[0-9]+"))}.distinct()
    }
    fun reviewAttribute(original:Original,decision:Decision,family:String,term:String,positive:Boolean,
                        shownDigest:String,event:String,reviewedAt:Long):JSONObject{
        val fresh=exactDecision(decision,original)
        Scope("attribute",family).requireSubject(fresh.subject)
        val row=observations(fresh).getJSONObject(family)
        require(digest(row)==shownDigest&&term in observedAttributeTerms(family,row)){"Selected observed attribute changed"}
        return review(original,fresh,if(positive)"confirm-observation" else "reject",null,event,reviewedAt)
            .put("selectedAttribute",JSONObject().put("schema","nexus.native-reviewed-attribute-selection/1")
                .put("family",family).put("term",term).put("positive",positive)
                .put("observationDigest",shownDigest).put("subject",fresh.subject.offer.getString("subject"))
                .put("region",fresh.subject.offer.getInt("region")).put("canonicalWrite",false))
    }
    fun attributeTeaching(original:Original,decision:Decision,receipt:JSONObject):List<JSONObject>{
        val selection=receipt.getJSONObject("selectedAttribute")
        val fresh=exactDecision(decision,original)
        val family=selection.getString("family");val term=selection.getString("term");val positive=selection.getBoolean("positive")
        Scope("attribute",family).requireSubject(fresh.subject)
        val row=observations(fresh).getJSONObject(family)
        require(selection.getString("schema")=="nexus.native-reviewed-attribute-selection/1"&&selection.get("canonicalWrite")==false&&
            selection.getString("subject")==fresh.subject.offer.getString("subject")&&
            selection.getInt("region")==fresh.subject.offer.getInt("region")&&
            receipt.getString("sourceKey")==original.sourceKey&&receipt.getString("sha256")==original.sha256&&receipt.getLong("bytes")==original.bytes&&
            receipt.getString("namespace")==namespace&&receipt.getString("revision")==revision&&
            receipt.getString("schema")=="nexus.native-recognition-owner-review/1"&&receipt.get("canonicalWrite")==false&&
            receipt.get("independentAcceptance")==false&&receipt.get("learningAuthorized")==false&&
            receipt.getString("object")==fresh.output.id&&receipt.getInt("reading")==fresh.reading&&
            digest(receipt.getJSONObject("taskCheckpoint"))==digest(fresh.output.witness)&&
            receipt.getString("nativeSourceDigest")==digest(fresh.output.source)&&
            receipt.getString("decisionDigest")==digest(fresh.value)&&
            digest(receipt.getJSONObject("subject"))==digest(fresh.subject.offer)&&
            receipt.getString("choice")== (if(positive)"confirm-observation" else "reject"))
        require(selection.getString("observationDigest")==digest(row)&&term in observedAttributeTerms(family,row)){"Reviewed attribute evidence changed"}
        val taxonomy=pointer(fresh.output.id,"/payload/taxonomy") as? JSONObject
        return teachingRows(fresh,original,receipt,listOf(term to positive)).map{it.put("reviewedTaxonomySource",taxonomy?:JSONObject.NULL)}
    }

    /** New taxonomy entries are intentionally teachable before the native
     * recognizer has learned to observe them. The owner selects a term from
     * the live signed K07 and explicitly describes this visible region; that
     * observation is distinct from a native accepted attribute. */
    fun reviewTaxonomyTerm(original:Original,decision:Decision,term:JSONObject,positive:Boolean,
                           event:String,reviewedAt:Long):JSONObject{
        validateTaxonomyTermPin(term)
        val fresh=exactDecision(decision,original)
        // Reopen the exact actual subject even if this new family did not
        // exist in the older producer's observation vocabulary.
        observations(fresh)
        return review(original,fresh,if(positive)"confirm-observation" else "reject",null,event,reviewedAt)
            .put("selectedTaxonomyTeaching",JSONObject().put("schema","nexus.native-owner-taxonomy-teaching/1")
                .put("term",JSONObject(term.toString())).put("positive",positive)
                .put("subject",fresh.subject.offer.getString("subject")).put("region",fresh.subject.offer.getInt("region"))
                .put("ownerObservedVisibleApplicable",true).put("claimsNativeObservation",false).put("canonicalWrite",false))
    }
    fun taxonomyTeaching(original:Original,decision:Decision,receipt:JSONObject,currentTerm:JSONObject):List<JSONObject>{
        validateTaxonomyTermPin(currentTerm)
        val chosen=receipt.getJSONObject("selectedTaxonomyTeaching")
        val fresh=exactDecision(decision,original);observations(fresh)
        val positive=chosen.getBoolean("positive")
        require(chosen.getString("schema")=="nexus.native-owner-taxonomy-teaching/1"&&
            chosen.get("canonicalWrite")==false&&chosen.get("claimsNativeObservation")==false&&
            chosen.getBoolean("ownerObservedVisibleApplicable")&&digest(chosen.getJSONObject("term"))==digest(currentTerm)&&
            chosen.getString("subject")==fresh.subject.offer.getString("subject")&&chosen.getInt("region")==fresh.subject.offer.getInt("region")&&
            receipt.getString("schema")=="nexus.native-recognition-owner-review/1"&&receipt.get("canonicalWrite")==false&&
            receipt.get("independentAcceptance")==false&&receipt.get("learningAuthorized")==false&&
            receipt.getString("sourceKey")==original.sourceKey&&receipt.getString("sha256")==original.sha256&&receipt.getLong("bytes")==original.bytes&&
            receipt.getString("namespace")==namespace&&receipt.getString("revision")==revision&&
            receipt.getString("object")==fresh.output.id&&receipt.getInt("reading")==fresh.reading&&
            digest(receipt.getJSONObject("taskCheckpoint"))==digest(fresh.output.witness)&&
            receipt.getString("nativeSourceDigest")==digest(fresh.output.source)&&
            receipt.getString("decisionDigest")==digest(fresh.value)&&digest(receipt.getJSONObject("subject"))==digest(fresh.subject.offer)&&
            receipt.getString("choice")== (if(positive)"confirm-observation" else "reject"))
        return teachingRows(fresh,original,receipt,listOf(currentTerm.getString("term") to positive)).map{
            it.put("taxonomyTermPin",JSONObject(currentTerm.toString()))
        }
    }

    fun correctionTeaching(original:Original,comparison:Comparison,receipt:JSONObject):List<JSONObject>{
        if(receipt.getString("choice")!="propose-protected-correction"||comparison.scope.kind!="attribute")return emptyList()
        val actual=compare(original,comparison.baseline,comparison.scope,comparison.alternative,comparison.reading)
        require(digest(actual.proof)==receipt.getJSONObject("protectedCorrection").getString("certificateDigest"))
        val before=actual.proof.getJSONObject("before")
        val after=actual.proof.getJSONObject("after")
        fun visible(row:JSONObject)=row.optString("status")=="accepted"&&row.optString("visibility")=="visible"&&row.optString("applicability")=="applicable"
        // A newly hidden, unobserved, or uncertain attribute is not a
        // counterexample. Learn only an explicit visible correction.
        if(!visible(after))return emptyList()
        fun terms(row:JSONObject)=row.optJSONArray("values")?.let{a->(0 until a.length()).map{a.getString(it)}.toSet()}.orEmpty()
        val new=terms(after);val old=if(visible(before))terms(before) else emptySet()
        val baselineTaxonomy=pointer(actual.baseline.output.id,"/payload/taxonomy") as? JSONObject
        val alternativeTaxonomy=pointer(actual.alternative.id,"/payload/taxonomy") as? JSONObject
        return teachingRows(actual.baseline,original,receipt,new.map{it to true}+(old-new).map{it to false}).map{row->
            row.put("reviewedTaxonomySource",(if(row.getBoolean("positive"))alternativeTaxonomy else baselineTaxonomy)?:JSONObject.NULL)
        }
    }

    /** Reacquire the exact historical checkpoint and native observation before
     * persisting. The caller separately re-proves the selected original. */
    fun review(original:Original,decision:Decision,choice:String,candidate:Candidate?,event:String=UUID.randomUUID().toString(),reviewedAt:Long=System.currentTimeMillis()):JSONObject{
        require(choice in setOf("confirm-observation","reject","abstain","propose-candidate"))
        require(if(choice=="propose-candidate")candidate!=null else choice=="reject"||candidate==null)
        val fresh=exactDecision(decision,original)
        val latest=fresh.output;val scope=fresh.subject
        val selected=candidate?.let{prior->
            val actual=candidates(fresh,prior.pageIndex).getOrNull(prior.index)?:error("Native candidate unavailable")
            require(digest(actual.row)==digest(prior.row)&&digest(actual.descriptor)==digest(prior.descriptor)&&
                (actual.row.opt("identity") as? String)?.isNotBlank()==true){"Native candidate changed or lacks an identity"}
            JSONObject().put("index",actual.index).put("pageIndex",actual.pageIndex?:JSONObject.NULL)
                .put("descriptor",actual.descriptor?:JSONObject.NULL).put("identity",actual.row.getString("identity"))
                .put("candidateDigest",digest(actual.row)).apply{
                    // The exact page/row digest is sufficient to reopen a
                    // hard-negative cue; do not duplicate a potentially
                    // huge graph in every negative review receipt.
                    if(choice=="propose-candidate")put("evidence",actual.row)
                }
        }
        val summary=JSONObject()
        fresh.value?.let{v->for(key in listOf("subject","identity","status","complete","knownness","calibration","taxonomyRevision"))if(v.has(key))summary.put(key,v.get(key))}
        // Keep stable producer/source evidence, not the live lease token or
        // a serialized capability that could be mistaken for a new grant.
        val sourceEvidence=JSONObject()
        for(key in listOf("namespace","revision","object","resource","sha256","size","mime"))
            if(latest.source.has(key))sourceEvidence.put(key,latest.source.get(key))
        return JSONObject().put("schema","nexus.native-recognition-owner-review/1").put("event",event)
            .put("sourceKey",original.sourceKey).put("sha256",original.sha256).put("bytes",original.bytes)
            .put("sourceRevision",original.sourceRevision?:JSONObject.NULL)
            .put("namespace",namespace).put("revision",revision).put("taskCheckpoint",latest.witness)
            .put("object",latest.id).put("nativeSource",sourceEvidence).put("nativeSourceDigest",digest(latest.source)).put("reading",fresh.reading)
            .put("subjectIndex",scope.index).put("subject",scope.offer).put("decisionIndex",fresh.index?:JSONObject.NULL)
            .put("decisionDigest",digest(fresh.value)).put("decision",summary).put("choice",choice)
            .put("candidate",selected?:JSONObject.NULL).put("reviewedAt",reviewedAt)
            .put("authority","local-owner-review-observation").put("canonicalWrite",false)
            .put("independentAcceptance",false).put("learningAuthorized",false)
    }
}
