package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** E04 consumes Studio shot controls. Only an explicit disclosure gives
 * it the two boundary drawings. No interior, filename or motion judgement
 * crosses from the evaluator into the production request. */
internal object NexusAnimationReview {
    val conditions=setOf("window","camera","cuts")
    const val BRACKET="drawn-interval"
    const val CHECK="protect-exact-drawings-and-interior-motion"
    const val EMISSION="lossless-apng/1"
    const val EXPORT="reopen-directed-apng"
    const val DISCLOSE="opening-and-closing-drawings/1"
    const val PAIR="Between drawings"
    const val PUBLIC="I approve both endpoint drawings as prompts"
    const val PAIR_PREFIX="share-endpoint-drawings "
    const val guide="Family ⇥ original request ⇥ expected instruction ⇥ fps ⇥ camera ⇥ APNG name. Include 'window', one moving shot, and cuts. Give one direction per shot separated by / in the instruction. Example camera: 48 ease 0 0 1 0 0 0 80 > 0 0 1 0 0 0 60. Separate shots with ;. Use linear or ease. Each shot must exceed one native window. Optional fourth condition: share-endpoint-drawings 60. This supplies frames 1 and 60 to both producers as prompts. Only use when authorized to share those drawings; all interior frames remain private."
    fun identifier(i:Int)="00000000-0000-4000-8000-"+i.toString(16).padStart(12,'0')
    fun shots(brief:String,camera:String):List<E04Shot>{
        if(camera=="window")return emptyList()
        if(camera.startsWith(PAIR_PREFIX)){
            require('/' !in brief){"Use one direction for this interval."}
            return listOf(E04Shot(identifier(0),brief,camera.removePrefix(PAIR_PREFIX).toInt()).also{it.check()})
        }
        val directions=brief.split('/').map{it.trim()}
        val rows=camera.split(';')
        require(rows.size==directions.size){"Give one direction per shot"}
        return rows.mapIndexed{i,line->
            val parts=line.trim().split(Regex("\\s+"))
            require(parts.size==17&&parts[1] in setOf("linear","ease")&&parts[9]==">"){guide}
            val from=parts.subList(2,9).map(String::toDouble)
            val to=parts.subList(10,17).map(String::toDouble)
            require(from!=to){"Use a moving camera for extended Animation cases"}
            E04Shot(identifier(i),
                directions[i],parts[0].toInt(),from,to,parts[1]=="ease").also{it.check()}
        }
    }
    fun condition(count:Int,bracket:Boolean=false)=when{
        bracket->BRACKET.also{require(count==1)}
        count==0->"window"
        count==1->"camera"
        else->"cuts"
    }
    fun condition(direction:JSONObject):String{
        val bracket=direction.has("boundaryInputs")
        if(bracket)require(direction.getString("boundaryInputs")==DISCLOSE)
        return condition(direction.getJSONArray("shots").length(),bracket)
    }

