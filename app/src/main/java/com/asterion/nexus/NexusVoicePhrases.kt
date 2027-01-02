package com.asterion.nexus

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/** The producer owns phonology, performance and waveform synthesis. The
 * host assembles explicit phrase breaks from verified exported samples. */
internal object NexusVoicePhrases {
    private val p=NexusCorpusProtocol
    private val store=NexusIntegratedExecutables
    internal fun scriptRows(script:String,literal:Boolean=false):List<JSONObject> =
        NexusVoiceScript.rows(script,literal)

    /** The historical acoustic key intentionally excludes the permitted WAV
     * size and private listening choice. Neither can be silently inherited
     * from a previous approval when reopening the same emitted sound. */
    internal fun checkPublication(record:JSONObject,length:Long,maximumWave:Long,reference:String?){
        require(length in 1..maximumWave){"The saved take exceeds this WAV limit. Keep the saved take or explicitly increase the limit."}
        val saved=if(record.has("listeningReference"))record.getString("listeningReference")else null
        require(saved==reference){
            if(saved==null)"This take was saved without listener text. Turn off transcription to reopen it, or use a new seed in the general workspace."
            else "This take already has private listener text. Restore its original settings to reopen it, or use a new seed in the general workspace."
        }
    }

    private fun voiceRouteBasis(revision:String)=p.digest("nexus.voice-specialist-route/$revision")
    internal fun voiceRoute(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):JSONObject?{
        val basis=voiceRouteBasis(pin.revision)
        NexusAudioRoutePin.retain(c,"E06",basis,pin.revision,null)?.let{return it}
        return NexusVisualKnowledge.read(c,pin,signal){native->
            val result=JSONObject(native.request(JSONObject().put("method","nativeVoicePhrase").put("mode","inspect")
                .put("expected",pin.revision).put("chooseSpecialistRoute",true).toString()))
            require(result.getString("revision")==pin.revision)
            NexusAudioRoutePin.retain(c,"E06",basis,pin.revision,result.optJSONObject("audioSpecialistRoute"))
        }
    }

    fun measuredPlan(c:Context,pin:NexusPrivateReviewSource.Binding,script:String,signal:CancellationSignal,delivery:NexusVoiceDelivery?=null,
                     selectedVoice:JSONObject?=null,perLineVoices:List<JSONObject?>?=null,progress:(String)->Unit):String{
        require(selectedVoice==null||perLineVoices==null)
        val authoredRows=NexusVoiceScript.rows(script,true)
        val count=authoredRows.size
        val selected=perLineVoices?:List(count){selectedVoice}
        require(selected.size==count)
        // Exactly the same selected source pins which ordinary rendering
        // validates. Its envelope acts after acoustic decoding, not on the
        // phonology/timing planner; do not decode the Artist recordings a
        // second time merely to preflight literal text.
        selected.filterNotNull().distinctBy{it.getString("sha256")}.forEach{row->
            signal.throwIfCanceled();require(NexusKnowledgeFiles.requireStudySelection(c,row).profile in setOf("K01","K05"))
        }
        return NexusVisualKnowledge.read(c,pin,signal){native->
        val basis=voiceRouteBasis(pin.revision)
        val generic=selected.any{it==null}
        var learnedRoute=if(generic)NexusAudioRoutePin.retain(c,"E06",basis,pin.revision,null)else null
        val checked=JSONObject(native.request(JSONObject().put("method","nativeVoicePhrase").put("mode","inspect")
            .put("expected",pin.revision).put("chooseSpecialistRoute",generic&&learnedRoute==null).toString()))
        if(generic&&learnedRoute==null)learnedRoute=NexusAudioRoutePin.retain(c,"E06",basis,pin.revision,checked.optJSONObject("audioSpecialistRoute"))
        val inventory=NexusVoiceInventory.read(checked,pin.revision)
        require(delivery==null||inventory.deliveryControl){"This Voice edition has no acquired delivery control."}
        if(!inventory.nativePlanner)return@read script
        var attempted=0
        val contextPolicy="asterion.voice-contextual-preflight/1"
        val contextual=checked.optString("contextualPlanningPolicy")==contextPolicy
        val pronunciationChoice=checked.optString("pronunciationChoicePolicy")==NexusVoicePronunciationChoice.POLICY
        val pronunciationReadback=pronunciationChoice&&checked.optString("pronunciationReadbackPolicy")==NexusVoicePronunciationChoice.READBACK
        var history=""
        var accepted=0
        NexusVoicePhrasePlan.measuredDraftByLine(script,signal::throwIfCanceled){line,text->
            val fullSelected=selected[line]!=null
            val actualRoute=learnedRoute.takeUnless{fullSelected}
            progress("Planning exact vocal timing · ${++attempted} measured segments")
            val requested=if(pronunciationChoice)NexusVoiceLanguage.requested(authoredRows[line].getString("text"),inventory.phones.map{it.language}) else ""
            val request=JSONObject().put("method","nativeVoicePhrase").put("expected",pin.revision).put("mode","plan")
                .put("text",text).put("language",requested).put("phones",JSONArray()).put("notes",JSONArray())
                .put("seed",JSONArray(List(32){0})).apply{actualRoute?.let{put("audioSpecialistRoute",it)};if(fullSelected)put("describeSelectedVocalPlanning",true);delivery?.let{put("voiceDelivery",it.wire())}}
            if(contextual)request.put("planningPrior",JSONObject().put("policy",contextPolicy).put("ordinal",accepted).put("previousText",history))
            if(pronunciationChoice)request.put("pronunciationChoicePolicy",NexusVoicePronunciationChoice.POLICY)
            if(pronunciationReadback)request.put("pronunciationReadbackPolicy",NexusVoicePronunciationChoice.READBACK)
            try{
                val observed=JSONObject(native.request(request.toString()))
                require(observed.getString("revision")==pin.revision&&observed.getBoolean("planOnly")&&
                    observed.getInt("sampleRate")==inventory.rate&&observed.getInt("frames") in 1..inventory.samples&&
                    observed.getInt("phoneCount") in 1..inventory.capacity)
                if(pronunciationChoice)NexusVoicePronunciationChoice.verify(observed,text,requested,observed.getInt("phoneCount"),pronunciationReadback)
                actualRoute?.let{require(p.same(it,observed.getJSONObject("audioSpecialistSelection")))}
                if(fullSelected){
                    require(!observed.has("audioSpecialistSelection"))
                    val scope=observed.getJSONObject("selectedVocalPlanning")
                    require(scope.getString("policy")=="asterion.voice-selected-vocal-full-planning/1"&&scope.getBoolean("fullGraphExecuted")&&
                        !scope.getBoolean("acousticEnvelopeApplied")&&!scope.getBoolean("claimsIdentity"))
                }
                delivery?.let{require(p.same(it.wire(),observed.getJSONObject("voiceDelivery")))}
                if(contextual){
                    val context=observed.getJSONObject("contextualPlanning")
                    val next=context.getString("nextHistory")
                    val joined=if(history.isEmpty())text else "$history\n$text"
                    require(context.getString("policy")==contextPolicy&&context.getInt("ordinal")==accepted&&
                        !context.getBoolean("usesFutureTarget")&&!context.getBoolean("claimsDeliveredAudio")&&
                        context.getInt("priorUsedBytes") in 0..p.utf8(history).size&&
                        p.utf8(next).size<=context.getInt("historyCapacity")&&joined.endsWith(next)&&
                        listOf("previousTextDigest","instructionDigest","nextHistoryDigest").all{p.sha.matches(context.getString(it))})
                    history=next;accepted=Math.addExact(accepted,1)
                }
                true
            }catch(e:Exception){
                signal.throwIfCanceled()
                if(listOf("complete-observed-performance-clock","literal-phonetic-coverage","incomplete-vocal-transcript",
                    "E_CAPACITY: acquired Voice plan","E_CAPACITY: split the utterance at an explicit phrase boundary","E_INCONCLUSIVE: no fully covered acquired Voice pronunciation").any{e.message.orEmpty().contains(it)})false else throw e
            }
        }.text
    }
    }

