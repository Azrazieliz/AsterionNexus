package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.system.Os
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

/** An exact finished WAV may have a Library hard link. The work path must
 * never be opened for synthesis again until its alias has been retired. */
internal object NexusAudioPublication {
    private val p=NexusCorpusProtocol
    private const val SCHEMA="nexus.audio-publication/1"
    private fun receipt(root:File,work:String):AtomicFile{
        require(root.canonicalFile==root&&root.isDirectory&&p.sha.matches(work)&&root.name==work)
        return AtomicFile(File(root,"audio-publication.signed"))
    }

    /** Rejoin the producer, project, operation and immutable work digest
     * before signing, recovering, adopting or retiring an alias. A matching
     * filename alone never authorizes switching from a take to an edit. */
    fun stage(c:Context,pin:NexusPrivateReviewSource.Binding,record:JSONObject,project:String?):File{
        val work=record.getString("audioWork")
        require(pin.kind=="integrated"&&p.sha.matches(work)&&p.sha.matches(record.getString("waveSha256"))&&
            record.getString("executable")==pin.sha&&record.getString("revision")==pin.revision&&
            record.optString("productionProject")==project.orEmpty())
        val (folder,name)=when(pin.profile){
            "E05"->{
                require(record.getString("schema")=="nexus.sound-arrangement/3"&&!record.has("nativeRetakeSources"))
                if(NexusSoundRetake.bound(record,pin.sha,pin.revision,project))"nexus-sound-retake" to "sound.wav"
                else "nexus-arrangement" to "stream.wav"
            }
            "E06"->{
                require(record.getString("schema")=="nexus.vocal-phrases/1"&&!record.has("nativeSoundRetake"))
                NexusVoiceRetake.bound(record,pin.sha,pin.revision,project)
                "nexus-voice-phrases" to "phrases.wav"
            }
            else->error("Unsupported native audio stage")
        }
        val dir=File(c.noBackupFilesDir.canonicalFile,"$folder/$work")
        require(dir.canonicalFile==dir&&dir.isDirectory)
        return File(dir,name).also{require(it.canonicalFile==it)}
    }

    fun beforeWriting(file:File){
        require(file.canonicalFile==file&&(!file.exists()||file.isFile&&Os.stat(file.path).st_nlink.toLong()==1L)){
            "This WAV still has an immutable retained alias. Reopen the exact publication instead of rewriting it."
        }
    }
    fun releaseWorkAlias(file:File){
        require(file.canonicalFile==file&&(!file.exists()||file.isFile&&file.delete())){
            "The WAV is retained. Its private working alias still needs recovery."
        }
    }

    fun seal(c:Context,pin:NexusPrivateReviewSource.Binding,dir:File,wave:File,work:String,record:JSONObject,
             project:String?,signal:CancellationSignal){
        require(wave.parentFile==dir&&wave==stage(c,pin,record,project)&&wave.isFile&&wave.length()>0&&record.getString("audioWork")==work&&
            p.sha.matches(record.getString("waveSha256")))
        signal.throwIfCanceled()
        if(pin.profile=="E06")NexusVoiceTimeline.open(c,record,signal::throwIfCanceled)
        NexusPhoneReview.save(receipt(dir,work),JSONObject().put("schema",SCHEMA).put("work",work)
            .put("bytes",wave.length()).put("result",record),NexusJournalWire.residentLimit(8))
    }

    fun saved(c:Context,pin:NexusPrivateReviewSource.Binding,dir:File,work:String,project:String?):NexusIntegratedResults.Saved{
        val row=checkNotNull(NexusPhoneReview.load(receipt(dir,work),Int.MAX_VALUE.toLong(),true))
        val record=row.getJSONObject("result")
        if(pin.profile=="E06")NexusVoiceTimeline.open(c,record)
        require(row.getString("schema")==SCHEMA&&row.getString("work")==work&&record.getString("audioWork")==work&&
            record.optString("productionProject")==project.orEmpty())
        require(stage(c,pin,record,project).parentFile==dir)
        return NexusIntegratedResults.savedAudio(c,pin,record,row.getLong("bytes"),project)
    }

    fun recover(c:Context,pin:NexusPrivateReviewSource.Binding,dir:File,wave:File,work:String,
                project:String?,signal:CancellationSignal,recheck:()->Unit):Boolean=
        recoverWithin(c,pin,dir,wave,work,project,signal,recheck){_,_->}

    fun recoverWithin(c:Context,pin:NexusPrivateReviewSource.Binding,dir:File,wave:File,work:String,
                      project:String?,signal:CancellationSignal,recheck:()->Unit,
                      checkRequest:(JSONObject,Long)->Unit):Boolean{
        val sealed=NexusPhoneReview.load(receipt(dir,work),Int.MAX_VALUE.toLong(),true)?:return false
        val record=sealed.getJSONObject("result")
        val length=sealed.getLong("bytes")
        require(sealed.getString("schema")==SCHEMA&&sealed.getString("work")==work&&record.getString("audioWork")==work)
        require(wave==stage(c,pin,record,project)&&wave.parentFile==dir)
        recheck();signal.throwIfCanceled()
        if(pin.profile=="E06")NexusVoiceTimeline.open(c,record,signal::throwIfCanceled)
        checkRequest(record,length)
        val workComplete=wave.canonicalFile==wave&&wave.isFile&&wave.parentFile==dir&&wave.length()==length
        if(!NexusIntegratedResults.recoverAudioCapture(c,pin,record,length,workComplete,signal,project,recheck)){
            if(!workComplete)return false
            if(pin.profile=="E05")NexusIntegratedResults.retainSound(c,pin,wave,record,signal,project,recheck)
            else NexusIntegratedResults.retainPhrases(c,pin,wave,record,signal,project,recheck)
        }
        releaseWorkAlias(wave)
        return true
    }
}
