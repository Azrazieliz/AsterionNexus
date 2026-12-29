package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.RandomAccessFile

/** Open the ordinary exact native output and bind the actual timeline to its
 * authored original score, grouping the source's contiguous phone slices by
 * original note id. No synthetic missing phoneme or pitch observation. */
internal object NexusSingingDeliveryReadback {
    private val p=NexusCorpusProtocol
    fun observe(c:Context,saved:NexusIntegratedResults.Saved,plan:NexusOriginalSingingPlan.Plan,lyricsSha:String,
                signal:CancellationSignal):NexusSingingDeliverySelection.Evidence{
        val take=NexusVoiceRetake.inspect(c,saved,signal)
        require(take.data.getString("scriptDigest")==lyricsSha&&take.data.getString("originalSingingPlanDigest")==plan.digest&&take.phrases.size==plan.rows.size)
        val spans=ArrayList<NexusSingingDeliverySelection.Span>()
        val pitches=ArrayList<NexusSingingDeliverySelection.Pitch>()
        val dynamics=ArrayList<JSONObject?>()
        var cursor=0L;var phrase=-1
        for(i in plan.rows.indices){
            signal.throwIfCanceled()
            if(plan.phraseBoundary[i])phrase++
            require(phrase>=0)
            val actual=take.phrases[i].row;val evidence=plan.evidence[i]
            require(p.same(actual.getJSONObject("originalSingingPlan"),evidence))
            val source=evidence.optJSONObject("sourcePlan")?:evidence
            require(source.getInt("sampleRate")==take.rate)
            val offset=evidence.optInt("segmentStart",0)
            val authored=source.getJSONObject("alignment").getJSONArray("segments")
            val notes=plan.rows[i].getJSONArray("notes")
            val timeline=actual.getJSONObject("timeline");val segments=timeline.getJSONArray("segments")
            val observed=actual.optJSONArray("noteObservations")?.takeIf{it.length()>0}
            require(segments.length()==notes.length()&&offset+notes.length()<=authored.length()&&
                (observed==null||observed.length()==notes.length()))
            val start=actual.getLong("startFrame");require(start==Math.addExact(cursor,plan.pause(i,0)))
            var local=0L
            for(j in 0 until notes.length()){
                val note=notes.getJSONObject(j);val segment=segments.getJSONObject(j)
                val first=segment.getLong("start");val end=segment.getLong("end")
                require(first==local&&end==Math.addExact(local,note.getLong("samples")))
                local=end
                val at=Math.addExact(start,first);val through=Math.addExact(start,end)
                val id="$phrase/"+authored.getJSONObject(offset+j).getString("note_id")
                val previous=spans.lastOrNull()
                if(previous!=null&&previous.note==id&&previous.end==at)spans[spans.lastIndex]=previous.copy(end=through)
                else spans+=NexusSingingDeliverySelection.Span(id,at,through)
                val target=note.getDouble("frequency_hz")
                val read=observed?.getJSONObject(j)
                var hz:Double?=null;var readAt:Long?=null;var readEnd:Long?=null
                if(read!=null&&read.optString("state")=="periodic"&&!read.isNull("observedHz")){
                    val actualHz=read.getDouble("observedHz");val a=read.getLong("start");val n=read.getLong("frames")
                    if(actualHz.isFinite()&&actualHz>0.0&&read.getDouble("targetHz")==target&&a>=first&&n>0&&Math.addExact(a,n)<=end){
                        hz=actualHz;readAt=Math.addExact(start,a);readEnd=Math.addExact(start,Math.addExact(a,n))
                    }
                }
                pitches+=NexusSingingDeliverySelection.Pitch(i,j,at,through,target,hz,readAt,readEnd)
            }
            require(local==timeline.getLong("end"))
            cursor=Math.addExact(start,local)
            dynamics+=actual.optJSONObject("scoreDynamicsFit")
        }
        require(cursor==take.frames.toLong())
        val notes=RandomAccessFile(take.wave,"r").use{wave->NexusSingingDeliverySelection.observePcm(wave,take.channels,cursor,spans,signal::throwIfCanceled)}
        return NexusSingingDeliverySelection.Evidence(notes,pitches,dynamics,take.rate,take.channels,cursor)
    }
}
