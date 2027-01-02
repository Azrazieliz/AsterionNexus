package com.asterion.nexus

import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.text.Normalizer

/** The actual native acquired candidate is checked against exact literal
 * coverage before waveform synthesis. This is not an intelligibility or
 * pronunciation-quality guarantee. */
internal object NexusVoicePronunciationChoice{
    const val POLICY="asterion.voice-acquired-pronunciation-choice/1"
    const val READBACK="asterion.voice-pronunciation-timeline-readback/1"
    fun automatic(row:JSONObject)=row.getJSONArray("phones").length()==0&&row.getJSONArray("notes").length()==0
    private val p=NexusCorpusProtocol
    /** Exact native operative::canonical JSON string representation. Android
     * JSONObject.quote may escape a slash following '<'; native serde never
     * does. NFC is the historical native digest convention, not a rewrite of
     * the authored text passed to synthesis. */
    private fun nativeString(text:String):String=buildString{
        append('"');val codes=Normalizer.normalize(text,Normalizer.Form.NFC).codePoints().iterator()
        while(codes.hasNext()){
            val code=codes.nextInt();require(code !in 0xd800..0xdfff)
            when(code){
                0x22->append("\\\"");0x5c->append("\\\\");8->append("\\b");12->append("\\f")
                10->append("\\n");13->append("\\r");9->append("\\t")
                in 0..31->{append("\\u00");append("0123456789abcdef"[code shr 4]);append("0123456789abcdef"[code and 15])}
                else->appendCodePoint(code)
            }
        };append('"')
    }
    private fun digest(domain:String,canonical:String):String{
        val d=MessageDigest.getInstance("SHA-256");val label=p.utf8(domain);val body=p.utf8(canonical)
        fun extent(n:Int)=ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(n.toLong()).array()
        d.update(p.utf8("ASTERION/request/v1\u0000"));d.update(extent(label.size));d.update(label);d.update(extent(body.size));d.update(body)
        return p.hex(d.digest())
    }
    internal fun transcriptDigest(text:String)=digest("voice-selected-pronunciation-transcript",nativeString(text))
    internal fun phoneSequenceDigest(phones:List<Long>):String{
        require(phones.isNotEmpty()&&phones.all{it>0})
        return digest("voice-selected-pronunciation-phones",phones.joinToString(",","[","]"))
    }
    fun verify(row:JSONObject,text:String,language:String,phones:Int,requireReadback:Boolean=false){
        val proof=row.getJSONObject("pronunciationChoice")
        val available=proof.getInt("availableCandidates");val valid=proof.getInt("validCandidates")
        require(proof.getString("policy")==POLICY&&!proof.getBoolean("claimsCanonicalPronunciation")&&!proof.getBoolean("claimsIntelligibility")&&
            proof.getInt("literalScalarCount")==text.codePointCount(0,text.length)&&proof.getInt("phoneCount")==phones&&
            proof.getString("language").isNotBlank()&&(language.isBlank()||proof.getString("language")==language)&&
            proof.getString("transcriptDigest")==transcriptDigest(text)&&p.sha.matches(proof.getString("pronunciationDigest"))){
            "The acquired voice did not bind the exact literal pronunciation. No different text or voice was substituted."
        }
        if(proof.optString("method")=="observed-grapheme-composition"){
            require(available>=0&&valid==0&&proof.isNull("selectedCandidate")&&
                !proof.getBoolean("rankedAvailableOnly")&&proof.isNull("nativeMeanTokenNll")&&proof.isNull("nativeLogProbability")&&
                proof.getInt("fragmentCount") in 1..phones&&p.sha.matches(proof.getString("memoryDigest")))
            val evidence=proof.getJSONArray("observedEvidence");val roots=(0 until evidence.length()).map{evidence.getString(it)}
            require(roots.isNotEmpty()&&roots.size==roots.toSet().size&&roots.all(p.sha::matches))
        }else{
            require(proof.isNull("method")&&available>0&&valid in 1..available&&proof.getInt("selectedCandidate") in 0 until available&&
                proof.getBoolean("rankedAvailableOnly")&&proof.getDouble("nativeMeanTokenNll").let{it.isFinite()&&it>=0.0}&&
                proof.getDouble("nativeLogProbability").let{it.isFinite()&&it<=0.0})
        }
        proof.getBoolean("frontierComplete")
        val witness=row.optJSONObject("pronunciationReadback")
        require(!requireReadback||witness!=null){"The current native voice did not return the required literal and phonetic readback."}
        if(witness!=null){
            require(witness.getString("policy")==READBACK&&witness.getString("rawLiteralSha256")==p.digest(text)&&
                witness.getString("transcriptDigest")==proof.getString("transcriptDigest")&&witness.getString("pronunciationDigest")==proof.getString("pronunciationDigest")&&
                witness.getInt("phoneCount")==phones&&!witness.getBoolean("claimsIdentity")&&!witness.getBoolean("claimsIntelligibility")&&
                p.sha.matches(witness.getString("phoneSequenceDigest")))
            if(!row.optBoolean("planOnly")){
                val segments=row.getJSONObject("timeline").getJSONArray("segments")
                require(segments.length()==phones)
                val actual=(0 until segments.length()).map{i->
                    val number=segments.getJSONObject(i).get("phone")
                    require(number is Number);requireNotNull(number.toString().toLongOrNull()).also{require(it>0)}
                }
                require(witness.getString("phoneSequenceDigest")==phoneSequenceDigest(actual)){"The retained acoustic clock did not preserve the acquired phonetic roster."}
            }
        }
    }
}
