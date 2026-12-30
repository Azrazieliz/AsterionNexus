package com.asterion.nexus

/** An automatically cut utterance is not an owner-authored paragraph break.
 * Map exact original text into model-admitted fragments without rewording,
 * punctuation inference, invented acoustic observations, or a forced pause.
 * Native speech supplies its own articulation and timing within each part. */
internal object NexusVoiceAutoJoins {
    const val POLICY="asterion.voice-original-line-joins/1"
    data class Plan(val continued:List<Boolean>){
        fun pause(index:Int,gap:Long):Long{
            require(index in continued.indices&&gap>=0)
            return if(index==0||continued[index])0L else gap
        }
    }
    /** Exact recorded source digest for an automatically segmented take.
     * A native retake changes its scriptDigest; it is not fresh original
     * literal evidence, so only unedited source takes use this witness. */
    fun sourceDigest(record:org.json.JSONObject):String {
        val script=record.optString("scriptDigest")
        if(record.has("nativeRetakeSources")||record.optString("automaticPhraseJoinPolicy")!=POLICY)return script
        val source=record.optString("automaticPhraseSourceDigest")
        return if(NexusCorpusProtocol.sha.matches(source)&&
            NexusCorpusProtocol.sha.matches(record.optString("automaticPhraseJoinDigest")))source else ""
    }
    fun sourceMatches(record:org.json.JSONObject,sourceSha:String):Boolean =
        NexusCorpusProtocol.sha.matches(sourceSha)&&sourceDigest(record)==sourceSha

    fun plan(original:String,fragments:List<String>):Plan?{
        val rows=original.lineSequence().filter{it.isNotBlank()}.map(String::trim).toList()
        require(rows.isNotEmpty()&&fragments.isNotEmpty())
        var row=0
        var offset=0
        val continued=ArrayList<Boolean>(fragments.size)
        for(fragment in fragments){
            require(row<rows.size&&fragment.isNotBlank()&&fragment==fragment.trim())
            val source=rows[row]
            val internal=offset>0
            require(source.startsWith(fragment,offset)){"The generated phrase breaks changed the original text."}
            offset+=fragment.length
            // Capacity splitting trims only boundary whitespace; inside a
            // fragment every original UTF-16 code unit is exact.
            require(offset==source.length||!source[offset].isLowSurrogate())
            while(offset<source.length&&source[offset].isWhitespace())offset++
            continued.add(internal)
            if(offset==source.length){row++;offset=0}
        }
        require(row==rows.size&&offset==0){"The generated phrase breaks omitted original text."}
        return if(continued.any{it})Plan(continued)else null
    }
}
