package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.*

/** Continuation dimensions come from the signed producer. A checksum chain
 * binds actual committed samples to form, revision, layout and seed. */
internal object NexusArrangement {
    private val p=NexusCorpusProtocol
    private const val POLICY=NexusSoundWorkIdentity.POLICY
    private const val MACRO_REALIZATION="asterion.sound-macro-realization/1"
    private const val SECTION_RELATION="asterion.sound-actual-section-relation/1"
    private const val CAUSAL_ARTIST="asterion.sound-artist-causal-dynamics/1"
    private const val HARMONIC_JOIN="asterion.sound-periodic-join/1"
    private const val HEADROOM_BRIDGE="asterion.sound-headroom-bridge/1"
    private const val EMERGENT_RHYTHM="asterion.sound-emergent-accent-conditioning/1"
    private const val TRANSITION_DRAW="asterion.sound-original-transition-draw/1"
    private const val WHOLE_FORM=NexusSoundWholeFormClock.POLICY
    private const val HARMONIC_GOAL="asterion.sound-acquired-harmonic-goal/1"
    private const val TIMBRE_GOAL="asterion.sound-acquired-timbre-goal/1"
    private const val MACRO_REPRISE="asterion.sound-acoustic-macro-reprise/1"
    internal fun header(frames:Int,rate:Int,channels:Int)=ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply{
        val stride=Math.multiplyExact(3,channels)
        val bytes=Math.multiplyExact(stride.toLong(),frames.toLong())
        require(bytes<=0xffff_ffffL-36)
        put("RIFF".toByteArray());putInt((36L+bytes).toInt());put("WAVEfmt ".toByteArray());putInt(16)
        putShort(1);putShort(channels.toShort());putInt(rate);putInt(Math.multiplyExact(stride,rate));putShort(stride.toShort());putShort(24)
        put("data".toByteArray());putInt(bytes.toInt())
    }.array()
    private fun prefix(file:RandomAccessFile,frames:Int,extent:Int,channels:Int):JSONArray{
        require(frames>=0&&extent>0&&channels>0)
        val stride=Math.multiplyExact(3,channels)
        val bytes=ByteArray(Math.multiplyExact(extent,stride))
        val retained=min(frames,extent)
        file.seek(44L+(frames-retained)*stride.toLong());file.readFully(bytes,(extent-retained)*stride,retained*stride)
        val out=JSONArray()
        for(ch in 0 until channels)for(i in 0 until extent){
            val offset=stride*i+3*ch
            out.put((bytes[offset].toInt() and 255) or ((bytes[offset+1].toInt() and 255) shl 8) or (bytes[offset+2].toInt() shl 16))
        }
        return out
    }