    fun produce(c:Context,pin:NexusPrivateReviewSource.Binding,script:String,seed:String,gapMs:Int,character:JSONObject?,listening:Boolean,
                signal:CancellationSignal,maximumWave:Long=1L shl 32,project:String?=null,permit:String?=null,reopenOnly:Boolean=false,
                literalText:Boolean=false,approvedTask:NexusApprovedAudioTask.RunAuthority?=null,singingPlan:String?=null,backingHarmony:Boolean=false,backingHarmonyPolicy:String=NexusOriginalHarmony.POLICY,delivery:NexusVoiceDelivery?=null,originalSpeechScript:String?=null,ownedArtist:Boolean=false,methodology:JSONObject?=null,originalInitiative:String?=null,privateOriginalSinging:Boolean=false,originalExpressionPhone:Int?=null,
                originalExpressionPhones:List<Int>?=null,privateComponent:Boolean=false,progress:(String)->Unit):NexusIntegratedResults.Saved=store.learningLease(c,pin.profile){
        require(maximumWave in (1L shl 20)..(1L shl 32)){"Select a WAV limit between 1 and 4,096 MiB"}
        require(pin.kind=="integrated"&&pin.profile=="E06"&&gapMs>=0&&seed.isNotBlank())
        originalInitiative?.let{require(p.uuid.matches(it)&&project!=null&&(literalText||originalExpressionPhone!=null||originalExpressionPhones!=null)&&permit==null&&approvedTask==null&&!listening&&(singingPlan==null||privateOriginalSinging))}
        require(originalExpressionPhone==null||originalExpressionPhone>0&&originalExpressionPhones==null&&originalInitiative!=null&&!literalText&&singingPlan==null&&!listening&&permit==null&&approvedTask==null)
        require(originalExpressionPhones==null||originalExpressionPhones.size>1&&originalExpressionPhones.all{it>0}&&originalInitiative!=null&&!literalText&&singingPlan==null&&!listening&&permit==null&&approvedTask==null)
        require(!privateOriginalSinging||originalInitiative!=null&&singingPlan!=null&&character?.optString("profile")=="K05"&&!backingHarmony&&!ownedArtist)
        require(!literalText||permit==null){"Reviewed Voice uses its existing signed phrase format."}
        require(singingPlan==null||literalText&&permit==null&&approvedTask==null){"Use an independently planned original vocal performance in the general Voice edition."}
        require(!backingHarmony||singingPlan!=null&&approvedTask==null&&permit==null&&!listening)
        val originalSinging=singingPlan?.let{NexusOriginalSingingPlan.read(it,script,pin.sha,pin.revision)}
            ?.let{if(backingHarmony)NexusOriginalSingingPlan.harmony(it,backingHarmonyPolicy,signal::throwIfCanceled)else it}
        val lines=originalSinging?.rows?:scriptRows(script,literalText)
        require(delivery==null||delivery.active()&&approvedTask==null&&permit==null&&originalSinging==null&&
            lines.all{it.getJSONArray("notes").length()==0}){"Speaking pace and stress do not change exact authored singing."}
        val reference=if(listening)(originalSinging?.literalPhrases?.joinToString(" ")?:lines.joinToString(" "){it.getString("text")}).also{
            NexusListeningReview.requireReference(it)
        }else null
        val route=NexusMeasuredProduction.current(c,pin,permit)
        require(methodology==null||route==null&&approvedTask==null&&permit==null)
        val methodAuthority=methodology?.let{NexusAudioMethodology.identity(c,it,project.orEmpty())}
        require(!ownedArtist||route==null&&approvedTask==null&&permit==null&&character?.optString("profile") in setOf("K01","K05"))
        if(approvedTask!=null)require(route==null&&permit==null&&literalText&&character!=null&&!listening&&!reopenOnly)
        fun current(){
            originalInitiative?.let{NexusOriginalInitiative.checkInitiative(c,it,signal)}
            route?.check(c)
            approvedTask?.current(c,pin,project,signal)
            methodology?.let{require(p.same(NexusAudioMethodology.identity(c,it,project.orEmpty()),checkNotNull(methodAuthority)))}
            if(route==null&&approvedTask==null&&character!=null){
                require(character.optString("project").let{it.isBlank()||it==project.orEmpty()})
                NexusKnowledgeFiles.requireStudySelection(c,character)
            }
        }
        current()
        if(route!=null){
            require(character==null&&seed=="0"){"Only seed 0 and the reviewed Knowledge are available here."}
            NexusVoiceScore.reviewedScript(lines,gapMs,route.phraseSequence)
        }
        val owned=if(ownedArtist)NexusVoiceArtists.ordinarySelection(c,checkNotNull(character),project.orEmpty(),signal)else null
        val knowledge=if(owned!=null)JSONArray() else route?.operators(c,signal)?:NexusVisualKnowledge.production(c,"E06",listOfNotNull(character),signal)
        approvedTask?.voice(script,gapMs,seed,knowledge)
        // The ordinary Character selection must reach the same native
        // acoustic-conditioning operation as a signed task. This confirms
        // actual use of the selected envelope, not speaker identity or quality.
        val requiredVoice=approvedTask?.requiredVocalSource()?:character?.takeIf{route==null&&owned==null}?.let{row->
            val exact=NexusKnowledgeFiles.requireStudySelection(c,row)
            NexusAudioTaskContract.Source(exact.profile,exact.namespace,exact.revision,exact.sha,exact.bytes,row.getString("manifestChunk")).json()
        }
        val identity=JSONObject().put("revision",pin.revision).put("executable",pin.sha)
            .put("schema","nexus.vocal-phrases/1").put("scriptDigest",p.digest(script))
            .put("pauseMs",gapMs).put("seed",p.digest(seed)).put("knowledge",knowledge)
        NexusVoiceScript.interpretation(script,literalText)?.let{identity.put("scriptInterpretation",it)}
        originalInitiative?.let{identity.put("originalInitiative",it)}
        if(privateComponent)identity.put("privateAudioComponent",true)
        originalExpressionPhone?.let{identity.put("originalExpressionPhone",it)}
        originalExpressionPhones?.let{identity.put("originalExpressionPhones",JSONArray(it))}
        delivery?.let{identity.put("voiceDelivery",it.wire())}
        originalSinging?.let{identity.put("originalSingingPlanDigest",it.digest)}
        if(backingHarmony)identity.put("originalHarmonyPolicy",backingHarmonyPolicy)
        route?.mark(identity)
        approvedTask?.let{identity.put("signedTask",it.witness())}
        methodAuthority?.let{identity.put("audioMethodology",it)}
        if(requiredVoice!=null)identity.put("vocalConditionReadbackPolicy",NexusVoiceConditionReadback.POLICY)
        owned?.let{identity.put("ownedVocalArticulation",it)}
        if(!project.isNullOrBlank())identity.put("productionProject",project)
        val learnedRoute=if(route==null&&requiredVoice==null&&approvedTask==null&&owned==null)voiceRoute(c,pin,signal)else null
        learnedRoute?.let{identity.put("audioSpecialistSelection",it)}
        val lexicalPolicy="asterion.voice-acquired-lexical-continuation/1"
        val knowledgeContinuityPolicy="asterion.voice-knowledge-causal-continuity/1"
        val former=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-phrases/${p.digest(identity)}")
        // The selected-K01 envelope was previously a separate route from
        // acquired causal prosody. New ordinary multi-phrase work can use
        // both, while a retained historical take keeps its exact behavior.
        val formerRetained=if(requiredVoice!=null&&former.isDirectory){
            require(former.canonicalFile==former)
            File(former,"0.json").isFile||File(former,"0.json.bak").isFile||
                File(former,"phrases.wav").length()>44L||File(former,"audio-publication.signed").isFile||
                File(former,"audio-publication.signed.bak").isFile
        }else false
        val knowledgeInfo=if(lines.size>1&&route==null&&requiredVoice!=null&&approvedTask==null&&!formerRetained){
            NexusVisualKnowledge.read(c,pin,signal){native->
                // The ordinary inspect retains the existing exact proof;
                // only request the cooperation if the acquired port exists.
                val bare=JSONObject(native.request(JSONObject().put("method","nativeVoicePhrase").put("mode","inspect").put("expected",pin.revision).toString()))
                require(bare.getString("revision")==pin.revision)
                if(bare.optString("continuityPolicy")!="asterion.voice-causal-continuity/1")null else
                    JSONObject(native.request(JSONObject().put("method","nativeVoicePhrase").put("mode","inspect").put("expected",pin.revision)
                        .put("requiredVocalSource",requiredVoice).put("knowledge",knowledge).put("knowledgeContinuityPolicy",knowledgeContinuityPolicy).toString())).also{
                        require(it.getString("revision")==pin.revision)
                        NexusVoiceConditionReadback.requirePolicy(it)
                    }
            }
        }else null
        val knowledgeContinuity=knowledgeInfo?.optString("knowledgeContinuityPolicy")==knowledgeContinuityPolicy&&
            knowledgeInfo?.optString("continuityPolicy")=="asterion.voice-causal-continuity/1"
        if(knowledgeContinuity)identity.put("knowledgeContinuityPolicy",knowledgeContinuityPolicy)
        val lexicalInfo=if(lines.size>1&&route==null&&(requiredVoice==null||knowledgeContinuity)&&approvedTask==null&&originalSinging==null)
            knowledgeInfo?:NexusVisualKnowledge.read(c,pin,signal){native->
                JSONObject(native.request(JSONObject().put("method","nativeVoicePhrase").put("mode","inspect").put("expected",pin.revision).toString())).also{require(it.getString("revision")==pin.revision)}
            } else null
        val lexicalEnabled=lexicalInfo?.optString("lexicalContinuationPolicy")==lexicalPolicy&&lexicalInfo?.optString("continuityPolicy")=="asterion.voice-causal-continuity/1"
        if(lexicalEnabled)identity.put("voiceLexicalContinuationPolicy",lexicalPolicy)
        val knowledgeArticulationPolicy="asterion.voice-knowledge-articulation-correction/1"
        val oldArticulation=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-phrases/${p.digest(identity)}")
        val oldArticulationRetained=if(requiredVoice!=null&&oldArticulation.isDirectory){
            require(oldArticulation.canonicalFile==oldArticulation)
            File(oldArticulation,"0.json").isFile||File(oldArticulation,"0.json.bak").isFile||
                File(oldArticulation,"phrases.wav").length()>44L||
                File(oldArticulation,"audio-publication.signed").isFile||File(oldArticulation,"audio-publication.signed.bak").isFile
        }else false
        val knowledgeArticulation=route==null&&requiredVoice!=null&&approvedTask==null&&!oldArticulationRetained&&
            NexusVisualKnowledge.read(c,pin,signal){native->
                val info=knowledgeInfo?:JSONObject(native.request(JSONObject().put("method","nativeVoicePhrase").put("mode","inspect")
                    .put("expected",pin.revision).toString()))
                require(info.getString("revision")==pin.revision)
                if(!info.optBoolean("knowledgeArticulationAvailable"))false else{
                    val exact=JSONObject().put("method","nativeVoicePhrase").put("mode","inspect").put("expected",pin.revision)
                        .put("requiredVocalSource",requiredVoice).put("knowledge",knowledge)
                        .put("knowledgeArticulationPolicy",knowledgeArticulationPolicy)
                    if(knowledgeContinuity)exact.put("knowledgeContinuityPolicy",knowledgeContinuityPolicy)
                    val inspected=JSONObject(native.request(exact.toString()))
                    NexusVoiceConditionReadback.requirePolicy(inspected)
                    inspected.getString("revision")==pin.revision&&inspected.optString("knowledgeArticulationPolicy")==knowledgeArticulationPolicy
                }
            }
        if(knowledgeArticulation)identity.put("knowledgeArticulationPolicy",knowledgeArticulationPolicy)
        val lexicalHistoryPolicy="asterion.voice-delivered-lexical-history/1"
        val legacyLexical=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-phrases/${p.digest(identity)}")
        val priorLexicalRetained=if(lexicalEnabled&&legacyLexical.isDirectory){
            require(legacyLexical.canonicalFile==legacyLexical)
            File(legacyLexical,"0.json").isFile||File(legacyLexical,"0.json.bak").isFile||
                File(legacyLexical,"phrases.wav").length()>44L||File(legacyLexical,"audio-publication.signed").isFile||
                File(legacyLexical,"audio-publication.signed.bak").isFile
        }else false
        val lexicalHistoryEnabled=lexicalEnabled&&!priorLexicalRetained&&lexicalInfo?.optString("lexicalHistoryPolicy")==lexicalHistoryPolicy
        if(lexicalHistoryEnabled)identity.put("voiceLexicalHistoryPolicy",lexicalHistoryPolicy)
        val activeLexicalPolicy=if(lexicalHistoryEnabled)lexicalHistoryPolicy else lexicalPolicy
        val formerJoin=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-phrases/${p.digest(identity)}")
        val formerJoinRetained=if(lexicalHistoryEnabled&&formerJoin.isDirectory){
            require(formerJoin.canonicalFile==formerJoin)
            File(formerJoin,"0.json").isFile||File(formerJoin,"0.json.bak").isFile||
                File(formerJoin,"phrases.wav").length()>44L||File(formerJoin,"audio-publication.signed").isFile||
                File(formerJoin,"audio-publication.signed.bak").isFile
        }else false
        val joinEnabled=lexicalHistoryEnabled&&!formerJoinRetained&&lexicalInfo?.optString("phraseJoinPolicy")==NexusVoiceJoin.POLICY
        if(joinEnabled)identity.put("voicePhraseJoinPolicy",NexusVoiceJoin.POLICY)
        val originalJoins=if(literalText&&originalSinging==null&&route==null&&approvedTask==null&&originalSpeechScript!=null)
            NexusVoiceAutoJoins.plan(originalSpeechScript,lines.map{it.getString("text")})else null
        val previousJoin=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-phrases/${p.digest(identity)}")
        val previousJoinRetained=if(originalJoins!=null&&previousJoin.isDirectory){
            require(previousJoin.canonicalFile==previousJoin)
            File(previousJoin,"0.json").isFile||File(previousJoin,"0.json.bak").isFile||
                File(previousJoin,"phrases.wav").length()>44L||File(previousJoin,"audio-publication.signed").isFile||
                File(previousJoin,"audio-publication.signed.bak").isFile
        }else false
        val naturalJoins=originalJoins?.takeUnless{previousJoinRetained}
        if(naturalJoins!=null)identity.put("automaticPhraseJoinPolicy",NexusVoiceAutoJoins.POLICY)
            .put("automaticPhraseSourceDigest",p.digest(checkNotNull(originalSpeechScript)))
            .put("automaticPhraseJoinDigest",p.digest(p.canonical(JSONArray(naturalJoins.continued))))
        val exactPause:((Int,Long)->Long)?=originalSinging?.let{it::pause}?:naturalJoins?.let{it::pause}
        val pausePolicy="asterion.voice-observed-pause-conditioning/1"
        val priorPause=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-phrases/${p.digest(identity)}")
        val priorPauseRetained=if(priorPause.isDirectory){
            require(priorPause.canonicalFile==priorPause)
            File(priorPause,"0.json").isFile||File(priorPause,"0.json.bak").isFile||
                File(priorPause,"phrases.wav").length()>44L||File(priorPause,"audio-publication.signed").isFile||
                File(priorPause,"audio-publication.signed.bak").isFile
        }else false
        val pauseInfo=if(lines.size>1&&!priorPauseRetained&&route==null&&approvedTask==null&&(requiredVoice==null||knowledgeContinuity))
            lexicalInfo?:knowledgeInfo?:NexusVisualKnowledge.read(c,pin,signal){native->
                JSONObject(native.request(JSONObject().put("method","nativeVoicePhrase").put("mode","inspect")
                    .put("expected",pin.revision).toString())).also{require(it.getString("revision")==pin.revision)}
            }else null
        val pauseConditioning=pauseInfo?.optString("pauseConditioningPolicy")==pausePolicy
        if(pauseConditioning)identity.put("voicePauseConditioningPolicy",pausePolicy)
        val oldPronunciation=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-phrases/${p.digest(identity)}")
        val oldPronunciationRetained=if(oldPronunciation.isDirectory){
            require(oldPronunciation.canonicalFile==oldPronunciation)
            File(oldPronunciation,"0.json").isFile||File(oldPronunciation,"0.json.bak").isFile||
                File(oldPronunciation,"phrases.wav").length()>44L||File(oldPronunciation,"audio-publication.signed").isFile||
                File(oldPronunciation,"audio-publication.signed.bak").isFile
        }else false
        val ordinaryAutomatic=route==null&&approvedTask==null&&originalSinging==null&&!oldPronunciationRetained&&
            lines.any(NexusVoicePronunciationChoice::automatic)
        val choiceInfo=if(ordinaryAutomatic)pauseInfo?:lexicalInfo?:knowledgeInfo?:NexusVisualKnowledge.read(c,pin,signal){native->
            JSONObject(native.request(JSONObject().put("method","nativeVoicePhrase").put("mode","inspect")
                .put("expected",pin.revision).toString())).also{require(it.getString("revision")==pin.revision)}
        }else null
        val pronunciationChoice=choiceInfo?.optString("pronunciationChoicePolicy")==NexusVoicePronunciationChoice.POLICY
        if(pronunciationChoice)identity.put("pronunciationChoicePolicy",NexusVoicePronunciationChoice.POLICY)
        val oldSpectral=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-phrases/${p.digest(identity)}")
        val oldSpectralRetained=if(oldSpectral.isDirectory){
            require(oldSpectral.canonicalFile==oldSpectral)
            File(oldSpectral,"0.json").isFile||File(oldSpectral,"0.json.bak").isFile||
                File(oldSpectral,"phrases.wav").length()>44L||File(oldSpectral,"audio-publication.signed").isFile||
                File(oldSpectral,"audio-publication.signed.bak").isFile
        }else false
        val spectralRealization=owned==null&&!oldSpectralRetained&&choiceInfo?.optString("spectralRealizationPolicy")==NexusVoiceSpectralRealization.POLICY
        if(spectralRealization)identity.put("spectralRealizationPolicy",NexusVoiceSpectralRealization.POLICY)
        val oldPitch=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-phrases/${p.digest(identity)}")
        val oldPitchRetained=if(oldPitch.isDirectory){
            require(oldPitch.canonicalFile==oldPitch)
            File(oldPitch,"0.json").isFile||File(oldPitch,"0.json.bak").isFile||
                File(oldPitch,"phrases.wav").length()>44L||File(oldPitch,"audio-publication.signed").isFile||
                File(oldPitch,"audio-publication.signed.bak").isFile
        }else false
        val pitchRealization=owned==null&&!oldPitchRetained&&choiceInfo?.optString("pitchRealizationPolicy")==NexusVoicePitchRealization.POLICY
        if(pitchRealization)identity.put("pitchRealizationPolicy",NexusVoicePitchRealization.POLICY)
        // A score owns its exact notes and durations. Opt in only on the
        // new signed full ordinary controller; retained older takes preserve
        // their original work identity and exact PCM checkpoints.
        val oldScorePitch=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-phrases/${p.digest(identity)}")
        val oldScorePitchRetained=if(oldScorePitch.isDirectory){
            require(oldScorePitch.canonicalFile==oldScorePitch)
            File(oldScorePitch,"0.json").isFile||File(oldScorePitch,"0.json.bak").isFile||
                File(oldScorePitch,"phrases.wav").length()>44L||File(oldScorePitch,"audio-publication.signed").isFile||
                File(oldScorePitch,"audio-publication.signed.bak").isFile
        }else false
        val scorePitchEligible=route==null&&requiredVoice==null&&approvedTask==null&&owned==null&&
            !oldScorePitchRetained&&lines.any(NexusVoicePitchRealization::scored)
        val scorePitchInfo=if(scorePitchEligible)choiceInfo?:pauseInfo?:lexicalInfo?:knowledgeInfo?:NexusVisualKnowledge.read(c,pin,signal){native->
            JSONObject(native.request(JSONObject().put("method","nativeVoicePhrase").put("mode","inspect")
                .put("expected",pin.revision).toString())).also{require(it.getString("revision")==pin.revision)}
        }else null
        val scorePitchRealization=scorePitchInfo?.optString("scorePitchRealizationPolicy")==NexusVoicePitchRealization.SCORE_POLICY
        if(scorePitchRealization)identity.put("scorePitchRealizationPolicy",NexusVoicePitchRealization.SCORE_POLICY)
        val oldArtistEnvelope=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-phrases/${p.digest(identity)}")
        val retainedArtistEnvelope=if(oldArtistEnvelope.isDirectory){
            require(oldArtistEnvelope.canonicalFile==oldArtistEnvelope)
            File(oldArtistEnvelope,"0.json").isFile||File(oldArtistEnvelope,"0.json.bak").isFile||
                File(oldArtistEnvelope,"phrases.wav").length()>44L||File(oldArtistEnvelope,"audio-publication.signed").isFile||
                File(oldArtistEnvelope,"audio-publication.signed.bak").isFile
        }else false
        val artistEnvelope=route==null&&approvedTask==null&&requiredVoice?.optString("profile")=="K05"&&!retainedArtistEnvelope&&
            knowledge.optJSONObject(0)?.optJSONObject("model")?.optString("periodicLaw")=="asterion.knowledge-vocal-periodic-envelope/1"&&
            NexusVisualKnowledge.read(c,pin,signal){native->
                val info=JSONObject(native.request(JSONObject().put("method","nativeVoicePhrase").put("mode","inspect").put("expected",pin.revision)
                    .put("requiredVocalSource",requiredVoice).put("knowledge",knowledge).toString()))
                require(info.getString("revision")==pin.revision)
                info.optString("artistVoiceEnvelopePolicy")==NexusVoiceArtistEnvelope.POLICY
            }
        if(artistEnvelope)identity.put("artistVoiceEnvelopePolicy",NexusVoiceArtistEnvelope.POLICY)
        val artistObservation=if(artistEnvelope)NexusVoiceArtistEnvelope.Summary(checkNotNull(requiredVoice),knowledge)else null
        // Language guidance must not change the identity of an existing take.
        // The acquired controller still resolves the actual pronunciation; an
        // unequivocal script only constrains which signed inventory may answer.
        val previousLanguage=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-phrases/${p.digest(identity)}")
        val languageRetained=previousLanguage.isDirectory&&(File(previousLanguage,"0.json").isFile||File(previousLanguage,"0.json.bak").isFile||
            File(previousLanguage,"phrases.wav").length()>44L||File(previousLanguage,"audio-publication.signed").isFile||File(previousLanguage,"audio-publication.signed.bak").isFile)
        val languageGuidance=route==null&&approvedTask==null&&originalSinging==null&&!languageRetained&&
            lines.any{NexusVoicePronunciationChoice.automatic(it)&&it.getString("language").isEmpty()&&NexusVoiceLanguage.hint(it.getString("text"))!=null}
        if(languageGuidance)identity.put("voiceScriptLanguagePolicy",NexusVoiceLanguage.POLICY)
        // Add the stronger readback only after every earlier take-identity
        // option has been resolved. Already retained takes keep their exact
        // work identity and historical native proof, which is still checked
        // against the literal's actual canonical digest.
        val priorPronunciationWitness=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-phrases/${p.digest(identity)}")
        val existingPronunciationWitness=if(priorPronunciationWitness.isDirectory){
            require(priorPronunciationWitness.canonicalFile==priorPronunciationWitness)
            File(priorPronunciationWitness,"0.json").isFile||File(priorPronunciationWitness,"0.json.bak").isFile||
                File(priorPronunciationWitness,"phrases.wav").length()>44L||File(priorPronunciationWitness,"audio-publication.signed").isFile||
                File(priorPronunciationWitness,"audio-publication.signed.bak").isFile
        }else false
        val pronunciationReadback=pronunciationChoice&&!existingPronunciationWitness&&choiceInfo?.optString("pronunciationReadbackPolicy")==NexusVoicePronunciationChoice.READBACK
        if(pronunciationReadback)identity.put("pronunciationReadbackPolicy",NexusVoicePronunciationChoice.READBACK)
        // A newly acquired signed spectral graph may opt into the measured
        // residual correction. Previous exact takes keep their historical
        // single pass and all earlier request identities unchanged.
        val priorSpectralResidual=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-phrases/${p.digest(identity)}")
        val existingSpectralResidual=if(priorSpectralResidual.isDirectory){
            require(priorSpectralResidual.canonicalFile==priorSpectralResidual)
            File(priorSpectralResidual,"0.json").isFile||File(priorSpectralResidual,"0.json.bak").isFile||
                File(priorSpectralResidual,"phrases.wav").length()>44L||File(priorSpectralResidual,"audio-publication.signed").isFile||File(priorSpectralResidual,"audio-publication.signed.bak").isFile
        }else false
        val spectralResidual=spectralRealization&&!existingSpectralResidual&&choiceInfo?.optString("spectralResidualPolicy")==NexusVoiceSpectralRealization.RESIDUAL_POLICY
        if(spectralResidual)identity.put("spectralResidualPolicy",NexusVoiceSpectralRealization.RESIDUAL_POLICY)
        val key=p.digest(identity)
        val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-phrases/$key")
        require(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdirs()||dir.isDirectory))
        val wave=File(dir,"phrases.wav")
        val oneCopy=NexusPhoneBudget.samePrivateVolume(c)
        var pagedRecovery=false
        fun requestedLanguage(line:JSONObject,inventory:NexusVoiceInventory.Snapshot):String{
            val explicit=line.getString("language")
            return if(!languageGuidance||explicit.isNotEmpty()||!NexusVoicePronunciationChoice.automatic(line))explicit
            else NexusVoiceLanguage.requested(line.getString("text"),inventory.phones.map{it.language})
        }
        if(NexusAudioPublication.recoverWithin(c,pin,dir,wave,key,project,signal,::current){record,length->
                if(languageGuidance)require(record.getString("voiceScriptLanguagePolicy")==NexusVoiceLanguage.POLICY)
                pagedRecovery=record.has("phraseTimeline")
                checkPublication(record,length,maximumWave,reference)
                originalExpressionPhones?.let{ids->
                    NexusIndependentVoiceExpression.verifyRetained(record,ids)
                    val retained=NexusVoiceTimeline.open(c,record,signal::throwIfCanceled)
                    require(retained.size==ids.size)
                    ids.forEachIndexed{i,id->signal.throwIfCanceled();NexusIndependentVoiceExpression.verifyPhrase(retained.row(i),id)}
                }
                methodAuthority?.let{NexusAudioMethodology.verify(record,it)}
                if(pauseConditioning)require(record.getString("voicePauseConditioningPolicy")==pausePolicy)
                if(naturalJoins!=null)for(field in listOf("automaticPhraseJoinPolicy","automaticPhraseSourceDigest","automaticPhraseJoinDigest"))
                    require(record.getString(field)==identity.getString(field))
                if(approvedTask!=null)require(p.same(approvedTask.witness(),record.getJSONObject("signedTask")))
                delivery?.let{require(p.same(it.wire(),record.getJSONObject("voiceDelivery")))}
                if(artistEnvelope)require(record.getString("artistVoiceEnvelopePolicy")==NexusVoiceArtistEnvelope.POLICY)
                if(pitchRealization){
                    require(record.getString("pitchRealizationPolicy")==NexusVoicePitchRealization.POLICY)
                    val retained=NexusVoiceTimeline.open(c,record,signal::throwIfCanceled)
                    require(retained.size==lines.size)
                    for(i in lines.indices)if(NexusVoicePronunciationChoice.automatic(lines[i])){
                        val phrase=retained.row(i)
                        NexusVoicePitchRealization.verify(phrase,phrase.getJSONObject("timeline").getInt("end"),phrase.getInt("channels"))
                    }
                }
                if(scorePitchRealization){
                    require(record.getString("scorePitchRealizationPolicy")==NexusVoicePitchRealization.SCORE_POLICY)
                    val retained=NexusVoiceTimeline.open(c,record,signal::throwIfCanceled)
                    require(retained.size==lines.size)
                    for(i in lines.indices)if(NexusVoicePitchRealization.scored(lines[i])){
                        val phrase=retained.row(i)
                        NexusVoicePitchRealization.verifyScore(phrase,phrase.getJSONObject("timeline").getInt("end"),phrase.getInt("channels"))
                    }
                }
                if(spectralRealization){
                    require(record.getString("spectralRealizationPolicy")==NexusVoiceSpectralRealization.POLICY)
                    if(spectralResidual)require(record.getString("spectralResidualPolicy")==NexusVoiceSpectralRealization.RESIDUAL_POLICY)
                    val retained=NexusVoiceTimeline.open(c,record,signal::throwIfCanceled)
                    require(retained.size==lines.size)
                    for(i in lines.indices)if(NexusVoicePronunciationChoice.automatic(lines[i])){
                        val phrase=retained.row(i)
                        NexusVoiceSpectralRealization.verify(phrase,phrase.getJSONObject("timeline").getInt("end"),phrase.getInt("channels"),spectralResidual)
                    }
                }
                if(pronunciationChoice){
                    require(record.getString("pronunciationChoicePolicy")==NexusVoicePronunciationChoice.POLICY)
                    if(pronunciationReadback)require(record.getString("pronunciationReadbackPolicy")==NexusVoicePronunciationChoice.READBACK)
                    val retained=NexusVoiceTimeline.open(c,record,signal::throwIfCanceled)
                    require(retained.size==lines.size)
                    for(i in lines.indices)if(NexusVoicePronunciationChoice.automatic(lines[i])){
                        val phrase=retained.row(i);val line=lines[i]
                        NexusVoicePronunciationChoice.verify(phrase,line.getString("text"),line.getString("language").ifBlank{phrase.getString("language")},
                            phrase.getJSONObject("timeline").getJSONArray("segments").length(),pronunciationReadback)
                    }
                }
                if(owned!=null){
                    require(p.same(owned,record.getJSONObject("ownedVocalArticulation")))
                    val retained=NexusVoiceTimeline.open(c,record,signal::throwIfCanceled)
                    require(retained.size==lines.size)
                    for(i in lines.indices){
                        val phrase=retained.row(i)
                        NexusVoiceArtists.verifyOrdinary(phrase,owned,phrase.getInt("sampleRate"),phrase.getJSONObject("timeline").getInt("end"))
                    }
                }
                if(requiredVoice!=null){
                    require(p.canonical(knowledge)==p.canonical(record.getJSONArray("knowledge")))
                    NexusVoiceConditionReadback.requirePolicy(record)
                    val phrases=NexusVoiceTimeline.open(c,record,signal::throwIfCanceled)
                    require(phrases.size==lines.size)
                    if(knowledgeContinuity)require(record.getString("knowledgeContinuityPolicy")==knowledgeContinuityPolicy)
                    if(knowledgeArticulation)require(record.getString("knowledgeArticulationPolicy")==knowledgeArticulationPolicy)
                    for(i in 0 until phrases.size){
                        val phrase=phrases.row(i)
                        NexusVoiceConditionReadback.requirePhrase(phrase,requiredVoice,knowledge)
                        if(knowledgeContinuity)require(phrase.getString("knowledgeContinuityPolicy")==knowledgeContinuityPolicy)
                        if(knowledgeArticulation)require(phrase.getString("knowledgeArticulationPolicy")==knowledgeArticulationPolicy)
                        delivery?.let{require(p.same(it.wire(),phrase.getJSONObject("voiceDelivery")))}
                        if(joinEnabled){
                            val fit=phrase.getJSONObject("phraseJoinFit")
                            NexusVoiceJoin.verify(fit,phrase.getString("wavSha256"))
                            val body=phrase.getJSONObject("voiceContinuity").getJSONObject("body")
                            require(body.getJSONObject("joinTail").getString("pcmSha256")==body.getString("lastPcmSha256"))
                        }
                        if(lexicalHistoryEnabled){
                            val history=phrase.getJSONObject("voiceContinuity").getJSONObject("body").getJSONObject("lexicalHistory")
                            require(history.getString("policy")==lexicalHistoryPolicy&&history.getInt("through")==i+1&&
                                history.getString("digest")==phrase.getJSONObject("lexicalContinuation").getString("nextHistoryDigest"))
                        }
                    }
                }
            }){
            if(!pagedRecovery)for(i in lines.indices)AtomicFile(File(dir,"$i.json")).delete()
            progress("Recovered the exact retained Voice performance")
            return@learningLease NexusAudioPublication.saved(c,pin,dir,key,project)
        }
        require(!reopenOnly){"No completed take for these settings. Recheck the Voice inventory to render."}
        NexusAudioPublication.beforeWriting(wave)
        fun renderRead(block:(org.asterion.runtime.NativePackage)->NexusIntegratedResults.Saved):NexusIntegratedResults.Saved=
            if(owned==null)NexusVisualKnowledge.read(c,pin,signal,block)else NexusVoiceArtists.ordinaryRead(c,pin,owned,signal,block)
        renderRead{native->
            approvedTask?.verifyNative(native,signal)
            val procedure=methodology?.let{NexusAudioMethodology.prepare(c,it,checkNotNull(methodAuthority),pin,native,
                JSONObject().put("phraseCount",lines.size).put("pauseMs",gapMs).put("scored",originalSinging!=null),signal)}
            procedure?.boundSteps(c,key)
            fun invoke(q:JSONObject):JSONObject{
                signal.throwIfCanceled()
                if(requiredVoice!=null)q.put("requiredVocalSource",requiredVoice).put("knowledge",knowledge)
                owned?.let{q.put("ownedVocalArticulation",it)}
                if(knowledgeContinuity)q.put("knowledgeContinuityPolicy",knowledgeContinuityPolicy)
                if(knowledgeArticulation)q.put("knowledgeArticulationPolicy",knowledgeArticulationPolicy)
                if(q.getString("mode")!="inspect")delivery?.let{q.put("voiceDelivery",it.wire())}
                if(q.getString("mode")!="inspect")learnedRoute?.let{q.put("audioSpecialistRoute",it)}
                val raw=native.request(q.put("method","nativeVoicePhrase").put("expected",pin.revision).toString())
                return JSONObject(raw).also{
                    require(it.getString("revision")==pin.revision)
                    if(q.getString("mode")!="inspect")learnedRoute?.let{route->require(p.same(route,it.getJSONObject("audioSpecialistSelection")))}
                    it.optJSONObject("performanceFit")?.let{fit->
                        require(fit.getString("policy")=="asterion.voice-measured-performance/1"&&
                            p.sha.matches(fit.getString("targetDigest"))&&fit.getDouble("error").isFinite()&&
                            !fit.getBoolean("claimsIntelligibility")&&!fit.getBoolean("claimsIdentity"))
                        fit.optJSONObject("prosody")?.let{prosody->
                            require(prosody.getString("policy")=="asterion.voice-prosody-hierarchy/1"&&prosody.getLong("observedCoordinates")>=0L)
                            for(key in listOf("extraError","contourError"))require(prosody.isNull(key)||prosody.getDouble(key).let{it.isFinite()&&it>=0.0})
                            prosody.optJSONObject("spectralEnvelope")?.let{spectral->
                                require(spectral.getString("policy")=="asterion.voice-observed-spectral-envelope/1"&&
                                    !spectral.getBoolean("claimsIntelligibility")&&!spectral.getBoolean("claimsIdentity"))
                                val slots=spectral.getJSONArray("observedSlots");var last=-1L
                                for(i in 0 until slots.length()){val slot=slots.getLong(i);require(slot>last);last=slot}
                                require((slots.length()==0)==spectral.isNull("error"))
                                if(!spectral.isNull("error"))require(spectral.getDouble("error").let{n->n.isFinite()&&n>=0.0})
                            }
                            prosody.optJSONObject("pitchContour")?.let{pitch->
                                require(pitch.getString("policy") in setOf("asterion.voice-observed-pitch-contour/1","asterion.voice-observed-relative-pitch-contour/1")&&
                                    !pitch.getBoolean("claimsIntelligibility")&&!pitch.getBoolean("claimsIdentity"))
                                for((metric,support) in listOf("pitchError" to "observedPitchSlots","periodicityError" to "observedPeriodicitySlots")){
                                    val slots=pitch.getJSONArray(support);var last=-1L
                                    for(i in 0 until slots.length()){val slot=slots.getLong(i);require(slot>last);last=slot}
                                    require((slots.length()==0)==pitch.isNull(metric))
                                    if(!pitch.isNull(metric))require(pitch.getDouble(metric).let{n->n.isFinite()&&n>=0.0})
                                }
                            }
                        }
                    }
                    fun articulationFit(fit:JSONObject){
                        require(fit.getString("policy")=="asterion.voice-acoustic-articulation-readback/1"&&
                            p.sha.matches(fit.getString("targetDigest"))&&p.sha.matches(fit.getString("wavSha256"))&&
                            fit.getString("observer").isNotBlank()&&fit.getLong("frameStride")>0L&&
                            fit.getLong("validAcousticFrames")>0L&&fit.getLong("targetPhones")>0L&&fit.getLong("observedPhones")>=0L&&
                            fit.getLong("phoneEditDistance")>=0L&&fit.getDouble("ctcNll").let{n->n.isFinite()&&n>=0.0}&&
                            !fit.getBoolean("claimsIndependentIntelligibility")&&!fit.getBoolean("claimsIdentity"))
                    }
                    it.optJSONObject("articulationFit")?.let{fit->
                        articulationFit(fit);require(fit.getString("wavSha256")==it.getString("wavSha256"))
                    }
                    it.optJSONObject("scoreDynamicsFit")?.let{fit->NexusVoiceScoreDynamics.verify(fit,it.getString("wavSha256"))}
                    it.optJSONObject("phraseJoinFit")?.let{fit->NexusVoiceJoin.verify(fit,it.getString("wavSha256"))}
                    it.optJSONObject("performanceRetake")?.let{proof->
                        require(proof.getString("policy")=="asterion.voice-measured-performance/1"&&
                            !proof.getBoolean("claimsIndependentAcceptance"))
                        val selected=proof.getBoolean("selected")
                        if(proof.has("state"))require(!selected&&proof.getString("state") in setOf("insufficient-operation-resources","alternative-unresolved"))
                        else{
                            val baseline=proof.getString("baseline");val candidate=proof.getString("candidate")
                            require(p.sha.matches(baseline)&&p.sha.matches(candidate)&&it.getString("wavSha256")== (if(selected)candidate else baseline))
                            val acousticImprovement=!proof.isNull("candidateError")&&!proof.isNull("baselineError")&&
                                proof.getDouble("candidateError")+1e-6<proof.getDouble("baselineError")
                            var articulatedImprovement=false
                            proof.optJSONObject("articulation")?.let{comparison->
                                require(comparison.getString("policy")=="asterion.voice-acoustic-articulation-readback/1"&&
                                    !comparison.getBoolean("claimsIndependentIntelligibility"))
                                val a=comparison.getJSONObject("baseline");articulationFit(a)
                                require(a.getString("wavSha256")==baseline)
                                val z=comparison.optJSONObject("candidate")
                                var nonregressive=false
                                if(z!=null){
                                    articulationFit(z);require(z.getString("wavSha256")==candidate)
                                    val comparable=listOf("targetDigest","observer","validAcousticFrames","targetPhones").all{k->a.get(k)==z.get(k)}
                                    nonregressive=comparable&&z.getLong("phoneEditDistance")<=a.getLong("phoneEditDistance")&&
                                        z.getDouble("ctcNll")<=a.getDouble("ctcNll")+1e-6
                                    articulatedImprovement=nonregressive&&(z.getLong("phoneEditDistance")<a.getLong("phoneEditDistance")||
                                        z.getDouble("ctcNll")+1e-6<a.getDouble("ctcNll"))
                                }
                                require(comparison.getBoolean("nonregressive")==nonregressive&&comparison.getBoolean("improved")==articulatedImprovement)
                                if(selected)require(nonregressive&&p.same(checkNotNull(z),it.getJSONObject("articulationFit")))
                                else require(p.same(a,it.getJSONObject("articulationFit")))
                            }
                            var dynamicImprovement=false
                            proof.optJSONObject("scoreDynamics")?.let{comparison->
                                require(comparison.getString("policy")==NexusVoiceScoreDynamics.POLICY&&!comparison.getBoolean("claimsMusicalQuality"))
                                val a=comparison.getJSONObject("baseline");NexusVoiceScoreDynamics.verify(a,baseline)
                                val z=comparison.optJSONObject("candidate");z?.let{NexusVoiceScoreDynamics.verify(it,candidate)}
                                val (nonregressive,improved)=NexusVoiceScoreDynamics.compare(a,z)
                                require(comparison.getBoolean("nonregressive")==nonregressive&&comparison.getBoolean("improved")==improved)
                                dynamicImprovement=improved
                                if(selected)require(nonregressive&&(if(z==null)!it.has("scoreDynamicsFit") else p.same(z,it.getJSONObject("scoreDynamicsFit"))))
                                else require(p.same(a,it.getJSONObject("scoreDynamicsFit")))
                            }
                            var joinImprovement=false
                            proof.optJSONObject("phraseJoin")?.let{comparison->
                                require(comparison.getString("policy")==NexusVoiceJoin.POLICY)
                                val a=comparison.getJSONObject("baseline");NexusVoiceJoin.verify(a,baseline)
                                val z=comparison.optJSONObject("candidate");z?.let{NexusVoiceJoin.verify(it,candidate)}
                                val (nonregressive,improved)=NexusVoiceJoin.compare(a,z)
                                require(comparison.getBoolean("nonregressive")==nonregressive&&comparison.getBoolean("improved")==improved)
                                joinImprovement=improved
                                if(selected)require(nonregressive&&p.same(checkNotNull(z),it.getJSONObject("phraseJoinFit")))
                                else require(p.same(a,it.getJSONObject("phraseJoinFit")))
                            }
                            proof.optJSONObject("causalRefinement")?.let{causal->
                                require(causal.getString("policy")=="asterion.voice-intra-phrase-causal-refinement/1"&&
                                    causal.getString("sourceWavSha256")==baseline&&causal.getString("candidateWavSha256")==candidate&&
                                    p.sha.matches(causal.getString("conditioningDigest"))&&causal.getLong("observedRows")>0L&&
                                    causal.getBoolean("sameSeed")&&!causal.getBoolean("usesFutureTarget")&&!causal.getBoolean("claimsCanonicalIdentity"))
                                require(causal.optString("tailPolicy")==it.optString("causalTailProjection"))
                                require(causal.isNull("candidateObservationDigest")==causal.isNull("meanNormalizedPrefixDrift"))
                                if(!causal.isNull("candidateObservationDigest"))require(p.sha.matches(causal.getString("candidateObservationDigest"))&&
                                    causal.getDouble("meanNormalizedPrefixDrift").let{n->n.isFinite()&&n>=0.0})
                                if(selected)require(!causal.isNull("candidateObservationDigest")&&
                                    it.getString("intraPhraseConditioningDigest")==causal.getString("conditioningDigest"))
                                else require(!it.has("intraPhraseConditioningDigest"))
                            }
                            if(selected)require(candidate!=baseline&&(acousticImprovement||(articulatedImprovement||dynamicImprovement||joinImprovement)&&
                                proof.getDouble("candidateError")<=proof.getDouble("baselineError")+1e-6))
                        }
                    }
                    if(requiredVoice!=null){
                        if(q.get("mode")=="inspect")NexusVoiceConditionReadback.requirePolicy(it)
                        else NexusVoiceConditionReadback.requirePhrase(it,requiredVoice,knowledge)
                    }
                }
            }
            val limits=invoke(JSONObject().put("mode","inspect"))
            if(owned!=null)require(limits.getString("ownedVocalArticulationPolicy")==NexusVoiceArtists.OWNED_POLICY&&
                limits.getBoolean("ownedVocalArticulationActive")&&p.same(limits.getJSONObject("ownedVocalArticulationSource"),owned.getJSONObject("source")))

            require(delivery==null||limits.optString("deliveryControlPolicy")==NexusVoiceDelivery.POLICY){"The selected Voice edition has no acquired delivery control."}
            require(!pitchRealization||limits.optString("pitchRealizationPolicy")==NexusVoicePitchRealization.POLICY){"The selected Voice edition has no acquired pitch realization."}
            require(!scorePitchRealization||limits.optString("scorePitchRealizationPolicy")==NexusVoicePitchRealization.SCORE_POLICY){"The selected Voice edition has no acquired own-wave score pitch realization."}
            require(!spectralRealization||limits.optString("spectralRealizationPolicy")==NexusVoiceSpectralRealization.POLICY){"The selected Voice edition has no acquired spectral realization."}
            require(!spectralResidual||limits.optString("spectralResidualPolicy")==NexusVoiceSpectralRealization.RESIDUAL_POLICY){"The retained Voice edition cannot execute its signed measured residual correction."}
            require(!pronunciationChoice||limits.optString("pronunciationChoicePolicy")==NexusVoicePronunciationChoice.POLICY){"The selected Voice edition has no acquired literal pronunciation selector."}
            require(!pronunciationReadback||limits.optString("pronunciationReadbackPolicy")==NexusVoicePronunciationChoice.READBACK){"The current native Voice runtime cannot bind the exact literal and emitted phonetic roster."}
            val continuityAvailable=limits.optString("continuityPolicy")=="asterion.voice-causal-continuity/1"&&
                route==null&&(requiredVoice==null||knowledgeContinuity)&&approvedTask==null
            val existingFirst=if(continuityAvailable)try{NexusVoiceTimeline.read(dir,0)}catch(e:java.io.FileNotFoundException){
                if(File(dir,"0.json").exists())throw e else null
            }else null
            // Do not change request identity halfway through an older
            // already-retained work produced without causal state.
            val continuityEnabled=continuityAvailable&&(existingFirst==null||existingFirst.has("voiceContinuity"))
            require(!lexicalEnabled||continuityEnabled&&limits.optString("lexicalContinuationPolicy")==lexicalPolicy)
            require(!lexicalHistoryEnabled||limits.optString("lexicalHistoryPolicy")==lexicalHistoryPolicy)
            require(!joinEnabled||limits.optString("phraseJoinPolicy")==NexusVoiceJoin.POLICY)
            require(!pauseConditioning||continuityEnabled&&limits.optString("pauseConditioningPolicy")==pausePolicy)
            val tailEnabled=continuityEnabled&&limits.optString("causalTailProjection")=="asterion.voice-acoustic-short-tail/1"
            var continuityState:JSONObject?=null
            var observedVoiceFrames=0L
            val inventory=NexusVoiceInventory.read(limits,pin.revision)
            originalExpressionPhone?.let{id->
                val phone=requireNotNull(inventory.phones.singleOrNull{it.id==id&&it.event!=null}){"The acquired native expression is no longer available"}
                require(script==NexusVoiceScore.line(inventory,checkNotNull(phone.event).label,listOf(NexusVoiceScore.Pick(phone,null,null)),false))
            }
            originalExpressionPhones?.let{ids->
                require(script==NexusIndependentVoiceExpression.script(inventory,ids)&&lines.size==ids.size)
            }
            val rate=inventory.rate
            val maximum=inventory.samples.toLong()
            val clock=NexusVoiceScore.bounds(lines,inventory,gapMs,route!=null,signal::throwIfCanceled,route?.phraseSequence==true,exactPause)
            val gap=clock.gap
            val lower=clock.minimumWave
            procedure?.observe("plan-voice-clock",JSONObject().put("minimumWaveBytes",lower).put("gapFrames",gap)
                .put("nativeInventoryDigest",p.digest(limits)),
                JSONObject().put("minimumWaveBytes",lower).put("sampleRate",rate).put("gapFrames",gap).put("clockPlanned",true))
            require(lower<=maximumWave){"Allow at least ${clock.minimumMiB} MiB for the notes and pauses."}
            require(NexusPhoneBudget.spendable(dir)>=NexusPhoneBudget.privateAudioPeak(lower,16L shl 20,oneCopy)-minOf(lower,wave.length())){
                "Not enough private space for the verified WAV and the recovery reserve."
            }
            val block=ByteArray(48*1024)
            var channels=0
            var frames=0
            var chain=key
            var firstLanguage:String?=null
            val finalWaveDigest=RandomAccessFile(wave,"rw").use{out->
                var offset=44L
                for((index,line) in lines.withIndex()){
                    signal.throwIfCanceled()
                    progress("Phrase ${index+1} of ${lines.size} · $frames frames retained")
                    val checkpoint=AtomicFile(File(dir,"$index.json"))
                    val locale=requestedLanguage(line,inventory)
                    val request=p.copy(line).put("language",locale).put("mode","produce").put("knowledge",knowledge)
                        .put("seed",if(route==null)JSONArray(p.digest("$key/$index").chunked(2).map{it.toInt(16)})else JSONArray(List(32){0}))
                    if(artistEnvelope)request.put("artistVoiceEnvelopePolicy",NexusVoiceArtistEnvelope.POLICY)
                    owned?.let{request.put("ownedVocalArticulation",it)}
                    val realizePitch=pitchRealization&&NexusVoicePronunciationChoice.automatic(line)
                    if(realizePitch)request.put("pitchRealizationPolicy",NexusVoicePitchRealization.POLICY)
                    val realizeScorePitch=scorePitchRealization&&NexusVoicePitchRealization.scored(line)
                    if(realizeScorePitch)request.put("scorePitchRealizationPolicy",NexusVoicePitchRealization.SCORE_POLICY)
                    val realizeSpectrum=spectralRealization&&NexusVoicePronunciationChoice.automatic(line)
                    if(realizeSpectrum)request.put("spectralRealizationPolicy",NexusVoiceSpectralRealization.POLICY)
                    if(realizeSpectrum&&spectralResidual)request.put("spectralResidualPolicy",NexusVoiceSpectralRealization.RESIDUAL_POLICY)
                    val choosePronunciation=pronunciationChoice&&NexusVoicePronunciationChoice.automatic(line)
                    if(choosePronunciation)request.put("pronunciationChoicePolicy",NexusVoicePronunciationChoice.POLICY)
                    if(choosePronunciation&&pronunciationReadback)request.put("pronunciationReadbackPolicy",NexusVoicePronunciationChoice.READBACK)
                    if(knowledgeContinuity)request.put("knowledgeContinuityPolicy",knowledgeContinuityPolicy)
                    if(knowledgeArticulation)request.put("knowledgeArticulationPolicy",knowledgeArticulationPolicy)
                    delivery?.let{request.put("voiceDelivery",it.wire())}
                    if(continuityEnabled){
                        val continuity=JSONObject().put("policy","asterion.voice-causal-continuity/1").put("root",key).put("phrase",index)
                        if(index>0)continuity.put("previous",checkNotNull(continuityState){"The verified prior Voice continuity state is missing."})
                        if(joinEnabled)continuity.put("join",JSONObject().put("policy",NexusVoiceJoin.POLICY)
                            .put("pauseFrames",exactPause?.invoke(index,gap)?:if(index==0)0L else gap))
                        if(pauseConditioning)continuity.put("acousticPause",JSONObject().put("policy",pausePolicy)
                            .put("frames",exactPause?.invoke(index,gap)?:if(index==0)0L else gap))
                        request.put("continuity",continuity)
                    }
                    if(lexicalEnabled)request.put("lexicalContinuation",JSONObject().put("policy",activeLexicalPolicy)
                        .put("previousText",if(index==0)"" else if(lexicalHistoryEnabled)
                            checkNotNull(continuityState).getJSONObject("body").getJSONObject("lexicalHistory").getString("text")
                        else lines[index-1].getString("text")))
                    val requestId=p.digest(request)
                    val prior=try{
                        checkpoint.openRead().use{
                            require(NexusJournalWire.admitLocal(it.channel.size()))
                            JSONObject(it.readBytes().toString(Charsets.UTF_8))
                        }
                    }catch(e:java.io.FileNotFoundException){if(checkpoint.baseFile.exists())throw e else null}
                    val fresh=if(prior==null){
                        NexusPhoneBudget.ready(c,signal)
                        invoke(request)
                    }else null
                    val record=prior?:checkNotNull(fresh)
                    originalExpressionPhones?.let{NexusIndependentVoiceExpression.verifyPhrase(record,it[index])}
                    if(realizePitch)NexusVoicePitchRealization.verify(record,record.getJSONObject("timeline").getInt("end"),record.getInt("channels"))
                    if(realizeScorePitch)NexusVoicePitchRealization.verifyScore(record,record.getJSONObject("timeline").getInt("end"),record.getInt("channels"))
                    if(realizeSpectrum)NexusVoiceSpectralRealization.verify(record,record.getJSONObject("timeline").getInt("end"),record.getInt("channels"),spectralResidual)
                    if(locale.isNotEmpty())require(record.getString("language")==locale){"The acquired Voice renderer changed the requested language."}
                    if(choosePronunciation)NexusVoicePronunciationChoice.verify(record,line.getString("text"),locale.ifBlank{record.getString("language")},
                        record.getJSONObject("timeline").getJSONArray("segments").length(),pronunciationReadback)
                    if(requiredVoice!=null)NexusVoiceConditionReadback.requirePhrase(record,requiredVoice,knowledge)
                    owned?.let{NexusVoiceArtists.verifyOrdinary(record,it,record.getInt("sampleRate"),record.getJSONObject("timeline").getInt("end"))}
                    if(knowledgeContinuity)require(record.getString("knowledgeContinuityPolicy")==knowledgeContinuityPolicy)
                    if(knowledgeArticulation)require(record.getString("knowledgeArticulationPolicy")==knowledgeArticulationPolicy)
                    delivery?.let{require(p.same(it.wire(),record.getJSONObject("voiceDelivery")))}
                    val n=record.getJSONObject("timeline").getInt("end")
                    if(line.has("originalSingingSource")){
                        require(record.getString("scoreConditioningPolicy")=="asterion.voice-source-score-conditioned-performance/1"&&p.sha.matches(record.getString("scoreConditioningDigest"))){"The acquired native voice did not consume the exact planned expressive score."}
                    }
                    val count=record.getInt("channels")
                    if(originalSinging!=null){
                        val notes=line.getJSONArray("notes")
                        val exact=(0 until notes.length()).fold(0L){total,j->Math.addExact(total,notes.getJSONObject(j).getLong("samples"))}
                        require(n.toLong()==exact){"The sung render shifted the exact planned note clock."}
                    }
                    require(n in 1..maximum&&count in 1..8&&record.getInt("sampleRate")==rate&&record.getString("revision")==pin.revision)
                    if(route!=null)require(count==2&&rate in 8000..48000&&n>=128){"This vocal output falls outside the signed review conditions."}
                    if(route!=null&&lines.size==2){
                        val language=record.getString("language")
                        require(language.isNotBlank()&&(index==0||language==firstLanguage)){
                            "The reviewed pair requires one language. Use the general edition to change languages."
                        }
                        firstLanguage=language
                    }
                    if(index==0)channels=count
                    require(count==channels){"Vocal channel layout changed"}
                    val pause=Math.toIntExact(exactPause?.invoke(index,gap)?:if(index==0)0L else gap)
                    val firstFrame=Math.addExact(frames,pause)
                    val lastFrame=Math.addExact(firstFrame,n)
                    val words=Math.multiplyExact(channels,n)
                    val silence=pause.toLong()*channels
                    val next=44L+3L*channels*lastFrame
                    val physical=NexusSoundWaveContainer.alignedBytes(lastFrame.toLong(),channels)
                    require(physical<=maximumWave){
                        "WAV exceeds the approved allowance. Increase the WAV limit and resume with the same settings."
                    }
                    // Only charge bytes missing from the working file; the
                    // Fallback retained copy, timelines and recovery reserve coexist.
                    val additional=maxOf(0L,physical-out.length())
                    require(NexusPhoneBudget.spendable(dir)>=additional+(if(oneCopy)0L else physical)+(16L shl 20)){
                        "Keep this phrase journal and free space for both WAVs and the recovery reserve."
                    }
                    fun separate(rendered:JSONObject):JSONArray {
                        val samples=rendered.getJSONArray("pcm24")
                        require(samples.length()==words)
                        rendered.remove("pcm24")
                        rendered.put("previous",chain).put("request",requestId).put("offset",offset).put("startFrame",firstFrame)
                        originalSinging?.let{rendered.put("originalSingingPlan",it.evidence[index])}
                        return samples
                    }
                    val check=signal::throwIfCanceled
                    if(prior!=null){
                        originalSinging?.let{require(p.same(it.evidence[index],prior.getJSONObject("originalSingingPlan")))}
                        require(prior.getString("request")==requestId&&prior.getString("previous")==chain&&
                            prior.getLong("offset")==offset&&prior.getInt("startFrame")==firstFrame)
                        val expected=prior.getString("pcmDigest")
                        require(p.sha.matches(expected))
                        if(NexusVoicePhraseAudio.diskDigest(out,offset,next,block,check)!=expected){
                            progress("Restoring phrase ${index+1} from its original native render")
                            current()
                            NexusPhoneBudget.ready(c,signal)
                            val restored=invoke(request)
                            val samples=separate(restored)
                            require(p.same(restored.put("pcmDigest",expected),prior)){
                                "This phrase no longer matches its checkpoint. The original progress was kept."
                            }
                            NexusVoicePhraseAudio.restore(out,offset,next,silence,samples,block,expected,check){
                                current()
                            }
                        }
                    }else{
                        val pcm=separate(record)
                        record.put("pcmDigest",NexusVoicePhraseAudio.write(out,offset,next,silence,pcm,block,check))
                    }
                    if(prior==null){
                        signal.throwIfCanceled()
                        out.fd.sync()
                        NexusVoiceTimeline.write(dir,index,record,check)
                    }
                    if(continuityEnabled){
                        // This row is now bound to its actual durable PCM.
                        // Restore the compact native moment state directly
                        // from the existing phrase journal on resume, without
                        // re-reading or re-estimating the earlier waveform.
                        val state=record.getJSONObject("voiceContinuity")
                        val body=state.getJSONObject("body")
                        observedVoiceFrames=Math.addExact(observedVoiceFrames,n.toLong())
                        require(record.getString("continuityPolicy")=="asterion.voice-causal-continuity/1"&&
                            p.sha.matches(state.getString("digest"))&&body.getString("schema")=="asterion.voice-causal-continuity/1"&&
                            body.getString("root")==key&&body.getString("revision")==pin.revision&&body.getInt("nextPhrase")==index+1&&
                            body.getInt("rate")==rate&&body.getLong("observedFrames")==observedVoiceFrames&&
                            body.getString("lastWavSha256")==record.getString("wavSha256")&&p.sha.matches(body.getString("lastPcmSha256"))&&
                            !body.getBoolean("claimsCanonicalIdentity"))
                        if(pauseConditioning){
                            require(body.getString("pauseConditioningPolicy")==pausePolicy&&body.getLong("pauseBeforeFrames")==pause.toLong())
                            if(index>0){
                                val conditioned=record.getJSONObject("continuityConditioning")
                                require(conditioned.getString("pauseConditioningPolicy")==pausePolicy&&conditioned.getLong("observedSilenceFrames")==pause.toLong())
                            }
                        }else require(!body.has("pauseConditioningPolicy"))
                        if(knowledgeContinuity){
                            val digest=body.getString("selectedKnowledgeDigest");require(p.sha.matches(digest))
                            continuityState?.let{previous->require(previous.getJSONObject("body").getString("selectedKnowledgeDigest")==digest)}
                        }
                        if(tailEnabled){
                            val tail=body.getJSONObject("recentTail")
                            require(record.getString("causalTailProjection")=="asterion.voice-acoustic-short-tail/1"&&tail.getString("policy")==record.getString("causalTailProjection")&&
                                tail.getLong("frames")==n.toLong()&&tail.getString("pcmSha256")==body.getString("lastPcmSha256")&&tail.getJSONArray("values").length()==8)
                            for(j in 0 until 8)require(tail.getJSONArray("values").getString(j).matches(Regex("[0-9a-f]{16}")))
                        }else require(!body.has("recentTail"))
                        if(joinEnabled)NexusVoiceJoin.requireDelivered(record,body,continuityState,pause.toLong(),rate,channels,n)
                        else require(!body.has("joinTail"))
                        if(lexicalEnabled){
                            val lexical=record.getJSONObject("lexicalContinuation")
                            require(lexical.getString("policy")==activeLexicalPolicy&&body.getString("lexicalContinuationPolicy")==activeLexicalPolicy&&
                                body.getString("lastTextDigest")==lexical.getString("currentTextDigest")&&p.sha.matches(lexical.getString("currentTextDigest"))&&
                                p.sha.matches(lexical.getString("instructionDigest"))&&!lexical.getBoolean("usesFutureTarget")&&!lexical.getBoolean("claimsIdentity"))
                            if(lexicalHistoryEnabled){
                                val history=body.getJSONObject("lexicalHistory")
                                require(history.getString("policy")==lexicalHistoryPolicy&&history.getInt("through")==index+1&&
                                    history.getInt("capacity")==lexical.getInt("historyCapacity")&&history.getInt("capacity")>0&&
                                    p.utf8(history.getString("text")).size==lexical.getInt("nextHistoryBytes")&&
                                    lexical.getInt("nextHistoryBytes")<=history.getInt("capacity")&&
                                    history.getString("digest")==lexical.getString("nextHistoryDigest")&&
                                    p.sha.matches(history.getString("digest")))
                                if(index>0)require(lexical.getString("previousTextDigest")==checkNotNull(continuityState).getJSONObject("body").getJSONObject("lexicalHistory").getString("digest"))
                            }else{
                                require(!body.has("lexicalHistory"))
                                if(index>0)require(lexical.getString("previousTextDigest")==checkNotNull(continuityState).getJSONObject("body").getString("lastTextDigest"))
                            }
                            if(index==0)require(lexical.getInt("instructionBytes")==0)
                        }
                        if(index==0)require(!record.has("continuityConditioning"))
                        else{
                            val binding=record.getJSONObject("continuityConditioning")
                            require(binding.optString("tailPolicy")==record.optString("causalTailProjection"))
                            if(knowledgeContinuity)require(binding.getString("selectedKnowledgeDigest")==body.getString("selectedKnowledgeDigest"))
                            require(binding.getString("policy")=="asterion.voice-causal-continuity/1"&&
                                binding.getString("previousDigest")==checkNotNull(continuityState).getString("digest")&&
                                binding.getLong("observedFrames")==observedVoiceFrames-n&&p.sha.matches(binding.getString("conditionDigest"))&&
                                !binding.getBoolean("usesFutureTarget")&&!binding.getBoolean("claimsCanonicalIdentity"))
                        }
                        continuityState=state
                    }
                    artistObservation?.append(record)
                    chain=p.digest(record)
                    offset=next;frames=lastFrame
                }
                val pad=NexusSoundWaveContainer.finalizePcm(out,frames.toLong(),channels,
                    NexusArrangement.header(frames,rate,channels),signal::throwIfCanceled)
                if(pad!=0)identity.put("wavePadBytes",pad)
                NexusVoicePhraseAudio.finalizedDigest(out,frames,rate,channels,gap,pin.revision,key,chain,
                    lines.size,{i->NexusVoiceTimeline.read(dir,i)},pad,block,signal::throwIfCanceled,exactPause)
            }
            signal.throwIfCanceled()
            // The grant is for this explicit render, not part of the seeded
            // synthesis. A larger approved retry can reuse the exact prefix.
            if(continuityEnabled)identity.put("voiceContinuityPolicy","asterion.voice-causal-continuity/1")
                .put("finalVoiceContinuity",checkNotNull(continuityState).getString("digest"))
            identity.put("maximumWaveBytes",maximumWave)
            identity.put("audioWork",key).put("waveSha256",finalWaveDigest)
            identity.put("chain",chain).put("phraseTimeline",NexusVoiceTimeline.seal(dir,key,lines.size,chain,signal::throwIfCanceled))
                .put("frames",frames).put("sampleRate",rate)
                .put("channels",channels).put("intelligibility","unverified").put("canonicalIdentity",JSONObject.NULL)
            originalExpressionPhones?.let{identity.put("originalExpressionTimelineDigest",p.digest(identity.getJSONObject("phraseTimeline")))}
            artistObservation?.finish(finalWaveDigest,identity.getJSONObject("phraseTimeline"))?.let{identity.put("artistVoiceEnvelopeSummary",it)}
            if(reference!=null)identity.put("listeningReference",reference)
            current()
            approvedTask?.verifyNative(native,signal)
            procedure?.finish(wave,finalWaveDigest,frames.toLong(),rate,channels)?.let{identity.put("audioMethodologyExecution",it)}
            NexusAudioPublication.seal(c,pin,dir,wave,key,identity,project,signal)
            NexusIntegratedResults.retainPhrases(c,pin,wave,identity,signal,project,::current)
            NexusAudioPublication.releaseWorkAlias(wave)
            // Keep immutable per-phrase evidence and its compact signed
            // index; only the redundant working WAV alias is disposable.
            NexusAudioPublication.saved(c,pin,dir,key,project)
        }
    }
}

