package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlin.math.log2

/** Actual original pitched-note delivery, not a transcription, score
 * generator or artistic rating. Measure entire authored notes, not
 * individual unvoiced consonants or the intentional rests between notes. */
internal object NexusSingingDeliverySelection {
    const val SCHEMA="nexus.original-singing-delivery-retake/1"
    private val p=NexusCorpusProtocol
    data class Span(val note:String,val first:Long,val end:Long){
        init{require(note.isNotBlank()&&first>=0&&end>first)}
    }
    data class Pcm(val span:Span,val nonzero:Long,val clipped:Long){
        fun wire()=JSONObject().put("note",span.note).put("first",span.first).put("end",span.end)
            .put("nonzero",nonzero).put("clipped",clipped)
    }
    data class Pitch(val phrase:Int,val phone:Int,val first:Long,val end:Long,val target:Double,val observed:Double?,
                     val observedFirst:Long?,val observedEnd:Long?){
        val cents get()=observed?.let{abs(1200.0*log2(it/target))}
        fun sameTarget(other:Pitch)=phrase==other.phrase&&phone==other.phone&&first==other.first&&end==other.end&&target==other.target
        fun sameSupport(other:Pitch)=observedFirst==other.observedFirst&&observedEnd==other.observedEnd
        fun wire()=JSONObject().put("phrase",phrase).put("phone",phone).put("first",first).put("end",end).put("target",target)
            .put("observed",observed?:JSONObject.NULL).put("observedFirst",observedFirst?:JSONObject.NULL).put("observedEnd",observedEnd?:JSONObject.NULL)
    }
    data class Evidence(val notes:List<Pcm>,val pitch:List<Pitch>,val dynamics:List<JSONObject?>,
                        val rate:Int,val channels:Int,val frames:Long){
        val silent get()=notes.count{it.nonzero==0L}
        val clipped get()=notes.count{it.clipped>0L}
        val mistuned get()=pitch.count{(it.cents?:0.0)>50.0} // existing VoiceLabFeedback mismatch criterion
        val dynamicMismatches get()=dynamics.count{(it?.optDouble("error",0.0)?:0.0)>0.0}
        val needsRepair get()=silent>0||clipped>0||mistuned>0||dynamicMismatches>0
        fun summary()=JSONObject().put("authoredNotes",notes.size).put("rate",rate).put("channels",channels).put("frames",frames).put("silentNotes",silent).put("clippedNotes",clipped)
            .put("supportedPitchSegments",pitch.count{it.cents!=null}).put("pitchCentreMismatchSegments",mistuned)
            .put("relativeDynamicsMismatchPhrases",dynamicMismatches)
            .put("notePcmObservationsDigest",p.digest(JSONObject().put("notes",JSONArray(notes.map(Pcm::wire)))))
            .put("pitchObservationsDigest",p.digest(JSONObject().put("pitch",JSONArray(pitch.map(Pitch::wire)))))
            .put("dynamicsObservationsDigest",p.digest(JSONObject().put("dynamics",JSONArray(dynamics.map{it?:JSONObject.NULL}))))
    }
    fun observePcm(file:RandomAccessFile,channels:Int,frames:Long,spans:List<Span>,check:()->Unit):List<Pcm>{
        require(channels>0&&frames>0&&spans.isNotEmpty())
        val stride=Math.multiplyExact(channels,3)
        val buffer=ByteArray(maxOf(stride,(65536/stride)*stride))
        var previous=0L
        return spans.map{s->
            require(s.first>=previous&&s.end<=frames);previous=s.end
            file.seek(Math.addExact(44L,Math.multiplyExact(s.first,stride.toLong())))
            var left=s.end-s.first;var nonzero=0L;var clipped=0L
            while(left>0){
                check();val n=minOf(left,(buffer.size/stride).toLong()).toInt();file.readFully(buffer,0,n*stride)
                for(i in 0 until n*stride step 3){
                    val v=(buffer[i].toInt() and 255) or ((buffer[i+1].toInt() and 255) shl 8) or (buffer[i+2].toInt() shl 16)
                    if(v!=0)nonzero++
                    if(v==8388607||v==-8388608)clipped++
                }
                left-=n
            }
            Pcm(s,nonzero,clipped)
        }
    }
    /** Preserve every observed note, actual pitch support and relative score
     * dynamics. Missing pitch does not establish a correct pitch. The
     * existing native note-transfer tolerance and mismatch band are retained. */
    fun compare(before:Evidence,after:Evidence,requireGain:Boolean=true):JSONObject{
        val failures=mutableListOf<String>();var restored=0;var clippedImproved=0;var pitchImproved=0;var dynamicsImproved=0
        if(before.notes.size!=after.notes.size||before.pitch.size!=after.pitch.size||before.dynamics.size!=after.dynamics.size||
            before.rate!=after.rate||before.channels!=after.channels||before.frames!=after.frames)
            failures.add("score-roster-changed")
        else{
            for(i in before.notes.indices){
                val a=before.notes[i];val b=after.notes[i]
                if(a.span!=b.span)failures.add("note-clock-changed/$i")
                if(a.nonzero>0&&b.nonzero==0L)failures.add("new-silent-note/$i")
                if(b.clipped>a.clipped)failures.add("note-clipping-regression/$i")
                if(a.nonzero==0L&&b.nonzero>0)restored++
                if(b.clipped<a.clipped&&b.nonzero>0)clippedImproved++
            }
            for(i in before.pitch.indices){
                val a=before.pitch[i];val b=after.pitch[i]
                if(!a.sameTarget(b)){failures.add("pitch-target-clock-changed/$i");continue}
                val old=a.cents;val next=b.cents
                if(old!=null){
                    if(next==null||!a.sameSupport(b)||next>old+10.0||old<=50.0&&next>50.0)
                        failures.add("measured-pitch-regression-or-unmatched-support/$i")
                    else if(old>50.0&&old-next>10.0)pitchImproved++
                }
            }
            for(i in before.dynamics.indices){
                val a=before.dynamics[i]?:continue
                val compared=NexusVoiceScoreDynamics.compare(a,after.dynamics[i])
                if(!compared.first)failures.add("measured-score-dynamics-regression/$i")
                else if(compared.second)dynamicsImproved++
            }
        }
        val gain=restored>0||clippedImproved>0||pitchImproved>0||dynamicsImproved>0
        if(requireGain&&!gain)failures.add("no-measured-delivery-improvement")
        return JSONObject().put("schema",SCHEMA).put("selected",failures.isEmpty()).put("failures",JSONArray(failures))
            .put("restoredSilentNotes",restored).put("improvedClippedNotes",clippedImproved).put("improvedMismatchedPitchSegments",pitchImproved)
            .put("improvedRelativeDynamicsPhrases",dynamicsImproved).put("before",before.summary()).put("after",after.summary()).put("independentQualityAccepted",false)
    }
}
