package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** Production orchestration for independently selected, already authored
 * Sound directions. Each layer uses the same admitted E05 renderer as its
 * ordinary standalone run; it is not a decomposition of a mixed recording.
 * Reopening the exact plan reuses its native retained windows and results. */
internal object NexusLayeredSound {
    data class Layer(val direction:NexusSoundDirectionStore.Direction,val startUs:Long,val level:Double){
        init{require(startUs>=0&&level.isFinite()&&level>=0){"Check layer timing and level."}}
        fun wire()=JSONObject().put("direction",direction.wire()).put("startUs",startUs).put("level",level)
        companion object{
            fun read(row:JSONObject)=Layer(NexusSoundDirectionStore.from(row.getJSONObject("direction")),
                row.getLong("startUs"),row.getDouble("level"))
        }
    }
    data class Plan(val producer:String,val revision:String,val project:String,val layers:List<Layer>){
        init{require(NexusCorpusProtocol.sha.matches(producer)&&NexusCorpusProtocol.sha.matches(revision)&&layers.size>=2){
            "Choose at least two authored Sound layers."
        }}
        fun wire()=JSONObject().put("schema","nexus.layered-sound/1").put("producer",producer)
            .put("revision",revision).put("project",project).put("layers",JSONArray(layers.map{it.wire()}))
        companion object{
            fun read(row:JSONObject):Plan{
                require(row.getString("schema")=="nexus.layered-sound/1")
                val layers=row.getJSONArray("layers")
                return Plan(row.getString("producer"),row.getString("revision"),row.getString("project"),
                    List(layers.length()){Layer.read(layers.getJSONObject(it))})
            }
        }
    }
    internal data class Prepared(val layer:Layer,val brief:String,val lines:List<String>,val bpm:Int,
                                 val beats:Int,val bars:Int,val durationUs:Long?,val maximumWave:Long,val frames:Long)
    internal fun prepare(layer:Layer,layout:NexusSoundEstimate.Edition,oneCopy:Boolean):Prepared{
        val direction=layer.direction
        val brief=direction.brief.trim()
        require(brief.isNotEmpty()&&direction.seed.isNotBlank()){"The saved direction or seed is empty."}
        val score=NexusSoundEstimate.taskScore(true,brief,direction.sections)
        require(score.problem==null&&score.score.isNotBlank()){score.problem?:"Choose a complete Sound direction."}
        val lines=NexusSoundEstimate.lines(score.score)
        val time=if(direction.elapsed)NexusSoundEstimate.parseDuration(direction.seconds)else null
        val (bpm,beats,bars)=if(time!=null)listOf(120,4,1)
            else listOf(direction.tempo,direction.beats,direction.bars).map{it.trim().toInt()}
        require(!direction.barMemory||time==null&&bars>=2){"Bar memory belongs to a musical clock with at least two bars."}
        val phrases=if(time!=null)NexusSoundEstimate.choices(lines) else NexusSoundEstimate.sections(lines,bpm,beats,bars)
        layout.checkText(brief,phrases)
        val space=if(time!=null)NexusSoundEstimate.durationSpace(layout,lines.size,time,oneCopy)
            else NexusSoundEstimate.space(layout,lines.size,bpm,beats,bars,direction.barMemory,oneCopy)
        val limit=maxOf(1L shl 20,space.minimumMiB shl 20)
        require(limit<=1L shl 32){"This layer exceeds the supported WAV container."}
        return Prepared(layer,brief,lines,bpm,beats,bars,time,limit,space.frames)
    }
    data class Result(val stems:List<NexusIntegratedResults.Saved>,val mix:NexusRetainedSoundMix.Saved)

