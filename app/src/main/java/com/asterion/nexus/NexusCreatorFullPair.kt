package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import kotlinx.serialization.json.*
import org.json.JSONObject

/** Full constructor curriculum, separate from the byte-continuation study.
 * A source pair captures the exact native decoder input and pre-lowering
 * typed answer. Independently authored exercises are only numerical teachers,
 * not prebuilt user Knowledge or evidence that general production works. */
internal object NexusCreatorFullPair {
    private val p=NexusCorpusProtocol
    private const val ASSET="asterion/creator-construction-pairs-v1.json"
    private const val SCHEMA="asterion.creator-construction-pair/1"

    internal fun wrap(raw:String,source:String,work:String,receipt:String):JSONObject {
        require(listOf(source,work,receipt).all(p.sha::matches))
        val pair=Json.parseToJsonElement(raw).jsonObject
        require(pair.getValue("schema").jsonPrimitive.content==SCHEMA&&pair["context"] is JsonObject)
        val tree=pair.getValue("tree").jsonObject
        require(tree.getValue("derivative").jsonPrimitive.content.matches(Regex("K0[1-7]"))&&
            tree.getValue("root").jsonPrimitive.int==0&&tree.getValue("nodes").jsonArray.size>=12)
        return JSONObject().put("pair",raw).put("sourceSha256",source).put("workSha256",work)
            .put("receiptSha256",receipt)
    }

    internal fun exercise(bank:JsonObject,id:String,heldOut:Boolean,learned:Set<String> = emptySet()):JSONObject{
        require(bank.getValue("schema").jsonPrimitive.content=="nexus.creator-construction-pair-exercises/1")
        val train=bank.getValue("construction").jsonArray
        val evaluation=bank.getValue("sealed").jsonArray
        require(train.isNotEmpty()&&evaluation.isNotEmpty())
        fun source(row:JsonElement)=p.digest(row.jsonObject.getValue("pair").toString())
        fun work(row:JsonElement)=p.digest(row.jsonObject.getValue("work").jsonPrimitive.content)
        require(train.map(::source).toSet().intersect(evaluation.map(::source).toSet()).isEmpty()&&
            train.map(::work).toSet().intersect(evaluation.map(::work).toSet()).isEmpty())
        val roster=if(heldOut)evaluation else train.filterNot{source(it) in learned}.ifEmpty{train}
        // Spend a new acquisition on an unconsumed independent source
        // whenever available, rather than repeatedly selecting by job ID.
        val index=p.digest(id).take(7).toInt(16)%roster.size
        val row=roster[index].jsonObject
        val raw=row.getValue("pair").toString();val source=source(row);val work=work(row)
        val receipt=p.digest("independent-native-construction-exercise/1:$source:$work")
        return wrap(raw,source,work,receipt)
    }

    fun select(c:Context,id:String,heldOut:Boolean,s:CancellationSignal,learned:Set<String> = emptySet()):JSONObject{
        s.throwIfCanceled()
        // The sealed exercises are never candidates for training. A successful
        // locally issued file can teach the actual constructor without manual
        // exports, prompts, JSON entry, or loading the sealed examples.
        if(!heldOut)for(row in NexusCreatorLabFeedback.testedConstructions(c,s,8,learned)){
            val raw=row.optString("trainingPair").takeIf{it.isNotBlank()}?:continue
            val source=row.getString("fileSha256")
            require(p.digest(raw)==row.getString("trainingPairSha256"))
            // Existing signed owner-lesson envelope is 256 KiB. Choose an
            // independently authored exercise if a retained pair cannot fit
            // its existing envelope; never truncate, rewrite or claim it was learned.
            if(p.utf8(raw).size>NexusCreatorApproval.MAX_BYTES/3)continue
            return wrap(raw,source,p.digest(row.getString("namespace")),row.getString("observationSha256"))
        }
        val bank=Json.parseToJsonElement(c.assets.open(ASSET).bufferedReader(Charsets.UTF_8).use{it.readText()}).jsonObject
        return exercise(bank,id,heldOut,learned)
    }
}
