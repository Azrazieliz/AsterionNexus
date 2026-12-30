package com.asterion.nexus

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipFile

/** Pixiv retained Ugoira is not a generic archive. The actual acquisition
 * contract supplies the publisher's ordered frame names and delays; Nexus
 * wraps the complete, unchanged original ZIP with its exact timing manifest.
 * Only outer compression/ZIP transport framing can improve independently of
 * that publisher payload. Unknown outer metadata or hidden bytes hold both. */
internal object NexusUgoiraEditionEvidence {
    const val METHOD="pixiv-ugoira-exact-publisher-timing-original-payload-smaller/1"
    private const val U32=0xffffffffL
    data class Proof(val originalSha:String,val originalBytes:Long,val timingSha:String,val frames:Int,val durationMs:Long)
    private data class Content(val sha:String,val bytes:Long)
    private data class Record(val name:String,val flags:Int,val method:Int,val crc:Long,val packed:Long,val bytes:Long,val offset:Long)
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Ugoira equivalence paused")}
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it)}
    private fun RandomAccessFile.u16():Int=readUnsignedByte() or (readUnsignedByte() shl 8)
    private fun RandomAccessFile.u32():Long=u16().toLong() or (u16().toLong() shl 16)
    private fun RandomAccessFile.u64():Long{
        val low=u32();val high=u32();require(high<=0x7fffffffL)
        return low or (high shl 32)
    }
    private fun RandomAccessFile.bytes(n:Int)=ByteArray(n).also{readFully(it)}
    private fun plus(a:Long,b:Long)=Math.addExact(a,b)

    /** Only the structural ZIP64 extra field may occur in this generated
     * wrapper. Refuse comments, unrelated extras, local/central mismatch,
     * prefaces, appended metadata and unindexed byte gaps. */
    private fun zip64(extra:ByteArray,amount:Int):LongArray{
        if(amount==0){require(extra.isEmpty());return LongArray(0)}
        require(extra.size==4+amount*8&&extra[0].toInt()==1&&extra[1].toInt()==0&&
            (extra[2].toInt() and 255)==amount*8&&extra[3].toInt()==0)
        val fields=java.nio.ByteBuffer.wrap(extra,4,amount*8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        return LongArray(amount){fields.long.also{require(it>=0)}}
    }
    private fun layout(file:File):List<Record>{
        RandomAccessFile(file,"r").use{r->
            val eof=file.length();require(eof>=22)
            val end=eof-22;r.seek(end)
            require(r.u32()==0x06054b50L&&r.u16()==0&&r.u16()==0)
            val onDisk=r.u16();val entries=r.u16();require(onDisk==entries&&entries in setOf(2,65535))
            var size=r.u32();var offset=r.u32();require(r.u16()==0)
            var directoryEnd=end
            if(size==U32||offset==U32||entries==65535){
                val locator=end-20;require(locator>=0);r.seek(locator)
                require(r.u32()==0x07064b50L&&r.u32()==0L)
                val wide=r.u64();require(r.u32()==1L&&plus(wide,56)==locator)
                r.seek(wide);require(r.u32()==0x06064b50L&&r.u64()==44L)
                r.u16();r.u16();require(r.u32()==0L&&r.u32()==0L&&r.u64()==2L&&r.u64()==2L)
                val wideSize=r.u64();val wideOffset=r.u64()
                require((size==U32||size==wideSize)&&(offset==U32||offset==wideOffset))
                size=wideSize;offset=wideOffset;directoryEnd=wide
            }else require(entries==2)
            require(offset>=0&&size>0&&plus(offset,size)==directoryEnd)
            r.seek(offset);val records=ArrayList<Record>(2)
            repeat(2){
                require(r.u32()==0x02014b50L);r.u16();r.u16()
                val flags=r.u16();val method=r.u16()
                require(flags and 0xf7f7==0&&method in setOf(0,8))
                r.u16();r.u16();val crc=r.u32();var packed=r.u32();var bytes=r.u32()
                val nameLength=r.u16();val extraLength=r.u16()
                require(r.u16()==0&&r.u16()==0&&r.u16()==0&&r.u32()==0L)
                var local=r.u32()
                val name=r.bytes(nameLength).toString(Charsets.US_ASCII)
                require(name in setOf("original.zip","timing.json"))
                val fields=zip64(r.bytes(extraLength),listOf(bytes,packed,local).count{it==U32})
                var i=0;if(bytes==U32)bytes=fields[i++];if(packed==U32)packed=fields[i++];if(local==U32)local=fields[i]
                require(bytes>0&&packed>0&&local<offset)
                records.add(Record(name,flags,method,crc,packed,bytes,local))
            }
            require(r.filePointer==directoryEnd&&records.map{it.name}.toSet()==setOf("original.zip","timing.json"))
            var cursor=0L
            for(entry in records.sortedBy{it.offset}){
                require(entry.offset==cursor);r.seek(cursor)
                require(r.u32()==0x04034b50L);r.u16()
                require(r.u16()==entry.flags&&r.u16()==entry.method)
                r.u16();r.u16();val crc=r.u32();var packed=r.u32();var bytes=r.u32()
                val nameLength=r.u16();val extraLength=r.u16()
                require(r.bytes(nameLength).contentEquals(entry.name.toByteArray(Charsets.US_ASCII)))
                val fields=zip64(r.bytes(extraLength),listOf(bytes,packed).count{it==U32})
                var i=0;if(bytes==U32)bytes=fields[i++];if(packed==U32)packed=fields[i]
                cursor=plus(r.filePointer,entry.packed);require(cursor<=offset)
                if(entry.flags and 8!=0){
                    require((crc==0L||crc==entry.crc)&&(packed==0L||packed==entry.packed)&&(bytes==0L||bytes==entry.bytes))
                    r.seek(cursor);require(r.u32()==0x08074b50L&&r.u32()==entry.crc)
                    val wide=entry.packed>=U32||entry.bytes>=U32
                    require((if(wide)r.u64()else r.u32())==entry.packed&&(if(wide)r.u64()else r.u32())==entry.bytes)
                    cursor=r.filePointer
                }else require(crc==entry.crc&&packed==entry.packed&&bytes==entry.bytes)
                require(cursor<=offset)
            }
            require(cursor==offset){"Unaccounted outer archive bytes"}
            return records
        }
    }

    private fun content(file:File,stop:()->Boolean):Pair<Content,Content>{
        val layout=layout(file)
        ZipFile(file).use{archive->
            require(archive.comment.isNullOrEmpty())
            val entries=archive.entries().toList()
            require(entries.size==2&&entries.map{it.name}.toSet()==setOf("original.zip","timing.json"))
            fun read(name:String):Content{
                val witness=layout.single{it.name==name}
                val entry=checkNotNull(archive.getEntry(name))
                require(!entry.isDirectory&&entry.size==witness.bytes&&entry.compressedSize==witness.packed&&
                    entry.crc==witness.crc&&entry.method==witness.method&&entry.comment.isNullOrEmpty())
                val sha=MessageDigest.getInstance("SHA-256");val crc=CRC32()
                val block=ByteArray(128*1024);var bytes=0L
                archive.getInputStream(entry).use{input->
                    while(true){active(stop);val n=input.read(block);if(n<0)break;if(n>0){
                        bytes=plus(bytes,n.toLong());require(bytes<=entry.size);sha.update(block,0,n);crc.update(block,0,n)
                    }}
                }
                require(bytes==entry.size&&crc.value==entry.crc)
                return Content(hex(sha.digest()),bytes)
            }
            return read("original.zip") to read("timing.json")
        }
    }

    /** Member metadata comes from the actual current Pixiv catalogue route.
     * Reconstruct only the adapter's own generated wrapper manifest (not
     * the original animation); exact raw manifest equality preserves every
     * ordered frame, delay and publisher field without permissive JSON
     * normalisation of an unknown archive. */
    fun improvement(prior:File,next:File,publisherMetadata:String,declaredBytes:Long?,declaredSha:String?,stop:()->Boolean):Proof?{
        if(next.length()>=prior.length())return null
        val manifest=JSONObject(publisherMetadata)
        if(manifest.keys().asSequence().toSet()!=setOf("frames","sourceMime")||!manifest.getString("sourceMime").startsWith("image/"))return null
        val frames=manifest.getJSONArray("frames");if(frames.length()==0)return null
        val names=HashSet<String>();var duration=0L
        for(i in 0 until frames.length()){
            active(stop)
            val row=frames.getJSONObject(i)
            val raw=row.get("delay");if(raw !is Int&&raw !is Long)return null
            val delay=(raw as Number).toLong();val name=row.getString("file")
            if(row.keys().asSequence().toSet()!=setOf("file","delay")||
                !name.matches(Regex("[A-Za-z0-9_.-]+"))||name in setOf(".","..")||!names.add(name)||delay<=0)return null
            duration=plus(duration,delay)
        }
        val a=content(prior,stop);val b=content(next,stop)
        if(a!=b||declaredBytes!=null&&declaredBytes!=a.first.bytes||
            declaredSha!=null&&!declaredSha.equals(a.first.sha,true))return null
        val expected=manifest.put("schema","nexus.pixiv-ugoira/1").put("originalSha256",a.first.sha)
            .put("originalBytes",a.first.bytes).toString().toByteArray(Charsets.UTF_8)
        val sha=hex(MessageDigest.getInstance("SHA-256").digest(expected))
        if(a.second!=Content(sha,expected.size.toLong()))return null
        return Proof(a.first.sha,a.first.bytes,sha,frames.length(),duration)
    }
}
