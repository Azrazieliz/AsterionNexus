package com.asterion.nexus

import android.os.CancellationSignal
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.OutputStream

/** Recovery intent for an already checked E04 output, not permission to
 * render, share, train or reopen under a different producer. The caller
 * holds the phone lease and must still rejoin the current route and pins. */
internal object NexusAnimationPublication{
    private const val SCHEMA="nexus.e04-publication/1"
    private val p=NexusCorpusProtocol
    data class Seal(val record:JSONObject,val extent:Long)

    private fun journal(base:File,key:String):AtomicFile{
        require(p.sha.matches(key)&&p.sha.matches(base.name))
        val work=NexusAnimationTakes.directory(base,"work")
        val file=File(work,"$key.apng.signed")
        require(file.canonicalFile==file)
        return AtomicFile(file)
    }

    internal fun bound(body:JSONObject,pin:NexusPrivateReviewSource.Binding,take:E04Take,key:String):Seal{
        val row=body.getJSONObject("result")
        val extent=body.getLong("bytes")
        require(pin.profile=="E04"&&pin.kind=="integrated"&&body.get("schema")==SCHEMA&&
            body.get("namespace")==pin.namespace&&row.get("executable")==pin.sha&&row.get("revision")==pin.revision&&
            row.get("schema")==NexusAnimationTakes.SCHEMA&&row.get("plan")==key&&p.digest(take.json())==key&&
            row.get("project")==take.project&&row.get("sequence")==take.sequence&&row.getInt("frames")==take.check()&&
            row.getInt("fps")==take.fps&&row.get("exactTiming")==true&&row.get("qualityAccepted")==false&&
            row.has("movie")==take.cues.isNotEmpty()&&row.getJSONArray("shotEvidence").length()==take.shots.size&&
            extent in 1..row.getLong("maximumApngBytes")&&p.sha.matches(row.getString("encodedApngSha256"))&&
            p.sha.matches(row.getString("orderedRgbaSha256"))&&p.sha.matches(row.getString("identityReference"))){
            "The interrupted publication does not match this Animation edition and plan."
        }
        NexusSignedE04Contract.publication(take,row)
        return Seal(row,extent)
    }
    fun open(base:File,pin:NexusPrivateReviewSource.Binding,take:E04Take,key:String):Seal?=
        NexusPhoneReview.load(journal(base,key))?.let{bound(it,pin,take,key)}
    fun pending(base:File,key:String):Boolean{
        val file=journal(base,key).baseFile
        return file.exists()||File(file.path+".bak").exists()
    }

    /** A half-encoded APNG has no usable frame proof. Keep it in the
     * existing process-leased scratch area, not beside durable progress.
     * The phone reservation serializes the final handoff. Never truncate a
     * work name: a pre-upgrade writer may have linked it to a saved
     * draft or Library result. Only retire this exact unsealed work alias. */
    fun scratch(base:File,key:String,prefix:Boolean,signal:CancellationSignal):NexusPortableStage.Lease{
        require(p.sha.matches(key)&&p.sha.matches(base.name))
        val work=NexusAnimationTakes.directory(base,"work")
        val alias=File(work,if(prefix)"prefix-$key.apng" else "$key.apng")
        signal.throwIfCanceled()
        require(!pending(base,key)&&!NexusAnimationTakes.published(base,key)){
            "Reopen the completed take before rendering again."
        }
        require(alias.canonicalFile==alias&&(!alias.exists()||alias.isFile&&alias.delete())){
            "The previous private picture stage could not be retired. The retained files are unchanged."
        }
        return NexusPortableStage.open(work,signal::throwIfCanceled)
    }

    /** Only a fully decoded, checked result can leave disposable staging.
     * Keep the stable single-volume name required by signed recovery. */
    fun adopt(base:File,key:String,source:File,stage:NexusPortableStage.Lease,signal:CancellationSignal):File{
        require(source.parentFile==stage.directory&&source.name=="pictures.apng"&&source.length()>0)
        val work=NexusAnimationTakes.directory(base,"work")
        require(stage.directory.parentFile==work&&!pending(base,key)&&!NexusAnimationTakes.published(base,key))
        val target=File(work,"$key.apng")
        signal.throwIfCanceled()
        NexusAnimationTakes.publishStage(source,target){error("The Animation recovery location is already occupied.")}
        return target
    }

    /** The APNG has been fsynced and decoded; the audio, if present, has
     * its own durable receipt. Sign the actual result, not an expectation
     * derived from instructions. No image bytes are copied into metadata. */
    fun seal(base:File,pin:NexusPrivateReviewSource.Binding,take:E04Take,key:String,work:File,
             record:JSONObject,signal:CancellationSignal){
        val out=journal(base,key)
        val dir=checkNotNull(out.baseFile.parentFile)
        require(work.parentFile==dir&&work.name=="$key.apng"&&work.isFile&&work.canonicalFile==work)
        val row=JSONObject().put("schema",SCHEMA).put("namespace",pin.namespace)
            .put("result",record).put("bytes",work.length())
        bound(row,pin,take,key)
        val meter=object:OutputStream(){
            var bytes=0L
            override fun write(b:Int){bytes++}
            override fun write(b:ByteArray,off:Int,len:Int){
                signal.throwIfCanceled()
                bytes=Math.addExact(bytes,len.toLong())
            }
        }
        NexusSymbolicRequest.stream(row,meter)
        require(NexusPhoneBudget.spendable(dir)>=meter.bytes+NexusIntegratedResults.PUBLICATION_RESERVE+4096L){
            "Free space for the Animation recovery record. The learned windows are saved."
        }
        val fd=Os.open(dir.path,OsConstants.O_RDONLY,0)
        try{Os.fsync(fd)}finally{Os.close(fd)}
        signal.throwIfCanceled()
        NexusPhoneReview.save(out,row)
        // AtomicFile.finishWrite() may warn instead of throwing when its
        // rename fails. Never hand off bytes without a real recovery marker.
        require(out.baseFile.isFile&&out.baseFile.length()>meter.bytes){
            "The publication receipt could not be committed. The learned windows are saved."
        }
    }

    /** Only after the Library commit and locator are durable. A stale
     * work alias cannot be used to replace an already published result. */
    fun complete(base:File,key:String,verified:NexusIntegratedResults.Saved?=null,signal:CancellationSignal?=null){
        if(verified!=null){
            val work=File(base,"work/$key.apng")
            if(work.exists()&&work.canonicalFile==work&&work.isFile&&work.length()==verified.bytes){
                // A fallback copy and a hard-linked alias are both possible.
                // A discrepant work name is preserved, not silently deleted.
                try{
                    NexusIntegratedResults.verify(work,verified,signal)
                    work.delete()
                }catch(e:android.os.OperationCanceledException){throw e}
                catch(_:Exception){/* leave the suspect file in place */}
            }
        }
        journal(base,key).delete()
    }
}
