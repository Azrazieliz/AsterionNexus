package com.asterion.nexus

import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** Reconsider earlier choices as later sections arrive. Every surviving
 * sequence is scored by both acquired heads. Preserve the author's original
 * path even when a bounded frontier would drop it. */
internal object NexusArrangementSearch {
    private val p=NexusCorpusProtocol
    private data class Path(val order:List<Int>,val lines:List<String>,val form:Double,val score:Double){
        fun dominates(z:Path)=form<=z.form&&score<=z.score&&(form<z.form||score<z.score)
        val original get()=order.all{it==0}
        fun summary()=JSONObject().put("choices",JSONArray(order)).put("form",form).put("score",score)
    }
    fun plan(sections:List<List<String>>,capacity:Int,record:JSONObject,signal:CancellationSignal,
             progress:(String)->Unit,invoke:(JSONObject)->JSONObject):List<String>{
        val trace=JSONArray()
        var beam=listOf(Path(emptyList(),emptyList(),0.0,0.0))
        var truncated=false
        var calls=0
        for((i,choices) in sections.withIndex()){
            signal.throwIfCanceled()
            progress("Reconsidering musical form · section ${i+1} of ${sections.size}")
            val expanded=mutableListOf<Path>()
            val cache=mutableMapOf<Pair<String,String>,JSONObject>()
            val measured=JSONArray()
            for(path in beam)for((index,phrase) in choices.withIndex()){
                signal.throwIfCanceled()
                var start=0
                var prefix=path.lines.joinToString("\n")
                while(prefix.isNotEmpty()&&p.utf8(prefix).size+1+p.utf8(phrase).size>=capacity){
                    prefix=path.lines.drop(++start).joinToString("\n")
                }
                val result=cache.getOrPut(prefix to phrase){
                    calls++
                    invoke(JSONObject().put("mode","arrange").put("previousForm",prefix)
                        .put("form",if(prefix.isEmpty())phrase else "$prefix\n$phrase").put("score",phrase))
                }
                require(result.getInt("formTargets")>0&&result.getInt("scoreTargets")>0)
                val form=path.form+result.getDouble("formNll")
                val score=path.score+result.getDouble("scoreNll")
                require(form.isFinite()&&score.isFinite())
                val next=Path(path.order+index,path.lines+phrase,form,score)
                expanded.add(next)
                measured.put(next.summary().put("contextStart",start).put("prefixTokens",result.getInt("contextTokens"))
                    .put("formTargets",result.getInt("formTargets")).put("scoreTargets",result.getInt("scoreTargets")))
            }
            // Rank by nondominated layers. For incomparable paths within a
            // layer retain both extremes first, then the supplied order.
            val remaining=expanded.toMutableList()
            val frontier=mutableListOf(expanded.single{it.original})
            while(remaining.isNotEmpty()&&frontier.size<4){
                val layer=remaining.filter{candidate->remaining.none{it.dominates(candidate)}}
                val ranked=listOf(layer.minByOrNull{it.form}!!,layer.minByOrNull{it.score}!!)+layer
                for(item in ranked)if(item !in frontier&&frontier.size<4)frontier.add(item)
                remaining.removeAll(layer.toSet())
            }
            truncated=truncated||frontier.size<expanded.size
            trace.put(measured)
            beam=frontier
        }
        val original=beam.first()
        val chosen=beam.firstOrNull{it.dominates(original)}?:original
        record.put("formSearch",JSONObject().put("schema","nexus.sound-form-search/1")
            .put("frontier",4).put("truncated",truncated).put("calls",calls)
            .put("selected",chosen.summary()).put("stages",trace).put("qualityAccepted",false))
        return chosen.lines
    }
}
