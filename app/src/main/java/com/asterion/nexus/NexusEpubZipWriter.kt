package com.asterion.nexus

import android.util.AtomicFile
import org.json.JSONObject
import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry

/** Private EPUB-only assembly. The output, central directory and source
 * proof ledger are disk streams; no entry set/list or unbounded compressor
 * state remains in heap. Checkpoint exact extents after finite work, so an
 * interrupted assembly resumes rather than re-reading completed resources.
 * A complete independent output member readback is still compulsory.
 */
internal class NexusEpubZipWriter(private val work:File,private val source:String,private val revision:String,
                                  private val total:Int,private val parts:Int,private val stop:()->Boolean,
                                  private val generated:Boolean):Closeable{
    constructor(work:File,source:String,revision:String,total:Int,parts:Int,stop:()->Boolean):
        this(work,source,revision,total,parts,stop,false)
    private val schema=if(generated)"nexus.generated-zip-paged-assembly/1" else "nexus.epub-paged-assembly/1"
    private val prefix=if(generated)"generated.edition" else "edition.epub"
    val file=File(work,prefix+".assembling")
    private val directoryFile=File(work,prefix+".directory.assembling")
    private val proofFile=File(work,prefix+".source-proof.assembling")
    private val journal=AtomicFile(File(work,if(generated)"generated-zip-assembly.json"else "epub-assembly.json"))
    private var main:RandomAccessFile?=null
    private var directory:RandomAccessFile?=null
    private var proof:RandomAccessFile?=null
    private var remaining=0L
    private var entries=0L
    private var chain="0".repeat(64)
    var cursor=0;private set
    var completed=false;private set
    private var savedEntries=0L
    private var savedBytes=0L
    private var centralOffset=-1L
    private var directoryCopied=0L
    val hasFirst get()=entries>0L
    init{
        require(total>0&&parts>0&&parts<=total&&(!generated||parts==total))
        val retained=readJournal()
        try{
            main=RandomAccessFile(file,"rw");directory=RandomAccessFile(directoryFile,"rw");proof=RandomAccessFile(proofFile,"rw")
            val state=retained?.takeIf{row->
                row.getLong("archiveBytes")<=checkNotNull(main).length()&&
                    row.getLong("directoryBytes")<=checkNotNull(directory).length()&&
                    row.getLong("proofBytes")<=checkNotNull(proof).length()
            }
            val m=checkNotNull(main);val d=checkNotNull(directory);val p=checkNotNull(proof)
            // Opening an already sealed checkpoint must not mutate its
            // inode timestamps by issuing a redundant same-length truncate.
            fun restoreExtent(target:RandomAccessFile,extent:Long){
                if(target.length()!=extent)target.setLength(extent)
                target.seek(extent)
            }
            restoreExtent(m,state?.getLong("archiveBytes")?:0)
            restoreExtent(d,state?.getLong("directoryBytes")?:0)
            restoreExtent(p,state?.getLong("proofBytes")?:0)
            if(state!=null){
                cursor=state.getInt("cursor");entries=state.getLong("entries");chain=state.getString("chain");completed=state.getBoolean("complete")
                centralOffset=state.optLong("centralOffset",-1L);directoryCopied=state.optLong("directoryCopied",0L)
            }
            savedEntries=entries;savedBytes=m.length()
        }catch(error:Throwable){close();throw error}
    }
    private fun active(){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("EPUB assembly paused")}
    private fun readJournal():JSONObject?=try{
        journal.openRead().use{input->
            val bytes=ByteArray(16384);var n=0
            while(n<bytes.size){active();val got=input.read(bytes,n,bytes.size-n);if(got<0)break;if(got==0)throw IOException("Invalid assembly journal");n+=got}
            require(n<bytes.size)
            val row=JSONObject(String(bytes,0,n,Charsets.UTF_8))
            val at=row.getInt("cursor");val count=row.getLong("entries");val complete=row.getBoolean("complete")
            val m=row.getLong("archiveBytes");val d=row.getLong("directoryBytes");val p=row.getLong("proofBytes")
            val central=row.optLong("centralOffset",-1L);val copied=row.optLong("directoryCopied",0L)
            require(row.getString("schema")==schema&&row.getString("source")==source&&row.getString("revision")==revision&&
                row.getInt("total")==total&&row.getInt("parts")==parts&&at in 0..total&&count in 1L..total.toLong()&&
                (if(generated)count==at.toLong() else count in at.toLong()..at.toLong()+1L)&&
                row.getString("chain").matches(Regex("[0-9a-f]{64}"))&&m>0&&d>0&&p>=0&&
                (!complete||at==total&&count==total.toLong()))
            if(generated){
                require(copied in 0..d)
                if(central>=0){
                    require(at==total&&count==total.toLong()&&central>0&&m>=Math.addExact(central,copied)&&
                        (if(complete)copied==d&&m>Math.addExact(central,copied) else m==Math.addExact(central,copied)))
                }else require(!complete&&copied==0L)
            }else require(central==-1L&&copied==0L)
            row
        }
    }catch(e:InterruptedIOException){throw e}catch(e:Exception){null}
    private fun room(bytes:Int){
        active()
        if(bytes>remaining){
            remaining=minOf(maxOf(bytes.toLong(),1024L*1024),NexusPhoneBudget.spendable(work))
            if(bytes>remaining)throw InterruptedIOException("Waiting for private EPUB assembly storage")
        }
        remaining-=bytes
    }
    private fun append(target:RandomAccessFile,bytes:ByteArray,off:Int=0,n:Int=bytes.size){
        room(n);target.write(bytes,off,n)
    }
    private fun header(size:Int,fill:ByteBuffer.()->Unit)=ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array()
    private fun ByteBuffer.short(v:Int){putShort(v.toShort())}
    private fun ByteBuffer.word(v:Long){putInt(v.toInt())}
    private val dosTime=12 shl 11
    private val dosDate=((2000-1980) shl 9) or (1 shl 5) or 1
    private val u32=0xffffffffL
    private fun member(name:String,method:Int,length:Long,packed:Long,knownCrc:Long?,copy:(OutputStream)->Unit){
        require(!completed&&length>=0&&packed>=0&&method in setOf(ZipEntry.STORED,ZipEntry.DEFLATED))
        if(method==ZipEntry.STORED)require(length==packed)
        require(knownCrc!=null||method==ZipEntry.STORED)
        val encoded=name.toByteArray(Charsets.UTF_8)
        require(encoded.isNotEmpty()&&encoded.size<=65535&&Charsets.UTF_8.newEncoder().canEncode(name))
        val m=checkNotNull(main);val d=checkNotNull(directory)
        val at=m.filePointer
        val wide=length>=u32||packed>=u32
        val wideAt=at>=u32
        val version=if(wide||wideAt)45 else 20
        val localExtra=if(wide)header(20){short(1);short(16);putLong(length);putLong(packed)}else ByteArray(0)
        append(m,header(30){
            word(0x04034b50L);short(version);short(0x800);short(method);short(dosTime);short(dosDate)
            word(knownCrc?:0L);word(if(wide)u32 else packed);word(if(wide)u32 else length)
            short(encoded.size);short(localExtra.size)
        })
        append(m,encoded);if(localExtra.isNotEmpty())append(m,localExtra)
        val crc=CRC32();var copied=0L
        val target=object:OutputStream(){
            override fun write(value:Int){write(byteArrayOf(value.toByte()),0,1)}
            override fun write(bytes:ByteArray,off:Int,n:Int){
                if(n<0||n.toLong()>packed-copied)throw IOException("EPUB member payload exceeded exact extent")
                if(n>0){append(m,bytes,off,n);if(knownCrc==null)crc.update(bytes,off,n);copied+=n}
            }
        }
        copy(target)
        check(copied==packed){"EPUB member payload incomplete"}
        val actual=knownCrc?:crc.value
        val after=m.filePointer
        if(knownCrc==null){m.seek(at+14);m.write(header(4){word(actual)});m.seek(after)}
        val centralExtra=if(wide||wideAt)header(4+(if(wide)16 else 0)+(if(wideAt)8 else 0)){
            short(1);short((if(wide)16 else 0)+(if(wideAt)8 else 0))
            if(wide){putLong(length);putLong(packed)}
            if(wideAt)putLong(at)
        }else ByteArray(0)
        append(d,header(46){
            word(0x02014b50L);short(version);short(version);short(0x800);short(method);short(dosTime);short(dosDate)
            word(actual);word(if(wide)u32 else packed);word(if(wide)u32 else length)
            short(encoded.size);short(centralExtra.size);short(0);short(0);short(0);word(0L);word(if(wideAt)u32 else at)
        })
        append(d,encoded);if(centralExtra.isNotEmpty())append(d,centralExtra)
        entries=Math.addExact(entries,1)
    }
    fun first(){
        require(!generated&&!hasFirst&&cursor==0)
        val bytes="application/epub+zip".toByteArray(Charsets.US_ASCII)
        member("mimetype",ZipEntry.STORED,bytes.size.toLong(),bytes.size.toLong(),null){it.write(bytes)}
        checkpoint(true)
    }
    private fun record(entry:NexusZipExtraction.PagedEntry,sha:String):String{
        require(sha.matches(Regex("[0-9a-f]{64}")))
        return entry.ordinal().toString()+"\t"+entry.length()+"\t"+entry.crc()+"\t"+sha+"\t"+entry.originalPath()
    }
    private fun nextChain(previous:String,row:String)=NexusLorePolicy.digest(previous+"\n"+row)
    fun source(entry:NexusZipExtraction.PagedEntry,sha:String,copy:(OutputStream)->Unit){
        require(!generated&&entry.ordinal()==cursor&&entry.originalPath()!="mimetype")
        member(entry.originalPath(),entry.method(),entry.length(),entry.packed(),entry.crc(),copy)
        val row=record(entry,sha)
        append(checkNotNull(proof),(row+"\n").toByteArray(Charsets.UTF_8));chain=nextChain(chain,row)
        advance()
    }
    fun translated(entry:NexusZipExtraction.PagedEntry,length:Long,copy:(OutputStream)->Unit){
        require(!generated&&entry.ordinal()==cursor&&entry.originalPath()!="mimetype")
        // Store only newly translated markup; existing compressed media
        // payload stays compression-identical to the verified source.
        member(entry.originalPath(),ZipEntry.STORED,length,length,null,copy)
        advance()
    }
    fun skipMimetype(entry:NexusZipExtraction.PagedEntry){
        require(!generated&&hasFirst&&entry.ordinal()==cursor&&entry.originalPath()=="mimetype")
        advance()
    }
    /** Generated EPUB/ZIP member from an exact sealed source or output
     * receipt. Unlike source mode the caller supplies every member, including
     * EPUB's first STORED mimetype. The plan revision must commit to the
     * entire ordered roster before opening this writer. No partial member
     * can advance cursor or its checkpointed proof chain. */
    fun generated(index:Int,name:String,length:Long,sha:String,copy:(OutputStream)->Unit){
        require(generated&&index==cursor&&index in 0 until total&&!completed&&centralOffset<0&&length>=0&&
            sha.matches(Regex("[0-9a-f]{64}"))&&name.isNotEmpty()&&
            !name.startsWith("/")&&!name.contains('\\')&&!name.contains('\u0000')&&
            name.split('/').all{it.isNotEmpty()&&it!="."&&it!=".."})
        val digest=MessageDigest.getInstance("SHA-256")
        member(name,ZipEntry.STORED,length,length,null){target->
            val checked=object:OutputStream(){
                override fun write(value:Int)=write(byteArrayOf(value.toByte()),0,1)
                override fun write(bytes:ByteArray,off:Int,n:Int){
                    target.write(bytes,off,n);digest.update(bytes,off,n)
                }
            }
            copy(checked)
            if(digest.digest().joinToString(""){"%02x".format(it.toInt()and 255)}!=sha)
                throw IOException("Generated archive member differs from its sealed digest")
        }
        val row=index.toString()+"\t"+length+"\t"+sha+"\t"+name
        append(checkNotNull(proof),(row+"\n").toByteArray(Charsets.UTF_8));chain=nextChain(chain,row)
        advance()
    }
    private fun advance(){
        cursor=Math.addExact(cursor,1)
        checkpoint(false)
    }
    private fun checkpoint(force:Boolean){
        val m=checkNotNull(main);val d=checkNotNull(directory);val p=checkNotNull(proof)
        if(!force&&entries-savedEntries<128&&m.length()-savedBytes<32L*1024*1024&&cursor<total)return
        active();m.fd.sync();d.fd.sync();p.fd.sync()
        val row=JSONObject().put("schema",schema).put("source",source).put("revision",revision)
            .put("total",total).put("parts",parts).put("cursor",cursor).put("entries",entries)
            .put("archiveBytes",m.length()).put("directoryBytes",d.length()).put("proofBytes",p.length())
            .put("chain",chain).put("complete",completed).apply{
                if(generated){put("centralOffset",centralOffset);put("directoryCopied",directoryCopied)}
            }
        val stream=journal.startWrite()
        try{stream.write(row.toString().toByteArray(Charsets.UTF_8));journal.finishWrite(stream)}
        catch(e:Throwable){journal.failWrite(stream);throw e}
        savedEntries=entries;savedBytes=m.length()
    }
    fun park(){if(!completed&&hasFirst)checkpoint(true)}
    fun finish(){
        if(completed)return
        require(cursor==total&&entries==total.toLong())
        checkpoint(true)
        val m=checkNotNull(main);val d=checkNotNull(directory)
        val directoryBytes=d.length()
        if(generated&&centralOffset<0){centralOffset=m.filePointer;directoryCopied=0;checkpoint(true)}
        val offset=if(generated)centralOffset else m.filePointer
        if(generated)check(m.filePointer==Math.addExact(offset,directoryCopied))
        d.seek(if(generated)directoryCopied else 0)
        val block=ByteArray(65536)
        while(true){
            active();val n=d.read(block);if(n<0)break;if(n==0)throw EOFException("Archive directory made no progress");append(m,block,0,n)
            if(generated){
                directoryCopied=Math.addExact(directoryCopied,n.toLong())
                if(m.length()-savedBytes>=32L*1024*1024)checkpoint(true)
            }
        }
        if(generated){check(directoryCopied==directoryBytes);checkpoint(true)}
        if(entries>=65535||offset>=u32||directoryBytes>=u32){
            val end=m.filePointer
            append(m,header(56){
                word(0x06064b50L);putLong(44L);short(45);short(45);word(0L);word(0L)
                putLong(entries);putLong(entries);putLong(directoryBytes);putLong(offset)
            })
            append(m,header(20){word(0x07064b50L);word(0L);putLong(end);word(1L)})
        }
        append(m,header(22){
            word(0x06054b50L);short(0);short(0);short(minOf(entries,65535).toInt());short(minOf(entries,65535).toInt())
            word(minOf(directoryBytes,u32));word(minOf(offset,u32));short(0)
        })
        completed=true;checkpoint(true)
    }
    /** Verify every source proof in original ordinal order, including exact
     * source/member metadata and its checkpointed chain. Only then may the
     * caller retain the independently reopened output. */
    class SourceProofs(private val input:BufferedReader,private val expected:String):Closeable{
        private var chain="0".repeat(64)
        fun sha(entry:NexusZipExtraction.PagedEntry):String{
            val prefix=entry.ordinal().toString()+"\t"+entry.length()+"\t"+entry.crc()+"\t"
            val suffix="\t"+entry.originalPath()
            val chars=CharArray(prefix.length+64+suffix.length+1)
            var read=0
            while(read<chars.size){
                val n=input.read(chars,read,chars.size-read)
                if(n<=0)throw IOException("Missing exact EPUB source proof")
                read+=n
            }
            val line=String(chars)
            require(line.startsWith(prefix)&&line.endsWith(suffix+"\n"))
            val sha=line.substring(prefix.length,prefix.length+64);require(sha.matches(Regex("[0-9a-f]{64}")))
            chain=NexusLorePolicy.digest(chain+"\n"+line.dropLast(1));return sha
        }
        fun finish(){check(input.read()==-1&&chain==expected){"EPUB source proof chain changed"}}
        override fun close(){input.close()}
    }
    fun proofs():SourceProofs{check(completed&&!generated);return SourceProofs(proofFile.bufferedReader(Charsets.UTF_8),chain)}
    /** Verify the exact recovered generated member ledger against the
     * already committed external plan. Output bytes still require independent
     * archive/Reader reopening by the caller. */
    class GeneratedProofs(private val input:BufferedReader,private val expected:String):Closeable{
        private var chain="0".repeat(64)
        fun member(index:Int,name:String,length:Long,sha:String){
            val row=index.toString()+"\t"+length+"\t"+sha+"\t"+name
            val chars=CharArray(row.length+1);var at=0
            while(at<chars.size){val n=input.read(chars,at,chars.size-at);if(n<=0)throw EOFException("Generated member proof missing");at+=n}
            check(String(chars)==row+"\n"){"Generated member proof changed"}
            chain=NexusLorePolicy.digest(chain+"\n"+row)
        }
        fun finish(){check(input.read()==-1&&chain==expected){"Generated member proof chain changed"}}
        override fun close(){input.close()}
    }
    fun generatedProofs():GeneratedProofs{check(completed&&generated);return GeneratedProofs(proofFile.bufferedReader(Charsets.UTF_8),chain)}
    fun promote(destination:File):File{
        check(completed);active();close()
        require(destination.parentFile==work&&(if(generated)destination.name.endsWith(".epub")||destination.name.endsWith(".zip")
            else destination.name in setOf("edition.epub","english.epub")))
        // Never unlink the predecessor while promotion itself may fail.
        // The completed writer has already synced the exact candidate; one
        // same-directory atomic replacement preserves the previous edition
        // on move failure and keeps the candidate inode (required by the
        // independently measured source-proof rebind). No copy/publication
        // fallback or unverified replacement is authorized here.
        val source=file.toPath();val target=destination.toPath()
        val noFollow=java.nio.file.LinkOption.NOFOLLOW_LINKS
        require(java.nio.file.Files.isRegularFile(source,noFollow)&&
            (!java.nio.file.Files.exists(target,noFollow)||java.nio.file.Files.isRegularFile(target,noFollow)))
        java.nio.file.Files.move(source,target,java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        // The renamed artifact must survive a crash before its temporary
        // assembly journal/proof ledger is released.
        val directory=android.system.Os.open(work.path,android.system.OsConstants.O_RDONLY,0)
        try{android.system.Os.fsync(directory)}finally{android.system.Os.close(directory)}
        journal.delete();directoryFile.delete();proofFile.delete()
        return destination
    }
    fun discard(){close();journal.delete();file.delete();directoryFile.delete();proofFile.delete()}
    override fun close(){
        val m=main;val d=directory;val p=proof;main=null;directory=null;proof=null
        try{m?.close()}finally{try{d?.close()}finally{p?.close()}}
    }
}
