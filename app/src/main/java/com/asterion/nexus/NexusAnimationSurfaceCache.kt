package com.asterion.nexus

import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest

/** The JNI still uses canonical hex, but disk checkpoints store literal
 * verified depth pixels. A new checkpoint never writes a second hex string
 * or a giant escaped JSON object. Only the atomic private file is replaced. */
internal object NexusAnimationSurfaceCache{
    private const val MAGIC=0x4E583453 // NX4S
    private const val HEADER=8192
    private const val PAGE=65536
    private val p=NexusCorpusProtocol
    private val alphabet="0123456789abcdef"
    private val metadataFields=setOf("camera","geometry","consumed","total","sha256","anchorObserved","anchorWorld","supportPlaneChecked","skinPose","weightDigest","additionalWeightDigests","tracking")
    // At most one binary64 XYZ per displayed 8-byte/pixel depth frame,
    // encoded as hex. Cap even a corrupt source by the live memory grant.
    private fun maxHeader(extent:Int):Int{
        val available=Runtime.getRuntime().let{it.maxMemory()-it.totalMemory()+it.freeMemory()}
        return minOf(HEADER+6L*extent,maxOf(HEADER.toLong(),available/24),Int.MAX_VALUE.toLong()).toInt()
    }

    private fun metadata(row:JSONObject):JSONObject=JSONObject().apply{
        for(key in row.keys()){
            if(key=="data")continue
            require(key in metadataFields){"Unexpected E04 surface checkpoint field"}
            put(key,row.get(key))
        }
    }
    private fun nibble(ch:Char)=when(ch){
        in '0'..'9'->ch-'0'
        in 'a'..'f'->ch-'a'+10
        else->-1
    }
    private fun hexDigest(hex:String,extent:Int,signal:CancellationSignal,out:DataOutputStream?=null):String{
        require(extent>0&&hex.length==Math.multiplyExact(extent,2))
        val hash=MessageDigest.getInstance("SHA-256")
        val page=ByteArray(minOf(PAGE,extent))
        var index=0
        while(index<extent){
            signal.throwIfCanceled()
            val n=minOf(page.size,extent-index)
            repeat(n){k->
                val off=(index+k)*2
                val a=nibble(hex[off])
                val b=nibble(hex[off+1])
                require(a>=0&&b>=0){"Noncanonical surface pixel encoding"}
                page[k]=((a shl 4) or b).toByte()
            }
            hash.update(page,0,n);out?.write(page,0,n)
            index+=n
        }
        return p.hex(hash.digest())
    }
    fun verify(row:JSONObject,extent:Int,signal:CancellationSignal){
        require(hexDigest(row.getString("data"),extent,signal)==row.getString("sha256")){"Surface depth pixels changed"}
    }
    fun write(out:AtomicFile,directory:File,scope:String,row:JSONObject,extent:Int,signal:CancellationSignal){
        require(p.sha.matches(scope))
        val witness=metadata(row)
        val header=JSONObject().put("scope",scope).put("surface",witness).put("checksum",p.digest(scope+":"+p.canonical(witness)))
        val bytes=p.utf8(header.toString())
        require(bytes.size in 1..maxHeader(extent)&&NexusPhoneBudget.spendable(directory)>extent.toLong()+bytes.size+8)
        val file=out.startWrite()
        try{
            val sink=DataOutputStream(BufferedOutputStream(file,PAGE))
            sink.writeInt(MAGIC);sink.writeInt(bytes.size);sink.write(bytes)
            require(hexDigest(row.getString("data"),extent,signal,sink)==witness.getString("sha256")){
                "Surface depth pixels changed before retention"
            }
            signal.throwIfCanceled()
            sink.flush()
            out.finishWrite(file)
        }catch(e:Throwable){out.failWrite(file);throw e}
    }
    fun read(out:AtomicFile,scope:String,extent:Int,signal:CancellationSignal):JSONObject{
        require(p.sha.matches(scope)&&extent>0)
        return out.openRead().use{file->
            val length=file.channel.size()
            val stream=BufferedInputStream(file,PAGE)
            val input=DataInputStream(stream)
            stream.mark(8)
            if(input.readInt()!=MAGIC){
                // Only old owner-private JSON checkpoints on the same exact
                // scope can reach this path; they are never reissued as JSON.
                require(length in 1L..(2L*extent+4096))
                stream.reset()
                signal.throwIfCanceled()
                val wrapper=JSONObject(stream.readBytes().toString(Charsets.UTF_8))
                require(wrapper.getString("scope")==scope)
                val legacy=wrapper.getJSONObject("surface")
                require(wrapper.getString("checksum")==p.digest(scope+":"+legacy.toString()))
                verify(legacy,extent,signal)
                return@use legacy
            }
            val bytes=input.readInt()
            val limit=maxHeader(extent)
            require(bytes in 1..limit&&length==8L+bytes+extent)
            val header=JSONObject(NexusGenesisInput.exact(ByteArray(bytes).also(input::readFully),limit))
            val row=header.getJSONObject("surface")
            require(header.getString("scope")==scope&&row.keys().asSequence().all{it in metadataFields}&&
                header.getString("checksum")==p.digest(scope+":"+p.canonical(row)))
            val hash=MessageDigest.getInstance("SHA-256")
            val encoded=CharArray(Math.multiplyExact(extent,2))
            val page=ByteArray(minOf(PAGE,extent))
            var i=0
            while(i<extent){
                signal.throwIfCanceled()
                val n=minOf(extent-i,page.size)
                input.readFully(page,0,n);hash.update(page,0,n)
                repeat(n){k->
                    val b=page[k].toInt() and 255
                    val off=(i+k)*2
                    encoded[off]=alphabet[b ushr 4]
                    encoded[off+1]=alphabet[b and 15]
                }
                i+=n
            }
            require(input.read()==-1&&p.hex(hash.digest())==row.getString("sha256")){"Stored E04 depth pixels changed"}
            row.put("data",encoded.concatToString())
        }
    }
}
