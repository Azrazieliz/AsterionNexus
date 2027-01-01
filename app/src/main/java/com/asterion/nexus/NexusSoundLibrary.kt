package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.json.JSONObject
import java.io.File
import java.io.FilterInputStream
import java.io.RandomAccessFile

/** Deliver complete ordinary Sound and Voice results to the same Library the owner uses
 * for normal recordings. The immutable producer receipt stays available in
 * Results; publication verifies bytes and the real sample clock, not quality. */
internal object NexusSoundLibrary{
    private const val KIND="nexus-sound"
    data class Delivered(val item:NexusRegistry.Item,val cloudQueued:Boolean)
    private fun identity(saved:NexusIntegratedResults.Saved)=(if(saved.profile=="E06")"voice/1/" else "sound/1/")+saved.locator+"/"+saved.sha
    private val soundFile=Regex("output-[0-9]+[.](wav|flac)")
    internal fun audioMime(mime:String):String?=when(mime){
        "audio/wav","audio/x-wav"->"audio/wav"
        "audio/flac","audio/x-flac"->"audio/flac"
        else->null
    }
    internal data class Pending(val id:String,val sha:String,val file:String="output-0.wav",val profile:String="E05"){
        init{require(NexusCorpusProtocol.uuid.matches(id)&&NexusCorpusProtocol.sha.matches(sha)&&soundFile.matches(file)&&profile in setOf("E05","E06"))}
        fun wire()=JSONObject().put("schema","nexus.sound-library-pending/1").put("id",id).put("sha",sha).put("file",file).put("profile",profile)
        fun name()=(if(profile=="E06")"voice-" else "")+(if(file=="output-0.wav")"$id.json" else "$id-$file.json")
    }
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-sound-library-pending").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    private fun pendingFile(c:Context,value:Pending):AtomicFile{
        val f=File(root(c),value.name());require(f.canonicalFile==f)
        return AtomicFile(f)
    }
    internal fun pendingFromReceipt(row:JSONObject):Pending?{
        val profile=row.optString("profile")
        val expected=when(profile){"E05"->setOf("nexus.sound-arrangement/3");"E06"->setOf("nexus.vocal-phrases/1",NexusVoiceDialoguePlan.POLICY);else->return null}
        if(row.optString("schema")!="nexus.generated-content/1")return null
        val native=row.optJSONObject("nativeResult")?:return null
        if(native.optString("schema") !in expected||native.has("measuredProduction")||native.optBoolean("privateAudioComponent"))return null
        val files=row.getJSONArray("files");require(files.length()==1)
        val f=files.getJSONObject(0)
        require(f.getString("file")=="output-0.wav"&&f.getString("mime")=="audio/wav"&&f.getLong("bytes")>0&&
            native.getString("waveSha256")==f.getString("sha256")&&native.getString("revision")==row.getString("revision")&&
            native.getString("executable")==row.getString("executableSha256")&&native.optString("productionProject")==row.optString("project"))
        return Pending(row.getString("id"),f.getString("sha256"),profile=profile)
    }
    /** The general owned E05 producer can actually emit an independently
     * encoded master, alternate FLAC, and aligned instrument stems. Admit
     * only native artifact receipts matching the files already stream-verified
     * by retainChecked, never synthesize stems from the master. */
    internal fun pendingArtifactsFromReceipt(row:JSONObject):List<Pending>{
        val profile=row.optString("profile")
        if(profile !in setOf("E05","E06")||row.optString("schema")!="nexus.generated-content/1")return emptyList()
        val native=row.optJSONObject("nativeResult")?:return emptyList()
        if(native.has("measuredProduction")||native.optString("schema") in setOf("nexus.sound-arrangement/3","nexus.vocal-phrases/1",NexusVoiceDialoguePlan.POLICY))return emptyList()
        if(row.optJSONObject("retention")?.optString("schema")!="nexus.edition-output/1")return emptyList()
        val artifacts=native.optJSONArray("artifacts")?:return emptyList()
        val files=row.getJSONArray("files");require(files.length()==artifacts.length())
        return (0 until files.length()).mapNotNull{index->
            val actual=files.getJSONObject(index);val source=artifacts.getJSONObject(index)
            val mime=audioMime(actual.getString("mime"))?:return@mapNotNull null
            val file=actual.getString("file")
            val extension=if(mime=="audio/flac")"flac" else "wav"
            require(file=="output-$index.$extension"&&audioMime(source.getString("mime"))==mime&&
                actual.getLong("bytes")==source.getLong("size")&&actual.getLong("bytes")>0&&
                actual.getString("sha256")==source.getString("sha256"))
            Pending(row.getString("id"),actual.getString("sha256"),file,profile)
        }
    }
    private fun pendingAll(row:JSONObject)=pendingFromReceipt(row)?.let{listOf(it)}?:pendingArtifactsFromReceipt(row)
    /** The sealed receipt establishes eligibility. Write the small pending
     * delivery marker BEFORE moving that result into its visible directory;
     * interruption after the rename cannot lose the Library obligation. */
    @Synchronized fun markPending(c:Context,row:JSONObject){
        val initiative=row.optJSONObject("nativeResult")?.optString("originalInitiative").orEmpty()
        pendingAll(row).forEach{pending->
            // Native correction donors remain exact editable performances,
            // not automatically published duplicates. The actual original
            // coordinator selects its final measured result.
            if(initiative.isBlank()||NexusOriginalInitiative.audioSelected(c,initiative,pending.sha))remember(c,pending)
        }
    }
    private fun remember(c:Context,value:Pending){
        val journal=pendingFile(c,value)
        val stream=journal.startWrite()
        try{stream.write(NexusCorpusProtocol.utf8(value.wire().toString()));journal.finishWrite(stream)}
        catch(e:Exception){journal.failWrite(stream);throw e}
    }
    private fun read(c:Context,file:File):Pending{
        val base=File(root(c),file.name.removeSuffix(".bak"))
        require(base.canonicalFile==base)
        val value=AtomicFile(base).openRead().use{stream->
            val bytes=stream.readBytes();require(bytes.size in 1..4096);JSONObject(String(bytes,Charsets.UTF_8))
        }
        require(value.getString("schema")=="nexus.sound-library-pending/1")
        return Pending(value.getString("id"),value.getString("sha"),value.optString("file","output-0.wav"),value.optString("profile","E05"))
            .also{require(base.name==it.name())}
    }
    private fun committed(c:Context,p:Pending):NexusIntegratedResults.Saved{
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
            .appendPath(p.profile).appendPath(p.id).appendPath(p.file).build()
        return NexusIntegratedResults.resolve(c,uri).first.also{require(it.sha==p.sha)}
    }
    /** Startup checks only unresolved delivery markers, never enumerates the
     * owner Library or renders anything. The ordinary result recovery has
     * already restored sealed pending result directories. */
    fun recover(c:Context){
        for(f in root(c).listFiles().orEmpty().filter{it.name.endsWith(".json")||it.name.endsWith(".json.bak")}){
            runCatching{
                val p=read(c,f)
                enqueue(c,committed(c,p))
            }
        }
    }
    private fun original(c:Context,saved:NexusIntegratedResults.Saved):Pair<File,JSONObject>{
        require(saved.profile in setOf("E05","E06")&&audioMime(saved.mime)!=null&&soundFile.matches(saved.file))
        val (exact,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,saved))
        require(exact==saved)
        val receipt=File(file.parentFile,"receipt.json")
        require(receipt.isFile&&receipt.canonicalFile==receipt.absoluteFile&&NexusJournalWire.admitLocal(receipt.length()))
        val row=JSONObject(receipt.readText());val native=row.getJSONObject("nativeResult")
        require(pendingAll(row).any{it==Pending(saved.id,saved.sha,saved.file,saved.profile)}){"The selected file is not an ordinary retained audio artifact."}
        require(row.getString("executableSha256")==saved.producer&&row.getString("revision")==saved.revision&&
            row.optString("project")==saved.project.orEmpty())
        return file to native
    }
    /** True only for a separately retained actual native master/stem
     * artifact. The mixer can adapt that exact existing recording to its
     * PCM clock instead of treating it as an Arrangement receipt. */
    fun nativeArtifact(c:Context,saved:NexusIntegratedResults.Saved):Boolean=
        original(c,saved).second.optString("schema") !in setOf("nexus.sound-arrangement/3","nexus.vocal-phrases/1",NexusVoiceDialoguePlan.POLICY)

    @Synchronized fun publish(c:Context,saved:NexusIntegratedResults.Saved,signal:CancellationSignal):Delivered{
        val (file,native)=original(c,saved)
        signal.throwIfCanceled()
        NexusIntegratedResults.verify(file,saved,signal)
        val mime=checkNotNull(audioMime(saved.mime))
        if(native.optString("schema") in setOf("nexus.sound-arrangement/3","nexus.vocal-phrases/1",NexusVoiceDialoguePlan.POLICY)){
            val rate=native.getInt("sampleRate");val channels=native.getInt("channels");val frames=native.getLong("frames")
            require(frames in 1L..Int.MAX_VALUE.toLong())
            RandomAccessFile(file,"r").use{wave->
                NexusSoundWaveContainer.verify(wave,frames,channels,native.opt("wavePadBytes"),
                    NexusArrangement.header(frames.toInt(),rate,channels))
            }
        }else{
            // The producer has already returned and retained exact encoded
            // bytes; confirm that the actual media container has audio.
            // No generated stem is reconstructed or encoded by the app here.
            val media=android.media.MediaExtractor()
            try{
                media.setDataSource(file.path)
                require((0 until media.trackCount).any{i->
                    val f=media.getTrackFormat(i)
                    f.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/")==true&&
                        f.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE)>0&&f.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT)>0
                }){"Encoded native Sound artifact has no readable audio track."}
            }finally{media.release()}
        }
        signal.throwIfCanceled()
        val registry=NexusRegistry(c);val key=identity(saved)
        val existing=registry.findSourceIdentity(KIND,"device",key)
        val item=existing?:file.inputStream().use{stream->
            val checked=object:FilterInputStream(stream){
                override fun read():Int{signal.throwIfCanceled();return super.read()}
                override fun read(b:ByteArray,off:Int,len:Int):Int{signal.throwIfCanceled();return super.read(b,off,len)}
            }
            val name=if(saved.profile=="E06")"Voice-${saved.sha.take(12)}.wav"
                else if(native.optString("schema")=="nexus.sound-arrangement/3")"Sound-${saved.sha.take(12)}.wav"
                else NexusDerivativePolicy.name(saved.name,"native ${saved.sha.take(12)}",saved.file.substringAfterLast('.'))
            registry.ingest(checked,name,mime,KIND,"device",key,saved.bytes,saved.sha)
        }
        require(item.sha256==saved.sha&&item.length==saved.bytes&&item.mime==mime&&registry.retainedOutput(item))
        signal.throwIfCanceled()
        val queued=runCatching{NexusCloudPublication.enqueueIfConnected(c,item)}.getOrDefault(false)
        // The normal Library file is durable before retiring this obligation.
        pendingFile(c,Pending(saved.id,saved.sha,saved.file,saved.profile)).delete()
        return Delivered(item,queued)
    }
    @Synchronized fun enqueue(c:Context,saved:NexusIntegratedResults.Saved){
        val native=original(c,saved).second
        val initiative=native.optString("originalInitiative")
        if(native.optBoolean("privateAudioComponent")||initiative.isNotBlank()&&!NexusOriginalInitiative.audioSelected(c,initiative,saved.sha)){
            pendingFile(c,Pending(saved.id,saved.sha,saved.file,saved.profile)).delete()
            return
        }
        val registry=NexusRegistry(c)
        val existing=registry.findSourceIdentity(KIND,"device",identity(saved))
        if(existing!=null&&existing.sha256==saved.sha&&existing.length==saved.bytes&&existing.mime==audioMime(saved.mime)&&registry.retainedOutput(existing)){
            pendingFile(c,Pending(saved.id,saved.sha,saved.file,saved.profile)).delete()
            return
        }
        remember(c,Pending(saved.id,saved.sha,saved.file,saved.profile))
        schedule(c,saved)
    }
    private fun schedule(c:Context,saved:NexusIntegratedResults.Saved){
        require(saved.profile in setOf("E05","E06")&&audioMime(saved.mime)!=null)
        val work=OneTimeWorkRequestBuilder<NexusSoundLibraryWorker>().setInputData(
            workDataOf("id" to saved.id,"file" to saved.file,"sha" to saved.sha,"profile" to saved.profile))
            .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).setRequiresBatteryNotLow(true).build()).build()
        val prefix=if(saved.profile=="E06")"voice-library" else "sound-library"
        val unique=if(saved.file=="output-0.wav")"$prefix-${saved.id}"else "$prefix-${saved.id}-${saved.file}"
        WorkManager.getInstance(c).enqueueUniqueWork(unique,ExistingWorkPolicy.KEEP,work)
    }
}
class NexusSoundLibraryWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val id=inputData.getString("id")?:return Result.failure()
        val file=inputData.getString("file")?:return Result.failure()
        val sha=inputData.getString("sha")?:return Result.failure()
        val profile=inputData.getString("profile")?:"E05" // recover existing queued Sound workers
        return try{
            NexusSoundLibrary.Pending(id,sha,file,profile)
            val uri=Uri.Builder().scheme("content").authority(applicationContext.packageName+".generated-content")
                .appendPath(profile).appendPath(id).appendPath(file).build()
            val saved=NexusIntegratedResults.resolve(applicationContext,uri).first
            require(saved.sha==sha)
            NexusSoundLibrary.publish(applicationContext,saved,signal)
            Result.success()
        }catch(e:IllegalArgumentException){Result.failure()}
        catch(e:Exception){if(isStopped)Result.failure()else Result.retry()}
        catch(e:LinkageError){Result.failure()}
    }
}
