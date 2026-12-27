package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import com.ailm.android.runtime.StandaloneRuntime
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A separate raw encoder concept edition. Train/query uses only actual
 * explicit reviewed labels and original bytes. Full E08 identity confidence,
 * localization, classification and canonical filing remain independent. */
internal object NexusE08RawApertures{
    private val p=NexusCorpusProtocol
    private fun store(c:Context)=AtomicFile(File(c.noBackupFilesDir.canonicalFile,"nexus-e08-raw-apertures.json"))
    private fun parent(c:Context)=NexusE08VisualTraining.head(c)
    fun status(c:Context)=c.getSharedPreferences("nexus-e08-raw-aperture-state",Context.MODE_PRIVATE).getString("message",null)
    fun afterRaw(c:Context,signal:CancellationSignal){
        c.getSharedPreferences("nexus-e08-raw-aperture-state",Context.MODE_PRIVATE).edit()
            .putString("message","Acquiring partial semantics from verified existing Review apertures…").commit()
        val message=try{train(c,signal)}catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(e:Exception){signal.throwIfCanceled();"Partial reviewed-aperture acquisition unavailable: "+(e.message?.take(180)?:"check current source and native resources")}
        c.getSharedPreferences("nexus-e08-raw-aperture-state",Context.MODE_PRIVATE).edit().putString("message",message).commit()
    }
    private fun stamp(pin:NexusPrivateReviewSource.Binding)=JSONObject().put("namespace",pin.namespace).put("revision",pin.revision).put("sha",pin.sha)
    private fun codec(raw:ByteArray):String=when{
        raw.size>=8&&p.hex(raw.copyOfRange(0,8))=="89504e470d0a1a0a"->"png"
        raw.size>=3&&p.hex(raw.copyOfRange(0,3))=="ffd8ff"->"jpeg"
        raw.size>=12&&String(raw,0,4,Charsets.US_ASCII)=="RIFF"&&String(raw,8,4,Charsets.US_ASCII)=="WEBP"->"webp"
        else->error("Exact reviewed original codec unavailable")
    }
    private fun signedRows(c:Context,signal:CancellationSignal)=NexusCoreRecognitionNative(c).rawReviewTerms(StandaloneRuntime.e08RawReviewedApertures(),signal)
    private fun sameRows(rows:List<JSONObject>)=p.digest(JSONArray(rows).toString())
    private fun current(c:Context,row:JSONObject,signal:CancellationSignal):Boolean{
        val head=parent(c)?:return false
        if(row.optString("checkpoint")!=head.optString("checkpointSha256"))return false
        val pins=row.optJSONArray("sourcePins")?:return false
        for(i in 0 until pins.length()){
            val pin=pins.getJSONObject(i)
            if(!StandaloneRuntime.e08SemanticOriginalCurrent(StandaloneRuntime.E08SemanticOriginal(pin.getInt("imageId"),
                    pin.getString("sha"),pin.getLong("bytes"))))return false
        }
        val (taxonomy,rows)=signedRows(c,signal)
        return p.same(row.getJSONObject("taxonomy"),stamp(taxonomy))&&row.getString("reviewDigest")==sameRows(rows)
    }
    fun train(c:Context,signal:CancellationSignal):String{
        val head=parent(c)?:return "No raw visual acquisition checkpoint yet."
        val (taxonomy,rows)=signedRows(c,signal)
        if(rows.isEmpty())return "No verified existing subject-aperture labels under the current K07. Raw visual learning is not semantic identification."
        val reviewDigest=sameRows(rows)
        NexusPhoneReview.load(store(c),maximumBytes=NexusJournalWire.request.toLong()+1024)?.takeIf{it.getString("checkpoint")==head.getString("checkpointSha256")&&
            it.getString("reviewDigest")==reviewDigest&&p.same(it.getJSONObject("taxonomy"),stamp(taxonomy))&&
            it.optJSONObject("result")?.optString("spatialContrastEdition")=="group-modes/1"&&current(c,it,signal)}?.let{return it.getString("message")}
        val maximum=NexusJournalWire.request.toLong()
        val originals=mutableListOf<JSONObject>()
        val pins=JSONArray()
        val available=rows.groupBy{it.getString("source_sha")}
        // Actual ABI control envelope is the limit of this private
        // extraction invocation; deferred larger originals are not erased.
        var used=4096L
        for((sha,review) in available.toSortedMap()){
            signal.throwIfCanceled()
            val extent=review.map{it.getJSONObject("source_support_json").getJSONArray("sourceExtent").toString()}.distinct()
            val groups=review.map{it.getString("qualificationGroup")}.distinct()
            if(extent.size!=1||groups.size!=1)continue
            val metadata=JSONArray(review)
            val cost=p.utf8(metadata.toString()).size.toLong()+4096
            val grant=(maximum-used-cost)/2
            if(grant<=0)break
            val source=StandaloneRuntime.e08SemanticOriginal(sha,grant)?:continue
            try{
                NexusVisualLessonVault.enforceBoundaries(c,setOf(sha),emptySet(),signal)
                NexusCreatorPersonalVault.enforceBoundaries(c,setOf(sha),emptySet(),signal)
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled();continue}
            val bytes=StandaloneRuntime.readE08SemanticOriginal(source,grant,signal)
            val original=JSONObject().put("source",sha).put("qualificationGroup",groups.single()).put("codec",codec(bytes))
                .put("extent",JSONArray(extent.single())).put("reviews",metadata).put("recognition",p.hex(bytes)).put("partition","study")
            val actual=p.utf8(original.toString()).size+16L
            if(actual>maximum-used)continue
            used+=actual;originals.add(original);pins.put(JSONObject().put("imageId",source.imageId).put("sha",source.sha).put("bytes",source.bytes))
        }
        if(originals.isEmpty())return "The reviewed originals need a larger exact source transport or an available Library source; no fabricated partial semantic targets were trained."
        // A whole group is withheld only when each of its explicit
        // term/polarity labels also occurs in another actual study group.
        fun keys(o:JSONObject):Set<Pair<String,Int>>{
            val a=o.getJSONArray("reviews");return (0 until a.length()).map{a.getJSONObject(it).let{r->r.getString("term") to r.getInt("positive")}}.toSet()
        }
        val grouped=originals.groupBy{it.getString("qualificationGroup")}
        val reserved=grouped.filterValues{items->items.any{NexusE08SemanticBootstrap.reserved(c,it.getString("source"))}}.keys
        reserved.forEach{g->grouped.getValue(g).forEach{it.put("partition","held")}}
        // Preserve actual study evidence for each observed polarity while
        // selecting held groups which add genuinely new evaluation labels.
        // One arbitrary held original often has only one polarity and
        // cannot test a local contrast. No fixed holdout count: stop when
        // no further independently observed label coverage can be added.
        val groupKeys=grouped.mapValues{(_,rows)->rows.flatMap(::keys).toSet()}
        val heldGroups=reserved.toMutableSet()
        val studyCounts=mutableMapOf<Pair<String,Int>,Int>()
        val termGroups=mutableMapOf<String,Int>()
        val heldKeys=reserved.flatMap{groupKeys.getValue(it)}.toMutableSet()
        for((g,evidence) in groupKeys)if(g !in heldGroups){
            evidence.forEach{key->studyCounts[key]=(studyCounts[key]?:0)+1}
            evidence.map{it.first}.distinct().forEach{term->termGroups[term]=(termGroups[term]?:0)+1}
        }
        val both=studyCounts.keys.groupBy{it.first}.filterValues{v->v.map{it.second}.distinct().size==2}.keys
        while(true){
            signal.throwIfCanceled()
            val candidate=groupKeys.entries.asSequence().filter{(g,observed)->
                g !in heldGroups&&observed.any{it !in heldKeys}&&observed.all{(studyCounts[it]?:0)>1}&&
                    observed.map{it.first}.distinct().all{term->term !in both||(termGroups[term]?:0)>2}
            }.sortedWith(compareByDescending<Map.Entry<String,Set<Pair<String,Int>>>>{(_,observed)->observed.count{it !in heldKeys}}
                .thenBy{(g,_)->p.digest("raw-review-hold:"+g)}).firstOrNull()?:break
            heldGroups.add(candidate.key)
            grouped.getValue(candidate.key).forEach{it.put("partition","held")}
            heldKeys.addAll(candidate.value)
            candidate.value.forEach{key->studyCounts[key]=checkNotNull(studyCounts[key])-1}
            candidate.value.map{it.first}.distinct().forEach{term->termGroups[term]=checkNotNull(termGroups[term])-1}
        }
        if(originals.none{it.getString("partition")=="study"})return "All currently available reviewed aperture originals are reserved for evaluation; a separate study original is needed."
        val payload=JSONObject().put("schema","asterion.e08-raw-aperture-fit/1").put("canonicalWrite",false).put("originals",JSONArray(originals))
        NexusJournalWire.admit(p.utf8(payload.toString()).size,NexusJournalWire.request)
        val result=NexusCreatorTraining.rawRecognitionApertures(c,head,payload,signal)
        val study=originals.count{it.getString("partition")=="study"};val testing=originals.size-study
        val model=result.getJSONObject("model")
        val spatial=model.optJSONObject("spatialContrast")?.optJSONArray("terms")
        val localized=spatial?.let{a->(0 until a.length()).count{a.getJSONObject(it).optBoolean("eligibleForTentativeRegions")}}?:0
        val message="Raw visual aperture concepts: ${model.getJSONArray("concepts").length()} from $study actual study originals; $testing disjoint label-evaluation originals. ${available.size-originals.size} originals deferred by current evidence/source/transport availability. "+
            if(localized>0)"$localized local contrasts improved the matched whole-image control on observed held labels. Region suggestions are Review-only, not calibrated identity." else "No independently improved local contrast yet. Existing whole-image suggestions remain Review-only."
        val record=JSONObject().put("checkpoint",head.getString("checkpointSha256")).put("taxonomy",stamp(taxonomy))
            .put("reviewDigest",reviewDigest).put("sourcePins",pins).put("message",message).put("result",result)
        require(current(c,record,signal)){"Reviewed labels, taxonomy or raw checkpoint changed during extraction"}
        NexusPhoneReview.save(store(c),record,maximumBytes=NexusJournalWire.request)
        return message
    }
    fun analyze(c:Context,uri:Uri,signal:CancellationSignal):JSONObject{
        val record=NexusPhoneReview.load(store(c),maximumBytes=NexusJournalWire.request.toLong()+1024)?:error("No partial semantic model. Train from existing reviewed Library apertures first.")
        require(current(c,record,signal)){"Reviewed evidence or raw visual checkpoint changed. Train this partial model again."}
        val head=checkNotNull(parent(c))
        val model=record.getJSONObject("result").getJSONObject("model")
        val maximum=(NexusJournalWire.request-p.utf8(model.toString()).size-8192L)/2
        require(maximum>0){"The current signed source transport cannot hold this observation and model."}
        return NexusIdentificationEvidence.capture(c,uri,c.cacheDir.canonicalFile,maximum,signal){file,source->
            val (w,h)=NexusE08VisualSamples.extent(file,signal)
            val raw=file.readBytes();require(p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))==source.getString("sha256"))
            val sha=source.getString("sha256")
            val original=JSONObject().put("source",sha).put("qualificationGroup",sha).put("partition","query")
                .put("codec",codec(raw)).put("extent",JSONArray(listOf(h,w))).put("recognition",p.hex(raw))
                .put("apertures",JSONArray().put(JSONArray(listOf(0,0,w,h))))
            val result=NexusCreatorTraining.rawRecognitionApertures(c,head,JSONObject().put("schema","asterion.e08-raw-aperture-query/1")
                .put("canonicalWrite",false).put("model",model).put("originals",JSONArray().put(original)),signal)
            require(current(c,record,signal))
            JSONObject().put("original",source).put("interpretation","review-only-raw-aperture")
                .put("rawReview",result).put("canonicalWrite",false)
        }
    }
}
