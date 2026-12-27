package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import kotlin.math.sqrt

/** Read actual delivered PCM using the same level/dynamic observation law
 * as the enrolled lexical Sound arrangement, over whole planned sections.
 * Replaying authenticated windows reproduces the same exact receipt. */
internal class NexusSoundSectionFeedback(private val ends:LongArray,private val rate:Int,
    private val channels:Int,private val goals:List<String>,ensembleMacro:Boolean=false){
    companion object{const val POLICY="asterion.sound-acoustic-section-readback/1"}
    init{require(ends.size==goals.size&&ends.isNotEmpty()&&ends.first()>0&&ends.asList().zipWithNext().all{it.first<it.second}&&rate>0&&channels>0)}
    private val step=maxOf(1,rate/50)
    private val macro=if(ensembleMacro)NexusEnsembleMacroTrajectory.Observer(rate)else null
    private var section=0;private var position=0L
    private var samples=0L;private var sum=0.0;private var local=0.0;private var localFrames=0
    private var cell=0L;private var first=0.0;private var second=0.0
    private var digest=MessageDigest.getInstance("SHA-256")
    private val rows=JSONArray()
    private val bandLabels=listOf("low-band energy","mid-band energy","high-band energy","balanced-band energy")
    private val bands=LongArray(4)
    fun timbre(labels:Set<String>,frames:Int){
        require(frames>0&&position+frames<=ends[section])
        val selected=bandLabels.indices.filter{bandLabels[it] in labels}
        require(selected.size<=1)
        selected.singleOrNull()?.let{i->bands[i]=Math.addExact(bands[i],frames.toLong())}
    }
    private fun start()=if(section==0)0L else ends[section-1]
    private fun cells()=(ends[section]-start()+step-1)/step
    fun append(at:Long,bytes:ByteArray,check:()->Unit){
        val stride=Math.multiplyExact(3,channels);require(section<ends.size&&at==position&&bytes.isNotEmpty()&&bytes.size%stride==0)
        val frames=bytes.size/stride;require(position+frames<=ends[section])
        digest.update(bytes)
        for(i in 0 until frames){
            if(i%1024==0)check()
            for(ch in 0 until channels){
                val p=i*stride+3*ch;val code=(bytes[p].toInt() and 255) or ((bytes[p+1].toInt() and 255) shl 8) or (bytes[p+2].toInt() shl 16)
                val v=code/8388608.0;local+=v*v;samples++
            }
            position++;localFrames++
            if(localFrames==step||position==ends[section]){
                sum+=local
                val rms=sqrt(local/(localFrames.toDouble()*channels))
                macro?.cell(position,localFrames,rms)
                if(cell<cells()/2)first+=rms else second+=rms
                local=0.0;localFrames=0;cell++
            }
        }
        if(position==ends[section]){
            val n=cells();require(cell==n&&samples==(position-start())*channels)
            val rms=sqrt(sum/samples.toDouble());val middle=n/2
            val relative=if(middle>0){val a=first/middle;val z=second/(n-middle);if(a+z>1e-10)(z-a)/(z+a) else 0.0}else 0.0
            val observedLevel=when{rms<0.05->"very quiet";rms<0.2->"quiet";rms<0.5->"moderate level";else->"high level"}
            val observedDynamics=when{relative>0.15->"rising dynamics";relative< -0.15->"falling dynamics";else->"steady dynamics"}
            val expected=goals[section].split(", ");require(expected.size>=3&&expected[0]=="Sound")
            val row=JSONObject().put("section",section).put("start",start()).put("end",position)
                .put("goal",goals[section]).put("pcmSha256",NexusCorpusProtocol.hex(digest.digest()))
                .put("rms",rms).put("relativeDynamics",relative).put("observedLevel",observedLevel).put("observedDynamics",observedDynamics)
                .put("levelMatched",observedLevel==expected[1]).put("dynamicsMatched",observedDynamics==expected[2])
            if(bands.any{it>0L})row.put("observedTimbreBandFrames",JSONArray(bands.toList()))
            rows.put(row);bands.fill(0)
            section++;samples=0;sum=0.0;first=0.0;second=0.0;cell=0;digest=MessageDigest.getInstance("SHA-256")
        }
    }
    fun complete():JSONObject{
        require(section==ends.size&&position==ends.last())
        return JSONObject().put("policy",POLICY).put("sections",rows).put("actualSampleFrames",position)
            .put("claimsMusicalQuality",false).put("rawAudioReused",false).apply{macro?.let{put("ensembleMacroTrajectory",it.complete(position))}}
    }
}
