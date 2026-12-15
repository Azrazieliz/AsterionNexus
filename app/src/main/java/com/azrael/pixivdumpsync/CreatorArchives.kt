package com.azrael.pixivdumpsync

import android.content.Context
import com.asterion.videoflow.NexusDirectAcquisitionWorker
import com.azrael.galleryflow.CreatorAttachment
import android.net.Uri
import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URI
import java.text.Normalizer
import java.net.URL
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// Contributor-uploaded public archives are searchable, but subscription authentication,
// unavailable original files and DRM are neither bypassed nor represented as downloaded.
enum class CreatorArchiveHost(val title:String, val origin:String, val fileOrigin:String) {
    PAWCHIVE("Pawchive","https://pawchive.pw","https://file.pawchive.pw"),
    KEMONO("Kemono","https://kemono.cr","https://n4.kemono.cr"),
    COOMER("Coomer","https://coomer.st","https://coomer.st")
}
data class ArchiveCreator(val host:CreatorArchiveHost, val service:String,
    val id:String, val name:String) {
    val url:String get() = "${host.origin}/$service/user/$id"
}
data class ArchiveFile(val title:String,val url:String)
data class ArchivePost(val creator:ArchiveCreator,val id:String,val title:String,
    val published:String,val files:List<ArchiveFile>) {
    val url:String get() = "${creator.url}/post/$id"
}
data class ArchiveCreatorSearch(val creators:List<ArchiveCreator>,
    val errors:List<String>,val checked:Int)

object CreatorArchives {
    private val segment=Regex("[A-Za-z0-9_-]{1,150}")
    private fun validSegment(s:String)=segment.matches(s)
    private fun creatorKey(value:String):String=Normalizer.normalize(value,Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)
    internal fun exactCreator(query:String,name:String,id:String):Boolean{
        val requested=creatorKey(query)
        return requested.isNotBlank()&&(requested==creatorKey(name)||requested==creatorKey(id))
    }
    private fun connect(url:String):HttpURLConnection {
        val uri=URI(url)
        require(uri.scheme=="https" && CreatorArchiveHost.values().any {
            URI(it.origin).host==uri.host
        }) {"Untrusted archive API host"}
        return (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout=14000;readTimeout=28000;instanceFollowRedirects=false
            setRequestProperty("Accept","application/json")
            setRequestProperty("User-Agent","AsterionDownloader/1.3 (Android)")
        }
    }
    private fun response(connection:HttpURLConnection):String {
        try {
            check(connection.responseCode in 200..299) {
                "HTTP ${connection.responseCode}; archive may require browser access"
            }
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use {
                val out=StringBuilder();val buf=CharArray(8192)
                while(true) {
                    val len=it.read(buf);if(len<0)break
                    out.append(buf,0,len)
                    check(out.length<=4_000_000) {"Archive response exceeds 4 MB"}
                }
                out.toString()
            }
        }finally{connection.disconnect()}
    }
    fun parseCreatorUrl(raw:String):ArchiveCreator? = runCatching {
        val uri=URI(raw.trim())
        if(uri.scheme!="https"||uri.rawUserInfo!=null||uri.port !in setOf(-1,443)||
            uri.rawQuery!=null||uri.rawFragment!=null)return@runCatching null
        val host=CreatorArchiveHost.values().firstOrNull {
            URI(it.origin).host.equals(uri.host,true)
        }?:return@runCatching null
        val parts=uri.rawPath.trim('/').split('/')
        if((parts.size!=3&&!(parts.size==4&&parts[3]=="posts"))||parts[1]!="user" ||
            !validSegment(parts[0]) || !validSegment(parts[2]))return@runCatching null
        ArchiveCreator(host,parts[0].lowercase(Locale.ROOT),parts[2],parts[2])
    }.getOrNull()
    private fun readField(r:JsonReader):String =
        if(r.peek()==JsonToken.STRING || r.peek()==JsonToken.NUMBER) r.nextString()
        else {r.skipValue();""}
    // A replacement lookup must not open another complete set of index streams
    // while an interrupted provider is still inside a bounded socket read.
    private val indexPermits=java.util.concurrent.Semaphore(3,true)

