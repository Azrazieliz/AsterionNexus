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
    const val SHARED_RHYTHM="asterion.sound-shared-master-rhythm/1"
    /** A selected common tempo synchronizes only compatible musical layers;
     * differently authored tempo, elapsed sound and explicit bar-memory
     * layers keep their own clocks. Offset is the exact existing mix clock. */
    internal fun sharedOrigins(parts:List<Prepared>,rate:Int,enabled:Boolean):List<Long?>{
        return NexusSharedRhythm.origins(parts.map{part->NexusSharedRhythm.Track(part.layer.startUs,
            part.bpm.takeIf{part.durationUs==null&&!part.layer.direction.barMemory})},rate,enabled)
    }
    data class Layer(val direction:NexusSoundDirectionStore.Direction,val startUs:Long,val level:Double){
        init{require(startUs>=0&&level.isFinite()&&level>=0){"Check layer timing and level."}}
        fun wire()=JSONObject().put("direction",direction.wire()).put("startUs",startUs).put("level",level)
        companion object{
            fun read(row:JSONObject)=Layer(NexusSoundDirectionStore.from(row.getJSONObject("direction")),
                row.getLong("startUs"),row.getDouble("level"))
        }
    }
    data class VoiceLayer(val direction:NexusVoiceDirections.Direction,val startUs:Long,val level:Double){
        init{require(startUs>=0&&level.isFinite()&&level>=0){"Check Voice layer timing and level."}}
        fun wire()=JSONObject().put("direction",direction.wire()).put("startUs",startUs).put("level",level)
        companion object{
            fun read(row:JSONObject)=VoiceLayer(NexusVoiceDirections.from(row.getJSONObject("direction")),row.getLong("startUs"),row.getDouble("level"))
        }
    }
    data class Plan(val producer:String,val revision:String,val project:String,val layers:List<Layer>,
                    val voices:List<VoiceLayer> = emptyList(),val voiceBalance:Boolean=false,val harmonyGain:Double?=null,val harmonyPolicy:String=NexusOriginalHarmony.POLICY,val sharedRhythm:Boolean=false){
        init{
            require(NexusCorpusProtocol.sha.matches(producer)&&NexusCorpusProtocol.sha.matches(revision)&&layers.isNotEmpty()&&layers.size+voices.size>=2){
                "Choose at least two authored layers, including a Sound direction."
            }
            require(voices.all{it.direction.project==project}&&(!voiceBalance||voices.isNotEmpty()))
            require(harmonyGain==null||harmonyGain.isFinite()&&harmonyGain>0.0&&voices.any{it.direction.singingPlan!=null}&&harmonyPolicy in setOf(NexusOriginalHarmony.POLICY,NexusOriginalHarmony.LEGACY_POLICY))
        }
        fun wire()=JSONObject().put("schema",if(harmonyGain!=null)"nexus.layered-sound/3" else if(voices.isEmpty())"nexus.layered-sound/1" else "nexus.layered-sound/2").put("producer",producer)
            .put("revision",revision).put("project",project).put("layers",JSONArray(layers.map{it.wire()})).apply{
                if(voices.isNotEmpty())put("voices",JSONArray(voices.map{it.wire()})).put("voiceBalance",voiceBalance)
                if(harmonyGain!=null)put("harmonyGain",harmonyGain).put("harmonyPolicy",harmonyPolicy)
                if(sharedRhythm)put("sharedRhythmPolicy",SHARED_RHYTHM)
            }
        companion object{
            fun read(row:JSONObject):Plan{
                val schema=row.getString("schema");require(schema in setOf("nexus.layered-sound/1","nexus.layered-sound/2","nexus.layered-sound/3"))
                val layers=row.getJSONArray("layers")
                val voices=if(schema!="nexus.layered-sound/1")row.getJSONArray("voices")else null
                val harmony=if(schema=="nexus.layered-sound/3"){
                    require(row.getString("harmonyPolicy") in setOf(NexusOriginalHarmony.POLICY,NexusOriginalHarmony.LEGACY_POLICY));row.getDouble("harmonyGain")
                }else null
                require(voices==null||voices.length()>0)
                if(row.has("sharedRhythmPolicy"))require(row.getString("sharedRhythmPolicy")==SHARED_RHYTHM)
                return Plan(row.getString("producer"),row.getString("revision"),row.getString("project"),
                    List(layers.length()){Layer.read(layers.getJSONObject(it))},
                    voices?.let{v->List(v.length()){VoiceLayer.read(v.getJSONObject(it))}}?:emptyList(),
                    if(voices!=null)row.getBoolean("voiceBalance")else false,harmony,if(harmony!=null)row.getString("harmonyPolicy")else NexusOriginalHarmony.POLICY,row.has("sharedRhythmPolicy"))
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
    data class Result(val stems:List<NexusIntegratedResults.Saved>,val mix:NexusRetainedSoundMix.Saved,val originalMusicalObservation:JSONObject?=null,val authoredSingerUse:JSONObject?=null,val authoredDuetUse:JSONObject?=null)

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
        val voicePin=if(plan.voices.isEmpty())null else NexusControlAssetWork.general(c,"E06").also{v->
            require(plan.voices.all{it.direction.matches(v,plan.project,it.direction.literal)}){"The selected Voice edition changed. Reopen its saved direction."}
        }
        fun current(){
            signal.throwIfCanceled()
            if(voicePin!=null)require(NexusControlAssetWork.general(c,"E06")==voicePin){"Reopen the current Voice edition."}
            require(NexusControlAssetWork.general(c,"E05")==pin){"Reopen the current Sound edition."}
        }
        current()
        progress("Checking the exact selected directions and clocks…")
        val snapshot=NexusSoundEstimate.inspect(c,pin,null,signal)
        require(snapshot.layout.channels in 1..2&&snapshot.layout.rate in 8000..65535){
            "This edition's sample layout exceeds the current native Sound mixer."
        }
        val prepared=plan.layers.map{prepare(it,snapshot.layout,snapshot.oneCopy)}
        val rhythmOrigins=sharedOrigins(prepared,snapshot.layout.rate,plan.sharedRhythm&&snapshot.layout.sharedRhythm)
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
        val voiceKnowledge=if(voicePin==null)emptyList()else NexusKnowledgeFiles.entries(c,signal).filter{
            NexusVisualKnowledge.accepts(it,"E06")||NexusVoiceArtists.acceptsOrdinary(it,plan.project)
        }
        fun character(layer:VoiceLayer):JSONObject?{
            val sha=layer.direction.character?:return null
            return requireNotNull(voiceKnowledge.singleOrNull{row->row.optString("sha256")==sha&&row.optString("project").let{it.isBlank()||it==plan.project}}){
                "The vocal Knowledge edition selected for this performance changed. Choose an updated Voice direction."
            }.also{NexusKnowledgeFiles.requireStudySelection(c,it)}
        }
        plan.voices.forEach{character(it)}
        val selectedMethods=(prepared.mapNotNull{it.layer.direction.methodologySha}+plan.voices.mapNotNull{it.direction.methodologySha}).toSet()
        val methods=if(selectedMethods.isEmpty())emptyList()else NexusAudioMethodology.choices(c,plan.project,signal)
        fun methodology(sha:String?):JSONObject?=sha?.let{
            requireNotNull(methods.singleOrNull{row->row.optString("sha256")==it}){
                "The exact Methodology selected for a saved direction changed. Choose an updated direction."
            }
        }
        selectedMethods.forEach{methodology(it)}
        retain(c,plan)
        val stems=mutableListOf<NexusIntegratedResults.Saved>()
        val inputs=mutableListOf<NexusRetainedSoundMix.Layer>()
        // Voice owns its pronunciation, exact score and expressive performance.
        // Render or reopen that independent signed edition before Sound so the
        // actual duration can participate in the common sample-clock preflight.
        for((i,layer)in plan.voices.withIndex()){
            current();val selected=checkNotNull(voicePin);val d=layer.direction
            progress("Voice ${i+1}/${plan.voices.size} · rendering the selected performance")
            val saved=NexusVoicePhrases.produce(c,selected,d.event?.line?:d.script,d.seed,d.pauseMs,character(layer),d.listenerText,
                signal,Math.multiplyExact(d.maximumMiB,1L shl 20),project=plan.project,literalText=d.literal&&d.event==null,singingPlan=d.singingPlan,delivery=d.delivery,originalSpeechScript=d.originalScript,ownedArtist=d.ownedArtist,methodology=methodology(d.methodologySha)){status->
                progress("Voice ${i+1}/${plan.voices.size} · $status")
            }
            val sound=E04Sound.approve(c,saved,signal,plan.project)
            require(sound.producer==d.producer&&sound.revision==d.revision&&sound.profile=="E06")
            NexusSoundLibrary.publish(c,saved,signal)
            stems+=saved;inputs+=NexusRetainedSoundMix.Layer(sound,layer.startUs,layer.level)
            if(plan.harmonyGain!=null&&d.singingPlan!=null){
                current();progress("Rendering original lower countervoice · Voice ${i+1}")
                val harmony=NexusVoicePhrases.produce(c,selected,d.script,d.seed,d.pauseMs,character(layer),false,
                    signal,Math.multiplyExact(d.maximumMiB,1L shl 20),project=plan.project,literalText=true,
                    singingPlan=d.singingPlan,backingHarmony=true,backingHarmonyPolicy=plan.harmonyPolicy,ownedArtist=d.ownedArtist,methodology=methodology(d.methodologySha)){status->progress("Countervoice ${i+1} · $status")}
                val extra=E04Sound.approve(c,harmony,signal,plan.project)
                require(extra.producer==sound.producer&&extra.revision==sound.revision&&extra.rate==sound.rate&&extra.samples==sound.samples){
                    "The independently rendered countervoice did not preserve the original score and rest clock."
                }
                NexusSoundLibrary.publish(c,harmony,signal)
                stems+=harmony;inputs+=NexusRetainedSoundMix.Layer(extra,layer.startUs,layer.level*plan.harmonyGain)
            }
        }
        if(inputs.isNotEmpty()){
            val rate=maxOf(snapshot.layout.rate,inputs.maxOf{it.sound.rate})
            val total=(prepared.map{Math.addExact(NexusSampleClock.startFrame(it.layer.startUs,rate),NexusSampleClock.durationFrames(it.frames,snapshot.layout.rate,rate))}+
                inputs.map{Math.addExact(NexusSampleClock.startFrame(it.startUs,rate),NexusSampleClock.durationFrames(it.sound.samples.toLong(),it.sound.rate,rate))}).maxOrNull()!!
            require(total in 1L..minOf(Int.MAX_VALUE.toLong(),(0xffff_ffffL-36)/6)){"The complete Sound and Voice mix exceeds one standard WAV container."}
        }
        for((i,part) in prepared.withIndex()){
            current()
            val d=part.layer.direction
            progress("Layer ${i+1}/${prepared.size} · ${d.title}")
            val saved=NexusArrangement.run(c,pin,part.brief,part.lines,part.bpm,part.beats,part.bars,
                d.seed,artist(part.layer),signal,d.search,part.maximumWave,project=plan.project,
                barMemory=d.barMemory,durationUs=part.durationUs,sharedRhythmOrigin=rhythmOrigins[i],methodology=methodology(d.methodologySha)){status->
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
        return Result(stems,NexusRetainedSoundMix.publish(c,inputs,plan.project,signal,plan.voiceBalance,automaticMaster=true))
    }
}
