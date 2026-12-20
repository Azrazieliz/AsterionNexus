package com.asterion.nexus

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import org.json.JSONObject

/** Exact readback for the existing Files quicktime-png-sowt codec. This
 * checks receipt consistency; it does not grant use/edit or add a new codec. */
internal object NexusAnimationMovieTracks {
    private const val FIELD="nativeTrackReadback"
    private const val SCHEMA="nexus.e04-retained-track-ranges/1"
    private const val HEADER=36L
    private val sha=Regex("[0-9a-f]{64}")
    private val ftyp=byteArrayOf(0,0,0,20,102,116,121,112,113,116,32,32,0,0,0,0,113,116,32,32)

    private data class Extents(val size:Long,val audio:Long,val index:Long)
    private fun extents(row:JSONObject):Extents {
        require(row.getString("format")=="quicktime-png-sowt/1"&&row.getInt("channels")==2)
        val size=row.getLong("bytes")
        val audio=row.getLong("audioOffset")
        val frames=row.getLong("audioFrames")
        require(audio>HEADER&&frames in 1..0xffff_ffffL)
        val index=Math.addExact(audio,Math.multiplyExact(frames,4L))
        require(size>=8&&index in 1..(size-8))
        return Extents(size,audio,index)
    }

    private fun binding(picture:String,rgba:String,extents:Extents):JSONObject {
        require(sha.matches(picture)&&sha.matches(rgba))
        return JSONObject().put("schema",SCHEMA).put("apngSha256",picture).put("orderedRgbaSha256",rgba)
            .put("pictureOffset",HEADER).put("pictureBytes",extents.audio-HEADER)
            .put("indexOffset",extents.index).put("indexBytes",extents.size-extents.index)
    }

    fun bind(row:JSONObject,picture:String,rgba:String,actualIndexBytes:Long) {
        val extents=extents(row)
        require(actualIndexBytes==extents.size-extents.index&&!row.has(FIELD))
        row.put(FIELD,binding(picture,rgba,extents))
    }

    private fun digest(bytes:ByteArray):String {
        val digits="0123456789abcdef"
        return buildString(bytes.size*2){for(byte in bytes){
            val octet=byte.toInt()and 255
            append(digits[octet ushr 4]);append(digits[octet and 15])
        }}
    }

    fun verify(file:File,row:JSONObject,picture:String,rgba:String,check:()->Unit):Boolean {
        val extents=extents(row)
        val expected=binding(picture,rgba,extents)
        // Historic signed receipts have all three track digests, with
        // implicit extents. Never accept a partly supplied new binding.
        if(row.has(FIELD)){
            val actual=row.getJSONObject(FIELD)
            if(actual.length()!=expected.length()||
                expected.keys().asSequence().any{key->
                    val saved=actual.opt(key)
                    val value=expected.get(key)
                    if(value is Long)(saved !is Int&&saved !is Long)||(saved as Number).toLong()!=value
                    else saved!=value
                })return false
        }
        val hashes=listOf("sha256","pictureSamplesSha256","pcmSha256","indexSha256").map(row::getString)
        require(hashes.all(sha::matches))
        if(!file.isFile||file.length()!=extents.size)return false
        check()
        RandomAccessFile(file,"r").use{input->
            val first=ByteArray(ftyp.size)
            input.readFully(first)
            if(!first.contentEquals(ftyp)||input.readInt()!=1||input.readInt()!=0x6d646174||
                input.readLong()!=extents.index-ftyp.size)return false // extended mdat
            input.seek(extents.index)
            if(Integer.toUnsignedLong(input.readInt())!=extents.size-extents.index||
                input.readInt()!=0x6d6f6f76)return false // exact native moov atom
            input.seek(0)
            val all=MessageDigest.getInstance("SHA-256")
            val bytes=ByteArray(65536)
            fun region(end:Long,expectedDigest:String?):Boolean {
                val piece=expectedDigest?.let{MessageDigest.getInstance("SHA-256")}
                var left=end-input.filePointer
                while(left>0){
                    check()
                    val count=minOf(left,bytes.size.toLong()).toInt()
                    input.readFully(bytes,0,count)
                    all.update(bytes,0,count)
                    piece?.update(bytes,0,count)
                    left-=count
                }
                return piece==null||digest(piece.digest())==expectedDigest
            }
            if(!region(HEADER,null)||!region(extents.audio,hashes[1])||
                !region(extents.index,hashes[2])||!region(extents.size,hashes[3]))return false
            check()
            return input.length()==extents.size&&digest(all.digest())==hashes[0]
        }
    }
}
