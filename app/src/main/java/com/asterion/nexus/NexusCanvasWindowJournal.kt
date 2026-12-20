package com.asterion.nexus

import org.json.JSONObject
import java.io.RandomAccessFile
import java.security.MessageDigest

/** The ordinal is not enough for adaptive rendering: the chosen layout,
 * projected parent, window coordinates and native conditioning can change. */
internal class NexusCanvasWindowJournal(
    private val file:RandomAccessFile,private val sampleBytes:Int,private val owner:String,
    private val cancel:()->Unit,private val admit:(Long)->Unit
){
    companion object{
        const val FILE="windows-bound-v2"
        const val LEGACY_FILE="windows"
        const val OVERHEAD=32L
        private val p=NexusCorpusProtocol
        fun originalPublication(seal:JSONObject,result:JSONObject,extent:Long):JSONObject{
            val retained=seal.getJSONObject("record")
            require(seal.getString("schema")=="nexus.canvas-publication/1"&&
                seal.getString("work")==result.getString("canvasWork")&&
                retained.getString("canvasWork")==result.getString("canvasWork")&&
                seal.getLong("bytes")==extent&&extent>0L&&
                p.sha.matches(retained.getString("encodedSha256"))&&
                retained.getString("encodedSha256")==result.getString("encodedSha256")){
                "This render differs from the original signed Canvas result. The original receipt was preserved."
            }
            return retained
        }
    }

    init{require(sampleBytes>0&&p.sha.matches(owner))}
    var index=0L
        private set

    private fun hash(request:ByteArray,pixels:ByteArray):ByteArray=
        MessageDigest.getInstance("SHA-256").apply{
            update(p.utf8("nexus.canvas-window/2/$owner/$index"))
            update(request)
        }.digest(pixels)

    fun next(wire:String,generate:(String)->ByteArray):ByteArray{
        cancel();admit(index)
        val request=MessageDigest.getInstance("SHA-256").digest(p.utf8(wire))
        val stride=Math.addExact(sampleBytes.toLong(),OVERHEAD)
        val offset=Math.multiplyExact(index,stride)
        val end=Math.addExact(offset,stride)
        if(file.length()>=end){
            file.seek(offset)
            val proof=ByteArray(32).also(file::readFully)
            val bytes=ByteArray(sampleBytes).also(file::readFully)
            if(hash(request,bytes).contentEquals(proof)){
                cancel()
                index=Math.addExact(index,1L)
                return bytes
            }
            // Stale inputs and damage are both unbound pixels. Distinguishing
            // them is unnecessary: neither can be reused. One combined proof
            // retains the existing signed per-window storage allowance.
        }
        // Render first. A failed operation or cancellation keeps the whole
        // old prefix/suffix. After a successful changed request only the
        // exact new path can continue, never a later slot from the old path.
        val bytes=generate(wire)
        require(bytes.size==sampleBytes)
        val proof=hash(request,bytes)
        cancel()
        file.setLength(offset);file.seek(offset)
        file.write(proof);file.write(bytes)
        index=Math.addExact(index,1L)
        if(index%32L==0L)file.fd.sync()
        return bytes
    }
}
