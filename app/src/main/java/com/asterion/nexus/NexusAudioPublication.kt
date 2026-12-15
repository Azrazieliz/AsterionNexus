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

    fun seal(dir:File,wave:File,work:String,record:JSONObject,signal:CancellationSignal){
        require(wave.parentFile==dir&&wave.canonicalFile==wave&&wave.isFile&&wave.length()>0&&record.getString("audioWork")==work&&
            p.sha.matches(record.getString("waveSha256")))
        signal.throwIfCanceled()
        NexusPhoneReview.save(receipt(dir,work),JSONObject().put("schema",SCHEMA).put("work",work)
            .put("bytes",wave.length()).put("result",record))
    }

    fun saved(c:Context,pin:NexusPrivateReviewSource.Binding,dir:File,work:String,project:String?):NexusIntegratedResults.Saved{
        val row=checkNotNull(NexusPhoneReview.load(receipt(dir,work)))
        val record=row.getJSONObject("result")
        require(row.getString("schema")==SCHEMA&&row.getString("work")==work&&record.getString("audioWork")==work&&
            record.optString("productionProject")==project.orEmpty())
        return NexusIntegratedResults.savedAudio(c,pin,record,row.getLong("bytes"),project)
    }

    fun recover(c:Context,pin:NexusPrivateReviewSource.Binding,dir:File,wave:File,work:String,
                project:String?,signal:CancellationSignal,recheck:()->Unit):Boolean=
        recoverWithin(c,pin,dir,wave,work,project,signal,recheck){_,_->}

    fun recoverWithin(c:Context,pin:NexusPrivateReviewSource.Binding,dir:File,wave:File,work:String,
                      project:String?,signal:CancellationSignal,recheck:()->Unit,
                      checkRequest:(JSONObject,Long)->Unit):Boolean{
        val sealed=NexusPhoneReview.load(receipt(dir,work))?:return false
        val record=sealed.getJSONObject("result")
        val length=sealed.getLong("bytes")
        require(sealed.getString("schema")==SCHEMA&&sealed.getString("work")==work&&record.getString("audioWork")==work)
        require(record.optString("productionProject")==project.orEmpty())
        recheck();signal.throwIfCanceled()
        checkRequest(record,length)
        val workComplete=wave.canonicalFile==wave&&wave.isFile&&wave.parentFile==dir&&wave.length()==length
        if(!NexusIntegratedResults.recoverAudioCapture(c,pin,record,length,workComplete,signal,project)){
            if(!workComplete)return false
            if(pin.profile=="E05")NexusIntegratedResults.retainSound(c,pin,wave,record,signal,project)
            else NexusIntegratedResults.retainPhrases(c,pin,wave,record,signal,project)
        }
        releaseWorkAlias(wave)
        return true
    }
}
