package com.asterion.nexus

import org.json.JSONObject

/** Pure presentation of committed native corpus receipts; no source or
 * training authorization is implied by a displayable witness. */
internal object NexusTrainingPresentationPolicy {
    val profiles=listOf("E01","E02","E03","E04","E05","E06","E07","E09")
    private val localProfiles=setOf("E01","E02","E03","E04","E05","E06","E07","E09")
    private val originalDigest=Regex("^[0-9a-f]{64}$")
    fun hasLocal(profile:String)=profile in localProfiles
    fun hasLibrary(profile:String)=profile!="E09"&&profile in profiles
    fun localDefault(profile:String)=profile in setOf("E03","E06","E09")
    data class Coverage(val label:String,val processed:Long,val total:Long){
        val percent:Float? get()=if(total>0&&processed in 0L..total)(processed.toDouble()/total).toFloat() else null
    }
    /** The native coverage is authenticated occurrences, not unique Gallery
     * files. Do not combine corpus counts (shared identities may overlap). */
    fun coverage(receipt:JSONObject?):List<Coverage>{
        val row=receipt?.optJSONObject("progress")?.optJSONObject("coverage")?:return emptyList()
        if(row.optString("schema")!="asterion.committed-corpus-coverage/1")return emptyList()
        val corpora=row.optJSONObject("corpora")?:return emptyList()
        return corpora.keys().asSequence().sorted().mapNotNull{key->
            val value=corpora.optJSONObject(key)?:return@mapNotNull null
            val done=value.optLong("distinctOccurrences",-1);val total=value.optLong("availableOccurrences",-1)
            if(total<0||done !in 0L..total)null else Coverage(key,done,total)
        }.toList()
    }
    data class StudyPin(val sourceRevision:String,val step:Long,val roots:List<String>)
    /** Native corpus consumption checks terminal step and evidence against
     * its exact consumed sample before committing. A host index or random
     * representative original must never become the displayed study. */
    fun studyPin(receipt:JSONObject?):StudyPin?{
        if(receipt?.optString("protocol")!="asterion.native-corpus-acquisition/1")return null
        val progress=receipt.optJSONObject("progress")?:return null
        val last=progress.optJSONObject("last")?:return null
        val step=progress.optLong("step",-1L)
        val revision=receipt.optString("sourceRevision")
        if(step<=0||last.optLong("step",-1L)!=step||revision.isBlank())return null
        val evidence=last.optJSONArray("evidence")?:return null
        val roots=(0 until evidence.length()).mapNotNull{evidence.optString(it).takeIf(originalDigest::matches)}.distinct()
        return if(roots.isEmpty())null else StudyPin(revision,step,roots)
    }
}
