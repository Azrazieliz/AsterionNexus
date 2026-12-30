package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Queue depth follows the live host and the actual E09 grant. Retained
 * originals, escaped request text, proposals, signed readback, digest sets
 * and measured links coexist; existing evidence is charged before additions.
 * Native work, lexical storage, learned context calls and release remain
 * independently metered. No partial original or silent subset is submitted. */
internal class NexusWrittenStudyAllowance private constructor(private var remaining:Long,private val single:Long){
    private val roots=HashSet<String>()

    companion object {
        private const val ROW=2048L
        // JNI JSON ABI envelope, shared with the other sources, native
        // parents, signed candidate, escaped copies and return values.
        private const val ABI=64L shl 20
        private const val REFUSAL="These complete observations exceed the current study allowance. Free memory or review File Creator limits; no text was truncated."

        internal fun budget(heap:Long,native:Long,work:Long,reads:Long,output:Long,storage:Long):NexusWrittenStudyAllowance{
            val total=minOf(heap/96,native/128,work/512,reads/8,output/32,storage/16,ABI/16)
            // Native indexing expands a single document into tokens and
            // borrowed postings before retiring the previous scratch arena.
            return NexusWrittenStudyAllowance(total.coerceAtLeast(0),native.coerceAtLeast(0)/1024)
        }

        fun open(c:Context,creator:NexusNativeTaskOptions.Admission,prior:JSONArray,meshes:JSONArray,
                 signal:CancellationSignal):NexusWrittenStudyAllowance{
            NexusPhoneBudget.ready(c,signal)
            val rt=Runtime.getRuntime()
            val r=creator.resources
            val grant=budget(rt.maxMemory()-(rt.totalMemory()-rt.freeMemory()),
                minOf(NexusResidentBudget.unclaimed(c),r.getLong("memory_bytes")),r.getLong("work"),
                r.getLong("read_bytes"),r.getLong("output_bytes"),NexusPhoneBudget.spendable(c.noBackupFilesDir))
            for(group in listOf(prior,meshes))for(i in 0 until group.length()){
                signal.throwIfCanceled()
                val old=group.getJSONObject(i)
                val text=old.getString("text")
                val key=old.getString("sha256")
                require(text.isNotBlank()&&key==NexusCorpusProtocol.digest(text)){"Retained written evidence changed"}
                grant.recordExact(key,NexusCorpusProtocol.utf8(text).size,group===meshes)
            }
            return grant
        }

        private fun read(c:Context,uri:Uri,limit:Int,signal:CancellationSignal,refusal:String):Pair<JSONObject,Int>{
            signal.throwIfCanceled()
            val out=ByteArrayOutputStream()
            checkNotNull(c.contentResolver.openAssetFileDescriptor(uri,"r",signal)){"Selected observation unavailable"}.use{fd->
                val expected=fd.length
                require(expected<=limit.toLong()){refusal}
                fd.createInputStream().use{stream->
                    signal.setOnCancelListener{runCatching{stream.close()}}
                    try{
                        val block=ByteArray(16384)
                        while(true){
                            signal.throwIfCanceled()
                            val count=stream.read(block)
                            if(count<0)break
                            require(count in 1..(limit-out.size())){refusal}
                            out.write(block,0,count)
                        }
                        signal.throwIfCanceled()
                        if(expected>=0L)require(expected==out.size().toLong()){"Selected observation is incomplete"}
                    }finally{signal.setOnCancelListener(null)}
                }
            }
            val raw=out.toByteArray()
            val text=raw.toString(Charsets.UTF_8)
            require(text.isNotBlank()&&NexusCorpusProtocol.utf8(text).contentEquals(raw)){"Use nonempty UTF-8 observations"}
            return JSONObject().put("text",text).put("sha256",NexusCorpusProtocol.digest(text)) to raw.size
        }
    }

    // The OBJ parser streams point statistics and incidence, without
    // constructing a text lexicon or retaining the entire topology twice.
    internal fun ceiling(mesh:Boolean=false)=minOf(if(mesh)Long.MAX_VALUE else single,remaining-ROW).coerceAtLeast(0).toInt()
    internal fun record(root:String,size:Int,mesh:Boolean=false){
        require(size in 1..ceiling(mesh)){REFUSAL}
        require(roots.add(root)){"That exact observation is already in this study"}
        remaining-=size+ROW
    }

    /** Exact UTF-8 input admission uses the aggregate wire grant. The
     * native lexical reader now meters every actual distinct term and
     * postings allocation, not an assumed token expansion per input byte.
     * Existing resource guards and signed whole-original custody remain.
     * The narrower size-only estimate is kept for speculative callers. */
    internal fun recordExact(root:String,size:Int,mesh:Boolean=false){
        require(size in 1..ceiling(mesh=true)){REFUSAL}
        require(roots.add(root)){"That exact observation is already in this study"}
        remaining-=size+ROW
    }

    fun append(c:Context,uri:Uri,signal:CancellationSignal,mesh:Boolean=false):JSONObject{
        val ceiling=ceiling(mesh=true)
        require(ceiling>0){REFUSAL}
        val (row,count)=read(c,uri,ceiling,signal,REFUSAL)
        recordExact(row.getString("sha256"),count,mesh)
        return row
    }
}
