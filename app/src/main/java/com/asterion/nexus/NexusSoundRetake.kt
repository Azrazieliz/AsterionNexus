package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.SystemClock
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Sample-accurate replacement of one expressed score section. Keep the
 * original clock and all other samples; do not regenerate the form or imply
 * that a hard splice has been artistically blended. */
internal object NexusSoundRetake{
    const val POLICY="replace-one-keep-score-clock/1"
    private val p=NexusCorpusProtocol
    private val ids=NexusIntegratedExecutables
    /** A retake uses its own private WAV and signed-prefix journal. A
     * type flag alone must not grant access to that separate location. */
    internal fun bound(record:JSONObject,edition:String,revision:String,project:String?):Boolean{
        if(!record.has("nativeSoundRetake"))return false
        val origin=record.getJSONObject("nativeSoundRetake")
        require(project!=null&&record.optString("productionProject")==project&&
            !record.has("measuredProduction")&&record.getString("schema")=="nexus.sound-arrangement/3"&&
            record.getString("executable")==edition&&record.getString("revision")==revision&&
            origin.keys().asSequence().toSet()==setOf("base","replacement","targetSection","replacementSection","replacementPcm"))
        for(k in listOf("base","replacement","replacementPcm"))require(p.sha.matches(origin.getString(k)))
        p.integer(origin,"targetSection",1,record.getJSONArray("plan").length().toLong())
        p.integer(origin,"replacementSection",1,Int.MAX_VALUE.toLong())
        val inputs=p.copy(origin).apply{remove("replacementPcm")}
        val expected=p.digest(JSONObject().put("policy",POLICY).put("origin",inputs).put("project",project)
            .put("edition",edition).put("revision",revision))
        require(record.getString("audioWork")==expected){"The Sound edit no longer matches its authorized source pair."}
        return true
    }
    data class Take(val saved:NexusIntegratedResults.Saved,val wave:File,val sound:E04Sound,val record:JSONObject,val grid:LongArray)
    fun boundaries(rate:Int,bpm:Int,beats:Int,bars:Int,sections:Int,frames:Long):LongArray{
        require(rate>0&&bpm>0&&beats>0&&sections>0&&bars>0&&bars%sections==0)
        val steps=LongArray(sections+1){i->
            val ticks=Math.multiplyExact(Math.multiplyExact(bars.toLong()/sections*i,beats.toLong()),60L*rate)
            Math.addExact(ticks,bpm/2L)/bpm
        }
        require(steps.last()==frames)
        for(i in 1..sections)require(steps[i]>steps[i-1])
        return steps
    }
    private fun inspect(c:Context,saved:NexusIntegratedResults.Saved,signal:CancellationSignal):Take{
        require(saved.profile=="E05"&&saved.mime=="audio/wav"&&saved.project!=null)
        val (exact,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,saved))
        require(saved==exact)
        val audio=E04Sound.approve(c,saved,signal)
        val receipt=File(file.parentFile,"receipt.json")
        require(receipt.isFile&&receipt.canonicalFile==receipt&&receipt.length() in 1..minOf(8L shl 20,Runtime.getRuntime().maxMemory()/48))
        val root=JSONObject(receipt.readText())
        val row=root.getJSONObject("nativeResult")
        require(root.getString("id")==saved.id&&root.getString("project")==saved.project&&
            !row.has("measuredProduction")&&row.getString("waveSha256")==saved.sha)
        val sections=row.getJSONArray("plan").length()
        val grid=if(row.optString("clock")=="elapsed-sample/1")
            NexusSoundEstimate.durationEnds(audio.rate,sections,row.getLong("durationUsPerSection"))
                .also{require(it.last()==audio.samples.toLong())}
        else boundaries(audio.rate,row.getInt("bpm"),row.getInt("beats"),row.getInt("bars"),sections,audio.samples.toLong())
        return Take(saved,file,audio,row,grid)
    }
    private fun sameClock(a:Take,b:Take):Boolean {
        val elapsed=a.record.optString("clock")=="elapsed-sample/1"
        if(elapsed!=(b.record.optString("clock")=="elapsed-sample/1"))return false
        return if(elapsed)a.record.getLong("durationUsPerSection")==b.record.getLong("durationUsPerSection")
        else a.record.getInt("bpm")==b.record.getInt("bpm")&&a.record.getInt("beats")==b.record.getInt("beats")&&
            a.record.getInt("bars")/(a.grid.size-1)==b.record.getInt("bars")/(b.grid.size-1)
    }
    private fun matching(a:Take,b:Take)=a.saved.producer==b.saved.producer&&a.saved.project==b.saved.project&&
        a.saved.revision==b.saved.revision&&a.saved.namespace==b.saved.namespace&&a.sound.rate==b.sound.rate&&a.sound.channels==b.sound.channels&&
        sameClock(a,b)&&
        p.canonical(a.record.getJSONArray("rules"))==p.canonical(b.record.getJSONArray("rules"))
    private fun compatible(a:Take,b:Take,target:Int,source:Int)=matching(a,b)&&target in 0 until a.grid.lastIndex&&source in 0 until b.grid.lastIndex&&
        a.grid[target+1]-a.grid[target]==b.grid[source+1]-b.grid[source]
    internal fun open(c:Context,base:NexusIntegratedResults.Saved,donor:NexusIntegratedResults.Saved,signal:CancellationSignal):Pair<Take,Take>{
        val sameProject=inspect(c,base,signal) to inspect(c,donor,signal)
        require(matching(sameProject.first,sameProject.second)){"Choose recordings with the original edition, tempo, section length and Knowledge."}
        return sameProject
    }
    fun render(c:Context,a:Take,b:Take,target:Int,source:Int,signal:CancellationSignal,progress:(String)->Unit):NexusIntegratedResults.Saved=ids.learningLease(c,"E05"){
        val (base,donor)=open(c,a.saved,b.saved,signal)
        require(compatible(base,donor,target,source)){"The chosen sections do not have the same exact PCM length."}
        val pin=ids.retainedBinding(c,"E05",base.saved.producer)
        fun current(){signal.throwIfCanceled();NexusMeasuredProduction.current(c,pin,null)}
        current()
        val stride=3L*base.sound.channels
        val begin=44L+stride*base.grid[target];val end=44L+stride*base.grid[target+1]
        val incoming=44L+stride*donor.grid[source]
        val clock=NexusSoundRetakePcm(base.sound.samples,base.sound.rate,base.sound.channels)
        val extent=clock.extent
        val origin=JSONObject().put("base",base.saved.sha).put("replacement",donor.saved.sha)
            .put("targetSection",target+1).put("replacementSection",source+1)
        val work=p.digest(JSONObject().put("policy",POLICY).put("origin",origin).put("project",base.saved.project)
            .put("edition",pin.sha).put("revision",pin.revision))
        val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-sound-retake/"+work)
        require(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdirs()||dir.isDirectory))
        val wave=File(dir,"sound.wav")
        val prefix=AtomicFile(File(dir,"exact-prefix.signed").also{require(it.canonicalFile==it)})
        if(NexusAudioPublication.recoverWithin(c,pin,dir,wave,work,base.saved.project,signal,::current){record,length->
                require(NexusSoundRetake.bound(record,pin.sha,pin.revision,base.saved.project)&&
                    record.getInt("frames")==base.sound.samples)
                NexusSoundWaveContainer.requireSavedExtent(base.sound.samples.toLong(),base.sound.channels,length,record.opt("wavePadBytes"))
                val sources=p.copy(record.getJSONObject("nativeSoundRetake")).apply{remove("replacementPcm")}
                require(p.same(sources,origin))
            }){
            prefix.delete()
            progress("Recovered the exact saved Sound edit.")
            return@learningLease NexusAudioPublication.saved(c,pin,dir,work,base.saved.project)
        }
        NexusAudioPublication.beforeWriting(wave)
        val reserve=Math.addExact(p.utf8(base.record.toString()).size.toLong(),131072L+NexusIntegratedResults.PUBLICATION_RESERVE)
        val oneCopy=NexusPhoneBudget.samePrivateVolume(c)
        val floor=Math.addExact(reserve,if(oneCopy)0L else extent)
        val cursor=clock.cursor(NexusPhoneReview.load(prefix),work,base.saved.bytes,if(wave.isFile)wave.length()else 0L)
        val verifiedLength=cursor.bytes
        val buffer=ByteArray(65536)
        val previous=ByteArray(buffer.size)
        val retained=ByteArray(buffer.size)
        val hash=MessageDigest.getInstance("SHA-256")
        val delta=MessageDigest.getInstance("SHA-256")
        var changed=false
        RandomAccessFile(wave,"rw").use{out->
            // Retire only a private unlinked tail written after the signed cursor.
            current()
            NexusPhoneBudget.ready(c,signal)
            out.setLength(verifiedLength)
            require(NexusPhoneBudget.spendable(dir)>=Math.addExact(extent-verifiedLength,floor)){
                "Free space for the remaining WAV bytes. The private prefix remains available."
            }
            clock.start(out,cursor,::current)
            hash.update(clock.header)
            RandomAccessFile(base.wave,"r").use{left->
                RandomAccessFile(donor.wave,"r").use{right->
                    var position=44L;var committed=verifiedLength
                    var thermalAt=0L;var allowance=0L
                    fun commitPrefix(){
                        current()
                        out.fd.sync()
                        NexusPhoneReview.save(prefix,JSONObject().put("schema","nexus.sound-retake-prefix/1")
                            .put("work",work).put("extent",extent).put("bytes",position))
                        committed=position
                    }
                    fun space(n:Int){
                        if(allowance<n){
                            allowance=minOf(1L shl 20,NexusPhoneBudget.spendable(dir)-floor)
                            require(allowance>=n)
                        }
                        allowance-=n
                    }
                    fun copy(reader:RandomAccessFile,start:Long,length:Long,replacement:Boolean=false){
                        require(start>=0&&length>=0&&start<=reader.length()-length)
                        reader.seek(start)
                        if(replacement)left.seek(begin)
                        var remaining=length
                        while(remaining>0){
                            signal.throwIfCanceled()
                            val now=SystemClock.elapsedRealtime()
                            if(now>=thermalAt){current();NexusPhoneBudget.ready(c,signal);thermalAt=now+750;allowance=0}
                            val previousOutput=position<verifiedLength
                            val n=minOf(remaining,buffer.size.toLong(),
                                if(previousOutput)verifiedLength-position else Long.MAX_VALUE).toInt()
                            reader.readFully(buffer,0,n)
                            if(replacement){
                                left.readFully(previous,0,n)
                                if(!java.util.Arrays.equals(previous,0,n,buffer,0,n))changed=true
                                delta.update(buffer,0,n)
                            }
                            if(previousOutput){
                                out.readFully(retained,0,n)
                                require(java.util.Arrays.equals(retained,0,n,buffer,0,n)){
                                    "The private WAV prefix does not match the authorized originals."
                                }
                            }else{
                                space(n)
                                out.write(buffer,0,n)
                            }
                            hash.update(buffer,0,n);position+=n;remaining-=n
                            if(!previousOutput&&position-committed>=(4L shl 20))commitPrefix()
                        }
                    }
                    if(verifiedLength>0)progress("Rechecking the private Sound edit before resuming.")
                    copy(left,44L,begin-44L)
                    copy(right,incoming,end-begin,true)
                    copy(left,end,clock.pcmEnd-end)
                    require(position==clock.pcmEnd)
                    clock.finish(out,cursor,::space,::current)
                    if(clock.pad!=0)hash.update(0.toByte())
                    position=extent
                    if(committed<extent)commitPrefix()
                }
            }
        }
        if(!changed){
            prefix.delete()
            NexusAudioPublication.releaseWorkAlias(wave)
            error("The selected Sound section is unchanged.")
        }
        val record=p.copy(base.record).put("audioWork",work).put("waveSha256",p.hex(hash.digest()))
            .put("maximumWaveBytes",maxOf(1L shl 20,extent)).put("nativeSoundRetake",origin.put("replacementPcm",p.hex(delta.digest())))
        record.remove("wavePadBytes")
        if(clock.pad!=0)record.put("wavePadBytes",clock.pad)
        for(key in listOf("plan","choices")){
            val sections=JSONArray(record.getJSONArray(key).toString())
            sections.put(target,donor.record.getJSONArray(key).get(source))
            record.put(key,sections)
        }
        // These earlier optimizer/recurrence decisions are not evidence for the edit.
        for(k in listOf("alternatives","globalSearch","formSearch","sectionSource","streamPolicy","barPolicy","barDecisions","chain","windows"))record.remove(k)
        current()
        NexusAudioPublication.seal(c,pin,dir,wave,work,record,base.saved.project,signal)
        NexusIntegratedResults.retainSound(c,pin,wave,record,signal,base.saved.project)
        NexusAudioPublication.releaseWorkAlias(wave)
        prefix.delete()
        progress("New arrangement saved. Listen across both joins; this is an abrupt sample edit, not a blend.")
        NexusAudioPublication.saved(c,pin,dir,work,base.saved.project)
    }

    fun fits(base:Take,donor:Take,target:Int,source:Int)=compatible(base,donor,target,source)

    fun verify(c:Context,prior:NexusIntegratedResults.Saved,edited:NexusIntegratedResults.Saved,target:Int,signal:CancellationSignal){
        val (a,b)=open(c,prior,edited,signal)
        require(a.grid.contentEquals(b.grid)&&target in 0 until a.grid.lastIndex)
        val proof=b.record.getJSONObject("nativeSoundRetake")
        require(proof.getString("base")==prior.sha&&proof.getInt("targetSection")==target+1)
        val clock=NexusSoundRetakePcm(a.sound.samples,a.sound.rate,a.sound.channels)
        val stride=3L*a.sound.channels
        val start=44L+stride*a.grid[target];val end=44L+stride*a.grid[target+1]
        var thermalAt=0L
        RandomAccessFile(a.wave,"r").use{left->RandomAccessFile(b.wave,"r").use{right->
            clock.compare(left,right,a.record.opt("wavePadBytes"),b.record.opt("wavePadBytes"),start,end,
                proof.getString("replacementPcm")){
                signal.throwIfCanceled()
                val now=SystemClock.elapsedRealtime()
                if(now>=thermalAt){NexusPhoneBudget.ready(c,signal);thermalAt=now+750}
            }
        }}
    }
}