    internal class CreatorCandidates(private val queries:List<String>) {
        private val exact=queries.map{LinkedHashMap<String,ArchiveCreator>()}
        private val partial=queries.map{LinkedHashMap<String,ArchiveCreator>()}
        fun add(creator:ArchiveCreator){
            for((index,query) in queries.withIndex()){
                val search=query.trimStart('@')
                if(exactCreator(query,creator.name,creator.id)){
                    if(exact[index].size<40)exact[index].putIfAbsent(creator.url,creator)
                }else if(partial[index].size<40&&search.isNotBlank()&&
                    (creator.name.contains(search,true)||creator.id.contains(search,true)||
                        SearchExactness.matchesPhrase(search,creator.name))){
                    partial[index].putIfAbsent(creator.url,creator)
                }
            }
        }
        fun results():List<ArchiveCreator> =
            (exact.flatMap{it.values}+partial.flatMap{it.values}).distinctBy{it.url}
    }

    // Stream each provider's directory once for the complete batch of interests.
    private fun findCreators(host:CreatorArchiveHost, queries:List<String>):List<ArchiveCreator>{
        indexPermits.acquire()
        try{return findCreatorsWithPermit(host,queries)}finally{indexPermits.release()}
    }
    private fun findCreatorsWithPermit(host:CreatorArchiveHost, queries:List<String>):List<ArchiveCreator>{
        if(Thread.currentThread().isInterrupted)throw InterruptedException()
        val c=connect("${host.origin}/api/v1/creators")
        try{
            check(c.responseCode in 200..299){"HTTP ${c.responseCode}"}
            val matches=CreatorCandidates(queries)
            InputStreamReader(c.inputStream,Charsets.UTF_8).use{stream->
                JsonReader(stream).use{r->
                    check(r.peek()==JsonToken.BEGIN_ARRAY){"Unexpected creator index format"}
                    r.beginArray()
                    while(r.hasNext()) {
                        if(Thread.currentThread().isInterrupted)throw InterruptedException()
                        if(r.peek()!=JsonToken.BEGIN_OBJECT){r.skipValue();continue}
                        r.beginObject()
                        var id="";var name="";var service=""
                        while(r.hasNext()){
                            when(r.nextName()){
                                "id"->id=readField(r)
                                "name"->name=readField(r)
                                "service"->service=readField(r)
                                else->r.skipValue()
                            }
                        }
                        r.endObject()
                        if(validSegment(id)&&validSegment(service)&&name.isNotBlank()){
                            val creator=ArchiveCreator(host,service.lowercase(Locale.ROOT),id,name.take(180))
                            matches.add(creator)
                        }
                    }
                    r.endArray()
                }
            }
            return matches.results()
        }finally{c.disconnect()}
    }
    fun search(input:String):ArchiveCreatorSearch = searchMany(listOf(input))

