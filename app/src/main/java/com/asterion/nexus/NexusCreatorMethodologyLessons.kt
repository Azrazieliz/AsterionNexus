package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** Actual owner authored K02 source, not a generated example or proof of
 * creative quality. Its typed controls and selection relationships form
 * source-grounded read-only lessons with entire methodology families reserved
 * before acquisition. No authored taxonomy, original, or authority changes. */
internal object NexusCreatorMethodologyLessons {
    private val p=NexusCorpusProtocol
    private const val SCHEMA="nexus.creator-k02-read-only-pair/1"
    private const val SECTION_SCHEMA="nexus.creator-k02-read-only-section-pair/1"
    private val sections=listOf("controls","selectionPolicy","integration")
    private data class Source(val namespace:String,val digest:String,val pin:NexusPrivateReviewSource.Binding)
    internal fun reserved(namespace:String)=p.digest("creator-methodology-holdout/1:$namespace").first() in "0123"
    internal fun independentSectionTarget(target:String,held:Set<String>):Boolean=p.sha.matches(target)&&held.any{p.sha.matches(it)&&it!=target}
    private fun sources(c:Context,s:CancellationSignal):List<Source>{
        val manifest=c.assets.open("nexus-owner-methodologies/manifest.json").bufferedReader(Charsets.UTF_8).use{JSONObject(it.readText())}
        require(manifest.getString("schema")=="nexus.owner-methodology-bundle/1")
        val packages=manifest.getJSONArray("packages")
        return (0 until packages.length()).mapNotNull{index->
            s.throwIfCanceled()
            val row=packages.getJSONObject(index);val namespace=row.getString("namespace");val digest=row.getString("sha256")
            require(p.uuid.matches(namespace)&&p.sha.matches(digest))
            // Deliberately removed or evolved methodologies are not restored
            // or superseded by this optional neutral source study.
            val head=NexusKnowledgeFiles.ownerMethodologyHead(c,namespace)?:return@mapNotNull null
            if(head.optString("bundledSourceSha256")!=digest)return@mapNotNull null
            val exact=NexusKnowledgeFiles.ownerMethodologySource(c,namespace,digest)?:return@mapNotNull null
            val pin=NexusKnowledgeFiles.binding(exact)
            if(pin!=NexusKnowledgeFiles.binding(head)||pin.profile!="K02")return@mapNotNull null
            Source(namespace,digest,pin)
        }.sortedBy{it.namespace}
    }
    internal data class Projection(val raw:String,val source:String,val work:String,val originalSource:String,val targetSha256:String)
    internal fun sourceProjection(namespace:String,observed:JSONObject,sectionRole:String?=null):Projection{
        require(p.uuid.matches(namespace))
        require(observed.keys().asSequence().toSet()==sections.toSet()&&sections.all{observed.optJSONObject(it)!=null})
        // Exact full observed controls and policies, including zero/X,
        // empty objects, booleans and range values. No taxonomy inference.
        // Preserve actual JSON numeric kinds; JSONObject.toString() and a
        // subsequent parse can turn an explicitly authored 1.0 into 1.
        // Values are read-only and the typed wire independently hashes them.
        val semantic=JSONObject().apply{sections.forEach{put(it,observed.getJSONObject(it))}}
        val work=p.digest("creator-methodology-source/1:$namespace")
        val source=NexusCreatorIntake.hash(NexusSymbolicRequest.value(JSONObject().put("work",work).put("semantic",semantic)))
        require(sectionRole==null||sectionRole in sections)
        // Independent local output targets share the original methodology
        // family and source provenance. A partial target cannot become a new
        // independent source merely by changing its observed field address.
        val selected=if(sectionRole==null)sections else listOf(sectionRole)
        val context=NexusCreatorTaxonomyLessons.sourceOnlyContext("K02",namespace,
            "Construct a typed methodology proposal preserving the exact observed controls and selection policy.",
            "Read-only source projection; no publication, execution, or inferred unobserved rules.",source,JSONArray(
                selected.map{key->JSONObject().put("observedRole",key).put("value",semantic.getJSONObject(key))}),
            // This original source adapter accepts JSON objects at these
            // three exact addresses. Declare the existing caller invariant,
            // not the observed values, nested keys or held semantic target.
            outputFieldTypes=sections.associateWith{"object"})
        if(sectionRole!=null)context.getJSONObject("task").put("structuredConstructionScope",JSONObject()
            .put("observedRole",sectionRole).put("originalObservationIndex",sections.indexOf(sectionRole))
            .put("originalObservationCount",sections.size).put("completeOriginalRetainedForGrounding",true)
            .put("mode","exact-read-only-section-projection").put("canonicalWrite",false))
        val target=JSONObject().apply{selected.forEach{put(it,semantic.getJSONObject(it))}}
        val proposal=JSONObject().put("derivative","K02").put("data",JSONObject().put("methodology",target))
        for(key in listOf("assertions","mechanisms","objects","relations","uncertainty"))proposal.put(key,JSONArray())
        for(key in listOf("content","discovery","exports","operations"))proposal.put(key,JSONObject())
        val raw=NexusSymbolicRequest.value(JSONObject().put("schema","asterion.creator-construction-pair/1").put("context",context)
            .put("tree",NexusCreatorTaxonomyLessons.tree("K02",proposal))).toString(Charsets.UTF_8)
        return Projection(raw,if(sectionRole==null)source else p.digest("creator-methodology-section-pair/1:$source:$sectionRole"),work,source,
            NexusCreatorIntake.hash(NexusSymbolicRequest.value(target)))
    }
    internal fun pair(namespace:String,revision:String,fileSha:String,bundleSha:String,observed:JSONObject,sectionRole:String?=null):JSONObject{
        require(listOf(revision,fileSha,bundleSha).all(p.sha::matches))
        val projection=sourceProjection(namespace,observed,sectionRole)
        val receipt=JSONObject().put("schema",if(sectionRole==null)SCHEMA else SECTION_SCHEMA).put("namespace",namespace).put("revision",revision)
            .put("fileSha256",fileSha).put("bundleSourceSha256",bundleSha).put("sourceSemanticSha256",projection.source)
            .put("ownerWrite",false).put("operationExecuted",false).put("operationalQualityAccepted",false)
        if(sectionRole!=null)receipt.put("originalSourceSemanticSha256",projection.originalSource).put("sectionRole",sectionRole)
            .put("independentOriginal",false).put("targetSemanticSha256",projection.targetSha256)
        return NexusCreatorFullPair.wrap(projection.raw,projection.source,projection.work,p.digest(receipt)).put("methodologyStudyReceipt",receipt)
    }
    private fun read(c:Context,source:Source,s:CancellationSignal,sectionRole:String?=null):JSONObject=NexusKnowledgeQuestions.creatorMethodologyStudy(c,source.pin,s){native->
        fun query(op:String)=JSONObject().put("method","nativeQuery").put("operation",op)
            .put("namespace",source.pin.namespace).put("revision",source.pin.revision)
        fun checked(result:JSONObject){require(result.getString("namespace")==source.pin.namespace&&
            result.getString("revision")==source.pin.revision&&result.getBoolean("complete"))}
        val row=NexusKnowledgeFiles.metadata(c,source.pin)
        require(row.getString("bundledSourceSha256")==source.digest)
        val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
        checked(manifest);require(manifest.getString("manifestChunk")==row.getString("manifestChunk")&&manifest.getString("profile")=="K02")
        val root=manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
        val observed=JSONObject()
        for(section in sections){
            s.throwIfCanceled()
            val result=JSONObject(native.request(query("get").put("kind","objects").put("id",root)
                .put("pointer","/payload/data/methodology/$section").put("limit",1).toString()))
            checked(result);val records=result.getJSONArray("records");require(records.length()==1)
            val record=records.getJSONObject(0);require(record.getString("id")==root&&record.getBoolean("present"))
            observed.put(section,record.getJSONObject("value"))
        }
        pair(source.namespace,source.pin.revision,source.pin.sha,source.digest,observed,sectionRole)
    }
    fun select(c:Context,s:CancellationSignal,learned:Set<String>,excluded:(String)->Boolean,fits:((JSONObject)->Boolean)?):JSONObject?{
        val all=sources(c,s)
        // An actual separately reopened held family must already exist.
        if(all.none{reserved(it.namespace)}||all.all{reserved(it.namespace)})return null
        if(all.filter{reserved(it.namespace)}.none{source->readAvailable(c,source,s)!=null})return null
        val available=all.filterNot{reserved(it.namespace)}
        for(source in available){
            val lesson=readAvailable(c,source,s)?:continue
            val sha=lesson.getString("sourceSha256")
            if(sha !in learned&&!excluded(sha)&&(fits==null||fits(lesson)))return lesson
        }
        // If a whole source is too large, already observed or failed a
        // qualification, study actual addressed sections with separately
        // frozen numerical targets, retaining original-family holdout.
        val independentTargets=mutableMapOf<String,Set<String>>()
        for(source in available)for(role in sections){
            val lesson=readAvailable(c,source,s,role)?:continue
            val sha=lesson.getString("sourceSha256")
            if(sha in learned||excluded(sha))continue
            val target=lesson.getJSONObject("methodologyStudyReceipt").getString("targetSemanticSha256")
            val heldTargets=independentTargets.getOrPut(role){all.filter{reserved(it.namespace)}.mapNotNull{held->
                readAvailable(c,held,s,role)?.getJSONObject("methodologyStudyReceipt")?.getString("targetSemanticSha256")}.toSet()}
            // Several original files may intentionally contain one identical
            // common rule. Distinct filenames or source families do not make
            // its exact target a genuine independent semantic challenge.
            if(independentSectionTarget(target,heldTargets)&&(fits==null||fits(lesson)))return lesson
        }
        return null
    }
    private fun readAvailable(c:Context,source:Source,s:CancellationSignal,sectionRole:String?=null):JSONObject?=try{read(c,source,s,sectionRole)}
        catch(cancel:android.os.OperationCanceledException){throw cancel}
        catch(pressure:NexusPhoneBudget.NotReady){throw pressure}
        catch(failure:Exception){
            // A signed source that cannot be opened at this moment is not
            // absent. Preserve the actual pressure (also through reflected
            // native errors) for the existing resumed local course rather
            // than silently replacing authored evidence with analytic work.
            s.throwIfCanceled();if(retrySourceRead(failure))throw failure
            null
        }
    internal fun retrySourceRead(failure:Exception):Boolean=NexusResidentBudget.retryablePressure(failure)
    fun heldout(c:Context,s:CancellationSignal,training:JSONObject,excludedSources:Set<String> = emptySet(),excludedWorks:Set<String> = emptySet(),
                selectionKey:String=training.getString("sourceSha256")):JSONObject?{
        val receipt=training.getJSONObject("methodologyStudyReceipt")
        val sectionRole=if(receipt.getString("schema")==SECTION_SCHEMA)receipt.getString("sectionRole").also{
            require(it in sections&&receipt.getBoolean("independentOriginal")==false&&p.sha.matches(receipt.getString("originalSourceSemanticSha256")))
        }else null
        require(receipt.getString("schema") in setOf(SCHEMA,SECTION_SCHEMA)&&p.digest(receipt)==training.getString("receiptSha256")&&
            !reserved(receipt.getString("namespace")))
        // Do not rebind the enrolled lesson to a changed signed source.
        val all=sources(c,s)
        val exact=all.singleOrNull{it.namespace==receipt.getString("namespace")&&it.digest==receipt.getString("bundleSourceSha256")&&
            it.pin.revision==receipt.getString("revision")&&it.pin.sha==receipt.getString("fileSha256")}?:return null
        val exactLesson=readAvailable(c,exact,s,sectionRole)?:return null
        if(exactLesson.getString("sourceSha256")!=training.getString("sourceSha256"))return null
        val trainTarget=if(sectionRole!=null)exactLesson.getJSONObject("methodologyStudyReceipt").getString("targetSemanticSha256").also{
            require(p.sha.matches(it)&&(!receipt.has("targetSemanticSha256")||receipt.getString("targetSemanticSha256")==it))
        }else null
        val held=all.filter{reserved(it.namespace)}.associateBy{it.namespace}
        for(namespace in NexusCreatorTaxonomyLessons.independentOrder(held.keys.toList(),selectionKey)){
            val lesson=readAvailable(c,held.getValue(namespace),s,sectionRole)?:continue
            if(lesson.getString("sourceSha256") !in excludedSources&&lesson.getString("workSha256") !in excludedWorks&&
                lesson.getString("sourceSha256")!=training.getString("sourceSha256")&&lesson.getString("workSha256")!=training.getString("workSha256")&&
                (trainTarget==null||independentSectionTarget(trainTarget,setOf(lesson.getJSONObject("methodologyStudyReceipt").getString("targetSemanticSha256")))))return lesson
        }
        return null
    }
}
