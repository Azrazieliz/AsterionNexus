package com.asterion.nexus

import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Optional general-edition E05 operation. It can only read the same phase
 * of a preceding, committed bar of this section. The reference is not a
 * teaching example. Explicit section reprises keep their original path. */
internal class NexusSoundPulse(
    private val rate:Int,private val bpm:Int,private val beats:Int,private val bars:Int,
    private val channels:Int,window:Int,prefix:Int
) {
    companion object {
        const val POLICY="asterion.sound-bar-memory/1"
        const val RECORD_BYTES=69L // count, decision, decision commitment, chained output
        private val p=NexusCorpusProtocol
        private fun authority(dir:File)=AtomicFile(File(dir,"pulse.signed").also{require(it.canonicalFile==it)})
        fun clear(dir:File)=authority(dir).delete()
    }
    private val minimum=(rate+24)/25
    private val guaranteed=window-prefix-minOf(prefix/4,(window-prefix-2)/2)
    init {
        require(rate in 8000..192000&&bpm>0&&beats>0&&bars>=2&&channels>0)
        require(prefix>=2&&prefix<=window/2&&guaranteed>=minimum){
            "Choose a Sound edition with at least 40 ms of new audio per continuation."
        }
    }

    data class Span(val bar:Int,val count:Int,val reference:Int?)
    private fun at(i:Int)=NexusSampleClock.musicalFrame(i.toLong(),rate,bpm,beats)
    fun span(position:Int,section:Int,reprise:Boolean):Span {
        require(section>=0)
        val sectionStart=Math.multiplyExact(section,bars)
        val sectionEnd=Math.addExact(sectionStart,bars)
        require(position.toLong() in at(sectionStart) until at(sectionEnd))
        // Locate the actual rounded bar, not a repeatedly added rounded
        // duration. Consecutive bars may differ by one PCM frame.
        var lo=sectionStart
        var hi=sectionEnd
        while(hi-lo>1){
            val mid=lo+(hi-lo)/2
            if(at(mid)<=position)lo=mid else hi=mid
        }
        val count=minOf(at(lo+1)-position,guaranteed.toLong()).toInt()
        if(lo%bars==0||reprise||count<minimum)return Span(lo,count,null)
        val start=at(lo-1)+(position-at(lo))
        if(start+count>at(lo))return Span(lo,count,null)
        require(start>=at(sectionStart)&&start+count<=position)
        return Span(lo,count,Math.toIntExact(start))
    }

    fun attach(q:JSONObject,span:Span,pcm:RandomAccessFile) {
        val start=span.reference?:return
        val stride=Math.multiplyExact(channels,3)
        val data=ByteArray(Math.multiplyExact(span.count,stride))
        pcm.seek(44L+start*stride.toLong())
        pcm.readFully(data)
        val values=JSONArray()
        for(i in data.indices step 3){
            values.put((data[i].toInt() and 255) or ((data[i+1].toInt() and 255) shl 8) or (data[i+2].toInt() shl 16))
        }
        q.put("mode","pulse").put("pulse",JSONObject().put("policy",POLICY).put("bar",span.bar)
            .put("beats",beats).put("bars",bars).put("bpm",bpm).put("start",start)
            .put("sha256",p.hex(MessageDigest.getInstance("SHA-256").digest(data))).put("pcm24",values))
    }

    fun evidence(q:JSONObject,r:JSONObject,span:Span):ByteArray {
        require(r.getJSONObject("delivery").getInt("frames")==span.count)
        val note=ByteArray(33)
        if(span.reference==null){
            require(!q.has("pulse")&&!r.has("pulse"))
        }else{
            val row=r.getJSONObject("pulse")
            val chose=row.getBoolean("selected")
            require(row.getString("policy")==POLICY&&row.getInt("frames")==span.count&&
                row.getInt("start")==span.reference&&row.getString("reference")==q.getJSONObject("pulse").getString("sha256")&&
                p.sha.matches(row.getString("guided"))&&p.sha.matches(row.getString("baseline"))&&
                row.getString(if(chose)"guided" else "baseline")==r.getJSONObject("delivery").getString("sha256")&&
                !row.getBoolean("independentQualification"))
            if(chose)require(row.getString("guided")!=row.getString("baseline")&&row.getString("guided")!=row.getString("reference"))
            row.optJSONObject("learnedForm")?.let{form->
                require(form.getString("policy") in setOf("asterion.observed-sound-form/1","asterion.observed-sound-form/2")&&
                    !form.getBoolean("claimsIndependentAcceptance")&&form.getBoolean("selected")==chose)
                if(form.has("state"))require(form.getString("state")=="insufficient-operation-resources"&&!chose)
                else{
                    val baseline=form.getDouble("baselineNll");val guided=form.getDouble("guidedNll")
                    require(baseline.isFinite()&&guided.isFinite()&&chose==(guided+1e-6<baseline))
                }
            }
            row.optJSONObject("hierarchicalContour")?.let{form->
                require(form.getString("policy")=="asterion.acoustic-contour/1"&&!form.getBoolean("claimsIndependentAcceptance"))
                val baseline=form.getDouble("baseline");val guided=form.getDouble("guided")
                require(baseline.isFinite()&&guided.isFinite()&&form.getBoolean("nonRegressive")== (guided<=baseline+1e-6))
                if(chose)require(form.getBoolean("nonRegressive"))
            }
            note[0]=(if(chose)2 else 1).toByte()
            MessageDigest.getInstance("SHA-256").digest(p.utf8(p.canonical(row))).copyInto(note,1)
        }
        return note
    }

    /** Authenticate a bounded high-water mark, not a list of windows.
     * Replay verifies every decision + exact interleaved PCM hash before
     * those bytes are allowed to condition a successor. */
    class Journal(dir:File,private val work:String,maximum:Long,logBytes:Long) {
        private val file=authority(dir)
        private val resume=NexusPhoneReview.load(file)
        private val count=if(resume==null)0 else {
            require(resume.getString("policy")==POLICY&&resume.getString("work")==work)
            resume.getInt("windows").also{require(it.toLong() in 1..maximum&&it*RECORD_BYTES<=logBytes)}
        }
        private var seen=0
        private var compared=0
        private var selected=0
        private var selectedFrames=0L
        fun retained(ordinal:Int):Boolean {require(ordinal==seen);return ordinal<count}
        fun advance(span:Span,n:Int,proof:ByteArray,position:Int,chain:ByteArray) {
            require(n==span.count&&proof.size==33&&chain.size==32)
            val state=proof[0].toInt()
            if(span.reference==null)require(proof.all{it==0.toByte()}) else require(state in 1..2)
            if(state!=0)compared++
            if(state==2){selected++;selectedFrames+=n}
            seen++
            if(seen<count)return
            if(seen==count){
                val saved=checkNotNull(resume)
                require(saved.getInt("position")==position&&saved.getString("chain")==p.hex(chain)){
                    "Sound bar memory does not match the retained samples."
                }
                return
            }
            NexusPhoneReview.save(file,JSONObject().put("policy",POLICY).put("work",work)
                .put("position",position).put("windows",seen).put("chain",p.hex(chain)))
        }
        fun complete(ordinal:Int):JSONObject {
            require(ordinal==seen&&seen>=count)
            return JSONObject().put("compared",compared).put("selected",selected)
                .put("selectedFrames",selectedFrames).put("independentQualification",false)
        }
    }
}