    fun searchMany(inputs:List<String>):ArchiveCreatorSearch {
        require(inputs.size in 1..6){"Choose up to six creator queries"}
        val requested=inputs.map{it.trim()}.distinct()
        require(requested.all{it.length in 2..150}){"Enter a creator name or archive URL"}
        val direct=requested.mapNotNull(::parseCreatorUrl)
        val queries=requested.filter{parseCreatorUrl(it)==null&&!it.startsWith("https://")&&!it.startsWith("http://")}
        val inputErrors=if(requested.size>direct.size+queries.size)
            listOf("Paste an archive creator URL or search by creator name") else emptyList()
        if(queries.isEmpty())return ArchiveCreatorSearch(direct,inputErrors,if(direct.isEmpty())0 else 1)
        val hosts=CreatorArchiveHost.values().toList()
        val pool=Executors.newFixedThreadPool(hosts.size)
        val work=ExecutorCompletionService<Pair<List<ArchiveCreator>,String?>>(pool)
        try{
            hosts.forEach{host->work.submit(Callable{
                try{findCreators(host,queries) to null}
                catch(e:Exception){emptyList<ArchiveCreator>() to
                    "${host.title}: ${e.message?:e.javaClass.simpleName}"}
            })}
            val results=ArrayList<ArchiveCreator>().apply{addAll(direct)}
            val errors=ArrayList<String>().apply{addAll(inputErrors)}
            var finished=0
            var successful=0
            val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(55)
            while(finished<hosts.size){
                val remaining=deadline-System.nanoTime()
                if(remaining<=0)break
                val future=work.poll(remaining,TimeUnit.NANOSECONDS)?:break
                val (found,error)=future.get()
                results+=found
                if(error!=null)errors+=error else successful++
                finished++
            }
            if(finished<hosts.size)errors+="${hosts.size-finished} archive(s) timed out"
            return ArchiveCreatorSearch(results.distinctBy{it.url}
                .sortedWith(compareByDescending<ArchiveCreator>{
                    queries.any{query->exactCreator(query,it.name,it.id)}
                }.thenBy{it.name.lowercase(Locale.ROOT)}).take(60),errors,successful)
        }finally{pool.shutdownNow()}
    }
    /** File hosts are service-specific. A path on another archive is not
     * evidence that this creator published it. No transient link is saved. */
    fun fileUrl(host:CreatorArchiveHost,path:String):String? {
        val raw=path.trim()
        if(raw.isEmpty()||raw.startsWith("//")||raw.any{it=='\\'||it=='?'||it=='#'})return null
        val address=when{
            raw.startsWith("https://")->raw
            raw.startsWith("/data/")->host.fileOrigin+raw
            raw.startsWith('/')->host.fileOrigin+"/data"+raw
            else->return null
        }
        val uri=runCatching{URI(address)}.getOrNull()?:return null
        if(uri.rawUserInfo!=null||uri.port !in setOf(-1,443)||!uri.rawPath.startsWith("/data/"))return null
        val domain=uri.host?.lowercase(Locale.ROOT)?:return null
        if(domain!=URI(host.origin).host&&domain!=URI(host.fileOrigin).host&&
            !(host==CreatorArchiveHost.KEMONO&&domain in setOf("n1.kemono.cr","n2.kemono.cr","n3.kemono.cr"))&&
            !(host==CreatorArchiveHost.PAWCHIVE&&domain=="file.pawchive.st"))return null
        if(uri.path.split('/').drop(2).any{it.isBlank()||it=="."||it==".."||
            it.contains('\\')||it.any(Char::isISOControl)})return null
        return address
    }

    /** A rejected foreign or malformed row can never turn a full page into
     * a short final page. Only the original API envelope defines coverage. */
    internal data class Page(val posts:List<ArchivePost>,val rows:Int,val incomplete:Boolean,
                             val more:Boolean){
        fun advance(offset:Long):Long?{
            check(!incomplete){"Incomplete creator listing. The original page is retained."}
            return if(more)Math.addExact(offset,50L) else null
        }
    }

