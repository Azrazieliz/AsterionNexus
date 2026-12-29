package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/**
 * Independent procedure Laboratory for exact, signed K02 literal alternatives
 * on real E03–E07 pure native receiver exports. A policy declares the actual
 * contract, input/output roles, baseline, permissible candidates and disjoint
 * held-out typed work/control originals. It is not a new artistic score.
 * No generated work or previous prediction can stand in for a control.
 */
internal object NexusNonvisualMethodologyTrials {
    const val SCHEMA="asterion.k02-independent-procedure-trials/1"
    const val CAUSAL="asterion.k02-causal-retake-trials/1"
    const val CAUSAL_COMPARISON="complete-causal-held-out-no-regression/1"
    private val p=NexusCorpusProtocol
    internal fun policy(def:JSONObject):JSONObject?{
        val learning=def.optJSONObject("measurementLearning")?:return null
        return learning.optJSONObject("productionWitness")?.takeIf{
            learning.optString("kind")=="methodology-outcome"&&it.optString("controlRole")=="independent-held-out"&&
                (it.optString("schema")==SCHEMA&&learning.optString("units")=="native-contract-output"&&
                    it.optString("application")=="native-bound-procedure/literal"&&it.optString("consumer") in setOf("E03","E04","E05","E06","E07")||
                 it.optString("schema")==CAUSAL&&learning.optString("units")=="native-causal-repair-observations"&&
                    it.optString("application")=="native-writing-causal-retake/procedure"&&it.optString("consumer")=="E07")
        }
    }
    private fun pointer(root:JSONObject,path:String):JSONObject?{
        if(!path.startsWith('/'))return null
        var item:Any?=root
        for(key in path.substring(1).split('/').map{it.replace("~1","/").replace("~0","~")})item=(item as? JSONObject)?.opt(key)
        return item as? JSONObject
    }
    /** Exact signed state, not the experimental candidates. Native ordinary
     * production rechecks the policy digest, immutable receiver closure,
     * actual current typed contracts and source literal before using this. */
    fun selected(methodology:JSONObject?,namespace:String,source:String):JSONArray{
        val method=methodology?:return JSONArray()
        val fields=method.optJSONObject("editableFields")?:return JSONArray()
        return selectedFields(fields,namespace,source){path->pointer(method,path)?.optJSONObject("estimate")}
    }
    fun selectedFields(fields:JSONObject,namespace:String,source:String,estimateAt:(String)->JSONObject?):JSONArray{
        val result=JSONArray()
        for(key in fields.keys()){
            val def=fields.getJSONObject(key);val declared=policy(def)?:continue
            if(def.optString("authority")!=namespace||declared.optString("sourceSha256")!=p.digest(source))continue
            val path=def.getString("pointer");if(!path.startsWith('/'))continue
            val estimate=estimateAt(path)?:continue
            if(estimate.optString("comparisonPolicy") !in setOf("complete-typed-held-out-no-regression/1",CAUSAL_COMPARISON)||estimate.optBoolean("qualityAccepted",true))continue
            result.put(JSONObject().put("field",key).put("policy",declared).put("estimate",estimate))
        }
        return result
    }
    fun causalSelection(knowledge:JSONArray,producer:NexusPrivateReviewSource.Binding):JSONObject?{
        val selected=mutableListOf<JSONObject>()
        for(i in 0 until knowledge.length()){
            val row=knowledge.getJSONObject(i);if(row.optString("profile")!="K02")continue
            val entries=row.optJSONArray("procedureAlternatives")?:continue
            for(j in 0 until entries.length()){
                val entry=entries.getJSONObject(j);val policy=entry.getJSONObject("policy");val estimate=entry.getJSONObject("estimate")
                val receiver=estimate.optJSONObject("receiver")?:continue
                if(policy.optString("schema")!=CAUSAL||estimate.optString("comparisonPolicy")!=CAUSAL_COMPARISON||
                    estimate.optString("parameter")!="single-exact-conflict-with-full-fallback/1"||!estimate.optBoolean("allCasesNonRegressing")||
                    !estimate.optBoolean("atLeastOneStrictImprovement")||receiver.optString("sha256")!=producer.sha||
                    receiver.optString("namespace")!=producer.namespace||receiver.optString("revision")!=producer.revision)continue
                selected.add(p.copy(entry).put("authority",JSONObject().apply{
                    for(key in listOf("profile","namespace","revision","sha256","manifestChunk"))put(key,row.get(key))
                }))
            }
        }
        return selected.singleOrNull()
    }
    /** Owner chooses an independent original corresponding to a slot already
     * enrolled in the signed Methodology. No speculative acquisition, no
     * ordinary Library insertion and no interpretation of the original here. */
    fun attach(c:Context,row:JSONObject,field:String,sha:String,uri:Uri,signal:CancellationSignal){
        val pin=NexusKnowledgeFiles.binding(row);require(pin.profile=="K02"&&p.sha.matches(sha))
        val current=checkNotNull(NexusKnowledgeFiles.current(c,pin.namespace))
        require(NexusKnowledgeFiles.binding(current)==pin)
        val def=NexusKnowledgeEvolution.describe(c,current,signal).getJSONObject("fields").getJSONObject(field)
        val rule=checkNotNull(policy(def))
        val cases=rule.getJSONArray("cases")
        require((0 until cases.length()).map(cases::getJSONObject).any{sha==it.optString("inputSha256")||sha==it.optString("controlSha256")})
        NexusRasterSurvey.capture(c,uri,signal,review=true,expectedOriginalSha=sha)
        require(NexusKnowledgeFiles.binding(checkNotNull(NexusKnowledgeFiles.current(c,pin.namespace)))==pin)
        // Wake actual previously deferred downstream observations.
        NexusKnowledgeObservationQueue.signerAvailable(c,pin.namespace)
    }
    private fun exactOriginal(c:Context,sha:String,signal:CancellationSignal):String?{
        val file=try{NexusRasterSurvey.original(c,sha,signal,review=true)}
            catch(e:android.os.OperationCanceledException){throw e}
            catch(_:Exception){signal.throwIfCanceled();return null}
        val stamp=NexusPrivateFileStamp(android.system.Os.lstat(file.path))
        require(stamp.bytes in 1..Int.MAX_VALUE.toLong()&&NexusJournalWire.admitLocal(stamp.bytes,16))
        val bytes=file.readBytes()
        require(bytes.size.toLong()==stamp.bytes&&p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))==sha&&
            stamp==NexusPrivateFileStamp(android.system.Os.lstat(file.path)))
        val text=bytes.toString(Charsets.UTF_8);require(p.digest(text)==sha) // malformed UTF-8 is not a witness
        return text
    }
    data class Outcome(val evidence:JSONObject?,val complete:Boolean)
    /** One exact receipt can publish at most one field update. Missing
     * witnesses block their own signed field, not another enrolled field.
     * Remaining fields stay enrolled in the successor; they require a
     * fresh ordinary receipt that actually consumed that revision. */
    internal fun <T> firstReady(fields:Iterable<T>,evaluate:(T)->Outcome?):Outcome{
        var waiting=false
        for(field in fields){
            val result=evaluate(field)?:continue // already measured / not applicable
            if(result.evidence!=null){require(result.complete);return result}
            if(!result.complete)waiting=true
        }
        return Outcome(null,!waiting)
    }
    fun collect(c:Context,row:JSONObject,descriptor:JSONObject,receipt:JSONObject,receiptSha:String,signal:CancellationSignal):Outcome?{
        val pin=NexusKnowledgeFiles.binding(row)
        val consumer=receipt.optString("profile")
        if(pin.profile!="K02"||consumer !in setOf("E03","E04","E05","E06","E07"))return null
        if(NexusKnowledgeObservationQueue.references(receipt).none{it.profile==pin.profile&&it.namespace==pin.namespace&&it.revision==pin.revision&&it.sha==pin.sha})return null
        val fields=descriptor.optJSONObject("fields")?:return null
        val enrolled=fields.keys().asSequence().sorted().mapNotNull{field->
            val def=fields.getJSONObject(field)
            policy(def)?.takeIf{it.optString("consumer")==consumer}?.let{Triple(field,def,it)}
        }.toList()
        if(enrolled.isEmpty())return null
        val producer=NexusIntegratedExecutables.retainedBinding(c,consumer,receipt.getString("executableSha256"))
        require(producer.namespace==receipt.getString("namespace")&&producer.revision==receipt.getString("revision"))
        val source=NexusWritingMethodologyCooperation.source(c,row,signal)
        val written=source.getJSONObject("writtenPolicy").getString("source")
        val intent=source.optJSONObject("authoredProcedureIntent")
        // Check the retained current receiver, not whichever edition may
        // happen to be selected after this ordinary work was produced.
        val outcome=NexusPhoneBudget.exclusive(c,signal){NexusVisualKnowledge.read(c,producer,signal){native->
            val metadata=JSONObject(native.request(JSONObject().put("method","nativeQuery").put("operation","manifestMetadata")
                .put("namespace",producer.namespace).put("revision",producer.revision).toString()))
            require(metadata.getBoolean("complete")&&metadata.getString("profile")==consumer)
            val exports=metadata.getJSONObject("exports")
            firstReady(enrolled) trial@{(field,def,rule)->
                signal.throwIfCanceled()
                require(rule.getString("sourceSha256")==p.digest(written))
                val causal=rule.getString("schema")==CAUSAL
                val operation=if(causal)"produce/document" else rule.getString("operation")
                val export=exports.optJSONObject(operation)?:return@trial null
                val closure=export.getString("closureHash")
                val actualContract=JSONObject(native.request(JSONObject().put("method","nativeMethodologyTask").put("mode",if(causal)"describe-causal-alternative" else "describe-bound-alternative")
                    .put("expected",producer.revision).put("operation",operation).toString()))
                val actualReceiver=actualContract.getJSONObject("receiver")
                require(actualReceiver.getString("sha256")==producer.sha&&actualReceiver.getString("namespace")==producer.namespace&&
                    actualReceiver.getString("revision")==producer.revision&&actualReceiver.getString("closure")==closure&&
                    actualReceiver.getString("contractFingerprint")==rule.getString("contractFingerprint"))

                val prior=def.optJSONObject("value")?.optJSONObject("estimate")
                val identity=prior?.optJSONObject("receiver")
                if(prior?.optString("comparisonPolicy")== (if(causal)CAUSAL_COMPARISON else "complete-typed-held-out-no-regression/1")&&identity!=null&&
                    p.same(identity,actualReceiver)&&
                    prior.optString("hostPolicyKey")==p.digest(rule))return@trial null
                val cases=rule.getJSONArray("cases");val values=rule.getJSONArray("candidates")
                val roots=mutableListOf<String>();val traces=JSONArray();val exactControls=JSONObject();val exactInputs=JSONObject();var receiver:JSONObject?=null
                for(i in 0 until cases.length()){
                    val case=cases.getJSONObject(i);val a=case.getString("inputSha256");val z=case.getString("controlSha256")
                    if(a in roots||z in roots||a==z)error("Independent typed controls overlap")
                    roots.add(a);roots.add(z)
                    val input=exactOriginal(c,a,signal)?:return@trial Outcome(null,false)
                    val control=exactOriginal(c,z,signal)?:return@trial Outcome(null,false)
                    exactControls.put(z,control);if(causal)exactInputs.put(a,input)
                    for(j in 0 until values.length()){
                        signal.throwIfCanceled()
                        val wire=JSONObject().put("method","nativeMethodologyTask").put("mode",if(causal)"compare-causal-alternative" else "compare-bound-alternative")
                            .put("expected",producer.revision)
                            .apply{if(causal)put("methodology",source)else put("source",written).put("intent",checkNotNull(intent))}
                            .put("policy",rule).put("inputSha256",a).put("inputOriginal",input).put("controlOriginal",control)
                            .put("parameter",values.get(j))
                        val response=JSONObject(native.request(wire.toString()))
                        val actual=response.getJSONObject("receiver")
                        require(p.same(actual,actualReceiver)&&
                            response.getString("inputSha256")==a&&response.getString("controlSha256")==z&&
                            p.canonical(response.get("parameter"))==p.canonical(values.get(j))&&!response.getBoolean("qualityAccepted"))
                        if(causal)require(response.getBoolean("actualComplete")&&response.getBoolean("controlVerifiedByFixedComparator")&&response.getBoolean("fixedComparator"))
                        else require(response.get("observedCompletion") is Boolean&&response.getBoolean("validatedPure"))
                        require(receiver==null||p.same(checkNotNull(receiver),actual));receiver=actual
                        traces.put(response)
                    }
                }
                val packet=JSONObject().put("schema",rule.getString("schema")).put("knowledgeNamespace",pin.namespace).put("knowledgeRevision",pin.revision)
                    .put("field",field).put("receiptSha256",receiptSha).put("receiver",checkNotNull(receiver)).put("hostPolicyKey",p.digest(rule))
                    .put("trials",traces).put("controlOriginals",exactControls).apply{if(causal)put("inputOriginals",exactInputs)}
                    .put("evidence",JSONArray(roots+receiptSha)).put("qualityAccepted",false)
                Outcome(packet,true)
            }
        }}
        signal.throwIfCanceled()
        require(NexusKnowledgeFiles.current(c,pin.namespace)?.let(NexusKnowledgeFiles::binding)==pin)
        return outcome
    }
}
