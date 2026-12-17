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

    private fun staged(file:AtomicFile)=File(file.baseFile.path+".staging").also{require(it.canonicalFile==it)}
    private fun durable(root:File){
        val fd=Os.open(root.path,OsConstants.O_RDONLY,0)
        try{Os.fsync(fd)}finally{Os.close(fd)}
    }

    /** Stream once into one exclusively created unpublished slot. Before a
     * signed pointer exists, an interrupted write has no authority and is
     * replaceable by a new explicit approval for this exact trial. Once
     * signed, only that pointer can publish or consume its exact bytes. */
    fun freeze(file:AtomicFile,state:JSONObject,signal:CancellationSignal){
        require(state.getString("schema")==BODY&&!state.has("sealedRequest"))
        val q=state.getJSONObject("request")
        checkBody(file,q)
        val memory=q.getJSONObject("budget").getLong("memory_bytes")
        val root=checkNotNull(file.baseFile.parentFile)
        val budget=minOf(window(memory).toLong(),(NexusPhoneBudget.spendable(root)-(48L shl 20)).coerceAtLeast(0L))
        val descriptor=JSONObject().put("schema",SCHEMA).put("candidate",q.getJSONObject("target").getString("candidateSha256"))
            .put("generation",q.getString("generation")).put("workingBytes",memory)
        val destination=location(file,descriptor.getString("candidate"),descriptor.getString("generation"))
        require(!destination.exists())
        val page=staged(file)
        // The caller holds the profile learning lease. Recheck here before
        // replacing an interrupted, uncommitted staging file; never remove a
        // pending grant if the signed pointer cannot be verified.
        val prior=NexusPhoneReview.load(file)
        if(prior!=null){
            require(prior.getString("schema")==BODY&&prior.getString("phase")=="withdrawn"&&
                p.sha.matches(prior.getString("withdrawal"))){"Resume the previously signed independent review."}
            if(prior.has("sealedRequest"))release(file,prior)
        }
        signal.throwIfCanceled()
        if(page.exists())require(page.isFile&&page.delete())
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
            durable(root)
            descriptor.put("bytes",written).put("sha256",p.hex(digest.digest()))
            state.put("reviewProfile",q.getString("profile")).put("sealedRequest",descriptor)
        }catch(failure:Throwable){
            // Only our unpublished, exclusively created page may be removed.
            page.delete()
            throw failure
        }
    }

    /** Called only after signature verification, including on interrupted
     * recovery. No native reader ever opens a .staging path. */
    fun publish(file:AtomicFile,signed:JSONObject,signal:CancellationSignal?){
        require(signed.getString("schema")==BODY&&!signed.has("request"))
        val descriptor=signed.getJSONObject("sealedRequest")
        val destination=location(file,descriptor)
        if(destination.isFile)return
        require(!destination.exists()&&signed.getString("phase")=="approved"&&!signed.has("allocation"))
        val length=p.integer(descriptor,"bytes",1,window(descriptor.getLong("workingBytes")).toLong())
        val source=staged(file)
        val hash=MessageDigest.getInstance("SHA-256")
        require(source.isFile&&source.length()==length){"The private review page is missing. No evaluation was started."}
        source.inputStream().use{input->
            val block=ByteArray(65536)
            var left=length
            while(left>0){
                signal?.throwIfCanceled()
                val n=input.read(block,0,minOf(left,block.size.toLong()).toInt())
                require(n>0)
                hash.update(block,0,n)
                left-=n
            }
            require(input.read()==-1&&p.hex(hash.digest())==descriptor.getString("sha256")){
                "The private review page changed before publication."
            }
        }
        signal?.throwIfCanceled()
        Os.rename(source.path,destination.path)
        durable(checkNotNull(destination.parentFile))
    }

    /** The mutable journal contains only the authenticated descriptor and
     * progress. Old inline jobs keep the exact historical representation. */
    fun checkpoint(file:AtomicFile,state:JSONObject):JSONObject{
        if(!state.has("sealedRequest"))return state
        val page=state.getJSONObject("sealedRequest")
        val q=state.getJSONObject("request")
        checkBody(file,q)
        val destination=location(file,page)
        val path=if(!destination.exists()&&state.getString("phase")=="approved"&&!state.has("allocation"))staged(file)else destination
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
        publish(file,state,signal)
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

    internal data class OpaqueReservation(val candidate:String,val generation:String,val sha256:String,val bytes:Long)

    /** Read only the published sealed page's exact commitment. The caller
     * must first verify the signed reserved-only outer grant. Unlike reopen(),
     * this does not publish a staging file, parse cases or expose labels. */
    internal fun verifyPublishedReservation(file:AtomicFile,descriptor:JSONObject,
                                            signal:CancellationSignal):OpaqueReservation {
        require(descriptor.keys().asSequence().toSet()==setOf("schema","candidate","generation","workingBytes","bytes","sha256"))
        val source=location(file,descriptor)
        val digest=descriptor.getString("sha256")
        require(digest.any { it!='0' })
        val length=p.integer(descriptor,"bytes",1L,window(descriptor.getLong("workingBytes")).toLong())
        val hash=MessageDigest.getInstance("SHA-256")
        val fd=Os.open(source.path,OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC,0)
        try {
            val original=Os.fstat(fd)
            require(OsConstants.S_ISREG(original.st_mode)&&original.st_size==length)
            fun same(other:android.system.StructStat):Boolean=other.st_dev==original.st_dev&&
                other.st_ino==original.st_ino&&other.st_size==original.st_size&&other.st_mode==original.st_mode&&
                other.st_mtime==original.st_mtime&&other.st_ctime==original.st_ctime&&
                other.st_mtim.tv_nsec==original.st_mtim.tv_nsec&&other.st_ctim.tv_nsec==original.st_ctim.tv_nsec
            val block=ByteArray(64*1024)
            var cursor=0L
            while(cursor<length) {
                signal.throwIfCanceled()
                val count=minOf(length-cursor,block.size.toLong()).toInt()
                val read=Os.pread(fd,block,0,count,cursor)
                require(read in 1..count)
                hash.update(block,0,read)
                cursor+=read
            }
            signal.throwIfCanceled()
            require(Os.pread(fd,block,0,1,length)==0&&p.hex(hash.digest())==digest&&
                same(Os.fstat(fd))&&same(Os.lstat(source.path))) { "The exact reserved Writing evidence changed." }
            return OpaqueReservation(descriptor.getString("candidate"),descriptor.getString("generation"),digest,length)
        } finally { Os.close(fd) }
    }

    /** Only after reading back the signed withdrawal. No exposed grant ever
     * reaches this path. Retain the commitment and native receipt, not an
     * obsolete second copy of editable labels. */
    fun release(file:AtomicFile,signed:JSONObject){
        require(signed.getString("schema")==BODY&&signed.getString("phase")=="withdrawn"&&
            p.sha.matches(signed.getString("withdrawal"))&&!signed.has("request"))
        val path=location(file,signed.getJSONObject("sealedRequest"))
        if(path.exists()){
            require(path.isFile&&path.delete()){"Unused evidence was released but private cleanup is pending."}
            durable(checkNotNull(path.parentFile))
        }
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
