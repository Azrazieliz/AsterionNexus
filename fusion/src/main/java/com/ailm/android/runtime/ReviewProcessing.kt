package com.ailm.android.runtime

/** Same exact source-revision witness used by native Review and read-only
 * autonomous unresolved-subject retrieval. */
fun exactReviewSourceRevision(image:Int,pin:StandaloneRuntime.NexusRatingSource?):String?=ReviewProcessing.revision(image,pin)

/** A processing notice describes unfinished work. It is not a recognition
 * proposal, a filing permission or an instruction to learn owner preferences. */
internal object ReviewProcessing {
    val analysis = setOf("source_unavailable", "unreadable_image", "runtime_failure")
    private val technical = analysis + setOf("organization_failure", "organization_unresolved",
        "relocation_interrupted", "source_cleanup_pending")
    private val technicalSql = technical.joinToString(",") { "'$it'" }
    fun processing(type:String) = type in technical
    fun bulkAllowed(type:String) = type == "generic"
    // This expression is built exclusively from the closed list above,
    // before page ordering and LIMIT. Never filter a truncated UI page.
    fun where(filter:String):String = when(filter){
        "all" -> "1"
        "decisions" -> "r.review_type NOT IN ($technicalSql)"
        "processing" -> "r.review_type IN ($technicalSql)"
        "identification" -> "r.review_type IN ('owner_analysis_review','character_resolution','visual_observation_review','visual_tag_role','visual_abstention')"
        "duplicates" -> "r.review_type IN ('duplicate_candidate','visual_variant')"
        "junk" -> "r.review_type IN ('native_junk_candidate','junk_candidate')"
        "other" -> "r.review_type NOT IN ($technicalSql,'owner_analysis_review','character_resolution','visual_observation_review','visual_tag_role','visual_abstention','duplicate_candidate','visual_variant','native_junk_candidate','junk_candidate')"
        else -> throw IllegalArgumentException("Invalid Review filter")
    }

    /** SHA-256 binds the exact authorized locator and observed revision.
     * No locator or account is added to a notice. A filename, byte count or
     * historical review id alone cannot enable a retry. */
    fun revision(image:Int,pin:StandaloneRuntime.NexusRatingSource?):String? {
        if(pin==null||image<=0||pin.uri.isBlank()||(pin.bytes?:0L)<=0L)return null
        val remote=pin.account!=null||pin.path!=null||pin.remoteId!=null||pin.checksum!=null
        if(remote){
            if(pin.account.isNullOrBlank()||pin.path?.startsWith("/")!=true||(pin.remoteId?:0L)<=0L||
                pin.checksum?.matches(Regex("[a-f0-9]{32}"))!=true)return null
        }else if(pin.sha256?.matches(Regex("[a-f0-9]{64}"))!=true)return null
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        for(value in listOf("analysis-notice-v1",image,pin.uri,pin.bytes,pin.modified,pin.sha256,
                pin.account,pin.path,pin.remoteId,pin.checksum)){
            val text=value?.toString()
            digest.update(("${text?.length?:-1}:"+text.orEmpty()).toByteArray(Charsets.UTF_8))
        }
        return digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    }

    private val stageCode=Regex("[a-z0-9_]{1,72}")
    fun stage(value:Any?)=value?.toString()?.takeIf{stageCode.matches(it)}?:"unknown_required_stage"
    data class Attempt(val type:String,val revision:String?,val observed:Set<String>,
                       val failures:Map<String,String>,val reason:String,
                       val retireContentRatingRequirement:Boolean=false){
        init{require(type in analysis)}
        // A missing model, early exit or different fast path has not
        // succeeded just because its stage disappeared from the new errors.
        fun unresolved(previous:Map<String,String>)=
            (previous.filterKeys{it !in observed &&
                !(retireContentRatingRequirement && it == "nsfw_classification")}+failures).toSortedMap()
    }
    fun stages(payload:org.json.JSONObject):Map<String,String>{
        val failed=payload.optJSONArray("required_stages")?:return emptyMap()
        return buildMap {
            for(i in 0 until failed.length()){
                val row=failed.optJSONObject(i)?:return emptyMap()
                put(stage(row.opt("stage_type")),stage(row.opt("status")))
            }
        }
    }

    fun title(stage:String)=when(stage){
        "source_open"->"Read original"
        "decode"->"Decode image"
        "native_visual_tagger"->"Visual classification"
        "anime_person_detection"->"Subject detection"
        "nsfw_classification"->"Content rating"
        "readiness"->"Required local models"
        "taxonomy"->"Fusion taxonomy"
        else->stage.replace('_',' ').replaceFirstChar{it.uppercase()}
    }

    fun guidance(type:String) = when(type){
        "source_unavailable" -> "Restore access to the original, then retry analysis. No recognition decision is needed."
        "unreadable_image" -> "The decoder could not read this image. Check the original and format before trying again."
        "runtime_failure" -> "Analysis stopped before all required stages finished. Existing observations are not a complete result."
        "organization_unresolved" -> "Check the destination and routing evidence. No completed move is recorded."
        "organization_failure" -> "Check folder access and the filing receipt before resuming organization."
        "relocation_interrupted", "source_cleanup_pending" ->
            "Check both locations before acting. A verified copy may already exist. Dismissal never removes files."
        else -> ""
    }
}