    fun run(c:Context,pin:NexusPrivateReviewSource.Binding,brief:String,lines:List<String>,bpm:Int,beats:Int,bars:Int,
            seed:String,artist:JSONObject?,signal:CancellationSignal,search:Boolean=false,maximumWave:Long=1L shl 32,project:String?=null,permit:String?=null,barMemory:Boolean=false,
            approvedTask:NexusApprovedAudioTask.RunAuthority?=null,durationUs:Long?=null,autoGoal:Boolean=false,sharedRhythmOrigin:Long?=null,harmonicGoal:Boolean=false,wholeForm:Boolean=false,ensembleCompanions:JSONArray?=null,timbreGoal:Boolean=false,ensembleMacro:Boolean=false,ensembleTrajectory:NexusEnsembleMacroTrajectory.Context?=null,songClock:NexusOriginalSongClock.Clock?=null,methodology:JSONObject?=null,originalRoleContexts:JSONArray?=null,originalInitiative:String?=null,additionalArtists:List<JSONObject> = emptyList(),privateComponent:Boolean=false,progress:(String)->Unit):NexusIntegratedResults.Saved{
        require(pin.profile=="E05"&&pin.kind=="integrated")
        require(brief.isNotBlank()&&seed.isNotBlank())
        originalInitiative?.let{require(p.uuid.matches(it)&&!project.isNullOrBlank()&&autoGoal&&permit==null&&approvedTask==null&&!search)}
        val sections=if(durationUs==null)NexusSoundEstimate.sections(lines,bpm,beats,bars) else NexusSoundEstimate.choices(lines)
        val count=Math.multiplyExact(sections.size,bars)
        val route=NexusMeasuredProduction.current(c,pin,permit)
        require(methodology==null||route==null&&approvedTask==null&&permit==null)
        val methodAuthority=methodology?.let{NexusAudioMethodology.identity(c,it,project.orEmpty())}
        require(sharedRhythmOrigin==null||sharedRhythmOrigin>=0&&durationUs==null&&!barMemory&&route==null&&approvedTask==null&&permit==null)
        require(!harmonicGoal||autoGoal)
        require(!wholeForm||autoGoal&&harmonicGoal)
        require(!timbreGoal||autoGoal&&harmonicGoal&&wholeForm)
        require(ensembleCompanions==null||autoGoal&&harmonicGoal&&wholeForm&&(sharedRhythmOrigin!=null||songClock!=null))
        require(!ensembleMacro||autoGoal&&harmonicGoal&&wholeForm&&(sharedRhythmOrigin!=null||songClock!=null))
        require(songClock==null||durationUs==songClock.micros&&autoGoal&&sections.size==1&&ensembleMacro)
        require(originalRoleContexts==null||autoGoal&&wholeForm&&ensembleMacro&&songClock==null&&durationUs==null&&sections.size==1&&originalRoleContexts.length()>0)
        require(ensembleTrajectory==null||ensembleMacro&&ensembleCompanions!=null)
        require(!autoGoal||route==null&&approvedTask==null&&!search&&!barMemory&&sections.all{it.size==1}){"Automatic acoustic direction is only for an ordinary unarranged sound."}
        // Elapsed-time work is an ordinary native production path; signed
        // musical-task and measured review contracts keep their exact clocks.
        if(durationUs!=null)require(durationUs>0&&route==null&&permit==null&&approvedTask==null&&!barMemory)
        approvedTask?.let{
            require(route==null&&permit==null&&!search&&!barMemory)
            it.sound(brief,lines,bpm,beats,bars,seed)
        }
        fun current(){
            originalInitiative?.let{NexusOriginalInitiative.checkInitiative(c,it,signal)}
            route?.check(c)
            approvedTask?.current(c,pin,project,signal)
            methodology?.let{require(p.same(NexusAudioMethodology.identity(c,it,project.orEmpty()),checkNotNull(methodAuthority)))}
        }
        current()
        require(!barMemory||bars>=2){
            "Bar memory needs at least two bars per section."
        }
        val measured=route?.let{
            require(artist==null&&(!search&&!barMemory||it.fullArrangement)&&seed=="0"&&lines.none{'/' in it}){
                "This contract does not cover those choices. Use the general Sound workspace."
            }
            NexusSoundReview.plan(lines.joinToString("/"),NexusSoundReview.clock(search,barMemory,listOf(bpm,beats,bars).joinToString("x")))
                .also{require(it.sections==sections)}
        }
        val dynamicsSource=if(route==null&&approvedTask==null&&artist!=null&&NexusArtistReferenceDynamics.accepts(artist))
            NexusArtistReferenceDynamics.source(c,artist,signal) else null
        val descriptionSource=if(route==null&&approvedTask==null&&artist!=null&&artist.optBoolean("artistAcquiredDescriptions"))
            NexusArtistReferenceDynamics.descriptionSource(c,artist,signal) else null
        require(additionalArtists.isEmpty()||route==null&&approvedTask==null){"Multiple Artist influences are for ordinary creation, not fixed review contracts."}
        val extraSources=additionalArtists.map{row->
            val sourcePin=NexusKnowledgeFiles.requireStudySelection(c,row)
            require(row.optString("profile")=="K05"&&sourcePin.sha!=artist?.optString("sha256"))
            val dynamics=if(NexusArtistReferenceDynamics.accepts(row))NexusArtistReferenceDynamics.source(c,row,signal)else null
            val descriptions=if(row.optBoolean("artistAcquiredDescriptions"))NexusArtistReferenceDynamics.descriptionSource(c,row,signal)else null
            require(dynamics!=null||descriptions!=null){"An additional Artist needs usable acquired acoustic observations."}
            JSONObject().put("sha",sourcePin.sha).put("revision",sourcePin.revision).apply{
                dynamics?.let{put("dynamics",it)};descriptions?.let{put("descriptions",it)}
            }
        }
        require(extraSources.map{it.getString("sha")}.distinct().size==extraSources.size)
        val knowledge=route?.operators(c,signal)?:NexusVisualKnowledge.production(c,"E05",listOfNotNull(artist),signal)
        approvedTask?.soundCondition(knowledge)
        val record=JSONObject().put("schema","nexus.sound-arrangement/3").put("revision",pin.revision).put("executable",pin.sha)
            .put("brief",brief).put("seed",p.digest(seed))
            .apply{if(durationUs==null)put("bars",count).put("beats",beats).put("bpm",bpm)
                else put("clock","elapsed-sample/1").put("durationUsPerSection",durationUs)}
            .put("choices",JSONArray(lines)).put("rules",knowledge)
        originalInitiative?.let{record.put("originalInitiative",it)}
        if(privateComponent)record.put("privateAudioComponent",true)
        methodAuthority?.let{record.put("audioMethodology",it)}
        dynamicsSource?.let{record.put("artistReferenceDynamics",it)}
        descriptionSource?.let{record.put("artistAcquiredDescriptions",it)}
        if(extraSources.isNotEmpty())record.put("additionalArtistInfluences",JSONArray(extraSources))
        route?.mark(record)
        approvedTask?.let{record.put("signedTask",it.witness())}
        if(barMemory)record.put("barPolicy",NexusSoundPulse.POLICY)
        if(sharedRhythmOrigin!=null)record.put("sharedRhythmPolicy",NexusLayeredSound.SHARED_RHYTHM).put("phaseOriginFrames",sharedRhythmOrigin)
        if(autoGoal)record.put("acousticGoalPolicy",NexusSoundGoalPin.POLICY)
        ensembleCompanions?.let{record.put("ensembleCompanions",it)}
        if(ensembleMacro)record.put("ensembleMacroPolicy",NexusEnsembleMacroTrajectory.POLICY)
        ensembleTrajectory?.let{record.put("ensembleMacroSourceDigest",it.sourceDigest)}
        songClock?.let{record.put("performedSongClock",it.wire())}
        originalRoleContexts?.let{record.put("originalRoleContexts",it)}
        // Do not change any already-retained pre-partition automatic work.
        // New blank-score takes get their own exact internal clock identity.
        val formerAutoBasis=if(autoGoal)NexusSoundWorkIdentity.lookup(p.copy(record),project,search)else null
        val autoPartition=originalRoleContexts!=null||songClock!=null||autoGoal&&sections.size==1&&formerAutoBasis!=null&&
            !NexusSoundGoalPin.has(c,formerAutoBasis)&&NexusSoundArrangementLookup.read(c,formerAutoBasis)==null
        if(autoPartition)record.put("automaticSectionClockPolicy",NexusSoundAutoSections.POLICY)
        val originalVocabulary="asterion.sound-acquired-expressive-goal/1"
        val previousVocabularyBasis=if(autoGoal)NexusSoundWorkIdentity.lookup(p.copy(record),project,search)else null
        val expressiveVocabulary=previousVocabularyBasis!=null&&!NexusSoundGoalPin.has(c,previousVocabularyBasis)&&
            NexusSoundArrangementLookup.read(c,previousVocabularyBasis)==null
        if(expressiveVocabulary)record.put("automaticGoalVocabularyPolicy",originalVocabulary)
        val oldHarmonicBasis=if(expressiveVocabulary&&harmonicGoal)NexusSoundWorkIdentity.lookup(p.copy(record),project,search)else null
        // Preserve both previous seeded and unseeded expressive work.
        val oldHarmonicSeeded=if(oldHarmonicBasis!=null)NexusSoundWorkIdentity.lookup(p.copy(record)
            .put("automaticGoalSamplingPolicy","asterion.sound-seeded-acquired-goal/1"),project,search)else null
        val harmonicVocabulary=oldHarmonicBasis!=null&&oldHarmonicSeeded!=null&&
            !NexusSoundGoalPin.has(c,oldHarmonicBasis)&&NexusSoundArrangementLookup.read(c,oldHarmonicBasis)==null&&
            !NexusSoundGoalPin.has(c,oldHarmonicSeeded)&&NexusSoundArrangementLookup.read(c,oldHarmonicSeeded)==null
        var vocabulary=if(harmonicVocabulary)HARMONIC_GOAL else originalVocabulary
        if(harmonicVocabulary)record.put("automaticGoalVocabularyPolicy",vocabulary)
        val samplingPolicy="asterion.sound-seeded-acquired-goal/1"
        val oldSamplingBasis=if(expressiveVocabulary)NexusSoundWorkIdentity.lookup(p.copy(record),project,search)else null
        val seededGoals=oldSamplingBasis!=null&&!NexusSoundGoalPin.has(c,oldSamplingBasis)&&
            NexusSoundArrangementLookup.read(c,oldSamplingBasis)==null
        if(seededGoals)record.put("automaticGoalSamplingPolicy",samplingPolicy)
        val oldWholeBasis=if(wholeForm&&harmonicVocabulary)NexusSoundWorkIdentity.lookup(p.copy(record),project,search)else null
        val globalForm=oldWholeBasis!=null&&!NexusSoundGoalPin.has(c,oldWholeBasis)&&
            NexusSoundArrangementLookup.read(c,oldWholeBasis)==null
        if(globalForm)record.put("wholeFormClockPolicy",WHOLE_FORM)
        val priorReturnBasis=if(globalForm&&seededGoals&&autoPartition&&route==null&&approvedTask==null&&!(timbreGoal&&ensembleCompanions!=null))
            NexusSoundWorkIdentity.lookup(p.copy(record),project,search)else null
        val learnedReturn=priorReturnBasis!=null&&!NexusSoundGoalPin.has(c,priorReturnBasis)&&
            NexusSoundArrangementLookup.read(c,priorReturnBasis)==null
        if(learnedReturn)record.put("automaticLearnedReturnPolicy",NexusSoundOriginalReturn.LEARNED)
        val formerTimbreBasis=if(timbreGoal&&harmonicVocabulary&&globalForm&&seededGoals)NexusSoundWorkIdentity.lookup(p.copy(record),project,search) else null
        val timbreVocabulary=formerTimbreBasis!=null&&!NexusSoundGoalPin.has(c,formerTimbreBasis)&&NexusSoundArrangementLookup.read(c,formerTimbreBasis)==null
        if(timbreVocabulary){vocabulary=TIMBRE_GOAL;record.put("automaticGoalVocabularyPolicy",vocabulary)}
        val phrasePolicy="asterion.sound-acquired-phrase-lookahead/1"
        val priorPhrase=if(globalForm&&seededGoals&&autoGoal&&autoPartition&&route==null&&approvedTask==null){p.copy(record)}else null
        val priorPhraseBasis=priorPhrase?.let{NexusSoundWorkIdentity.lookup(it,project,search)}
        val phraseLookahead=priorPhraseBasis!=null&&!NexusSoundGoalPin.has(c,priorPhraseBasis)&&
            NexusSoundArrangementLookup.read(c,priorPhraseBasis)==null&&
            listOf(maximumWave,NexusSoundWorkIdentity.DEFAULT_MAX_WAVE).none{maximum->NexusSoundArrangementLookup.read(c,
                NexusSoundWorkIdentity.legacyLookup(checkNotNull(priorPhrase),project,search,maximum))!=null}
        if(phraseLookahead)record.put("automaticPhraseLookaheadPolicy",phrasePolicy)
        // New work identities learn original form relations across complete
        // earlier direction summaries. Keep previous pinned/in-flight work exact.
        val memoryPolicy="asterion.sound-original-direction-memory/1"
        val formerMemoryBasis=if(seededGoals&&autoGoal)NexusSoundWorkIdentity.lookup(p.copy(record),project,search)else null
        val formMemory=formerMemoryBasis!=null&&!NexusSoundGoalPin.has(c,formerMemoryBasis)&&
            NexusSoundArrangementLookup.read(c,formerMemoryBasis)==null&&
            listOf(maximumWave,NexusSoundWorkIdentity.DEFAULT_MAX_WAVE).none{maximum->
                NexusSoundArrangementLookup.read(c,NexusSoundWorkIdentity.legacyLookup(p.copy(record),project,search,maximum))!=null}
        if(formMemory)record.put("automaticDirectionMemoryPolicy",memoryPolicy)

        require(maximumWave in (1L shl 20)..(1L shl 32))
        val inputs=p.copy(record)
        val basis=NexusSoundWorkIdentity.lookup(inputs,project,search)
        val legacyBasis=NexusSoundWorkIdentity.legacyLookup(inputs,project,search,maximumWave)
        val oldDefaultBasis=NexusSoundWorkIdentity.legacyLookup(inputs,project,search,NexusSoundWorkIdentity.DEFAULT_MAX_WAVE)
        fun checkSaved(result:JSONObject,length:Long){
            NexusSoundWorkIdentity.checkPublication(inputs,result,length,maximumWave)
            NexusSoundWaveContainer.requireSavedExtent(result.getLong("frames"),result.getInt("channels"),length,
                result.opt("wavePadBytes"))
            methodAuthority?.let{NexusAudioMethodology.verify(result,it)}
            originalRoleContexts?.let{contexts->
                val role=result.getJSONObject("actualOriginalRoleContext")
                require(role.getString("policy")==NexusOriginalInstrumentalForm.POLICY&&role.getBoolean("allSectionsConditioned")&&
                    !role.getBoolean("independentMusicalQualityAccepted")&&role.getString("contextDigest")==p.digest(JSONObject().put("contexts",contexts)))
            }
        }
        val linked=NexusSoundArrangementLookup.read(c,basis)
        (linked?:NexusSoundArrangementLookup.read(c,legacyBasis)?:
            NexusSoundArrangementLookup.read(c,oldDefaultBasis))?.let{previous->
            val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-arrangement/$previous")
            if(dir.isDirectory){
                require(dir.canonicalFile==dir)
                val wave=File(dir,"stream.wav")
                val journal=File(dir,"windows")
                require(journal.canonicalFile==journal)
                RandomAccessFile(journal,"rw").use{log->
                    (log.channel.tryLock()?:error("Arrangement in use")).use{
                        if(NexusAudioPublication.recoverWithin(c,pin,dir,wave,previous,project,signal,
                                ::current,::checkSaved)){
                            if(linked==null)NexusSoundArrangementLookup.retain(c,basis,previous,signal)
                            if(barMemory)NexusSoundPulse.clear(dir)
                            log.setLength(0);log.fd.sync()
                            progress("Recovered the exact retained arrangement")
                            return NexusAudioPublication.saved(c,pin,dir,previous,project)
                        }
                    }
                }
            }
        }
        return NexusVisualKnowledge.read(c,pin,signal){native->
            approvedTask?.verifyNative(native,signal)
            val procedure=methodology?.let{NexusAudioMethodology.prepare(c,it,checkNotNull(methodAuthority),pin,native,
                JSONObject().put("sectionCount",sections.size).put("elapsed",durationUs!=null).apply{
                    if(durationUs!=null)put("secondsPerSection",durationUs.toDouble()/1e6)
                    else put("bpm",bpm).put("beats",beats).put("barsPerSection",bars)
                },signal)}
            procedure?.boundSteps(c,basis)
            var learnedRoute:JSONObject?=if(route==null&&approvedTask==null)NexusAudioRoutePin.retain(c,"E05",basis,pin.revision,null)else null
            var conditionedBrief=brief
            fun invoke(q:JSONObject):JSONObject{
                signal.throwIfCanceled()
                learnedRoute?.let{q.put("specialistRoute",it)}
                val response=JSONObject(native.request(q.put("method","nativeSoundSequence").put("instruction",conditionedBrief)
                    .put("expected",pin.revision).toString()))
                require(response.getString("revision")==pin.revision)
                return response
            }
            val layout=invoke(JSONObject().put("mode","inspect").put("chooseSpecialistRoute",route==null&&approvedTask==null&&learnedRoute==null).apply{
                if(sharedRhythmOrigin!=null)put("describeSharedRhythm",true)
                if(harmonicVocabulary)put("describeHarmonicGoals",true)
                if(timbreVocabulary)put("describeTimbreGoals",true)
                if(globalForm)put("describeWholeForm",true)
            })
            require(sharedRhythmOrigin==null||layout.optString("sharedRhythmPolicy")==NexusLayeredSound.SHARED_RHYTHM){"The selected Sound edition no longer exposes the shared master rhythm."}
            layout.remove("sharedRhythmPolicy")
            require(!harmonicVocabulary||layout.optString("harmonicGoalPolicy")==HARMONIC_GOAL){"The selected edition no longer exposes acquired harmonic goal conditioning."}
            layout.remove("harmonicGoalPolicy")
            require(!timbreVocabulary||layout.optString("timbreGoalPolicy")==TIMBRE_GOAL)
            layout.remove("timbreGoalPolicy")
            require(!globalForm||layout.optString("wholeFormPolicy")==WHOLE_FORM){"The selected edition no longer exposes acquired whole-form clock conditioning."}
            layout.remove("wholeFormPolicy")
            if(dynamicsSource!=null){
                conditionedBrief=NexusArtistReferenceDynamics.condition(brief,dynamicsSource,layout.getInt("contextCapacity"))
                record.put("artistReferenceDynamicsConditioned",conditionedBrief!=brief)
            }
            if(descriptionSource!=null){
                val before=conditionedBrief
                conditionedBrief=NexusArtistReferenceDynamics.conditionDescriptions(before,descriptionSource,layout.getInt("contextCapacity"))
                record.put("artistAcquiredDescriptionsConditioned",conditionedBrief!=before)
            }
            if(extraSources.isNotEmpty()){
                // Preserve the single executable K05 operator contract. Additional
                // independently verified broad acoustic observations enter the
                // actual native instruction, not a pasted score or performer copy.
                for(source in extraSources){
                    val before=conditionedBrief
                    conditionedBrief=NexusArtistReferenceDynamics.condition(conditionedBrief,source.optJSONObject("dynamics"),layout.getInt("contextCapacity"))
                    conditionedBrief=NexusArtistReferenceDynamics.conditionDescriptions(conditionedBrief,source.optJSONObject("descriptions"),layout.getInt("contextCapacity"))
                    require(before!=conditionedBrief){"Selected Artist observations exceed this edition's instruction workspace; shorten the brief or reduce influences."}
                }
                record.put("additionalArtistInfluencesConsumed",true)
            }
            if(route==null&&approvedTask==null&&learnedRoute==null)learnedRoute=NexusAudioRoutePin.retain(c,"E05",basis,pin.revision,layout.optJSONObject("specialistRoute"))
            layout.remove("specialistRoute")
            learnedRoute?.let{record.put("specialistRoute",it)}
            val causalHistoryAvailable=layout.optString("causalHistoryPolicy")=="asterion.causal-sound-history/1"&&route==null&&approvedTask==null
            val rhythmicClock=durationUs==null&&route==null&&approvedTask==null&&layout.optString("rhythmicClockPolicy")=="asterion.sound-accent-clock-conditioning/1"
            require(sharedRhythmOrigin==null||rhythmicClock)
            fun ownerRhythm()=JSONObject().put("policy","asterion.sound-accent-clock-conditioning/1").put("bpm",bpm).apply{
                sharedRhythmOrigin?.let{put("sharedPolicy",NexusLayeredSound.SHARED_RHYTHM).put("phaseOriginFrames",it)}
            }
            val macroAvailable=causalHistoryAvailable&&layout.optString("acousticMacroForecastPolicy")=="asterion.sound-acoustic-macro-forecast/1"
            val sidecarAvailable=macroAvailable||learnedRoute!=null||harmonicVocabulary||globalForm
            val macroLanguageAvailable=layout.optString("acousticMacroLanguagePolicy")=="asterion.sound-acoustic-macro-language/1"
            val artistModel=knowledge.optJSONObject(0)?.optJSONObject("model")
            val artistMacro=artistModel?.optString("macroAccentPolicy")=="asterion.artist-macro-accent-relation/1"||
                artistModel?.optString("macroTransitionPolicy")=="asterion.artist-acoustic-transition-grammar/1"
            val macroRecordMaximum=Math.addExact(
                Math.addExact((if(macroLanguageAvailable)5120 else 4096)+(if(artistMacro)512 else 0)+(if(dynamicsSource?.has("ordinaryExpressionRelation")==true)1024 else 0)+(if(ensembleTrajectory!=null)512 else 0)+(if(songClock?.harmony!=null)2048 else 0)+(if(autoPartition)512 else 0)+(if(autoGoal&&macroAvailable)1024 else 0)+(if(harmonicVocabulary)1792 else 0)+(if(timbreVocabulary)2048 else 0)+(if(globalForm)512 else 0),
                    if(autoPartition)Math.addExact(1536,Math.multiplyExact(6,p.utf8(brief).size)) else 0),
                learnedRoute?.let{p.utf8(p.canonical(it)).size}?:0)
            val edition=NexusSoundEstimate.edition(layout,pin.revision)
            val rate=edition.rate;val channels=edition.channels
            val window=edition.window;val prefixFrames=edition.prefix
            val formCapacity=edition.form
            edition.checkText(brief,sections)
            val oneCopy=NexusPhoneBudget.samePrivateVolume(c)
            val baseAllowance=if(durationUs==null)NexusSoundEstimate.space(edition,sections.size,bpm,beats,bars,barMemory,oneCopy)
                else NexusSoundEstimate.durationSpace(edition,sections.size,durationUs,oneCopy)
            val pad=NexusSoundWaveContainer.pad(baseAllowance.frames,channels)
            val grid=invoke(JSONObject().put("mode","grid").put("sections",sections.size).apply{
                if(durationUs==null)put("bpm",bpm).put("beats",beats).put("bars",bars)
                else put("durationUsPerSection",durationUs)
                if(pad!=0)put("riffWordAligned",true)
            })
            require(grid.getString("policy")==POLICY)
            val ends=grid.getJSONArray("ends")
            require(ends.length()==sections.size)
            if(durationUs!=null){
                val expected=NexusSoundEstimate.durationEnds(rate,sections.size,durationUs)
                require((0 until ends.length()).all{ends.getLong(it)==expected[it+1]}){"Native elapsed-time boundaries differ"}
            }
            val total=ends.getLong(ends.length()-1)
            val renderEnds=if(autoPartition){
                if(originalRoleContexts!=null)LongArray(originalRoleContexts.length()){i->
                    val row=originalRoleContexts.getJSONObject(i)
                    require(row.getString("policy")==NexusOriginalInstrumentalForm.POLICY&&row.getInt("section")==i&&row.getInt("sampleRate")==rate&&
                        row.getLong("totalFrames")==total&&row.getLong("sectionStart")== (if(i==0)0L else originalRoleContexts.getJSONObject(i-1).getLong("sectionEnd")))
                    row.getLong("sectionEnd")
                }.also{require(it.first()>0L&&it.last()==total&&it.asList().zipWithNext().all{(a,z)->a<z})}
                else if(songClock!=null){require(songClock.rate==rate&&songClock.frames==total);songClock.ends}
                else if(durationUs!=null)NexusSoundAutoSections.elapsed(total,rate)
                else NexusSoundAutoSections.musical(total,rate,bpm,beats,bars)
            }else LongArray(ends.length()){ends.getLong(it)}
            val renderCount=renderEnds.size
            if(autoPartition)record.put("automaticSectionEnds",JSONArray(renderEnds.toList()))
            fun end(i:Int)=if(i==0)0L else renderEnds[i-1]
            val frames=end(renderCount);val stride=Math.multiplyExact(3,channels)
            fun wholeClock(at:Long)=NexusSoundWholeFormClock.request(at,frames)
            fun wholeClockReceipt(row:JSONObject?,at:Long)=NexusSoundWholeFormClock.verify(row,at,frames,rate,globalForm)
            fun roleReceipt(row:JSONObject?,section:Int,at:Long){
                if(originalRoleContexts==null){require(row==null);return}
                val proof=checkNotNull(row)
                require(proof.getString("policy")==NexusOriginalInstrumentalForm.POLICY&&proof.getBoolean("actualContextApplied")&&
                    !proof.getBoolean("usesFutureTarget")&&!proof.getBoolean("independentMusicalQualityAccepted")&&proof.getLong("position")==at&&
                    p.sha.matches(proof.getString("encoderInputDigest"))&&p.same(proof.getJSONObject("source"),originalRoleContexts.getJSONObject(section)))
            }
            val allowance=if(autoPartition)NexusSoundEstimate.partitionedSpace(edition,frames,renderCount,oneCopy)else baseAllowance
            if(measured!=null)require(rate==16000&&channels==2&&frames==measured.frames&&frames>window){
                "Reviewed arrangements require stereo 16 kHz and must extend beyond one native window."
            }
            require(frames==allowance.frames){"Studio and native Sound clocks disagree"}
            val codes=grid.getJSONArray("header")
            require(codes.length()==44)
            val waveHeader=ByteArray(44){i->codes.getInt(i).also{require(it in 0..255)}.toByte()}
            val expectedHeader=NexusSoundWaveContainer.expectedHeader(header(frames.toInt(),rate,channels),pad)
            require(waveHeader.contentEquals(expectedHeader)){"Studio and native Sound clocks or RIFF layout disagree"}
            procedure?.observe("plan-sound-clock",JSONObject().put("nativeGridDigest",p.digest(grid)),
                JSONObject().put("plannedFrames",frames).put("sampleRate",rate).put("channels",channels).put("clockPlanned",true))
            val waveBytes=allowance.wave
            require(waveBytes<=maximumWave){"Allow at least ${allowance.minimumMiB} MiB per WAV"}
            val pulse=if(barMemory)NexusSoundPulse(rate,bpm,beats,bars,channels,window,prefixFrames) else null
            val recordBytes=allowance.recordBytes
            val macroSpan=rate.toLong()*3L/5L
            // Closing a macro horizon may shorten one delivered window. Its
            // additional journal row is included in the conservative space
            // admission; no duration or audio extent is changed.
            val feedbackPossible=macroAvailable&&!barMemory&&macroSpan>=2L
            val feedbackExtra=if(feedbackPossible)(frames+macroSpan-1L)/macroSpan+renderCount else 0L
            val records=Math.addExact(allowance.records,feedbackExtra)
            val peak=Math.addExact(Math.addExact(allowance.peak,Math.multiplyExact(feedbackExtra,recordBytes)),
                if(sidecarAvailable)Math.multiplyExact(records,(macroRecordMaximum+4).toLong())else 0L)
            progress("WAV $waveBytes bytes · estimated peak with journal $peak bytes")
            NexusPhoneBudget.ready(c,signal)
            record.put("layout",layout).put("frames",frames).put("sampleRate",rate).put("channels",channels)
            val planned=mutableListOf<String>()
            val learnedSources=mutableListOf<Int>()
            val comparisons=JSONArray()
            if(autoGoal){
                require(macroLanguageAvailable){"This edition has no acquired original acoustic goal vocabulary."}
                ensembleCompanions?.let{require(it.length()==renderCount&&seededGoals&&harmonicVocabulary&&globalForm){"Ensemble requires the acquired complete-form and seeded harmonic goal route."}}
                val acquired=NexusSoundGoalPin.obtain(c,basis,pin.revision,learnedRoute,renderCount,edition.score,signal,if(seededGoals)p.digest(seed)else null,learnedReturn,formMemory){previous->
                    progress("Composing original acoustic direction · section ${previous.size+1} of ${renderCount}")
                    invoke(JSONObject().put("mode","compose-acoustic-goal").put("previous",JSONArray(previous)).apply{
                        if(expressiveVocabulary)put("goalVocabularyPolicy",vocabulary)
                        ensembleCompanions?.let{put("ensembleCompanion",it.getJSONObject(previous.size))}
                        originalRoleContexts?.let{put("originalRoleContext",it.getJSONObject(previous.size))}
                        if(globalForm)put("wholeForm",wholeClock(end(previous.size)))
                        if(seededGoals)put("goalSampling",JSONObject().put("policy",samplingPolicy).put("seed",p.digest(seed)).put("section",previous.size))
                        if(formMemory)put("goalFormMemory",JSONObject().put("policy",memoryPolicy).put("section",previous.size))
                        if(phraseLookahead&&previous.size+1<renderCount){
                            // The next authored section boundary and actual
                            // already retained companion roles are context,
                            // not a target recording or future current-role PCM.
                            put("phraseLookahead",JSONObject().put("policy",phrasePolicy).put("nextPosition",end(previous.size+1)).also{row->
                                originalRoleContexts?.let{row.put("nextRole",it.getJSONObject(previous.size+1))}
                                ensembleCompanions?.let{row.put("nextCompanion",it.getJSONObject(previous.size+1))}
                            })
                        }
                        if(learnedReturn){
                            val eligible=if(end(previous.size+1)-end(previous.size)>=macroSpan)
                                previous.indices.filter{end(it+1)-end(it)>=macroSpan}else emptyList()
                            put("goalReturn",JSONObject().put("policy",NexusSoundOriginalReturn.LEARNED).put("eligibleSections",JSONArray(eligible)))
                        }
                    })
                }
                val rows=acquired.getJSONArray("goals")
                for(i in 0 until rows.length()){
                    val row=rows.getJSONObject(i)
                    if(harmonicVocabulary)require(row.getString("expressiveVocabularyPolicy")==vocabulary)
                    ensembleCompanions?.let{require(p.same(row.getJSONObject("ensembleCompanion"),it.getJSONObject(i)))}
                    wholeClockReceipt(row.optJSONObject("wholeFormClock"),end(i))
                    roleReceipt(row.optJSONObject("originalRoleContext"),i,end(i))
                    if(phraseLookahead&&i+1<renderCount){
                        val proof=row.getJSONObject("phraseLookahead")
                        require(proof.getString("policy")==phrasePolicy&&proof.getLong("nextPosition")==end(i+1)&&
                            !proof.getBoolean("claimsObservedFuture")&&!proof.getBoolean("nextGoalCommitted")&&!proof.getBoolean("sourceMusicUsed")&&!proof.getBoolean("sourceEventsTransferred")&&!proof.getBoolean("independentMusicalQualityAccepted"))
                        val selected=proof.getString("selectedGoal")
                        require(proof.getBoolean("finalGoalSurvived")== (selected==row.getString("goal")))
                        if(proof.optBoolean("alternateSelected")){
                            val base=proof.getJSONObject("originalPath");val challenger=proof.getJSONObject("alternatePath")
                            fun loss(v:JSONObject,k:String)=v.getDouble(k).also{require(it.isFinite()&&it>=0.0)}
                            require(selected==proof.getString("alternateGoal")&&loss(challenger,"nextNll")+1e-9<loss(base,"nextNll")&&
                                loss(challenger,"currentNll")+loss(challenger,"nextNll")+1e-9<loss(base,"currentNll")+loss(base,"nextNll"))
                            // If ordinary learned recurrence superseded the
                            // proposal, its own exact receipt must consume it.
                            if(!proof.getBoolean("finalGoalSurvived"))require(row.optJSONObject("originalReturn")?.optString("originalGoal")==selected)
                        }
                    }else require(!row.has("phraseLookahead"))
                    if(learnedReturn){
                        val source=NexusSoundOriginalReturn.selected(row,planned)
                        require(source<0||end(source+1)-end(source)>=macroSpan&&end(i+1)-end(i)>=macroSpan)
                        learnedSources.add(source)
                    }
                    planned.add(row.getString("goal"))
                }
                record.put("acquiredAcousticGoals",rows)
            }else if(search&&measured!=null){
                // Match native qualification exactly. Do not rank rounded
                // JSON likelihoods through a second implementation.
                progress("Comparing the reviewed four-path arrangement")
                val decision=invoke(JSONObject().put("mode","form-search").put("sections",JSONArray(sections.map{JSONArray(it)})))
                val choices=decision.getJSONArray("selected")
                val proof=decision.getJSONObject("formSearch")
                require(decision.getString("policy")==NexusSoundReview.SEARCH&&proof.getString("schema")==NexusSoundReview.SEARCH&&
                    proof.getInt("frontier")==4&&proof.getInt("calls")>sections.size&&p.sha.matches(proof.getString("trace"))&&
                    proof.get("qualityAccepted")==false&&choices.length()==sections.size)
                for(i in sections.indices)planned.add(choices.getString(i).also{require(it in sections[i])})
                record.put("formSearch",proof)
            }else if(search){
                planned.addAll(NexusArrangementSearch.plan(sections,formCapacity,record,signal,progress,::invoke))
            }else for((i,options) in sections.withIndex()){
                progress("Considering section ${i+1} of ${sections.size}")
                val context=NexusSoundEstimate.formSuffix(planned,options,formCapacity)
                val decision=invoke(JSONObject().put("mode","section").put("previous",JSONArray(context))
                    .put("options",JSONArray(options)))
                val retained=decision.getString("selected")
                require(decision.getString("policy")==POLICY&&retained in options)
                planned.add(retained);comparisons.put(decision.getJSONArray("comparisons"))
            }
            // Earlier occurrences always address a finished, journal-verified interval.
            val firstOccurrence=HashMap<String,Int>()
            var recurrence=planned.mapIndexed{i,phrase->
                val exact=firstOccurrence.putIfAbsent(phrase,i)?:-1
                if(learnedReturn&&learnedSources[i]>=0)learnedSources[i]else exact
            }
            record.put("sectionSource",JSONArray(recurrence))
            record.put("plan",JSONArray(planned)).put("alternatives",comparisons)
            // Project selection fences its journal; never adopt unassigned
            // work into another project as a side effect of resuming.
            if(!project.isNullOrBlank())record.put("productionProject",project)
            // A ceiling does not change the new work ID or its native
            // stream seed. Reopen either exact historical journal name if
            // still working at its original ceiling; never reseed a prefix.
            fun retained(key:String):Boolean{
                val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-arrangement/$key")
                if(!dir.exists())return false
                require(dir.canonicalFile==dir&&dir.isDirectory)
                val log=File(dir,"windows")
                val sealed=File(dir,"audio-publication.signed")
                val backup=File(dir,"audio-publication.signed.bak")
                require(listOf(log,sealed,backup).all{it.canonicalFile==it&&(!it.exists()||it.isFile)})
                return log.length()>0L||sealed.isFile||backup.isFile
            }
            if(causalHistoryAvailable)record.put("causalHistoryPolicy","asterion.causal-sound-history/1")
            if(macroAvailable)record.put("macroPlanJournalPolicy","asterion.sound-acoustic-macro-forecast/1")
            if(learnedRoute!=null)record.put("audioRouteReceiptJournalPolicy",NexusAudioRoutePin.POLICY)
            val allowLegacy=durationUs==null&&!barMemory&&route==null&&approvedTask==null&&!causalHistoryAvailable
            fun select(plan:JSONObject):NexusSoundWorkIdentity.Journal{
                val current=NexusSoundWorkIdentity.select(NexusSoundWorkIdentity.candidates(plan,maximumWave),allowLegacy,::retained)
                // Preserve both exact historical journals and their earlier
                // storage allowance identity. Never change a retained take.
                return if(retained(current.work))current else NexusSoundWorkIdentity.select(
                    NexusSoundWorkIdentity.candidates(plan,NexusSoundWorkIdentity.DEFAULT_MAX_WAVE),allowLegacy,::retained)
            }
            val historical=select(record)
            val macroFeedback=feedbackPossible&&!retained(historical.work)
            val feedbackWork=if(macroFeedback){record.put("macroRealizationPolicy",MACRO_REALIZATION);select(record)}else historical
            // Never change a retained ordinary macro feedback journal. New
            // repeated-section work uses measured acoustic reprise instead
            // of placing a raw earlier waveform in an untrained future pad.
            var macroReprise=macroFeedback&&recurrence.any{it>=0}&&!retained(feedbackWork.work)
            var selected=if(macroReprise){record.put("macroReprisePolicy",MACRO_REPRISE);select(record)}else feedbackWork
            // A new automatically authored long form can return to an earlier
            // compatible gesture with different timbral/level instructions.
            // Never reidentify an already journaled or published arrangement.
            if(learnedReturn&&macroReprise&&recurrence.indices.any{i->recurrence[i]>=0&&planned[i]!=planned[recurrence[i]]}){
                record.put("automaticVariedReturnPolicy",NexusSoundOriginalReturn.POLICY)
                selected=select(record)
            }
            if(!learnedReturn&&autoPartition&&macroFeedback&&!retained(selected.work)){
                val varied=NexusSoundOriginalReturn.sources(planned,renderEnds,recurrence,macroSpan)
                if(varied!=recurrence){
                    recurrence=varied
                    record.put("sectionSource",JSONArray(recurrence))
                        .put("automaticVariedReturnPolicy",NexusSoundOriginalReturn.POLICY)
                        .put("macroReprisePolicy",MACRO_REPRISE)
                    macroReprise=true
                    selected=select(record)
                }
            }
            val harmonicJoin=route==null&&approvedTask==null&&!barMemory&&!retained(selected.work)
            if(harmonicJoin){record.put("harmonicJoinPolicy",HARMONIC_JOIN);selected=select(record)}
            val causalArtist=causalHistoryAvailable&&artist!=null&&!barMemory&&!retained(selected.work)
            if(causalArtist){record.put("artistDynamicsPolicy",CAUSAL_ARTIST);selected=select(record)}
            // Only ordinary independent instrumental creation with the exact
            // selected K05 source and no approved incumbent acoustic operator.
            // Retained work remains bound to its old request.
            val ordinaryExpression=dynamicsSource?.optJSONObject("ordinaryExpressionRelation")?.takeIf{
                route==null&&approvedTask==null&&!barMemory&&songClock==null&&originalRoleContexts==null&&knowledge.length()==0&&causalHistoryAvailable&&sidecarAvailable&&!retained(selected.work)
            }
            ordinaryExpression?.let{record.put("ordinaryArtistExpressionPolicy",it.getString("schema"));selected=select(record)}
            val sectionRelation=autoPartition&&macroAvailable&&causalHistoryAvailable&&macroLanguageAvailable&&!retained(selected.work)
            if(sectionRelation){record.put("actualSectionRelationPolicy",SECTION_RELATION);selected=select(record)}
            val headroomBridge=route==null&&approvedTask==null&&!barMemory&&!retained(selected.work)
            if(headroomBridge){record.put("headroomBridgePolicy",HEADROOM_BRIDGE);selected=select(record)}
            val emergentRhythm=durationUs!=null&&autoGoal&&causalHistoryAvailable&&!barMemory&&
                layout.optString("rhythmicClockPolicy")=="asterion.sound-accent-clock-conditioning/1"&&!retained(selected.work)
            if(emergentRhythm){record.put("emergentRhythmPolicy",EMERGENT_RHYTHM);selected=select(record)}
            val transitionDraw=autoGoal&&macroAvailable&&macroFeedback&&!retained(selected.work)
            if(transitionDraw){record.put("transitionDrawPolicy",TRANSITION_DRAW);selected=select(record)}
            val harmonicContinuity=autoGoal&&harmonicVocabulary&&globalForm&&sectionRelation&&!barMemory&&
                route==null&&approvedTask==null&&!retained(selected.work)
            if(harmonicContinuity){record.put("harmonicContinuityPolicy",NexusSoundHarmonicContinuity.POLICY);selected=select(record)}
            val timbreRetake=timbreVocabulary&&autoGoal&&globalForm&&!barMemory&&route==null&&approvedTask==null&&!retained(selected.work)
            if(timbreRetake){record.put("timbreRetakePolicy",NexusSoundTimbreRetake.POLICY);selected=select(record)}
            val legacy=selected.legacySeed
            if(!legacy)record.put("streamPolicy",POLICY)
            val key=selected.work
            val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-arrangement/$key")
            require(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdirs()||dir.isDirectory))
            val wave=File(dir,"stream.wav")
            val journal=File(dir,"windows")
            val macroFile=File(dir,"macro-plans")
            if(sidecarAvailable)require(macroFile.canonicalFile==macroFile&&(!macroFile.exists()||macroFile.isFile))
            RandomAccessFile(journal,"rw").use{log->
                (log.channel.tryLock()?:error("Arrangement in use")).use lease@{
                    if(NexusAudioPublication.recoverWithin(c,pin,dir,wave,key,project,signal,
                            ::current,::checkSaved)){
                        NexusSoundArrangementLookup.retain(c,basis,key,signal)
                        if(barMemory)NexusSoundPulse.clear(dir)
                        log.setLength(0);log.fd.sync()
                        if(sidecarAvailable&&macroFile.isFile)macroFile.delete()
                        progress("Recovered the exact retained arrangement")
                        return@lease NexusAudioPublication.saved(c,pin,dir,key,project)
                    }
                    NexusAudioPublication.beforeWriting(wave)
                    val pulseLog=if(barMemory)NexusSoundPulse.Journal(dir,key,records,log.length()) else null
                    (if(sidecarAvailable)RandomAccessFile(macroFile,"rw")else null).use{macroLog->
                    RandomAccessFile(wave,"rw").use{pcm->
                        require(NexusPhoneBudget.spendable(dir)+minOf(pcm.length(),waveBytes)+minOf(log.length(),recordBytes*records)+
                            minOf(macroLog?.length()?:0L,Math.multiplyExact(records,(macroRecordMaximum+4).toLong()))>=peak){
                            "Insufficient working space for the WAV, journal, retained copy and recovery reserve"
                        }
                        pcm.seek(0);pcm.write(waveHeader)
                        val completeWave=MessageDigest.getInstance("SHA-256").apply{update(waveHeader)}
                        var position=0;var section=0;var ordinal=0
                        val sectionFeedback=if(autoPartition)NexusSoundSectionFeedback(renderEnds,rate,channels,planned,ensembleMacro)else null
                        val sectionRelations=JSONArray()
                        fun sectionClock(i:Int)=JSONObject().put("policy",SECTION_RELATION).put("index",i)
                            .put("start",end(i)).put("end",end(i+1))
                        fun retainSectionRelation(receipt:JSONObject?,at:Int,i:Int){
                            if(receipt==null)return
                            require(sectionRelation&&i>0&&at.toLong()==end(i)&&receipt.getString("policy")==SECTION_RELATION&&
                                receipt.getInt("section")==i&&receipt.getInt("actualPriorSection")==i-1&&
                                receipt.getLong("observedThrough")==end(i)&&receipt.getDouble("observedRms").let{it.isFinite()&&it>=0.0}&&
                                !receipt.getBoolean("usesFutureTarget"))
                            sectionRelations.put(receipt)
                        }
                        var history:JSONObject?=null
                        var wholeFormWindows=0L
                        var harmonicWindows=0L;var harmonicObserved=0L;var harmonicMatches=0L
                        var timbreObserved=0L;var timbreMatches=0L
                        var timbreRetakeCompared=0L;var timbreRetakeSelected=0L;var timbreRetakeChain=p.digest(key+"/"+NexusSoundTimbreRetake.POLICY)
                        fun timbreRetakeReceipt(receipt:JSONObject?,position:Int,frames:Int,sha:String){
                            if(receipt==null)return
                            require(timbreRetake)
                            timbreRetakeCompared++
                            if(NexusSoundTimbreRetake.verify(receipt,position.toLong(),frames,sha))timbreRetakeSelected++
                            timbreRetakeChain=p.digest("$timbreRetakeChain/${p.digest(receipt)}/$sha")
                        }
                        var harmonicRetakeCompared=0L;var harmonicRetakeSelected=0L
                        var harmonicBefore=0.0;var harmonicAfter=0.0;var harmonicRetakeChain=""
                        fun harmonicRetake(receipt:JSONObject?,position:Int,frames:Int,sha:String){
                            if(receipt==null)return
                            require(harmonicContinuity)
                            harmonicRetakeCompared++
                            if(NexusSoundHarmonicContinuity.verify(receipt,position.toLong(),frames,sha,prefixFrames)){
                                harmonicRetakeSelected++;harmonicBefore+=receipt.getDouble("baselineDistance");harmonicAfter+=receipt.getDouble("candidateDistance")
                            }
                            harmonicRetakeChain=p.digest("$harmonicRetakeChain/${p.digest(receipt)}/$sha")
                        }
                        var songHarmonyCompared=0L;var songHarmonySelected=0L
                        var songHarmonyBefore=0.0;var songHarmonyAfter=0.0
                        var songHarmonyChain=p.digest(key+"/"+NexusOriginalSongClock.HARMONY)
                        fun songHarmonyReceipt(receipt:JSONObject?,position:Int,frames:Int,sha:String,requested:JSONObject?=null){
                            if(receipt==null)return
                            val course=checkNotNull(songClock?.harmony)
                            val remaining=Math.toIntExact(receipt.getLong("witnessThrough")-position)
                            require(remaining in 1..window)
                            val expected=checkNotNull(course.witness(position.toLong(),remaining,window))
                            if(requested!=null)require(p.same(expected,requested))
                            songHarmonyCompared++
                            if(NexusOriginalSongClock.verifyHarmony(receipt,expected,position.toLong(),frames,sha)){
                                songHarmonySelected++;songHarmonyBefore+=receipt.getDouble("baselineTension")
                                songHarmonyAfter+=receipt.getDouble("candidateTension")
                            }
                            songHarmonyChain=p.digest("$songHarmonyChain/${p.digest(receipt)}/$sha")
                        }
                        fun harmonicReceipt(receipt:JSONObject?,plannedFrames:Int,actualSha:String){
                            if(harmonicVocabulary){
                                val row=checkNotNull(receipt)
                                require(row.getString("policy")==HARMONIC_GOAL&&p.sha.matches(row.getString("scoreDigest"))&&
                                    row.getBoolean("nativeScoreContextExecuted")&&!row.getBoolean("usesObservedFuture")&&!row.getBoolean("independentMusicalQualityAccepted"))
                                harmonicWindows=Math.addExact(harmonicWindows,1L)
                                if(timbreVocabulary){
                                    require(row.getString("timbrePolicy")==TIMBRE_GOAL)
                                    row.optJSONObject("timbreReadback")?.let{view->
                                        val wanted=view.getJSONArray("wanted");val observed=view.getJSONArray("observed")
                                        val a=(0 until wanted.length()).map(wanted::getString).toSet();val z=(0 until observed.length()).map(observed::getString).toSet()
                                        val band=setOf("low-band energy","mid-band energy","high-band energy","balanced-band energy")
                                        val density=setOf("concentrated partial energy","diffuse spectral energy")
                                        require(a.size==wanted.length()&&z.size==observed.length()&&a.size<=2&&z.size<=2&&(a+z).all{it in band||it in density}&&
                                            view.getInt("frames")==plannedFrames&&view.getString("pcmSha256")==actualSha&&
                                            view.getString("source")=="delivered-quantized-pcm24"&&view.getInt("matched")==a.intersect(z).size&&!view.getBoolean("claimsInstrumentIdentity"))
                                        timbreObserved=Math.addExact(timbreObserved,a.count{wantedLabel->z.any{(it in band)==(wantedLabel in band)}}.toLong())
                                        timbreMatches=Math.addExact(timbreMatches,a.intersect(z).size.toLong())
                                        sectionFeedback?.timbre(z,plannedFrames)
                                    }
                                }else require(!row.has("timbrePolicy")&&!row.has("timbreReadback"))

                                row.optJSONObject("readback")?.let{view->
                                    val wanted=view.getJSONArray("wanted");val observed=view.getJSONArray("observed")
                                    val a=(0 until wanted.length()).map(wanted::getString).toSet()
                                    val z=(0 until observed.length()).map(observed::getString).toSet()
                                    require(a.size==wanted.length()&&z.size==observed.length()&&a.isNotEmpty()&&a.size<=2&&z.size<=2&&
                                        (a+z).all{it in setOf("focused pitch-class energy","distributed pitch-class energy","stable pitch-class energy","changing pitch-class energy")}&&
                                        view.getInt("frames")==plannedFrames&&view.getString("pcmSha256")==actualSha&&
                                        view.getString("source")=="delivered-quantized-pcm24"&&view.getInt("matched")==a.intersect(z).size)
                                    fun concentration(label:String)=label.startsWith("focused")||label.startsWith("distributed")
                                    harmonicObserved=Math.addExact(harmonicObserved,a.count{wantedLabel->
                                        z.any{concentration(it)==concentration(wantedLabel)}
                                    }.toLong())
                                    harmonicMatches=Math.addExact(harmonicMatches,a.intersect(z).size.toLong())
                                }
                            }else require(receipt==null)
                        }
                        val executed=JSONObject()
                        fun recordReceipts(rows:JSONObject?){
                            val planned=learnedRoute?:return
                            if(rows==null)return
                            val heads=planned.getJSONObject("heads")
                            for(name in rows.keys()){
                                val actual=rows.getJSONObject(name);val expected=heads.getJSONObject(name)
                                val active=actual.getLong("activeParameterElements")
                                require(p.canonical(actual.getJSONArray("active"))==p.canonical(expected.getJSONArray("selected"))&&
                                    active==expected.getLong("activeParameterElements")&&
                                    actual.getLong("omittedParameterElements")==expected.getLong("totalParameterElements")-active&&
                                    !actual.getBoolean("competenceVerified"))
                                val entry=executed.optJSONObject(name)?:p.copy(actual).put("deliveredWindows",0L)
                                entry.put("deliveredWindows",Math.addExact(entry.getLong("deliveredWindows"),1L))
                                executed.put(name,entry)
                            }
                        }
                        val causalHistory=causalHistoryAvailable&&!legacy
                        fun observedHistory(value:JSONObject,next:Int,sha:String):JSONObject{
                            val body=value.getJSONObject("body")
                            require(p.sha.matches(value.getString("digest"))&&body.getString("schema")=="asterion.causal-sound-history/1"&&
                                body.getString("revision")==pin.revision&&body.getString("root")==record.getString("seed")&&
                                body.getLong("position")==next.toLong()&&body.getString("lastPcmSha256")==sha&&body.getInt("channels")==channels)
                            if(emergentRhythm){
                                val clock=body.getJSONObject("emergentRhythm")
                                require(clock.getString("policy")==EMERGENT_RHYTHM&&clock.getLong("through")==next.toLong()&&
                                    clock.getInt("rate")==rate&&clock.getInt("channels")==channels)
                            }else require(!body.has("emergentRhythm"))
                            if(transitionDraw)require(body.getString("transitionDrawPolicy")==TRANSITION_DRAW)else require(!body.has("transitionDrawPolicy"))
                            return value
                        }
                        fun historyStream(position:Int,count:Int)=JSONObject().put("policy",POLICY).put("root",record.getString("seed"))
                            .put("position",position).put("remaining",count)
                        fun macroPrior(q:JSONObject,position:Int){
                            require(macroSpan in 2L..position.toLong())
                            val bytes=ByteArray(Math.toIntExact(Math.multiplyExact(macroSpan,stride.toLong())))
                            signal.throwIfCanceled()
                            pcm.seek(44L+(position-macroSpan)*stride);pcm.readFully(bytes)
                            q.put("macroPriorPcm24Hex",p.hex(bytes))
                        }
                        var expressionWindows=0L;var expressionFrames=0L;var expressionGain=0.0
                        fun expressionReceipt(proof:JSONObject?,data:ByteArray){
                            if(proof==null)return
                            require(ordinaryExpression!=null&&proof.getString("policy")==ordinaryExpression.getString("schema")&&proof.optBoolean("quantizedReadback")&&
                                !proof.optBoolean("sourceAudioReplayed",true)&&!proof.optBoolean("qualityAccepted",true)&&
                                proof.getString("pcmSha256")==p.hex(MessageDigest.getInstance("SHA-256").digest(data)))
                            val offset=proof.getInt("deliveryOffset");val frames=proof.getInt("measuredFrames");val hop=maxOf(1,(rate+50)/100)
                            require(offset>=0&&frames/hop>=20&&offset.toLong()+frames<=data.size.toLong()/stride)
                            // Read the delivered PCM independently, never the
                            // producer's prediction, and recover the same
                            // quantized 10-ms energy relation on restart.
                            var count=0L;var rises=0L;var sum=0.0;var square=0.0;var prior:Double?=null
                            for(k in 0 until frames/hop){
                                signal.throwIfCanceled();var energy=0.0
                                for(ch in 0 until channels)for(i in 0 until hop){
                                    val at=(offset+k*hop+i)*stride+ch*3
                                    val code=(data[at].toInt() and 255) or ((data[at+1].toInt() and 255) shl 8) or (data[at+2].toInt() shl 16)
                                    val v=code/8388608.0;energy+=v*v
                                }
                                energy/=hop*channels;prior?.let{if(energy>it)rises++};prior=energy;count++;sum+=energy;square+=energy*energy
                            }
                            require(square>0&&count>1)
                            val observed=doubleArrayOf(rises.toDouble()/(count-1),(1-sum*sum/(square*count)).coerceIn(0.0,1.0))
                            val after=proof.getJSONArray("after")
                            require((0..1).all{kotlin.math.abs(observed[it]-after.getDouble(it))<=1e-10})
                            val before=proof.getJSONArray("before");val target=proof.getDouble("target");val residual=proof.getDouble("afterResidual")
                            val initial=kotlin.math.abs(before.getDouble(1)-target);require(residual>=0&&residual+1e-6<initial)
                            expressionWindows++;expressionFrames+=frames;expressionGain+=initial-residual
                        }
                        var realizedMacros=0L;var matchedMacros=0L;var replannedMacros=0L;var totalMacroDistance=0L
                        var artistRealized=0L;var artistMatched=0L;var artistReplanned=0L;var artistDistance=0L
                        var artistThrough=0L;var artistKnowledgeDigest:String?=null
                        val artistGrammarPolicies=sortedSetOf<String>()
                        val artistUsePin=(0 until knowledge.length()).map{knowledge.getJSONObject(it)}.singleOrNull()?.takeIf{it.optString("profile")=="K05"}
                            ?.let{source->JSONObject().apply{for(k in listOf("profile","namespace","revision","sha256","manifestChunk"))put(k,source.getString(k))}}
                        fun macroOutcome(value:JSONObject){
                            if(!macroFeedback)return
                            val row=value.getJSONObject("body").optJSONObject("macroRealization")?:return
                            require(row.getString("policy")==MACRO_REALIZATION&&row.getLong("measuredThrough")==value.getJSONObject("body").getLong("position")&&
                                row.getLong("measuredPrefixFrames")==macroSpan&&row.getLong("measuredDeliveredFrames")==macroSpan&&
                                row.getLong("measuredThrough")-row.getLong("plannedAt")==macroSpan&&p.sha.matches(row.getString("priorPcmSha256")))
                            val distance=row.getLong("axisDistance");require(distance in 0L..4L&&row.getBoolean("replanLocally")== (distance>=2L))
                            realizedMacros++;if(distance==0L)matchedMacros++;if(row.getBoolean("replanLocally"))replannedMacros++
                            totalMacroDistance=Math.addExact(totalMacroDistance,distance)
                            val artist=row.optJSONObject("artistMacro")?:return
                            require(artistUsePin!=null&&artist.getString("policy")=="asterion.sound-realized-artist-macro/1")
                            val digest=artist.getString("knowledgeDigest");val grammar=artist.getString("grammarPolicy")
                            require(p.sha.matches(digest)&&grammar in setOf("asterion.artist-macro-accent-relation/1","asterion.artist-acoustic-transition-grammar/1"))
                            require(artistKnowledgeDigest==null||artistKnowledgeDigest==digest)
                            if(artist.has("previousActualCategory"))require(artist.getString("previousActualCategory").length==1)
                            val through=row.getLong("measuredThrough");require(through>artistThrough)
                            artistThrough=through;artistKnowledgeDigest=digest;artistGrammarPolicies.add(grammar)
                            artistRealized=Math.addExact(artistRealized,1L)
                            if(distance==0L)artistMatched=Math.addExact(artistMatched,1L)
                            if(row.getBoolean("replanLocally"))artistReplanned=Math.addExact(artistReplanned,1L)
                            artistDistance=Math.addExact(artistDistance,distance)
                        }
                        // Only offsets into the already bound durable sidecar
                        // are retained, never previous waveform arrays or a
                        // growing collection of full causal history objects.
                        val referenced=recurrence.filter{it>=0}.toSet()
                        val repriseIndex=HashMap<Int,java.util.TreeMap<Long,Long>>()
                        fun actualReprise(value:JSONObject?,section:Int):JSONObject?{
                            if(!macroReprise||section !in referenced)return null
                            val witness=value?.optJSONObject("body")?.optJSONObject("macroRepriseWitness")?:return null
                            val body=witness.getJSONObject("body")
                            require(body.getString("policy")==MACRO_REPRISE&&body.getString("revision")==pin.revision&&
                                body.getString("root")==record.getString("seed")&&p.sha.matches(witness.getString("digest"))&&
                                p.sha.matches(body.getString("lastPcmSha256"))&&!body.getBoolean("independentMusicalQualityAccepted"))
                            val a=body.getLong("plannedAt");val z=body.getLong("measuredThrough")
                            require(z-a==macroSpan)
                            return witness.takeIf{a>=end(section)&&z<=end(section+1)}
                        }
                        fun indexReprise(witness:JSONObject?,section:Int,offset:Long){
                            if(witness==null)return
                            require(offset>=0&&section in referenced)
                            val at=witness.getJSONObject("body").getLong("plannedAt")-end(section)
                            val index=repriseIndex.getOrPut(section){java.util.TreeMap()}
                            require(index.put(at,offset)==null){"Duplicate observed Sound reprise interval"}
                        }
                        fun attachReprise(q:JSONObject,position:Int,section:Int){
                            if(!macroReprise)return
                            val first=recurrence[section];if(first<0)return
                            val phase=position.toLong()-end(section)
                            val entry=repriseIndex[first]?.floorEntry(phase)?:return
                            if(phase-entry.key>=macroSpan)return
                            val file=checkNotNull(macroLog);val current=file.filePointer
                            val witness=try{
                                file.seek(entry.value);val size=file.readInt();require(size in 1..macroRecordMaximum)
                                val raw=ByteArray(size).also{file.readFully(it)}
                                JSONObject(raw.toString(Charsets.UTF_8)).getJSONObject("repriseWitness")
                            }finally{file.seek(current)}
                            val actual=witness.getJSONObject("body")
                            require(actual.getLong("plannedAt")==end(first)+entry.key&&actual.getLong("measuredThrough")<=end(first+1)&&end(first+1)<=position)
                            q.put("macroReprise",JSONObject().put("policy",MACRO_REPRISE).put("source",witness)
                                .put("sourceSectionStart",end(first)).put("sourceSectionEnd",end(first+1))
                                 .put("targetSectionStart",end(section)).put("targetPhase",phase).apply{
                                    if(planned[first]!=planned[section]){
                                        require(record.optString("automaticVariedReturnPolicy")==NexusSoundOriginalReturn.POLICY)
                                        put("variationPolicy",NexusSoundOriginalReturn.POLICY)
                                        put("sourcePhrase",planned[first]);put("targetPhrase",planned[section]);put("instruction",conditionedBrief)
                                    }
                                })
                        }
                        var ensembleMacroDecisions=0L
                        fun countEnsembleMacro(plan:JSONObject?,position:Int){
                            if(plan==null||plan.getLong("plannedAt")!=position.toLong())return
                            val actual=plan.optJSONObject("ensembleMacroCompanion")
                            val expected=if(transitionDraw)ensembleTrajectory?.witness(position.toLong())else null
                            require((actual==null&&expected==null)||(actual!=null&&expected!=null&&p.same(actual,expected))){
                                "Original ensemble macro did not bind the exact preceding rendered parts."
                            }
                            if(actual!=null)ensembleMacroDecisions=Math.addExact(ensembleMacroDecisions,1L)
                        }
                        var repriseDecisions=0L;var repriseMatches=0L;var repriseDistance=0L
                        fun countReprise(plan:JSONObject?,position:Int){
                            if(!macroReprise||plan==null||plan.getLong("plannedAt")!=position.toLong())return
                            val row=plan.optJSONObject("reprise")?:return
                            require(row.getString("policy")==MACRO_REPRISE&&row.getString("chosenCategory")==plan.getString("category")&&
                                !row.getBoolean("rawAudioReused")&&!row.getBoolean("independentMusicalQualityAccepted"))
                            val distance=row.getLong("axisDistance");require(distance in 0L..4L)
                            repriseDecisions++;if(distance==0L)repriseMatches++;repriseDistance=Math.addExact(repriseDistance,distance)
                        }
                        var chain=MessageDigest.getInstance("SHA-256").digest(p.utf8(key))
                        fun hash(bytes:ByteArray,proof:ByteArray?,macro:ByteArray?=null):ByteArray{
                            val d=MessageDigest.getInstance("SHA-256");d.update(chain)
                            if(proof!=null)d.update(proof)
                            if(macro!=null)d.update(MessageDigest.getInstance("SHA-256").digest(macro))
                            return d.digest(bytes)
                        }
                        while(position<frames){
                            signal.throwIfCanceled()
                            while(position>=end(section+1))section++
                            val offset=recordBytes*ordinal
                            val start=44L+stride.toLong()*position
                            val span=pulse?.span(position,section,recurrence[section]>=0)
                            val remaining=span?.count?:(end(section+1)-position).toInt()
                            if(pulseLog?.retained(ordinal)?:(log.length()>=offset+recordBytes)){
                                log.seek(offset)
                                val n=log.readInt()
                                require(n in 1..min(remaining,window))
                                val proof=if(barMemory)ByteArray(33).also{log.readFully(it)} else null
                                val expected=ByteArray(32);log.readFully(expected)
                                val data=ByteArray(Math.multiplyExact(stride,n))
                                pcm.seek(start);pcm.readFully(data)
                                val macroOffset=macroLog?.filePointer?:-1L
                                val macroBytes=macroLog?.let{file->
                                    val size=file.readInt();require(size in 1..macroRecordMaximum&&file.length()-file.filePointer>=size)
                                    ByteArray(size).also{file.readFully(it)}
                                }
                                val macroRow=macroBytes?.let{JSONObject(it.toString(Charsets.UTF_8))}
                                val macroPcmSha=if(macroRow!=null)p.hex(MessageDigest.getInstance("SHA-256").digest(data))else null
                                if(macroRow!=null)require(macroRow.getInt("ordinal")==ordinal&&macroRow.getInt("position")==position&&
                                    macroRow.getInt("frames")==n&&macroRow.getString("pcmSha256")==macroPcmSha)
                                chain=hash(data,proof,macroBytes)
                                require(chain.contentEquals(expected)){"Arrangement journal differs from recorded samples"}
                                recordReceipts(macroRow?.optJSONObject("receipts"))
                                expressionReceipt(macroRow?.optJSONObject("ordinaryArtistExpression"),data)
                                harmonicReceipt(macroRow?.optJSONObject("harmonicGoal"),n,macroPcmSha.orEmpty())
                                harmonicRetake(macroRow?.optJSONObject("harmonicContinuityRetake"),position,n,macroPcmSha.orEmpty())
                                timbreRetakeReceipt(macroRow?.optJSONObject("timbreRetake"),position,n,macroPcmSha.orEmpty())
                                songHarmonyReceipt(macroRow?.optJSONObject("songHarmonyRetake"),position,n,macroPcmSha.orEmpty())
                                if(wholeClockReceipt(macroRow?.optJSONObject("wholeFormClock"),position.toLong()))wholeFormWindows++
                                sectionFeedback?.append(position.toLong(),data,signal::throwIfCanceled)
                                completeWave.update(data)
                                if(causalHistory){
                                    // Recovery reads each already-authenticated journal
                                    // window once. Rebuild only compact measured history,
                                    // never call the producer or decode originals again.
                                    val digest=p.hex(MessageDigest.getInstance("SHA-256").digest(data))
                                    val observation=JSONObject().put("mode","history-observe").put("stream",historyStream(position,n))
                                        .put("pcm24Hex",p.hex(data)).put("sha256",digest)
                                    history?.let{observation.put("history",it)}
                                    if(emergentRhythm)observation.put("emergentRhythmPolicy",EMERGENT_RHYTHM)
                                    if(transitionDraw)observation.put("transitionDrawPolicy",TRANSITION_DRAW)
                                    if(sectionRelation){
                                        observation.put("sectionClock",sectionClock(section)).put("score",planned[section])
                                        if(rhythmicClock&&!legacy)observation.put("rhythmicClock",ownerRhythm())
                                    }
                                    if(artistMacro)observation.put("knowledge",knowledge)
                                    if(macroFeedback)observation.put("macroRealizationPolicy",MACRO_REALIZATION)
                                    if(macroReprise)observation.put("macroReprisePolicy",MACRO_REPRISE)
                                    macroRow?.optJSONObject("plan")?.let{
                                        countReprise(it,position);countEnsembleMacro(it,position)
                                        observation.put("acousticMacroPlan",it)
                                        if(transitionDraw&&it.getLong("plannedAt")==position.toLong())
                                            ensembleTrajectory?.witness(position.toLong())?.let{w->observation.put("ensembleMacroCompanion",w)}
                                        if(macroFeedback&&it.getLong("plannedAt")==position.toLong())macroPrior(observation,position)
                                    }
                                    val replayed=invoke(observation)
                                    if(sectionRelation){
                                        val actual=replayed.optJSONObject("sectionRelationConditioning")
                                        val saved=macroRow?.optJSONObject("sectionRelation")
                                        require((actual==null&&saved==null)||(actual!=null&&saved!=null&&p.same(actual,saved))){
                                            "Recovered Sound section relation differs from actual retained history."
                                        }
                                        retainSectionRelation(actual,position,section)
                                    }
                                    history=observedHistory(replayed.getJSONObject("history"),position+n,digest)
                                    macroOutcome(checkNotNull(history))
                                    if(macroReprise){
                                        val actual=actualReprise(history,section);val saved=macroRow?.optJSONObject("repriseWitness")
                                        require((actual==null&&saved==null)||(actual!=null&&saved!=null&&p.same(actual,saved))){"Recovered Sound reprise evidence differs from its actual journal"}
                                        indexReprise(actual,section,macroOffset)
                                    }
                                    if(macroRow!=null)require(history!!.getString("digest")==macroRow.getString("historyDigest")){
                                        "Recovered macro plan differs from its actual journaled history."
                                    }
                                }
                                position+=n
                                pulseLog?.advance(checkNotNull(span),n,checkNotNull(proof),position,chain)
                            }else{
                                if(barMemory||ordinal%16==0)NexusPhoneBudget.ready(c,signal)
                                val q=JSONObject().put("mode","continue").put("score",planned[section]).apply{
                                    if(harmonicJoin)put("harmonicJoinPolicy",HARMONIC_JOIN)
                                    if(harmonicVocabulary)put("harmonicGoalPolicy",HARMONIC_GOAL)
                                    if(timbreVocabulary)put("timbreGoalPolicy",TIMBRE_GOAL)
                                    if(timbreRetake)put("timbreRetakePolicy",NexusSoundTimbreRetake.POLICY)
                                    if(harmonicContinuity)put("harmonicContinuityPolicy",NexusSoundHarmonicContinuity.POLICY)
                                    if(globalForm)put("wholeForm",wholeClock(position.toLong()))
                                    originalRoleContexts?.let{put("originalRoleContext",it.getJSONObject(section))}
                                    if(headroomBridge)put("headroomBridgePolicy",HEADROOM_BRIDGE)
                                    if(emergentRhythm)put("emergentRhythmPolicy",EMERGENT_RHYTHM)
                                    if(transitionDraw)put("transitionDrawPolicy",TRANSITION_DRAW)
                                    if(causalArtist)put("artistDynamicsPolicy",CAUSAL_ARTIST)
                                    ordinaryExpression?.let{put("ordinaryArtistExpression",it)}
                                    if(sectionRelation)put("sectionClock",sectionClock(section))
                                }
                                    .put("knowledge",knowledge)
                                val cachedPlan=if(macroFeedback)history?.optJSONObject("body")?.optJSONObject("macroPlan")else null
                                val sameSection=position.toLong()>end(section)
                                val renderRemaining=if(cachedPlan!=null&&sameSection){
                                    require(cachedPlan.getLong("expiresAt")>position)
                                    min(remaining.toLong(),cachedPlan.getLong("expiresAt")-position).toInt()
                                }else remaining
                                if(legacy)q.put("seed",p.digest("$key/$position"))
                                else q.put("stream",JSONObject().put("policy",POLICY).put("root",record.getString("seed"))
                                    .put("position",position).put("remaining",renderRemaining))
                                if(rhythmicClock&&!legacy)q.put("rhythmicClock",ownerRhythm())
                                if(macroFeedback){
                                    q.put("macroRealizationPolicy",MACRO_REALIZATION)
                                    // Supply one actual prior span only for possible new
                                    // macro decisions. Already retained active plans carry
                                    // compact exact prior moments across all later calls.
                                    if(position.toLong()>=macroSpan&&(cachedPlan==null||!sameSection))macroPrior(q,position)
                                }
                                if(transitionDraw&&position.toLong()>=macroSpan&&(cachedPlan==null||!sameSection))
                                    ensembleTrajectory?.witness(position.toLong())?.let{q.put("ensembleMacroCompanion",it)}
                                if(macroReprise){
                                    q.put("macroReprisePolicy",MACRO_REPRISE)
                                    if(cachedPlan==null||!sameSection)attachReprise(q,position,section)
                                }
                                if(causalHistory&&position>0){
                                    val retained=checkNotNull(history){"The causal Sound history differs from the verified journal."}
                                    require(retained.getJSONObject("body").getInt("position")==position)
                                    q.put("history",retained)
                                }
                                if(position>0)q.put("prefix",prefix(pcm,position,prefixFrames,channels))
                                val first=recurrence[section]
                                val recall=!macroReprise&&!learnedReturn&&first>=0&&end(first+1)-end(first)>=prefixFrames&&position>=prefixFrames
                                if(recall){
                                    val phase=position-end(section)
                                    val at=end(first)+phase.coerceAtMost(end(first+1)-end(first)-prefixFrames)
                                    require(at>=0&&at+prefixFrames<=position)
                                    q.put("motif",prefix(pcm,at.toInt()+prefixFrames,prefixFrames,channels))
                                }
                                if(position>0&&!recall&&harmonicVocabulary)songClock?.harmony?.witness(position.toLong(),renderRemaining,window)
                                    ?.let{q.put("songHarmonyWitness",it)}
                                pulse?.attach(q,checkNotNull(span),pcm)
                                val r=invoke(q)
                                val harmonicProof=r.optJSONObject("harmonicGoalConditioning")
                                val wholeProof=r.optJSONObject("wholeFormClock")
                                if(wholeClockReceipt(wholeProof,position.toLong()))wholeFormWindows++
                                roleReceipt(r.optJSONObject("originalRoleContext"),section,position.toLong())
                                val sectionProof=r.optJSONObject("sectionRelationConditioning")
                                retainSectionRelation(sectionProof,position,section)
                                signal.throwIfCanceled()
                                if(rhythmicClock&&!legacy){
                                    val clock=r.getJSONObject("rhythmicClock");val denominator=60L*rate
                                    val global=Math.addExact(position.toLong(),sharedRhythmOrigin?:0L)
                                    val phase=((Math.multiplyExact(global,bpm.toLong()))%denominator)*64/denominator
                                    if(sharedRhythmOrigin!=null){
                                        require(clock.getString("sharedPolicy")==NexusLayeredSound.SHARED_RHYTHM&&clock.getLong("phaseOriginFrames")==sharedRhythmOrigin&&clock.getLong("globalPosition")==global)
                                    }else require(!clock.has("sharedPolicy"))
                                    require(clock.getString("policy")=="asterion.sound-accent-clock-conditioning/1"&&clock.getInt("bpm")==bpm&&
                                        clock.getLong("position")==position.toLong()&&clock.getLong("tempoBin")==bpm.toLong()&&
                                        clock.getLong("phaseBin")==phase&&!clock.getBoolean("claimsDeliveredBeatAccuracy")&&!clock.getBoolean("independentMusicalQualityAccepted"))
                                }
                                r.optJSONObject("emergentRhythm")?.let{clock->
                                    require(emergentRhythm&&clock.getString("policy")==EMERGENT_RHYTHM&&
                                        clock.getLong("observedThrough")==position.toLong()&&clock.getLong("observedOrigin")>=0&&
                                        clock.getLong("span")>0&&Math.addExact(clock.getLong("observedOrigin"),clock.getLong("span"))<=position.toLong()&&clock.getLong("intervals")>=2&&
                                        clock.getLong("tempoBin") in 30L..300L&&clock.getLong("phaseBin") in 0L..63L&&
                                        !clock.getBoolean("usesFutureTarget")&&!clock.getBoolean("claimsDeliveredBeatAccuracy"))
                                    if(clock.has("inferredGridCycles"))require(clock.getLong("inferredGridCycles")>clock.getLong("intervals"))
                                }
                                r.optJSONObject("acousticMacroPlan")?.let{plan->plan.optJSONObject("acousticPrior")?.let{prior->
                                    require(macroLanguageAvailable&&prior.getString("policy")=="asterion.sound-acoustic-macro-language/1"&&prior.getLong("observedThrough")==plan.getLong("plannedAt")&&
                                        prior.getLong("observedFrames")==macroSpan&&p.sha.matches(prior.getString("pcmSha256"))&&!prior.getBoolean("usesFutureTarget")&&!prior.getBoolean("rawAudioReused"))
                                }}
                                countReprise(r.optJSONObject("acousticMacroPlan"),position);countEnsembleMacro(r.optJSONObject("acousticMacroPlan"),position)
                                val proof=pulse?.evidence(q,r,checkNotNull(span))
                                require(r.optBoolean("recalled",false)==recall)
                                val codes=r.getJSONArray("pcm24")
                                val available=r.getInt("frames")
                                require(available in 1..window&&codes.length()==Math.multiplyExact(channels,available)&&r.getInt("sampleRate")==rate&&
                                    r.getInt("channels")==channels&&r.getInt("prefixFrames")==prefixFrames)
                                val n=min(renderRemaining,available)
                                val data=ByteArray(Math.multiplyExact(stride,n))
                                for(i in 0 until Math.multiplyExact(n,channels)){
                                    if(i%1024==0)signal.throwIfCanceled()
                                    val code=codes.getInt(i)
                                    require(code in -8388608..8388607)
                                    for(k in 0..2)data[3*i+k]=(code shr (8*k)).toByte()
                                }
                                if(!legacy){
                                    val receipt=r.getJSONObject("delivery")
                                    require(receipt.getString("policy")==POLICY&&receipt.getInt("frames")==n&&
                                        receipt.getString("sha256")==p.hex(MessageDigest.getInstance("SHA-256").digest(data))){
                                        "The collected samples differ from the native Sound window"
                                    }
                                }
                                val expressionProof=r.optJSONObject("ordinaryArtistExpression")
                                expressionReceipt(expressionProof,data)
                                harmonicReceipt(harmonicProof,n,if(harmonicProof!=null)r.getJSONObject("delivery").getString("sha256") else "")
                                val retuneProof=r.optJSONObject("harmonicContinuityRetake")
                                harmonicRetake(retuneProof,position,n,if(retuneProof!=null)r.getJSONObject("delivery").getString("sha256") else "")
                                val timbreProof=r.optJSONObject("timbreRetake")
                                timbreRetakeReceipt(timbreProof,position,n,if(timbreProof!=null)r.getJSONObject("delivery").getString("sha256") else "")
                                val songProof=r.optJSONObject("songHarmonyRetake")
                                songHarmonyReceipt(songProof,position,n,if(songProof!=null)r.getJSONObject("delivery").getString("sha256") else "",q.optJSONObject("songHarmonyWitness"))
                                if(causalHistory){
                                    val digest=p.hex(MessageDigest.getInstance("SHA-256").digest(data))
                                    history=observedHistory(r.getJSONObject("history"),position+n,digest)
                                    if(macroFeedback)macroOutcome(checkNotNull(history))
                                    r.optJSONObject("historyConditioning")?.let{condition->
                                        require(position>0&&condition.getString("policy")=="asterion.causal-sound-history/1"&&
                                            condition.getLong("observedFrames")==position.toLong()&&!condition.getBoolean("usesFutureTarget")&&
                                            condition.getString("stateDigest")==q.getJSONObject("history").getString("digest")&&
                                            p.sha.matches(condition.getString("descriptorDigest")))
                                    }
                                }
                                val macroBytes=macroLog?.let{file->
                                    val offset=file.filePointer
                                    val row=JSONObject().put("ordinal",ordinal).put("position",position).put("frames",n)
                                        .put("pcmSha256",p.hex(MessageDigest.getInstance("SHA-256").digest(data)))
                                        .put("plan",r.optJSONObject("acousticMacroPlan")?:JSONObject.NULL)
                                    history?.let{row.put("historyDigest",it.getString("digest"))}
                                    if(expressionProof!=null)row.put("ordinaryArtistExpression",expressionProof)
                                    if(sectionProof!=null)row.put("sectionRelation",sectionProof)
                                    if(harmonicProof!=null)row.put("harmonicGoal",harmonicProof)
                                    if(retuneProof!=null)row.put("harmonicContinuityRetake",retuneProof)
                                    if(timbreProof!=null)row.put("timbreRetake",timbreProof)
                                    if(songProof!=null)row.put("songHarmonyRetake",songProof)
                                    if(wholeProof!=null)row.put("wholeFormClock",wholeProof)
                                    val witness=actualReprise(history,section)
                                    if(witness!=null)row.put("repriseWitness",witness)
                                    if(learnedRoute!=null){
                                        val receipts=r.optJSONObject("specialistRouteReceipts")?:JSONObject()
                                        recordReceipts(receipts);row.put("receipts",receipts)
                                    }
                                    val bytes=p.utf8(p.canonical(row))
                                    require(bytes.size in 1..macroRecordMaximum)
                                    // Truncate only the uncommitted tail after replaying every
                                    // earlier main-chain-verified sidecar row.
                                    file.setLength(file.filePointer);file.writeInt(bytes.size);file.write(bytes);file.fd.sync()
                                    indexReprise(witness,section,offset)
                                    bytes
                                }
                                signal.throwIfCanceled()
                                pcm.seek(start);pcm.write(data)
                                completeWave.update(data)
                                chain=hash(data,proof,macroBytes)
                                // Publish a run of records only after the PCM bytes are durable.
                                pcm.fd.sync()
                                log.seek(offset);log.writeInt(n)
                                if(proof!=null)log.write(proof)
                                log.write(chain)
                                if(barMemory||ordinal%16==0)log.fd.sync()
                                sectionFeedback?.append(position.toLong(),data,signal::throwIfCanceled)
                                position+=n
                                pulseLog?.advance(checkNotNull(span),n,checkNotNull(proof),position,chain)
                            }
                            if(ordinal++%8==0)progress("Section ${section+1} · ${position/rate} of ${frames/rate} seconds")
                        }
                        require(position.toLong()==frames)
                        signal.throwIfCanceled()
                        if(pad!=0){
                            // The null pad belongs to RIFF framing only, not
                            // the signed sample count, window chain or tempo.
                            pcm.seek(44L+stride*frames);pcm.write(0)
                            completeWave.update(0.toByte())
                            record.put("wavePadBytes",pad)
                        }
                        pcm.setLength(waveBytes);pcm.fd.sync();log.fd.sync()
                        signal.throwIfCanceled()
                        if(ordinaryExpression!=null)record.put("ordinaryArtistExpressionSummary",JSONObject().put("policy",ordinaryExpression.getString("schema"))
                            .put("source",dynamicsSource?.getString("source")).put("measuredDeliveryWindows",expressionWindows)
                            .put("measuredDeliveryFrames",expressionFrames).put("verifiedResidualGain",expressionGain).put("qualityAccepted",false))
                        if(sectionFeedback!=null)record.put("actualAcousticSectionOutcomes",sectionFeedback.complete())
                        if(ensembleMacro)record.put("actualEnsembleMacroDecisions",ensembleMacroDecisions)
                        songClock?.harmony?.let{record.put("measuredSongHarmony",JSONObject().put("policy",NexusOriginalSongClock.HARMONY)
                            .put("sourceDigest",it.sourceDigest).put("comparedWindows",songHarmonyCompared).put("selectedWindows",songHarmonySelected)
                            .put("selectedBaselineTensionSum",songHarmonyBefore).put("selectedCandidateTensionSum",songHarmonyAfter)
                            .put("receiptChain",songHarmonyChain).put("claimsMusicalQuality",false))}
                        if(sectionRelation)record.put("actualSectionRelationConditioning",sectionRelations)
                        if(pulseLog!=null)record.put("barDecisions",pulseLog.complete(ordinal))
                        if(causalHistory)record.put("causalHistory",checkNotNull(history))
                        if(macroFeedback)record.put("macroRealizationSummary",JSONObject().put("policy",MACRO_REALIZATION)
                            .put("completedForecasts",realizedMacros).put("matchedForecasts",matchedMacros)
                            .put("contradictedForecastsRequiringLocalReplan",replannedMacros).put("totalAxisDistance",totalMacroDistance)
                            .put("independentMusicalQualityAccepted",false))
                        if(artistRealized>0L)record.put("artistMacroRealizationSummary",JSONObject()
                            .put("schema","nexus.sound-artist-macro-realization-summary/1").put("source",checkNotNull(artistUsePin))
                            .put("knowledgeDigest",checkNotNull(artistKnowledgeDigest)).put("grammarPolicies",JSONArray(artistGrammarPolicies.toList()))
                            .put("observedMacroFrames",macroSpan).put("lastMeasuredThrough",artistThrough)
                            .put("completedForecasts",artistRealized).put("matchedForecasts",artistMatched)
                            .put("contradictedForecastsRequiringLocalReplan",artistReplanned).put("totalAxisDistance",artistDistance)
                            .put("independentMusicalQualityAccepted",false).put("causalUtilityEstablished",false))
                        if(macroReprise)record.put("macroRepriseSummary",JSONObject().put("policy",MACRO_REPRISE)
                            .put("learnedRepriseDecisions",repriseDecisions).put("exactCategorySelections",repriseMatches)
                            .put("totalSelectionAxisDistance",repriseDistance).put("rawAudioReused",false)
                            .put("independentMusicalQualityAccepted",false))
                        if(learnedRoute!=null)record.put("actualAudioSpecialistReceipts",executed)
                        originalRoleContexts?.let{record.put("actualOriginalRoleContext",JSONObject().put("policy",NexusOriginalInstrumentalForm.POLICY)
                            .put("allSectionsConditioned",true).put("deliveredWindows",ordinal).put("contextDigest",p.digest(JSONObject().put("contexts",it)))
                            .put("independentMusicalQualityAccepted",false))}
                        if(globalForm)record.put("actualWholeFormConditioning",JSONObject()
                            .put("policy",WHOLE_FORM).put("deliveredWindows",ordinal).put("appliedWindows",wholeFormWindows)
                            .put("usesFutureTarget",false).put("independentMusicalQualityAccepted",false))
                        if(harmonicContinuity)record.put("actualHarmonicContinuity",JSONObject()
                            .put("policy",NexusSoundHarmonicContinuity.POLICY).put("comparedWindows",harmonicRetakeCompared)
                            .put("selectedAlternativeWindows",harmonicRetakeSelected)
                            .put("selectedBaselineDistanceSum",harmonicBefore).put("selectedCandidateDistanceSum",harmonicAfter)
                            .put("comparisonChain",harmonicRetakeChain).put("independentMusicalQualityAccepted",false))
                        if(timbreRetake)record.put("actualTimbreRetake",JSONObject()
                            .put("policy",NexusSoundTimbreRetake.POLICY).put("comparedWindows",timbreRetakeCompared)
                            .put("selectedAlternativeWindows",timbreRetakeSelected).put("comparisonChain",timbreRetakeChain)
                            .put("claimsInstrumentIdentity",false).put("independentMusicalQualityAccepted",false))
                        if(harmonicVocabulary)record.put("actualHarmonicGoalConditioning",JSONObject()
                            .put("policy",HARMONIC_GOAL).put("deliveredWindows",harmonicWindows)
                            .put("observedRequestedAxes",harmonicObserved).put("matchedObservedAxes",harmonicMatches)
                            .put("nativeScoreContextExecuted",true).put("independentMusicalQualityAccepted",false))
                        if(timbreVocabulary)record.put("actualTimbreGoalConditioning",JSONObject().put("policy",TIMBRE_GOAL)
                            .put("nativeScoreContextExecuted",true).put("observedRequestedAxes",timbreObserved).put("matchedObservedAxes",timbreMatches)
                            .put("claimsInstrumentIdentity",false))
                        record.put("chain",p.hex(chain)).put("windows",ordinal)
                            .put("audioWork",key).put("waveSha256",p.hex(completeWave.digest()))
                        require(NexusPhoneBudget.spendable(dir)>=(if(oneCopy)0L else waveBytes)+NexusIntegratedResults.PUBLICATION_RESERVE){
                            "Keep the completed journal and free space for the retained WAV"
                        }
                        if(maximumWave!=NexusSoundWorkIdentity.DEFAULT_MAX_WAVE)record.put("maximumWaveBytes",maximumWave)
                        current()
                        approvedTask?.verifyNative(native,signal)
                        procedure?.finish(wave,record.getString("waveSha256"),frames,rate,channels)?.let{record.put("audioMethodologyExecution",it)}
                        checkSaved(record,waveBytes)
                        NexusAudioPublication.seal(c,pin,dir,wave,key,record,project,signal)
                        NexusSoundArrangementLookup.retain(c,basis,key,signal)
                        NexusIntegratedResults.retainSound(c,pin,wave,record,signal,project,::current)
                        // Retention may share this immutable inode. Never
                        // truncate it after publication.
                    }
                    }
                    if(sidecarAvailable&&macroFile.isFile)macroFile.delete()
                    NexusAudioPublication.releaseWorkAlias(wave)
                    if(barMemory)NexusSoundPulse.clear(dir)
                    log.setLength(0);log.fd.sync()
                    NexusAudioPublication.saved(c,pin,dir,key,project)
                }
            }
        }
    }
}
