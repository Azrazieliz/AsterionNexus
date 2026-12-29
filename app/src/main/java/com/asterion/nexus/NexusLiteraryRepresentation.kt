package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import kotlin.math.*

/** Numeric representation of the acquired E07 parser's actual complete
 * literary observations, not the book's text, inferred enjoyment or an
 * assertion that the parser understands the story. The exact categorical
 * distribution remains in its observation receipt. Two fixed signed sketches
 * preserve relative typed predicate/role/commitment patterns numerically;
 * collisions are not equal semantic facts. The owner model independently
 * qualifies generalization on actual rated books. */
internal object NexusLiteraryRepresentation {
    const val PREFIX="native-literary-observation:"
    private const val BINS=64
    private val shaPattern=Regex("[0-9a-f]{64}")
    private val commitments=listOf("asserted","quoted","hypothetical")
    data class Vector(val space:String,val revision:String,val values:List<Double>)
    private fun digest(s:String)=MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
    private fun revision(receipt:JSONObject):String{
        val producer=receipt.getString("producer")
        val parser=receipt.getString("parserProgramDigest")
        val edition=receipt.getString("producerRevision")
        require(shaPattern.matches(producer)&&shaPattern.matches(parser)&&edition.isNotBlank())
        return digest(JSONArray(listOf("native-literary-representation/1",producer,edition,parser)).toString())
            .joinToString(""){"%02x".format(it)}
    }
    fun from(receipt:JSONObject):List<Vector>{
        if(receipt.optString("schema")!="nexus.native-literary-profile/1"||
            receipt.optString("authority")!="nexus-native-literary-observation/1"||
            !receipt.optBoolean("wholeBookObservationAvailable")||receipt.optBoolean("ownerAccepted")||
            receipt.optString("observationState","whole-book")!="whole-book")return emptyList()
        return runCatching{
            require(shaPattern.matches(receipt.getString("source")))
            val observed=receipt.getLong("observedWindows")
            require(observed>0&&receipt.getLong("unresolvedWindows")==0L)
            val chaptered=receipt.has("coveredChapters")
            if(chaptered)require(receipt.getInt("coveredChapters")==receipt.getInt("expectedChapters")&&receipt.getInt("coveredChapters")>0)
            else require(receipt.getInt("coveredSections")==receipt.getInt("expectedSections")&&receipt.getInt("coveredSections")>0)
            val total=receipt.getLong("claimCount");require(total>0)
            val rev=revision(receipt)
            val categories=receipt.getJSONArray("profile")
            val sketch=DoubleArray(BINS*2)
            val commitmentPolarity=DoubleArray(6)
            val arity=DoubleArray(4)
            var seen=0L;var entropy=0.0
            val keys=mutableSetOf<String>()
            for(i in 0 until categories.length()){
                val category=categories.getJSONObject(i)
                val count=category.getLong("count");require(count>0)
                seen=Math.addExact(seen,count)
                val predicate=category.getString("predicate");require(predicate.isNotBlank())
                val roles=category.getJSONArray("argumentRoles")
                require((0 until roles.length()).all{roles.getString(it).isNotBlank()})
                val commitment=commitments.indexOf(category.getString("commitment"));require(commitment>=0)
                val negative=category.getBoolean("negative")
                val key=JSONArray(listOf(predicate,roles,commitments[commitment],negative)).toString()
                require(keys.add(key))
                val share=count.toDouble()/total
                commitmentPolarity[commitment*2+if(negative)1 else 0]+=share
                arity[min(3,roles.length())]+=share
                entropy-=share*ln(share)
                val hash=digest(key)
                for(pass in 0..1){
                    val offset=pass*4
                    val coordinate=((hash[offset].toInt() and 255)*256+(hash[offset+1].toInt() and 255))%BINS
                    val sign=if((hash[offset+2].toInt() and 1)==0)1.0 else -1.0
                    sketch[pass*BINS+coordinate]+=sign*sqrt(share)
                }
            }
            require(seen==total)
            val claims=Vector(PREFIX+"claims",rev,commitmentPolarity.toList()+arity.toList()+
                listOf(entropy,ln(1.0+keys.size))+sketch.toList())
            val output=mutableListOf(claims)
            val summary=receipt.optJSONObject("relationshipSummary")
            // Separate optional spaces rather than reporting missing
            // recurrence/voice coverage as evidence that a trait is absent.
            if(summary!=null&&receipt.optLong("relationshipWindowCoverage")==observed&&
                summary.optBoolean("recurrenceIsIdentityWitnessOnly")&&summary.optBoolean("causalContinuityUnverified")){
                runCatching {
                val entities=summary.getLong("entities");val relations=summary.getLong("distinctRelations")
                val claimsCount=summary.getLong("relationshipClaims")
                fun fraction(name:String,denominator:Long):Double{
                    val count=summary.getLong(name);require(count in 0L..denominator&&denominator>0)
                    return count.toDouble()/denominator
                }
                if(entities>0&&relations>0&&claimsCount in 1L..total){
                    val values=mutableListOf(fraction("recurringEntities",entities),fraction("recurringRelations",relations),
                        claimsCount.toDouble()/total,ln(1.0+entities.toDouble()/total),ln(1.0+relations.toDouble()/total))
                    if(chaptered){values+=fraction("crossChapterEntities",entities);values+=fraction("crossChapterRelations",relations)}
                    output+=Vector(PREFIX+if(chaptered)"chapter-recurrence"else "section-recurrence",rev,values)
                }
                val speakers=summary.getLong("quotedSpeakerPseudonyms")
                if(speakers>0){
                    output+=Vector(PREFIX+"speaker-recurrence",rev,listOf(fraction("recurringQuotedSpeakers",speakers),
                        ln(1.0+speakers.toDouble()/total)))
                }
                }
            }
            output
        }.getOrDefault(emptyList())
    }
}
