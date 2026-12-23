package com.asterion.nexus

import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** Read-only presentation of an exact retained K01 receipt. An old receipt
 * without a completeness witness is not evidence that its Character finished.
 * Names are display metadata, not the identity used to reopen a file. */
internal object NexusCharacterReceipt {
    enum class Status(val description:String) {
        ADMITTED("K01 · independently admitted"),
        CREATOR_REVIEWED("K01 · E09 independently reviewed"),
        PARTIAL("K01 · partial, inspection available"),
        UNKNOWN("K01 · completeness unverified")
    }
    private fun text(row:JSONObject,key:String)= (row.opt(key) as? String)?.trim()?.takeIf{it.isNotEmpty()}
    fun identity(row:JSONObject)=text(row,"canonicalIdentity")
    fun series(row:JSONObject)=text(row,"seriesCode")
    fun seriesTitle(row:JSONObject)=row.optJSONObject("canonicalSeries")?.let{reference->
        text(reference,"name")?.takeIf{reference.optString("code")==series(row)}
    }
    fun seriesLabel(row:JSONObject):String? {
        val code=series(row);val title=seriesTitle(row)
        return if(title!=null&&code!=null)"$title · $code" else title?:code
    }
    fun name(row:JSONObject)=text(row,"title")?:identity(row)?:"Character"
    private fun aliasLabel(value:Any?):String?=when(value){
        is String->value.trim().takeIf(String::isNotEmpty)
        is JSONObject->text(value,"text")
        else->null
    }
    fun aliases(row:JSONObject):List<String>{
        val values=row.optJSONArray("canonicalAliases")?:return emptyList()
        return (0 until values.length()).mapNotNull{aliasLabel(values.opt(it))}.distinct()
    }
    fun aliasPreview(row:JSONObject):String?{
        val aliases=aliases(row)
        if(aliases.isEmpty())return null
        val preview=aliases.take(3).joinToString(", ")
        return "Aliases: "+preview+(if(aliases.size>3)" (+${aliases.size-3} more in identity)" else "")
    }
    fun status(row:JSONObject):Status {
        if(row.opt("incomplete")==true || row.opt("knowledgeStatus")=="operationally_partial")return Status.PARTIAL
        val missing=row.optJSONArray("missingObligations")
        if(row.optBoolean("independentCreatorAdmitted")&&!row.optBoolean("collectionIndependentlyAdmitted")&&
            (missing==null||missing.length()==0))return Status.CREATOR_REVIEWED
        if(missing==null)return Status.UNKNOWN
        if(missing.length()>0)return Status.PARTIAL
        return if(row.opt("collectionIndependentlyAdmitted")==true && row.opt("incomplete")==false &&
            row.opt("knowledgeStatus")=="independently_admitted")Status.ADMITTED else Status.UNKNOWN
    }
    fun missingCount(row:JSONObject):Int?=row.optJSONArray("missingObligations")?.length()
    fun terms(row:JSONObject):String = (listOfNotNull(name(row),identity(row),series(row),seriesTitle(row),text(row,"namespace"),
        text(row,"revision"),text(row,"sha256"))+aliases(row)).joinToString(" ").lowercase(Locale.ROOT)
    fun matches(row:JSONObject,query:String):Boolean {
        val terms=terms(row)
        return query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).all{it.isEmpty()||terms.contains(it)}
    }

    /** A verified collection receipt describes this exact byte revision.
     * Older library rows predate the completeness witness. Supplement that
     * missing presentation metadata, without changing its locator, original
     * provenance, creation time, selection, or previous revision. */
    fun withAdmission(row:JSONObject,receipt:JSONObject):JSONObject {
        require(row.optString("profile")=="K01"&&row.opt("collectionIndependentlyAdmitted")==true)
        require(row.getString("canonicalIdentity")==receipt.getString("identity")&&
            row.getString("sha256")==receipt.getString("candidateSha256")&&row.getLong("bytes")==receipt.getLong("candidateBytes"))
        val target=receipt.getJSONObject("targetFile")
        require(row.getString("namespace")==target.getString("namespace")&&row.getString("revision")==target.getString("revision")&&
            row.getString("manifestChunk")==target.getString("manifestChunk")&&receipt.getBoolean("independentlyAdmitted"))
        val result=JSONObject(row.toString())
        val missing=receipt.optJSONArray("missingObligations")
        val verdict=receipt.opt("obligationsComplete") as? Boolean
        val status=receipt.opt("knowledgeStatus") as? String
        // Previously retained evidence is preserved even if later assessment
        // differs. A different outcome requires a separate review, not a row rewrite.
        if(!row.has("incomplete")&&!row.has("knowledgeStatus")&&!row.has("missingObligations")&&
            missing!=null&&verdict!=null&&status in setOf("independently_admitted","operationally_partial")){
            val complete=verdict&&status=="independently_admitted"&&missing.length()==0
            result.put("incomplete",!complete).put("knowledgeStatus",status).put("missingObligations",JSONArray(missing.toString()))
        }
        // Alias citations are bound to the exact canonical association. No
        // name guesses, cross-series aliases or current mutable UI metadata
        // become part of this historical revision's search index.
        val association=receipt.optJSONObject("canonicalAssociation")
        val aliases=receipt.optJSONArray("canonicalAliases")
        if(!row.has("canonicalSeries")){
            val series=receipt.optJSONObject("canonicalSeries")
            if(series!=null&&series.optString("code")==row.optString("seriesCode")&&
                listOf("code","name","object","entryDigest","taxonomyRevision").all{text(series,it)!=null}){
                result.put("canonicalSeries",JSONObject(series.toString()))
            }
        }
        if(!row.has("canonicalAssociation")&&!row.has("canonicalAliases")&&association!=null&&aliases!=null&&
            listOf("taxonomyNamespace","taxonomyRevision","entryObject","entryRevision","sourceDigest").all{text(association,it)!=null}&&
            (0 until aliases.length()).all{aliasLabel(aliases.opt(it))!=null}){
            val enriched=JSONObject(result.toString()).put("canonicalAssociation",JSONObject(association.toString()))
                .put("canonicalAliases",JSONArray(aliases.toString()))
            // The original file and native view always retain the complete
            // identity. Do not lose retention just because optional index
            // metadata exceeds the ordinary AtomicFile receipt extent.
            if(enriched.toString().toByteArray(Charsets.UTF_8).size<=1024*1024)return enriched
        }
        return if(result.toString()==row.toString())row else result
    }
}