    internal fun parsePage(json:String,creator:ArchiveCreator):Page {
        val root=if(json.trimStart().startsWith("["))null else JSONObject(json)
        val records=if(root==null)JSONArray(json) else root.optJSONArray("posts")
            ?:throw IllegalArgumentException("The publisher did not return a post listing")
        val posts=ArrayList<ArchivePost>()
        val ids=hashSetOf<String>()
        var partial=records.length()>50
        for(i in 0 until records.length()){
            val obj=records.optJSONObject(i)
            if(obj==null){partial=true;continue}
            val id=obj.optString("id")
            if(!validSegment(id)||!ids.add(id)||
                obj.optString("service").ifBlank{creator.service}!=creator.service||
                obj.optString("user").ifBlank{creator.id}!=creator.id){
                partial=true
                continue
            }
            val files=ArrayList<ArchiveFile>();val seen=HashSet<String>()
            fun add(file:JSONObject?){
                if(file==null){partial=true;return}
                val url=fileUrl(creator.host,file.optString("path"))
                if(url==null){partial=true;return}
                if(!seen.add(url))return
                val name=file.optString("name").ifBlank{
                    URI(url).path.substringAfterLast('/').ifBlank{"attachment"}
                }.take(180)
                files+=ArchiveFile(name,url)
            }
            val main=obj.optJSONObject("file")
            if(main!=null){if(main.length()>0)add(main)}
            else if(obj.has("file")&&!obj.isNull("file"))partial=true
            val attachments=obj.optJSONArray("attachments")
            if(attachments!=null){
                // The response itself is bounded. Never silently drop
                // attachments past an arbitrary per-post prefix.
                for(j in 0 until attachments.length())add(attachments.optJSONObject(j))
            }else if(obj.has("attachments")&&!obj.isNull("attachments"))partial=true
            posts+=ArchivePost(creator,id,
                obj.optString("title").ifBlank{"Post $id"}.take(180),
                obj.optString("published").take(40),files)
        }
        val declared=root?.opt("has_more") as? Boolean
        if(root!=null&&(root.has("error")&&!root.isNull("error") ||
                root.has("has_more")&&declared==null))partial=true
        if(declared==true&&records.length()!=50)partial=true
        if(root!=null&&root.has("next")&&!root.isNull("next")&&records.length()!=50)partial=true
        return Page(posts,records.length(),partial,declared?: (records.length()==50))
    }
    internal fun parsePosts(json:String,creator:ArchiveCreator)=parsePage(json,creator).posts

    internal fun page(creator:ArchiveCreator,offset:Long):Page {
        require(validSegment(creator.id)&&validSegment(creator.service))
        require(offset>=0L&&offset%50L==0L){"Invalid page offset"}
        val url="${creator.host.origin}/api/v1/${creator.service}/user/${creator.id}/posts?o=$offset"
        return parsePage(response(connect(url)),creator)
    }
    fun posts(creator:ArchiveCreator,offset:Int):List<ArchivePost> =page(creator,offset.toLong()).let{
        check(!it.incomplete){"The creator page could not be verified"}
        it.posts
    }
}
// Isolated storage; no migrations or modifications to Pixiv, Kyora or X databases.
object CreatorArchiveStore {
    private fun prefs(c:Context)=c.getSharedPreferences("asterion_creator_archives",Context.MODE_PRIVATE)
    fun list(c:Context):List<ArchiveCreator> = runCatching {
        val a=JSONArray(prefs(c).getString("creators","[]"))
        (0 until a.length()).mapNotNull{i->
            val o=a.optJSONObject(i)?:return@mapNotNull null
            val host=runCatching{CreatorArchiveHost.valueOf(o.optString("host"))}.getOrNull()
                ?:return@mapNotNull null
            CreatorArchives.parseCreatorUrl("${host.origin}/${o.optString("service")}/user/${o.optString("id")}")
                ?.copy(name=o.optString("name").take(180))
        }.distinctBy{it.url}
    }.getOrDefault(emptyList())
    @Synchronized fun set(c:Context,creator:ArchiveCreator,enabled:Boolean){
        require(CreatorArchives.parseCreatorUrl(creator.url)?.url==creator.url)
        val previous=list(c)
        val all=previous.filterNot{it.url==creator.url}.toMutableList()
        if(enabled)all.add(creator)
        val a=JSONArray()
        all.forEach{a.put(JSONObject().put("host",it.host.name).put("service",it.service)
            .put("id",it.id).put("name",it.name))}
        val editor=prefs(c).edit().putString("creators",a.toString())
        fun persist(){check(editor.commit()){"Unable to retain this creator"}}
        if(previous.any{it.url==creator.url}!=enabled)
            CreatorArchiveScheduler.membershipChanged(c,creator,::persist)
        else persist()
        CreatorArchiveScheduler.ensure(c)
    }
    fun isSaved(c:Context,creator:ArchiveCreator)=list(c).any{it.url==creator.url}
}

