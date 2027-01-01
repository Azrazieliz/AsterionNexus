package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.math.sqrt

/** An original acquired E06 performed lyric clock, rather than a guessed
 * BPM or a duration typed into a separate backing track. No copied notes or
 * source recording enters this bridge: only this run's performed voice. */
internal object NexusOriginalSongClock {
    const val POLICY="asterion.original-song-performed-voice-clock/1"
    const val HARMONY="asterion.original-song-measured-harmonic-retake/1"
    private val p=NexusCorpusProtocol
    fun project(frame:Long,sourceRate:Int,targetRate:Int):Long{
        require(frame>=0&&sourceRate>0&&targetRate>0)
        return Math.addExact(Math.multiplyExact(frame,targetRate.toLong()),sourceRate-1L)/sourceRate
    }
    data class HarmonicNote(val start:Long,val end:Long,val center:Long,val pitchClass:Int,val digest:String){
        fun wire()=JSONObject().put("start",start).put("end",end).put("center",center).put("pitchClass",pitchClass).put("observationDigest",digest)
    }
    class HarmonicCourse(private val notes:List<HarmonicNote>,source:JSONObject){
        val sourceDigest=p.digest(JSONObject().put("policy",HARMONY).put("source",source).put("notes",JSONArray(notes.map{it.wire()})))
        fun witness(origin:Long,remaining:Int,window:Int):JSONObject?{
            val through=Math.addExact(origin,minOf(remaining,window).toLong())
            var lo=0;var hi=notes.size
            while(lo<hi){val mid=(lo+hi)/2;if(notes[mid].center<origin)lo=mid+1 else hi=mid}
            val selected=JSONArray()
            while(lo<notes.size&&notes[lo].center<through)selected.put(notes[lo++].wire())
            if(selected.length()==0)return null
            return JSONObject().put("policy",HARMONY).put("origin",origin).put("through",through).put("sourceDigest",sourceDigest)
                .put("notes",selected).apply{put("evidenceDigest",p.digest(this))}
        }
    }
    data class Clock(val ends:LongArray,val rate:Int,val evidence:JSONObject,val harmony:HarmonicCourse?=null){
        init{require(ends.isNotEmpty()&&ends.first()>0&&ends.asList().zipWithNext().all{it.first<it.second})}
        val frames get()=ends.last()
        val micros:Long get()=Math.addExact(Math.multiplyExact(frames,1_000_000L),rate/2L)/rate
        fun wire()=JSONObject().put("policy",POLICY).put("sampleRate",rate).put("ends",JSONArray(ends.toList())).put("vocal",evidence)
            .apply{harmony?.let{put("measuredHarmonyPolicy",HARMONY).put("measuredHarmonySourceDigest",it.sourceDigest)}}
    }
    class UnresolvedDelivery(val retained:NexusIntegratedResults.Saved,val evidence:JSONObject):IllegalStateException(
        "E_EVIDENCE: exact original singing retains silent authored notes after same-score corrective performance")
    data class Performance(val saved:NexusIntegratedResults.Saved,val sound:E04Sound,val clock:Clock,
                           val sections:JSONArray,val trajectory:JSONObject,val authoredSingerUse:JSONObject?=null,val authoredDuetUse:JSONObject?=null,val composition:String?=null)
    fun produce(c:Context,voice:NexusPrivateReviewSource.Binding,lyrics:String,artist:JSONObject?,owned:Boolean,
                seed:String,project:String,targetRate:Int,harmonic:Boolean,signal:CancellationSignal,authoredSinger:JSONObject?=null,correctOriginalPerformance:Boolean=false,authoredDuet:JSONObject?=null,originalInitiative:String?=null,sharedComposition:String?=null,privateComponent:Boolean=false,progress:(String)->Unit):Performance{
        require(voice.profile=="E06"&&voice.kind=="integrated"&&lyrics.isNotBlank())
        fun current(){signal.throwIfCanceled();require(NexusControlAssetWork.general(c,"E06")==voice){"The selected Voice edition changed."}}
        current()
        if(authoredDuet!=null){
            require(authoredSinger==null&&artist==null&&!owned&&p.uuid.matches(checkNotNull(originalInitiative))&&lyrics==authoredDuet.getString("lyrics")&&project==authoredDuet.getString("project"))
            val work=p.digest(JSONObject().put("policy",NexusOriginalDuet.SCORE).put("voice",voice.sha).put("revision",voice.revision).put("duet",p.digest(authoredDuet)).put("seed",p.digest(seed)).put("initiative",originalInitiative))
            val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-original-song/$work");require(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdirs()))
            val file=AtomicFile(File(dir,"duet-score.signed"));val old=NexusPhoneReview.load(file,Int.MAX_VALUE.toLong(),true)
            val composition=if(old==null){
                val proposed=NexusOriginalSingingPlan.composeDuet(c,voice,authoredDuet,signal,progress)
                val row=JSONObject().put("work",work).put("composition",JSONObject(proposed));val size=p.utf8(row.toString()).size
                require(NexusJournalWire.admitLocal(size.toLong(),3));current();NexusPhoneReview.save(file,row,Math.addExact(Math.multiplyExact(size,2),4096));proposed
            }else{require(old.getString("work")==work);p.canonical(old.getJSONObject("composition"))}
            val score=NexusOriginalDuet.score(authoredDuet,composition,voice)
            val voices=NexusOriginalDuet.voices(c,authoredDuet,signal)
            val performed=NexusVoiceDialogue.produce(c,voice,authoredDuet.getString("script"),voices,seed,0,1L shl 32,project,signal,
                originalInitiative=originalInitiative,originalDuet=authoredDuet,jointScore=composition,progress=progress)
            current()
            return analyze(c,voice,performed,score.plan,project,targetRate,harmonic,signal,dir,null,false,null,null,p.digest(lyrics),authoredDuet,::current)
        }
        val selection=JSONObject().put("policy",POLICY).put("voice",voice.sha).put("revision",voice.revision)
            .put("lyricsDigest",p.digest(lyrics)).put("seed",p.digest(seed)).put("project",project)
            .put("artist",artist?.optString("sha256")?:JSONObject.NULL).put("ownedArtist",owned)
        sharedComposition?.let{NexusOriginalSingingPlan.read(it,lyrics,voice.sha,voice.revision);selection.put("sharedComposition",p.digest(JSONObject(it)))}
        if(privateComponent)selection.put("privateAudioComponent",true)
        val work=p.digest(selection)
        val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-original-song/$work");require(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdirs()))
        val file=AtomicFile(File(dir,"singing.signed"))
        val retained=NexusPhoneReview.load(file,Int.MAX_VALUE.toLong(),true)
        val correctionEnabled=retained?.optString("deliveryCorrectionPolicy")==NexusSingingDeliverySelection.SCHEMA||retained==null&&correctOriginalPerformance
        val composition=if(retained!=null){
            require(p.same(retained.getJSONObject("selection"),selection));p.canonical(retained.getJSONObject("composition"))
        }else{
            val proposed=sharedComposition?:NexusOriginalSingingPlan.compose(c,voice,lyrics,signal,progress)
            NexusOriginalSingingPlan.read(proposed,lyrics,voice.sha,voice.revision)
            current()
            val wire=JSONObject().put("selection",selection).put("composition",JSONObject(proposed))
            if(correctionEnabled)wire.put("deliveryCorrectionPolicy",NexusSingingDeliverySelection.SCHEMA)
            val extent=p.utf8(wire.toString()).size
            require(NexusJournalWire.admitLocal(extent.toLong(),3))
            NexusPhoneReview.save(file,wire,Math.addExact(Math.multiplyExact(extent,2),4096))
            proposed
        }
        val plan=NexusOriginalSingingPlan.read(composition,lyrics,voice.sha,voice.revision)
        require(authoredSinger==null||artist==null&&!owned)
        var baselineSeed=seed
        val primary=NexusVoicePhrases.produce(c,voice,lyrics,baselineSeed,0,artist,false,signal,project=project,
            literalText=true,singingPlan=composition,ownedArtist=owned,privateComponent=privateComponent,progress=progress)
        var baseline=primary
        val lyricsSha=p.digest(lyrics)
        var baselineDelivery:NexusSingingDeliverySelection.Evidence?=null
        var deliveryRepair:JSONObject?=null
        if(correctionEnabled){
            val before=NexusSingingDeliveryReadback.observe(c,primary,plan,lyricsSha,signal)
            baselineDelivery=before
            if(before.needsRepair){
                val proof=AtomicFile(File(dir,"delivery-correction.signed"))
                val prior=NexusPhoneReview.load(proof,Int.MAX_VALUE.toLong(),true)
                val attempt=JSONObject().put("schema",NexusSingingDeliverySelection.SCHEMA).put("baseline",primary.sha)
                    .put("score",plan.digest).put("lyrics",lyricsSha).put("before",before.summary()).put("selected",false)
                val alternativeSeed=p.digest(seed+"/actual-original-song-retake/"+primary.sha+"/"+plan.digest)
                if(prior!=null){
                    require(prior.getString("schema")==NexusSingingDeliverySelection.SCHEMA&&prior.getString("baseline")==primary.sha&&
                        prior.getString("score")==plan.digest&&prior.getString("lyrics")==lyricsSha&&p.same(prior.getJSONObject("before"),before.summary()))
                }
                if(prior==null||prior.optBoolean("selected")){
                    try{
                        current()
                        // Reuse the exact already-authored score and words; only
                        // the ordinary native performance draw changes.
                        val candidate=NexusVoicePhrases.produce(c,voice,lyrics,alternativeSeed,0,artist,false,signal,project=project,
                            literalText=true,singingPlan=composition,ownedArtist=owned,privateComponent=privateComponent,progress=progress)
                        val after=NexusSingingDeliveryReadback.observe(c,candidate,plan,lyricsSha,signal)
                        val comparison=NexusSingingDeliverySelection.compare(before,after)
                        val selected=comparison.getBoolean("selected")
                        attempt.put("candidate",candidate.sha).put("comparison",comparison).put("selected",selected)
                        if(selected){baseline=candidate;baselineSeed=alternativeSeed;baselineDelivery=after}
                    }catch(e:android.os.OperationCanceledException){throw e}
                    catch(e:Exception){
                        signal.throwIfCanceled()
                        if(prior?.optBoolean("selected")==true||NexusResidentBudget.retryablePressure(e))throw e
                        attempt.put("failureType",e.javaClass.simpleName)
                    }
                    if(prior!=null)require(p.same(prior,attempt)){"Exact retained original vocal retake changed"}
                    else{
                        current()
                        val size=p.utf8(attempt.toString()).size
                        require(NexusJournalWire.admitLocal(size.toLong(),3))
                        NexusPhoneReview.save(proof,attempt,Math.addExact(Math.multiplyExact(size,2),4096))
                    }
                    deliveryRepair=attempt
                }else deliveryRepair=prior
            }
        }
        var saved=baseline;var singerUse:JSONObject?=null
        var pairedSinger:Pair<JSONObject,NexusIntegratedResults.Saved>?=null
        if(authoredSinger!=null){
            // Exactly the same independently authored lyrics and newly
            // acquired native score. The project voice changes only the
            // vocal mechanism; the original ensemble never reads its audio.
            try{
                val row=NexusOriginalArtistVoice.reopenSinger(c,project,authoredSinger,signal)
                val candidate=NexusVoicePhrases.produce(c,voice,lyrics,baselineSeed,0,row,false,signal,project=project,
                    literalText=true,singingPlan=composition,privateComponent=privateComponent,progress=progress)
                val observed=NexusOriginalArtistVoice.compareSinging(c,row,baseline,candidate,p.digest(lyrics),plan.digest,signal)
                singerUse=observed
                pairedSinger=row to candidate
                if(observed.getBoolean("selected")&&correctionEnabled){
                    val candidateDelivery=NexusSingingDeliveryReadback.observe(c,candidate,plan,lyricsSha,signal)
                    val comparison=NexusSingingDeliverySelection.compare(checkNotNull(baselineDelivery),candidateDelivery,requireGain=false)
                    observed.put("originalNotePreservation",comparison).put("selected",comparison.getBoolean("selected"))
                    if(comparison.getBoolean("selected")){
                        NexusOriginalArtistVoice.reopenSinger(c,project,authoredSinger,signal)
                        saved=candidate;baselineDelivery=candidateDelivery
                    }
                }else if(observed.getBoolean("selected")){
                    NexusOriginalArtistVoice.reopenSinger(c,project,authoredSinger,signal)
                    saved=candidate
                }
            }catch(e:android.os.OperationCanceledException){throw e}catch(e:Exception){
                if(NexusResidentBudget.retryablePressure(e))throw e
                signal.throwIfCanceled()
                singerUse=JSONObject().put("schema","nexus.authored-original-singer-use/1").put("baseline",baseline.sha)
                    .put("knowledge",authoredSinger.getString("sha256")).put("selected",false)
                    .put("comparisonUnavailable",e.javaClass.simpleName).put("identityEstablished",false).put("independentQualityAccepted",false)
            }
        }
        current()
        val paired=pairedSinger
        val decision=singerUse
        if(paired!=null&&decision!=null&&!decision.has("comparisonUnavailable")&&
            (!decision.optBoolean("selected")||saved==paired.second&&baselineDelivery?.silent!=null&&baselineDelivery?.silent==0||
                !correctionEnabled&&saved==paired.second)){
            try{NexusCreatorDownstreamFeedback.retainPairedOriginalVoice(c,paired.first,baseline,paired.second,decision,signal)}
            catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(e:Exception){signal.throwIfCanceled();decision.put("pairedEvidenceUnavailable",e.javaClass.simpleName)}
        }
        return analyze(c,voice,saved,plan,project,targetRate,harmonic,signal,dir,singerUse,correctionEnabled,baselineDelivery,deliveryRepair,lyricsSha,null,::current).copy(composition=composition)
    }
    private fun analyze(c:Context,voice:NexusPrivateReviewSource.Binding,saved:NexusIntegratedResults.Saved,plan:NexusOriginalSingingPlan.Plan,
                        project:String,targetRate:Int,harmonic:Boolean,signal:CancellationSignal,dir:File,singerUse:JSONObject?,correctionEnabled:Boolean,
                        baselineDelivery:NexusSingingDeliverySelection.Evidence?,deliveryRepair:JSONObject?,lyricsSha:String,duet:JSONObject?,current:()->Unit):Performance{
        val sound=E04Sound.approve(c,saved,signal,project)
        val wave=sound.source(c,signal,project)
        val receipt=File(wave.parentFile,"receipt.json")
        require(receipt.canonicalFile==receipt&&receipt.isFile&&NexusJournalWire.admitLocal(receipt.length()))
        val native=JSONObject(receipt.readText()).getJSONObject("nativeResult")
        require(native.getString("originalSingingPlanDigest")==plan.digest&&native.getString("waveSha256")==saved.sha&&
            native.getString("revision")==voice.revision&&native.getInt("sampleRate")==sound.rate&&native.getLong("frames")==sound.samples.toLong())
        val duetUse=duet?.let{NexusOriginalDuet.verified(native,it)}
        val timeline=if(duet==null)NexusVoiceTimeline.open(c,native,signal::throwIfCanceled)else{
            val work=native.getString("dialogueWork");val original=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-dialogue/$work")
            NexusVoiceTimeline.openDirectory(original,JSONObject().put("audioWork",work).put("chain",native.getString("chain")).put("phraseTimeline",native.getJSONObject("dialogueTimeline")),signal::throwIfCanceled)
        }
        require(timeline.size==plan.rows.size)
        val originalEnds=ArrayList<Long>();val performed=ArrayList<HarmonicNote>();var cursor=0L
        for(i in 0 until timeline.size){
            signal.throwIfCanceled()
            val row=timeline.row(i)
            val notes=plan.rows[i].getJSONArray("notes")
            val frames=(0 until notes.length()).fold(0L){n,j->Math.addExact(n,notes.getJSONObject(j).getLong("samples"))}
            val start=row.getLong("startFrame")
            require(p.same(row.getJSONObject("originalSingingPlan"),plan.evidence[i])&&
                row.getJSONObject("timeline").getLong("end")==frames&&start==Math.addExact(cursor,plan.pause(i,0)))
            if(harmonic){
                val segments=row.getJSONObject("timeline").getJSONArray("segments")
                val observed=row.optJSONArray("noteObservations")
                if(observed!=null&&observed.length()>0){
                    require(observed.length()==notes.length()&&segments.length()==notes.length())
                    val phraseDigest=p.digest(row)
                    for(j in 0 until observed.length()){
                        val actual=observed.getJSONObject(j);val note=notes.getJSONObject(j);val segment=segments.getJSONObject(j)
                        if(actual.optString("state")!="periodic"||actual.isNull("observedHz"))continue
                        val hz=actual.getDouble("observedHz");val target=note.getDouble("frequency_hz")
                        if(!hz.isFinite()||hz<=0.0||actual.getDouble("targetHz")!=target)continue
                        val semitones=12.0*kotlin.math.log2(hz/440.0);val nearest=kotlin.math.round(semitones)
                        // A genuinely periodic but microtonal or uncertain
                        // center does not justify a tempered consonance prior.
                        if(kotlin.math.abs(semitones-nearest)>0.35)continue
                        val a=segment.getLong("start");val z=segment.getLong("end")
                        val x=actual.getLong("start");val n=actual.getLong("frames")
                        require(a>=0&&z>a&&z<=frames&&x>=a&&n>0&&Math.addExact(x,n)<=z)
                        val first=NexusOriginalSongClock.project(Math.addExact(start,a),sound.rate,targetRate)
                        val last=NexusOriginalSongClock.project(Math.addExact(start,z),sound.rate,targetRate)
                        val center=NexusOriginalSongClock.project(Math.addExact(start,Math.addExact(x,n/2)),sound.rate,targetRate)
                        if(center !in first until last)continue
                        val pitch=Math.floorMod(nearest.toInt(),12)
                        val proof=p.digest(JSONObject().put("phraseReceipt",phraseDigest).put("plan",plan.digest)
                            .put("segment",segment).put("actual",actual))
                        performed+=HarmonicNote(first,last,center,pitch,proof)
                    }
                }
            }
            if(i>0&&plan.phraseBoundary[i])originalEnds+=cursor
            cursor=Math.addExact(start,frames)
        }
        originalEnds+=cursor
        require(cursor==sound.samples.toLong())
        // Rational sample projection. No accumulating rounded per-phrase
        // durations; collapsed sub-sample boundaries are merged.
        val ends=originalEnds.map{NexusOriginalSongClock.project(it,sound.rate,targetRate)}.distinct().toLongArray()
        val evidence=JSONObject().put("source",sound.json()).put("sourcePlanDigest",plan.digest)
            .put("timeline",native.getJSONObject(if(duet==null)"phraseTimeline"else "dialogueTimeline")).put("sourcePhraseEnds",JSONArray(originalEnds))
            .put("sourceFrames",cursor).put("claimsMusicalQuality",false)
        duetUse?.let{evidence.put("originalDuetQualification",it)}
        if(correctionEnabled){
            val measured=checkNotNull(baselineDelivery)
            val delivery=JSONObject().put("schema",NexusSingingDeliverySelection.SCHEMA).put("selectedSha256",saved.sha)
                .put("score",plan.digest).put("lyrics",lyricsSha).put("actualDelivery",measured.summary())
                .put("independentQualityAccepted",false)
            deliveryRepair?.let{delivery.put("sameScoreRetake",it)}
            evidence.put("originalDeliveryCorrection",delivery)
            // Backing music must not hide an entirely absent authored vocal note.
            // Keep the genuine best private take, never label it a complete song.
            if(measured.silent>0)throw UnresolvedDelivery(saved,delivery)
        }
        // Merge contiguous measured same-class phone segments belonging to a
        // sustained pitch. The central observed anchor stays an actual witness.
        val sustained=ArrayList<HarmonicNote>()
        for(note in performed){
            val old=sustained.lastOrNull()
            if(old!=null&&old.end==note.start&&old.pitchClass==note.pitchClass){
                val center=if(note.end-note.center>=old.center-old.start)note.center else old.center
                sustained[sustained.lastIndex]=old.copy(end=note.end,center=center,digest=p.digest(old.digest+note.digest))
            }else{sustained+=note}
        }
        val clock=Clock(ends,targetRate,evidence,if(harmonic&&sustained.isNotEmpty())HarmonicCourse(sustained,evidence)else null)
        require(NexusSampleClock.elapsedEnds(targetRate,1,clock.micros).last()==clock.frames)
        val observations=AtomicFile(File(dir,"activity-"+p.digest(clock.wire())+".signed"))
        NexusPhoneReview.load(observations,Int.MAX_VALUE.toLong(),true)?.let{cached->
            require(p.same(cached.getJSONObject("clock"),clock.wire())&&cached.getString("waveSha256")==saved.sha)
            current()
            return Performance(saved,sound,clock,cached.getJSONArray("sections"),cached.getJSONObject("trajectory"),singerUse,duetUse)
        }
        // The ordinary section companion and macro contexts need coarse
        // measured vocal activity aligned to the actual generated phrases.
        val trajectory=NexusEnsembleMacroTrajectory.Observer(sound.rate)
        val sections=JSONArray()
        val sourceEnds=originalEnds.groupBy{NexusOriginalSongClock.project(it,sound.rate,targetRate)}.values.map{it.last()}
        var first=0L;var outFirst=0L
        RandomAccessFile(wave,"r").use{pcm->
            pcm.seek(44L)
            val stride=3*sound.channels;val step=maxOf(1,sound.rate/50)
            val bytes=ByteArray(Math.multiplyExact(step,stride))
            for((i,end)in sourceEnds.withIndex()){
                val sha=MessageDigest.getInstance("SHA-256")
                var at=first;var total=0.0;var early=0.0;var late=0.0;var earlyN=0L;var lateN=0L
                val middle=first+(end-first)/2
                while(at<end){
                    signal.throwIfCanceled()
                    val n=minOf(step.toLong(),end-at).toInt();pcm.readFully(bytes,0,n*stride);sha.update(bytes,0,n*stride)
                    var cell=0.0
                    for(t in 0 until n){
                        var power=0.0
                        for(ch in 0 until sound.channels){
                            val k=t*stride+3*ch;val code=(bytes[k].toInt() and 255) or ((bytes[k+1].toInt() and 255) shl 8) or (bytes[k+2].toInt() shl 16)
                            val v=code/8388608.0;power+=v*v
                        }
                        power/=sound.channels;cell+=power
                        if(at+t<middle){early+=power;earlyN++}else{late+=power;lateN++}
                    }
                    at+=n;total+=cell;trajectory.cell(at,n,sqrt(cell/n))
                }
                val a=if(earlyN>0)sqrt(early/earlyN)else 0.0;val z=if(lateN>0)sqrt(late/lateN)else 0.0
                val outEnd=ends[i]
                sections.put(JSONObject().put("section",i).put("start",outFirst).put("end",outEnd)
                    .put("sourceStart",first).put("sourceEnd",end).put("pcmSha256",p.hex(sha.digest()))
                    .put("rms",sqrt(total/(end-first))).put("relativeDynamics",if(a+z>1e-10)(z-a)/(z+a)else 0.0))
                first=end;outFirst=outEnd
            }
        }
        require(first==cursor&&outFirst==clock.frames)
        val measured=trajectory.complete(cursor)
        val retainedActivity=JSONObject().put("clock",clock.wire()).put("waveSha256",saved.sha)
            .put("sections",sections).put("trajectory",measured)
        val extent=p.utf8(retainedActivity.toString()).size
        require(NexusJournalWire.admitLocal(extent.toLong(),3))
        current()
        NexusPhoneReview.save(observations,retainedActivity,Math.addExact(Math.multiplyExact(extent,2),4096))
        return Performance(saved,sound,clock,sections,measured,singerUse,duetUse)
    }
    fun verifyHarmony(row:JSONObject,witness:JSONObject,position:Long,frames:Int,sha:String):Boolean{
        require(row.getString("policy")==HARMONY&&row.getString("sourceDigest")==witness.getString("sourceDigest")&&
            row.getString("evidenceDigest")==witness.getString("evidenceDigest")&&row.getLong("observedThrough")==position&&
            row.getString("pcmSha256")==sha&&p.sha.matches(sha)&&row.getBoolean("sameLearnedContextAndClock")&&
            row.getBoolean("comparedQuantizedInterior")&&!row.getBoolean("rawAudioReused")&&!row.getBoolean("independentMusicalQualityAccepted"))
        val offset=row.getLong("deliveryOffset");val n=row.getLong("comparedFrames")
        require(offset>=0&&n>0&&Math.addExact(offset,n)<=frames)
        val a=row.getDouble("baselineTension");val z=row.getDouble("candidateTension");val level=row.getDouble("relativeLevelChange")
        val focus=row.getDouble("concentrationChange");val rhythm=row.getDouble("relativeEnvelopeChange")
        val ac=row.getDouble("baselineHarmonicCoverage");val zc=row.getDouble("candidateHarmonicCoverage")
        require(a in 0.0..1.000000001&&z in 0.0..1.000000001&&level.isFinite()&&level>=0&&focus in 0.0..1.000000001&&rhythm in 0.0..1.000000001&&
            ac in 0.5..1.0&&zc in 0.5..1.0&&row.getInt("supportedBaselineNotes")>0&&row.getInt("supportedCandidateNotes")>0)
        require(row.isNull("ownBaselineDistance")==row.isNull("ownCandidateDistance"))
        val ownImproved=if(row.isNull("ownBaselineDistance"))false else {
            val x=row.getDouble("ownBaselineDistance");val y=row.getDouble("ownCandidateDistance")
            require(x in 0.0..1.000000001&&y in 0.0..1.000000001&&row.getBoolean("ownContinuityNonregressive")== (y<=x+1e-8))
            x>0.30&&x-y>0.08
        }
        val chosen=((a>0.25&&a-z>0.08)||ownImproved)&&row.getBoolean("sameNoteSupport")&&row.getBoolean("everyNoteNonregressive")&&
            row.getBoolean("ownContinuityNonregressive")&&level<=0.20&&focus<=0.12&&rhythm<=0.18&&zc+1e-9>=ac&&row.getBoolean("focusGoalNonregressive")
        require(row.getBoolean("selectedAlternative")==chosen)
        return chosen
    }

}
