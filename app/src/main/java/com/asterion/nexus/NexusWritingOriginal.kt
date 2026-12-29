package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.util.AtomicFile
import com.openlocal.office.core.BookArchive
import org.jsoup.Jsoup
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.zip.ZipFile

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
    private fun folder(c:Context,sha:String)=File(c.noBackupFilesDir.canonicalFile,"nexus-writing-originals/$sha").also{require(p.sha.matches(sha)&&it.canonicalFile==it&&(it.isDirectory||it.mkdirs()))}
    fun retained(c:Context,sha:String,extent:Long,mime:String,signal:CancellationSignal):Projection?{
        val base=folder(c,sha);val index=NexusPhoneReview.load(AtomicFile(File(base,"projection.json")))?:return null
        require(index.getString("originalSha256")==sha&&index.getLong("originalBytes")==extent&&index.getString("mime")==mime)
        val projection=Projection(File(base,"ordered.txt"),index.getString("sha256"),index.getLong("bytes"),index.optJSONObject("latinLanguageReceipt"))
        verify(projection,signal)
        return projection
    }
    fun prepare(c:Context,sha:String,extent:Long,mime:String,signal:CancellationSignal,receive:(File)->Unit):Projection{
        retained(c,sha,extent,mime,signal)?.let{return it}
        val base=folder(c,sha);val original=File(base,"original.part");val scratch=File(base,"ordered.part")
        try{
            require(extent<=NexusPhoneBudget.spendable(base)){"Free storage to read this exact written original."}
            receive(original);require(NexusOriginalStore.matches(original,extent,sha){signal.throwIfCanceled()})
            val segments=JSONArray();val hash=MessageDigest.getInstance("SHA-256");var bytes=0L
            var language:NexusLatinLanguageLearning.Collector?=null
            FileOutputStream(scratch).use{out->
                fun emit(raw:ByteArray){signal.throwIfCanceled();require(raw.size.toLong()<=NexusPhoneBudget.spendable(base));out.write(raw);hash.update(raw);bytes+=raw.size}
                if(mime=="application/epub+zip"){
                    ZipFile(original).use{zip->
                        language=NexusLatinLanguageLearning.witness(c,zip,sha,signal)?.let{NexusLatinLanguageLearning.Collector(sha,it)}
                        BookArchive(c,Uri.fromFile(original),true,null,BookArchive.DescriptorSource{ParcelFileDescriptor.open(original,ParcelFileDescriptor.MODE_READ_ONLY)}).use{book->
                        for(i in 0 until book.chapterCount()){
                            signal.throwIfCanceled();val member=book.chapterMember(i);val entry=checkNotNull(zip.getEntry(member))
                            val raw=zip.getInputStream(entry).use{NexusEpubSourceSlices.markup(entry,member,entry.size,entry.crc,null,it,{signal.isCanceled})}
                            val sourceHash=p.hex(MessageDigest.getInstance("SHA-256").digest(raw))
                            val doc=Jsoup.parse(String(raw,Charsets.UTF_8));doc.select("script,style,svg,noscript").remove()
                            val text=doc.body().wholeText();val literal=p.utf8(text)
                            if(literal.isNotEmpty()){
                                if(bytes>0){emit(p.utf8("\n\n"));language?.consume("\n\n",signal::throwIfCanceled)}
                                language?.consume(text,signal::throwIfCanceled)
                                val start=bytes;emit(literal);segments.put(JSONObject().put("chapter",i).put("member",member).put("memberSha256",sourceHash).put("offset",start).put("bytes",literal.size).put("literalSha256",p.digest(text)))
                            }
                        }
                    }}
                }else{
                    // Validate UTF-8 rather than quietly substitute damaged characters.
                    val decoder=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    InputStreamReader(original.inputStream(),decoder).use{reader->val block=CharArray(8192);var carry="";while(true){
                        signal.throwIfCanceled();val count=reader.read(block);if(count<0)break
                        val text=carry+String(block,0,count);val cut=if(text.lastOrNull()?.isHighSurrogate()==true)text.length-1 else text.length
                        emit(p.utf8(text.substring(0,cut)));carry=text.substring(cut)
                    };require(carry.isEmpty())}
                }
                out.fd.sync()
            }
            require(bytes>1){"This written original contains no usable text continuation."}
            val projection=p.hex(hash.digest());val final=File(base,"ordered.txt")
            java.nio.file.Files.move(scratch.toPath(),final.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            NexusPhoneReview.save(AtomicFile(File(base,"projection.json")),JSONObject().put("originalSha256",sha).put("originalBytes",extent).put("mime",mime).put("sha256",projection).put("bytes",bytes).put("chapters",segments).apply{
                language?.receipt(projection)?.let{put("latinLanguageReceipt",it)}
            })
            return checkNotNull(retained(c,sha,extent,mime,signal))
        }finally{original.delete();scratch.delete()}
    }
    fun release(c:Context,sha:String){val root=folder(c,sha);checked.remove(File(root,"ordered.txt").path);root.deleteRecursively()}
}