    private fun prefs(c:Context,project:String)=c.getSharedPreferences(
        "nexus-layered-sound-"+NexusCorpusProtocol.digest(project),Context.MODE_PRIVATE)
    fun resume(c:Context,pin:NexusPrivateReviewSource.Binding,project:String):Plan?{
        val json=prefs(c,project).getString("lastPlan",null)?:return null
        return Plan.read(JSONObject(json)).takeIf{it.producer==pin.sha&&it.revision==pin.revision&&it.project==project}
    }
    private fun retain(c:Context,plan:Plan){
        check(prefs(c,plan.project).edit().putString("lastPlan",plan.wire().toString()).commit()){
            "Could not retain the exact layered production plan."
        }
    }
    fun run(c:Context,pin:NexusPrivateReviewSource.Binding,plan:Plan,signal:CancellationSignal,
            progress:(String)->Unit):Result{
        require(pin.kind=="integrated"&&pin.profile=="E05"&&pin.sha==plan.producer&&pin.revision==plan.revision)
        fun current(){
            signal.throwIfCanceled()
            require(NexusControlAssetWork.general(c,"E05")==pin){"Reopen the current Sound edition."}
        }
        current()
        progress("Checking the exact selected directions and clocks…")
        val snapshot=NexusSoundEstimate.inspect(c,pin,null,signal)
        require(snapshot.layout.channels in 1..2&&snapshot.layout.rate in 8000..65535){
            "This edition's sample layout exceeds the current native Sound mixer."
        }
        val prepared=plan.layers.map{prepare(it,snapshot.layout,snapshot.oneCopy)}
        // Preflight the actual aggregate clock. No layer is shortened to make
        // the other layers fit; offsets are what the owner explicitly chose.
        val total=prepared.maxOf{Math.addExact(NexusSampleClock.startFrame(it.layer.startUs,snapshot.layout.rate),it.frames)}
        require(total in 1L..minOf(Int.MAX_VALUE.toLong(),(0xffff_ffffL-36)/6)){"The complete mix exceeds one standard WAV container."}
        val artists=NexusVisualKnowledge.list(c,"E05",signal)
        fun artist(layer:Layer):JSONObject?{
            val sha=layer.direction.artistSha?:return null
            return requireNotNull(artists.singleOrNull{row->row.optString("sha256")==sha&&
                row.optString("project").let{it.isBlank()||it==plan.project}}){
                "The Artist edition selected for ${layer.direction.title} changed. Choose an updated direction."
            }.also{NexusKnowledgeFiles.requireStudySelection(c,it)}
        }
        // Every pinned Artist must be available before preparing any layer.
        prepared.forEach{artist(it.layer)}
        retain(c,plan)
        val stems=mutableListOf<NexusIntegratedResults.Saved>()
        val inputs=mutableListOf<NexusRetainedSoundMix.Layer>()
        for((i,part) in prepared.withIndex()){
            current()
            val d=part.layer.direction
            progress("Layer ${i+1}/${prepared.size} · ${d.title}")
            val saved=NexusArrangement.run(c,pin,part.brief,part.lines,part.bpm,part.beats,part.bars,
                d.seed,artist(part.layer),signal,d.search,part.maximumWave,project=plan.project,
                barMemory=d.barMemory,durationUs=part.durationUs){status->
                progress("Layer ${i+1}/${prepared.size} · $status")
            }
            val sound=E04Sound.approve(c,saved,signal,plan.project)
            require(sound.rate==snapshot.layout.rate&&sound.samples.toLong()==part.frames){
                "The retained layer does not match its planned sample clock."
            }
            // The independently retained layer is delivered before the
            // master, so the ordinary Library can link both exact originals.
            progress("Layer ${i+1}/${prepared.size} · saving its separate Library recording")
            NexusSoundLibrary.publish(c,saved,signal)
            stems+=saved;inputs+=NexusRetainedSoundMix.Layer(sound,part.layer.startUs,part.layer.level)
        }
        current()
        progress("Mixing the independently retained Sound layers…")
        return Result(stems,NexusRetainedSoundMix.publish(c,inputs,plan.project,signal))
    }
}
