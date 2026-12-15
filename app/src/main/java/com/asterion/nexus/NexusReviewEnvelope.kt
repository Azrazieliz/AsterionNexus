package com.asterion.nexus

import android.os.CancellationSignal
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.security.MessageDigest

/** Immutable, app-private reviewer input. Exactly one grant signature binds
 * the complete page digest, trial, generation and spendable step cursor.
 * Every arm still reopens and verifies those bytes in the independent native
 * authority. No URI, signer, action, key descriptor or background permission
 * can be supplied by a page, a producer, or a checkpoint import. */
internal object NexusReviewEnvelope {
    private const val SCHEMA="nexus.phone-evidence/1"
    private const val BODY="nexus.phone-qualification/1"
    private val p=NexusCorpusProtocol
    private val transientFields=setOf("signingKeyFile","sealedRequest","reviewControl","productionReplay","historicalReplay")

    /** Current native structural parser ABI, selected native lease, and the
     * managed projection. Live heap admission is additional, not an excuse
     * to rewrite a previously approved request with smaller limits. */
    internal fun window(memory:Long,heap:Long=Runtime.getRuntime().maxMemory()):Int{
        require(memory>0&&heap>0)
        return minOf(64L shl 20,memory/16,heap/16).toInt().also{require(it>0)}
    }

    private fun location(file:AtomicFile,page:JSONObject):File{
        require(page.getString("schema")==SCHEMA&&page.length()==6&&p.sha.matches(page.getString("sha256")))
        return location(file,page.getString("candidate"),page.getString("generation"))
    }

    private fun location(file:AtomicFile,candidate:String,generation:String):File{
        val root=checkNotNull(file.baseFile.parentFile)
        require(p.sha.matches(candidate)&&p.sha.matches(generation)&&
            file.baseFile.name=="$candidate.grant"&&root.name=="independent-review"&&
            root.isDirectory&&root.canonicalFile==root)
        return File(root,"$candidate-$generation.evidence").also{require(it.canonicalFile==it)}
    }

    private fun checkBody(file:AtomicFile,request:JSONObject){
        require(request.getString("operation")=="phoneReview"&&request.get("independentCustody")==true&&
            request.get("evaluationGrant")==true&&request.get("executionAuthorized")==true&&
            request.getString("ledger")==File(checkNotNull(file.baseFile.parentFile),"ledger").path&&
            transientFields.none{request.has(it)})
    }

    /** Stream the page exactly once. Final creation is exclusive and precedes
     * the signed pointer. A partial or orphaned file can never authorize work. */
    fun freeze(file:AtomicFile,state:JSONObject,signal:CancellationSignal){
        require(state.getString("schema")==BODY&&!state.has("sealedRequest"))
        val q=state.getJSONObject("request")
        checkBody(file,q)
        val memory=q.getJSONObject("budget").getLong("memory_bytes")
        val root=checkNotNull(file.baseFile.parentFile)
        val budget=minOf(window(memory).toLong(),(NexusPhoneBudget.spendable(root)-(48L shl 20)).coerceAtLeast(0L))
        val descriptor=JSONObject().put("schema",SCHEMA).put("candidate",q.getJSONObject("target").getString("candidateSha256"))
            .put("generation",q.getString("generation")).put("workingBytes",memory)
        val page=location(file,descriptor.getString("candidate"),descriptor.getString("generation"))
        val digest=MessageDigest.getInstance("SHA-256")
        var written=0L
        signal.throwIfCanceled()
        require(budget>0&&page.createNewFile()){"Preserve the independent review and storage reserve before continuing."}
        try{
            FileOutputStream(page).use{out->
                val sink=object:OutputStream(){
                    override fun write(n:Int){write(byteArrayOf(n.toByte()),0,1)}
                    override fun write(block:ByteArray,offset:Int,length:Int){
                        signal.throwIfCanceled()
                        require(length>=0&&length.toLong()<=budget-written){
                            "This evidence needs more evaluator or phone memory, or additional free storage. No review was started."
                        }
                        digest.update(block,offset,length)
                        out.write(block,offset,length)
                        written+=length
                    }
                }
                NexusSymbolicRequest.stream(q,sink)
                require(written>0&&out.channel.size()==written)
                out.fd.sync()
            }
            signal.throwIfCanceled()
            val fd=Os.open(root.path,OsConstants.O_RDONLY,0)
            try{Os.fsync(fd)}finally{Os.close(fd)}
            descriptor.put("bytes",written).put("sha256",p.hex(digest.digest()))
            state.put("reviewProfile",q.getString("profile")).put("sealedRequest",descriptor)
        }catch(failure:Throwable){
            // Only our unpublished, exclusively created page may be removed.
            page.delete()
            throw failure
        }
    }

