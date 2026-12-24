package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

/** One explicit foreground-reviewed selection per audio tool. A shortcut
 * remembers exact identities only; current signed rights and current device
 * read access are required before a file can be used again. */
internal object NexusAudioStudySelection {
    private const val SCHEMA="nexus.audio-reviewed-selection/1"
    private const val MAX=64*1024
    private val P=NexusCorpusProtocol
    private val io=Any()

    class Saved internal constructor(val profile:String,val job:String,val binding:String,val maximum:Long,
                                    val owner:String,val sheetSha:String,val scopeSha:String,references:List<String>,
                                    val voiceParent:NexusVoiceIntake.Parent?=null){
        val references:List<String> = java.util.Collections.unmodifiableList(references.toList())
        init {
            val count=when(profile){"E05"->7;"E06"->3;else->error("Unsupported audio study")}
            require(this.references.size==count&&this.references.distinct().size==count&&
                this.references.all{it.startsWith("content://")&&it.length<=8192&&it.none(Char::isISOControl)}&&
                P.uuid.matches(job)&&listOf(binding,owner,sheetSha,scopeSha).all(P.sha::matches))
            require(profile=="E06"||voiceParent==null)
            NexusCreatorSpans.range(maximum)
        }
        fun continuation()=JSONObject().put("schema",NexusRetainedTrainingIntake.SCHEMA)
            .put("profile",profile).put("job",job).put("binding",binding).put("maximum",maximum)
            .put("context",owner).put("references",JSONArray(references))
            .apply{voiceParent?.let{put("acousticParent",it.wire())}}
        fun requireSheet(sheet:String,scope:String){
            require(sheet==sheetSha&&scope==scopeSha){"The saved signed audio sheet or scope changed; review it explicitly."}
        }
        fun requireSame(current:Saved){
            require(bytes().contentEquals(current.bytes())){"The saved recordings no longer match their exact reviewed run."}
        }
        internal fun bytes()=P.utf8(P.canonical(JSONObject().put("schema",SCHEMA)
            .put("locator",continuation()).put("sheetSha256",sheetSha).put("scopeSha256",scopeSha)))
            .also{require(it.size<=MAX)}
    }

    private fun references(selected:List<Uri>)=selected.map(Uri::toString)
    fun sound(review:NexusSoundForeground.Review)=Saved("E05",review.pin.job,review.pin.binding,review.permission.maximumStorageBytes,
        review.owner,review.permission.sheetSha,review.permission.scopeSha,references(listOf(review.sheet)+review.recordings))
    fun voice(review:NexusVoiceForeground.Review)=Saved("E06",review.pin.job,review.pin.binding,review.approval.maximumStorageBytes,
        review.owner,review.approval.sheetSha,review.approval.scopeSha,references(listOf(review.sheet,review.speech,review.singing)),review.pin.parent)

    internal fun decode(raw:ByteArray,profile:String):Saved{
        require(raw.size in 1..MAX)
        val row=JSONObject(String(raw,Charsets.UTF_8))
        val locator=row.getJSONObject("locator")
        val refs=locator.getJSONArray("references")
        require(refs.length() in 3..7)
        return Saved(locator.getString("profile"),locator.getString("job"),locator.getString("binding"),
            locator.getLong("maximum"),locator.getString("context"),row.getString("sheetSha256"),
            row.getString("scopeSha256"),List(refs.length()){refs.getString(it)},locator.optJSONObject("acousticParent")?.let(NexusVoiceIntake.Parent::read))
            .also{require(it.profile==profile&&raw.contentEquals(it.bytes()))}
    }

    private fun file(c:Context,profile:String):AtomicFile{
        require(profile=="E05"||profile=="E06")
        val path=File(c.noBackupFilesDir.canonicalFile,"nexus-reviewed-audio-$profile.json")
        require(path.canonicalFile==path)
        return AtomicFile(path)
    }

    /** Storage failure must not discard a valid in-memory review. */
    fun keep(c:Context,saved:Saved,signal:CancellationSignal):Boolean=try{
        val raw=saved.bytes()
        synchronized(io){
            signal.throwIfCanceled()
            val target=file(c,saved.profile)
            val out=target.startWrite()
            try {out.write(raw);out.fd.sync();signal.throwIfCanceled();target.finishWrite(out)}
            catch(e:Exception){target.failWrite(out);throw e}
            require(target.openRead().use{it.readNBytes(MAX+1)}.contentEquals(raw))
        }
        true
    }catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
     catch(_:Exception){signal.throwIfCanceled();false}

    fun load(c:Context,profile:String,signal:CancellationSignal):Saved?{
        signal.throwIfCanceled()
        val raw=synchronized(io){
            val target=file(c,profile)
            val input=try{target.openRead()}catch(e:FileNotFoundException){if(target.baseFile.exists())throw e else return null}
            input.use{it.readNBytes(MAX+1)}
        }
        signal.throwIfCanceled()
        return decode(raw,profile)
    }
}