@Composable
internal fun NexusVoicePhraseEditor(activity:NexusArrangementActivity,pin:NexusPrivateReviewSource.Binding){
    val c=activity.applicationContext
    val scope=rememberCoroutineScope()
    var dialogue by remember{mutableStateOf(false)}
    if(dialogue){
        NexusVoiceDialogueEditor(activity,pin,activity.intent.getStringExtra("project").orEmpty()){dialogue=false}
        return
    }
    var script by remember{mutableStateOf("")}
    var suggested by remember(pin.sha){mutableStateOf<Pair<String,NexusVoicePhrasePlan.Draft>?>(null)}
    var planning by remember(pin.sha){mutableStateOf(false)}
    var retaking by remember(pin.sha){mutableStateOf(false)}
    val permit=activity.intent.getStringExtra(NexusMeasuredProduction.EXTRA)
    val measured=permit!=null
    val simpleTask = !measured && activity.intent.getBooleanExtra(NexusFirstUse.SIMPLE_TASK,false)
    val project=activity.intent.getStringExtra("project").orEmpty()
    var savedDirection by remember(pin,project,simpleTask){mutableStateOf<NexusVoiceDirections.Direction?>(null)}
    var missingVoice by remember(pin){mutableStateOf<String?>(null)}
    var chooseVoice by remember(pin){mutableStateOf(false)}
    var details by remember { mutableStateOf(false) }
    val showDetails = !simpleTask || details
    var phraseSequence by remember(pin,permit){mutableStateOf(false)}
    var seed by remember{mutableStateOf(if(measured)"0" else "1")}
    var listening by remember{mutableStateOf(false)}
    var eventChoice by remember(pin){mutableStateOf<NexusVoiceDirections.EventChoice?>(null)}
    var singingMode by remember(pin){mutableStateOf(false)}
    var retainedSinging by remember(pin){mutableStateOf<String?>(null)}
    var eventPicker by remember(pin){mutableStateOf(false)}
    var gap by remember{mutableStateOf(if(measured)"0" else "120")}
    var paceText by remember{mutableStateOf("1.0")}
    var stressEmphasis by remember{mutableStateOf(0f)}
    var maximum by remember{mutableStateOf("4096")}
    var status by remember{mutableStateOf("")}
    var inventory by remember{mutableStateOf<NexusVoiceInventory.Snapshot?>(null)}
    var characters by remember{mutableStateOf(emptyList<JSONObject>())}
    var methods by remember{mutableStateOf(emptyList<JSONObject>())}
    var chosenMethod by remember{mutableStateOf<JSONObject?>(null)}
    var missingMethod by remember{mutableStateOf(false)}
    var chosen by remember{mutableStateOf<JSONObject?>(null)}
    var ownedArtist by remember{mutableStateOf(false)}
    var ownedController by remember{mutableStateOf(false)}
    var active by remember{mutableStateOf<CancellationSignal?>(null)}
    var completed by remember(pin){mutableStateOf<NexusIntegratedResults.Saved?>(null)}
    var latestAttemptSaved by remember(pin){mutableStateOf(false)}
    var knowledgeNotice by remember(pin){mutableStateOf("")}
    var refreshed by remember(pin){mutableIntStateOf(0)}
    val inspect=remember(pin,refreshed){CancellationSignal()}
    var inspecting by remember(inspect){mutableStateOf(true)}
    var inspectNotice by remember(inspect){mutableStateOf("")}
    DisposableEffect(pin){onDispose{active?.cancel()}}
    DisposableEffect(inspect){onDispose{inspect.cancel()}}
    LaunchedEffect(pin,permit){
        if(!measured)try{
            val loaded=withContext(Dispatchers.IO){
                val rows=NexusKnowledgeFiles.entries(c).filter{row->row.optString("project").let{it.isBlank()||it==project}&&
                    (NexusVisualKnowledge.accepts(row,"E06")||NexusVoiceArtists.acceptsOrdinary(row,project))}.onEach{NexusVisualKnowledge.label(it)}
                Triple(rows,NexusVoiceDirections.latest(c,pin,project,simpleTask),NexusAudioMethodology.choices(c,project))
            }
            characters=loaded.first;savedDirection=loaded.second;methods=loaded.third
        }catch(e:CancellationException){throw e}
        catch(_:Exception){knowledgeNotice="Vocal Knowledge is unavailable. No voice is selected."}
        catch(_:LinkageError){knowledgeNotice="The vocal Knowledge runtime is unavailable. No voice is selected."}
    }
    LaunchedEffect(inspect){
        inventory=null
        try{
            val (read,sequence,controller)=withContext(Dispatchers.IO){
                val route=NexusMeasuredProduction.current(c,pin,permit)
                NexusVisualKnowledge.read(c,pin,inspect){native->
                    val info=JSONObject(native.request(JSONObject().put("method","nativeVoicePhrase").put("mode","inspect").put("expected",pin.revision)
                        .put("describeOwnedVocalArticulation",true).toString()))
                    Triple(NexusVoiceInventory.read(info,pin.revision),route?.phraseSequence==true,
                        info.optString("ownedVocalArticulationPolicy")==NexusVoiceArtists.OWNED_POLICY)
                }
            }
            inventory=read
            phraseSequence=sequence;ownedController=controller
        }catch(e:CancellationException){throw e}
        catch(e:Exception){inspectNotice=NexusAudioReadiness.advice(e)?:"Voice inventory unavailable. Recheck this edition or reopen an already saved take."}
        catch(_:LinkageError){inspectNotice="The native Voice runtime is unavailable."}
        finally{inspecting=false}
    }
    val importText=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null){planning=true
            scope.launch{
                try{
                    val original=withContext(Dispatchers.IO){
                        c.contentResolver.openInputStream(uri)?.use{input->
                            val output=java.io.ByteArrayOutputStream()
                            val block=ByteArray(65536)
                            val job=kotlinx.coroutines.currentCoroutineContext()
                            while(true){
                                job.ensureActive()
                                val n=input.read(block);if(n<0)break;if(n==0)continue
                                NexusJournalWire.admit(Math.addExact(output.size(),n),Int.MAX_VALUE,32)
                                output.write(block,0,n)
                            }
                            val bytes=output.toByteArray()
                            String(bytes,Charsets.UTF_8).also{require(it.toByteArray(Charsets.UTF_8).contentEquals(bytes)){"Choose UTF-8 text."}}
                        }?:error("The text original could not be opened.")
                    }
                    script=original;eventChoice=null;suggested=null;status="Text loaded."
                }catch(e:CancellationException){throw e}
                catch(e:Exception){status=e.message?:"Could not open this text."}
                finally{planning=false}
            }
        }
    }
    val idle=active==null&&!planning&&!retaking
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
        TextButton(onClick={activity.finish()}){Text("‹  Workspace")}
        Text(if(simpleTask)"Create a voice performance" else "Voice phrases",style=MaterialTheme.typography.headlineSmall)
        Text(if(!simpleTask)
            "Enter one short phrase per line. For a pronunciation correction use language | words | phone IDs. Add a fourth field for singing with one Hz/samples pair per phone. Separate numbers and notes with spaces."
        else "Enter or open the words. Choose a Character or Artist voice if desired, then create the performance.")
        if(simpleTask&&inventory?.automaticSinging==true){
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                FilterChip(!singingMode,{singingMode=false},enabled=idle,label={Text("Speak")})
                FilterChip(singingMode,{singingMode=true;eventChoice=null},enabled=idle,label={Text("Sing")})
            }
            if(singingMode)Text("Enter your original words. Voice constructs and aligns a new sung performance using its acquired native score and pronunciation planners.",style=MaterialTheme.typography.bodySmall)
        }
        if(simpleTask){
            Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                TextButton(enabled=idle,onClick={importText.launch(arrayOf("text/plain"))}){Text("Open text")}
                TextButton(enabled=idle,onClick={activity.startActivity(Intent(activity,NexusArrangementActivity::class.java)
                    .setData(NexusPrivateReviewSource.uri(activity,pin)).putExtra("project",project))}){Text("Singing / precision")}
                TextButton(enabled=idle,onClick={activity.startActivity(Intent(activity,NexusArrangementActivity::class.java)
                    .setData(NexusPrivateReviewSource.uri(activity,pin)).putExtra("project",project)
                    .putExtra(NexusFirstUse.SIMPLE_TASK,true).putExtra(NexusArrangementActivity.SIGNED_AUDIO_TASK,true))}){Text("Saved task")}
            }
            NexusVoiceArtistPicker(activity,pin,project,idle)
            TextButton(enabled=idle,onClick={NexusSoundEditActivity.open(activity)}){Text("Edit existing vocal recording")}
            TextButton(enabled=idle,onClick={dialogue=true}){Text("Create dialogue")}
        }
        if(!measured)savedDirection?.let{plan->
            TextButton(enabled=idle,onClick={
                script=plan.script;eventChoice=plan.event;singingMode=plan.singingPlan!=null;retainedSinging=plan.singingPlan;seed=plan.seed;gap=plan.pauseMs.toString();maximum=plan.maximumMiB.toString();listening=plan.listenerText
                paceText=(plan.delivery?.pace?:1.0).toString();stressEmphasis=(plan.delivery?.emphasis?:0.0).toFloat()
                chosen=characters.singleOrNull{it.optString("sha256")==plan.character};ownedArtist=plan.ownedArtist
                missingVoice=plan.character?.takeIf{chosen==null};suggested=null
                chosenMethod=methods.singleOrNull{it.optString("sha256")==plan.methodologySha}
                missingMethod=plan.methodologySha!=null&&chosenMethod==null
                status=if(missingVoice!=null||missingMethod)"An exact retained Knowledge revision is unavailable. Select a replacement explicitly." else "Exact retained performance reopened."
            }){Text("Resume last performance")}
        }
        if(simpleTask)TextButton(onClick={details=!details},enabled=idle){
            Text(if(details)"Hide voice options" else "Voice options")
        }
        if(inspecting)Text("Reading the edition’s voice inventory…")
        if(inspectNotice.isNotEmpty()){
            Text(inspectNotice)
            TextButton(enabled=idle&&!inspecting,onClick={refreshed++}){Text("Check the inventory again")}
        }
        if(simpleTask&&inventory?.phones?.any{it.event!=null}==true){
            TextButton(enabled=idle,onClick={eventPicker=true}){Text("Vocal expressions")}
            if(eventPicker)AlertDialog(onDismissRequest={eventPicker=false},title={Text("Choose an acquired expression")},text={
                Column(Modifier.heightIn(max=320.dp).verticalScroll(rememberScrollState())){
                    for(phone in checkNotNull(inventory).phones.filter{it.event!=null}){
                        val label=checkNotNull(phone.event).label
                        TextButton(onClick={
                            try{
                                val line=NexusVoiceScore.line(checkNotNull(inventory),label,listOf(NexusVoiceScore.Pick(phone,null,null)),false)
                                singingMode=false;eventChoice=NexusVoiceDirections.EventChoice(phone.id,line)
                                script=label;listening=false;suggested=null;status="Acquired expression selected."
                            }catch(e:Exception){status=e.message?:"Expression unavailable."}
                            eventPicker=false
                        }){Text(label)}
                    }
                }
            },confirmButton={TextButton(onClick={eventPicker=false}){Text("Close")}})
        }
        if(!simpleTask)NexusVoiceInventoryPanel(inventory,idle,measured){line->
            script=NexusVoiceScore.insert(script,line,measured,phraseSequence)
            suggested=null
            status="Phrase inserted. Review the draft before rendering."
        }
        if(!measured)NexusAssetBriefPanel(activity,pin,idle,allowScopedVoice=true,voiceBusyChanged={retaking=it})
        if(!simpleTask)Text(if(phraseSequence)"Reviewed production: one phrase or two lines in the same language and delivery mode. Set the pause to 0 for a direct join or single line. Only seed 0 and reviewed Knowledge are used. Listen to check the words and performance." else if(measured)"Reviewed production: one stereo phrase, fixed seed 0 and only the reviewed Knowledge. Listen to check meaning, identity and performance. For a sequence or other controls, use the general edition." else
            "Only listed languages and phones can be selected. A language label gives no assurance of intelligibility. Each line is synthesized separately with the chosen pause.")
        OutlinedTextField(script,{next->
            try{NexusVoiceScript.admit(next);script=next;eventChoice=null;suggested=null}
            catch(_:NexusResidentBudget.MemoryPressure){status="Not enough live memory for this draft. Your earlier text was kept."}
        },enabled=idle,singleLine=measured&&!phraseSequence,minLines=if(phraseSequence)2 else if(measured)1 else 4,
            label={Text(if(eventChoice!=null)"Vocal expression" else if(simpleTask)"Words to speak" else if(phraseSequence)"One or two phrases" else if(measured)"One phrase" else "Phrases")})
        if(phraseSequence)OutlinedTextField(gap,{gap=it.take(4)},enabled=idle,label={Text("Between lines · 0–5000 milliseconds")})
        if(!measured){
            val signedBytes=inventory?.textBytes
            TextButton(enabled=idle&&script.isNotBlank()&&signedBytes!=null&&eventChoice==null,onClick={
                val original=script;val bytes=checkNotNull(signedBytes);planning=true;suggested=null
                scope.launch{
                    try{
                        val draft=withContext(Dispatchers.Default){
                            val job=kotlinx.coroutines.currentCoroutineContext()
                            NexusVoicePhrasePlan.draft(original,bytes,job::ensureActive,literalText=simpleTask)
                        }
                        if(script==original){
                            if(draft.created>0)suggested=original to draft
                            else status="Your existing phrase breaks fit this edition’s text allowance."
                        }
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){status=e.message?:"Could not suggest phrase breaks"}
                    finally{planning=false}
                }
            }){Text(if(planning)"Checking phrase lengths…" else "Suggest phrase breaks")}
            suggested?.let{(original,draft)->
                Text("Proposed "+draft.created+" additional breaks. This checks the signed text limit only, not pronunciation or the final phone count.",
                    style=MaterialTheme.typography.bodySmall)
                Text(draft.text.take(600)+(if(draft.text.length>600)"…" else ""),style=MaterialTheme.typography.bodySmall)
                Row{
                    TextButton(onClick={if(script==original){script=draft.text;status="Breaks applied to the editable draft. Review it before rendering."};suggested=null}){
                        Text("Use these breaks")
                    }
                    TextButton(onClick={suggested=null}){Text("Keep my text")}
                }
            }
            if(showDetails) {
                OutlinedTextField(gap,{gap=it},enabled=idle,label={Text("Pause in milliseconds")})
                OutlinedTextField(seed,{seed=it.take(128)},enabled=idle,label={Text("Seed")})
            }
        }
        if(!measured){
            if(knowledgeNotice.isNotEmpty())Text(knowledgeNotice)
            if(missingVoice!=null)Text("Choose a voice explicitly before resuming the retained take.",color=MaterialTheme.colorScheme.error)
            OutlinedButton(enabled=idle,onClick={chooseVoice=true}){
                Text(chosen?.let{NexusVisualKnowledge.label(it)}?:if(missingVoice!=null)"Select replacement voice" else "Voice · independent")
            }
            NexusAudioMethodologyPicker(methods,chosenMethod,missingMethod,idle){row->
                chosenMethod=row;missingMethod=false
            }
            chosen?.let{row->
                if(NexusVoiceArtists.acceptsOrdinary(row,project)){
                    Row{
                        Checkbox(ownedArtist,{ownedArtist=it},enabled=idle&&(if(ownedArtist)NexusVisualKnowledge.accepts(row,"E06")else ownedController))
                        Text("Native Knowledge vocal realization",modifier=Modifier.padding(top=10.dp))
                    }
                    if(!ownedController)Text("Owned vocal realization is inactive until a compatible Voice controller is retained. Existing envelope conditioning is separate.",style=MaterialTheme.typography.bodySmall)
                    else if(ownedArtist)Text("Uses the actual compatible acquired vocal law and existing source-owner clip. This is not an identity or listening-quality guarantee.",style=MaterialTheme.typography.bodySmall)
                    else Text("Acoustic envelope conditioning only.",style=MaterialTheme.typography.bodySmall)
                }else Text("Acoustic reference conditioning only; no acquired voice identity is claimed.",style=MaterialTheme.typography.bodySmall)
            }
            if(chooseVoice)AlertDialog(onDismissRequest={chooseVoice=false},title={Text("Choose voice")},text={
                Column(Modifier.heightIn(max=320.dp).verticalScroll(rememberScrollState())){
                    TextButton(onClick={chosen=null;ownedArtist=false;missingVoice=null;chooseVoice=false}){Text("Independent voice")}
                    for(row in characters)TextButton(onClick={chosen=row;ownedArtist=NexusVoiceArtists.acceptsOrdinary(row,project);missingVoice=null;chooseVoice=false}){Text(NexusVisualKnowledge.label(row)+" · "+NexusVoiceArtists.ordinaryLabel(row,project))}
                }
            },confirmButton={TextButton(onClick={chooseVoice=false}){Text("Close")}})
        }
        if(showDetails)Row{
            Checkbox(listening,{listening=it},enabled=idle&&eventChoice==null)
            Text("Save the intended words privately for one listener transcription. Up to 2,048 normalized characters. Only the WAV is exported.")
        }
        if(!simpleTask)Text("For singing, results also report measured pitch where a central window has a clear period. This cannot verify words.")
        val limit=maximum.toLongOrNull()?.takeIf{it in 1L..4096L}
        if(showDetails) {
            OutlinedTextField(maximum,{maximum=it.take(4)},enabled=idle,label={Text("WAV limit in MiB · 1–4096")})
            Text("Only actual phrase and pause bytes are charged. Allow room for the verified WAV, actual timelines and recovery receipts. An incompatible storage volume may require a fallback copy. To resume, repeat the same settings. You can raise the WAV limit without repeating completed phrases.")
        }
        val pause=gap.toIntOrNull()?.takeIf{it>=0&&(!measured||it<=5000)}
        if(pause==null)Text(if(measured)"Use a reviewed pause from 0 to 5,000 milliseconds." else "Enter a nonnegative pause in milliseconds.",color=MaterialTheme.colorScheme.error)
        if(limit==null)Text("Use a WAV limit from 1 to 4,096 MiB.",color=MaterialTheme.colorScheme.error)
        val checked=inventory
        val needsCheck=checked!=null&&script.isNotBlank()&&pause!=null&&limit!=null
        var forecast by remember(script,checked,pause,limit,measured,listening,phraseSequence,eventChoice){mutableStateOf<NexusVoiceScore.Preview?>(null)}
        var automatic by remember(script,checked,pause,limit,measured,listening,phraseSequence,eventChoice){mutableStateOf<NexusVoicePhrasePlan.Draft?>(null)}
        LaunchedEffect(script,checked,pause,limit,measured,listening,phraseSequence,eventChoice,singingMode){
            if(checked!=null&&script.isNotBlank()&&pause!=null&&limit!=null){
                val text=script
                val event=eventChoice
                val retainWords=listening
                val authored=savedDirection?.takeIf{it.script==text}?.originalScript?:text
                delay(120)
                val inspection=withContext(Dispatchers.Default){
                    val task=currentCoroutineContext()
                    try{
                        val draft=if(simpleTask&&event==null)NexusVoicePhrasePlan.draft(text,checked.textBytes,task::ensureActive,literalText=true)else null
                        if(event!=null){
                            val phone=requireNotNull(checked.phones.singleOrNull{it.id==event.phone&&it.event!=null}){"The acquired vocal expression is unavailable."}
                            require(NexusVoiceScore.line(checked,checkNotNull(phone.event).label,listOf(NexusVoiceScore.Pick(phone,null,null)),false)==event.line)
                        }
                        val prepared=event?.line?:draft?.text?:text
                        val joins=if(simpleTask&&event==null&&!singingMode)
                            NexusVoiceAutoJoins.plan(authored,NexusVoiceScript.rows(prepared,true).map{it.getString("text")})else null
                        val preview=NexusVoiceScore.preview(prepared,checked,pause,limit,measured,retainWords,task::ensureActive,phraseSequence,
                            literalText=simpleTask&&event==null,exactPause=joins?.let{it::pause})
                        draft to preview
                    }catch(e:IllegalArgumentException){null to NexusVoiceScore.Preview("",e.message?:"Review the text boundaries.")}
                }
                automatic=inspection.first;forecast=inspection.second
            }
        }
        automatic?.takeIf{it.created>0}?.let{Text("The performance will use ${it.created} additional natural text breaks to fit this edition.",style=MaterialTheme.typography.bodySmall)}
        forecast?.let{result->
            if(showDetails&&result.text.isNotBlank())Text(result.text)
            result.issue?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        }
        val deliveryAvailable=!measured&&!singingMode&&(inventory?.deliveryControl==true||inventory==null&&savedDirection?.delivery!=null)
        val deliverySpeed=paceText.toDoubleOrNull()?.takeIf{it.isFinite()&&it>0.0}
        if(deliveryAvailable&&showDetails){
            OutlinedTextField(paceText,{paceText=it},enabled=idle,singleLine=true,label={Text("Speaking speed · 1 = natural")})
            Text("Stress emphasis · ${(stressEmphasis*100).toInt()}%",style=MaterialTheme.typography.bodySmall)
            Slider(stressEmphasis,{stressEmphasis=it},enabled=idle,valueRange=0f..1f)
            if(deliverySpeed==null)Text("Enter a positive speaking speed.",color=MaterialTheme.colorScheme.error)
        }
        val fits=(!needsCheck||forecast?.let{it.issue==null}==true)&&(!deliveryAvailable||deliverySpeed!=null)
        if(idle)Button(enabled=!inspecting&&fits&&missingVoice==null&&!missingMethod&&(!ownedArtist||ownedController||inventory==null)&&script.isNotBlank()&&seed.isNotBlank()&&limit!=null&&pause!=null,onClick={
            val signal=CancellationSignal();active=signal;latestAttemptSaved=false
            scope.launch{
                try{
                    val expression=eventChoice
                    val isSinging=simpleTask&&singingMode&&expression==null
                    val delivery=if(deliveryAvailable&&!isSinging)NexusVoiceDelivery(checkNotNull(deliverySpeed),stressEmphasis.toDouble()).takeIf{it.active()}else null
                    val originalPlan=if(isSinging)withContext(Dispatchers.IO){
                        retainedSinging?.takeIf{runCatching{NexusOriginalSingingPlan.read(it,script,pin.sha,pin.revision)}.isSuccess}
                            ?:NexusOriginalSingingPlan.compose(c,pin,script,signal){step->scope.launch(Dispatchers.Main){if(active===signal)status=step}}
                    }else null
                    if(originalPlan!=null)retainedSinging=originalPlan
                    val prepared=expression?.line?:automatic?.text?:script
                    val exactScript=if(isSinging)script else if(simpleTask&&expression==null&&inventory?.nativePlanner==true)withContext(Dispatchers.IO){
                        NexusVoicePhrases.measuredPlan(c,pin,prepared,signal,delivery,selectedVoice=chosen){step->
                            scope.launch(Dispatchers.Main){if(active===signal)status=step}
                        }
                    }else prepared
                    val originalSpeech=if(simpleTask&&expression==null&&!isSinging)
                        savedDirection?.takeIf{it.script==script}?.originalScript?:script else null
                    val direction=if(!measured)NexusVoiceDirections.Direction(pin.sha,pin.revision,project,if(expression!=null)script else exactScript,simpleTask,seed,
                        checkNotNull(pause),checkNotNull(limit),chosen?.getString("sha256"),listening,
                        originalSpeech?.takeIf{it!=exactScript}?:script.takeIf{expression==null&&it!=exactScript},expression,originalPlan,delivery,ownedArtist,chosenMethod?.getString("sha256"))else null
                    val selected=chosen
                    val method=chosenMethod
                    if(direction!=null)savedDirection=direction
                    val saved=withContext(Dispatchers.IO){
                        direction?.let{NexusVoiceDirections.save(c,it)}
                        NexusVoicePhrases.produce(c,pin,exactScript,seed,checkNotNull(pause),selected,listening,signal,checkNotNull(limit) shl 20,project=project,permit=permit,reopenOnly=inventory==null,literalText=simpleTask&&expression==null,singingPlan=originalPlan,delivery=delivery,originalSpeechScript=originalSpeech,ownedArtist=ownedArtist,methodology=method){step->
                            scope.launch(Dispatchers.Main){if(active===signal)status=step}
                        }
                    }
                    completed=saved
                    savedDirection=direction?:savedDirection
                    latestAttemptSaved=true
                    status="Saved ${saved.name} · ${saved.bytes} bytes. Listen to check the words and timing."
                }catch(e:CancellationException){throw e}
                catch(e:Exception){status=if(signal.isCanceled)"Stopped. Completed phrases retained." else NexusAudioReadiness.advice(e)?:e.message?:"Could not produce phrase"}
                catch(_:LinkageError){status="The native Voice runtime is unavailable."}
                finally{active=null}
            }
        }){Text(if(inventory==null)"Reopen saved performance" else if(simpleTask)"Create voice" else "Render or resume phrases")}
        else if(active!=null)TextButton(onClick={active?.cancel()}){Text("Stop and keep progress")}
        Text(status)
        completed?.let{saved->
            Button(enabled=idle,onClick={activity.startActivity(NexusExecutableResultsActivity.focus(activity,NexusResultIndex.media(saved)))}){
                Text(if(latestAttemptSaved)"Listen to this WAV or export" else "Listen to the previous WAV or export")
            }
        }
        TextButton(onClick={activity.startActivity(NexusExecutableResultsActivity.intent(activity,pin.profile,activity.intent.getStringExtra("project").orEmpty()))}){Text("All Voice results")}
    }
}
