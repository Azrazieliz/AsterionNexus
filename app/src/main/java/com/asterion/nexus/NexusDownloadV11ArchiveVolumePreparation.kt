package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.InterruptedIOException
import java.security.MessageDigest

/** A completed volume comparison survives another volume being interrupted.
 * The receipt is a private staging checkpoint, never publication authority.
 * Exact input and output content must be reobserved before reuse. */
internal object NexusDownloadV11ArchiveVolumePreparation{
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Volume preparation paused")}
    private fun evidence(file:File,stop:()->Boolean):JSONObject{
        require(file.isFile&&file.length()>0)
        val size=file.length();val hash=MessageDigest.getInstance("SHA-256");val buffer=ByteArray(128*1024);var bytes=0L
        file.inputStream().buffered().use{input->while(true){
            active(stop);val n=input.read(buffer);if(n<0)break;require(n>0&&n<=size-bytes)
            hash.update(buffer,0,n);bytes+=n
        }}
        require(bytes==size&&file.length()==size)
        return JSONObject().put("bytes",bytes).put("sha256",hash.digest().joinToString(""){"%02x".format(it.toInt()and 255)})
    }
    fun select(context:Context,original:File,english:File,written:Boolean,directory:File,identity:String,
               stop:()->Boolean,title:String):NexusDownloadV11ArchiveChapters.Selection{
        require(identity.matches(Regex("[0-9a-f]{64}")))
        val root=directory.canonicalFile
        // The acquisition caller already fences both stage paths to its work workspace.
        // A prior exact member can legitimately live in an earlier group directory.
        require(original.isFile&&english.isFile)
        val originalProof=evidence(original,stop);val englishProof=evidence(english,stop)
        val binding=JSONObject().put("schema","nexus.archive-volume-preparation/1").put("identity",identity)
            .put("original",originalProof).put("english",englishProof).put("written",written).put("title",title)
        val marker=AtomicFile(File(root,"physical-volume-"+identity+".json"))
        val digest=NexusCorpusProtocol.digest(binding.toString())
        fun actual(kind:String):File=when(kind){
            "original"->original
            "english"->english
            "composed"->File(root,"archive-composition-"+digest+(if(written)".epub"else ".zip"))
            else->throw IllegalArgumentException("Unknown prepared archive source")
        }
        if(marker.baseFile.isFile||File(marker.baseFile.path+".bak").isFile){
            val current=try{JSONObject(marker.openRead().bufferedReader().use{it.readText()})}catch(e:Exception){active(stop);null}
            if(current!=null&&NexusCorpusProtocol.same(current.optJSONObject("binding")?:JSONObject(),binding)){
                try{
                    val selected=actual(current.getString("kind"))
                    val retained=evidence(selected,stop)
                    val comparison=current.getJSONObject("comparison")
                    if(comparison.optString("schema")=="nexus.archive-chapter-comparison/1"&&
                        NexusCorpusProtocol.same(retained,current.getJSONObject("output")))
                        return NexusDownloadV11ArchiveChapters.Selection(selected,comparison)
                }catch(e:InterruptedIOException){throw e}catch(e:Exception){active(stop)}
            }
        }
        val selected=NexusDownloadV11ArchiveChapters.select(context,original,english,written,root,digest,stop,title)
        val kind=when(selected.file.canonicalFile){original.canonicalFile->"original";english.canonicalFile->"english"
            else->"composed"}
        require(selected.file.canonicalFile==actual(kind).canonicalFile)
        val output=evidence(selected.file,stop)
        active(stop)
        val receipt=JSONObject().put("binding",binding).put("kind",kind).put("output",output).put("comparison",selected.proof)
        val stream=marker.startWrite()
        try{stream.write(receipt.toString().toByteArray(Charsets.UTF_8));marker.finishWrite(stream)}
        catch(t:Throwable){marker.failWrite(stream);throw t}
        return selected
    }
}
