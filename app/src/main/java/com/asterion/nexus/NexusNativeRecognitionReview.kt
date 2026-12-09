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
    data class Output(val task:Task,val witness:JSONObject,val id:String,val source:JSONObject)
    data class Subject(val index:Long,val offer:JSONObject)
    data class Subjects(val reading:Int,val readingCount:Int,val page:Page<Subject>)
    data class Decision(val output:Output,val reading:Int,val subject:Subject,val index:Int?,val value:JSONObject?)
    data class Candidate(val index:Int,val pageIndex:Int?,val descriptor:JSONObject?,val row:JSONObject)
    companion object{
        private val hex=Regex("[0-9a-f]{64}")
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
            if(sourceMatches(source,original))found.add(Output(task,w,id,source))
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
    /** Reacquire the exact historical checkpoint and native observation before
     * persisting. The caller separately re-proves the selected original. */
    fun review(original:Original,decision:Decision,choice:String,candidate:Candidate?,event:String=UUID.randomUUID().toString(),reviewedAt:Long=System.currentTimeMillis()):JSONObject{
        require(choice in setOf("confirm-observation","reject","abstain","propose-candidate"))
        require((choice=="propose-candidate")== (candidate!=null))
        val latest=outputs(decision.output.task,original).singleOrNull{it.id==decision.output.id}
            ?:error("Actual original-bound retained result unavailable")
        require(digest(latest.witness)==digest(decision.output.witness)&&digest(latest.source)==digest(decision.output.source)){"Retained checkpoint or original changed"}
        val offset=decision.subject.index
        val scope=subjects(latest,decision.reading,offset).page.items.firstOrNull()?:error("Native observed region unavailable")
        require(scope.index==offset&&digest(scope.offer)==digest(decision.subject.offer)){"Observed region changed"}
        val fresh=this.decision(latest,decision.reading,scope)
        require(fresh.index==decision.index&&digest(fresh.value)==digest(decision.value)){"Native decision changed"}
        val selected=candidate?.let{prior->
            val actual=candidates(fresh,prior.pageIndex).getOrNull(prior.index)?:error("Native candidate unavailable")
            require(digest(actual.row)==digest(prior.row)&&digest(actual.descriptor)==digest(prior.descriptor)&&
                (actual.row.opt("identity") as? String)?.isNotBlank()==true){"Native candidate changed or lacks an identity"}
            JSONObject().put("index",actual.index).put("pageIndex",actual.pageIndex?:JSONObject.NULL)
                .put("descriptor",actual.descriptor?:JSONObject.NULL).put("identity",actual.row.getString("identity"))
                .put("candidateDigest",digest(actual.row)).put("evidence",actual.row)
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
