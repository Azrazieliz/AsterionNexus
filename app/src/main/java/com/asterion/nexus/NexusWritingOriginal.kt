package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.util.AtomicFile
import com.openlocal.office.core.BookArchive
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStreamReader
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.zip.ZipFile
import java.util.zip.CRC32

/** A sequential, verified projection of a whole written work. EPUB uses the
 * existing native Reader's authored spine, not ZIP order or a Translation job.
 * Original bytes, exact chapter membership and projected offsets stay bound. */
internal object NexusWritingOriginal {
    private val p=NexusCorpusProtocol
    data class Projection(val file:File,val sha:String,val bytes:Long,val languageReceipt:JSONObject?=null)
    private data class Stamp(val device:Long,val inode:Long,val length:Long,val modified:Long,val changed:Long,val mNs:Long,val cNs:Long)
    private val checked=java.util.concurrent.ConcurrentHashMap<String,Pair<String,Stamp>>()
    private fun stamp(file:File):Stamp{
        require(file.canonicalFile==file&&file.isFile)
        val s=android.system.Os.lstat(file.path);require(s.st_nlink.toLong()==1L)
        return Stamp(s.st_dev,s.st_ino,s.st_size,s.st_mtime,s.st_ctime,s.st_mtim.tv_nsec,s.st_ctim.tv_nsec)
    }
    private fun verify(projection:Projection,signal:CancellationSignal){
        signal.throwIfCanceled();val before=stamp(projection.file);require(before.length==projection.bytes)
        val key=projection.file.path
        if(checked[key]!=(projection.sha to before)){
            require(NexusOriginalStore.matches(projection.file,projection.bytes,projection.sha){signal.throwIfCanceled()}&&stamp(projection.file)==before)
            checked[key]=projection.sha to before
        }
        signal.throwIfCanceled()
    }
    private fun verifySpine(base:File,sha:String,extent:Long,proof:JSONObject,projection:Projection,signal:CancellationSignal){
        require(proof.getString("schema")=="nexus.writing-spine/2"&&proof.getString("sha256")==projection.sha&&proof.getLong("bytes")==projection.bytes)
        val ledger=File(base,"spine-proofs.part");val before=stamp(ledger)
        val expected=proof.getString("orderedProofSha256");require(p.sha.matches(expected)&&before.length==proof.getLong("proofBytes"))
        if(checked[ledger.path]!=(expected to before)){
            val chapters=proof.getInt("chapters");require(chapters>0)
            var chain=p.digest("nexus-writing-spine/2:"+sha+":"+extent+":"+chapters)
            var covered=0L
            java.io.RandomAccessFile(ledger,"r").use{file->
                for(i in 0 until chapters){
                    signal.throwIfCanceled();require(file.filePointer<=before.length-4)
                    val length=file.readInt();val runtime=Runtime.getRuntime()
                    val room=(runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory()))/8
                    require(length>0&&length.toLong()<=before.length-file.filePointer&&length.toLong()<=room)
                    val raw=ByteArray(length);file.readFully(raw)
                    chain=p.digest(chain+":"+p.hex(MessageDigest.getInstance("SHA-256").digest(raw)))
                    val row=JSONObject(String(raw,Charsets.UTF_8))
                    val count=row.getLong("textBytes");val separator=row.getInt("separator")
                    require(row.getInt("chapter")==i&&row.getLong("start")==covered&&count>=0&&
                        separator==(if(covered>0&&count>0)2 else 0)&&row.getLong("rawBytes")>=0&&row.getLong("rawCrc") in 0..0xffffffffL&&
                        p.sha.matches(row.getString("memberSha256"))&&p.sha.matches(row.getString("literalSha256")))
                    covered=Math.addExact(covered,Math.addExact(separator.toLong(),count))
                }
                require(file.filePointer==before.length&&covered==projection.bytes&&chain==expected&&stamp(ledger)==before)
            }
            checked[ledger.path]=expected to before
        }
    }
    private fun folder(c:Context,sha:String)=File(c.noBackupFilesDir.canonicalFile,"nexus-writing-originals/$sha").also{require(p.sha.matches(sha)&&it.canonicalFile==it&&(it.isDirectory||it.mkdirs()))}
    fun retained(c:Context,sha:String,extent:Long,mime:String,signal:CancellationSignal):Projection?{
        val base=folder(c,sha);val index=NexusPhoneReview.load(AtomicFile(File(base,"projection.json")))?:return null
        require(index.getString("originalSha256")==sha&&index.getLong("originalBytes")==extent&&index.getString("mime")==mime)
        val projection=Projection(File(base,"ordered.txt"),index.getString("sha256"),index.getLong("bytes"),index.optJSONObject("latinLanguageReceipt"))
        verify(projection,signal)
        index.optJSONObject("spineProof")?.let{verifySpine(base,sha,extent,it,projection,signal)}
        return projection
    }
    fun prepare(c:Context,sha:String,extent:Long,mime:String,signal:CancellationSignal,receive:(File)->Unit):Projection{
        retained(c,sha,extent,mime,signal)?.let{return it}
        val base=folder(c,sha);val original=File(base,"original.part");val scratch=File(base,"ordered.part")
        try{
            require(extent<=NexusPhoneBudget.spendable(base)){"Free storage to read this exact written original."}
            receive(original);require(NexusOriginalStore.matches(original,extent,sha){signal.throwIfCanceled()})
            if(mime=="application/epub+zip"){
                prepareEpub(c,base,original,sha,extent,signal)
            }else{
                val hash=MessageDigest.getInstance("SHA-256");var bytes=0L
                FileOutputStream(scratch).use{out->
                    fun emit(text:String){
                        signal.throwIfCanceled();val raw=p.utf8(text)
                        require(raw.size.toLong()<=NexusPhoneBudget.spendable(base))
                        out.write(raw);hash.update(raw);bytes=Math.addExact(bytes,raw.size.toLong())
                    }
                    // Validate UTF-8 rather than quietly substitute damaged characters.
                    val decoder=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    InputStreamReader(original.inputStream(),decoder).use{reader->scalars(reader,signal,::emit)}
                    out.fd.sync()
                }
                require(bytes>1){"This written original contains no usable text continuation."}
                val projection=p.hex(hash.digest());val final=File(base,"ordered.txt")
                java.nio.file.Files.move(scratch.toPath(),final.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                NexusPhoneReview.save(AtomicFile(File(base,"projection.json")),JSONObject().put("originalSha256",sha).put("originalBytes",extent).put("mime",mime).put("sha256",projection).put("bytes",bytes))
            }
            return checkNotNull(retained(c,sha,extent,mime,signal))
        }finally{original.delete();scratch.delete()}
    }
    private fun scalars(reader:java.io.Reader,signal:CancellationSignal,consume:(String)->Unit){
        val block=CharArray(8192);var carry=""
        while(true){
            signal.throwIfCanceled();val count=reader.read(block);if(count<0)break
            require(count>0){"Incomplete Writing projection read"}
            val text=carry+String(block,0,count);val cut=if(text.lastOrNull()?.isHighSurrogate()==true)text.length-1 else text.length
            consume(text.substring(0,cut));carry=text.substring(cut)
        }
        require(carry.isEmpty())
    }
    /** The actual selected whole original has already passed its SHA and
     * byte extent. Check the exact spine member's advertised CRC and raw
     * SHA while its passive text is projected; XML/HTML text may exceed any
     * DOM or JSON envelope and never becomes one chapter-sized String. */
    private fun projectMember(zip:ZipFile,entry:java.util.zip.ZipEntry,signal:CancellationSignal,
                              sink:NexusHtmlTextStream.TextSink,proseOnly:Boolean,state:NexusHtmlTextStream.State?,
                              checkpoint:NexusHtmlTextStream.BoundarySink):String{
        val sha=MessageDigest.getInstance("SHA-256");val crc=CRC32();var count=0L;var eof=false
        zip.getInputStream(entry).use{member->
            val stream=object:FilterInputStream(member){
                private fun add(n:Int){count=Math.addExact(count,n.toLong());if(count>entry.size)throw IOException("EPUB member extent changed")}
                override fun read():Int{
                    signal.throwIfCanceled();val x=member.read();if(x<0)eof=true else{add(1);sha.update(x.toByte());crc.update(x)};return x
                }
                override fun read(b:ByteArray,off:Int,len:Int):Int{
                    signal.throwIfCanceled();val n=member.read(b,off,len)
                    if(n<0)eof=true else if(n==0&&len>0)throw IOException("Incomplete EPUB member")
                    else if(n>0){add(n);sha.update(b,off,n);crc.update(b,off,n)};return n
                }
                override fun skip(n:Long):Long{
                    val block=ByteArray(8192);var done=0L
                    while(done<n){val k=read(block,0,minOf(block.size.toLong(),n-done).toInt());if(k<0)break;done+=k};return done
                }
                override fun close(){} // asserted complete before underlying member closes
            }
            val reader=NexusHtmlTextStream.reader(stream)
            NexusHtmlTextStream.projectResumable(reader,sink,proseOnly,state,checkpoint)
            if(!eof&&stream.read()!=-1)throw IOException("EPUB text projection stopped before member EOF")
            require(count==entry.size&&crc.value==entry.crc){"EPUB source member extent or CRC changed"}
        }
        return p.hex(sha.digest())
    }
    private fun prepareEpub(c:Context,base:File,original:File,sha:String,extent:Long,signal:CancellationSignal){
        ZipFile(original).use{zip->
            val witness=NexusLatinLanguageLearning.witness(c,zip,sha,signal)
            val language=witness?.let{NexusLatinLanguageLearning.Collector(sha,it)}
            BookArchive(c,Uri.fromFile(original),true,null,BookArchive.DescriptorSource{ParcelFileDescriptor.open(original,ParcelFileDescriptor.MODE_READ_ONLY)}).use{book->
                NexusWritingProjectionJournal(base,sha,extent,book.chapterCount(),signal).use{journal->
                    fun member(i:Int):Pair<String,java.util.zip.ZipEntry>{
                        val name=book.chapterMember(i)
                        return name to checkNotNull(zip.getEntry(name))
                    }
                    journal.verify(::member)
                    if(language!=null&&journal.file.length()>0){
                        // Rebuild only the optional language summary from
                        // already verified derived text, not source EPUB.
                        val decoder=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                        InputStreamReader(journal.file.inputStream(),decoder).use{reader->
                            scalars(reader,signal){language.consume(it,signal::throwIfCanceled)}
                        }
                    }
                    for(i in journal.next until book.chapterCount()){
                        signal.throwIfCanceled();val (name,entry)=member(i)
                        journal.append(i,entry,name,language){sink,state,checkpoint->projectMember(zip,entry,signal,sink,journal.proseOnly,state,checkpoint)}
                    }
                    val completed=journal.complete()
                    val projection=completed.getString("sha256")
                    // This final authority is small regardless of spine size.
                    // Full ordered source-member proofs stay in the private
                    // temporary projection lease, not a clipped JSON array.
                    NexusPhoneReview.save(AtomicFile(File(base,"projection.json")),JSONObject().put("originalSha256",sha)
                        .put("originalBytes",extent).put("mime","application/epub+zip").put("sha256",projection)
                        .put("bytes",completed.getLong("bytes")).put("spineProof",completed).apply{
                            language?.receipt(projection)?.let{put("latinLanguageReceipt",it)}
                        })
                }
            }
        }
    }
    fun release(c:Context,sha:String){val root=folder(c,sha);checked.remove(File(root,"ordered.txt").path);checked.remove(File(root,"spine-proofs.part").path);root.deleteRecursively()}
}
