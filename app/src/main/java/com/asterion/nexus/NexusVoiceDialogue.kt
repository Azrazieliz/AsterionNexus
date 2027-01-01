package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/** Actual sequential native dialogue, separate compact acoustic state for
 * each actor and literal preceding dialogue context for the shared encoder.
 * The global PCM clock never substitutes an interlocutor's audio for an
 * actor's own history. No identity claim or external voice model. */
internal object NexusVoiceDialogue{
    private val p=NexusCorpusProtocol
    private const val CAUSAL="asterion.voice-causal-continuity/1"
    private const val PAUSE="asterion.voice-observed-pause-conditioning/1"
    private const val KNOWLEDGE="asterion.voice-knowledge-causal-continuity/1"
    private const val ACTOR="asterion.voice-generic-actor-performance/1"
    private const val ACTOR_GENERALIZATION="asterion.voice-actor-held-phone-register/1"
    private const val DIALOGUE_JOIN="asterion.voice-global-dialogue-boundary/1"
    private data class Actor(val root:String,val knowledge:JSONArray,val source:JSONObject?,val info:JSONObject,val route:JSONObject?,val owned:JSONObject?=null,
                             var state:JSONObject?=null,var ordinal:Int=0,var lastEnd:Long?=null,var observed:Long=0)
    fun produce(c:Context,pin:NexusPrivateReviewSource.Binding,script:String,voices:Map<String,JSONObject?>,seed:String,
                gapMs:Int,maximum:Long,project:String?,signal:CancellationSignal,originalScene:JSONObject?=null,originalInitiative:String?=null,originalDuet:JSONObject?=null,jointScore:String?=null,progress:(String)->Unit):NexusIntegratedResults.Saved=
        NexusIntegratedExecutables.learningLease(c,"E06"){
            require(pin.profile=="E06"&&pin.kind=="integrated"&&seed.isNotBlank()&&gapMs>=0&&maximum in (1L shl 20)..(1L shl 32))
            val turns=NexusVoiceDialoguePlan.parse(script);val names=turns.map{it.speaker}.distinct()
            require(voices.keys.all{it in names})
            require((originalScene==null&&originalDuet==null)==(originalInitiative==null)&&!(originalScene!=null&&originalDuet!=null)&&((originalDuet==null)==(jointScore==null)))
            val duetScore=originalDuet?.let{duet->
                NexusOriginalDuet.validate(duet)
                require(project==duet.getString("project")&&script==duet.getString("script")&&gapMs==0&&p.uuid.matches(checkNotNull(originalInitiative))&&voices.keys==names.toSet()&&voices.values.all{it!=null})
                val selected=NexusOriginalDuet.voices(c,duet,signal)
                require(selected.keys==voices.keys&&selected.keys.all{name->p.same(checkNotNull(selected[name]),checkNotNull(voices[name]))})
                NexusOriginalDuet.score(duet,checkNotNull(jointScore),pin)
            }
            originalScene?.let{scene->
                require(p.uuid.matches(checkNotNull(originalInitiative))&&project==scene.getString("project")&&script==NexusOriginalSceneDialogue.script(scene)&&voices.keys==names.toSet()&&voices.values.all{it!=null})
                val selected=NexusOriginalSceneDialogue.currentVoices(c,scene,signal)
                require(selected.keys==voices.keys&&selected.keys.all{name->p.same(checkNotNull(selected[name]),checkNotNull(voices[name]))})
            }
            fun current(){
                signal.throwIfCanceled();NexusIntegratedExecutables.ordinaryOpening(c,pin,signal)
                voices.values.filterNotNull().forEach{NexusKnowledgeFiles.requireStudySelection(c,it)}
            }
            current()
            val sources=names.associateWith{name->voices[name]?.let{row->
                require(row.optString("project").let{it.isBlank()||it==project.orEmpty()})
                val source=NexusKnowledgeFiles.requireStudySelection(c,row)
                // Independent authored Character/acoustic Knowledge, no
                // unsupported assumption of human voice identity.
                require(source.profile in setOf("K01","K05"))
                NexusAudioTaskContract.Source(source.profile,source.namespace,source.revision,source.sha,source.bytes,row.getString("manifestChunk")).json()
            }}
            val specification=JSONObject().put("schema",NexusVoiceDialoguePlan.POLICY).put("revision",pin.revision).put("executable",pin.sha)
                .put("scriptDigest",p.digest(script)).put("seed",p.digest(seed)).put("pauseMs",gapMs)
                .put("project",project.orEmpty()).put("productionProject",project.orEmpty()).put("actors",JSONArray(names.map{name->JSONObject().put("name",name).put("source",sources[name]?:JSONObject.NULL)}))
            originalScene?.let{specification.put("originalScene",it).put("originalInitiative",checkNotNull(originalInitiative))}
            originalDuet?.let{specification.put("originalDuet",it).put("originalInitiative",checkNotNull(originalInitiative))
                .put("originalSingingPlanDigest",checkNotNull(duetScore).plan.digest)}
            // Existing dialogue journals keep their original exact seed and
            // context. New generic actors can retain matched-phone production
            // evidence only when the actual signed native path exposes it.
            val formerWork=p.digest(specification)
            val formerDir=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-dialogue/$formerWork")
            if(!formerDir.exists()){
                val supported=NexusVisualKnowledge.read(c,pin,signal){native->
                    val q=JSONObject().put("method","nativeVoicePhrase").put("mode","inspect")
                        .put("expected",pin.revision).put("knowledge",JSONArray())
                    val reply=JSONObject(native.request(q.toString()))
                    require(reply.getString("revision")==pin.revision)
                    Triple(reply.optString("actorPerformancePolicy")==ACTOR,
                        reply.optString("actorGeneralizationPolicy")==ACTOR_GENERALIZATION,
                        reply.optString("dialogueJoinPolicy")==DIALOGUE_JOIN)
                }
                if(supported.first&&names.any{sources[it]==null}){
                    specification.put("genericActorPerformancePolicy",ACTOR)
                    // Retain every existing matched-phone journal exactly.
                    // Only a genuinely new dialogue may use held-phone
                    // register transfer across unfamiliar phonemes.
                    val matchedWork=p.digest(specification)
                    val matchedDir=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-dialogue/$matchedWork")
                    if(supported.second&&!matchedDir.exists())
                        specification.put("genericActorGeneralizationPolicy",ACTOR_GENERALIZATION)
                }
                val existing=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-dialogue/${p.digest(specification)}")
                if(supported.third&&!existing.exists())specification.put("dialogueJoinPolicy",DIALOGUE_JOIN)
            }
            // New dialogues may use each explicitly selected signed law in
            // its own authorized native session. Existing ordinary/envelope
            // journals keep their old route when reopened.
            val formerFinal=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-dialogue/${p.digest(specification)}")
            val owned=if(originalScene==null&&originalDuet==null&&!formerFinal.exists())
                names.mapNotNull{name->voices[name]?.takeIf{NexusVoiceArtists.acceptsOrdinary(it,project.orEmpty())}
                    ?.let{name to NexusVoiceArtists.ordinarySelection(c,it,project.orEmpty(),signal)}}.toMap()
                else emptyMap()
            if(owned.isNotEmpty())specification.put("ownedDialogueActors",JSONObject(owned))
            val work=p.digest(specification)
            val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-dialogue/$work")
            require(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdirs()))
            RandomAccessFile(File(dir,"render.lock"),"rw").use{lock->
                (lock.channel.tryLock()?:error("This dialogue is already being rendered.")).use{
                    val wave=File(dir,"dialogue.wav");require(wave.canonicalFile==wave)
                    val publication=AtomicFile(File(dir,"publication.signed"))
                    NexusPhoneReview.load(publication,Int.MAX_VALUE.toLong(),true)?.let{saved->
                        require(saved.getString("dialogueWork")==work&&specification.keys().asSequence().all{p.canonical(specification.get(it))==p.canonical(saved.get(it))})
                        require(NexusSoundWaveContainer.alignedBytes(saved.getLong("frames"),saved.getInt("channels"))<=maximum)
                        originalScene?.let{NexusOriginalSceneDialogue.verified(saved,it)}
                        originalDuet?.let{NexusOriginalDuet.verified(saved,it)}
                        current()
                        val output=NexusIntegratedResults.retainDialogue(c,pin,wave,saved,signal,project,::current)
                        NexusAudioPublication.releaseWorkAlias(wave)
                        return@learningLease output
                    }
                    NexusAudioPublication.beforeWriting(wave)
                    val original=turns.joinToString("\n"){it.text}
                    val plannedFile=AtomicFile(File(dir,"plan.signed"))
                    val previous=NexusPhoneReview.load(plannedFile,Int.MAX_VALUE.toLong(),true)
                    val prepared=if(duetScore!=null)"" else if(previous!=null){
                        require(previous.getString("work")==work&&previous.getString("original")==p.digest(original))
                        previous.getString("prepared")
                    }else{
                        val text=NexusVoicePhrases.measuredPlan(c,pin,original,signal,perLineVoices=turns.map{voices[it.speaker]},progress=progress)
                        NexusVoiceDialoguePlan.expand(turns,text)
                        NexusPhoneReview.save(plannedFile,JSONObject().put("work",work).put("original",p.digest(original)).put("prepared",text),NexusJournalWire.residentLimit(8))
                        text
                    }
                    val parts=duetScore?.parts?:NexusVoiceDialoguePlan.expand(turns,prepared)
                    val knowledge=names.associateWith{name->if(name in owned)JSONArray()else NexusVisualKnowledge.production(c,"E06",listOfNotNull(voices[name]),signal)}
                    val route=if(names.any{sources[it]==null})NexusVoicePhrases.voiceRoute(c,pin,signal)else null
                    fun <T> readDialogue(block:(org.asterion.runtime.NativePackage?)->T):T=
                        if(owned.isEmpty())NexusVisualKnowledge.read(c,pin,signal){block(it)}else block(null)
                    readDialogue{native->
                        fun invoke(q:JSONObject,actor:Actor?=null):JSONObject{
                            signal.throwIfCanceled()
                            if(actor!=null){
                                q.put("knowledge",actor.knowledge)
                                actor.owned?.let{q.put("ownedVocalArticulation",it)}?:
                                    actor.source?.let{q.put("requiredVocalSource",it).put("knowledgeContinuityPolicy",KNOWLEDGE)}
                            }
                            val request=q.put("method","nativeVoicePhrase").put("expected",pin.revision).toString()
                            return (if(actor?.owned!=null)NexusVoiceArtists.ordinaryRead(c,pin,actor.owned,signal){sourceRuntime->
                                JSONObject(sourceRuntime.request(request))
                            }else if(native!=null)JSONObject(native.request(request))else NexusVisualKnowledge.read(c,pin,signal){JSONObject(it.request(request))}).also{require(it.getString("revision")==pin.revision)}
                        }
                        val actors=names.associateWith{name->
                            val q=JSONObject().put("mode","inspect").put("knowledge",knowledge.getValue(name))
                            val selectedLaw=owned[name]
                            val info=if(selectedLaw!=null)NexusVoiceArtists.ordinaryRead(c,pin,selectedLaw,signal){sourceRuntime->
                                JSONObject(sourceRuntime.request(q.put("method","nativeVoicePhrase").put("expected",pin.revision)
                                    .put("ownedVocalArticulation",selectedLaw).toString()))
                            }else{
                                sources[name]?.let{q.put("requiredVocalSource",it).put("knowledgeContinuityPolicy",KNOWLEDGE)}
                                invoke(q)
                            }
                            require(info.getString("revision")==pin.revision&&info.optString("continuityPolicy")==CAUSAL){
                                "The selected Voice edition has no acquired independent dialogue continuity. Upgrade its native controller."
                            }
                            if(sources[name]!=null&&selectedLaw==null)NexusVoiceConditionReadback.requirePolicy(info)
                            if(originalScene!=null||originalDuet!=null)require(sources[name]?.getString("profile")=="K05"&&
                                info.optString("artistVoiceEnvelopePolicy")==NexusVoiceArtistEnvelope.POLICY&&
                                knowledge.getValue(name).optJSONObject(0)?.optJSONObject("model")?.optString("periodicLaw")=="asterion.knowledge-vocal-periodic-envelope/1"){
                                "The acquired Voice edition has no actual project-actor envelope readback"}
                            Actor(p.digest("$work/actor/$name"),knowledge.getValue(name),sources[name],info,route.takeIf{sources[name]==null},selectedLaw)
                        }
                        val rate=actors.values.first().info.getInt("sampleRate")
                        require(actors.values.all{it.info.getInt("sampleRate")==rate})
                        val gap=Math.addExact(Math.multiplyExact(gapMs.toLong(),rate.toLong()),500L)/1000L
                        val minimum=parts.indices.fold(0L){total,i->
                            val pause=duetScore?.plan?.pause(i,0)?:if(i==0||parts[i].continued)0L else gap
                            Math.addExact(total,Math.addExact(pause,1L))
                        }
                        // Every retained phrase has at least one frame. A
                        // large authored silence is valid until the actual
                        // RIFF extent or explicitly granted storage prevents it.
                        require(minimum<=Int.MAX_VALUE.toLong()&&NexusSoundWaveContainer.alignedBytes(minimum,1)<=maximum){
                            "The requested dialogue pauses alone exceed the granted WAV extent."
                        }
                        val contextual=duetScore==null&&actors.values.all{it.info.optString("dialogueContextPolicy")==NexusVoiceDialoguePlan.CONTEXT}
                        val actorPerformance=contextual&&specification.optString("genericActorPerformancePolicy")==ACTOR
                        val generalizeActor=actorPerformance&&specification.optString("genericActorGeneralizationPolicy")==ACTOR_GENERALIZATION
                        if(generalizeActor)require(actors.values.filter{it.source==null}.all{it.info.optString("actorGeneralizationPolicy")==ACTOR_GENERALIZATION}){
                            "The exact retained independent dialogue generalization route is unavailable."
                        }
                        val globalJoin=contextual&&specification.optString("dialogueJoinPolicy")==DIALOGUE_JOIN&&
                            actors.values.all{it.info.optString("dialogueJoinPolicy")==DIALOGUE_JOIN}
                        var globalPrevious:JSONObject?=null
                        var joined=0L;var selectedJoins=0L
                        var globalHistory="";var chain=work;var frame=0L;var channels=0
                        val block=ByteArray(128*1024/3*3)
                        val finalDigest=RandomAccessFile(wave,"rw").use{out->
                            if(out.length()==0L){out.write(ByteArray(44));out.fd.sync()}
                            require(out.length()>=44L)
                            for((i,part) in parts.withIndex()){
                                current();progress("Dialogue · ${part.speaker} · phrase ${i+1} of ${parts.size}")
                                val actor=actors.getValue(part.speaker)
                                val pause=duetScore?.plan?.pause(i,0)?:if(i==0||part.continued)0L else gap
                                val first=Math.addExact(frame,pause)
                                val elapsed=NexusVoiceDialoguePlan.elapsed(actor.lastEnd,first)
                                val q=(duetScore?.plan?.rows?.get(i)?.let(p::copy)?:JSONObject().put("text",part.text).put("language","")
                                    .put("phones",JSONArray()).put("notes",JSONArray()))
                                    .put("mode","produce").put("seed",JSONArray(p.digest("${actor.root}/${actor.ordinal}").chunked(2).map{it.toInt(16)}))
                                val continuity=JSONObject().put("policy",CAUSAL).put("root",actor.root).put("phrase",actor.ordinal)
                                actor.state?.let{continuity.put("previous",it)}
                                if(actor.info.optString("pauseConditioningPolicy")==PAUSE)
                                    continuity.put("acousticPause",JSONObject().put("policy",PAUSE).put("frames",elapsed))
                                if(globalJoin)continuity.put("dialogueJoin",JSONObject().put("policy",DIALOGUE_JOIN).put("pauseFrames",pause)
                                    .apply{globalPrevious?.let{put("previous",it)}})
                                if(actor.owned!=null&&duetScore==null&&NexusVoicePronunciationChoice.automatic(q))
                                    NexusVoiceLanguage.requested(part.text,NexusVoiceInventory.read(actor.info,pin.revision).phones.map{it.language}).takeIf{it.isNotEmpty()}?.let{q.put("language",it)}
                                q.put("continuity",continuity)
                                if(contextual)q.put("dialogueContext",JSONObject().put("policy",NexusVoiceDialoguePlan.CONTEXT)
                                    .put("root",work).put("ordinal",i).put("speakerRoot",actor.root).put("speakerOrdinal",actor.ordinal)
                                    .put("previousText",globalHistory).put("previousChain",chain))
                                if(actorPerformance&&actor.source==null&&actor.info.optString("actorPerformancePolicy")==ACTOR){
                                    actor.state?.getJSONObject("body")?.getJSONObject("actorPerformanceProfile")?.getJSONArray("latentSeed")?.let{q.put("seed",it)}
                                    val peers=actors.values.filter{it.root!=actor.root&&it.source==null}
                                        .mapNotNull{it.state?.takeIf{s->s.optJSONObject("body")?.optJSONObject("actorPerformanceProfile")!=null}}
                                    q.put("actorPerformanceContext",JSONObject().put("policy",ACTOR)
                                        .put("dialogueRoot",work).put("speakerRoot",actor.root).put("peers",JSONArray(peers)).apply{
                                            if(generalizeActor)put("generalizationPolicy",ACTOR_GENERALIZATION)
                                        })
                                }
                                if(duetScore==null&&actor.info.optString("pronunciationChoicePolicy")==NexusVoicePronunciationChoice.POLICY)
                                    q.put("pronunciationChoicePolicy",NexusVoicePronunciationChoice.POLICY)
                                if(duetScore==null&&actor.owned==null&&actor.info.optString("pitchRealizationPolicy")==NexusVoicePitchRealization.POLICY)
                                    q.put("pitchRealizationPolicy",NexusVoicePitchRealization.POLICY)
                                if(duetScore==null&&actor.owned==null&&actor.info.optString("spectralRealizationPolicy")==NexusVoiceSpectralRealization.POLICY)
                                    q.put("spectralRealizationPolicy",NexusVoiceSpectralRealization.POLICY)
                                actor.route?.let{q.put("audioSpecialistRoute",it)}
                                if(originalScene!=null||originalDuet!=null)q.put("artistVoiceEnvelopePolicy",NexusVoiceArtistEnvelope.POLICY)
                                val exact=p.copy(q).put("method","nativeVoicePhrase").put("expected",pin.revision).put("knowledge",actor.knowledge)
                                actor.owned?.let{exact.put("ownedVocalArticulation",it)}?:actor.source?.let{exact.put("requiredVocalSource",it).put("knowledgeContinuityPolicy",KNOWLEDGE)}
                                val request=p.digest(exact)
                                val page=File(dir,"$i.json");val exists=page.isFile||File(page.path+".bak").isFile
                                val row=if(exists)NexusVoiceTimeline.read(dir,i)else{
                                    NexusPhoneBudget.ready(c,signal);invoke(q,actor)
                                }
                                val n=row.getJSONObject("timeline").getLong("end");val count=row.getInt("channels")
                                require(n in 1..actor.info.getLong("maximumSamples")&&row.getString("revision")==pin.revision&&
                                    row.getInt("sampleRate")==rate&&count in 1..8)
                                if(i==0)channels=count
                                require(count==channels)
                                duetScore?.let{score->
                                    val line=score.plan.rows[i];val notes=line.getJSONArray("notes")
                                    val expected=(0 until notes.length()).fold(0L){total,j->Math.addExact(total,notes.getJSONObject(j).getLong("samples"))}
                                    require(n==expected&&row.getString("scoreConditioningPolicy")=="asterion.voice-source-score-conditioned-performance/1"&&p.sha.matches(row.getString("scoreConditioningDigest")))
                                    if(exists)require(p.same(row.getJSONObject("originalSingingPlan"),score.plan.evidence[i]))
                                    else row.put("originalSingingPlan",score.plan.evidence[i])
                                }
                                val offset=44L+Math.multiplyExact(frame,channels*3L)
                                val last=Math.addExact(first,n);val next=44L+Math.multiplyExact(last,channels*3L)
                                require(NexusSoundWaveContainer.alignedBytes(last,channels)<=maximum){"Increase the WAV allowance and resume this dialogue."}
                                val state=row.getJSONObject("voiceContinuity");val body=state.getJSONObject("body")
                                require(row.getString("continuityPolicy")==CAUSAL&&p.sha.matches(state.getString("digest"))&&
                                    body.getString("root")==actor.root&&body.getString("revision")==pin.revision&&body.getInt("nextPhrase")==actor.ordinal+1&&
                                    body.getLong("observedFrames")==Math.addExact(actor.observed,n)&&body.getString("lastWavSha256")==row.getString("wavSha256")&&
                                    !body.getBoolean("claimsCanonicalIdentity")&&p.sha.matches(body.getString("lastPcmSha256")))
                                if(q.has("actorPerformanceContext")){
                                    require(row.getString("actorPerformancePolicy")==ACTOR)
                                    val profile=body.getJSONObject("actorPerformanceProfile")
                                    require(profile.getString("policy")==ACTOR&&profile.getString("dialogueRoot")==work&&
                                        profile.getString("speakerRoot")==actor.root&&profile.getInt("through")==actor.ordinal+1&&
                                        profile.getString("lastPcmSha256")==body.getString("lastPcmSha256")&&!profile.getBoolean("claimsIdentity"))
                                    if(generalizeActor)require(profile.getString("generalizationPolicy")==ACTOR_GENERALIZATION)
                                    else require(!profile.has("generalizationPolicy"))
                                    val chosenSeed=profile.getJSONArray("latentSeed");require(chosenSeed.length()==32&&(0 until 32).all{chosenSeed.getInt(it) in 0..255})
                                    val score=row.optJSONObject("actorPerformanceScore")
                                    if(score!=null){
                                        require(score.getString("policy")==ACTOR&&p.sha.matches(score.getString("contextDigest"))&&
                                            score.getDouble("loss").isFinite()&&!score.getBoolean("claimsIdentity"))
                                        if(generalizeActor){
                                            require(score.getString("generalizationPolicy")==ACTOR_GENERALIZATION)
                                            score.optJSONObject("generalization")?.let{proof->
                                                require(proof.getString("policy")==ACTOR_GENERALIZATION&&
                                                    proof.getString("source")=="previous-delivered-generated-pcm"&&
                                                    !proof.getBoolean("usesCurrentAsFit")&&!proof.getBoolean("claimsIdentity")&&
                                                    !proof.getBoolean("claimsIndependentQuality")&&
                                                    proof.getDouble("meanIntervalViolation").isFinite())
                                            }
                                        }else require(!score.has("generalizationPolicy")&&!score.has("generalization"))
                                    }
                                }else require(!body.has("actorPerformanceProfile"))
                                if(globalJoin){
                                    val stamp=body.getJSONObject("dialogueBoundary")
                                    require(stamp.getString("policy")==DIALOGUE_JOIN&&stamp.getString("dialogueRoot")==work&&
                                        stamp.getInt("ordinal")==i&&stamp.getString("entryChain")==chain&&stamp.getLong("pauseFrames")==pause)
                                    val adjacent=globalPrevious
                                    require(if(adjacent==null)!stamp.has("previousStateDigest")else stamp.getString("previousStateDigest")==adjacent.getString("digest"))
                                    val fit=row.getJSONObject("phraseJoinFit")
                                    NexusVoiceJoin.requireDelivered(row,body,adjacent,pause,rate,channels,Math.toIntExact(n))
                                    joined++
                                    row.optJSONObject("performanceRetake")?.let{retake->
                                        retake.optJSONObject("phraseJoin")?.let{comparison->
                                            val a=comparison.getJSONObject("baseline");val z=comparison.optJSONObject("candidate")
                                            val (safe,improved)=NexusVoiceJoin.compare(a,z)
                                            require(comparison.getString("policy")==NexusVoiceJoin.POLICY&&comparison.getBoolean("nonregressive")==safe&&comparison.getBoolean("improved")==improved)
                                            if(retake.getBoolean("selected")){
                                                require(safe&&p.same(checkNotNull(z),fit));if(improved)selectedJoins++
                                            }else require(p.same(a,fit))
                                        }
                                    }
                                }else require(!body.has("dialogueBoundary"))
                                if(actor.ordinal>0)require(row.getJSONObject("continuityConditioning").getString("previousDigest")==checkNotNull(actor.state).getString("digest"))
                                if(actor.info.optString("pauseConditioningPolicy")==PAUSE)require(body.getLong("pauseBeforeFrames")==elapsed)
                                actor.owned?.let{NexusVoiceArtists.verifyOrdinary(row,it,rate,Math.toIntExact(n))}?:actor.source?.let{NexusVoiceConditionReadback.requirePhrase(row,it,actor.knowledge)}
                                if(originalScene!=null||originalDuet!=null){val proof=checkNotNull(NexusVoiceArtistEnvelope.verify(row,checkNotNull(actor.source),actor.knowledge))
                                    require(proof.getBoolean("verifiedPositiveUse")&&!proof.getBoolean("diagnosticFailure")){"The actual scene actor vocal-envelope observation did not qualify"}}
                                actor.route?.let{require(p.same(row.getJSONObject("audioSpecialistSelection"),it))}
                                if(q.has("pronunciationChoicePolicy"))NexusVoicePronunciationChoice.verify(row,part.text,q.optString("language").ifBlank{row.getString("language")},row.getJSONObject("timeline").getJSONArray("segments").length())
                                if(actor.owned!=null&&q.optString("language").isNotEmpty())require(row.getString("language")==q.getString("language"))
                                if(q.has("pitchRealizationPolicy"))NexusVoicePitchRealization.verify(row,n.toInt(),channels)
                                if(q.has("spectralRealizationPolicy"))NexusVoiceSpectralRealization.verify(row,n.toInt(),channels)
                                if(contextual){
                                    val proof=row.getJSONObject("dialogueContext");val retained=proof.getString("nextHistory")
                                    val combined=if(globalHistory.isEmpty())part.text else "$globalHistory\n${part.text}"
                                    require(proof.getString("policy")==NexusVoiceDialoguePlan.CONTEXT&&proof.getString("root")==work&&
                                        proof.getInt("ordinal")==i&&proof.getString("speakerRoot")==actor.root&&proof.getInt("speakerOrdinal")==actor.ordinal&&
                                        proof.getString("previousChain")==chain&&combined.endsWith(retained)&&
                                        proof.getInt("priorUsedBytes") in 0..p.utf8(globalHistory).size&&
                                        listOf("previousTextDigest","instructionDigest","currentTextDigest").all{p.sha.matches(proof.getString(it))}&&
                                        p.utf8(retained).size<=proof.getInt("historyCapacity")&&!proof.getBoolean("usesFutureTarget")&&!proof.getBoolean("claimsSpeakerIdentity"))
                                    globalHistory=retained
                                }
                                if(exists){
                                    require(row.getString("request")==request&&row.getString("previous")==chain&&row.getString("speaker")==part.speaker&&
                                        row.getInt("turn")==part.turn&&row.getLong("startFrame")==first&&row.getLong("offset")==offset&&
                                        NexusVoicePhraseAudio.diskDigest(out,offset,next,block,signal::throwIfCanceled)==row.getString("pcmDigest")){
                                        "The retained dialogue PCM differs from its exact actor/turn journal."
                                    }
                                }else{
                                    val samples=row.getJSONArray("pcm24");require(samples.length()==Math.multiplyExact(n.toInt(),channels))
                                    row.remove("pcm24");row.put("request",request).put("previous",chain).put("speaker",part.speaker).put("turn",part.turn)
                                        .put("startFrame",first).put("offset",offset)
                                    require(next-out.length().coerceAtMost(next)<=NexusPhoneBudget.spendable(dir)){"Free private space to resume this dialogue."}
                                    row.put("pcmDigest",NexusVoicePhraseAudio.write(out,offset,next,pause*channels,samples,block,signal::throwIfCanceled))
                                    out.fd.sync();NexusVoiceTimeline.write(dir,i,row,signal::throwIfCanceled)
                                }
                                actor.state=state;actor.lastEnd=last;actor.ordinal++;actor.observed+=n
                                if(globalJoin)globalPrevious=state
                                chain=p.digest(row);frame=last
                            }
                            val pad=NexusSoundWaveContainer.finalizePcm(out,frame,channels,NexusArrangement.header(frame.toInt(),rate,channels),signal::throwIfCanceled)
                            val result=NexusVoicePhraseAudio.finalizedDigest(out,frame.toInt(),rate,channels,gap,pin.revision,work,chain,
                                parts.size,{i->NexusVoiceTimeline.read(dir,i)},pad,block,signal::throwIfCanceled,{i,g->duetScore?.plan?.pause(i,0)?:if(i==0||parts[i].continued)0L else g})
                            result to pad
                        }
                        val timeline=NexusVoiceTimeline.seal(dir,work,parts.size,chain,signal::throwIfCanceled)
                        val record=p.copy(specification).put("dialogueWork",work).put("dialogueTimeline",timeline).put("chain",chain)
                            .put("waveSha256",finalDigest.first).put("frames",frame).put("channels",channels).put("sampleRate",rate)
                            .put("maximumWaveBytes",maximum).put("speakers",names.size).put("turns",turns.size).put("phrases",parts.size)
                            .put("dialogueContextUsed",contextual).apply{if(specification.has("genericActorPerformancePolicy"))put("actorPerformanceUsed",actorPerformance)}.put("canonicalIdentity",JSONObject.NULL).put("intelligibility","unverified")
                            .put("knowledge",JSONArray(knowledge.values.flatMap{array->(0 until array.length()).map{array.getJSONObject(it)}}))
                        if(specification.has("dialogueJoinPolicy"))record.put("dialogueJoinUsed",globalJoin).put("actualDialogueBoundariesObserved",joined)
                            .put("selectedBoundaryImprovements",selectedJoins)
                        if(finalDigest.second!=0)record.put("wavePadBytes",finalDigest.second)
                        originalScene?.let{scene->record.put("originalSceneQualification",NexusOriginalSceneDialogue.qualify(scene,parts,sources,knowledge,
                            {i->NexusVoiceTimeline.read(dir,i)},wave,rate,channels,frame,chain,finalDigest.first,signal))
                            NexusOriginalSceneDialogue.verified(record,scene)}
                        originalDuet?.let{duet->record.put("originalDuetQualification",NexusOriginalDuet.qualify(duet,checkNotNull(duetScore),sources,knowledge,
                            {i->NexusVoiceTimeline.read(dir,i)},wave,rate,channels,frame,chain,finalDigest.first,signal))
                            NexusOriginalDuet.verified(record,duet)}
                        current()
                        NexusPhoneReview.save(publication,record,NexusJournalWire.residentLimit(8))
                        val output=NexusIntegratedResults.retainDialogue(c,pin,wave,record,signal,project,::current)
                        NexusAudioPublication.releaseWorkAlias(wave)
                        output
                    }
                }
            }
        }
}
