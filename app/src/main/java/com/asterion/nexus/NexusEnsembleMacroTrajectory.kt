package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.sqrt

/** Coarse activity of previous independently rendered original stems, measured
 * while verifying their delivered PCM. No notes, sample sequences, beat
 * patterns or source audio pass to the next role. */
internal object NexusEnsembleMacroTrajectory {
    const val POLICY="asterion.sound-original-ensemble-macro/1"
    private val p=NexusCorpusProtocol
    class Observer(private val rate:Int){
        private val span=rate.toLong()*3L/5L
        private val rows=JSONArray()
        private var start=0L;private var through=0L
        private var power=0.0;private var rises=0L;private var boundaries=0L
        private var last:Double?=null
        init{require(span>=2)}
        fun cell(end:Long,frames:Int,rms:Double){
            require(frames>0&&end-through==frames.toLong()&&rms.isFinite()&&rms in 0.0..1.0)
            power+=frames.toDouble()*rms*rms
            last?.let{a->if(rms+a>1e-8&&(rms-a)/(rms+a)>0.20)rises++;boundaries++}
            last=rms;through=end
            if(through-start>=span){flush()}
        }
        private fun flush(){
            if(through==start)return
            rows.put(JSONObject().put("start",start).put("end",through)
                .put("energy",power/(through-start)).put("accentDensity",if(boundaries>0)rises.toDouble()/boundaries else 0.0))
            start=through;power=0.0;rises=0;boundaries=0;last=null
        }
        fun complete(frames:Long):JSONObject{
            require(frames==through&&frames>0);flush()
            return JSONObject().put("policy",POLICY).put("rate",rate).put("frames",frames)
                .put("rows",rows).put("rawAudioReused",false)
        }
    }
    data class Source(val sound:E04Sound,val trajectory:JSONObject,val gain:Double)
    private data class Cell(val first:Long,val end:Long,val energy:Double,val activity:Double)
    private class Profile(source:Source,rate:Int,frames:Long){
        val gain=source.gain
        val identity=JSONObject().put("sound",source.sound.json()).put("gain",gain)
            .put("trajectoryDigest",p.digest(source.trajectory))
        private val cells:List<Cell>
        init{
            require(gain.isFinite()&&gain>=0&&NexusOriginalSongClock.project(source.sound.samples.toLong(),source.sound.rate,rate)==frames)
            val t=source.trajectory;require(t.getString("policy")==POLICY&&t.getInt("rate")==source.sound.rate&&
                t.getLong("frames")==source.sound.samples.toLong()&&!t.getBoolean("rawAudioReused"))
            val rows=t.getJSONArray("rows");require(rows.length()>0)
            var cursor=0L
            val original=List(rows.length()){i->
                val row=rows.getJSONObject(i)
                val cell=Cell(row.getLong("start"),row.getLong("end"),row.getDouble("energy"),row.getDouble("accentDensity"))
                require(cell.first==cursor&&cell.end>cursor&&cell.end<=source.sound.samples.toLong()&&cell.energy.isFinite()&&cell.energy in 0.0..1.0&&
                    cell.activity.isFinite()&&cell.activity in 0.0..1.0)
                cursor=cell.end;cell
            }
            require(cursor==source.sound.samples.toLong())
            cells=original.map{cell->cell.copy(first=NexusOriginalSongClock.project(cell.first,source.sound.rate,rate),
                end=NexusOriginalSongClock.project(cell.end,source.sound.rate,rate))}.filter{it.end>it.first}
            require(cells.isNotEmpty()&&cells.first().first==0L&&cells.last().end==frames)
        }
        fun interval(first:Long,end:Long):Pair<Double,Double>{
            // Seek the coarse cell intersecting the requested window. The
            // model never needs the earlier PCM or scans previous windows.
            var lo=0;var hi=cells.size
            while(lo<hi){val mid=(lo+hi)/2;if(cells[mid].end<=first)lo=mid+1 else hi=mid}
            var energy=0.0;var accentPower=0.0
            while(lo<cells.size&&cells[lo].first<end){
                val cell=cells[lo++];val length=(minOf(cell.end,end)-maxOf(cell.first,first)).coerceAtLeast(0)
                energy+=length*cell.energy;accentPower+=length*cell.energy*cell.activity
            }
            return energy/(end-first) to accentPower/(end-first)
        }
    }
    class Context(sources:List<Source>,private val rate:Int,private val frames:Long){
        private val profiles=sources.map{Profile(it,rate,frames)}
        private val span=rate.toLong()*3L/5L
        val sourceDigest=p.digest(JSONObject().put("policy",POLICY).put("rate",rate).put("frames",frames)
            .put("sources",JSONArray(profiles.map{it.identity})))
        init{require(profiles.isNotEmpty()&&span>=2)}
        fun witness(origin:Long):JSONObject?{
            if(origin<span||origin>frames-span)return null
            fun activity(first:Long,end:Long):Pair<Double,Double>{
                var power=0.0;var accents=0.0
                for(profile in profiles){
                    val v=profile.interval(first,end);val gain2=profile.gain*profile.gain
                    power+=v.first*gain2;accents+=v.second*gain2
                }
                return power to if(power>1e-20)accents/power else 0.0
            }
            val a=activity(origin-span,origin);val z=activity(origin,origin+span)
            fun relative(x:Double,y:Double)=if(x+y>1e-20)((y-x)/(x+y)).coerceIn(-1.0,1.0) else 0.0
            return JSONObject().put("policy",POLICY).put("origin",origin).put("span",span)
                .put("precedingStems",profiles.size).put("energy",(a.first+z.first)*0.5)
                .put("levelChange",relative(sqrt(a.first),sqrt(z.first))).put("accentChange",relative(a.second,z.second))
                .put("evidenceDigest",p.digest(JSONObject().put("sourceDigest",sourceDigest).put("origin",origin)
                    .put("span",span).put("preceding",JSONArray(listOf(a.first,a.second))).put("concurrent",JSONArray(listOf(z.first,z.second)))))
        }
    }
}
