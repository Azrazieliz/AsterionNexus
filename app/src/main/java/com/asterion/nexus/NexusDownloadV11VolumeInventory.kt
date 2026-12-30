package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.GalleryListing
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import com.asterion.nexus.NexusDownloadV11Contract.Member
import com.asterion.nexus.NexusDownloadV11Contract.Source
import com.asterion.nexus.NexusDownloadV11Contract.Work

/** One private metadata checkpoint per positively versioned child of a
 * currently reobserved complete publisher volume roster. A current parent
 * may add volumes without making separately identified unchanged child
 * revisions stale. Unversioned children are always reobserved. No original
 * archive bytes, session/browser handles or expiring media URLs are stored. */
internal class NexusDownloadV11VolumeInventory private constructor(
    private val context:Context,private val directory:File,private val authority:JSONObject,
    private val parent:String,private val currentChildren:Set<String>,private val openedAt:Long,private val stop:()->Boolean
){
    private fun active(){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Volume inventory paused")}
    private fun key(url:String)=NexusCorpusProtocol.digest(url)
    private fun entry(url:String)=AtomicFile(File(directory,key(url)+".json"))
    private fun lockKey(key:String)=NexusCorpusProtocol.digest(directory.name+"\n"+key)
    private fun lock(url:String)=lockKey(key(url))
    private fun text(row:JSONObject,key:String)=row.optString(key).takeIf{it.isNotBlank()&&it!="null"}
    private fun childBinding(source:Source,declaration:JSONObject):JSONObject?{
        val url=text(declaration,"url")?:return null
        if(url !in currentChildren||declaration.optString("sourceWorkUrl")!=parent||
            declaration.optString("relation")!="hasPart"||!GalleryListing.retainable(url))return null
        val id=text(declaration,"identifier")?:return null;val revision=text(declaration,"version")?:return null
        return JSONObject().put("schema","nexus.volume-inventory-binding/1")
            .put("parent",parent).put("parentIdentity",authority.getString("identifier"))
            .put("childUrl",url).put("childIdentity",id).put("childRevision",revision)
            .put("source",source.id).put("sourceUrl",source.url).put("sourceMethod",source.method)
            .put("sourceMetadataDigest",NexusCorpusProtocol.digest(source.metadata))
            .put("declaration",JSONObject(declaration.toString()))
    }
    private fun memberWire(m:Member)=JSONObject().put("id",m.id).put("url",m.url).put("name",m.name)
        .put("mime",m.mime).put("bytes",m.bytes?:JSONObject.NULL).put("sha",m.sha256?:JSONObject.NULL)
        .put("method",m.method).put("metadata",m.metadata).put("relativePath",m.relativePath)
        .put("destinationModule",m.destinationModule?:JSONObject.NULL)
    private fun memberRead(row:JSONObject)=Member(row.getString("id"),row.getString("url"),row.getString("name"),row.getString("mime"),
        row.optLong("bytes",-1L).takeIf{it>0},text(row,"sha"),row.getString("method"),row.getString("metadata"),
        row.getString("relativePath"),text(row,"destinationModule"))
    private fun workWire(w:Work)=JSONObject().put("id",w.id).put("sourceId",w.sourceId).put("title",w.title)
        .put("identity",w.identity).put("edition",w.edition).put("metadata",w.metadata).put("kind",w.kind)
        .put("member",memberWire(w.members.single()))
    private fun workRead(row:JSONObject)=Work(row.getString("id"),row.getString("sourceId"),"Books",row.getString("title"),
        row.getString("identity"),row.getString("edition"),listOf(memberRead(row.getJSONObject("member"))),true,
        row.getString("metadata"),row.getString("kind"))
    private fun eligible(work:Work,binding:JSONObject):Boolean{
        if(work.module!="Books"||work.sourceId!=binding.optString("source")||!work.completeInventory||
            work.members.size!=1)return false
        val facts=JSONObject(work.metadata)
        val row=facts.optJSONObject("publisherBookRevision")?:return false
        if(row.optString("schema")!="nexus.publisher-book-revision/1"||
            row.optString("identifier")!=binding.optString("childIdentity")||
            row.optString("version")!=binding.optString("childRevision")||work.edition!=row.optString("version")||
            !AdaptiveProviderUrl.sameSelection(row.optString("workUrl"),binding.optString("childUrl"))||
            !AdaptiveProviderUrl.sameSelection(facts.optString("workUrl"),binding.optString("childUrl")))return false
        val member=work.members.single()
        if(member.method !in setOf("direct","web-refresh")||!GalleryListing.retainable(member.url)||
            member.name.substringAfterLast('.',"").lowercase() !in setOf("epub","zip","cbz"))return false
        val data=JSONObject(member.metadata)
        val sourcePage=text(data,"sourcePage")?:return false
        return GalleryListing.retainable(sourcePage)&&AdaptiveProviderUrl.samePublisher(binding.getString("childUrl"),sourcePage)&&
            data.optJSONObject("browserBlob")==null
    }
    fun read(source:Source,declaration:JSONObject):Work?{
        active();val binding=childBinding(source,declaration)?:return null
        val url=binding.getString("childUrl")
        return NexusPublicationLock.withObjectLock(context.filesDir,"v11-volume-inventory",lock(url),stop){
            val record=runCatching{JSONObject(entry(url).readFully().toString(Charsets.UTF_8))}.getOrNull()
                ?:return@withObjectLock null
            runCatching{
                val raw=record.getString("payload")
                require(record.getString("sha256")==NexusCorpusProtocol.digest(raw))
                val payload=JSONObject(raw)
                require(NexusCorpusProtocol.same(payload.getJSONObject("binding"),binding)&&
                    payload.getString("observedParentRevision").isNotBlank())
                workRead(payload.getJSONObject("work")).takeIf{eligible(it,binding)}
            }.getOrNull()
        }
    }
    fun write(source:Source,declaration:JSONObject,work:Work){
        active();val binding=childBinding(source,declaration)?:return
        if(!eligible(work,binding))return
        val url=binding.getString("childUrl")
        val payload=JSONObject().put("binding",binding).put("observedParentRevision",authority.getString("version"))
            .put("savedAt",System.currentTimeMillis()).put("work",workWire(work)).toString()
        val raw=JSONObject().put("payload",payload).put("sha256",NexusCorpusProtocol.digest(payload)).toString().toByteArray(Charsets.UTF_8)
        if(!directory.isDirectory&&!directory.mkdirs()&&!directory.isDirectory||directory.usableSpace<raw.size)return
        NexusPublicationLock.withObjectLock(context.filesDir,"v11-volume-inventory",lock(url),stop){
            val target=entry(url)
            val out=try{target.startWrite()}catch(e:IOException){return@withObjectLock}
            try{out.write(raw);target.finishWrite(out)}
            catch(e:IOException){target.failWrite(out)}
            catch(t:Throwable){target.failWrite(out);throw t}
        }
    }
    fun finish(){
        // Only the independently complete current parent roster can retire
        // prior metadata for removed child URLs. Never touch source stages.
        val keys=currentChildren.map(::key).toHashSet()
        directory.listFiles()?.forEach{file->
            active()
            val base=file.name.removeSuffix(".bak").removeSuffix(".new").removeSuffix(".json")
            if(base.matches(Regex("[0-9a-f]{64}"))&&base !in keys){
                NexusPublicationLock.withObjectLock(context.filesDir,"v11-volume-inventory",lockKey(base),stop){
                    val candidate=AtomicFile(File(directory,base+".json"))
                    val saved=runCatching{
                        val row=JSONObject(candidate.readFully().toString(Charsets.UTF_8))
                        val payload=row.getString("payload")
                        require(row.getString("sha256")==NexusCorpusProtocol.digest(payload))
                        JSONObject(payload).getLong("savedAt")
                    }.getOrNull()
                    // Do not retire a concurrently newer observation just
                    // because this older parent scan did not include it.
                    if(saved==null||saved<openedAt)candidate.delete()
                }
            }
        }
    }
    companion object{
        fun open(context:Context,source:Source,metadata:JSONObject,parent:String,children:List<JSONObject>,stop:()->Boolean):NexusDownloadV11VolumeInventory?{
            val authority=metadata.optJSONObject("publisherBookRevision")?:return null
            if(authority.optString("schema")!="nexus.publisher-book-revision/1"||
                authority.optString("identifier").isBlank()||authority.optString("version").isBlank()||
                !AdaptiveProviderUrl.sameSelection(parent,authority.optString("workUrl"))||!GalleryListing.retainable(parent))return null
            val addresses=children.map{it.optString("url")}.toSet()
            if(addresses.size!=children.size||addresses.any{!GalleryListing.retainable(it)})return null
            val key=NexusCorpusProtocol.digest(source.id+"\n"+source.url+"\n"+parent+"\n"+authority.getString("identifier"))
            val directory=File(File(context.noBackupFilesDir,"nexus-v11-volume-inventories"),key)
            return NexusDownloadV11VolumeInventory(context,directory,JSONObject(authority.toString()),parent,addresses,System.currentTimeMillis(),stop)
        }
    }
}
