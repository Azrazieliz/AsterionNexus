package com.asterion.nexus

import android.util.AtomicFile
import org.json.JSONObject
import java.io.*
import java.util.GregorianCalendar
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** A format adapter has already reopened the complete, independent draft.
 * Pin those bytes before the private atomic transfer. A restart between
 * transfer, Registry link and queue update rejoins the same digest; a path,
 * revision string or file size by itself is never a completion receipt. */
internal object NexusDraftHandoff {
    data class Receipt(val location:Long,val length:Long,val digest:String,val parts:Int,
                       val replaced:Int,val unresolved:Int) {
        fun review(comic:Boolean)=if(comic)
            "Lettering draft: "+replaced+" bubbles replaced; "+unresolved+" unresolved records; visual review required"
        else "English draft; native fidelity and layout QA pending"
    }

    private fun record(work:File)=AtomicFile(File(work,"publication.json"))

    fun retained(work:File,sha:String,revision:String,mime:String,language:String,parts:Int):Receipt? {
        if(parts<=0)return null
        val file=try{record(work).openRead()}catch(_:FileNotFoundException){return null}
        val proof=file.use {
            check(it.channel.size() in 1L..65536L){"Invalid draft delivery record"}
            JSONObject(String(it.readBytes(),Charsets.UTF_8))
        }
        val result=Receipt(proof.getLong("location"),proof.getLong("bytes"),proof.getString("sha256"),
            proof.getInt("parts"),proof.getInt("replaced"),proof.getInt("unresolved"))
        check(proof.getString("schema")=="nexus.draft-handoff/1" && proof.getString("source")==sha &&
            proof.getString("revision")==revision && proof.getString("language")==language &&
            proof.getString("mime")==mime && result.parts==parts && result.location>0 && result.length>0 &&
            result.digest.matches(Regex("[0-9a-f]{64}")) && result.digest!=sha &&
            result.replaced>=0 && result.unresolved>=0){"Draft delivery changed. Prepare a fresh draft from the original."}
        return result
    }

    fun seal(work:File,output:File,item:NexusRegistry.Item,revision:String,language:String,
             parts:Int,stop:()->Boolean):Receipt {
        val comic=NexusComicEdition.supports(item.mime)
        val length=output.length()
        check(parts>0 && length>0 && output.parentFile==work && output.canonicalFile==output.absoluteFile)
        val report=if(comic)ZipFile(output).use{zip->
            checkNotNull(NexusComicArchiveReport.read(zip,stop)).also{
                check(it.source==item.sha256 && it.revision==revision && it.count==parts)
            }
        }else null
        val hash=output.inputStream().use{NexusTranslationCheckpoint.sha(it,stop)}
        check(hash!=item.sha256 && output.length()==length){"Draft has no independent verified bytes"}
        if(stop())throw InterruptedException()
        val bytes=JSONObject().put("schema","nexus.draft-handoff/1")
            .put("source",item.sha256).put("location",item.locationId).put("revision",revision)
            .put("mime",item.mime).put("language",language).put("parts",parts)
            .put("bytes",length).put("sha256",hash)
            .put("replaced",report?.replaced?:0).put("unresolved",report?.unresolved?:0)
            .toString().toByteArray(Charsets.UTF_8)
        check(bytes.size<=65536)
        val target=record(work)
        val stream=target.startWrite()
        try{stream.write(bytes);target.finishWrite(stream)}
        catch(error:Throwable){target.failWrite(stream);throw error}
        val saved=checkNotNull(retained(work,item.sha256,revision,item.mime,language,parts))
        check(saved==Receipt(item.locationId,length,hash,parts,report?.replaced?:0,report?.unresolved?:0))
        return saved
    }

    /** A representable local DOS timestamp keeps ZIP retries stable without
     * introducing a UTC extra field on the required first EPUB mimetype. */
    fun entry(name:String)=ZipEntry(name).apply {
        time=GregorianCalendar(2000,0,1,12,0,0).timeInMillis
    }

    /** Account actual bytes including ZIP directory and compressor overhead.
     * Retained parts are already charged to the volume. Do not reserve a
     * second full-size output just to publish the verified private file. */
    fun limited(out:FileOutputStream,work:File,stop:()->Boolean):OutputStream=object:OutputStream() {
        private var remaining=0L
        private fun checkRoom(bytes:Int) {
            if(bytes>remaining){
                if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Draft assembly paused")
                remaining=minOf(maxOf(bytes.toLong(),1024L*1024),NexusPhoneBudget.spendable(work))
                if(bytes>remaining)throw IOException("More free storage is needed to assemble the draft. Checkpoints retained.")
            }
            remaining-=bytes
        }
        override fun write(b:Int){checkRoom(1);out.write(b)}
        override fun write(b:ByteArray,off:Int,len:Int){checkRoom(len);out.write(b,off,len)}
        override fun flush()=out.flush()
        override fun close()=out.close()
    }

    fun archive(output:File,stop:()->Boolean)=ZipOutputStream(BufferedOutputStream(
        limited(FileOutputStream(output),checkNotNull(output.parentFile),stop),65536))
}