    /** The mutable journal contains only the authenticated descriptor and
     * progress. Old inline jobs keep the exact historical representation. */
    fun checkpoint(file:AtomicFile,state:JSONObject):JSONObject{
        if(!state.has("sealedRequest"))return state
        val page=state.getJSONObject("sealedRequest")
        val q=state.getJSONObject("request")
        checkBody(file,q)
        val path=location(file,page)
        require(state.getString("schema")==BODY&&state.getString("reviewProfile")==q.getString("profile")&&path.isFile&&path.length()==page.getLong("bytes")&&
            page.getString("candidate")==q.getJSONObject("target").getString("candidateSha256")&&
            page.getString("generation")==q.getString("generation")&&
            page.getLong("workingBytes")==q.getJSONObject("budget").getLong("memory_bytes"))
        val control=JSONObject()
        for(k in state.keys().asSequence())if(k!="request")control.put(k,state.get(k))
        return control
    }

    /** The outer ECDSA statement MUST be checked before this is called. */
    fun reopen(file:AtomicFile,state:JSONObject,signal:CancellationSignal?):JSONObject{
        if(!state.has("sealedRequest"))return state
        require(state.getString("schema")==BODY&&!state.has("request"))
        val page=state.getJSONObject("sealedRequest")
        val holder=location(file,page)
        val maximum=window(page.getLong("workingBytes"))
        val length=p.integer(page,"bytes",1L,maximum.toLong()).toInt()
        signal?.throwIfCanceled()
        NexusJournalWire.admit(length,maximum,16)
        val bytes=ByteArray(length)
        val hash=MessageDigest.getInstance("SHA-256")
        holder.inputStream().use{input->
            require(holder.isFile&&input.channel.size()==length.toLong())
            var used=0
            while(used<length){
                signal?.throwIfCanceled()
                val n=input.read(bytes,used,minOf(65536,length-used))
                require(n>0){"The sealed review is incomplete."}
                hash.update(bytes,used,n)
                used+=n
            }
            require(input.read()==-1&&p.hex(hash.digest())==page.getString("sha256")){"The sealed review changed."}
        }
        signal?.throwIfCanceled()
        val q=NexusJournalWire.decode(bytes,maximum)
        state.put("request",q)
        checkpoint(file,state)
        return state
    }

    /** Only after reading back the signed withdrawal. No exposed grant ever
     * reaches this path. Retain the commitment and native receipt, not an
     * obsolete second copy of editable labels. */
    fun release(file:AtomicFile,signed:JSONObject){
        require(signed.getString("schema")==BODY&&signed.getString("phase")=="withdrawn"&&
            p.sha.matches(signed.getString("withdrawal"))&&!signed.has("request"))
        val path=location(file,signed.getJSONObject("sealedRequest"))
        if(path.exists())require(path.isFile&&path.delete()){"Unused evidence was released but private cleanup is pending."}
    }

    /** No caller-controlled substitutions: either the entire historical
     * request or the compact descriptor with its original exact budget. */
    fun step(state:JSONObject):JSONObject{
        val q=state.getJSONObject("request")
        if(!state.has("sealedRequest"))return q
        return JSONObject().put("operation","phoneReview").put("ledger",q.getString("ledger"))
            .put("budget",q.getJSONObject("budget")).put("sealedRequest",state.getJSONObject("sealedRequest"))
    }
}
