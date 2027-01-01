package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Independent original native roles on one musical clock. The role
 * descriptions are creative directions, not known scores or instrument
 * identity labels. Only the exact completed preceding stems' measured
 * noninvertible section envelopes are passed to the next acquired planner. */
internal object NexusOriginalEnsemble{
    const val POLICY="asterion.sound-original-ensemble-context/1"
    private val p=NexusCorpusProtocol
    data class Plan(val brief:String,val roles:List<String>,val bpm:Int,val beats:Int,val bars:Int,val seed:String,val artistSha:String?,val macro:Boolean=true,val lyrics:String?=null,val vocalArtist:Boolean=false,val measuredHarmony:Boolean=true,val musicalContext:JSONObject?=null,val authoredSinger:JSONObject?=null,val authoredDuet:JSONObject?=null,val instrumentalForm:JSONObject?=null,val additionalArtistShas:List<String> = emptyList(),val voiceShas:List<String> = emptyList(),val privateComponents:Boolean=false,val outputDurationUs:Long?=null,val vocaliseScore:String?=null,val pairedVoiceComposition:Boolean=false,val nativeCharacterVoiceShas:List<String> = emptyList()){
        init{require(brief.isNotBlank()&&roles.size>=(if(lyrics==null)2 else 1)&&roles.distinct().size==roles.size&&roles.all{it.isNotBlank()}&&
            bpm>0&&beats>0&&bars>0&&seed.isNotBlank()&&(artistSha==null||p.sha.matches(artistSha))&&
            (lyrics==null||lyrics.isNotBlank()&&macro)&&(!vocalArtist||lyrics!=null&&artistSha!=null))
            require(additionalArtistShas.all(p.sha::matches)&&additionalArtistShas.distinct().size==additionalArtistShas.size&&(artistSha==null||artistSha !in additionalArtistShas))
            require(outputDurationUs==null||outputDurationUs>0&&authoredDuet==null)
            require(vocaliseScore==null||lyrics!=null&&authoredDuet==null&&authoredSinger==null)
            require(!pairedVoiceComposition||voiceShas.size>1&&lyrics!=null&&vocaliseScore==null)
            require(nativeCharacterVoiceShas.distinct().size==nativeCharacterVoiceShas.size&&nativeCharacterVoiceShas.all{it in voiceShas})
            require(voiceShas.all(p.sha::matches)&&voiceShas.distinct().size==voiceShas.size&&
                (voiceShas.isEmpty()||lyrics!=null&&!vocalArtist&&authoredSinger==null&&authoredDuet==null))
            musicalContext?.let{NexusOriginalMusicDirection.checkContext(it);require(artistSha==null)}
            instrumentalForm?.let{require(lyrics==null&&macro&&artistSha==null);NexusOriginalInstrumentalForm.read(it,roles,bars)}
            authoredSinger?.let{NexusOriginalArtistVoice.validateSinger(it);require(lyrics!=null&&artistSha==null&&!vocalArtist)}
            authoredDuet?.let{NexusOriginalDuet.validate(it);val authored=checkNotNull(NexusOriginalMusicDirection.parse(it.getJSONObject("writer").getJSONObject("receipt").getString("text")))
                require(lyrics==it.getString("lyrics")&&artistSha==null&&!vocalArtist&&authoredSinger==null&&p.uuid.matches(seed)&&roles==authored.roles&&bpm==authored.bpm&&beats==authored.beats&&bars==authored.bars)}}
        fun wire()=JSONObject().put("policy",POLICY).put("brief",brief).put("roles",JSONArray(roles)).put("bpm",bpm)
            .put("beats",beats).put("bars",bars).put("seed",seed).put("artistSha",artistSha?:JSONObject.NULL).apply{if(macro)put("macroPolicy",NexusEnsembleMacroTrajectory.POLICY);lyrics?.let{put("lyrics",it)};if(vocalArtist)put("vocalArtist",true);if(lyrics!=null&&measuredHarmony)put("measuredHarmonyPolicy",NexusOriginalSongClock.HARMONY);musicalContext?.let{put("musicalContext",it)};authoredSinger?.let{put("authoredSinger",it)};authoredDuet?.let{put("authoredDuet",it)};instrumentalForm?.let{put("instrumentalForm",it)};if(additionalArtistShas.isNotEmpty())put("additionalArtistShas",JSONArray(additionalArtistShas));if(voiceShas.isNotEmpty())put("voiceShas",JSONArray(voiceShas));if(privateComponents)put("privateComponents",true);outputDurationUs?.let{put("outputDurationUs",it)};vocaliseScore?.let{put("vocaliseScore",JSONObject(it))};if(pairedVoiceComposition)put("pairedVoiceComposition",true);if(nativeCharacterVoiceShas.isNotEmpty())put("nativeCharacterVoiceShas",JSONArray(nativeCharacterVoiceShas))}
        companion object{
            fun read(q:JSONObject):Plan{
                require(q.getString("policy")==POLICY&&(!q.has("macroPolicy")||q.getString("macroPolicy")==NexusEnsembleMacroTrajectory.POLICY)&&(!q.has("measuredHarmonyPolicy")||q.getString("measuredHarmonyPolicy")==NexusOriginalSongClock.HARMONY))
                val roles=q.getJSONArray("roles")
                return Plan(q.getString("brief"),List(roles.length(),roles::getString),q.getInt("bpm"),q.getInt("beats"),
                    q.getInt("bars"),q.getString("seed"),q.optString("artistSha").takeUnless{q.isNull("artistSha")},q.optString("macroPolicy")==NexusEnsembleMacroTrajectory.POLICY,q.optString("lyrics").takeIf{q.has("lyrics")},q.optBoolean("vocalArtist"),q.optString("measuredHarmonyPolicy")==NexusOriginalSongClock.HARMONY,q.optJSONObject("musicalContext"),q.optJSONObject("authoredSinger"),q.optJSONObject("authoredDuet"),q.optJSONObject("instrumentalForm"),q.optJSONArray("additionalArtistShas")?.let{a->(0 until a.length()).map(a::getString)}.orEmpty(),q.optJSONArray("voiceShas")?.let{a->(0 until a.length()).map(a::getString)}.orEmpty(),q.optBoolean("privateComponents"),q.optLong("outputDurationUs").takeIf{it>0},q.optJSONObject("vocaliseScore")?.toString(),q.optBoolean("pairedVoiceComposition"),q.optJSONArray("nativeCharacterVoiceShas")?.let{a->(0 until a.length()).map(a::getString)}.orEmpty())
            }
        }
    }
    private fun prefs(c:Context,pin:NexusPrivateReviewSource.Binding,project:String)=c.getSharedPreferences(
        "nexus-original-ensemble-"+p.digest(pin.sha+"/"+project),Context.MODE_PRIVATE)
    fun resume(c:Context,pin:NexusPrivateReviewSource.Binding,project:String):Plan?=
        prefs(c,pin,project).getString("plan",null)?.let{Plan.read(JSONObject(it))}
    data class Witness(val sound:E04Sound,val sections:JSONArray,val gain:Double,val targetRate:Int=sound.rate)
    /** No raw audio or pitch content used here. Every measured section
     * belongs to an already verified generated WAV; the native branch proof
     * binds a digest of the exact preceding source rows and gains. */
    fun companion(witnesses:List<Witness>,ends:LongArray):JSONArray{
        require(witnesses.isNotEmpty()&&ends.isNotEmpty())
        return JSONArray(ends.indices.map{i->
            val first=if(i==0)0L else ends[i-1]
            var energy=0.0;var direction=0.0;val occupancy=DoubleArray(3)
            val evidence=JSONArray()
            for(w in witnesses){
                val row=w.sections.getJSONObject(i)
                require(w.sections.length()==ends.size&&NexusOriginalSongClock.project(w.sound.samples.toLong(),w.sound.rate,w.targetRate)==ends.last()&&row.getInt("section")==i&&
                    row.getLong("start")==first&&row.getLong("end")==ends[i]&&p.sha.matches(row.getString("pcmSha256")))
                val rms=row.getDouble("rms");val dynamics=row.getDouble("relativeDynamics")
                require(rms.isFinite()&&rms in 0.0..1.0&&dynamics.isFinite()&&dynamics in -1.0..1.0&&w.gain.isFinite()&&w.gain>=0)
                val weight=rms*rms*w.gain*w.gain
                energy+=weight;direction+=weight*dynamics
                row.optJSONArray("observedTimbreBandFrames")?.let{a->
                    require(a.length()==4)
                    val observed=LongArray(4){j->a.getLong(j).also{require(it>=0)}}
                    val total=observed.fold(0L){sum,value->Math.addExact(sum,value)};require(total<=ends[i]-first)
                    for(j in 0..2)occupancy[j]+=weight*(observed[j]+observed[3]/3.0)/(ends[i]-first).toDouble()
                }
                evidence.put(JSONObject().put("sound",w.sound.json()).put("section",row).put("gain",w.gain))
            }
            require(energy.isFinite())
            JSONObject().put("policy",POLICY).put("section",i).put("occupiedEnergy",energy)
                .put("relativeDynamics",if(energy>0) (direction/energy).coerceIn(-1.0,1.0) else 0.0)
                .put("evidenceDigest",p.digest(JSONObject().put("sources",evidence))).put("precedingStems",witnesses.size).apply{
                    val mass=occupancy.sum();if(mass>0)put("bandOccupancy",JSONArray(occupancy.map{it/mass}))
                }
        })
    }
    /** Freeze acquired companion decisions before synthesis; retrying a job
     * cannot silently redraw the score or change an old unison recording. */
    private fun companionComposition(c:Context,voice:NexusPrivateReviewSource.Binding,project:String,seed:String,lyrics:String,
                                     first:String,signal:CancellationSignal,progress:(String)->Unit):String? {
        val key=p.digest(JSONObject().put("voice",voice.sha).put("revision",voice.revision).put("project",project)
            .put("seed",seed).put("first",p.digest(JSONObject(first))).put("lyrics",p.digest(lyrics)))
        val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-original-companion/$key")
        require(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdirs()))
        val file=AtomicFile(File(dir,"composition.signed"))
        val retained=NexusPhoneReview.load(file,Int.MAX_VALUE.toLong(),true)
        val wire=retained?:JSONObject().put("key",key).put("composition",NexusOriginalSingingPlan.composeCompanion(c,voice,lyrics,first,signal,progress)?.let(::JSONObject)?:JSONObject.NULL).also{
            val size=p.utf8(it.toString()).size
            require(NexusJournalWire.admitLocal(size.toLong(),3));signal.throwIfCanceled()
            NexusPhoneReview.save(file,it,Math.addExact(Math.multiplyExact(size,2),4096))
        }
        require(wire.getString("key")==key)
        val composition=wire.optJSONObject("composition")?:return null
        val original=JSONObject(first).getJSONArray("phrases")
        val companion=composition.getJSONArray("phrases")
        require(original.length()==companion.length())
        for(i in 0 until original.length()){
            val a=original.getJSONObject(i);val b=companion.getJSONObject(i);val proof=b.getJSONObject("originalPairedScore")
            require(a.getString("text")==b.getString("text")&&a.getLong("frames")==b.getLong("frames")&&proof.getString("policy")==NexusOriginalParallelSong.ACQUIRED_POLICY)
            NexusOriginalParallelSong.validatePair(a,b,proof)
        }
        return p.canonical(composition).also{NexusOriginalSingingPlan.read(it,lyrics,voice.sha,voice.revision)}
    }
    fun run(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,plan:Plan,signal:CancellationSignal,
            verifyOriginalMaster:Boolean=false,progress:(String)->Unit):NexusLayeredSound.Result{
        require(pin.profile=="E05"&&pin.kind=="integrated")
        fun current(){signal.throwIfCanceled();require(NexusControlAssetWork.general(c,"E05")==pin){"Reopen current Sound edition."}}
        current()
        val snapshot=NexusSoundEstimate.inspect(c,pin,null,signal);val layout=snapshot.layout
        require(layout.acousticGoal&&layout.harmonicGoal&&layout.wholeForm&&(plan.lyrics!=null||layout.sharedRhythm)&&layout.channels in 1..2){
            "This Sound edition does not yet expose acquired whole-form ensemble conditioning. Refresh the native edition."
        }
        val artist=plan.artistSha?.let{sha->requireNotNull(NexusVisualKnowledge.list(c,"E05",signal).singleOrNull{
            it.optString("sha256")==sha&&it.optString("project").let{v->v.isBlank()||v==project}
        }){"The selected Artist revision changed. Choose it again."}.also{NexusKnowledgeFiles.requireStudySelection(c,it)}}
        val extraArtists=if(plan.additionalArtistShas.isEmpty())emptyList()else{
            val rows=NexusVisualKnowledge.list(c,"E05",signal)
            plan.additionalArtistShas.map{sha->requireNotNull(rows.singleOrNull{
                it.optString("sha256")==sha&&it.optString("project").let{v->v.isBlank()||v==project}
            }){"An additional Artist edition is unavailable. Reopen its exact selection."}.also{NexusKnowledgeFiles.requireStudySelection(c,it)}}
        }
        val identityGuidance=plan.musicalContext?.let{context->
            require(context.getJSONObject("definition").getString("project")==project)
            NexusOriginalMusicDirection.guidance(context)
        }.orEmpty()
        val briefs=plan.roles.map{role->"${plan.brief}$identityGuidance\nIndependent ensemble part: $role. Share the whole arrangement's ${if(plan.lyrics==null)"tempo" else "performed vocal clock"} and form; leave space for the other parts."}
        briefs.forEach{layout.checkText(it,listOf(listOf("Original acoustic ensemble part")))}
        // Preserve the instrumental plan's exact old clock. A sung song
        // instead renders the acquired Voice first, then uses its performed
        // phrase/rest clock and measured activity, not an independent tempo.
        check(prefs(c,pin,project).edit().putString("plan",plan.wire().toString()).commit())
        val performedOverlap=mutableListOf<Pair<Long,Long>>()
        val vocalParts=plan.lyrics?.let{lyrics->
            val voice=NexusControlAssetWork.general(c,"E06")
            val singer=if(plan.vocalArtist)requireNotNull(NexusKnowledgeFiles.entries(c,signal).singleOrNull{
                it.optString("sha256")==plan.artistSha&&NexusVoiceArtists.accepts(it,project)
            }){"The selected Artist has no compatible authorized vocal package."}else null
            val selectedVoices=if(plan.voiceShas.isEmpty())listOf(singer)else{
                val entries=NexusKnowledgeFiles.entries(c,signal)
                plan.voiceShas.map{sha->requireNotNull(entries.singleOrNull{
                    it.optString("sha256")==sha&&it.optString("project").let{v->v.isBlank()||v==project}&&
                        (NexusVisualKnowledge.accepts(it,"E06")||NexusVoiceArtists.accepts(it,project)||sha in plan.nativeCharacterVoiceShas&&NexusVoiceArtists.acceptsOrdinary(it,project))
                }){"The selected voice revision is unavailable."}.also{NexusKnowledgeFiles.requireStudySelection(c,it)}}
            }
            val performances=mutableListOf<NexusOriginalSongClock.Performance>()
            for((index,row) in selectedVoices.withIndex()){
                current()
                val nativeCharacter=row?.optString("sha256")?.let{it in plan.nativeCharacterVoiceShas}==true
                if(nativeCharacter)require(row!=null&&row.optString("profile")=="K01"&&NexusVoiceArtists.acceptsOrdinary(row,project)){
                    "The retained Character vocal law is unavailable; no surrogate singer was selected."
                }
                val owned=if(plan.voiceShas.isEmpty())plan.vocalArtist else nativeCharacter||row?.let{NexusVoiceArtists.accepts(it,project)}==true
                val seed=p.digest(plan.seed+"/voice"+if(index==0)"" else "/$index")
                val first=performances.firstOrNull()?.composition
                val independent=if(plan.pairedVoiceComposition&&first!=null)companionComposition(c,voice,project,seed,lyrics,first,signal,progress)else null
                val result=NexusOriginalSongClock.produce(c,voice,lyrics,row,owned,
                    seed,project,layout.rate,plan.measuredHarmony,signal,
                    authoredSinger=plan.authoredSinger,correctOriginalPerformance=verifyOriginalMaster,authoredDuet=plan.authoredDuet,
                    originalInitiative=plan.authoredDuet?.let{plan.seed},sharedComposition=independent?:first?:plan.vocaliseScore,
                    privateComponent=plan.privateComponents,progress=progress)
                performances.firstOrNull()?.let{prior->
                    require(result.clock.rate==prior.clock.rate&&result.clock.ends.contentEquals(prior.clock.ends)){
                        "Selected voices did not realize the shared singing clock exactly. The performances were retained privately; no incomplete mix was published."
                    }
                    if(independent!=null){
                        val a=NexusOriginalSingingPlan.read(checkNotNull(first),lyrics,voice.sha,voice.revision)
                        val b=NexusOriginalSingingPlan.read(independent,lyrics,voice.sha,voice.revision)
                        val sourceEnd=LongArray(b.evidence.size);var end=0L
                        b.evidence.forEachIndexed{i,q->end=Math.addExact(end,q.getLong("frames"));sourceEnd[i]=end}
                        val observedA=NexusSingingDeliveryReadback.observe(c,prior.saved,a,p.digest(lyrics),signal)
                        val observedB=NexusSingingDeliveryReadback.observe(c,result.saved,b,p.digest(lyrics),signal)
                        val observed=NexusOriginalParallelSong.actualIntervals(observedA,observedB,sourceEnd,BooleanArray(sourceEnd.size){true})
                        for(i in 0 until observed.length()){
                            val interval=observed.getJSONObject(i)
                            val firstFrame=NexusOriginalSongClock.project(interval.getLong("first"),observedA.rate,layout.rate)
                            val lastFrame=NexusOriginalSongClock.project(interval.getLong("end"),observedA.rate,layout.rate)
                            if(lastFrame>firstFrame)performedOverlap+=firstFrame to lastFrame
                        }
                    }
                }
                performances+=result
            }
            performances
        }.orEmpty()
        val vocal=vocalParts.firstOrNull()
        val songClock=vocal?.clock
        val form=plan.instrumentalForm?.let{NexusOriginalInstrumentalForm.read(it,plan.roles,plan.bars)}
        val baseClock=if(songClock!=null)NexusSoundEstimate.partitionedSpace(layout,songClock.frames,songClock.ends.size,snapshot.oneCopy)
            else NexusSoundEstimate.space(layout,1,plan.bpm,plan.beats,plan.bars,false,snapshot.oneCopy)
        val ends=songClock?.ends?:form?.ends(layout.rate,plan.bpm,plan.beats,plan.bars,baseClock.frames)
            ?:NexusSoundAutoSections.musical(baseClock.frames,layout.rate,plan.bpm,plan.beats,plan.bars)
        val clock=if(form!=null)NexusSoundEstimate.partitionedSpace(layout,baseClock.frames,ends.size,snapshot.oneCopy)else baseClock
        val maximum=maxOf(1L shl 20,clock.minimumMiB shl 20)
        val identity=p.digest(JSONObject().put("producer",pin.sha).put("revision",pin.revision).put("project",project).put("plan",plan.wire()))

        val stems=mutableListOf<NexusIntegratedResults.Saved>();val observations=mutableListOf<Witness>();val inputs=mutableListOf<NexusRetainedSoundMix.Layer>()
        val trajectories=mutableListOf<NexusEnsembleMacroTrajectory.Source>()
        // All roles use the common sample clock. Equal base gain avoids
        // assigning foreground priority to a particular named instrument.
        val level=1.0/kotlin.math.sqrt((plan.roles.size+vocalParts.size).toDouble())
        vocalParts.forEach{
            // The component remains an exact private native project result.
            // Publish only the finished mix as the ordinary Gallery work.
            stems+=it.saved;inputs+=NexusRetainedSoundMix.Layer(it.sound,0,level)
            observations+=Witness(it.sound,it.sections,level,layout.rate)
            trajectories+=NexusEnsembleMacroTrajectory.Source(it.sound,it.trajectory,level)
        }
        for(i in plan.roles.indices){
            current();progress("Part ${i+1}/${plan.roles.size} · ${plan.roles[i]}")
            val support=if(observations.isEmpty())null else companion(observations,ends)
            val trajectory=if(plan.macro&&trajectories.isNotEmpty())NexusEnsembleMacroTrajectory.Context(trajectories,layout.rate,clock.frames)else null
            val roleForm=form?.let{f->JSONArray(ends.indices.map{section->f.context(i,section,ends,layout.rate,observations)})}
            val saved=NexusArrangement.run(c,pin,briefs[i],listOf("Original acoustic ensemble part"),plan.bpm,plan.beats,plan.bars,
                p.digest("$identity/role/$i"),artist,signal,maximumWave=maximum,project=project,autoGoal=true,
                sharedRhythmOrigin=if(songClock==null)0L else null,durationUs=songClock?.micros,harmonicGoal=true,wholeForm=true,
                ensembleCompanions=support,timbreGoal=layout.timbreGoal,ensembleMacro=plan.macro,ensembleTrajectory=trajectory,songClock=songClock,originalRoleContexts=roleForm,additionalArtists=extraArtists,privateComponent=plan.privateComponents){status->
                    progress("Part ${i+1}/${plan.roles.size} · $status")
                }
            val sound=E04Sound.approve(c,saved,signal,project)
            require(sound.samples.toLong()==clock.frames&&sound.rate==layout.rate&&sound.channels==layout.channels&&
                sound.producer==pin.sha&&sound.revision==pin.revision)
            val file=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,saved)).second
            val receipt=File(file.parentFile,"receipt.json")
            require(receipt.canonicalFile==receipt&&receipt.isFile&&receipt.length() in 1..NexusJournalWire.residentLimit(8).toLong())
            val result=JSONObject(receipt.readText()).getJSONObject("nativeResult")
            require(result.getString("waveSha256")==saved.sha&&result.getString("revision")==pin.revision)
            if(plan.musicalContext!=null)require(result.getString("brief")==briefs[i]){"Original musical context not bound to retained arrangement"}
            if(support!=null)for(j in 0 until support.length())require(p.same(
                result.getJSONArray("ensembleCompanions").getJSONObject(j),support.getJSONObject(j)))
            if(roleForm!=null)require(p.canonical(roleForm)==p.canonical(result.getJSONArray("originalRoleContexts"))&&
                result.getJSONArray("acquiredAcousticGoals").length()==roleForm.length()&&result.getJSONObject("actualOriginalRoleContext").getBoolean("allSectionsConditioned")&&
                result.getJSONObject("actualOriginalRoleContext").getString("contextDigest")==p.digest(JSONObject().put("contexts",roleForm)))
            val outcome=result.getJSONObject("actualAcousticSectionOutcomes")
            require(outcome.getString("policy")==NexusSoundSectionFeedback.POLICY&&
                outcome.getLong("actualSampleFrames")==clock.frames&&!outcome.getBoolean("rawAudioReused"))
            val sections=outcome.getJSONArray("sections");require(sections.length()==ends.size)
            observations+=Witness(sound,sections,level)
            if(plan.macro)trajectories+=NexusEnsembleMacroTrajectory.Source(sound,outcome.getJSONObject("ensembleMacroTrajectory"),level)
            // Validate all exact section clocks before retaining another role.
            companion(observations,ends)
            stems+=saved;inputs+=NexusRetainedSoundMix.Layer(sound,0,level)
        }
        current();progress("Mixing all original parts on their common sample clock…")
        val mix=NexusRetainedSoundMix.publish(c,inputs,project,signal,voiceBalance=vocal!=null,automaticMaster=true,verifyOriginalMaster=verifyOriginalMaster||plan.authoredDuet!=null||performedOverlap.isNotEmpty(),requireCleanOriginal=verifyOriginalMaster||plan.authoredDuet!=null||performedOverlap.isNotEmpty(),requiredAudibleSpans=if(plan.outputDurationUs==null)performedOverlap else emptyList(),targetDurationUs=plan.outputDurationUs)
        val duetUse=vocal?.authoredDuetUse?.let{proof->
            val exact=checkNotNull(plan.authoredDuet);val focused=checkNotNull(vocal)
            require(proof.getString("duet")==p.digest(exact)&&proof.getString("waveSha256")==focused.saved.sha&&focused.clock.frames==clock.frames&&
                inputs.first().sound.sha==focused.sound.sha&&inputs.first().startUs==0L&&inputs.all{it.level>0.0})
            val actual=NexusRetainedSoundMix.timeline(inputs)
            require(mix.item.length==Math.addExact(44L,Math.multiplyExact(actual.frames,6L)))
            p.copy(proof).put("mixSha256",mix.item.sha256).put("actualMixFrames",actual.frames).put("actualMixRate",actual.rate)
                .put("performedClock",p.digest(focused.clock.wire())).put("backingClockFrames",clock.frames)
                .put("layerRoster",p.digest(JSONObject().put("layers",JSONArray(inputs.map{JSONObject().put("source",it.sound.sha).put("startUs",it.startUs).put("level",it.level)}))))
        }
        val measured=plan.musicalContext?.let{NexusOriginalMusicDirection.observe(companion(observations,ends),ends,mix.item.sha256,p.digest(plan.wire()))}
        return NexusLayeredSound.Result(stems,mix,measured,vocal?.authoredSingerUse,duetUse)
    }
}
