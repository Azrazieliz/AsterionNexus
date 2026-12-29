package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import kotlin.math.*

/** A complete-book native semantic distribution is not the semantic
 * distribution of a premise. Derive interpretable observed comparisons
 * across independently rated complete books instead of scoring a short
 * premise with the whole-book model or copying a source passage. */
internal object NexusWritingPreferenceDirections {
    data class Source(val cohort:String,val ratingEvent:String,val vectorEvent:String,val receipt:String,
                      val space:String,val revision:String,val values:List<Double>,val rating:Int)
    private data class Axis(val key:String,val space:String,val dimensions:Int,val indices:Set<Int>,val nuisanceExcluded:Set<Int>,
                            val higher:String,val lower:String)
    private val axes=listOf(
        Axis("quoted-claims","claims",140,setOf(2,3),(0..5).toSet(),
            "Consider letting reported or quoted speech contribute meaningfully to the unfolding narrative.",
            "Consider a premise whose development relies more on narrated events than on reported or quoted speech."),
        Axis("hypothetical-claims","claims",140,setOf(4,5),(0..5).toSet(),
            "Consider choices, contingency and hypothetical possibilities with meaningful consequences.",
            "Consider a premise developed chiefly through actual unfolding events rather than repeated hypothetical possibilities."),
        Axis("recurring-relationships","chapter-recurrence",7,setOf(1),setOf(1,2,6),
            "Consider recurring relationships that evolve through the book, instead of treating encounters as isolated.",
            "Consider a narrative with varied encounters and settings, rather than forcing every relationship to recur."),
        Axis("cross-chapter-relations","chapter-recurrence",7,setOf(6),setOf(1,2,6),
            "Consider a relationship whose consequences develop across several chapters.",
            "Consider distinct local relationships suited to individual chapters, wherever coherent."),
        Axis("recurring-quoted-speakers","speaker-recurrence",2,setOf(0),setOf(0),
            "Consider a recurring group of speaking characters whose contributions develop naturally.",
            "Consider distinct speaking roles where useful rather than requiring the same speakers to recur.")
    )
    private data class Pairing(val high:Source,val low:Source,val contrast:Double,val distance:Double){val effect get()=(high.rating-low.rating).toDouble()}
    private data class Candidate(val axis:Axis,val revision:String,val direction:Int,val calibration:List<Pairing>,val bounds:List<Pair<Double,Double>>,val magnitude:Double)
    private fun hash(id:String)=MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString(""){"%02x".format(it)}
    private fun value(axis:Axis,row:Source)=axis.indices.sumOf{row.values[it]}
    private fun pairs(axis:Axis,rows:List<Source>,bounds:List<Pair<Double,Double>>,check:()->Unit):List<Pairing>{
        val ranges=bounds.map{it.second-it.first}
        val targetRange=axis.indices.sumOf{ranges[it]};if(targetRange<=1e-8)return emptyList()
        val nuisance=bounds.indices.filter{it !in axis.nuisanceExcluded}
        if(nuisance.isEmpty())return emptyList()
        val eligible=rows.filter{r->axis.indices.all{i->
            val tolerance=max(1e-8,ranges[i]*0.1);r.values[i]>=bounds[i].first-tolerance&&r.values[i]<=bounds[i].second+tolerance
        }}
        // Match actual measurement neighbours without inspecting their
        // ratings. A pairing never shares an original cohort. No invented
        // counterfactual vector, inferred absence, or cross-parser transfer.
        val possible=mutableListOf<Pairing>()
        for(i in eligible.indices){check();for(j in i+1 until eligible.size){
            val a=eligible[i];val b=eligible[j];if(a.cohort==b.cohort)continue
            val av=value(axis,a);val bv=value(axis,b);val difference=abs(av-bv)/targetRange
            if(difference<0.15)continue
            // Novel nuisance categories are still real measurements in
            // held-out books. They inform matching distance, not a fictional
            // extrapolation on the interpreted coordinate.
            val distance=sqrt(nuisance.map{k->val delta=a.values[k]-b.values[k];val scale=max(ranges[k],max(abs(a.values[k]),abs(b.values[k]))).coerceAtLeast(1e-8);(delta/scale).pow(2)}.average())
            if(distance>0.5)continue
            possible+=Pairing(if(av>bv)a else b,if(av>bv)b else a,difference,distance)
        }}
        val used=hashSetOf<String>();val out=mutableListOf<Pairing>()
        for(pair in possible.sortedWith(compareByDescending<Pairing>{it.contrast/(1.0+it.distance)}.thenBy{it.high.cohort}.thenBy{it.low.cohort})){
            if(pair.high.cohort in used||pair.low.cohort in used)continue
            used+=pair.high.cohort;used+=pair.low.cohort;out+=pair
        }
        return out
    }
    private fun chance(wins:Int,tested:Int):Double{
        if(tested==0)return 1.0
        var p=0.5.pow(tested);var sum=0.0
        for(i in 0..tested){if(i>=wins)sum+=p;if(i<tested)p*=((tested-i).toDouble()/(i+1))}
        return sum.coerceIn(0.0,1.0)
    }
    fun learn(rows:List<Source>,check:()->Unit={}):JSONObject? {
        // A single sealed cohort split across ALL candidate axes/spaces.
        // Choose one challenger on calibration only; if it fails the sealed
        // comparison, do not hunt through the sealed set for another winner.
        val all=rows.filter{it.rating in -100..100&&it.values.all(Double::isFinite)}
        val sealed=all.map{it.cohort}.distinct().sortedBy(::hash).filterIndexed{i,_->i%3==0}.toSet()
        val candidates=mutableListOf<Candidate>()
        for(axis in axes){check()
            for((revision,group) in all.filter{it.space==NexusLiteraryRepresentation.PREFIX+axis.space&&it.values.size==axis.dimensions}.groupBy{it.revision}){
                val train=group.filter{it.cohort !in sealed}.distinctBy{it.cohort}
                if(train.size<8)continue
                val limits=(0 until axis.dimensions).map{i->train.minOf{it.values[i]} to train.maxOf{it.values[i]}}
                val matched=pairs(axis,train,limits,check)
                if(matched.size<4)continue
                val average=matched.map{it.effect}.average();val direction=if(average>0)1 else -1
                val consistency=matched.count{it.effect*direction>0}.toDouble()/matched.size
                if(abs(average)<5.0||consistency<0.65)continue
                candidates+=Candidate(axis,revision,direction,matched,limits,abs(average)*consistency)
            }
        }
        val selected=candidates.maxWithOrNull(compareBy<Candidate>{it.magnitude}.thenBy{it.calibration.size})?:return null
        val held=all.filter{it.cohort in sealed&&it.revision==selected.revision&&it.space==NexusLiteraryRepresentation.PREFIX+selected.axis.space&&it.values.size==selected.axis.dimensions}.distinctBy{it.cohort}
        val independently=pairs(selected.axis,held,selected.bounds,check)
        if(independently.isEmpty())return null
        val nonTies=independently.filter{it.effect!=0.0}
        val wins=nonTies.count{it.effect*selected.direction>0}
        val probability=chance(wins,nonTies.size)
        val effect=independently.map{it.effect*selected.direction}.average()
        if(nonTies.size*2<independently.size||probability>0.05||effect<5.0)return null
        fun witness(row:Source)=JSONObject().put("cohort",row.cohort).put("ratingEvent",row.ratingEvent).put("vectorEvent",row.vectorEvent).put("vectorReceipt",row.receipt)
        fun comparisons(rows:List<Pairing>)=JSONArray(rows.map{pair->JSONObject().put("higherObservedCoordinate",witness(pair.high)).put("lowerObservedCoordinate",witness(pair.low))})
        return JSONObject().put("schema","nexus.writer-literary-direction/1").put("axis",selected.axis.key)
            .put("space",NexusLiteraryRepresentation.PREFIX+selected.axis.space).put("representationRevision",selected.revision)
            .put("direction",selected.direction).put("optionalDirection",if(selected.direction>0)selected.axis.higher else selected.axis.lower)
            .put("sealedMeanContrast",effect).put("sealedSignProbability",probability).put("calibrationComparisons",comparisons(selected.calibration))
            .put("sealedComparisons",comparisons(independently)).put("causalInterpretation",false).put("ownerInstruction",false)
    }
    fun brief(receipt:JSONObject):String{
        require(receipt.getString("schema")=="nexus.writer-literary-direction/1"&&!receipt.getBoolean("causalInterpretation")&&!receipt.getBoolean("ownerInstruction"))
        return "One optional creative direction from independently rated complete-book semantic contrasts (not a required style, causal conclusion, or a target category count): "+receipt.getString("optionalDirection")+
            " Depart from it whenever the story's own coherence, purpose or originality calls for a different choice."
    }
}
