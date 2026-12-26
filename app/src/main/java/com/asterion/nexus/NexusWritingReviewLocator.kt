package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

/** Reopen the last reviewed E07 group exactly. No stored source bytes, job
 * receipt, read permission, approval or evaluator authority lives here. */
internal object NexusWritingReviewLocator {
    private const val SCHEMA="nexus.writing-foreground-selection/1"
    private const val MAX=64*1024
    private val P=NexusCorpusProtocol
    private val io=Any()

    class Saved internal constructor(val job:String,val binding:String,val boundaries:String,
                                    val maximum:Long,references:List<String>,hashes:List<String>,
                                    val graph:NexusWritingGraphProfiles=NexusWritingGraphProfiles.LEGACY){
        val references:List<String> = java.util.Collections.unmodifiableList(references.toList())
        val hashes:List<String> = java.util.Collections.unmodifiableList(hashes.toList())
        init{
            require(P.uuid.matches(job)&&P.sha.matches(binding)&&
                this.references.size==NexusFirstWriting.Role.entries.size&&this.references.distinct().size==this.references.size&&
                this.references.all{it.startsWith("content://")&&it.length<=8192&&it.none(Char::isISOControl)}&&
                this.hashes.size==this.references.size&&this.hashes.distinct().size==this.hashes.size&&this.hashes.all(P.sha::matches))
            NexusWritingIntake.boundary(boundaries)
            require(NexusCreatorSpans.range(maximum)%(1L shl 20)==0L)
        }
        fun continuation()=JSONObject().put("schema",NexusCreatorWriting.CONTINUATION_SCHEMA).put("profile","E07")
            .put("job",job).put("binding",binding).put("maximum",maximum).put("boundaries",boundaries)
            .put("references",JSONArray(references)).apply{if(graph!=NexusWritingGraphProfiles.LEGACY)put("graphProfile",graph.id)}
        fun sameInputs(refs:List<String>,limits:String,storage:Long):Boolean=
            references==refs&&boundaries==limits&&maximum==storage
        fun requirePin(pin:NexusWritingIntake.Pin){
            require(pin.job==job&&pin.binding==binding&&pin.maximumStorageBytes==maximum&&pin.hashes==hashes&&pin.graph==graph){
                "The saved Writing scope or its original bytes changed; review the exact selection."
            }
        }
        internal fun bytes():ByteArray=P.utf8(P.canonical(JSONObject().put("schema",SCHEMA)
            .put("locator",continuation()).put("hashes",JSONArray(hashes)))).also{require(it.size<=MAX)}
    }

    internal fun decode(raw:ByteArray):Saved{
        require(raw.size in 1..MAX)
        val row=JSONObject(String(raw,Charsets.UTF_8))
        val locator=row.getJSONObject("locator")
        val sources=locator.getJSONArray("references")
        val digests=row.getJSONArray("hashes")
        require(sources.length()==NexusFirstWriting.Role.entries.size&&digests.length()==sources.length())
        return Saved(locator.getString("job"),locator.getString("binding"),locator.getString("boundaries"),
            locator.getLong("maximum"),List(sources.length()){sources.getString(it)},
            List(digests.length()){digests.getString(it)},NexusWritingGraphProfiles.frozen(locator)).also{
            // The exact canonical form rejects extra authority fields,
            // ambiguous locators and lossy decode after a corrupt write.
            require(raw.contentEquals(it.bytes()))
        }
    }

    private fun file(c:Context):AtomicFile {
        val root=c.noBackupFilesDir.canonicalFile
        val target=File(root,"nexus-last-reviewed-writing.json")
        require(target.canonicalFile==target)
        return AtomicFile(target)
    }
    fun save(c:Context,selection:NexusCreatorWriting.Selection,signal:CancellationSignal){
        val saved=Saved(selection.job,selection.binding,selection.boundaries,selection.maximumStorageBytes,
            selection.originals.map{it.toString()},selection.hashes,selection.pin.graph)
        val raw=saved.bytes()
        synchronized(io){
            signal.throwIfCanceled()
            val target=file(c)
            val sink=target.startWrite()
            try {sink.write(raw);sink.fd.sync();signal.throwIfCanceled();target.finishWrite(sink)}
            catch(failure:Exception){target.failWrite(sink);throw failure}
            require(target.openRead().use{it.readNBytes(MAX+1)}.contentEquals(raw)){"The Writing reopen shortcut could not be confirmed."}
        }
    }
    fun load(c:Context,signal:CancellationSignal):Saved?{
        signal.throwIfCanceled()
        val raw=synchronized(io){
            val target=file(c)
            val input=try{target.openRead()}catch(e:FileNotFoundException){if(target.baseFile.exists())throw e else return null}
            input.use{it.readNBytes(MAX+1)}
        }
        signal.throwIfCanceled()
        return decode(raw)
    }
    fun restore(c:Context,saved:Saved,signal:CancellationSignal):NexusCreatorWriting.Selection=
        NexusCreatorWriting.restore(c,saved.continuation(),signal).also{saved.requirePin(it.pin)}
}
