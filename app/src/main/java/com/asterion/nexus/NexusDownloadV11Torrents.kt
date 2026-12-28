package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import com.azrael.pixivdumpsync.BencodedTorrentManifest
import com.azrael.pixivdumpsync.TorrentDeferredSelection
import com.azrael.pixivdumpsync.TorrentFeedParser
import com.azrael.pixivdumpsync.TorrentMetadataBridge
import com.azrael.pixivdumpsync.TorrentSourceBackfill
import com.azrael.pixivdumpsync.TorrentV11Transport
import com.azrael.pixivdumpsync.TorrentRelease
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URI
import java.net.URL
import java.net.HttpURLConnection
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Exact native member retrieval, not a second download queue. Descriptor
 * inputs do not count as acquired media; outputs belong to receiving modules. */
internal object NexusDownloadV11Torrents:NexusDownloadV11Contract.Adapter {
    private const val METHOD="torrent"
    private const val DESCRIPTOR_LIMIT=8_388_608
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Torrent request paused")}
    private fun key(value:String)=TorrentRelease.digest(value.toByteArray())
    private fun json(raw:String)=JSONObject(raw)
    private fun explicitModule(value:String?)=value?.takeIf{it.isNotBlank()&&it!="Torrents"&&it!="Unassigned"&&it!="null"}
    private fun extension(path:String)=path.substringAfterLast('.',"").lowercase(Locale.ROOT)
    private fun mime(path:String):String=when(extension(path)){
        "cbz"->"application/vnd.comicbook+zip"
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
                     intended:String?,title:String=manifest.name,descriptorOrigin:String=source.url):NexusDownloadV11Contract.Work{
        val identity="torrent-v1:"+manifest.infoHashHex+":"+manifest.infoSha256
        val members=manifest.files.mapIndexedNotNull{index,item->
            if(item.size<=0)return@mapIndexedNotNull null
            val module=receivingModule(item.path,intended)
            val name=item.path.substringAfterLast('/')
            val relative=if(module in setOf("Games","3D Assets"))item.path else name
            val metadata=JSONObject().put("descriptorSha256",sha).put("infohash",manifest.infoHashHex).put("infoDigest",manifest.infoSha256)
                .put("index",index).put("path",item.path).put("bytes",item.size).put("receiverResolved",module!=null).put("descriptorOrigin",descriptorOrigin)
                .put("pieceVerificationRequired",true).put("malwareClearanceClaimed",false)
            NexusDownloadV11Contract.Member(key(identity+"\n"+index),"torrent://"+manifest.infoHashHex+"/"+index,name,mime(name),
                item.size,TorrentV11Transport.publishedDigest(c,manifest.infoSha256,index,item.path,item.size),METHOD,metadata.toString(),relative,module)
        }
        val metadata=JSONObject().put("descriptorSha256",sha).put("infohash",manifest.infoHashHex).put("infoDigest",manifest.infoSha256)
            .put("intendedModule",intended?:JSONObject.NULL).put("workUrl",descriptorOrigin).put("descriptorOnly",true)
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
        val info=TorrentMetadataBridge.normalizedHexInfoHash(link)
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
        require(file.canonicalFile==file&&file.isFile&&file.length() in 33L..8_388_608L)
        val bytes=file.readBytes();val hash=TorrentRelease.digest(bytes)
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
        val info=TorrentMetadataBridge.normalizedHexInfoHash(magnet)?:error("Invalid selected magnet")
        val intended=explicitModule(module);val source=source(magnet,"Torrent "+info.take(12),intended)
        val resolved=try{TorrentV11Transport.resolveMagnet(context,magnet){Thread.currentThread().isInterrupted}}
            catch(cancel:InterruptedIOException){throw cancel}
            catch(e:Exception){return source to NexusDownloadV11Contract.Page(listOf(pending(source,source.title,magnet,intended)),null,false)}
        return source to NexusDownloadV11Contract.Page(listOf(work(context,source,resolved.first,resolved.second,intended)),null,true)
    }
    private fun readDescriptor(input:java.io.InputStream,stop:()->Boolean):ByteArray{
        val out=ByteArrayOutputStream();val buffer=ByteArray(32768)
        while(true){active(stop);val n=input.read(buffer);if(n<0)break;if(n==0)throw IOException("Descriptor made no read progress")
            require(n<=DESCRIPTOR_LIMIT-out.size()){"Torrent descriptor exceeds its metadata resource allowance"};out.write(buffer,0,n)}
        return out.toByteArray()
    }
    private fun getDescriptor(c:Context,url:String,stop:()->Boolean):Pair<String,BencodedTorrentManifest.Manifest>{
        val uri=URI(url);require(uri.scheme=="https"&&uri.userInfo==null&&uri.host!=null&&uri.fragment==null)
        val proxy=com.asterion.videoflow.NetworkRoute.javaProxy(c,url)
        val connection=(if(proxy!=null)URL(url).openConnection(proxy)else URL(url).openConnection()) as HttpURLConnection
        connection.instanceFollowRedirects=false;connection.connectTimeout=20000;connection.readTimeout=20000
        connection.setRequestProperty("User-Agent","Asterion Nexus")
        com.azrael.galleryflow.SiteSession.cookie(c,url)?.let{connection.setRequestProperty("Cookie",it)}
        try{require(connection.responseCode in 200..299){"Torrent descriptor HTTP "+connection.responseCode}
            return TorrentV11Transport.retainDescriptor(c,connection.inputStream.use{readDescriptor(it,stop)})
        }finally{connection.disconnect()}
    }
    private fun resolved(c:Context,source:NexusDownloadV11Contract.Source,link:String,title:String,intended:String?,stop:()->Boolean):NexusDownloadV11Contract.Work{
        active(stop)
        val exact=if(link.startsWith("magnet:",true))TorrentV11Transport.resolveMagnet(c,link,stop)else getDescriptor(c,link,stop)
        return work(c,source,exact.first,exact.second,intended,title.ifBlank{exact.second.name},link)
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
        val saved=cursor?.let{runCatching{JSONObject(it)}.getOrNull()}
        val page=saved?.optString("page")?.ifBlank{source.url}?:cursor?:source.url
        val skip=saved?.optInt("offset",0)?:0
        val registered=URI(source.url);val address=URI(page)
        require(address.scheme=="https"&&address.host.equals(registered.host,true)&&address.userInfo==null){"Torrent catalogue cursor changed website"}
        val known=TorrentFeedParser.source(source.url)
        val doc=if(known!=null)TorrentSourceBackfill.document(context,page)else{
            Jsoup.connect(page).userAgent("Asterion Nexus").timeout(20000).maxBodySize(8_000_000).followRedirects(false)
                .apply{com.asterion.videoflow.NetworkRoute.javaProxy(context,page)?.let{proxy(it)}
                    com.azrael.galleryflow.SiteSession.cookie(context,page)?.let{header("Cookie",it)}}.get()
        }
        val links=if(known!=null)TorrentFeedParser.entries(doc,known).map{entry->Triple(entry.title,entry.page,entry.download)} else{
            doc.select("a[href]").mapNotNull{anchor->
                val raw=anchor.attr("href");val link=if(raw.startsWith("magnet:",true))raw else runCatching{address.resolve(raw).toString()}.getOrNull()?:return@mapNotNull null
                val magnet=TorrentMetadataBridge.normalizedHexInfoHash(link)!=null
                val direct=runCatching{val u=URI(link);u.scheme=="https"&&u.host.equals(registered.host,true)&&u.userInfo==null&&u.path.orEmpty().endsWith(".torrent",true)}.getOrDefault(false)
                if(magnet||direct)Triple(anchor.text().ifBlank{anchor.attr("title").ifBlank{"Torrent descriptor"}},page,link)else null
            }.distinctBy{it.third}
        }
        val next=if(known!=null)TorrentFeedParser.next(doc,known,page)else doc.selectFirst("a[rel=next][href]")?.attr("href")?.let{address.resolve(it).toString()}
        val result=ArrayList<NexusDownloadV11Contract.Work>()
        // One peer metadata negotiation per catalogue slice, preserving
        // continuation rather than stalling discovery on every swarm.
        var attemptedMagnet=false;var i=skip
        while(i<links.size){
            active(stop)
            val (title,detail,advertised)=links[i]
            if(query?.isNotBlank()==true&&!title.contains(query,true)){i++;continue}
            val link=advertised?:if(known!=null)TorrentFeedParser.detail(TorrentSourceBackfill.document(context,detail),known)else null
            if(link==null){i++;continue}
            val magnet=link.startsWith("magnet:",true)
            // Descriptor acquisition is distinct from downloading selected
            // originals. Resolve registered mixed feeds without a declared
            // destination so the receiving modules can apply their rules to
            // the actual member roster (Games remains explicit in the store).
            val auto=source.enabled&&!metadata.optBoolean("transient")
            if(magnet&&auto&&attemptedMagnet)break
            if(magnet&&!auto)result.add(pending(source,title,link,intended))
            else{
                if(magnet)attemptedMagnet=true
                try{result.add(resolved(context,source,link,title,intended,stop))}
                catch(cancel:InterruptedIOException){throw cancel}
                catch(e:Exception){result.add(pending(source,title,link,intended))}
            }
            i++
        }
        return NexusDownloadV11Contract.Page(result,if(i<links.size)JSONObject().put("page",page).put("offset",i).toString()else next,
            i>=links.size&&next==null)
    }
    override fun retrieve(context:Context,source:NexusDownloadV11Contract.Source,work:NexusDownloadV11Contract.Work,
                          member:NexusDownloadV11Contract.Member,destination:File,stop:()->Boolean):File{
        active(stop);require(member.method==METHOD&&member.destinationModule!=null&&member.destinationModule!="Torrents"){"Choose this member's Library destination"}
        val metadata=json(member.metadata);var sha=metadata.getString("descriptorSha256");val info=metadata.getString("infohash")
        if(!TorrentV11Transport.descriptor(context,sha).isFile){
            val origin=metadata.getString("descriptorOrigin")
            val resolved=if(origin.startsWith("magnet:",true))TorrentV11Transport.resolveMagnet(context,origin,stop)
                else if(origin.startsWith("https://"))getDescriptor(context,origin,stop)else throw IOException("Reopen the original imported torrent descriptor")
            require(resolved.second.infoHashHex==info&&resolved.second.infoSha256==metadata.getString("infoDigest"))
            val exact=resolved.second.files[metadata.getInt("index")]
            require(exact.path==metadata.getString("path")&&exact.size==metadata.getLong("bytes"))
            sha=resolved.first
        }
        val data=TorrentV11Transport.retrieve(context,sha,info,metadata.getInt("index"),stop,
            metadata.optString("legacyTorrentJob").takeIf{it.isNotBlank()})
        require(data.length()==member.bytes&&data.canonicalFile==data)
        val proof=TorrentV11Transport.read(TorrentV11Transport.proof(context,metadata.getString("infoDigest"),metadata.getInt("index")))?:error("Native selected member proof unavailable")
        require(proof.getString("path")==metadata.getString("path")&&proof.getString("infohash")==info&&proof.getBoolean("pieceVerified")&&proof.getBoolean("seedingStopped"))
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

    /** Preserve each required relative path. When an entire verified game
     * or asset group would need nonexistent remote subdirectories, retain
     * its original members in one independently reopened lossless ZIP. */
    override fun outputs(context:Context,source:NexusDownloadV11Contract.Source,work:NexusDownloadV11Contract.Work,files:Map<String,File>,directory:File,stop:()->Boolean):List<NexusDownloadV11Contract.Output>{
        val result=ArrayList<NexusDownloadV11Contract.Output>()
        val intended=explicitModule(json(work.metadata).optString("intendedModule"))
        for((module,members) in work.members.groupBy{it.destinationModule?:work.module}){
            val direct=members.map{m->NexusDownloadV11Contract.Output(files.getValue(m.id),m.name,m.mime,module,listOf(m.id),m.relativePath)}
            if(module !in setOf("Games","3D Assets")||members.size<=1||direct.all{NexusDownloadV11Publication.canPlace(context,work,it)}){
                result.addAll(direct);continue
            }
            val metadata=json(work.metadata);val manifest=BencodedTorrentManifest.parse(TorrentV11Transport.descriptor(context,metadata.getString("descriptorSha256")).readBytes())
            require(manifest.infoSha256==metadata.getString("infoDigest"))
            val expected=manifest.files.indices.filter{manifest.files[it].size>0&&receivingModule(manifest.files[it].path,intended)==module}.toSet()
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
