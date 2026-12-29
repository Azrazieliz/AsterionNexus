package com.azrael.pixivdumpsync

import android.content.Context
import android.os.Build
import android.util.AtomicFile
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.security.MessageDigest
import java.util.Locale

/** Durable derived-page and final-edition checkpoints. No source PDF copy.
 * A page is reused only after checking its exact source/engine binding and
 * its persisted image digest. Once the final edition is validated, only
 * that edition is retained until its registry handoff succeeds. */
internal class NexusPdfEditionJournal private constructor(
    val dir:File,val sourceSha:String,val sourceBytes:Long,val format:String,
    private val binding:String,private val handle:RandomAccessFile,private val lock:FileLock
):Closeable{
    val edition=File(dir,if(format=="EPUB")"edition.epub" else "edition.zip")
    val building=File(dir,"edition.part")
    private val receipt=AtomicFile(File(dir,"edition.json"))
    private fun pageRecord(number:Int)=AtomicFile(File(dir,"page-"+number+".json"))
    fun image(number:Int)=File(dir,if(format=="EPUB")"page-"+number+".png" else "%06d.webp".format(Locale.ROOT,number))
    private fun json(f:AtomicFile):JSONObject?=try{JSONObject(f.readFully().toString(Charsets.UTF_8))}
        catch(_:java.io.FileNotFoundException){null}catch(_:org.json.JSONException){null}
    private fun write(f:AtomicFile,value:JSONObject){
        val out=f.startWrite()
        try{out.write(value.toString().toByteArray(Charsets.UTF_8));f.finishWrite(out)}
        catch(e:Exception){f.failWrite(out);throw e}
    }
    fun recoverPage(number:Int,count:Int,check:()->Unit):JSONObject?{
        val row=json(pageRecord(number))?:return null
        val file=image(number)
        if(row.optString("binding")!=binding||row.optInt("page")!=number||row.optInt("pageCount")!=count||
            row.optLong("imageBytes",-1)!=file.length()||!file.isFile||file.length()<=0||
            row.optString("image")!=file.name||row.optJSONArray("text")==null||
            row.optString("imageSha256")!=sha(file,check))return null
        return row
    }
    fun retainPage(number:Int,count:Int,value:JSONObject,check:()->Unit):JSONObject{
        val file=image(number)
        require(file.isFile&&file.length()>0)
        val row=value.put("binding",binding).put("pageCount",count).put("page",number)
            .put("image",file.name).put("imageBytes",file.length()).put("imageSha256",sha(file,check))
        write(pageRecord(number),row);return row
    }
    fun recoverEdition(check:()->Unit):String?{
        val row=json(receipt)?:return null
        if(row.optString("binding")!=binding||!edition.isFile||edition.length()<=0||
            row.optLong("bytes",-1)!=edition.length()||row.optInt("pages")<=0)return null
        val actual=sha(edition,check)
        if(actual!=row.optString("sha"))return null
        clearPages()
        return actual
    }
    fun installEdition(pages:Int,sha:String){
        require(building.isFile&&building.length()>0&&pages>0)
        if(!building.renameTo(edition))throw IOException("Cannot retain converted PDF edition")
        write(receipt,JSONObject().put("binding",binding).put("bytes",edition.length()).put("pages",pages).put("sha",sha))
        clearPages()
    }
    fun clearPages(){
        dir.listFiles()?.filter{it.name.matches(Regex("(?:page-[0-9]+\\.(?:png|json)(?:\\.(?:new|bak|part))?|[0-9]+\\.webp(?:\\.part)?)"))}
            ?.forEach{it.delete()}
    }
    fun accepted(){receipt.delete();edition.delete();building.delete();clearPages()}
    override fun close(){try{lock.release()}finally{handle.close()}}
    companion object{
        fun sha(file:File,check:()->Unit):String{
            val digest=MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use{input->
                val buffer=ByteArray(128*1024)
                while(true){check();val n=input.read(buffer);if(n<0)break;if(n>0)digest.update(buffer,0,n)}
            }
            return digest.digest().joinToString(""){"%02x".format(Locale.ROOT,it)}
        }
        fun open(c:Context,sourceSha:String,extent:Long,format:String,title:String,privateRoot:File?=null,publicationRaster:Boolean=false):NexusPdfEditionJournal{
            require(sourceSha.matches(Regex("[0-9a-f]{64}"))&&extent>0&&format in setOf("EPUB","ZIP"))
            val root=privateRoot?.let{File(it,"pdf-render-checkpoint")}?:File(c.noBackupFilesDir,"nexus-pdf-edition-checkpoints")
            val locks=File(root,"locks")
            require(locks.isDirectory||locks.mkdirs()){"PDF checkpoint storage unavailable"}
            val key=MessageDigest.getInstance("SHA-256").digest(
                (sourceSha+"|"+extent+"|"+format+"|"+title+(if(publicationRaster)"|english-native-or-300dpi-v2" else "")).toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(Locale.ROOT,it)}
            val binding=(if(publicationRaster)"english-native-or-300dpi-v2:" else if(format=="EPUB")"pdf-pages-v3-ocr-secondary:" else "pdf-pages-v2:")+Build.VERSION.SDK_INT+":"+key
            val handle=RandomAccessFile(File(locks,key.take(4)+".lock"),"rw")
            try{
                val lock=try{handle.channel.tryLock()}catch(_:OverlappingFileLockException){null}
                    ?:throw IOException("This PDF edition is already being prepared")
                try{
                    val dir=File(root,key)
                    require(dir.isDirectory||dir.mkdirs()){"PDF checkpoint directory unavailable"}
                    return NexusPdfEditionJournal(dir,sourceSha,extent,format,binding,handle,lock)
                }catch(e:Throwable){lock.release();throw e}
            }catch(e:Throwable){handle.close();throw e}
        }
    }
}
