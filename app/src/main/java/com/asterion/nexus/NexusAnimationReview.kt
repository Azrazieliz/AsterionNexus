package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** E04 consumes the same public shot controls as Studio. No exposure of
 * reference pixels, filenames, judgements or motion tracks to its producer. */
internal object NexusAnimationReview {
    val conditions=setOf("window","camera","cuts")
    const val guide="Family ⇥ original request ⇥ expected instruction ⇥ fps ⇥ camera ⇥ APNG name. Include 'window', one moving shot, and cuts. Give one direction per shot separated by / in the instruction. Example camera: 48 ease 0 0 1 0 0 0 80 > 0 0 1 0 0 0 60. Separate shots with ;. Use linear or ease. Each shot must exceed one native window."
    fun identifier(i:Int)="00000000-0000-4000-8000-"+i.toString(16).padStart(12,'0')
    fun shots(brief:String,camera:String):List<E04Shot>{
        if(camera=="window")return emptyList()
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
    fun condition(count:Int)=when(count){0->"window";1->"camera";else->"cuts"}

    /** Admit both exact signed layouts before any observation and derive
     * per-arm operations from their real strides. No public image dimensions
     * are guessed from the answer key. */
    data class Allowance(val passes:Long,val observationWork:Long)
    fun allowance(c:Context,base:NexusPrivateReviewSource.Binding,pin:NexusPrivateReviewSource.Binding,
                  rows:JSONArray,signal:CancellationSignal):Allowance{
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
            largest=maxOf(largest,calls)
            totalReferenceFrames=Math.addExact(totalReferenceFrames,total.toLong())
        }
        // Reservation reopens and fingerprints every independent sequence.
        val pixels=Math.multiplyExact(Math.multiplyExact(w.toLong(),h.toLong()),totalReferenceFrames)
        // Each pyramid search compares a 5x5 neighbourhood with a 96-unit
        // patch cost, both directions, on a three-pixel lattice. Include
        // reference and delivery plus their display/metadata passes.
        val levels=32-Integer.numberOfLeadingZeros(minOf(w,h))
        val unitsPerPixel=2048L+4L*levels*25L*96L/9L
        return Allowance(largest,Math.multiplyExact(pixels,unitsPerPixel))
    }
}
