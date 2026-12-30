package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.GalleryListing
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import java.io.File
import java.io.IOException

/** Durable intermediate metadata for one selected work. A current first
 * page must independently retain the same publisher work identity/revision
 * and first member observation. Each later reusable page must independently
 * attest that same whole-work revision; a page-local version is insufficient.
 * No browser object or downloaded original is retained here. */
internal class NexusDownloadV11WorkPages(
    private val context:Context,private val binding:String,private val root:String,
    private val authority:Authority,private val stop:()->Boolean
){
    data class Authority(val identifier:String,val version:String)
    data class Page(val address:String,val rows:List<NexusDownloadV11Web.Candidate>,val next:String?,
                    val cursorKey:String?,val explicitEnd:Boolean)
    private val directory=File(context.noBackupFilesDir,"nexus-v11-work-pages")
    private fun key(address:String)=NexusCorpusProtocol.digest(binding+"\n"+address)
    private fun file(address:String)=AtomicFile(File(directory,key(address)+".json"))
    private fun text(row:JSONObject,k:String)=row.optString(k).takeIf{it.isNotBlank()&&it!="null"}
    private fun long(row:JSONObject,k:String)=row.optLong(k,-1L).takeIf{it>0}
    private fun int(row:JSONObject,k:String)=row.optInt(k,-1).takeIf{it>0}
    private fun double(row:JSONObject,k:String)=row.optDouble(k).takeIf{it.isFinite()&&it>0}
    private fun wire(c:NexusDownloadV11Web.Candidate)=JSONObject().put("locator",c.locator).put("key",c.key)
        .put("mime",c.mime).put("sourcePage",c.sourcePage).put("bytes",c.bytes).put("sha",c.sha)
        .put("label",c.label).put("role",c.role).put("language",c.language).put("duration",c.duration)
        .put("relativePath",c.relativePath).put("volumeOrdinal",c.volumeOrdinal).put("version",c.version)
        .put("resourceIdentity",c.resourceIdentity).put("requiredRelativePath",c.requiredRelativePath)
        .put("width",c.width).put("height",c.height).put("observedTag",c.observedTag).put("audioFacts",c.audioFacts)
        .put("languageAttested",c.languageAttested).put("languageConflict",c.languageConflict)
    private fun decode(o:JSONObject)=NexusDownloadV11Web.Candidate(o.getString("locator"),o.getString("key"),
        o.getString("mime"),o.getString("sourcePage"),long(o,"bytes"),text(o,"sha"),text(o,"label"),text(o,"role"),
        text(o,"language"),double(o,"duration"),text(o,"relativePath"),int(o,"volumeOrdinal"),text(o,"version"),
        text(o,"resourceIdentity"),o.getBoolean("requiredRelativePath"),int(o,"width"),int(o,"height"),
        text(o,"observedTag"),text(o,"audioFacts"),o.getBoolean("languageAttested"),o.getBoolean("languageConflict"))
    private fun admissible(c:NexusDownloadV11Web.Candidate)=c.browserBlob==null&&GalleryListing.retainable(c.locator)&&
        GalleryListing.retainable(c.sourcePage)&&AdaptiveProviderUrl.samePublisher(root,c.sourcePage)&&
        c.key.isNotBlank()&&c.mime.isNotBlank()
    private fun inspector(address:String,payload:JSONObject):Page?=runCatching{
        require(payload.getString("binding")==binding&&payload.getString("address")==address&&
            payload.getString("identifier")==authority.identifier&&payload.getString("version")==authority.version)
        val rows=payload.getJSONArray("rows").let{a->List(a.length()){decode(a.getJSONObject(it))}}
        require(rows.isNotEmpty()&&rows.all(::admissible))
        val next=text(payload,"next")
        require(next==null&&payload.getBoolean("explicitEnd")||next!=null&&GalleryListing.retainable(next)&&
            AdaptiveProviderUrl.samePublisher(root,next)&&!AdaptiveProviderUrl.sameSelection(address,next))
        Page(address,rows,next,text(payload,"cursorKey"),payload.getBoolean("explicitEnd"))
    }.getOrNull()
    fun read(address:String):Page?=NexusPublicationLock.withObjectLock(context.filesDir,"v11-work-page",key(address),stop){
        val sealed=runCatching{JSONObject(file(address).readFully().toString(Charsets.UTF_8))}.getOrNull()
            ?:return@withObjectLock null
        val payload=sealed.optString("payload")
        if(sealed.optString("sha256")!=NexusCorpusProtocol.digest(payload))return@withObjectLock null
        runCatching{JSONObject(payload)}.getOrNull()?.let{inspector(address,it)}
    }
    fun write(doc:Document,rows:List<NexusDownloadV11Web.Candidate>,next:String?,cursorKey:String?,explicitEnd:Boolean,
              selected:List<JSONObject>){
        val address=doc.location()
        if(rows.isEmpty()||rows.any{!admissible(it)}||next==null&&!explicitEnd||
            !witness(doc,root,authority,selected))return
        val payload=JSONObject().put("binding",binding).put("address",address).put("identifier",authority.identifier)
            .put("version",authority.version).put("rows",JSONArray(rows.map(::wire)))
            .put("next",next).put("cursorKey",cursorKey).put("explicitEnd",explicitEnd)
        if(inspector(address,payload)==null)return
        if(!directory.isDirectory&&!directory.mkdirs()&&!directory.isDirectory)return
        val raw=payload.toString()
        val record=JSONObject().put("payload",raw).put("sha256",NexusCorpusProtocol.digest(raw)).toString()
        val bytes=record.toByteArray(Charsets.UTF_8)
        if(directory.usableSpace<bytes.size.toLong())return // optional metadata cannot stop the actual work
        NexusPublicationLock.withObjectLock(context.filesDir,"v11-work-page",key(address),stop){
            val target=file(address)
            val out=try{target.startWrite()}catch(e:IOException){return@withObjectLock}
            try{out.write(bytes);target.finishWrite(out)}
            catch(e:IOException){target.failWrite(out)}
            catch(t:Throwable){target.failWrite(out);throw t}
        }
    }
    fun release(addresses:Collection<String>){
        for(address in addresses)NexusPublicationLock.withObjectLock(context.filesDir,"v11-work-page",key(address),stop){file(address).delete()}
    }
    /** Each dynamic viewport contributes only newly observed original
     * descriptors. The frame key includes the actual current physical scope
     * and exact freshly observed first viewport; every retained page still
     * needs the independently witnessed whole-work revision. */
    data class ScrollPrefix(val rows:List<NexusDownloadV11Web.Candidate>,val next:Long)
    fun qualifies(doc:Document,selected:List<JSONObject>)=witness(doc,root,authority,selected)
    private fun scrollAddress(address:String,scope:String,index:Long)="scroll\n"+address+"\n"+scope+"\n"+index
    fun readScroll(address:String,scope:String):ScrollPrefix{
        val rows=mutableListOf<NexusDownloadV11Web.Candidate>()
        var at=0L
        while(!stop()){
            val k=scrollAddress(address,scope,at)
            val saved=NexusPublicationLock.withObjectLock(context.filesDir,"v11-work-page",key(k),stop){
                runCatching{
                    val sealed=JSONObject(file(k).readFully().toString(Charsets.UTF_8))
                    val raw=sealed.getString("payload")
                    require(sealed.getString("sha256")==NexusCorpusProtocol.digest(raw))
                    val row=JSONObject(raw)
                    require(row.getString("binding")==binding&&row.getString("address")==address&&
                        row.getString("scope")==scope&&row.getLong("index")==at)
                    val found=row.getJSONArray("rows").let{a->List(a.length()){decode(a.getJSONObject(it))}}
                    require(found.isNotEmpty()&&found.all(::admissible))
                    found
                }.getOrNull()
            }?:break
            rows+=saved;at=Math.addExact(at,1L)
        }
        return ScrollPrefix(rows,at)
    }
    fun writeScroll(doc:Document,scope:String,index:Long,rows:List<NexusDownloadV11Web.Candidate>,selected:List<JSONObject>):Boolean{
        if(rows.isEmpty()||rows.any{!admissible(it)}||!qualifies(doc,selected))return false
        val address=doc.location()
        val k=scrollAddress(address,scope,index)
        val raw=JSONObject().put("binding",binding).put("address",address).put("scope",scope)
            .put("index",index).put("rows",JSONArray(rows.map(::wire))).toString()
        val bytes=JSONObject().put("payload",raw).put("sha256",NexusCorpusProtocol.digest(raw)).toString().toByteArray(Charsets.UTF_8)
        if(!directory.isDirectory&&!directory.mkdirs()&&!directory.isDirectory||directory.usableSpace<bytes.size.toLong())return false
        return NexusPublicationLock.withObjectLock(context.filesDir,"v11-work-page",key(k),stop){
            val target=file(k)
            // An independently competing observation cannot replace an
            // already recorded frame with a different membership ordering.
            val previous=runCatching{JSONObject(target.readFully().toString(Charsets.UTF_8))}.getOrNull()
            if(previous!=null)return@withObjectLock previous.optString("payload")==raw&&
                previous.optString("sha256")==NexusCorpusProtocol.digest(raw)
            val out=try{target.startWrite()}catch(e:IOException){return@withObjectLock false}
            try{out.write(bytes);target.finishWrite(out);true}
            catch(e:IOException){target.failWrite(out);false}
            catch(t:Throwable){target.failWrite(out);throw t}
        }
    }
    fun releaseScroll(address:String,scope:String,next:Long){
        var at=0L
        while(at<next){
            val k=scrollAddress(address,scope,at)
            NexusPublicationLock.withObjectLock(context.filesDir,"v11-work-page",key(k),stop){file(k).delete()}
            at++
        }
    }
    companion object{
        private fun text(row:JSONObject,k:String)=row.optString(k).takeIf{it.isNotBlank()&&it!="null"}
        private fun address(doc:Document,row:JSONObject)= (text(row,"url")?:text(row,"@id"))?.let{
            AdaptiveProviderUrl.resolve(doc.location(),it)
        }
        private fun authority(row:JSONObject)=text(row,"identifier")?.let{i->text(row,"version")?.let{Authority(i,it)}}
        private fun direct(doc:Document,selected:List<JSONObject>)=selected.filter{row->
            address(doc,row)?.let{AdaptiveProviderUrl.sameSelection(doc.location(),it)}==true
        }
        fun root(doc:Document,selected:List<JSONObject>):Authority?=direct(doc,selected).mapNotNull(::authority).distinct().singleOrNull()
        /** Later pages must identify the same entire selected work through
         * its exact direct work identity, or an exact typed parent relation
         * naming the original URL and explicitly carrying its revision. */
        fun witness(doc:Document,root:String,expected:Authority,selected:List<JSONObject>):Boolean{
            val rows=direct(doc,selected)
            val witnesses=rows.flatMap{row->
                val own=authority(row)?.takeIf{it.identifier==expected.identifier}
                val raw=row.opt("isPartOf")
                val parents=when(raw){
                    is JSONObject->listOf(raw)
                    is JSONArray->List(raw.length()){raw.optJSONObject(it)}.filterNotNull()
                    else->emptyList()
                }
                listOfNotNull(own)+parents.filter{
                    address(doc,it)?.let{u->AdaptiveProviderUrl.sameSelection(root,u)}==true
                }.mapNotNull(::authority)
            }
            return witnesses.isNotEmpty()&&witnesses.all{it==expected}
        }
        fun firstRows(rows:List<NexusDownloadV11Web.Candidate>):String?{
            if(rows.isEmpty()||rows.any{it.browserBlob!=null||!GalleryListing.retainable(it.locator)})return null
            // Candidate ordering, source URLs, and actual declared member
            // facts fence any retained frontier against changed first pages.
            val raw=JSONArray(rows.map{c->JSONObject().put("key",c.key).put("locator",c.locator)
                .put("mime",c.mime).put("page",c.sourcePage).put("bytes",c.bytes).put("sha",c.sha)
                .put("role",c.role).put("language",c.language).put("duration",c.duration).put("version",c.version)
                .put("label",c.label).put("resourceIdentity",c.resourceIdentity).put("relativePath",c.relativePath)
                .put("width",c.width).put("height",c.height).put("observedTag",c.observedTag)
                .put("volumeOrdinal",c.volumeOrdinal).put("requiredRelativePath",c.requiredRelativePath)
                .put("audioFacts",c.audioFacts).put("languageAttested",c.languageAttested).put("languageConflict",c.languageConflict)})
            return NexusCorpusProtocol.digest(raw.toString())
        }
    }
}
