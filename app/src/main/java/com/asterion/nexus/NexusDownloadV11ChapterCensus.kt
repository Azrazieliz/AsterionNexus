package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import com.azrael.galleryflow.AdaptiveProviderEngine
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.GalleryListing
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException

/** One atomic revision-fenced chapter index page, rather than rewriting
 * every earlier chapter at every page. The actual root is always fetched
 * by the caller and cached continuation pages require its same exact
 * independently observed whole-title witness. */
internal class NexusDownloadV11ChapterCensus private constructor(
    private val directory:File,private val title:String,private val binding:String,
    private val rootDigest:String,private val authority:NexusDownloadV11WorkPages.Authority,
    private val stop:()->Boolean,
    private val indexAddress:(String,String)->Boolean,
    private val chapterAddress:(String,String)->Boolean,
    private val samePage:(String,String)->Boolean
){
    data class Page(val window:NexusDownloadV11AdaptiveBook.Window,val continuation:AdaptiveProviderEngine.Continuation)
    private var invalid=false
    private val touched=linkedSetOf<String>()
    private fun active(){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Title census paused")}
    private fun key(address:String)=NexusCorpusProtocol.digest(address)
    private fun file(address:String)=AtomicFile(File(directory,key(address)+".json"))
    private fun valid(address:String,p:Page):Boolean=
        GalleryListing.retainable(address)&&indexAddress(title,address)&&
            p.window.chapters.isNotEmpty()&&p.window.chapters.all{ch->GalleryListing.retainable(ch.url)&&
                chapterAddress(title,ch.url)&&!samePage(title,ch.url)&&
                ch.number.isFinite()&&ch.number>=0}&&p.window.expected?.let{it>0}!=false&&
            !p.continuation.blocked&&p.continuation.address?.let{next->GalleryListing.retainable(next)&&
                indexAddress(title,next)&&!samePage(next,address)}!=false
    fun read(address:String):Page?{
        active();if(invalid)return null
        val record=runCatching{JSONObject(file(address).readFully().toString(Charsets.UTF_8))}.getOrNull()?:return null
        val result=runCatching{
            val raw=record.getString("payload")
            require(record.getString("sha256")==NexusCorpusProtocol.digest(raw))
            val payload=JSONObject(raw)
            require(payload.getString("binding")==binding&&payload.getString("rootDigest")==rootDigest&&
                payload.getString("identifier")==authority.identifier&&payload.getString("version")==authority.version&&
                payload.getString("address")==address)
            decode(payload.getJSONObject("observation")).takeIf{valid(address,it)}
        }.getOrNull()
        if(result!=null)touched+=key(address)
        return result
    }
    fun write(address:String,window:NexusDownloadV11AdaptiveBook.Window,continuation:AdaptiveProviderEngine.Continuation){
        active();if(invalid||!valid(address,Page(window,continuation)))return
        val raw=JSONObject().put("binding",binding).put("rootDigest",rootDigest)
            .put("identifier",authority.identifier).put("version",authority.version).put("address",address)
            .put("observation",wire(window,continuation)).toString()
        val bytes=JSONObject().put("payload",raw).put("sha256",NexusCorpusProtocol.digest(raw)).toString().toByteArray(Charsets.UTF_8)
        if(directory.usableSpace<bytes.size.toLong())return
        val target=file(address)
        val out=try{target.startWrite()}catch(e:IOException){return}
        try{out.write(bytes);target.finishWrite(out);touched+=key(address)}
        catch(e:IOException){target.failWrite(out)}
        catch(t:Throwable){target.failWrite(out);throw t}
    }
    fun invalidate(){invalid=true;removePages(emptySet())}
    fun finish(){if(!invalid)removePages(touched)}
    private fun removePages(keep:Set<String>){
        directory.listFiles()?.forEach{file->
            val base=file.name.removeSuffix(".bak").removeSuffix(".new").removeSuffix(".json")
            if(base.matches(Regex("[0-9a-f]{64}"))&&base !in keep)AtomicFile(File(directory,base+".json")).delete()
        }
    }
    companion object{
        private fun wire(window:NexusDownloadV11AdaptiveBook.Window,continuation:AdaptiveProviderEngine.Continuation)=JSONObject()
            .put("chapters",JSONArray(window.chapters.map{it.wire()})).put("expected",window.expected?:JSONObject.NULL)
            .put("declaredFull",window.declaredFull).put("editionRevision",window.editionRevision?:JSONObject.NULL)
            .put("next",continuation.address?:JSONObject.NULL).put("blocked",continuation.blocked).put("explicitEnd",continuation.explicitEnd)
        private fun decode(row:JSONObject):Page{
            val chapters=row.getJSONArray("chapters").let{a->List(a.length()){NexusDownloadV11AdaptiveBook.unpack(a.getJSONObject(it))}}
            fun text(key:String)=row.optString(key).takeIf{it.isNotBlank()&&it!="null"}
            return Page(NexusDownloadV11AdaptiveBook.Window(chapters,row.optLong("expected",-1L).takeIf{it>0},
                row.getBoolean("declaredFull"),text("editionRevision")),
                AdaptiveProviderEngine.Continuation(text("next"),row.getBoolean("blocked"),row.getBoolean("explicitEnd")))
        }
        fun open(c:Context,binding:String,title:String,authority:NexusDownloadV11WorkPages.Authority,
                 window:NexusDownloadV11AdaptiveBook.Window,continuation:AdaptiveProviderEngine.Continuation,
                 stop:()->Boolean,
                 indexAddress:(String,String)->Boolean={root,next->AdaptiveProviderEngine.paginationSibling(root,next)},
                 chapterAddress:(String,String)->Boolean=AdaptiveProviderUrl::samePublisher,
                 samePage:(String,String)->Boolean=AdaptiveProviderUrl::sameSelection):NexusDownloadV11ChapterCensus?{
            if(!binding.matches(Regex("[0-9a-f]{64}"))||authority.identifier.isBlank()||authority.version.isBlank())return null
            val directory=File(c.noBackupFilesDir,"nexus-written-chapter-pages/"+binding)
            if(!directory.isDirectory&&!directory.mkdirs()&&!directory.isDirectory)return null
            val rootDigest=NexusCorpusProtocol.digest(JSONObject().put("title",title).put("identifier",authority.identifier)
                .put("version",authority.version).put("root",wire(window,continuation)).toString())
            val frontier=NexusDownloadV11ChapterCensus(directory,title,binding,rootDigest,authority,stop,indexAddress,chapterAddress,samePage)
            frontier.active()
            val marker=AtomicFile(File(directory,"root.json"))
            val current=runCatching{JSONObject(marker.readFully().toString(Charsets.UTF_8)).getString("digest")}.getOrNull()
            if(current!=rootDigest){
                frontier.invalidate();frontier.invalid=false
                val stream=try{marker.startWrite()}catch(e:IOException){return null}
                try{stream.write(JSONObject().put("digest",rootDigest).toString().toByteArray());marker.finishWrite(stream)}
                catch(e:IOException){marker.failWrite(stream);return null}
                catch(t:Throwable){marker.failWrite(stream);throw t}
            }
            return frontier
        }
    }
}