object CreatorArchiveDownloads {
    data class Result(val queued:Int,val skipped:Int,val failed:Int,val deferred:Int=0,
                      val manualPost:String?=null,val reason:String?=null)
    private fun filename(s:String):String=s.substringAfterLast('/').replace(
        Regex("[^\\p{L}\\p{N}._ -]"),"_").trim().take(85).ifBlank{"file"}
    fun enqueue(context:Context,posts:List<ArchivePost>,maxFiles:Int=40,
                authorized:()->Boolean={true},origin:String?=null):Result {
        fun current(){
            if(Thread.currentThread().isInterrupted||!AppPower.enabled(context)||!authorized())
                throw InterruptedException("Creator queue authorization changed")
        }
        if(!AppPower.enabled(context))return Result(0,0,posts.sumOf{it.files.size})
        var queued=0;var skipped=0;var failed=0;var deferred=0
        var videoQueued=false
        var manualPost:String?=null
        var problem:String?=null
        CrossSourceDedup(context).use{claims->
            com.asterion.videoflow.VideoDb(context).use{videos->
                for(post in posts)for((index,file) in post.files.withIndex()){
                    current()
                    if(origin!=null&&CreatorTransferGrant.state(videos,origin,post.creator)!=CreatorTransferGrant.State.ACTIVE)
                        throw InterruptedException("Creator transfer grant changed")
                    if(CreatorArchives.fileUrl(post.creator.host,file.url)!=file.url){failed++;continue}
                    val kind=ArchiveContent.category(file,post)
                    // VideoFlow owns and deduplicates its own persistent queue. A cached
                    // video (including full-only holds) must not consume the per-page 40
                    // new-download budget, or dense creator pages never finish backfill.
                    if(kind==ArchiveSection.VIDEOS){
                        val already=videos.hasVideo(file.url)
                        if(already){skipped++;continue}
                        if(queued>=maxFiles){deferred++;continue}
                        current()
                        val accepted=runCatching{
                            videos.addVideo(file.url,post.title+" · "+file.title,0L,origin?:"user")
                        }.getOrDefault(false)
                        if(accepted){
                            queued++
                            videoQueued=true
                        }else failed++
                        continue
                    }
                    // Keep user-selected original actions explicit. A scan
                    // must never issue unrestricted DownloadManager requests
                    // that would outlive a source pause or Unfollow.
                    current()
                    try{
                        NexusDirectAcquisitionWorker.recoverOffer(context,claims,file.url)
                        if(origin==null)claims.requestDismissed(file.url)
                        if(claims.alreadyHandled(file.url)){skipped++;continue}
                        if(queued>=maxFiles){deferred++;continue}
                        current()
                        val accepted=if(origin==null){
                            val name="${post.id}_${index+1}_${filename(file.title)}"
                            NexusDownloadStaging.enqueue(context,file.url,kind.folder,name,null)!=null
                        }else{
                            val entry=CreatorAttachment.from(post,file,origin)
                            if(entry==null){
                                if(manualPost==null)manualPost=post.id
                                continue
                            }
                            NexusDirectAcquisitionWorker.submitAttachment(context,file.url,entry,claims)!=null
                        }
                        if(accepted)queued++
                        else if(claims.alreadyHandled(file.url))skipped++
                        else deferred++
                    }catch(stopped:InterruptedException){throw stopped}
                    catch(_:NexusDirectAcquisitionWorker.Unconfirmed){deferred++}
                    catch(_:com.asterion.nexus.GalleryDestinationDeferred){
                        problem="Reconnect the selected TeraBox upload destination and retry this page."
                        failed++
                    }catch(_:Exception){failed++}
                }
            }
        }
        if(videoQueued)com.asterion.videoflow.VideoEngine.launch(context,false)
        return Result(queued,skipped,failed,deferred,manualPost,problem)
    }
}
