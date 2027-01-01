package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import com.azrael.pixivdumpsync.BencodedTorrentManifest
import com.azrael.pixivdumpsync.TorrentDeferredSelection
import com.azrael.pixivdumpsync.TorrentFeedParser
import com.azrael.pixivdumpsync.TorrentV11Transport
import com.azrael.pixivdumpsync.TorrentRelease
import org.json.JSONObject
import org.json.JSONArray
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import com.azrael.galleryflow.AdaptiveProviderTransport
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.AdaptiveProviderEngine
import com.azrael.galleryflow.GalleryListing
import com.azrael.galleryflow.MediaRef
import com.azrael.galleryflow.SourceId
import com.azrael.galleryflow.MediaKind
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Exact native member retrieval, not a second download queue. Descriptor
 * inputs do not count as acquired media; outputs belong to receiving modules. */
internal object NexusDownloadV11Torrents:NexusDownloadV11Contract.Adapter {
    private const val METHOD="torrent"
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Torrent request paused")}
    private fun key(value:String)=TorrentRelease.digest(value.toByteArray())
    private fun json(raw:String)=JSONObject(raw)
    private fun explicitModule(value:String?)=value?.takeIf{it.isNotBlank()&&it!="Torrents"&&it!="Unassigned"&&it!="null"}
    private fun extension(path:String)=path.substringAfterLast('.',"").lowercase(Locale.ROOT)
    private fun mime(path:String):String=when(extension(path)){
        "cbz"->"application/vnd.comicbook+zip"
        "zip"->"application/zip"
        "rar"->"application/x-rar-compressed"
        "7z"->"application/x-7z-compressed"
        "epub"->"application/epub+zip"
        "glb"->"model/gltf-binary"
        "gltf"->"model/gltf+json"
        else->MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension(path))?:"application/octet-stream"
    }
    private fun receivingModule(path:String,intended:String?):String?=when(extension(path)){
        "mp3","m4a","flac","aac","wav","ogg","opus","alac","aiff","wma"->"Audio"
        "epub","cbz","cbr","pdf","azw3","mobi"->"Books"
        "glb","gltf","obj","fbx","blend","stl","vrm","dae","usd","usdz"->"3D Assets"
        "apk","xapk","apks","obb","exe","msi","iso","cue","rpa","rpy","rpyc","xp3","unity3d","pck","nsp","xci"->"Games"
        "jpg","jpeg","png","webp","gif","avif"->intended?.takeIf{it in setOf("Artworks","Cosplays","3D Assets","Games")}
        "mp4","mkv","avi","mov","webm","wmv","mpg"->intended?.takeIf{it in setOf("Cosplays","Porn","Hentai","Games")}
        "zip","7z","rar"->intended?.takeIf{it in setOf("Books","Games","3D Assets","Cosplays")}
        else->intended?.takeIf{it=="Games"||it=="3D Assets"||it !in NexusDownloadV11Contract.modules}
    }?:intended?.takeIf{it !in NexusDownloadV11Contract.modules}
    private fun source(url:String,title:String,intended:String?)=NexusDownloadV11Contract.Source(
        key("torrent-source\n"+url+"\n"+intended.orEmpty()),url,title,"Torrents",METHOD,
        JSONObject().put("transient",true).put("intendedModule",intended?:JSONObject.NULL).toString(),enabled=false)
    private fun work(c:Context,source:NexusDownloadV11Contract.Source,sha:String,manifest:BencodedTorrentManifest.Manifest,
                     intended:String?,title:String=manifest.name,descriptorOrigin:String=source.url,
                     descriptorReferer:String=source.url):NexusDownloadV11Contract.Work{
        val identity=(if(manifest.v1!=null)"torrent-v1:" else "torrent-v2:")+manifest.infoHashHex+":"+manifest.infoSha256
        val members=manifest.files.mapIndexedNotNull{index,item->
            if(item.size<=0||item.padding)return@mapIndexedNotNull null
            val module=receivingModule(item.path,intended)
            val name=item.path.substringAfterLast('/')
            val relative=if(module in setOf("Games","3D Assets"))item.path else name
            val metadata=JSONObject().put("descriptorSha256",sha).put("infohash",manifest.infoHashHex).put("infoDigest",manifest.infoSha256)
                .put("index",index).put("path",item.path).put("bytes",item.size).put("receiverResolved",module!=null).put("descriptorOrigin",descriptorOrigin).put("descriptorReferer",descriptorReferer)
                .put("bep52Root",item.piecesRoot?:JSONObject.NULL).put("completeDescriptor",manifest.completeDescriptor).put("pieceVerificationRequired",true).put("malwareClearanceClaimed",false)
            NexusDownloadV11Contract.Member(key(identity+"\n"+index),"torrent://"+manifest.infoHashHex+"/"+index,name,mime(name),
                item.size,TorrentV11Transport.publishedDigest(c,manifest.infoSha256,index,item.path,item.size,item.piecesRoot),METHOD,metadata.toString(),relative,module)
        }
        val metadata=JSONObject().put("descriptorSha256",sha).put("infohash",manifest.infoHashHex).put("infoDigest",manifest.infoSha256)
            .put("completeDescriptor",manifest.completeDescriptor).put("intendedModule",intended?:JSONObject.NULL).put("workUrl",descriptorOrigin).put("descriptorOnly",true)
            .put("receiverModules",org.json.JSONArray(members.mapNotNull{it.destinationModule}.distinct()))
            .put("unresolvedReceivers",members.count{it.destinationModule==null})
            .put("transient",json(source.metadata).optBoolean("transient")).put("declaredMemberCount",members.size)
        val inherited=json(source.metadata)
        for(field in listOf("destinationFolder","destinationFolders","destinationCategory","bookType","legacyRequest","legacyDestination","legacyDestinationVerified","legacyCategory","legacyAccountVerified","uploadScope")){
            if(inherited.has(field))metadata.put(field,inherited.get(field))
        }
        return NexusDownloadV11Contract.Work(key(source.id+"\n"+identity),source.id,source.module,title,identity,manifest.infoSha256,
            members,true,metadata.toString(),"torrent",explicit=false)
    }
    private fun pending(source:NexusDownloadV11Contract.Source,title:String,link:String,intended:String?):NexusDownloadV11Contract.Work{
        val info=TorrentV11Transport.magnetIdentity(link)
        val identity=if(info!=null)"torrent-magnet:"+info else "torrent-link:"+key(link)
        return NexusDownloadV11Contract.Work(key(source.id+"\n"+identity),source.id,source.module,title,identity,"descriptor-pending",
            emptyList(),false,JSONObject().put("descriptorOnly",true).put("searchCandidate",true).put("workUrl",link)
                .put("infohash",info?:JSONObject.NULL).put("intendedModule",intended?:JSONObject.NULL).toString(),"torrent",explicit=false)
    }
    override fun supports(source:NexusDownloadV11Contract.Source)=source.module=="Torrents"||source.method==METHOD
    fun importDescriptor(context:Context,uri:Uri,module:String?):Pair<NexusDownloadV11Contract.Source,NexusDownloadV11Contract.Page>{
        val bytes=context.contentResolver.openInputStream(uri)?.use{readDescriptor(it){false}}?:throw IOException("Selected torrent descriptor unavailable")
        val (sha,manifest)=TorrentV11Transport.retainDescriptor(context,bytes)
        val intended=explicitModule(module);val source=source("nexus-torrent://"+sha,manifest.name,intended)
        return source to NexusDownloadV11Contract.Page(listOf(work(context,source,sha,manifest,intended)),null,true)
    }
    /** Import metadata only. The exact previous selection is displayed for
     * fresh destination confirmation; no member is eligible automatically. */
    fun importRetained(context:Context,id:String,folder:String,indices:String):Pair<NexusDownloadV11Contract.Source,NexusDownloadV11Contract.Page>{
        require(id.matches(Regex("[0-9a-f]{24}")))
        val file=File(context.filesDir,"torrent-jobs/$id.torrent")
        require(file.canonicalFile==file&&file.isFile&&file.length()>=33L&&com.azrael.pixivdumpsync.TorrentDescriptorBudget.allows(file.length()))
        val bytes=com.azrael.pixivdumpsync.TorrentDescriptorBudget.read(file);val hash=TorrentRelease.digest(bytes)
        require(hash.take(24)==id)
        val manifest=BencodedTorrentManifest.parse(bytes)
        val selected=checkNotNull(TorrentDeferredSelection.retainedOrdinals(indices,manifest.files.map{it.size}))
        val (sha,retained)=TorrentV11Transport.retainDescriptor(context,bytes,updateIndex=false)
        require(sha==hash&&retained.infoSha256==manifest.infoSha256)
        val s=source("nexus-torrent://"+sha,manifest.name,null).copy(id=key("legacy-torrent:"+id))
        val base=work(context,s,sha,manifest,null)
        val metadata=json(base.metadata).put("legacyTorrentJob",id).put("legacyFolder",folder)
            .put("legacySelectedIndices",org.json.JSONArray(selected))
        val members=base.members.map{member->
            val facts=json(member.metadata)
            if(facts.getInt("index") in selected)facts.put("legacyTorrentJob",id)
            // Historical categories alone cannot establish the destination
            // of an upgraded install. Use current verified receiving choices.
            member.copy(destinationModule=null,relativePath=facts.getString("path"),metadata=facts.put("receiverResolved",false).toString())
        }
        val w=base.copy(members=members,metadata=metadata.put("unresolvedReceivers",members.size)
            .put("receiverModules",org.json.JSONArray()).toString())
        return s to NexusDownloadV11Contract.Page(listOf(w),null,true)
    }
    fun importMagnet(context:Context,magnet:String,module:String?):Pair<NexusDownloadV11Contract.Source,NexusDownloadV11Contract.Page>{
        val info=TorrentV11Transport.magnetIdentity(magnet)?:error("Invalid selected magnet")
        val intended=explicitModule(module);val source=source(magnet,"Torrent "+info.take(12),intended)
        val resolved=try{TorrentV11Transport.resolveMagnet(context,magnet){Thread.currentThread().isInterrupted}}
            catch(cancel:InterruptedIOException){throw cancel}
            catch(e:Exception){return source to NexusDownloadV11Contract.Page(listOf(pending(source,source.title,magnet,intended)),null,false)}
        return source to NexusDownloadV11Contract.Page(listOf(work(context,source,resolved.first,resolved.second,intended)),null,true)
    }
    private fun readDescriptor(input:java.io.InputStream,stop:()->Boolean):ByteArray=
        com.azrael.pixivdumpsync.TorrentDescriptorBudget.read(input){active(stop)}
    private fun getDescriptor(c:Context,source:NexusDownloadV11Contract.Source,url:String,referer:String,stop:()->Boolean):Pair<String,BencodedTorrentManifest.Manifest>{
        require(GalleryListing.retainable(url)&&GalleryListing.retainable(referer)&&AdaptiveProviderUrl.samePublisher(source.url,referer)&&
            !com.azrael.galleryflow.SiteSession.explicitlyDisconnected(c,source.url))
        val resource=MediaRef(SourceId.ADAPTIVE,key(url),"torrent-descriptor",0,url,url,referer,
            "application/x-bittorrent",MediaKind.FILE)
        val owner=json(source.metadata).optBoolean("ownerRegistered")&&source.enabled||json(source.metadata).optBoolean("ownerSelectedDescriptor")
        val transport=AdaptiveProviderTransport(c,source.url,{!stop()&&!Thread.currentThread().isInterrupted},
            readOnlyCatalogue=true,allowRetiredOriginal={address->owner&&AdaptiveProviderUrl.sameProvider(source.url,address)})
        return transport.open(resource).use{response->
            require(response.statusCode==200&&response.contentRange==null&&!response.contentType.orEmpty().contains("html",true))
            val bytes=readDescriptor(response.input,stop)
            require(response.contentLength<0||response.contentLength==bytes.size.toLong()){"Torrent descriptor transfer was incomplete"}
            // BencodedTorrentManifest and the native descriptor authority
            // independently validate every actual byte before it can feed
            // any receiving module.
            TorrentV11Transport.retainDescriptor(c,bytes)
        }
    }
    private fun resolved(c:Context,source:NexusDownloadV11Contract.Source,link:String,title:String,intended:String?,stop:()->Boolean,
                         referer:String=source.url):NexusDownloadV11Contract.Work{
        active(stop)
        val exact=if(link.startsWith("magnet:",true))TorrentV11Transport.resolveMagnet(c,link,stop)else getDescriptor(c,source,link,referer,stop)
        return work(c,source,exact.first,exact.second,intended,title.ifBlank{exact.second.name},link,referer)
    }

    private data class Card(val title:String,val detail:String,val descriptor:String?,val cover:String?=null,val coverReferer:String?=null){
        val id get()=if(descriptor==null)key("detail\n"+detail)else key("descriptor\n"+(TorrentV11Transport.magnetIdentity(descriptor)?:descriptor))
        fun wire()=JSONObject().put("id",id).put("title",title).put("detail",detail).put("descriptor",descriptor?:JSONObject.NULL)
            .put("cover",cover?:JSONObject.NULL).put("coverReferer",coverReferer?:JSONObject.NULL)
    }
    private fun card(row:JSONObject)=Card(row.getString("title"),row.getString("detail"),row.optString("descriptor").takeIf{it.isNotBlank()&&it!="null"},
        row.optString("cover").takeIf{it.isNotBlank()&&it!="null"&&GalleryListing.retainable(it)},
        row.optString("coverReferer").takeIf{it.isNotBlank()&&it!="null"&&GalleryListing.retainable(it)})
    private fun coverAddress(doc:Document,raw:String?):String?=raw?.takeIf{it.isNotBlank()&&it!="null"}
        ?.let{AdaptiveProviderUrl.resolve(doc.location(),it)}?.takeIf(GalleryListing::retainable)
    /** A cover belongs to an exact structured release or an exact
     * semantic torrent card, never an arbitrary image elsewhere on site. */
    private fun declaredCardCover(doc:Document,row:JSONObject):String? {
        fun urls(value:Any?):List<String> = when(value){
            is String->listOfNotNull(coverAddress(doc,value))
            is JSONObject->listOfNotNull(coverAddress(doc,value.optString("contentUrl").ifBlank{value.optString("url")}))
            is JSONArray->List(value.length()){value.opt(it)}.flatMap(::urls)
            else->emptyList()
        }
        // One explicit thumbnail takes precedence over multiple full
        // illustrations; contradictory candidates remain unassigned.
        val thumbnails=urls(row.opt("thumbnailUrl")).distinct()
        return if(thumbnails.isNotEmpty())thumbnails.singleOrNull() else urls(row.opt("image")).distinct().singleOrNull()
    }
    private fun regionCover(doc:Document,region:Element?):String? {
        val scope=region?:return null
        val candidates=scope.select("img[src],img[data-src]").filter{it.closest(excluded)==null}
            .mapNotNull{image->coverAddress(doc,image.attr("data-src").ifBlank{image.attr("src")})}
            .distinct()
        return candidates.singleOrNull()
    }
    private const val excluded="aside,.related,.recommendations,.recommended,.advertisement,.ads,[data-ad],nav,footer"
    private const val torrentCards="[data-torrent-id],.torrent-item,.torrent-row,[itemtype*=Torrent]"
    private fun actualTransfer(doc:Document,anchor:Element):String?{
        if(anchor.closest(excluded)!=null)return null
        val raw=anchor.attr("data-torrent-url").ifBlank{anchor.attr("href")}
        if(raw.startsWith("magnet:",true))return raw.takeIf{TorrentV11Transport.magnetIdentity(it)!=null}
        if('#' in raw)return null
        val url=AdaptiveProviderUrl.resolve(doc.location(),raw)?.takeIf(GalleryListing::retainable)?:return null
        val typed=anchor.attr("type").substringBefore(';').equals("application/x-bittorrent",true)||
            anchor.hasAttr("data-torrent-url")||anchor.attr("download").endsWith(".torrent",true)
        val extension=AdaptiveProviderUrl.parse(url)?.encodedPath?.endsWith(".torrent",true)==true
        return url.takeIf{typed||extension}
    }
    /** Unknown website adapters use actual descriptor links and actual
     * semantic torrent cards, never an invented path or arbitrary crawl. */
    private fun genericCards(doc:Document,source:NexusDownloadV11Contract.Source,details:Boolean=true):List<Card>{
        require(AdaptiveProviderUrl.samePublisher(source.url,doc.location())&&GalleryListing.retainable(doc.location()))
        val found=linkedMapOf<String,Card>()
        fun remember(value:Card){
            val old=found[value.id]
            if(old==null)found[value.id]=value
            else if(old.cover==null&&value.cover!=null)found[value.id]=old.copy(cover=value.cover,coverReferer=value.coverReferer)
        }
        // Existing site-specific discovery remains a method within the
        // same adaptive page/ledger, not a separately capped queue.
        val known=TorrentFeedParser.source(source.url)
        if(known!=null){
            if(details){
                val anchors=doc.select("a[href]").mapNotNull{anchor->
                    AdaptiveProviderUrl.resolve(doc.location(),anchor.attr("href"))?.let{it to anchor}
                }.toMap()
                for(row in TorrentFeedParser.entries(doc,known)){
                    val transfer=row.download?.takeIf{it.startsWith("magnet:",true)&&TorrentV11Transport.magnetIdentity(it)!=null||GalleryListing.retainable(it)}
                    if(GalleryListing.retainable(row.page)&&AdaptiveProviderUrl.samePublisher(source.url,row.page)){
                        val anchor=anchors[row.page]
                        remember(Card(row.title,row.page,transfer,regionCover(doc,anchor?.closest("article,tr,.torrent-item,.torrent-row")),doc.location()))
                    }
                }
            }else{
                TorrentFeedParser.detail(doc,known)?.takeIf{it.startsWith("magnet:",true)&&TorrentV11Transport.magnetIdentity(it)!=null||GalleryListing.retainable(it)}
                    ?.let{remember(Card(doc.title().ifBlank{"Torrent descriptor"},doc.location(),it))}
            }
        }
        // Structured publisher item lists may declare a typed descriptor
        // even without a .torrent suffix or a conventional anchor.
        fun types(row:JSONObject):Set<String> = when(val raw=row.opt("@type")){
            is String->listOf(raw)
            is JSONArray->List(raw.length()){raw.optString(it)}
            else->emptyList()
        }.map{it.substringAfterLast('/').substringAfterLast('#')}.toSet()
        fun structured(row:JSONObject){
            val kind=types(row)
            val typed="Torrent" in kind||row.optString("encodingFormat").substringBefore(';').equals("application/x-bittorrent",true)||
                row.optString("additionalType").substringAfterLast('/').equals("Torrent",true)
            if(typed){
                val raw=row.optString("contentUrl",row.optString("downloadUrl"))
                val descriptor=if(raw.startsWith("magnet:",true))raw.takeIf{TorrentV11Transport.magnetIdentity(it)!=null}
                    else AdaptiveProviderUrl.resolve(doc.location(),raw)?.takeIf(GalleryListing::retainable)
                if(descriptor!=null)remember(Card(row.optString("name").ifBlank{"Torrent descriptor"},doc.location(),descriptor,declaredCardCover(doc,row),doc.location()))
                else if(details){
                    val detail=AdaptiveProviderUrl.resolve(doc.location(),row.optString("url",row.optString("@id")))
                        ?.takeIf{GalleryListing.retainable(it)&&AdaptiveProviderUrl.samePublisher(source.url,it)&&!AdaptiveProviderUrl.sameSelection(doc.location(),it)}
                    if(detail!=null)remember(Card(row.optString("name").ifBlank{"Torrent release"},detail,null,declaredCardCover(doc,row),doc.location()))
                }
            }
        }
        for(entity in NexusDownloadV11Web.subjects(doc))structured(entity)
        if(details)for(item in NexusDownloadV11CatalogueEvidence.observe(doc).rows)structured(item)
        for(anchor in doc.select("a[href],[data-torrent-url]")){
            val link=actualTransfer(doc,anchor)?:continue
            val label=anchor.closest(torrentCards)?.selectFirst(".title,h2,h3")?.text()?.takeIf(String::isNotBlank)
                ?:anchor.attr("title").ifBlank{anchor.text()}.ifBlank{"Torrent descriptor"}
            remember(Card(label,doc.location(),link,regionCover(doc,anchor.closest(torrentCards)),doc.location()))
        }
        if(details)for(region in doc.select(torrentCards)){
            if(region.closest(excluded)!=null||region.select("a[href],[data-torrent-url]").any{actualTransfer(doc,it)!=null})continue
            val links=region.select("a[rel~=bookmark][href],a[itemprop=url][href],a.title[href],h2 a[href],h3 a[href]")
                .mapNotNull{anchor->AdaptiveProviderUrl.resolve(doc.location(),anchor.attr("href"))?.takeIf{
                    GalleryListing.retainable(it)&&AdaptiveProviderUrl.samePublisher(source.url,it)&&
                        !AdaptiveProviderUrl.sameSelection(doc.location(),it)&&!AdaptiveProviderEngine.paginationSibling(doc.location(),it)
                }?.let{it to anchor.text().ifBlank{anchor.attr("title")}}}
                .distinctBy{it.first}
            val target=links.singleOrNull()?:continue
            remember(Card(target.second.ifBlank{"Torrent release"},target.first,null,regionCover(doc,region),doc.location()))
        }
        return found.values.toList()
    }
    private fun genericDiscovery(c:Context,source:NexusDownloadV11Contract.Source,scope:NexusDownloadV11Contract.Scope,
                                 cursor:String?,query:String?,intended:String?,stop:()->Boolean):NexusDownloadV11Contract.Page{
        val binding=key(source.id+"\nadaptive-torrent\n"+scope+"\n"+query.orEmpty())
        val old=cursor?.let{runCatching{JSONObject(it)}.getOrNull()}
        val state=old?.takeIf{it.optString("binding")==binding}?:JSONObject().put("binding",binding)
            // Older offset-only cursors do not establish which exact links
            // were seen in a mutable page. Resume that page once, never
            // restart the earlier completed publisher history.
            .put("next",old?.optString("page")?.ifBlank{source.url}?:cursor?.takeIf{AdaptiveProviderUrl.parse(it)!=null}?:source.url)
        val transient=json(source.metadata).optBoolean("transient")
        NexusDownloadV11CatalogueLedger(c,state){it.getString("id")}.use{ledger->
            val result=mutableListOf<NexusDownloadV11Contract.Work>()
            fun pendingTransfer(candidate:Card){
                val link=checkNotNull(candidate.descriptor)
                val raw=pending(source,candidate.title,link,intended)
                // The exact observed detail and descriptor are retained for
                // the existing independent metadata worker. No original
                // bytes or receiving module claims are created here.
                if(query.isNullOrBlank()||AdaptiveProviderUrl.parse(query)!=null||candidate.title.contains(query,true))
                    result+=raw.copy(metadata=json(raw.metadata).put("descriptorReferer",candidate.detail)
                        .put("typedDescriptor",!link.startsWith("magnet:",true)).apply{
                            candidate.cover?.let{put("cover",it);put("previewReferer",candidate.coverReferer?:candidate.detail)}
                        }.toString())
            }
            fun inspectCard(candidate:Card){
                active(stop)
                if(candidate.descriptor!=null){
                    pendingTransfer(candidate)
                    ledger.removePending(candidate.id);ledger.remember("resolvedCards",candidate.id)
                    return
                }
                val detail=try{NexusDownloadV11Web.publisherCataloguePage(c,source,candidate.detail,stop){genericCards(it,source,false).isNotEmpty()}}
                    catch(e:Exception){active(stop);ledger.enqueue(candidate.id,candidate.wire(),true,System.currentTimeMillis()+60_000L);return}
                val transfers=genericCards(detail,source,false)
                if(transfers.isEmpty()){ledger.enqueue(candidate.id,candidate.wire(),true,System.currentTimeMillis()+60_000L);return}
                for(item in transfers)pendingTransfer(item.copy(title=candidate.title,
                    cover=item.cover?:candidate.cover?.takeIf{transfers.size==1},
                    coverReferer=if(item.cover!=null)item.coverReferer else candidate.coverReferer?.takeIf{transfers.size==1}))
                ledger.removePending(candidate.id);ledger.remember("resolvedCards",candidate.id)
            }
            val next=state.optString("next").takeIf{it.isNotBlank()&&it!="null"}
            val pagination=NexusDownloadV11CataloguePagination(source.url,state.optString("publisherCursorKey").takeIf(String::isNotBlank))
            // Bound detail work independently of the listing frontier.
            // A continually replenished descriptor backlog cannot starve
            // discovery of the remaining publisher pages.
            val ready=if(next==null||state.optBoolean("detailTurn"))ledger.firstPending()?.let(::card)else null
            state.put("detailTurn",false)
            var listingBlocked=false
            if(ready!=null)inspectCard(ready)
            else if(next!=null){
                require(AdaptiveProviderUrl.samePublisher(source.url,next)&&GalleryListing.retainable(next)&&pagination.admitsCurrent(next))
                val doc=NexusDownloadV11Web.publisherCataloguePage(c,source,next,stop){genericCards(it,source).isNotEmpty()||
                    NexusDownloadV11CatalogueEvidence.observe(it).exactEmpty}
                var cards=genericCards(doc,source)
                val pageKey=key(next)
                val explicit=transient&&AdaptiveProviderUrl.sameSelection(source.url,next)
                var continuation=if(explicit)AdaptiveProviderEngine.Continuation(explicitEnd=cards.isNotEmpty())
                    else NexusDownloadV11Web.publisherCatalogueContinuation(doc,source,pagination)
                fun counts(visible:Document):Set<Long> =(visible.select("[data-total-torrents]").filter{it.closest(excluded)==null}
                    .mapNotNull{it.attr("data-total-torrents").toLongOrNull()?.takeIf{n->n>=0L}}+NexusDownloadV11CatalogueEvidence.observe(visible).counts).toSet()
                var scrollCounts=emptySet<Long>();var scrollConflict=false;var scrollUsed=false
                if(!explicit&&continuation.address==null&&(NexusDownloadV11Rendered.scrollRequested(doc)||state.optString("scrollAddress")==next)){
                    scrollUsed=true
                    val observed=NexusDownloadV11ScrollCatalogue.observe(c,source,next,doc,cards,ledger.observedCount,if(state.optString("scrollAddress")==next)state.optLong("scrollTop",0L)else 0L,
                        ledger::observed,Card::id,{visible->genericCards(visible,source)},
                        {visible->NexusDownloadV11Web.publisherCatalogueContinuation(visible,source,pagination)},::counts,stop)
                    cards=observed.rows;continuation=observed.continuation;scrollCounts=observed.counts;scrollConflict=observed.contradictory
                    if(continuation.blocked){state.put("scrollAddress",next);observed.viewport?.let{state.put("scrollTop",maxOf(state.optLong("scrollTop",0L),it.top)).put("scrollExtent",it.extent)}}
                    else{state.remove("scrollAddress");state.remove("scrollTop");state.remove("scrollExtent")}
                }
                val repeat=ledger.has("visitedPages",pageKey)
                if(!repeat){
                    for(item in cards){
                        ledger.remember("observedWorks",item.id)
                        if(!ledger.has("resolvedCards",item.id)&&!ledger.has("pending",item.id))ledger.enqueue(item.id,item.wire())
                    }
                }
                val following=continuation.address
                val opaqueKey=following?.takeUnless{pagination.knownSuccessor(next,it)}?.let{pagination.observedKey(next,it)}
                // An unrecognized or empty listing is never complete.
                val evidence=NexusDownloadV11CatalogueEvidence.observe(doc)
                val declared=if(scrollUsed)scrollCounts else counts(doc)
                val count=state.optLong("declaredTotal",-1L).takeIf{it>=0}
                if(evidence.contradictory||scrollConflict||declared.size>1||declared.singleOrNull()?.let{count!=null&&it!=count}==true)state.put("totalConflict",true)
                if(count==null&&declared.size==1)state.put("declaredTotal",declared.single())
                val exactCount=!state.optBoolean("totalConflict")&&state.optLong("declaredTotal",-1L)==ledger.observedCount
                listingBlocked=repeat||continuation.blocked||cards.isEmpty()&&!exactCount||
                    following!=null&&(!(pagination.knownSuccessor(next,following)||opaqueKey!=null)||ledger.has("visitedPages",key(following)))||
                    following==null&&!(continuation.explicitEnd||exactCount||scope!=NexusDownloadV11Contract.Scope.HISTORY)&&!explicit||
                    following==null&&(state.optBoolean("totalConflict")||state.has("declaredTotal")&&!exactCount)
                if(!listingBlocked){
                    ledger.remember("visitedPages",pageKey);state.put("next",following?:JSONObject.NULL)
                    state.remove("scrollAddress");state.remove("scrollTop");state.remove("scrollExtent")
                    if(following!=null&&opaqueKey!=null)state.put("publisherCursorKey",opaqueKey)
                }
                // A user paste/search sees the actual first descriptor
                // immediately; a registered history commits its frontier
                // before making any separate detail request.
                if(transient||scope==NexusDownloadV11Contract.Scope.SEARCH)
                    cards.forEach{item->if(ledger.has("pending",item.id))inspectCard(item)}
                else state.put("detailTurn",ledger.pendingCount>0L)
            }
            val delta=ledger.finish()
            val complete=!listingBlocked&&state.optString("next").let{it.isBlank()||it=="null"}&&ledger.pendingCount==0L
            return NexusDownloadV11Contract.Page(result,if(complete)null else state.toString(),complete,listOf(delta))
        }
    }

    /** Retry an actual typed descriptor from the exact observed page; an
     * opaque HTTPS path is not a licence to search guessed endpoints. */
    fun retryObservedDescriptor(c:Context,work:NexusDownloadV11Contract.Work,registered:NexusDownloadV11Contract.Source?,stop:()->Boolean):
        Pair<NexusDownloadV11Contract.Source,NexusDownloadV11Contract.Page>?{
        val data=json(work.metadata)
        if(!data.optBoolean("typedDescriptor"))return null
        val link=data.optString("workUrl");val referer=data.optString("descriptorReferer")
        require(work.module=="Torrents"&&work.kind=="torrent"&&!work.completeInventory&&
            GalleryListing.retainable(link)&&GalleryListing.retainable(referer))
        val base=registered?:source(referer,work.title,explicitModule(data.optString("intendedModule")))
        val actual=if(work.explicit)base.copy(metadata=json(base.metadata).put("ownerSelectedDescriptor",true).toString())else base
        require(AdaptiveProviderUrl.samePublisher(actual.url,referer))
        val found=resolved(c,actual,link,work.title,explicitModule(data.optString("intendedModule")),stop,referer)
        return actual to NexusDownloadV11Contract.Page(listOf(found),null,true)
    }
    override fun discover(context:Context,source:NexusDownloadV11Contract.Source,scope:NexusDownloadV11Contract.Scope,cursor:String?,query:String?,stop:()->Boolean):NexusDownloadV11Contract.Page{
        val metadata=json(source.metadata);val intended=explicitModule(metadata.optString("intendedModule"))?:explicitModule(source.module)
        if(source.url.startsWith("nexus-torrent://")){
            val sha=source.url.removePrefix("nexus-torrent://")
            val bytes=TorrentV11Transport.descriptor(context,sha).readBytes()
            require(TorrentRelease.digest(bytes)==sha)
            return NexusDownloadV11Contract.Page(listOf(work(context,source,sha,BencodedTorrentManifest.parse(bytes),intended)),null,true)
        }
        if(source.url.startsWith("magnet:",true)||URI(source.url).path.orEmpty().endsWith(".torrent",true)||TorrentFeedParser.validTransfer(source.url)!=null){
            val found=resolved(context,source,source.url,source.title,intended,stop)
            return NexusDownloadV11Contract.Page(listOf(found),null,true)
        }
        return genericDiscovery(context,source,scope,cursor,query,intended,stop)
    }
    override fun retrieve(context:Context,source:NexusDownloadV11Contract.Source,work:NexusDownloadV11Contract.Work,
                          member:NexusDownloadV11Contract.Member,destination:File,stop:()->Boolean):File{
        active(stop);require(member.method==METHOD&&member.destinationModule!=null&&member.destinationModule!="Torrents"){"Choose this member's Library destination"}
        val metadata=json(member.metadata);var sha=metadata.getString("descriptorSha256");val info=metadata.getString("infohash")
        if(!TorrentV11Transport.metadataAvailable(context,sha)){
            val origin=metadata.getString("descriptorOrigin")
            val resolved=if(origin.startsWith("magnet:",true))TorrentV11Transport.resolveMagnet(context,origin,stop)
                else if(origin.startsWith("https://"))getDescriptor(context,
                    if(work.explicit)source.copy(metadata=json(source.metadata).put("ownerSelectedDescriptor",true).toString())else source,
                    origin,metadata.optString("descriptorReferer").ifBlank{source.url},stop)else throw IOException("Reopen the original imported torrent descriptor")
            require(resolved.second.infoHashHex==info&&resolved.second.infoSha256==metadata.getString("infoDigest"))
            val exact=resolved.second.files[metadata.getInt("index")]
            require(exact.path==metadata.getString("path")&&exact.size==metadata.getLong("bytes"))
            sha=resolved.first
        }
        val data=TorrentV11Transport.retrieve(context,sha,info,metadata.getInt("index"),stop,
            metadata.optString("legacyTorrentJob").takeIf{it.isNotBlank()},metadata.optString("descriptorOrigin").takeIf{it.startsWith("magnet:",true)})
        require(data.length()==member.bytes&&data.canonicalFile==data)
        val proof=TorrentV11Transport.read(TorrentV11Transport.proof(context,metadata.getString("infoDigest"),metadata.getInt("index")))?:error("Native selected member proof unavailable")
        require(proof.getString("path")==metadata.getString("path")&&proof.getString("infohash")==info&&proof.getBoolean("pieceVerified")&&proof.getBoolean("seedingStopped"))
        if(metadata.has("bep52Root")&&!metadata.isNull("bep52Root"))require(proof.optString("bep52Root")==metadata.getString("bep52Root"))
        require(destination.canonicalFile==destination)
        val parent=checkNotNull(destination.parentFile);require(parent.isDirectory||parent.mkdirs()||parent.isDirectory)
        val stage=File(parent,destination.name+".torrent-copy")
        try{
            val digest=MessageDigest.getInstance("SHA-256");val buffer=ByteArray(128*1024)
            data.inputStream().use{input->stage.outputStream().use{output->
                while(true){active(stop);val n=input.read(buffer);if(n<0)break;if(n==0)throw IOException("Verified torrent member interrupted");output.write(buffer,0,n);digest.update(buffer,0,n)}
                output.fd.sync()
            }}
            require(stage.length()==member.bytes&&digest.digest().joinToString(""){"%02x".format(it)}==proof.getString("sha256"))
            require(!destination.exists()||destination.delete())
            require(stage.renameTo(destination));return destination
        }finally{if(stage.exists())stage.delete()}
    }

    /** A torrent is a container, not a book title. Only a single standalone
     * archive or a same-title explicitly numbered volume roster may enter
     * the normal whole-edition assembler; neither filename order nor the
     * torrent's own title proves chapter coverage. */
    internal fun bookEdition(work:NexusDownloadV11Contract.Work,members:List<NexusDownloadV11Contract.Member>):NexusDownloadV11Contract.Work {
        require(members.isNotEmpty()&&members.all{it.destinationModule=="Books"})
        val extensions=members.map{extension(it.name)}.toSet()
        val bookMeta=json(work.metadata)
        val written=extensions==setOf("epub")||extensions==setOf("pdf")&&bookMeta.optString("bookFormat")=="written"
        require(written||extensions.all{it in setOf("zip","cbz")}||extensions==setOf("pdf")&&bookMeta.optString("bookFormat")=="illustrated"){
            "The selected book source requires a supported complete reading edition"
        }
        val volume=Regex("""(?i)^(.+?)[ ._\-]+(?:vol(?:ume)?|v)[ ._\-]*([0-9]+)$""")
        val chapter=Regex("""(?i)(?:^|[ ._\-])(?:chapter|ch|part|episode)[ ._\-]*[0-9]+(?:$|[ ._\-])""")
        val stems=members.map{it.name.substringBeforeLast('.')}
        require(stems.none{chapter.containsMatchIn(it)}){"Loose chapters require verified title inventory; not published as separate books"}
        val labels=stems.map(volume::matchEntire)
        val title:String
        val ordered:List<NexusDownloadV11Contract.Member>
        if(members.size==1&&labels.single()==null){
            title=stems.single();ordered=members
        }else{
            require(members.size>1&&labels.all{it!=null}&&extensions!=setOf("pdf")){"Ambiguous book titles in this torrent; select a distinct complete edition"}
            val rows=members.indices.map{i->
                val match=checkNotNull(labels[i]);Triple(match.groupValues[1].trim(),match.groupValues[2].toInt(),members[i])
            }
            val names=rows.map{it.first.lowercase(Locale.ROOT)}.distinct()
            require(names.size==1&&rows.map{it.second}.sorted()==(1..members.size).toList()){
                "Missing or ambiguous volume membership; retain sources until complete title coverage is available"
            }
            title=rows.first().first
            ordered=rows.sortedBy{it.second}.map{(_,ordinal,member)->
                member.copy(metadata=json(member.metadata).put("volumeOrdinal",ordinal).toString())
            }
        }
        require(title.isNotBlank())
        return work.copy(module="Books",title=title,members=ordered,completeInventory=true,
            metadata=bookMeta.put("bookFormat",if(written)"written" else "illustrated")
                .put("torrentEditionRosterVerified",true).put("torrentExternalPublishedInventoryVerified",false)
                .put("declaredMemberCount",ordered.size).toString())
    }

    /** Preserve each required relative path. When an entire verified game
     * or asset group would need nonexistent remote subdirectories, retain
     * its original members in one independently reopened lossless ZIP. */
    override fun outputs(context:Context,source:NexusDownloadV11Contract.Source,work:NexusDownloadV11Contract.Work,files:Map<String,File>,directory:File,stop:()->Boolean):List<NexusDownloadV11Contract.Output>{
        val result=ArrayList<NexusDownloadV11Contract.Output>()
        val intended=explicitModule(json(work.metadata).optString("intendedModule"))
        for((module,members) in work.members.groupBy{it.destinationModule?:work.module}){
            if(module=="Cosplays"){
                val receiving=work.copy(module=module,members=members)
                result+=NexusDownloadV11Web.outputs(context,source.copy(module=module),receiving,files,directory,stop)
                continue
            }
            if(module=="Books"){
                val edition=bookEdition(work,members)
                result+=NexusDownloadV11Specialist.assembleBook(edition,files.filterKeys{key->members.any{it.id==key}},
                    directory,stop,emptyMap(),context=context)
                continue
            }
            val direct=members.map{m->NexusDownloadV11Contract.Output(files.getValue(m.id),m.name,m.mime,module,listOf(m.id),m.relativePath)}
            if(module !in setOf("Games","3D Assets")||members.size<=1||direct.all{NexusDownloadV11Publication.canPlace(context,work,it)}){
                result.addAll(direct);continue
            }
            val metadata=json(work.metadata);val manifest=TorrentV11Transport.manifest(context,metadata.getString("descriptorSha256"),metadata.optString("workUrl").takeIf{it.startsWith("magnet:",true)})
            require(manifest.infoSha256==metadata.getString("infoDigest"))
            val expected=manifest.files.indices.filter{manifest.files[it].size>0&&!manifest.files[it].padding&&receivingModule(manifest.files[it].path,intended)==module}.toSet()
            val actual=members.map{json(it.metadata).getInt("index")}.toSet()
            require(actual==expected){"The intended package is incomplete; select all required members or an existing folder"}
            val name=com.azrael.pixivdumpsync.NduTeraboxClient.safeFileName(manifest.name+".zip")
            val target=File(directory,key(work.id+"\n"+module)+".zip")
            val stage=File(directory,target.name+".partial")
            val expectedHashes=linkedMapOf<String,String>()
            try{
                ZipOutputStream(stage.outputStream().buffered()).use{zip->
                    zip.setLevel(0)
                    for(member in members.sortedBy{json(it.metadata).getInt("index")}){
                        active(stop);val path=json(member.metadata).getString("path");val file=files.getValue(member.id)
                        require(expectedHashes[path]==null&&file.length()==member.bytes)
                        zip.putNextEntry(ZipEntry(path))
                        val hash=MessageDigest.getInstance("SHA-256");val buffer=ByteArray(128*1024)
                        file.inputStream().use{input->while(true){active(stop);val n=input.read(buffer);if(n<0)break;require(n>0);zip.write(buffer,0,n);hash.update(buffer,0,n)}}
                        expectedHashes[path]=hash.digest().joinToString(""){"%02x".format(it)};zip.closeEntry()
                    }
                }
                ZipFile(stage).use{zip->
                    require(zip.size()==expectedHashes.size)
                    for((path,expectedSha) in expectedHashes){
                        active(stop);val entry=checkNotNull(zip.getEntry(path));val hash=MessageDigest.getInstance("SHA-256");val buffer=ByteArray(128*1024)
                        zip.getInputStream(entry).use{input->while(true){active(stop);val n=input.read(buffer);if(n<0)break;require(n>0);hash.update(buffer,0,n)}}
                        require(hash.digest().joinToString(""){"%02x".format(it)}==expectedSha)
                    }
                }
                require(!target.exists()||target.delete());require(stage.renameTo(target))
                result.add(NexusDownloadV11Contract.Output(target,name,"application/zip",module,members.map{it.id},name,
                    JSONObject().put("losslessSelectedPackage",true).put("exactRequiredPaths",true).put("installationVerified",false).toString()))
            }finally{if(stage.exists())stage.delete()}
        }
        return result
    }
    fun progress(c:Context,work:NexusDownloadV11Contract.Work)=json(work.metadata).optString("infohash").takeIf{it.isNotBlank()}
        ?.let{TorrentV11Transport.progress(c,it)}.orEmpty()
    fun cleanupPayload(c:Context,work:NexusDownloadV11Contract.Work){
        val m=json(work.metadata);val sha=m.optString("descriptorSha256");val digest=m.optString("infoDigest")
        val replayable=work.members.isNotEmpty()&&work.members.all{member->
            val origin=json(member.metadata).optString("descriptorOrigin")
            origin.startsWith("magnet:",true)||origin.startsWith("https://")
        }
        if(sha.isNotBlank()&&digest.isNotBlank())TorrentV11Transport.cleanup(c,sha,digest,work.members.map{json(it.metadata).getInt("index")}.toSet(),replayable)
    }
    fun cleanup(c:Context,work:NexusDownloadV11Contract.Work){
        val m=json(work.metadata);val sha=m.optString("descriptorSha256");val digest=m.optString("infoDigest")
        if(sha.isNotBlank()&&digest.isNotBlank())TorrentV11Transport.cleanup(c,sha,digest,work.members.map{json(it.metadata).getInt("index")}.toSet(),true)
    }
}
