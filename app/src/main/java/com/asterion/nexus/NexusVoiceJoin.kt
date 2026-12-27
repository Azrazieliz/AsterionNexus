package com.asterion.nexus

import org.json.JSONObject

/** A native observed join is a local discontinuity assessment, not a
 * speaker or intelligibility claim. The final assembly retains the original
 * selected PCM and exact owner pause; it never fabricates crossfaded words. */
internal object NexusVoiceJoin{
    const val POLICY="asterion.voice-measured-phrase-join/1"
    private val p=NexusCorpusProtocol
    fun verify(row:JSONObject,wav:String){
        require(row.getString("policy")==POLICY&&row.getString("wavSha256")==wav&&p.sha.matches(wav)&&
            !row.getBoolean("claimsIntelligibility")&&!row.getBoolean("claimsIdentity"))
        val frames=row.getLong("windowFrames");val channels=row.getInt("channels");val rate=row.getLong("sampleRate")
        require(rate>0&&frames in 1..maxOf(2L,rate/100)&&channels in 1..8)
        val pause=row.getLong("pauseFrames");require(pause>=0)
        val mode=row.getString("mode")
        require(when(mode){
            "start"->pause==0L&&row.isNull("priorPcmSha256")
            "direct"->pause==0L&&p.sha.matches(row.getString("priorPcmSha256"))
            "after-pause"->pause>0L&&p.sha.matches(row.getString("priorPcmSha256"))
            else->false
        })
        val errors=row.getJSONArray("channelErrors");val jumps=row.getJSONArray("channelJumps");require(errors.length()==channels&&jumps.length()==channels)
        for(i in 0 until channels)require(jumps.getDouble(i).let{it.isFinite()&&it in 0.0..2.0})
        val mean=(0 until channels).sumOf{i->errors.getDouble(i).also{require(it.isFinite()&&it in 0.0..4.0)}}/channels
        require(kotlin.math.abs(row.getDouble("error")-mean)<=1e-12)
    }
    fun compare(a:JSONObject,z:JSONObject?):Pair<Boolean,Boolean>{
        if(z==null)return false to false
        val same=listOf("mode","priorPcmSha256","pauseFrames","sampleRate","channels","windowFrames").all{k->a.get(k)==z.get(k)}
        val before=a.getJSONArray("channelErrors");val after=z.getJSONArray("channelErrors")
        val jumps=a.getJSONArray("channelJumps");val next=z.getJSONArray("channelJumps")
        val safe=same&&before.length()==after.length()&&before.length()==jumps.length()&&before.length()==next.length()&&
            (0 until before.length()).all{i->
                val x=before.getDouble(i);val y=after.getDouble(i)
                y<=x+1e-10&&((x<=1e-10&&y<=1e-10)||next.getDouble(i)<=jumps.getDouble(i)+1e-9)
            }
        val rawImproved=safe&&(0 until before.length()).any{i->before.getDouble(i)>1e-10&&next.getDouble(i)+1e-9<jumps.getDouble(i)}
        return safe to (safe&&rawImproved&&z.getDouble("error")+1e-9<a.getDouble("error"))
    }
    fun requireDelivered(record:JSONObject,body:JSONObject,previous:JSONObject?,pause:Long,rate:Int,channels:Int,frames:Int){
        val observed=record.getJSONObject("phraseJoinFit")
        verify(observed,record.getString("wavSha256"))
        require(observed.getLong("pauseFrames")==pause&&observed.getInt("sampleRate")==rate&&observed.getInt("channels")==channels)
        if(previous==null)require(observed.isNull("priorPcmSha256"))
        else require(observed.getString("priorPcmSha256")==previous.getJSONObject("body").getString("lastPcmSha256"))
        val tail=body.getJSONObject("joinTail")
        require(tail.getString("policy")==POLICY&&tail.getString("pcmSha256")==body.getString("lastPcmSha256")&&
            tail.getInt("channels")==channels&&tail.getInt("windowFrames")==minOf(frames,maxOf(2,rate/100)))
        val moments=tail.getJSONArray("moments");require(moments.length()==channels)
        for(i in 0 until channels){
            val row=moments.getJSONArray(i);require(row.length()==3)
            val a=row.getLong(0);val z=row.getLong(1);val energy=row.getLong(2)
            require(a in -8388608L..8388607L&&z in -8388608L..8388607L&&energy>=0L&&
                (a-z)*(a-z)<=energy&&energy<=Math.multiplyExact((tail.getLong("windowFrames")-1),16777215L*16777215L))
        }
    }
}
