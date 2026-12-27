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
    private val p=NexusCorpusProtocol
    fun project(frame:Long,sourceRate:Int,targetRate:Int):Long{
        require(frame>=0&&sourceRate>0&&targetRate>0)
        return Math.addExact(Math.multiplyExact(frame,targetRate.toLong()),sourceRate-1L)/sourceRate
    }
    data class Clock(val ends:LongArray,val rate:Int,val evidence:JSONObject){
        init{require(ends.isNotEmpty()&&ends.first()>0&&ends.asList().zipWithNext().all{it.first<it.second})}
        val frames get()=ends.last()
        val micros:Long get()=Math.addExact(Math.multiplyExact(frames,1_000_000L),rate/2L)/rate
        fun wire()=JSONObject().put("policy",POLICY).put("sampleRate",rate).put("ends",JSONArray(ends.toList())).put("vocal",evidence)
    }
    data class Performance(val saved:NexusIntegratedResults.Saved,val sound:E04Sound,val clock:Clock,
                           val sections:JSONArray,val trajectory:JSONObject)
    fun produce(c:Context,voice:NexusPrivateReviewSource.Binding,lyrics:String,artist:JSONObject?,owned:Boolean,
                seed:String,project:String,targetRate:Int,signal:CancellationSignal,progress:(String)->Unit):Performance{
        require(voice.profile=="E06"&&voice.kind=="integrated"&&lyrics.isNotBlank())
        fun current(){signal.throwIfCanceled();require(NexusControlAssetWork.general(c,"E06")==voice){"The selected Voice edition changed."}}
        current()
        val selection=JSONObject().put("policy",POLICY).put("voice",voice.sha).put("revision",voice.revision)
            .put("lyricsDigest",p.digest(lyrics)).put("seed",p.digest(seed)).put("project",project)
            .put("artist",artist?.optString("sha256")?:JSONObject.NULL).put("ownedArtist",owned)
        val work=p.digest(selection)
        val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-original-song/$work");require(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdirs()))
        val file=AtomicFile(File(dir,"singing.signed"))
        val retained=NexusPhoneReview.load(file,Int.MAX_VALUE.toLong(),true)
        val composition=if(retained!=null){
            require(p.same(retained.getJSONObject("selection"),selection));p.canonical(retained.getJSONObject("composition"))
        }else{
            val proposed=NexusOriginalSingingPlan.compose(c,voice,lyrics,signal,progress)
            NexusOriginalSingingPlan.read(proposed,lyrics,voice.sha,voice.revision)
            current()
            val wire=JSONObject().put("selection",selection).put("composition",JSONObject(proposed))
            val extent=p.utf8(wire.toString()).size
            require(NexusJournalWire.admitLocal(extent.toLong(),3))
            NexusPhoneReview.save(file,wire,Math.addExact(Math.multiplyExact(extent,2),4096))
            proposed
        }
        val plan=NexusOriginalSingingPlan.read(composition,lyrics,voice.sha,voice.revision)
        val saved=NexusVoicePhrases.produce(c,voice,lyrics,seed,0,artist,false,signal,project=project,
            literalText=true,singingPlan=composition,ownedArtist=owned,progress=progress)
        current()
        val sound=E04Sound.approve(c,saved,signal,project)
        val wave=sound.source(c,signal,project)
        val receipt=File(wave.parentFile,"receipt.json")
        require(receipt.canonicalFile==receipt&&receipt.isFile&&NexusJournalWire.admitLocal(receipt.length()))
        val native=JSONObject(receipt.readText()).getJSONObject("nativeResult")
        require(native.getString("originalSingingPlanDigest")==plan.digest&&native.getString("waveSha256")==saved.sha&&
            native.getString("revision")==voice.revision&&native.getInt("sampleRate")==sound.rate&&native.getLong("frames")==sound.samples.toLong())
        val timeline=NexusVoiceTimeline.open(c,native,signal::throwIfCanceled)
        require(timeline.size==plan.rows.size)
        val originalEnds=ArrayList<Long>();var cursor=0L
        for(i in 0 until timeline.size){
            signal.throwIfCanceled()
            val row=timeline.row(i)
            val notes=plan.rows[i].getJSONArray("notes")
            val frames=(0 until notes.length()).fold(0L){n,j->Math.addExact(n,notes.getJSONObject(j).getLong("samples"))}
            val start=row.getLong("startFrame")
            require(p.same(row.getJSONObject("originalSingingPlan"),plan.evidence[i])&&
                row.getJSONObject("timeline").getLong("end")==frames&&start==Math.addExact(cursor,plan.pause(i,0)))
            if(i>0&&plan.phraseBoundary[i])originalEnds+=cursor
            cursor=Math.addExact(start,frames)
        }
        originalEnds+=cursor
        require(cursor==sound.samples.toLong())
        // Rational sample projection. No accumulating rounded per-phrase
        // durations; collapsed sub-sample boundaries are merged.
        val ends=originalEnds.map{NexusOriginalSongClock.project(it,sound.rate,targetRate)}.distinct().toLongArray()
        val evidence=JSONObject().put("source",sound.json()).put("sourcePlanDigest",plan.digest)
            .put("timeline",native.getJSONObject("phraseTimeline")).put("sourcePhraseEnds",JSONArray(originalEnds))
            .put("sourceFrames",cursor).put("claimsMusicalQuality",false)
        val clock=Clock(ends,targetRate,evidence)
        require(NexusSampleClock.elapsedEnds(targetRate,1,clock.micros).last()==clock.frames)
        val observations=AtomicFile(File(dir,"activity-"+p.digest(clock.wire())+".signed"))
        NexusPhoneReview.load(observations,Int.MAX_VALUE.toLong(),true)?.let{cached->
            require(p.same(cached.getJSONObject("clock"),clock.wire())&&cached.getString("waveSha256")==saved.sha)
            current()
            return Performance(saved,sound,clock,cached.getJSONArray("sections"),cached.getJSONObject("trajectory"))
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
        return Performance(saved,sound,clock,sections,measured)
    }
}