    /** A direct signed window already contains its own complete APNG.
     * Directed cases consume one temporary file per arm, never one per
     * sealed reference. Signed historical grants do not gain this check. */
    fun scratch(rows:JSONArray):Long{
        var largest=0L
        var enabled=false
        var prior=false
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            if(!row.has("animationEmission")&&!row.has("animationBytes")){prior=true;continue}
            enabled=true
            require(row.getString("animationEmission")==EMISSION)
            val limit=row.getLong("animationBytes")
            require(limit in 1..NexusCreatorSpans.STORAGE_LIMIT)
            if(row.getString("target")!="window")largest=maxOf(largest,limit)
        }
        require(!enabled||!prior){"Animation publication must be approved for every sealed case."}
        return largest
    }

    internal fun book(row:JSONObject,codec:NexusAnimationFrames,maximum:Long,free:Long){
        val staged=row.getString("target")!="window"
        val limit=minOf(maximum,codec.limit,NexusCreatorSpans.STORAGE_LIMIT,if(staged)free else Long.MAX_VALUE)
        require(limit>=65L+50L*codec.count){"Not enough approved storage for the complete Animation output."}
        row.put("animationEmission",EMISSION).put("animationBytes",limit)
    }

    /** Admit both exact signed layouts before any observation and derive
     * per-arm operations from their real strides. No public image dimensions
     * are guessed from the answer key. */
    data class Allowance(val passes:Long,val observationWork:Long,val readback:Long)
    fun allowance(c:Context,base:NexusPrivateReviewSource.Binding,pin:NexusPrivateReviewSource.Binding,
                  rows:JSONArray,signal:CancellationSignal,maximum:Long,free:Long):Allowance{
        fun layout(binding:NexusPrivateReviewSource.Binding)=NexusVisualKnowledge.read(c,binding,signal){native->
            val q=JSONObject().put("method","nativeAnimationSequence").put("mode","inspect").put("expected",binding.revision)
            val response=JSONObject(native.request(q.toString()))
            require(response.getString("revision")==binding.revision&&response.getString("namespace")==binding.namespace&&
                response.getString("schema")=="asterion.e04-window/1"&&!response.getBoolean("qualityAccepted"))
            listOf("width","height","frames").map{response.getInt(it)}
        }
        val grid=layout(pin)
        require(grid==layout(base)){"Different native Animation layouts need a matched presentation contract"}
        val (w,h,window)=grid
        require(w>=8&&h>=8&&window>=4)
        val stride=window-window/2
        var largest=1L
        var totalReferenceFrames=0L
        var betweenFrames=0L
        var longestDirected=0
        for(i in 0 until rows.length()){
            signal.throwIfCanceled()
            val direction=rows.getJSONObject(i).getJSONObject("direction")
            direction.put("width",w).put("height",h).put("window",window)
            val shots=direction.getJSONArray("shots")
            var calls=1L
            var total=if(shots.length()==0)window else 0
            for(j in 0 until shots.length()){
                val shot=E04Shot.read(shots.getJSONObject(j))
                shot.check()
                require(shot.frames>window){"Each moving camera shot must be longer than $window frames"}
                total=Math.addExact(total,shot.frames)
                val passes=(shot.frames.toLong()+stride-1)/stride
                calls=Math.addExact(calls,Math.multiplyExact(2L,passes))
            }
            val row=rows.getJSONObject(i)
            book(row,NexusAnimationFrames(w,h,total,row.getJSONObject("case").getInt("argument")),maximum,free)
            if(shots.length()>0)longestDirected=maxOf(longestDirected,total)
            largest=maxOf(largest,calls)
            totalReferenceFrames=Math.addExact(totalReferenceFrames,total.toLong())
            if(condition(direction)==BRACKET)betweenFrames=Math.addExact(betweenFrames,total.toLong())
        }
        // Reservation reopens and fingerprints every independent sequence.
        val pixels=Math.multiplyExact(Math.multiplyExact(w.toLong(),h.toLong()),totalReferenceFrames)
        // Each pyramid search compares a 5x5 neighbourhood with a 96-unit
        // patch cost, both directions, on a three-pixel lattice. Include
        // reference and delivery plus their display/metadata passes.
        val levels=32-Integer.numberOfLeadingZeros(minOf(w,h))
        val unitsPerPixel=2048L+4L*levels*25L*96L/9L
        // Bracketed comparisons reopen the same APNG while generating,
        // scoring every interior pixel against four public-only controls.
        val extra=Math.multiplyExact(Math.multiplyExact(w.toLong(),h.toLong()),betweenFrames)
        val publication=Math.multiplyExact(Math.multiplyExact(w.toLong(),h.toLong()),longestDirected.toLong())
        val study=Math.addExact(Math.multiplyExact(pixels,unitsPerPixel),Math.multiplyExact(extra,2048L))
        return Allowance(largest,Math.addExact(study,Math.multiplyExact(publication,2048L)),Math.multiplyExact(8L,scratch(rows)))
    }
}
