package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

/** The one-button Trainer discovers already approved source lessons in the
 * actual registered Library incrementally. It never trusts a key contained
 * in a newly discovered document: use the previously owner-pinned signer.
 * No filenames need to match and no user needs to build numerical JSON. */
internal object NexusVoiceLibraryLessons {
    private val p=NexusCorpusProtocol
    private const val PREF="nexus-e06-approved-library-lessons/1"
    private const val PAGE=12
    data class Discovery(val selected:NexusAudioStudySelection.Saved?,val more:Boolean)
    private fun prefs(c:Context)=c.getSharedPreferences(PREF,Context.MODE_PRIVATE)
    private fun prefix(account:String,owner:String)= "$account:$owner:"
    private fun file(c:Context,account:String,owner:String):AtomicFile{
        val key=p.digest(prefix(account,owner));val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-e06-library-lessons")
        require(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdirs()||dir.isDirectory))
        return AtomicFile(File(dir,"$key.json"))
    }
    private fun read(c:Context,account:String,owner:String):NexusAudioStudySelection.Saved?{
        val f=file(c,account,owner);if(!f.baseFile.exists()&&!File(f.baseFile.path+".bak").exists())return null
        return NexusAudioStudySelection.decode(f.openRead().use{it.readNBytes(65537)},"E06").also{require(it.owner==owner)}
    }
    private fun save(c:Context,account:String,saved:NexusAudioStudySelection.Saved,signal:CancellationSignal){
        val f=file(c,account,saved.owner);val out=f.startWrite()
        try{out.write(saved.bytes());out.fd.sync();signal.throwIfCanceled();f.finishWrite(out)}catch(e:Exception){f.failWrite(out);throw e}
    }
    internal fun candidate(raw:ByteArray,owner:String,now:Long):NexusVoiceApproval?{
        if(raw.size !in 1..NexusVoiceApproval.MAX_BYTES)return null
        // Unrelated documents are never accepted as lessons or retained.
        if(!raw.toString(Charsets.UTF_8).contains("\"schema\":\"nexus.initial-voice-approval/1\""))return null
        return runCatching{NexusVoiceApproval.read(raw,owner,now)}.getOrNull()
    }
    /** Explicit former audio review supplies only an independently pinned
     * owner identity, not permission to learn another recording. A new E06
     * sheet still needs the exact E06 source and performer grants. A missing
     * owner does not stop acoustic learning; it cannot invent authorization. */
    fun discover(c:Context,account:String,reviewed:NexusAudioStudySelection.Saved?,signal:CancellationSignal,current:()->Unit):Discovery{
        val priorAudio=if(reviewed==null)try{NexusAudioStudySelection.load(c,"E05",signal)}
            catch(e:OperationCanceledException){throw e}catch(_:Exception){null}else null
        val owner=reviewed?.owner?:priorAudio?.owner?:return Discovery(null,false)
        val alreadyReviewed=reviewed?.sheetSha
        val key=prefix(account,owner);val db=prefs(c);current()
        read(c,account,owner)?.let{saved->
            val complete=db.getBoolean(key+"complete:"+saved.sheetSha,false)
            if(!complete){
                val available=try{NexusVoiceForeground.reopenReview(c,saved,signal);true}
                    catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();false}
                return Discovery(if(available)saved else null,false)
            }
            // Do not discard an unqualified full learned checkpoint by
            // replacing its training pointer with another genesis course.
            val acquired=NexusIntegratedExecutables.acquisition(c,"E06")
            if(acquired!=null&&acquired.optString("job")==saved.job&&
                !NexusIntegratedExecutables.isCurrentCheckpoint(c,"E06",acquired.getString("checkpointSha256")))return Discovery(null,false)
        }
        // If a previous explicit full study is still waiting for its own
        // production comparison, retain it rather than superseding it.
        val existing=NexusIntegratedExecutables.acquisition(c,"E06")
        if(existing!=null&&!NexusIntegratedExecutables.isCurrentCheckpoint(c,"E06",existing.getString("checkpointSha256")))return Discovery(null,false)
        val registry=NexusRegistry(c);val after=db.getLong(key+"cursor",0L)
        val rows=registry.voiceStudyDocuments(account,after,PAGE)
        fun inspect(item:NexusRegistry.Item){
            current();signal.throwIfCanceled()
            val deferred=key+"deferred:"+item.locationId
            if(item.sha256==alreadyReviewed||db.getBoolean(key+"complete:"+item.sha256,false)){
                db.edit().remove(deferred).commit();return
            }
            val uri=NexusVoiceLibrarySource.uri(c,item)
            val raw=if(uri==null)null else try{NexusVoiceLibrarySource.read(c,uri,NexusVoiceApproval.MAX_BYTES,signal)}
                catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();null}
            if(raw==null){check(db.edit().putString(deferred,item.sha256).commit());return}
            val permit=candidate(raw,owner,System.currentTimeMillis())
            val editor=db.edit().remove(deferred)
            if(permit!=null){
                require(permit.sheetSha==item.sha256)
                editor.putString(key+"pending:"+item.sha256,JSONObject().put("location",item.locationId)
                    .put("speech",permit.speech).put("singing",permit.singing).put("expires",permit.end)
                    .put("maximumWave",permit.topology.waveBytes).toString())
            }
            check(editor.commit())
        }
        for(item in rows){inspect(item);check(db.edit().putLong(key+"cursor",item.locationId).commit())}
        // Retry only exact deferred references, with a rotating cursor so one
        // unavailable original cannot starve the rest of the approved bank.
        val deferredPrefix=key+"deferred:"
        val delayed=db.all.entries.filter{it.key.startsWith(deferredPrefix)}.sortedBy{it.key.removePrefix(deferredPrefix).toLong()}
        if(delayed.isNotEmpty()){
            val anchor=db.getLong(key+"deferredCursor",0L)
            val chosen=(delayed.filter{it.key.removePrefix(deferredPrefix).toLong()>anchor}+delayed.filter{it.key.removePrefix(deferredPrefix).toLong()<=anchor}).take(PAGE)
            for(entry in chosen){
                current();val location=entry.key.removePrefix(deferredPrefix).toLong()
                val item=registry.findLocation(location,entry.value as String)
                if(item==null)db.edit().remove(entry.key).commit()else inspect(item)
                check(db.edit().putLong(key+"deferredCursor",location).commit())
            }
        }
        for((name,value) in db.all.entries.filter{it.key.startsWith(key+"pending:")}.sortedBy{it.key}){
            current();signal.throwIfCanceled();val sha=name.removePrefix(key+"pending:")
            val source=JSONObject(value as String)
            if(source.getLong("expires")<=System.currentTimeMillis()||db.getBoolean(key+"complete:"+sha,false)||sha==alreadyReviewed){db.edit().remove(name).commit();continue}
            val sheet=registry.findLocation(source.getLong("location"),sha)?.let{NexusVoiceLibrarySource.uri(c,it)}?:continue
            val speech=NexusVoiceLibrarySource.find(c,source.getString("speech"),account,source.getInt("maximumWave"))?:continue
            val singing=NexusVoiceLibrarySource.find(c,source.getString("singing"),account,source.getInt("maximumWave"))?:continue
            val review=try{NexusVoiceForeground.inspect(c,sheet,owner,speech,singing,signal,sha)}
                catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();continue}
            val saved=NexusAudioStudySelection.voice(review);current();save(c,account,saved,signal)
            return Discovery(saved,false)
        }
        return Discovery(null,rows.size==PAGE)
    }
    fun completed(c:Context,account:String,saved:NexusAudioStudySelection.Saved){
        require(read(c,account,saved.owner)?.let{it.binding==saved.binding&&it.job==saved.job}==true)
        val key=prefix(account,saved.owner);check(prefs(c).edit().putBoolean(key+"complete:"+saved.sheetSha,true)
            .remove(key+"pending:"+saved.sheetSha).commit())
    }
}
