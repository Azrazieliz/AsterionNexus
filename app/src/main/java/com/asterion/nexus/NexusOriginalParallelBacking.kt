package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.math.sqrt

/** Actual E05 accompaniment of an already performed original two-voice
 * song. Independent native arrangement parts receive both exact completed
 * singers' measured section activity and retained macro context, on their
 * common rational sample clock. No remixed reference score, fixed chords
 * or copied audio condition. Existing a-cappella attempts are not changed. */
internal object NexusOriginalParallelBacking {
    const val POLICY="nexus.original-parallel-ensemble-backing/1"
    private val p=NexusCorpusProtocol
    data class Delivered(val stems:List<NexusIntegratedResults.Saved>,val layers:List<NexusRetainedSoundMix.Layer>,val proof:JSONObject)
    data class Activity(val sections:JSONArray,val trajectory:JSONObject)
    private fun measure(c:Context,sound:E04Sound,sourceEnds:LongArray,targetEnds:LongArray,signal:CancellationSignal,project:String):Activity{
        require(sourceEnds.size==targetEnds.size&&sourceEnds.last()==sound.samples.toLong())
        val wave=sound.source(c,signal,project)
        val trajectory=NexusEnsembleMacroTrajectory.Observer(sound.rate)
        val sections=JSONArray();var first=0L;var outFirst=0L
        RandomAccessFile(wave,"r").use{pcm->
            pcm.seek(44L)
            val stride=Math.multiplyExact(3,sound.channels)
            val step=maxOf(1,sound.rate/50);val bytes=ByteArray(Math.multiplyExact(step,stride))
            for((i,end)in sourceEnds.withIndex()){
                require(end>first&&targetEnds[i]>outFirst)
                val sha=MessageDigest.getInstance("SHA-256")
                var at=first;var total=0.0;var early=0.0;var late=0.0;var earlyN=0L;var lateN=0L
                val middle=first+(end-first)/2
                while(at<end){
                    signal.throwIfCanceled()
                    val n=minOf(step.toLong(),end-at).toInt()
                    pcm.readFully(bytes,0,n*stride);sha.update(bytes,0,n*stride)
                    var cell=0.0
                    for(t in 0 until n){
                        var power=0.0
                        for(ch in 0 until sound.channels){
                            val k=t*stride+3*ch;val code=(bytes[k].toInt() and 255) or ((bytes[k+1].toInt() and 255) shl 8) or (bytes[k+2].toInt() shl 16)
                            val sample=code/8388608.0;power+=sample*sample
                        }
                        power/=sound.channels;cell+=power
                        if(at+t<middle){early+=power;earlyN++}else{late+=power;lateN++}
                    }
                    at+=n;total+=cell;trajectory.cell(at,n,sqrt(cell/n))
                }
                val a=if(earlyN>0)sqrt(early/earlyN)else 0.0;val z=if(lateN>0)sqrt(late/lateN)else 0.0
                sections.put(JSONObject().put("section",i).put("start",outFirst).put("end",targetEnds[i])
                    .put("sourceStart",first).put("sourceEnd",end).put("pcmSha256",p.hex(sha.digest()))
                    .put("rms",sqrt(total/(end-first))).put("relativeDynamics",if(a+z>1e-10)(z-a)/(z+a)else 0.0))
                first=end;outFirst=targetEnds[i]
            }
            require(first==sound.samples.toLong()&&pcm.filePointer==44L+Math.multiplyExact(first,stride.toLong()))
        }
        return Activity(sections,trajectory.complete(first))
    }
    fun produce(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,source:JSONObject,voiceLayers:List<NexusRetainedSoundMix.Layer>,
                sourceEnds:LongArray,signal:CancellationSignal,key:String):Delivered{
        require(voiceLayers.size==2&&voiceLayers.map{it.sound.sha}.distinct().size==2&&voiceLayers.all{it.sound.profile=="E06"&&it.startUs==0L}&&
            voiceLayers.map{it.sound.rate}.distinct().size==1&&voiceLayers.all{it.sound.samples.toLong()==sourceEnds.last()})
        fun current(){signal.throwIfCanceled();require(NexusControlAssetWork.general(c,"E05")==pin)}
        current()
        val role=source.getJSONObject("roleSource")
        val authored=role.getJSONObject("writer").getJSONObject("receipt").getString("text")
        val arrangement=checkNotNull(NexusOriginalMusicDirection.parse(authored))
        val snapshot=NexusSoundEstimate.inspect(c,pin,null,signal);val layout=snapshot.layout
        require(layout.acousticGoal&&layout.harmonicGoal&&layout.wholeForm&&layout.channels in 1..2)
        val sourceRate=voiceLayers.first().sound.rate
        val ends=sourceEnds.map{NexusOriginalSongClock.project(it,sourceRate,layout.rate)}.toLongArray()
        val level=1.0/sqrt(2.0+arrangement.roles.size)
        val inputs=voiceLayers.map{it.copy(level=level)}.toMutableList()
        val witnesses=ArrayList<NexusOriginalEnsemble.Witness>();val trajectories=ArrayList<NexusEnsembleMacroTrajectory.Source>()
        val actualSources=JSONArray()
        for(layer in inputs){
            val observed=measure(c,layer.sound,sourceEnds,ends,signal,project)
            witnesses+=NexusOriginalEnsemble.Witness(layer.sound,observed.sections,level,layout.rate)
            trajectories+=NexusEnsembleMacroTrajectory.Source(layer.sound,observed.trajectory,level)
            actualSources.put(JSONObject().put("sound",layer.sound.json()).put("sections",p.digest(JSONObject().put("rows",observed.sections)))
                .put("trajectory",p.digest(observed.trajectory)))
        }
        val clock=NexusOriginalSongClock.Clock(ends,layout.rate,JSONObject().put("policy",POLICY).put("sources",actualSources)
            .put("sourcePhraseEnds",JSONArray(sourceEnds.toList())).put("sourceRate",sourceRate).put("sourceFrames",sourceEnds.last())
            .put("claimsMusicalQuality",false))
        require(NexusSampleClock.elapsedEnds(layout.rate,1,clock.micros).last()==clock.frames)
        val space=NexusSoundEstimate.partitionedSpace(layout,clock.frames,ends.size,snapshot.oneCopy)
        val maximum=maxOf(1L shl 20,space.minimumMiB shl 20)
        val outputs=ArrayList<NexusIntegratedResults.Saved>();val proof=JSONArray()
        for((i,part) in arrangement.roles.withIndex()){
            current()
            val brief="Original performed two-voice arrangement: ${arrangement.name}. ${arrangement.character}. Independent instrumental/acoustic part: $part. Both actual singers already establish section timing; develop a fresh expressive accompaniment."
            layout.checkText(brief,listOf(listOf("Original parallel ensemble part")))
            val support=NexusOriginalEnsemble.companion(witnesses,ends)
            val trajectory=NexusEnsembleMacroTrajectory.Context(trajectories,layout.rate,clock.frames)
            val saved=NexusArrangement.run(c,pin,brief,listOf("Original parallel ensemble part"),arrangement.bpm,arrangement.beats,arrangement.bars,
                p.digest("$key/accompaniment/$i"),null,signal,maximumWave=maximum,project=project,autoGoal=true,
                durationUs=clock.micros,harmonicGoal=true,wholeForm=true,ensembleCompanions=support,timbreGoal=layout.timbreGoal,
                ensembleMacro=true,ensembleTrajectory=trajectory,songClock=clock){}
            current()
            val sound=E04Sound.approve(c,saved,signal,project)
            require(sound.samples.toLong()==clock.frames&&sound.rate==layout.rate&&sound.producer==pin.sha&&sound.revision==pin.revision)
            val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,saved.id));val digest=p.hex(MessageDigest.getInstance("SHA-256").digest(raw))
            val observed=NexusIntegratedResults.evolutionReceipt(c,saved.id,digest,signal).getJSONObject("nativeResult")
            require(observed.getString("waveSha256")==saved.sha&&observed.getString("revision")==pin.revision&&
                p.same(observed.getJSONObject("performedSongClock"),clock.wire())&&observed.getString("ensembleMacroSourceDigest")==trajectory.sourceDigest&&observed.getJSONArray("ensembleCompanions").length()==support.length())
            for(j in 0 until support.length())require(p.same(support.getJSONObject(j),observed.getJSONArray("ensembleCompanions").getJSONObject(j)))
            val outcome=observed.getJSONObject("actualAcousticSectionOutcomes")
            require(outcome.getString("policy")==NexusSoundSectionFeedback.POLICY&&outcome.getLong("actualSampleFrames")==clock.frames&&!outcome.getBoolean("rawAudioReused"))
            val sections=outcome.getJSONArray("sections");require(sections.length()==ends.size&&(0 until sections.length()).any{sections.getJSONObject(it).getDouble("rms")>0.0}&&inputs.none{it.sound.sha==sound.sha})
            val nextTrajectory=outcome.getJSONObject("ensembleMacroTrajectory")
            witnesses+=NexusOriginalEnsemble.Witness(sound,sections,level)
            trajectories+=NexusEnsembleMacroTrajectory.Source(sound,nextTrajectory,level)
            NexusOriginalEnsemble.companion(witnesses,ends)
            outputs+=saved;inputs+=NexusRetainedSoundMix.Layer(sound,0L,level)
            proof.put(JSONObject().put("role",part).put("source",saved.sha).put("receipt",digest)
                .put("companions",p.digest(JSONObject().put("rows",support))).put("trajectoryContext",trajectory.sourceDigest))
        }
        val mixClock=NexusRetainedSoundMix.timeline(inputs)
        require(mixClock.frames==NexusOriginalSongClock.project(sourceEnds.last(),sourceRate,mixClock.rate)){"Cannot align native backing and both voices to an exact final common clock"}
        return Delivered(outputs,inputs,JSONObject().put("policy",POLICY).put("clock",clock.wire()).put("actualInstrumentalParts",proof)
            .put("independentQualityAccepted",false))
    }
}
