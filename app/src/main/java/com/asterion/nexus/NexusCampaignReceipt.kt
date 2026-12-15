package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.StatFs
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.security.Signature

/** Recovery, not evaluator evidence. A campaign may retain its complete
 * development comparison, but only one signed slot is opened at a time.
 * The chosen allowance covers framing, each file's storage blocks and
 * the scope pointer. It does not reserve RAM or preallocate any storage. */
internal object NexusCampaignReceipt {
    private const val POLICY="nexus.campaign-measurement-storage/2"
    private const val DOMAIN="nexus.campaign-measurement-digest/2"
    private const val FIELD="measureStorage"
    private const val MAXIMUM="maximumMeasureBytes"
    private const val LEGACY=8L shl 20
    private const val PROOF=256
    private val p=NexusCorpusProtocol

    internal fun blocks(length:Long,block:Long):Long{
        require(length>=0&&block>0)
        return Math.multiplyExact(Math.addExact(length,block-1)/block,block)
    }

    data class Grant(val window:Int,val block:Long){
        init{require(window>0&&block>0)}
        // The per-arm projection is the same one used when admitting
        // the suite. Permit a whole extra block for the small signed scope
        // and one framing/rounding allowance per projected observation.
        val maximum:Long get(){
            val slots=window.toLong()/NexusComparisonRecord.PROJECTED_ARM
            val wrapper=PROOF+1L+128L+64L // signature, fixed field names/schema, key
            return Math.addExact(window.toLong(),Math.multiplyExact(Math.addExact(slots,1L),
                Math.addExact(block,wrapper)))
        }
        fun bind(state:JSONObject){
            state.put(FIELD,JSONObject().put("schema",POLICY).put("window",window).put("block",block))
                .put(MAXIMUM,maximum)
        }
    }
    fun offer(c:Context)=Grant(NexusReviewStatements.window(),StatFs(c.noBackupFilesDir.path).blockSizeLong)
    fun grant(state:JSONObject):Grant?{
        val maximum=state.getLong(MAXIMUM)
        if(!state.has(FIELD)){
            require(maximum==LEGACY){"An earlier campaign cannot use a different storage allowance."}
            return null
        }
        val row=state.getJSONObject(FIELD)
        require(row.getString("schema")==POLICY&&row.length()==3)
        val window=p.integer(row,"window",1L,Int.MAX_VALUE.toLong()).toInt()
        val block=p.integer(row,"block",1L,Int.MAX_VALUE.toLong())
        val grant=Grant(window,block)
        require(grant.maximum==maximum){"The approved recovery allowance changed."}
        return grant
    }
    fun limit(state:JSONObject,grant:Grant?):Long=grant?.maximum?:state.getLong(MAXIMUM).also{require(it==LEGACY)}

    private fun statement(key:String,digest:ByteArray):ByteArray {
        require(p.sha.matches(key)&&digest.size==32)
        return p.utf8("$DOMAIN/$key/"+p.hex(digest))
    }

    /** Existing V1 pages are read by the historical path. V2 verifies
     * the digest *before* parsing, then rechecks the same inode while
     * decoding to avoid trusting changed bytes on the second pass. */
    fun read(file:AtomicFile,key:String,grant:Grant,signal:CancellationSignal):JSONObject?{
        val base=file.baseFile
        if(!base.exists()&&!File(base.path+".bak").exists())return null
        return file.openRead().use{input->
            val length=input.channel.size()
            require(length in 1L..grant.window.toLong()+PROOF+1)
            val header=ByteArray(PROOF)
            var n=0
            while(true){
                val value=input.read()
                if(value==10)break
                require(value>=0&&n<header.size)
                header[n++]=value.toByte()
            }
            val start=input.channel.position()
            require(n>0&&start==n+1L&&length-start in 1L..grant.window.toLong())
            val proof=Base64.decode(header,0,n,Base64.NO_WRAP)
            val sha=MessageDigest.getInstance("SHA-256")
            val buffer=ByteArray(65536)
            var left=length-start
            while(left>0){
                signal.throwIfCanceled()
                val count=input.read(buffer,0,minOf(left,buffer.size.toLong()).toInt())
                require(count>0)
                sha.update(buffer,0,count)
                left-=count
            }
            val digest=sha.digest()
            require(input.read()==-1&&Signature.getInstance("SHA256withECDSA").run{
                initVerify(NexusExecutableKeys.operator());update(statement(key,digest));verify(proof)
            }){"Campaign measurement no longer authenticates."}
            input.channel.position(start)
            val row=NexusIntegratedControl.receive(DigestInputStream(input,sha),signal)
            require(MessageDigest.isEqual(digest,sha.digest())&&row.getString("key")==key)
            row
        }
    }

    /** Count the exact typed representation before opening a destination.
     * The second pass streams directly into AtomicFile under fresh storage
     * checks, without serializing an entire measurement to a byte array. */
    fun write(file:AtomicFile,row:JSONObject,grant:Grant,remaining:Long):Long{
        val dir=checkNotNull(file.baseFile.parentFile)
        val sha=MessageDigest.getInstance("SHA-256")
        var size=0L
        val sink=object:OutputStream(){
            override fun write(n:Int){sha.update(n.toByte());size++}
            override fun write(data:ByteArray,offset:Int,length:Int){
                sha.update(data,offset,length)
                size=Math.addExact(size,length.toLong())
            }
        }
        NexusIntegratedControl.write(sink,row,minOf(remaining,grant.window.toLong()))
        val digest=sha.digest()
        val proof=Base64.encode(NexusExecutableKeys.sign(statement(row.getString("key"),digest)),Base64.NO_WRAP)
        require(proof.size in 1..PROOF&&size>0)
        val length=Math.addExact(size,proof.size+1L)
        val occupied=blocks(length,grant.block)
        require(occupied<=remaining&&occupied<=NexusPhoneBudget.spendable(dir)){
            "Not enough authorized space for the next measurement checkpoint."
        }
        val stream=file.startWrite()
        try{
            val output=NexusJournalWire.Pending(stream,length,{NexusPhoneBudget.spendable(dir)}){}
            output.write(proof);output.write(10)
            NexusIntegratedControl.write(DigestOutputStream(output,sha),row,size)
            output.finish()
            require(MessageDigest.isEqual(digest,sha.digest())&&stream.channel.size()==length)
            file.finishWrite(stream)
        }catch(failure:Throwable){file.failWrite(stream);throw failure}
        val fd=Os.open(dir.path,OsConstants.O_RDONLY,0)
        try{Os.fsync(fd)}finally{Os.close(fd)}
        require(file.baseFile.length()==length)
        return occupied
    }
}
