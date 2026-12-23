package com.azrael.galleryflow

import android.content.Context
import android.util.AtomicFile
import com.asterion.nexus.NexusCloudPublication
import com.asterion.nexus.NexusPublicationLock
import com.asterion.nexus.NexusSelectedLink
import com.azrael.pixivdumpsync.AdaptiveProviderRouting
import com.azrael.pixivdumpsync.CreatorTransferGrant
import com.asterion.videoflow.VideoDb
import com.asterion.videoflow.DirectTransferIndex
import com.asterion.videoflow.DirectRequestWatch
import com.azrael.pixivdumpsync.AppPower
import com.azrael.pixivdumpsync.DirectRetryVault
import com.azrael.pixivdumpsync.NduSettings
import com.azrael.pixivdumpsync.ProviderRetirement
import com.azrael.pixivdumpsync.SelectedOriginalDestination
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.UUID

/** A requested item is not a retained provider. Resolve only its selected
 * detail, never the site's listings. The existing verified gallery path
 * owns every transfer, byte checkpoint, format check and destination receipt. */
internal object SelectedPageTransfer {
    private const val PREFIX="nexus-selected-item:1\n"
    class FragmentUnavailable:Exception("Selected fragment could not be resolved")
    class SelectionChanged:Exception("Selected page changed")
    class FrozenSelectionUnavailable(cause:Throwable?=null):Exception("Saved selection plan unavailable",cause)
    class SourcePaused:Exception("Creator source is paused")
    class SourceRetired:Exception("Creator source was removed")
    class Request(val address:String,val area:String,val account:String,val creator:CreatorAttachment?=null){
        fun encoded()=creator?.encode(address,account)?: (PREFIX+account+"\n"+area+"\n"+address)
        fun validate(){
            require(UUID.fromString(account).toString()==account&&area in AdaptiveProviderRouting.areas)
            if(creator!=null){
                require(area==creator.area)
                creator.validate(address)
                return
            }
            val plan=NexusSelectedLink.plan(address)
            require(plan.route==NexusSelectedLink.Route.ONE_OFF&&
                (plan.area==area||plan.area==null&&area in NexusSelectedLink.modules(plan)))
        }
        fun label()=if(creator!=null)"Creator · "+AdaptiveProviderRouting.modules.getValue(area)
            else AdaptiveProviderRouting.modules.getValue(area)+" · "+URI(address).host.take(72)
    }
    fun request(context:Context,address:String,area:String):Request{
        val scope=NexusCloudPublication.uploadScope(context)
            ?:throw com.asterion.nexus.GalleryDestinationDeferred("Connect TeraBox before selecting this original")
        return Request(address,area,scope).also{it.validate()}
    }
    fun parse(value:String):Request?{
        if(!value.startsWith(PREFIX))return CreatorAttachment.parse(value)
        val fields=value.removePrefix(PREFIX).split('\n',limit=3)
        require(fields.size==3)
        return Request(fields[2],fields[1],fields[0]).also{it.validate()}
    }
    private fun digest(value:String)=MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}

    /** An HTTP fragment is client-side. Resolve one exact element, not the
     * surrounding page. A client router or ambiguous target is unsupported
     * rather than quietly acquiring an unrelated default item. */
    internal fun isolate(document:Document,fragment:String?):Document{
        if(fragment==null)return document
        if(fragment.isBlank()||fragment.length>512||fragment.any{it.isISOControl()})throw FragmentUnavailable()
        val element=document.select("[id],a[name]").asSequence().filter{
            it.id()==fragment||(it.tagName()=="a"&&it.attr("name")==fragment)
        }.singleOrNull()?:throw FragmentUnavailable()
        if(element.closest("nav,header,footer,aside,.related,.recommendations,.preview,.trailer,.teaser,.ads,.advertisement,[data-ad]")!=null||
            element.tagName() in setOf("html","body","script","form","iframe","input"))throw FragmentUnavailable()
        return Document.createShell(document.location()).also{
            it.body().appendElement("main").appendChild(element.clone())
        }
    }

    internal fun selectedFormat(filename:String,area:String):AdaptiveFileFormat?=
        if(area=="COMICS"&&filename.endsWith(".zip",true))AdaptiveFileFormat.CBZ
        else AdaptiveFileFormat.fromName(filename)

    private fun inspect(app:Context,request:Request,watch:DirectRequestWatch?,active:()->Boolean):List<AdaptiveOriginal>{
        val address=request.address
        val seed=checkNotNull(AdaptiveProviderUrl.parse(address)).toString()
        val fragment=URI(address).fragment
        val source=AdaptiveProviderTransport(app,seed,active,watch)
        request.creator?.let{attachment->
            val confirmed=source.verify(attachment.candidate(address))
                ?:throw AdapterException("The selected attachment could not be verified")
            require(confirmed.candidate.kind==attachment.kind&&confirmed.candidate.fileFormat==attachment.format)
            return listOf(confirmed)
        }
        val filename=SelectedOriginalDestination.exactFilename(address)
        if(filename!=null){
            require(fragment==null)
            // Apply the same complete comic validation as adaptive website
            // records, not an ordinary archive header or a file extension.
            val format=selectedFormat(filename,request.area)
            val kind=when{
                format!=null->MediaKind.FILE
                filename.substringAfterLast('.').lowercase() in setOf("zip","rar","7z")->MediaKind.ARCHIVE
                else->MediaKind.IMAGE
            }
            val verified=source.verify(AdaptiveCandidate(seed,seed,kind,fileFormat=format))
                ?:throw AdapterException("The selected original could not be verified")
            return listOf(verified)
        }
        val selected=object:AdaptiveEvidence by source {
            fun scope(target:String,doc:Document):Document{
                if(target!=seed){
                    if(fragment!=null)throw FragmentUnavailable()
                    return doc
                }
                if(!AdaptiveProviderUrl.sameSelection(seed,doc.location()))throw SelectionChanged()
                return isolate(doc,fragment)
            }
            override fun page(address:String)=scope(address,source.page(address))
            override fun rendered(address:String)=source.rendered(address)?.let{scope(address,it)}
        }
        val album=AdaptiveProviderEngine(AdaptiveProbePass(selected,active),request.area){
            AdaptiveProviderUrl.sameProvider(seed,it)
        }.album(seed,seed,emptyList())
        check(AdaptiveProviderRouting.accepts(request.area,album.recipe.kind,album.recipe.fileArea))
        return album.originals
    }

    private fun selectionBackup(base:File)=File(base.path+".bak")

    /** File.exists() answers false on some IO errors (and dangling aliases).
     * Only observed absence permits inspecting a new publisher plan. */
    private fun selectionEntry(file:File):Boolean{
        val state=try{Files.readAttributes(file.toPath(),BasicFileAttributes::class.java,NOFOLLOW_LINKS)}
        catch(_:NoSuchFileException){return false}
        catch(failed:IOException){throw FrozenSelectionUnavailable(failed)}
        catch(failed:SecurityException){throw FrozenSelectionUnavailable(failed)}
        if(!state.isRegularFile)throw FrozenSelectionUnavailable()
        return true
    }

    internal fun hasRetainedSelection(base:File):Boolean{
        val primary=selectionEntry(base)
        val backup=selectionEntry(selectionBackup(base))
        return primary||backup
    }

    /** Persist exact inspected candidates before the first body transfer.
     * Sealing also protects signed subresources and the full selected query;
     * no provider credentials or locators are placed in the catalogue. */
    private fun freeze(file:AtomicFile,binding:String,resolve:()->List<AdaptiveOriginal>):JSONArray{
        fun read():JSONArray{
            val payload=file.openRead().use{input->
                // AtomicFile normally restores its legacy backup on open.
                // A failed restore can leave a stale base readable; don't
                // adopt it if the authoritative backup is still present.
                if(selectionEntry(selectionBackup(file.baseFile)))throw FrozenSelectionUnavailable()
                require(input.channel.size() in 1L..12_000_000L)
                JSONObject(DirectRetryVault.reveal(input.reader(Charsets.UTF_8).readText()))
            }
            if(payload.getString("request")!=binding)throw SelectionChanged()
            return payload.getJSONArray("entries").also{require(it.length() in 1..160)}
        }
        if(hasRetainedSelection(file.baseFile))return read()
        val rows=JSONArray()
        for(original in resolve()){
            val media=original.candidate
            rows.put(JSONObject().put("url",media.url).put("page",media.page).put("kind",media.kind.name)
                .put("mime",original.mime).put("width",original.width).put("height",original.height)
                .put("length",original.expectedBytes).put("tag",original.observedTag))
        }
        require(rows.length() in 1..160)
        val encrypted=DirectRetryVault.protect(JSONObject().put("request",binding)
            .put("entries",rows).toString()).toByteArray(Charsets.UTF_8)
        require(encrypted.size<=12_000_000)
        val output=file.startWrite()
        try{output.write(encrypted);file.finishWrite(output)}
        catch(e:Exception){file.failWrite(output);throw e}
        return read()
    }

    class Receipt(val first:DownloadResult,val count:Int,val bytes:Long)
    // A transfer counter measures a single original, not the combined size
    // of unrelated files, extracted archives or a derived illustrated ZIP.
    internal fun unit(position:Int,count:Int,page:Boolean):String?{
        require(count>0 && (position in 1..count || page&&position==0))
        return when{
            position==0->"Assembling $count pages"
            page->"Page $position of $count"
            count>1->"Original $position of $count"
            else->null
        }
    }

    // WorkManager may acknowledge cancel before the old worker has left
    // the provider. A resumed attempt must not resolve a second candidate
    // set, replace the sealed choice, or start a competing member transfer.
    // The logical root, not the current WorkRequest UUID, owns this lock.
    internal fun <T> withSelection(context:Context,root:UUID,stopped:()->Boolean,action:()->T):T =
        NexusPublicationLock.withFolderLock(context.noBackupFilesDir,"direct-selected-owner","/$root",
            {stopped()}){action()}

    /** Only the sealed selection metadata. Never remove gallery data,
     * verified originals or publication receipts here. */
    fun releaseSelection(context:Context,root:UUID,waitForWriter:Boolean=false){
        val target=File(context.noBackupFilesDir,"nexus-selected-originals/$root.selection")
        // Successful ordinary video jobs share this completion hook. Their
        // terminal state has no pending writer; do not make a board refresh
        // wait on an unrelated selected album's lock stripe.
        if(!waitForWriter&&!target.exists()&&!File(target.path+".bak").exists())return
        withSelection(context,root,{false}){AtomicFile(target).delete()}
    }
    fun acquire(app:Context,request:Request,root:UUID,job:UUID?,stopped:()->Boolean,watch:DirectRequestWatch?=null,
                bytes:(Long,Long?,String?)->Unit):Receipt{
        request.validate()
        return withSelection(app,root,stopped){
            val grants=if(request.creator==null)null else VideoDb(app)
            try{
                DirectTransferIndex(app).use{index->
                    acquireChecked(app,request,root,stopped,bytes,grants,job,index,watch)
                }
            }finally{grants?.close()}
        }
    }
    private fun acquireChecked(app:Context,request:Request,root:UUID,stopped:()->Boolean,
                               bytes:(Long,Long?,String?)->Unit,grants:VideoDb?,
                               job:UUID?,history:DirectTransferIndex,watch:DirectRequestWatch?):Receipt{
        val address=request.address
        val binding=digest(root.toString()+"\n"+request.encoded())
        val host=checkNotNull(AdaptiveProviderUrl.parse(address)).host
        val authorized=NduSettings.uploadAccounts(app).singleOrNull{it.scope==request.account}
            ?:throw com.asterion.nexus.GalleryDestinationDeferred("Selected destination needs access")
        fun active()=!stopped()&&!Thread.currentThread().isInterrupted&&AppPower.enabled(app)
        fun checkActive(){
            if(!active())throw SyncCancelledException()
            request.creator?.let{entry->
                when(CreatorTransferGrant.state(checkNotNull(grants),entry.grant,entry.creator)){
                    CreatorTransferGrant.State.PAUSED->throw SourcePaused()
                    CreatorTransferGrant.State.RETIRED->throw SourceRetired()
                    CreatorTransferGrant.State.ACTIVE->Unit
                }
            }
            if(!NduSettings.stillAuthorized(app,authorized))
                throw com.asterion.nexus.GalleryDestinationDeferred("Selected destination changed")
        }
        checkActive()
        val directory=File(app.noBackupFilesDir,"nexus-selected-originals")
        check(directory.isDirectory||directory.mkdirs()||directory.isDirectory)
        val saved=AtomicFile(File(directory,"$root.selection"))
        val originals=freeze(saved,binding){
            // A missing encrypted selection with a recorded plan is not
            // permission to inspect today's different page. This includes
            // single originals and many pages assembled into one comic.
            if(history.hasFrozenSelection(root))throw FrozenSelectionUnavailable()
            com.asterion.videoflow.NetworkRoute.acquisitionSystemNetwork(app,address,address)
            inspect(app,request,watch){checkActive();true}.also{checkActive()}
        }
        checkActive()
        val seal=digest("selected-members/1\n"+binding+"\n"+originals.toString())
        if(job!=null)history.pinFrozenSelection(job,root,seal)
        val gallery=GalleryMeta(SourceId.ADAPTIVE,binding,binding,address,request.label(),
            emptyList(),null,emptyList())
        val media=(0 until originals.length()).map{index->
            val row=originals.getJSONObject(index)
            val url=row.getString("url")
            val page=row.getString("page")
            require(AdaptiveProviderUrl.parse(url)!=null&&AdaptiveProviderUrl.sameProvider(address,page)&&
                !ProviderRetirement.isRetired(url)&&!ProviderRetirement.isRetired(page))
            val kind=MediaKind.valueOf(row.getString("kind"))
            val mime=row.getString("mime")
            val hint=AdaptiveFileFormat.fromMime(mime)
            request.creator?.let{entry->
                require(originals.length()==1&&url==address&&page==address&&kind==entry.kind&&
                    (kind!=MediaKind.FILE||hint==entry.format))
            }
            val area=if(hint==AdaptiveFileFormat.PDF&&request.area=="COMICS")"COMICS" else hint?.area
            require(AdaptiveProviderRouting.accepts(request.area,kind,area))
            val tag=row.optString("tag").takeIf{it.isNotBlank()}
            val identity=digest(url+"\n"+page+"\n"+tag.orEmpty())
            MediaRef(gallery.source,digest(binding+"|"+index+"|"+identity),binding,index,url,identity,page,mime,
                kind,provider=host,expectedOriginalWidth=row.optInt("width").takeIf{it>0},
                expectedOriginalHeight=row.optInt("height").takeIf{it>0},
                expectedOriginalBytes=row.optLong("length").takeIf{it>0},publicationArea=request.area,
                observedTag=tag)
        }
        val outputs=if(request.area=="COMICS"&&media.all{it.kind==MediaKind.IMAGE})
            listOf(GalleryIllustratedSelection.compose(gallery,media)) else media
        var subject:String?=null
        fun begin(label:String?){
            subject=label
            bytes(-1L,null,label)
        }
        val files=MediaStoreFiles(app,HttpClient(app),{checkActive();true},request.account,
            onBytes={received,expected->bytes(received,expected,subject)},
            onIllustratedPage={position,count->begin(unit(position,count,true))},watch=watch)
        val witness=if(job!=null&&outputs.size>1){
            // The sealed input order and derived output order are separate:
            // an illustrated archive is a single saved original.
            checkActive()
            history.pinMembers(job,root,seal,outputs.map{com.asterion.nexus.NexusOriginalStore.sourceKey(files.sourceIdentity(it))})
            seal
        }else{
            if(history.hasMembers(root))throw SelectionChanged()
            null
        }
        var first:DownloadResult?=null
        var total=0L
        for((index,item) in outputs.withIndex()){
            checkActive()
            begin(unit(index+1,outputs.size,false))
            val downloaded=if(request.creator!=null){
                val entry=request.creator
                CreatorTransferGrant.bind(checkNotNull(grants),entry.grant,entry.creator,
                    files.sourceIdentity(item))
                files.downloadAttachment(gallery,item).primary
            }else if(item.kind==MediaKind.ARCHIVE&&request.area in setOf("ASSETS","GAMES","AUDIO")){
                // This is a package, not an album. Preserve the archive and
                // its integrity receipt without separately publishing the
                // artwork, textures or audio assets embedded inside it.
                files.downloadAttachment(gallery,item).primary
            }else files.download(gallery,item).primary
            checkActive()
            val source=files.sourceIdentity(item)
            val result=com.asterion.nexus.NexusDirectOriginal.bind(app,source,request.account,downloaded)
            if(witness!=null)
                history.retainMember(checkNotNull(job),root,witness,index+1,source,result)
            if(first==null)first=result
            total=Math.addExact(total,result.bytes)
        }
        checkActive()
        return Receipt(checkNotNull(first),outputs.size,total)
    }
}
