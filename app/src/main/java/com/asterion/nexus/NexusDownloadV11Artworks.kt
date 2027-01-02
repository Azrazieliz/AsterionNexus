package com.asterion.nexus

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import com.azrael.galleryflow.OriginalPayloadVerifier
import com.azrael.galleryflow.GalleryRangePolicy
import com.azrael.galleryflow.GalleryV11RangePin
import com.azrael.galleryflow.GalleryV11RangePolicy
import com.azrael.galleryflow.MediaKind
import com.azrael.pixivdumpsync.PixivApi
import com.azrael.pixivdumpsync.SessionStore
import com.azrael.pixivdumpsync.XOriginalPhotoSelection
import com.asterion.videoflow.NetworkRoute
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Native provider methods only; no donor jobs, account activation switches,
 * transfer scheduler, likes, publication or download-completion store. */
internal object NexusDownloadV11Artworks:NexusDownloadV11Contract.Adapter {
    private val pixivHosts=setOf("pixiv.net","www.pixiv.net")
    private val xHosts=setOf("x.com","www.x.com","twitter.com","www.twitter.com")
    private val pixivOrigin="https://www.pixiv.net"
    private val xOrigin="https://x.com"
    private val p=NexusCorpusProtocol
    private fun host(url:String)=runCatching{URI(url).host?.lowercase()}.getOrNull()
    private fun pixiv(source:NexusDownloadV11Contract.Source)=host(source.url) in pixivHosts
    const val FOLLOWING_ROSTER_QUERY="asterion:following-roster"
    override fun supports(source:NexusDownloadV11Contract.Source)=source.module=="Artworks"&&host(source.url) in (pixivHosts+xHosts)
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Artwork acquisition paused")}
    private fun owner(c:Context)=SessionStore.verifiedAccount(c)?:throw IOException("Connect your Pixiv account once to use its catalogue.")
    private fun api(c:Context,account:String)=PixivApi(c,account,false)
    private fun digest(value:String)=p.digest(value)
    /** Entire verified roster, paged for display only. An unavailable
     * account never masquerades as a verified empty Following snapshot. */
    /** Follow and unfollow are account mutations, not local monitor changes.
     * This method is called only from the owner's named UI actions. */
    fun changeFollowing(c:Context,source:NexusDownloadV11Contract.Source,profile:String,desired:Boolean,expectedArtistId:String?=null,expectedAccount:String?=null,stop:()->Boolean){
        require(supports(source));active(stop)
        if(pixiv(source)){
            val id=profile.trim().let{value->Regex("[1-9][0-9]*").matchEntire(value)?.value
                ?:Regex("https://(?:www\\.)?pixiv\\.net/(?:en/)?users/([1-9][0-9]*)(?:[/?#].*)?").matchEntire(value)?.groupValues?.get(1)}
                ?:throw IOException("Enter an exact Pixiv user ID or profile URL")
            val account=owner(c)
            require(expectedAccount==null||expectedAccount==account){"The authenticated Pixiv account changed"}
            val session=api(c,account)
            require((expectedArtistId==null||expectedArtistId==id)&&session.userProfile(id).userId==id&&id!=account)
            NexusDownloadV11PixivFollowSession(c,account,session,stop).use{it.change(id,desired)}
        }else{
            val handle=profile.trim().removePrefix("@").let{value->value.takeIf{it.matches(Regex("[A-Za-z0-9_]{1,15}"))}
                ?:Regex("https://(?:www\\.)?(?:x|twitter)\\.com/([A-Za-z0-9_]{1,15})/?").matchEntire(value)?.groupValues?.get(1)}
                ?:throw IOException("Enter an exact X handle or profile URL")
            val actual=xMeta(c,"https://api.fxtwitter.com/2/profile/$handle",stop).getJSONObject("user")
            val id=actual.getString("id")
            require(actual.getString("screen_name").equals(handle,true)&&id.matches(Regex("[1-9][0-9]*"))&&
                (expectedArtistId==null||expectedArtistId==id)){"X handle no longer belongs to the selected artist"}
            NexusDownloadV11XSession(c,stop).use{session->
                val own=session.followingPage(null)
                require(own.account!=id&&(expectedAccount==null||expectedAccount==own.account)){"The authenticated X account changed"}
                session.setFollowing(handle,id,desired,own.account)
            }
        }
        active(stop)
        NexusDownloadV11Runtime.refreshFollowing(c,source)
    }
    data class ArtistDirectorySnapshot(val account:String,val revision:String)
    /** A stable local roster edition means a changing external follow list
     * cannot reorder offsets while the owner scrolls. */
    fun artistSnapshot(context:Context,source:NexusDownloadV11Contract.Source):ArtistDirectorySnapshot?{
        return NexusDownloadV11ArtCatalogue(context).use{store->
            val account=(if(pixiv(source))SessionStore.verifiedAccount(context) else store.latestAccount(source.id))
                ?:return@use null
            val revision=store.head(source.id,account)?:return@use null
            ArtistDirectorySnapshot(account,revision)
        }
    }
    fun artists(context:Context,source:NexusDownloadV11Contract.Source,offset:Int,count:Int,query:String?=null,
                snapshot:ArtistDirectorySnapshot?=artistSnapshot(context,source)):List<NexusDownloadV11ArtCatalogue.Artist>{
        require(offset>=0&&count>0)
        if(snapshot==null)return emptyList()
        return NexusDownloadV11ArtCatalogue(context).use{store->
            store.rosterPage(source.id,snapshot.account,offset,count,query,snapshot.revision).map{artist->
                val profile=if(pixiv(source))"https://pixiv.net/users/"+artist.id else "https://x.com/"+artist.handle.lowercase()
                val metadata=p.copy(artist.metadata)
                // Reuse only independently observed reciprocal profile
                // links; never merge namesakes or follow another account.
                val links=runCatching{com.azrael.pixivdumpsync.CrossPlatformCreatorDb(context).use{db->
                    db.readableDatabase.rawQuery(
                        "SELECT source,profile,evidence,seen FROM profile_links WHERE (source=? OR profile=?) AND evidence LIKE 'Reciprocal%'",
                        arrayOf(profile,profile)).use{rows->buildList{while(rows.moveToNext()){
                        val other=if(rows.getString(0)==profile)rows.getString(1) else rows.getString(0)
                        if(host(other) in (pixivHosts+xHosts))add(JSONObject().put("url",other).put("observedAt",rows.getLong(3)).put("evidence",rows.getString(2)))
                    }}}
                }}.getOrDefault(emptyList())
                val retained=(store.reciprocalLinks(pixiv(source),artist.id)+links).distinctBy{it.getString("url")}
                if(retained.isNotEmpty())metadata.put("verifiedProfileLinks",JSONArray(retained))
                artist.copy(metadata=metadata)
            }
        }
    }

    private fun fileDigest(file:File,stop:()->Boolean):String{
        val md=MessageDigest.getInstance("SHA-256")
        file.inputStream().use{input->val bytes=ByteArray(131072);while(true){active(stop);val n=input.read(bytes);if(n<0)break;if(n>0)md.update(bytes,0,n)}}
        return p.hex(md.digest())
    }
    private fun prefix(file:File):ByteArray=file.inputStream().use{input->
        val bytes=ByteArray(512);var used=0
        while(used<bytes.size){val n=input.read(bytes,used,bytes.size-used);if(n<0)break;if(n>0)used+=n}
        bytes.copyOf(used)
    }
    private fun urlAddress(raw:String,allowed:(String)->Boolean):URI{
        val u=URI(raw)
        require(u.scheme=="https"&&u.userInfo==null&&u.port in setOf(-1,443)&&u.fragment==null&&allowed(u.host.orEmpty().lowercase())){"Original media origin not verified"}
        return u
    }
    private fun pixivCdn(host:String)=host=="i.pximg.net"||host.endsWith(".pximg.net")
    private fun xCdn(host:String)=host in setOf("pbs.twimg.com","video.twimg.com")
    private fun mimeFromPath(address:String):Pair<String,String>{
        val ext=URI(address).path.substringAfterLast('.',"").lowercase()
        val mime=when(ext){"jpg","jpeg"->"image/jpeg";"png"->"image/png";"gif"->"image/gif";"webp"->"image/webp";"avif"->"image/avif";"mp4"->"video/mp4";"webm"->"video/webm";"zip"->"application/zip";else->throw IOException("Unknown original format")}
        return mime to ext
    }

    private fun pixivCompleteWork(source:NexusDownloadV11Contract.Source,api:PixivApi,account:String,id:String,
                          followed:Boolean,scope:String,preview:PixivApi.ArtworkPreview?=null,stop:()->Boolean):NexusDownloadV11Contract.Work{
        active(stop)
        val d=api.artworkDetail(id)
        require(d.id==id&&d.userId.matches(Regex("[1-9][0-9]*"))&&d.pageCount>0)
        if(preview!=null)require(preview.userId==d.userId){"Pixiv post artist changed"}
        val manga=d.illustType==1
        val members=if(d.illustType==2){
            val ugoira=api.ugoira(id);urlAddress(ugoira.originalZip,::pixivCdn)
            val frames=JSONArray(ugoira.frames.map{JSONObject().put("file",it.file).put("delay",it.delay)})
            listOf(NexusDownloadV11Contract.Member("pixiv:$id:ugoira",ugoira.originalZip,"Pixiv-$id.ugoira.zip","application/zip",
                method="pixiv-ugoira",metadata=JSONObject().put("frames",frames).put("sourceMime",ugoira.mime).toString()))
        }else{
            // The original endpoint's roster is authoritative for every
            // page count, independent of gallery preview and tag metadata.
            val urls=if(d.pageCount==1&&d.originalUrl!=null)listOf(d.originalUrl) else api.pageOriginalUrls(id)
            require(urls.size==d.pageCount&&urls.distinct().size==urls.size){"Pixiv original page roster incomplete"}
            urls.mapIndexed{i,url->
                urlAddress(url,::pixivCdn)
                val (mime,ext)=mimeFromPath(url);require(mime.startsWith("image/"))
                NexusDownloadV11Contract.Member("pixiv:$id:p$i",url,"Pixiv-$id-p"+i.toString().padStart(6,'0')+"."+ext,mime,
                    method="pixiv-original",destinationModule=if(manga)"Books" else null)
            }
        }
        active(stop)
        val edition=digest(JSONArray(members.map{JSONObject().put("url",it.url).put("metadata",it.metadata)}).toString())
        val metadata=JSONObject().put("site","Pixiv").put("postId",id).put("artistId",d.userId)
            .put("artist",preview?.userId?:d.userId).put("scope",scope).put("account",account)
            .apply{d.artistName?.let{put("artistName",it);put("creator",it)}}
            .put("url","$pixivOrigin/artworks/$id").put("workUrl","$pixivOrigin/artworks/$id").put("preview",d.thumbnailUrl).put("tags",JSONArray(d.tags))
            // Preserve the actual publication's lexical evidence separately
            // from preference/search tags. Publisher aliases remain one fact.
            .put("publisherTagEvidence",JSONObject().put("kind","pixiv-publication")
                .put("aliases",JSONArray(d.publisherTagAliases.map{JSONArray(it)}))
                .put("description",d.description?:JSONObject.NULL).put("publicationScope",if(d.pageCount==1)"single-original"else "multi-original"))
            .put("followedArtist",followed).put("platformRecommendation",scope=="recommendation").put("originalPages",d.pageCount).put("illustrationType",d.illustType)
            .put("destinationCategory",if(manga)"comics" else "kuroha")
            .apply{if(d.width!=null&&d.height!=null)put("previewWidth",d.width).put("previewHeight",d.height)}
            // External bookmarks are completion markers only; never taste
            // evidence or authority to skip original acquisition.
        return NexusDownloadV11Contract.Work(digest(source.id+"\u0000pixiv:$id:$edition"),source.id,"Artworks",
            d.title.ifBlank{"Pixiv $id"},"pixiv:artwork:$id",edition,members,true,metadata.toString(),
            if(manga)"pixiv-manga-post" else if(d.illustType==2)"animation" else "original",followed=followed,
            required=scope in setOf("history","following","recommendation"))
    }

    private fun pixivWork(source:NexusDownloadV11Contract.Source,api:PixivApi,account:String,id:String,
                          followed:Boolean,scope:String,preview:PixivApi.ArtworkPreview?=null,stop:()->Boolean):NexusDownloadV11Contract.Work{
        return try{pixivCompleteWork(source,api,account,id,followed,scope,preview,stop)}
        catch(problem:Exception){
            active(stop)
            val issue=com.azrael.pixivdumpsync.PixivAccountPolicy.issue(problem)
            if(com.azrael.pixivdumpsync.PixivAccountPolicy.cancelled(problem)||issue!=com.azrael.pixivdumpsync.PixivAccountIssue.RESPONSE)throw problem
            // A missing/unavailable individual post does not stop every
            // other followed artist. Retain its identity without inventing
            // an original roster; it is not acknowledged as covered.
            val metadata=JSONObject().put("site","Pixiv").put("postId",id).put("account",account)
                .put("artistId",preview?.userId).put("preview",preview?.thumbnailUrl).put("scope",scope)
                .put("url","$pixivOrigin/artworks/$id").put("workUrl","$pixivOrigin/artworks/$id")
                .put("inventoryState","original-metadata-pending").put("destinationCategory","kuroha")
            NexusDownloadV11Contract.Work(digest(source.id+"\u0000pixiv:$id:pending"),source.id,"Artworks",
                preview?.title?.ifBlank{"Pixiv $id"}?:"Pixiv $id","pixiv:artwork:$id","pending-original",emptyList(),false,metadata.toString(),followed=followed,
                required=scope in setOf("history","following","recommendation"))
        }
    }
    private fun pixivRosterPage(source:NexusDownloadV11Contract.Source,api:PixivApi,account:String,
                                store:NexusDownloadV11ArtCatalogue,cur:JSONObject,stop:()->Boolean):NexusDownloadV11Contract.Page{
        val run=cur.optString("followRun").ifBlank{UUID.randomUUID().toString().also{cur.put("followRun",it)}}
        val section=cur.optString("followSection","show")
        val offset=cur.optInt("followOffset",0)
        active(stop)
        val response=api.followingPage(account,section,offset)
        require(response.total>=0)
        val oldTotal=cur.optInt("followTotal",-1)
        if(oldTotal>=0&&oldTotal!=response.total){
            // Exact source total changed. Restart this uncommitted candidate,
            // leaving the prior complete roster intact.
            store.releaseCandidate(source.id,account,run)
            return page(emptyList(),JSONObject().put("account",account))
        }
        val next=offset+response.profiles.size
        require(next<=response.total&&(next==response.total||response.profiles.isNotEmpty()))
        val artists=response.profiles.map{profile->NexusDownloadV11ArtCatalogue.Artist(profile.userId,profile.name,
            JSONObject().put("image",profile.imageUrl).put("url","$pixivOrigin/users/"+profile.userId)
                .put("previews",JSONArray(profile.previews.map{JSONObject().put("id",it.id).put("url",it.thumbnailUrl).put("title",it.title)})))}
        try{store.stageRoster(source.id,account,run,"$section:$offset",artists)}
        catch(changed:IllegalArgumentException){
            store.releaseCandidate(source.id,account,run);return page(emptyList(),JSONObject().put("account",account))
        }
        if(next<response.total)return page(emptyList(),cur.put("followOffset",next).put("followTotal",response.total))
        if(section=="show")return page(emptyList(),cur.put("followSection","hide").put("followOffset",0)
            .put("showTotal",response.total).put("followTotal",-1))
        require(api.currentUserId()==account)
        val revision=try{store.completeRoster(source.id,account,run,cur.getInt("showTotal")+response.total)}
        catch(changed:IllegalArgumentException){store.releaseCandidate(source.id,account,run);return page(emptyList(),JSONObject().put("account",account))}
        return page(emptyList(),JSONObject().put("account",account).put("roster",revision).put("releaseFollowRun",run))
    }
    internal enum class ArtistCursorAction{RESTART_AUTHENTICATED,INDEPENDENT_PUBLIC,DEFER}
    internal fun artistCursorRecovery(authenticated:Boolean,rejected:Boolean,alreadyReset:Boolean):ArtistCursorAction=
        if(!authenticated)ArtistCursorAction.DEFER else if(rejected&&!alreadyReset)ArtistCursorAction.RESTART_AUTHENTICATED
        else ArtistCursorAction.INDEPENDENT_PUBLIC
    private fun cursor(raw:String?)=raw?.let{JSONObject(it)}?:JSONObject()
    private fun page(works:List<NexusDownloadV11Contract.Work>,next:JSONObject?)=
        NexusDownloadV11Contract.Page(works,next?.toString(),next==null)
    private fun discoverPixiv(c:Context,source:NexusDownloadV11Contract.Source,scope:NexusDownloadV11Contract.Scope,
                              raw:String?,query:String?,stop:()->Boolean):NexusDownloadV11Contract.Page{
        val account=owner(c);val api=api(c,account);val cur=cursor(raw)
        if(cur.has("account")&&cur.getString("account")!=account){
            // A new verified account starts its own catalogue frontier;
            // the former account's roster, originals and pending jobs stay.
            return page(emptyList(),JSONObject().put("account",account))
        }
        cur.put("account",account)
        NexusDownloadV11ArtCatalogue(c).use{store->
            cur.optJSONObject("ack")?.let{ack->
                val ids=ack.getJSONArray("ids");store.acknowledge(source.id,account,ack.getString("artist"),
                    (0 until ids.length()).map(ids::getString));cur.remove("ack")
            }
            cur.optJSONObject("releaseSnapshot")?.let{ack->
                store.releasePosts(source.id,account,ack.getString("run"),ack.getString("artist"))
                cur.remove("releaseSnapshot")
            }
            if(cur.optBoolean("finished"))return NexusDownloadV11Contract.Page(emptyList(),null,!cur.optBoolean("recommendationDeferred"))
            fun acknowledgeLater(artist:String,works:List<NexusDownloadV11Contract.Work>){
                cur.put("ack",JSONObject().put("artist",artist).put("ids",JSONArray(works.filter{it.completeInventory}.map{
                    JSONObject(it.metadata).getString("postId")
                })))
            }
            when(scope){
                NexusDownloadV11Contract.Scope.HISTORY->{
                    val currentRoster=store.head(source.id,account)
                        ?:return NexusDownloadV11Contract.Page(emptyList(),null,false)
                    if(!cur.has("roster"))return page(emptyList(),JSONObject().put("account",account).put("roster",currentRoster))
                    val revision=cur.getString("roster")
                    cur.optString("releaseFollowRun").takeIf{it.isNotBlank()}?.let{store.releaseCandidate(source.id,account,it);cur.remove("releaseFollowRun")}
                    val run=cur.optString("run").ifBlank{UUID.randomUUID().toString().also{cur.put("run",it)}}
                    var artistPosition=cur.optInt("artist",0);var postPosition=cur.optInt("post",0)
                    while(true){
                        active(stop)
                        val artist=store.artist(source.id,account,revision,artistPosition)?:return NexusDownloadV11Contract.Page(emptyList(),null,!cur.optBoolean("historyIncomplete"))
                        if(!store.hasArtist(source.id,account,artist.id)){
                            cur.put("releaseSnapshot",JSONObject().put("run",run).put("artist",artist.id))
                            return page(emptyList(),cur.put("artist",artistPosition+1).put("post",0))
                        }
                        if(postPosition==0)verifyPixivIdentity(c,source,account,revision,artist,store,api,stop)
                        val count=store.postCount(source.id,account,run,artist.id)?:kotlin.run{
                            val known=store.seen(source.id,account,artist.id)
                            val ids=try{api.userArtworkIds(artist.id).filterNot{it in known}.sortedBy{it.toLong()}}
                            catch(problem:Exception){
                                active(stop)
                                val policy=com.azrael.pixivdumpsync.PixivAccountPolicy
                                if(policy.cancelled(problem)||policy.issue(problem)!=com.azrael.pixivdumpsync.PixivAccountIssue.RESPONSE)throw problem
                                // An incomplete individual artist response must
                                // not pin this entire history frontier. Do not
                                // acknowledge its inventory. The next incomplete
                                // pass retries it; unrelated artists continue.
                                return page(emptyList(),cur.put("historyIncomplete",true).put("artist",artistPosition+1).put("post",0))
                            }
                            store.savePosts(source.id,account,run,artist.id,ids);ids.size
                        }
                        if(postPosition>=count){
                            // Advance a single provider roster at a time; even
                            // thousands of fully covered artists cannot hold
                            // the shared catalogue lane for an entire pass.
                            cur.put("releaseSnapshot",JSONObject().put("run",run).put("artist",artist.id))
                            return page(emptyList(),cur.put("artist",artistPosition+1).put("post",0))
                        }
                        val ids=store.posts(source.id,account,run,artist.id,postPosition,12)
                        val works=ids.map{id->pixivWork(source,api,account,id,true,"history",stop=stop)}
                        acknowledgeLater(artist.id,works)
                        return page(works,cur.put("artist",artistPosition).put("post",postPosition+ids.size))
                    }
                }
                NexusDownloadV11Contract.Scope.RELEASES->{
                    // Recommendation batch first; failure must not
                    // masquerade as an empty successful feed. Each new
                    // discovery scope observes the native recommendation
                    // service again, separately from followed releases.
                    if(!cur.optBoolean("recommendation")){
                        val runId=cur.optString("recommendedRun").ifBlank{UUID.randomUUID().toString().also{cur.put("recommendedRun",it)}}
                        val count=store.postCount(source.id,account,runId,"recommendations")?:try{
                            val known=store.seen(source.id,account,"recommendations")
                            val ids=api.recommendationArtworks().map{it.id}.filterNot{it in known}
                            store.savePosts(source.id,account,runId,"recommendations",ids);ids.size
                        }catch(problem:Exception){
                            active(stop)
                            if(com.azrael.pixivdumpsync.PixivAccountPolicy.cancelled(problem))throw problem
                            return page(emptyList(),cur.put("recommendation",true).put("recommendationDeferred",true).put("page",1))
                        }
                        val offset=cur.optInt("recommendedOffset",0)
                        val ids=store.posts(source.id,account,runId,"recommendations",offset,12)
                        val works=ids.map{id->pixivWork(source,api,account,id,false,"recommendation",stop=stop)}
                        acknowledgeLater("recommendations",works)
                        if(offset+ids.size>=count)cur.put("recommendation",true).put("page",1)
                            .put("releaseSnapshot",JSONObject().put("run",runId).put("artist","recommendations"))
                        else cur.put("recommendedOffset",offset+ids.size)
                        return page(works,cur)
                    }
                    val n=cur.optInt("page",1)
                    val response=api.followingFeedPage(n)
                    val known=store.seen(source.id,account,"following-feed")
                    val works=response.items.filterNot{it.id in known}.map{preview->pixivWork(source,api,account,preview.id,true,"following",preview,stop)}
                    acknowledgeLater("following-feed",works)
                    if(response.isLastPage||response.items.isNotEmpty()&&response.items.all{it.id in known})cur.put("finished",true)
                    else cur.put("page",n+1)
                    return page(works,cur)
                }
                else->{
                    val term=query.orEmpty().trim()
                    val exact=Regex("^https://(?:www\\.)?pixiv\\.net/artworks/([1-9][0-9]*)(?:[?#].*)?$").matchEntire(term)
                    if(exact!=null)return page(listOf(pixivWork(source,api,account,exact.groupValues[1],false,"selected",stop=stop)),null)
                    val artist=Regex("^https://(?:www\\.)?pixiv\\.net/users/([1-9][0-9]*)(?:[/?#].*)?$").matchEntire(term)
                    if(artist!=null){
                        val id=artist.groupValues[1];val run=cur.optString("run").ifBlank{UUID.randomUUID().toString().also{cur.put("run",it)}}
                        val count=store.postCount(source.id,account,run,id)?:api.userArtworkIds(id).sortedBy{it.toLong()}.let{ids->store.savePosts(source.id,account,run,id,ids);ids.size}
                        val offset=cur.optInt("offset",0)
                        val ids=store.posts(source.id,account,run,id,offset,12)
                        return page(ids.map{pixivWork(source,api,account,it,false,"search",stop=stop)},if(offset+ids.size>=count)null else cur.put("offset",offset+ids.size))
                    }
                    val n=cur.optInt("page",1);val result=api.searchArtworks(term,n)
                    val fingerprint=digest(result.items.joinToString(":"){it.id})
                    if(!result.isLastPage&&cur.optString("pageDigest")==fingerprint)
                        return NexusDownloadV11Contract.Page(emptyList(),null,false)
                    return page(result.items.map{pixivWork(source,api,account,it.id,false,"search",it,stop)},
                        if(result.isLastPage)null else cur.put("page",n+1).put("pageDigest",fingerprint))
                }
            }
        }
    }

    private fun normalizedProfile(url:String):Pair<String,String>?=com.azrael.pixivdumpsync.CrossPlatformProfileParser.normalized(url)
    private fun xExplicitProfileLinks(profile:JSONObject):List<String>{
        val out=linkedSetOf<String>()
        // Provider-declared expanded profile URL fields only, never
        // social posts, mentions, biographies containing arbitrary text or
        // a guessed equivalence from similar names.
        for(key in listOf("website","url")){
            when(val value=profile.opt(key)){
                is JSONObject->for(field in listOf("expanded_url","url"))value.optString(field).takeIf{it.startsWith("https://")}?.let(out::add)
                is String->if(value.startsWith("https://"))out.add(value)
            }
        }
        profile.optJSONObject("entities")?.optJSONObject("url")?.optJSONArray("urls")?.let{rows->
            for(i in 0 until rows.length())rows.getJSONObject(i).optString("expanded_url").takeIf{it.startsWith("https://")}?.let(out::add)
        }
        return out.toList()
    }
    private fun verifyPixivIdentity(c:Context,source:NexusDownloadV11Contract.Source,account:String,revision:String,
                                     artist:NexusDownloadV11ArtCatalogue.Artist,store:NexusDownloadV11ArtCatalogue,api:PixivApi,stop:()->Boolean){
        if(System.currentTimeMillis()-artist.metadata.optLong("identityChecked")<86_400_000L)return
        try{
            active(stop)
            val actual=api.userProfile(artist.id);require(actual.userId==artist.id)
            val pixivUrl="https://pixiv.net/users/"+artist.id
            for(link in actual.socialUrls.mapNotNull(::normalizedProfile).filter{it.second=="X"}){
                active(stop)
                val handle=URI(link.first).path.trim('/')
                val profile=xMeta(c,"https://api.fxtwitter.com/2/profile/"+handle,stop).getJSONObject("user")
                val xId=profile.getString("id");val actualHandle=profile.getString("screen_name")
                require(actualHandle.equals(handle,true)&&xId.matches(Regex("[1-9][0-9]*")))
                if(xExplicitProfileLinks(profile).mapNotNull(::normalizedProfile).any{it.first==pixivUrl})
                    store.reciprocal(artist.id,xId,actualHandle,pixivUrl,link.first)
            }
            store.markIdentityChecked(source.id,account,revision,artist.id,JSONObject().put("displayName",actual.name).put("image",actual.imageUrl))
        }catch(problem:Exception){active(stop);if(com.azrael.pixivdumpsync.PixivAccountPolicy.cancelled(problem))throw problem}
    }
    private fun verifyXIdentity(c:Context,source:NexusDownloadV11Contract.Source,account:String,revision:String,
                                artist:NexusDownloadV11ArtCatalogue.Artist,store:NexusDownloadV11ArtCatalogue,stop:()->Boolean){
        if(System.currentTimeMillis()-artist.metadata.optLong("identityChecked")<86_400_000L)return
        val pixivAccount=SessionStore.verifiedAccount(c)?:return
        try{
            active(stop)
            val profile=xMeta(c,"https://api.fxtwitter.com/2/profile/"+artist.handle,stop).getJSONObject("user")
            require(profile.getString("id")==artist.id)
            val actualHandle=profile.getString("screen_name")
            require(actualHandle.equals(artist.handle,true))
            val xUrl="https://x.com/"+actualHandle.lowercase()
            val pixivApi=api(c,pixivAccount)
            for(link in xExplicitProfileLinks(profile).mapNotNull(::normalizedProfile).filter{it.second=="PIXIV"}){
                val id=URI(link.first).path.substringAfterLast('/')
                val actual=pixivApi.userProfile(id)
                if(actual.userId==id&&actual.socialUrls.mapNotNull(::normalizedProfile).any{it.first.equals(xUrl,true)})
                    store.reciprocal(id,artist.id,actualHandle,link.first,xUrl)
            }
            store.markIdentityChecked(source.id,account,revision,artist.id,JSONObject().put("displayName",profile.optString("name")).put("image",profile.optString("avatar_url")))
        }catch(problem:Exception){active(stop);if(com.azrael.pixivdumpsync.PixivAccountPolicy.cancelled(problem))throw problem}
    }
    /** Existing public numeric metadata method is retained without sending
     * account cookies or falling back to a replaced screen name. */
    private fun xMeta(c:Context,address:String,stop:()->Boolean):JSONObject{
        val route=NetworkRoute.bindAcquisition(c,xOrigin,address)
        val u=urlAddress(address){it=="api.fxtwitter.com"}
        active(stop)
        val conn=route.open(u.toString())
        try{
            conn.instanceFollowRedirects=false;conn.connectTimeout=15000;conn.readTimeout=30000
            conn.setRequestProperty("Accept","application/json");conn.setRequestProperty("User-Agent","Asterion Nexus")
            val status=conn.responseCode
            if(status !in 200..299)throw com.azrael.pixivdumpsync.HttpStatusException(status,"X public metadata HTTP $status")
            val root=JSONObject(conn.inputStream.bufferedReader().use{it.readText()})
            active(stop);route.checkCurrent();return root
        }finally{conn.disconnect()}
    }
    private fun xWork(source:NexusDownloadV11Contract.Source,post:JSONObject,scope:String,followed:Boolean,account:String?=null):NexusDownloadV11Contract.Work?{
        val id=post.optString("id");val artist=post.optJSONObject("author")?:return null
        val artistId=artist.optString("id");require(id.matches(Regex("[1-9][0-9]*"))&&artistId.matches(Regex("[1-9][0-9]*")))
        val members=mutableListOf<NexusDownloadV11Contract.Member>()
        var total=0;var complete=!post.optBoolean("mediaRosterIncomplete")
        fun member(raw:JSONObject,kind:String,index:Int){
            total++
            if(raw.optBoolean("conflicted")){complete=false;return}
            try{
            val mediaId=raw.optString("id").ifBlank{index.toString()}
            var method="x-original"
            val address=if(kind=="photo"){
                val url=raw.optString("url")
                if(url.isBlank()){complete=false;return}
                XOriginalPhotoSelection.original(url)
            }else{
                // Prefer the highest actually offered original MP4 variant.
                val variants=raw.optJSONArray("variants")
                val mp4=(0 until (variants?.length()?:0)).map{variants!!.getJSONObject(it)}
                    .filter{it.optString("content_type")=="video/mp4"&&it.optString("url").isNotBlank()}
                    .maxByOrNull{it.optLong("bitrate",0)}
                val direct=mp4?.optString("url")?:raw.optString("url")
                if(direct.isNotBlank()&&URI(direct).path.endsWith(".mp4",true))direct
                else{
                    val segmented=(0 until (variants?.length()?:0)).map{variants!!.getJSONObject(it)}
                        .firstOrNull{variant->
                            variant.optString("content_type").lowercase() in setOf("application/x-mpegurl","application/vnd.apple.mpegurl","application/dash+xml")&&
                                variant.optString("url").isNotBlank()
                        }?.optString("url")
                        ?:direct.takeIf{it.isNotBlank()&&URI(it).path.let{path->path.endsWith(".m3u8",true)||path.endsWith(".mpd",true)}}
                    if(segmented.isNullOrBlank()){complete=false;return}
                    urlAddress(segmented){it=="video.twimg.com"};method="x-segmented";segmented
                }
            }
            urlAddress(address,::xCdn)
            val (mime,ext)=if(kind=="photo"){
                val fmt=XOriginalPhotoSelection.format(address)
                val actual=XOriginalPhotoSelection.mime(fmt)?:throw IOException("Unknown X original image format")
                actual to XOriginalPhotoSelection.extension(actual)
            }else "video/mp4" to "mp4"
            members+=NexusDownloadV11Contract.Member("x:$id:$mediaId:$index",address,"X-$id-$index.$ext",mime,
                method=method,metadata=JSONObject().put("mediaType",kind).put("mediaId",mediaId)
                    .put("sourceOriginalIdentity","x:media:"+raw.optString("id").ifBlank{raw.optString("media_key").ifBlank{URI(address).host+URI(address).path}})
                    .put("width",raw.opt("width")).put("height",raw.opt("height")).put("durationMs",raw.opt("durationMs"))
                    .put("observedRendition",address).put("observedBitrate",raw.optLong("bitrate",0))
                    .put("referer","$xOrigin/i/web/status/$id").put("refreshLocator",false).toString())
            }catch(problem:Exception){complete=false}
        }
        val browser=post.optJSONArray("media")
        if(browser!=null){
            for(i in 0 until browser.length()){
                val raw=browser.getJSONObject(i);val kind=raw.getString("type")
                if(kind in setOf("photo","video","animated_gif"))member(raw,kind,i) else{complete=false;total++}
            }
        }else{
            val media=post.optJSONObject("media")?:return null
            val rows=media.optJSONArray("all")
            if(rows!=null){
                for(i in 0 until rows.length()){
                    val raw=rows.getJSONObject(i);val kind=raw.optString("type").let{if(it=="image")"photo" else it}
                    if(kind in setOf("photo","video","gif","animated_gif"))member(raw,kind,i) else{complete=false;total++}
                }
            }else{
                val photos=media.optJSONArray("photos");val videos=media.optJSONArray("videos")
                for(i in 0 until (photos?.length()?:0))member(photos!!.getJSONObject(i),"photo",total)
                for(i in 0 until (videos?.length()?:0))member(videos!!.getJSONObject(i),"video",total)
            }
        }
        if(total==0)return null
        // A missing video is not a successful photo-only edition; this
        // catalogue row remains incomplete and the original can be retried.
        // Preserve the old direct edition identity. A prior verified TS
        // attachment remains its own retained representation, not a
        // falsely relabelled MP4 after the segmented engine upgrade.
        val edition=digest(JSONArray(members.map{
            if(it.method=="x-segmented")it.url+"|segment-video/mp4" else it.url
        }).toString()+"|"+total)
        val metadata=JSONObject().put("site","X").put("postId",id).put("artistId",artistId)
            .put("artist",artist.optString("screen_name")).put("scope",scope).put("url","$xOrigin/i/web/status/$id").put("workUrl","$xOrigin/i/web/status/$id")
            .put("account",account).put("followedArtist",followed).put("tags",post.optJSONArray("tags")?:JSONArray()).put("via",post.opt("via"))
            .put("publisherTagEvidence",JSONObject().put("kind","x-publication")
                .put("aliases",JSONArray((post.optJSONArray("tags")?:JSONArray()).let{tags->
                    (0 until tags.length()).mapNotNull{index->tags.opt(index).let{tag->
                        (tag as? String?: (tag as? JSONObject)?.optString("text")?.takeIf{it.isNotBlank()})
                            ?.trim()?.takeIf{it.isNotBlank()}?.let{JSONArray(listOf(it))}
                    }}
                })).put("description",post.optString("text")).put("publicationScope",if(total==1)"single-original"else "multi-original"))
            .put("references",post.optJSONArray("references")?:JSONArray()).put("promoted",post.optBoolean("promoted")).put("replyTo",post.optString("replyTo")).put("platformRecommendation",scope=="recommendation")
            .put("preview",members.firstOrNull{it.mime.startsWith("image/")}?.url)
            .apply{artist.optString("name").takeIf{it.isNotBlank()}?.let{put("artistName",it);put("creator",it)}}
            .put("observedAttachmentCount",total).put("completeAttachmentCount",members.size).put("destinationCategory","x")
            .apply{members.firstOrNull{it.mime.startsWith("image/")}?.let{member->
                val observed=JSONObject(member.metadata)
                val width=observed.optInt("width",0);val height=observed.optInt("height",0)
                if(width>0&&height>0)put("previewWidth",width).put("previewHeight",height)
            }}
        return NexusDownloadV11Contract.Work(digest(source.id+"\u0000x:$id:$edition"),source.id,"Artworks",
            post.optString("text").take(150).ifBlank{"X $id"},"x:post:$id",edition,members,complete&&members.size==total,
            metadata.toString(),followed=followed,required=scope in setOf("history","recommendation","following"))
    }

    /** Public nested quote/repost metadata is not necessarily one level
     * deep. Traverse all explicitly supplied originals; never emit text. */
    private fun publicPostTree(root:JSONObject):List<JSONObject>{
        val seen=hashSetOf<String>();val stack=java.util.ArrayDeque<JSONObject>()
        stack.add(root)
        val rows=mutableListOf<JSONObject>()
        while(stack.isNotEmpty()){
            val post=stack.removeFirst()
            val id=post.optString("id")
            if(!id.matches(Regex("[1-9][0-9]*"))||!seen.add(id))continue
            rows.add(post)
            for(key in listOf("quote","quoted_tweet","retweeted_tweet","reply_to_tweet")){
                post.optJSONObject(key)?.let{child->stack.add(child)}
            }
        }
        return rows
    }
    private fun unresolvedReplyIds(packet:JSONObject):Set<String>{
        val rows=packet.optJSONArray("relatedPostIds")?:return emptySet()
        return (0 until rows.length()).map{rows.optString(it)}.filter{it.matches(Regex("[1-9][0-9]*"))}.toSet()
    }
    private data class PendingResolution(val works:List<NexusDownloadV11Contract.Work>,val terminal:Boolean=false)
    /** A text-only parent is explicitly certified by the actual focal
     * observation. A missing/private post remains retriable, not completed. */
    private fun resolveXPending(c:Context,source:NexusDownloadV11Contract.Source,id:String,scope:String,
                                account:String,stop:()->Boolean):PendingResolution{
        fun work(post:JSONObject)=xWork(source,post,scope,false,account)
        active(stop)
        val public=runCatching{xMeta(c,"https://api.fxtwitter.com/2/status/$id",stop)}.getOrNull()
        active(stop)
        val post=(public?.optJSONObject("tweet")?:public?.optJSONObject("status"))?.takeIf{it.optString("id")==id}
        if(post!=null){
            val works=publicPostTree(post).mapNotNull(::work).distinctBy{it.id}
            if(works.isNotEmpty()&&works.all{it.completeInventory})return PendingResolution(works,true)
        }
        val packet=runCatching{NexusDownloadV11XSession(c,stop).use{it.post(id)}}.getOrNull()
        active(stop)
        val expected=if(account.startsWith("x:"))account else "x:$account"
        if(packet==null||packet.optString("account")!=expected)return PendingResolution(emptyList())
        val roster=packet.getJSONArray("postIds")
        if((0 until roster.length()).none{roster.optString(it)==id})return PendingResolution(emptyList())
        val rows=packet.getJSONArray("posts")
        val related=linkedSetOf(id)
        // Replies to the focal post itself are not automatically expanded;
        // only its actual quote/repost descendants returned by the source.
        var changed=true
        while(changed){
            changed=false
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i);val refs=row.optJSONArray("references")?:JSONArray()
                if((0 until refs.length()).any{refs.getJSONObject(it).optString("postId") in related})
                    changed=related.add(row.getString("id"))||changed
            }
        }
        val works=(0 until rows.length()).mapNotNull{i->rows.getJSONObject(i).takeIf{it.optString("id") in related}?.let(::work)}
        return PendingResolution(works,works.all{it.completeInventory})
    }

    private fun reconcileXFollowing(c:Context,source:NexusDownloadV11Contract.Source,cur:JSONObject,
                                    store:NexusDownloadV11ArtCatalogue,stop:()->Boolean):NexusDownloadV11Contract.Page{
        val run=cur.optString("followRun").ifBlank{UUID.randomUUID().toString().also{cur.put("followRun",it)}}
        val token=cur.optString("followCursor").ifBlank{null}
        val observed=try{NexusDownloadV11XSession(c,stop).use{it.followingPage(token,
            cur.optString("followOwner").ifBlank{null},cur.optString("account").ifBlank{null})}}
        catch(rejected:NexusDownloadV11XSession.ContinuationRejected){
            cur.optString("account").takeIf{it.isNotBlank()}?.let{store.releaseCandidate(source.id,it,run)}
            return page(emptyList(),JSONObject())
        }catch(changed:NexusDownloadV11XSession.AccountChanged){
            cur.optString("account").takeIf{it.isNotBlank()}?.let{store.releaseCandidate(source.id,it,run)}
            return page(emptyList(),JSONObject())
        }
        val account=observed.account
        if(cur.has("account")&&(cur.getString("account")!=account||cur.getInt("followTotal")!=observed.total)){
            cur.optString("account").takeIf{it.isNotBlank()}?.let{store.releaseCandidate(source.id,it,run)}
            return page(emptyList(),JSONObject())
        }
        try{store.stageRoster(source.id,account,run,observed.cursor,observed.artists)}
        catch(changed:IllegalArgumentException){
            store.releaseCandidate(source.id,account,run);return page(emptyList(),JSONObject())
        }
        if(!observed.terminal)return page(emptyList(),cur.put("account",account).put("followTotal",observed.total)
            .put("followOwner",observed.owner).put("followCursor",checkNotNull(observed.next)))
        val revision=try{store.completeRoster(source.id,account,run,observed.total)}
        catch(changed:IllegalArgumentException){store.releaseCandidate(source.id,account,run);return page(emptyList(),JSONObject())}
        store.releaseCandidate(source.id,account,run)
        return page(emptyList(),null)
    }
    private fun discoverX(c:Context,source:NexusDownloadV11Contract.Source,scope:NexusDownloadV11Contract.Scope,raw:String?,
                          query:String?,stop:()->Boolean):NexusDownloadV11Contract.Page{
        val cur=cursor(raw)
        if(scope==NexusDownloadV11Contract.Scope.HISTORY){
            NexusDownloadV11ArtCatalogue(c).use{store->
                val currentAccount=store.latestAccount(source.id)
                    ?:return NexusDownloadV11Contract.Page(emptyList(),null,false)
                val currentRoster=store.head(source.id,currentAccount)
                    ?:return NexusDownloadV11Contract.Page(emptyList(),null,false)
                if(!cur.has("roster"))return page(emptyList(),JSONObject().put("account",currentAccount).put("roster",currentRoster))
                val account=cur.getString("account");val revision=cur.getString("roster")
                cur.optString("releaseFollowRun").takeIf{it.isNotBlank()}?.let{store.releaseCandidate(source.id,account,it);cur.remove("releaseFollowRun")}
                cur.optJSONObject("coverageAck")?.let{ack->
                    store.acknowledgeXCoverage(source.id,account,ack.getString("artist"),ack.getLong("head"))
                    cur.remove("coverageAck")
                }
                cur.optJSONObject("pendingAck")?.let{ack->
                    store.acknowledgeXPending(source.id,account,ack.getString("artist"),ack.getJSONArray("observed"))
                    store.artistPreviews(source.id,account,revision,ack.getString("artist"),ack.getJSONArray("previews"))
                    cur.remove("pendingAck")
                }
                var index=cur.optInt("artist",0)
                val artist=store.artist(source.id,account,revision,index)?:return NexusDownloadV11Contract.Page(emptyList(),null,!cur.optBoolean("historyIncomplete"))
                if(currentAccount!=account)return page(emptyList(),JSONObject().put("account",currentAccount).put("roster",currentRoster))
                if(!store.hasArtist(source.id,account,artist.id)){
                    return page(emptyList(),JSONObject().put("account",account).put("roster",revision).put("artist",index+1))
                }
                if(!cur.has("continuation")&&!cur.has("pendingAfter"))verifyXIdentity(c,source,account,revision,artist,store,stop)
                fun ack(works:List<NexusDownloadV11Contract.Work>,related:Set<String> = emptySet(),terminal:Set<String> = emptySet()){
                    val observed=linkedMapOf<String,Boolean>()
                    related.forEach{id->observed[id]=false}
                    terminal.forEach{id->observed[id]=true}
                    for(w in works){val id=JSONObject(w.metadata).getString("postId");observed[id]=observed[id]==true||w.completeInventory}
                    cur.put("pendingAck",JSONObject().put("artist",artist.id)
                        .put("observed",JSONArray(observed.map{(id,complete)->JSONObject().put("id",id).put("complete",complete)}))
                        .put("previews",JSONArray(works.mapNotNull{w->JSONObject(w.metadata).optString("preview").takeIf{it.isNotBlank()}?.let{url->
                            JSONObject().put("id",JSONObject(w.metadata).getString("postId")).put("url",url).put("title",w.title)
                        }})))
                }
                // Retry previously observed incomplete roster through the
                // exact public post endpoint, without restarting old
                // timeline history or dropping unrelated artist work.
                if(!cur.optBoolean("pendingChecked")){
                    val pending=store.xPending(source.id,account,artist.id)
                    val after=cur.optString("pendingAfter").toLongOrNull()?:0L
                    val ids=pending.filter{it.toLong()>after}.take(12)
                    if(ids.isNotEmpty()){
                        val resolutions=ids.associateWith{id->resolveXPending(c,source,id,"history",account,stop)}
                        val works=resolutions.values.flatMap{it.works}.distinctBy{it.id}
                        ack(works,terminal=resolutions.filterValues{it.terminal}.keys);cur.put("pendingAfter",ids.last())
                        return page(works,cur)
                    }
                    cur.put("pendingChecked",true)
                }
                val continuation=cur.optString("continuation").ifBlank{null}
                val address="https://api.fxtwitter.com/2/profile/id:"+artist.id+"/statuses?count=100"+
                    (continuation?.let{"&cursor="+URLEncoder.encode(it,"UTF-8")}.orEmpty())
                fun advanceArtist(incomplete:Boolean){
                    if(incomplete)cur.put("historyIncomplete",true)
                    index++;cur.put("artist",index)
                    for(field in listOf("continuation","head","historyRoute","historySeen","pendingChecked","pendingAfter","historyCursorReset"))cur.remove(field)
                }
                val route=cur.optString("historyRoute").ifBlank{"authenticated"}
                var authenticated=route=="authenticated"
                val packet=try{if(authenticated){
                    try{NexusDownloadV11XSession(c,stop).use{it.artistTimeline(artist.handle,artist.id,continuation,"x:$account")}}
                    catch(changed:NexusDownloadV11XSession.AccountChanged){return page(emptyList(),JSONObject())}
                    catch(rejected:NexusDownloadV11XSession.ContinuationRejected){
                        cur.remove("continuation");cur.remove("historySeen")
                        if(artistCursorRecovery(true,true,cur.optBoolean("historyCursorReset"))==ArtistCursorAction.INDEPENDENT_PUBLIC)
                            cur.put("historyRoute","public")
                        else cur.put("historyCursorReset",true)
                        return page(emptyList(),cur)
                    }catch(error:IOException){
                        active(stop)
                        // Public numeric metadata is a distinct, retained route.
                        // Never send an authenticated cursor to the fallback.
                        if(continuation!=null)throw error
                        authenticated=false;cur.put("historyRoute","public")
                        xMeta(c,address,stop)
                    }
                }else xMeta(c,address,stop)}
                catch(problem:com.azrael.pixivdumpsync.HttpStatusException){
                    active(stop)
                    if(problem.code !in setOf(404,410))throw problem
                    // A specific disappeared/unavailable public artist
                    // is not evidence that the owner's other artists are
                    // inaccessible. No coverage acknowledgement is made.
                    advanceArtist(true);return page(emptyList(),cur)
                }
                cur.put("historyRoute",if(authenticated)"authenticated" else "public")
                val rows=packet.getJSONArray(if(authenticated)"posts" else "results")
                val next=if(authenticated){
                    if(packet.getBoolean("terminal"))null else packet.optString("next").ifBlank{throw IOException("X authenticated artist continuation unavailable")}
                }else{
                    val cursors=packet.getJSONObject("cursor");require(cursors.has("bottom")){"X numeric history continuation unavailable"}
                    if(cursors.isNull("bottom"))null else cursors.getString("bottom").ifBlank{null}
                }
                val seen=cur.optJSONArray("historySeen")?:JSONArray()
                if(continuation!=null)seen.put(continuation)
                val repeated=next!=null&&(0 until seen.length()).any{seen.optString(it)==next}
                cur.put("historySeen",seen)
                val works=buildList{
                    for(i in 0 until rows.length()){
                        active(stop);val post=rows.getJSONObject(i)
                        val owned=post.optJSONObject("author")?.optString("id")==artist.id
                        if(authenticated||owned)xWork(source,post,"history",owned,account)?.let(::add)
                        if(!authenticated)for(other in publicPostTree(post).drop(1)){
                            xWork(source,other,"history",false,account)?.let(::add)
                        }
                    }
                }.distinctBy{it.id}
                ack(works,if(authenticated)unresolvedReplyIds(packet)else emptySet())
                val identities=(0 until rows.length()).mapNotNull{j->rows.getJSONObject(j).let{post->
                    post.optString("id").toLongOrNull()?.takeIf{post.optJSONObject("author")?.optString("id")==artist.id}
                }}
                val previous=store.xCoverage(source.id,account,artist.id)
                val head=maxOf(previous?:0L,cur.optLong("head",0L),identities.maxOrNull()?:0L)
                cur.put("head",head)
                // Existing complete history can stop only after a genuinely
                // chronological provider page reaches the previously
                // verified numeric frontier; pins or reordered metadata
                // never establish the stopping boundary.
                val boundary=authenticated&&previous!=null&&identities.isNotEmpty()&&identities.zipWithNext().all{(a,z)->a>=z}&&identities.last()<=previous
                if(repeated&&!boundary){
                    // Try the independent public route once instead of
                    // repeatedly requesting a known cyclic authenticated
                    // cursor. If that also cycles, retain the actual works,
                    // mark only the pass unresolved and advance the artist.
                    if(artistCursorRecovery(authenticated,false,false)==ArtistCursorAction.INDEPENDENT_PUBLIC){
                        cur.put("historyRoute","public");cur.remove("continuation");cur.remove("historySeen")
                    }else advanceArtist(true)
                }else if(next==null||boundary){
                    if(authenticated)cur.put("coverageAck",JSONObject().put("artist",artist.id).put("head",head))
                    // Public fallback has useful originals but cannot
                    // establish the authenticated full-history boundary.
                    advanceArtist(!authenticated)
                }else cur.put("continuation",next)
                return page(works,cur)
            }
        }
        val term=query.orEmpty().trim()
        val exact=Regex("^https://(?:www\\.)?(?:x|twitter)\\.com/(?:[A-Za-z0-9_]+|i/web)/status/([1-9][0-9]*)(?:[/?#].*)?$").matchEntire(term)
        if(exact!=null&&scope!=NexusDownloadV11Contract.Scope.RELEASES){
            val id=exact.groupValues[1]
            val direct=runCatching{
                val root=xMeta(c,"https://api.fxtwitter.com/2/status/$id",stop)
                val post=root.optJSONObject("tweet")?:root.getJSONObject("status")
                require(post.optString("id")==id)
                publicPostTree(post).mapNotNull{xWork(source,it,"selected",false)}
            }.getOrNull()
            active(stop)
            if(!direct.isNullOrEmpty()&&direct.all{it.completeInventory})return page(direct,null)
            val packet=NexusDownloadV11XSession(c,stop).use{it.post(id)}
            val rows=packet.getJSONArray("posts")
            val selected=linkedSetOf(id);var changed=true
            while(changed){
                changed=false
                for(i in 0 until rows.length()){
                    val row=rows.getJSONObject(i);val refs=row.optJSONArray("references")?:JSONArray()
                    if((0 until refs.length()).any{refs.getJSONObject(it).optString("postId") in selected})
                        changed=selected.add(row.getString("id"))||changed
                }
            }
            return page((0 until rows.length()).mapNotNull{i->rows.getJSONObject(i).takeIf{it.optString("id") in selected}
                ?.let{xWork(source,it,"selected",false,packet.getString("account"))}},null)
        }
        val handle=if(scope==NexusDownloadV11Contract.Scope.RELEASES)null else
            Regex("^https://(?:www\\.)?(?:x|twitter)\\.com/([A-Za-z0-9_]{1,15})/?$").matchEntire(term)?.groupValues?.get(1)
        if(handle!=null&&handle.lowercase() !in setOf("home","search","explore","settings","messages","notifications")){
            val known=NexusDownloadV11ArtCatalogue(c).use{store->
                store.latestAccount(source.id)?.let{account->store.artistByHandle(source.id,account,handle)?.let{account to it}}
            }
            val identity=cur.optString("artistId").ifBlank{
                (known?.second?.id?:xMeta(c,"https://api.fxtwitter.com/2/profile/"+handle,stop).getJSONObject("user").let{profile->
                    require(profile.getString("screen_name").equals(handle,true));profile.getString("id")
                }).also{require(it.matches(Regex("[1-9][0-9]*")));cur.put("artistId",it)}
            }
            val continuation=cur.optString("continuation").ifBlank{null}
            val route=cur.optString("artistRoute").ifBlank{"authenticated"}
            var authenticated=route=="authenticated"
            val result=if(authenticated){
                try{NexusDownloadV11XSession(c,stop).use{it.artistTimeline(handle,identity,continuation,cur.optString("artistAccount").ifBlank{known?.first?.let{"x:$it"}})}}
                catch(rejected:NexusDownloadV11XSession.ContinuationRejected){
                    return page(emptyList(),cur.apply{
                        remove("continuation");remove("artistSeen")
                        if(artistCursorRecovery(true,true,optBoolean("artistCursorReset"))==ArtistCursorAction.INDEPENDENT_PUBLIC)
                            put("artistRoute","public")else put("artistCursorReset",true)
                    })
                }
                catch(changed:NexusDownloadV11XSession.AccountChanged){return page(emptyList(),JSONObject())}
                catch(problem:IOException){
                    active(stop)
                    if(continuation!=null)throw problem
                    authenticated=false
                    xMeta(c,"https://api.fxtwitter.com/2/profile/id:$identity/statuses?count=100",stop)
                }
            }else xMeta(c,"https://api.fxtwitter.com/2/profile/id:$identity/statuses?count=100"+
                (continuation?.let{"&cursor="+URLEncoder.encode(it,"UTF-8")}.orEmpty()),stop)
            cur.put("artistRoute",if(authenticated)"authenticated" else "public")
            if(authenticated)cur.put("artistAccount",result.getString("account"))
            val rows=result.getJSONArray(if(authenticated)"posts" else "results")
            val next=if(authenticated){
                if(result.getBoolean("terminal"))null else result.optString("next").ifBlank{throw IOException("X artist continuation unavailable")}
            }else{
                val positions=result.getJSONObject("cursor");require(positions.has("bottom"))
                if(positions.isNull("bottom"))null else positions.getString("bottom").ifBlank{null}
            }
            val seen=cur.optJSONArray("artistSeen")?:JSONArray()
            if(continuation!=null)seen.put(continuation)
            val repeated=next!=null&&(0 until seen.length()).any{seen.optString(it)==next}
            val works=buildList{
                for(i in 0 until rows.length()){
                    val post=rows.getJSONObject(i)
                    if(authenticated||post.optJSONObject("author")?.optString("id")==identity)
                        xWork(source,post,"search",false,cur.optString("artistAccount").ifBlank{null})?.let(::add)
                    if(!authenticated)for(other in publicPostTree(post).drop(1)){
                        xWork(source,other,"search",false)?.let(::add)
                    }
                }
            }.distinctBy{it.id}
            if(repeated){
                if(artistCursorRecovery(authenticated,false,false)==ArtistCursorAction.INDEPENDENT_PUBLIC)
                    return page(works,cur.put("artistRoute","public").apply{remove("continuation");remove("artistSeen")})
                return NexusDownloadV11Contract.Page(works,null,false)
            }
            return page(works,next?.let{cur.put("continuation",it).put("artistSeen",seen)})
        }
        val releases=scope==NexusDownloadV11Contract.Scope.RELEASES
        if(releases&&cur.optBoolean("finished")){
            val account=cur.optString("account")
            cur.optJSONObject("feedAck")?.let{ack->if(account.isNotBlank())NexusDownloadV11ArtCatalogue(c).use{store->
                store.acknowledgeXPending(source.id,account,ack.getString("feed"),ack.getJSONArray("posts"))
            }}
            return page(emptyList(),null)
        }
        if(releases){
            val now=System.currentTimeMillis()
            for(feed in listOf("forYou","following"))if(cur.optBoolean(feed+"Done")&&now-cur.optLong(feed+"HeadAt",0L)>=15*60_000L)cur.remove(feed+"Done")
        }
        val following=releases&&(cur.optBoolean("forYouDone")||cur.optString("turn")=="following")&&!cur.optBoolean("followingDone")
        val prefix=if(!releases)"search" else if(following)"following" else "forYou"
        val retainedToken=cur.optString(prefix+"Cursor").ifBlank{if(!releases)cur.optString("continuation").ifBlank{null}else null}
        val now=System.currentTimeMillis()
        // Native recommendation and following pages can be unbounded.
        // Reobserve the fresh head without discarding the historical tail.
        val headProbe=releases&&retainedToken!=null&&now-cur.optLong(prefix+"HeadAt",0L)>=15*60_000L
        val token=if(headProbe)null else retainedToken
        val pinned=cur.optString("account").ifBlank{null}
        if(releases&&pinned!=null){
            cur.optJSONObject("feedAck")?.let{ack->
                NexusDownloadV11ArtCatalogue(c).use{store->
                    store.acknowledgeXPending(source.id,pinned,ack.getString("feed"),ack.getJSONArray("posts"))
                }
                cur.remove("feedAck")
            }
        }
        val response=try{NexusDownloadV11XSession(c,stop).use{it.timeline(if(releases)null else term,token,following,pinned)}}
        catch(changed:NexusDownloadV11XSession.AccountChanged){return page(emptyList(),JSONObject())}
        catch(rejected:NexusDownloadV11XSession.ContinuationRejected){
            cur.remove(prefix+"Cursor");cur.remove("continuation");cur.remove(prefix+"Seen")
            return page(emptyList(),cur)
        }catch(error:IOException){
            active(stop)
            if(!releases||cur.optBoolean(if(following)"forYouDone" else "followingDone"))throw error
            // Each actual feed gets its own discovery frontier. A temporary
            // failure in one direction must not prevent the other.
            return page(emptyList(),cur.put("turn",if(following)"forYou" else "following"))
        }
        val account=response.getString("account");cur.put("account",account)
        if(token==null)cur.put(prefix+"HeadAt",now)
        val posts=response.getJSONArray("posts")
        val feedScope=if(!releases)"search" else if(following)"following" else "recommendation"
        val works=NexusDownloadV11ArtCatalogue(c).use{store->
            fun work(post:JSONObject):NexusDownloadV11Contract.Work?{
                val followed=account.startsWith("x:")&&store.hasArtist(source.id,account.removePrefix("x:"),post.optJSONObject("author")?.optString("id").orEmpty())
                return xWork(source,post,feedScope,followed,account)
            }
            val fresh=(0 until posts.length()).mapNotNull{i->work(posts.getJSONObject(i))}
            if(!releases)fresh else {
                val group="native-feed:"+prefix
                val pending=store.xPending(source.id,account,group)
                val after=cur.optString(prefix+"PendingAfter").toLongOrNull()?:0L
                val retry=pending.firstOrNull{(it.toLongOrNull()?:0L)>after}
                val restored=if(retry!=null){
                    cur.put(prefix+"PendingAfter",retry)
                    resolveXPending(c,source,retry,feedScope,account,stop)
                }else{cur.remove(prefix+"PendingAfter");PendingResolution(emptyList())}
                val combined=(fresh+restored.works).distinctBy{it.id}
                val observed=linkedMapOf<String,Boolean>()
                unresolvedReplyIds(response).forEach{id->observed[id]=false}
                if(retry!=null&&restored.terminal)observed[retry]=true
                for(w in combined){
                    val id=JSONObject(w.metadata).getString("postId")
                    observed[id]=observed[id]==true||w.completeInventory
                }
                cur.put("feedAck",JSONObject().put("feed",group).put("posts",
                    JSONArray(observed.map{(id,complete)->JSONObject().put("id",id).put("complete",complete)})))
                combined
            }
        }
        if(headProbe){
            cur.put("turn",if(following)"forYou" else "following")
            return page(works,cur)
        }
        val next=response.optString("next").ifBlank{null}
        val seen=cur.optJSONArray(prefix+"Seen")?:JSONArray()
        if(token!=null)seen.put(token)
        val repeated=next!=null&&(0 until seen.length()).any{seen.optString(it)==next}
        if(repeated){cur.remove(prefix+"Cursor");cur.remove(prefix+"Seen");cur.remove("continuation")}
        else if(response.getBoolean("terminal")){
            if(!releases)return page(works,null)
            cur.put(prefix+"Done",true);cur.remove(prefix+"Cursor");cur.remove(prefix+"Seen")
        }else cur.put(prefix+"Cursor",checkNotNull(next)).put(prefix+"Seen",seen)
        if(!releases)return page(works,cur)
        cur.put("turn",if(following)"forYou" else "following")
        if(cur.optBoolean("followingDone")&&cur.optBoolean("forYouDone"))cur.put("finished",true)
        return page(works,cur)
    }
    override fun discover(context:Context,source:NexusDownloadV11Contract.Source,scope:NexusDownloadV11Contract.Scope,
                          cursor:String?,query:String?,stop:()->Boolean):NexusDownloadV11Contract.Page {
        require(supports(source));active(stop)
        if(scope==NexusDownloadV11Contract.Scope.OBJECTIVE&&query==FOLLOWING_ROSTER_QUERY){
            val cur=cursor?.let{JSONObject(it)}?:JSONObject()
            return NexusDownloadV11ArtCatalogue(context).use{store->
                if(pixiv(source)){
                    val account=owner(context)
                    if(cur.has("account")&&cur.getString("account")!=account){
                        cur.optString("followRun").takeIf{it.isNotBlank()}?.let{store.releaseCandidate(source.id,cur.getString("account"),it)}
                        return@use page(emptyList(),JSONObject().put("account",account))
                    }
                    cur.put("account",account)
                    val observed=pixivRosterPage(source,api(context,account),account,store,cur,stop)
                    val next=observed.nextCursor?.let{JSONObject(it)}
                    if(next?.has("roster")==true){
                        next.optString("releaseFollowRun").takeIf{it.isNotBlank()}?.let{store.releaseCandidate(source.id,account,it)}
                        page(emptyList(),null)
                    }else observed
                }else reconcileXFollowing(context,source,cur,store,stop)
            }
        }
        return if(pixiv(source))discoverPixiv(context,source,scope,cursor,query,stop)
        else discoverX(context,source,scope,cursor,query,stop)
    }

    private fun validate(file:File,mime:String,stop:()->Boolean){
        active(stop)
        val detected=OriginalPayloadVerifier.detectedMime(prefix(file),file.length())
        require(detected==mime){"Artwork response is not the selected original format"}
        if(mime.startsWith("image/")){
            val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            BitmapFactory.decodeFile(file.path,opts)
            require(opts.outWidth>0&&opts.outHeight>0){"Original image cannot be opened"}
        }else if(mime.startsWith("video/")){
            val reader=MediaExtractor()
            try{reader.setDataSource(file.path);require((0 until reader.trackCount).any{reader.getTrackFormat(it).getString("mime")?.startsWith("video/")==true}){"Original video has no playable video track"}}
            finally{reader.release()}
        }
        active(stop)
    }
    private fun validateAnimation(file:File,frames:JSONArray,stop:()->Boolean){
        val names=(0 until frames.length()).map{frames.getJSONObject(it).getString("file")}
        require(names.isNotEmpty()&&names.toSet().size==names.size)
        ZipFile(file).use{archive->
            val actual=archive.entries().toList()
            require(actual.size==names.size&&actual.map{it.name}.toSet()==names.toSet()&&actual.none{it.isDirectory}){"Ugoira ZIP frame membership differs"}
            names.forEach{name->
                active(stop);val entry=archive.getEntry(name);val crc=CRC32();var count=0L
                val prefix=ByteArray(512);var used=0
                archive.getInputStream(entry).use{input->val buffer=ByteArray(65536);while(true){
                    active(stop);val n=input.read(buffer);if(n<0)break;if(n==0)continue
                    crc.update(buffer,0,n);count=Math.addExact(count,n.toLong())
                    if(used<prefix.size){val m=minOf(n,prefix.size-used);buffer.copyInto(prefix,used,0,m);used+=m}
                }}
                require(count==entry.size&&crc.value==entry.crc&&OriginalPayloadVerifier.detectedMime(prefix.copyOf(used),count)?.startsWith("image/")==true){"Ugoira frame is incomplete or invalid"}
            }
        }
    }
    /** Select only the actual complete muxed representation. A master
     * playlist with a separate audio group must not become a silent clip.
     * The common finite HLS transport performs all segment retrieval and
     * validation; this source method only resolves the observed X locator. */
    private fun xHls(context:Context,source:NexusDownloadV11Contract.Source,work:NexusDownloadV11Contract.Work,
                     member:NexusDownloadV11Contract.Member,destination:File,stop:()->Boolean):File{
        val referer=JSONObject(work.metadata).getString("workUrl")
        fun manifest(address:String):List<String>{
            active(stop)
            val actual=urlAddress(address){it=="video.twimg.com"}
            val route=NetworkRoute.bindAcquisition(context,xOrigin,address)
            val conn=route.open(actual.toString())
            try{
                conn.instanceFollowRedirects=false;conn.connectTimeout=15000;conn.readTimeout=30000
                conn.setRequestProperty("Referer",referer);conn.setRequestProperty("Accept-Encoding","identity")
                if(conn.responseCode!=200)throw IOException("X selected HLS manifest unavailable")
                val rows=conn.inputStream.bufferedReader().use{it.readLines()}
                active(stop);route.checkCurrent();require(rows.firstOrNull()?.trim()=="#EXTM3U"){"X media locator is not an HLS playlist"}
                return rows.map(String::trim)
            }finally{conn.disconnect()}
        }
        var selected=member.url
        val master=manifest(selected)
        val variants=master.mapIndexedNotNull{index,line->
            if(!line.startsWith("#EXT-X-STREAM-INF:"))null else{
                val bandwidth=Regex("(?:^|,)BANDWIDTH=([0-9]+)(?:,|$)").find(line.substringAfter(':'))?.groupValues?.get(1)?.toLongOrNull()
                    ?:throw IOException("X master variant has no declared bandwidth")
                val target=master.drop(index+1).firstOrNull{it.isNotBlank()}?.takeIf{!it.startsWith("#")}
                    ?:throw IOException("X master variant has no exact locator")
                Triple(bandwidth,line,URI(selected).resolve(target).toString())
            }
        }
        if(variants.isNotEmpty()){
            val best=variants.maxByOrNull{it.first}!!
            require(!Regex("(?:^|,)AUDIO=").containsMatchIn(best.second.substringAfter(':'))&&
                !Regex("(?:^|,)VIDEO=").containsMatchIn(best.second.substringAfter(':'))&&
                !Regex("(?:^|,)SUBTITLES=").containsMatchIn(best.second.substringAfter(':'))){"X selected HLS uses a separately muxed rendition; original remains unresolved"}
            selected=urlAddress(best.third){it=="video.twimg.com"}.toString()
        }
        val media=if(variants.isEmpty())master else manifest(selected)
        require(media.any{it=="#EXT-X-ENDLIST"}&&media.any{it.startsWith("#EXTINF:")}&&
            media.none{it.startsWith("#EXT-X-STREAM-INF:")||it.startsWith("#EXT-X-MAP:")||it.startsWith("#EXT-X-BYTERANGE:")||
                it.startsWith("#EXT-X-DISCONTINUITY")||it.startsWith("#EXT-X-KEY:")&&!it.contains("METHOD=NONE")}){"X selected HLS transport is not a complete unencrypted TS rendition"}
        // Preflight every exact segment origin; the shared finite HLS
        // method then executes on this same manifest, independently
        // checking terminal status, TS packet structure and each extent.
        media.filter{it.isNotBlank()&&!it.startsWith('#')}.forEach{urlAddress(URI(selected).resolve(it).toString()){h->h=="video.twimg.com"}}
        val delegated=member.copy(url=selected,method="hls-finite",metadata=JSONObject(member.metadata)
            .put("referer",referer).put("refreshLocator",false).toString())
        val prepared=work.copy(members=work.members.map{if(it.id==member.id)delegated else it})
        val result=NexusDownloadV11Web.retrieve(context,source,prepared,delegated,destination,stop)
        active(stop)
        val reader=MediaExtractor()
        try{
            reader.setDataSource(result.path)
            require((0 until reader.trackCount).any{reader.getTrackFormat(it).getString("mime")?.startsWith("video/")==true}){"X selected stream has no playable video track"}
        }finally{reader.release()}
        return result
    }
    /** Actual X manifests use the shared complete clear segmented
     * transport, including initialization fragments, byte ranges, separate
     * original audio and the source clock. Never re-encode or drop the
     * declared audio merely to get a successful visual-only artifact. */
    private fun xSegmented(context:Context,source:NexusDownloadV11Contract.Source,work:NexusDownloadV11Contract.Work,
                           member:NexusDownloadV11Contract.Member,destination:File,stop:()->Boolean):File{
        val referer=JSONObject(work.metadata).getString("workUrl")
        fun admitted(url:String)=runCatching{urlAddress(url){it=="video.twimg.com"};true}.getOrDefault(false)
        require(admitted(member.url)&&host(referer) in xHosts)
        val output=NexusDownloadV11Segmented.retrieve(context,source.url,member.url,referer,
            JSONObject(work.metadata).optString("originalAudioLanguage").ifBlank{null},destination,stop,admitUrl=::admitted)
        validate(output,"video/mp4",stop)
        return output
    }
    override fun retrieve(context:Context,source:NexusDownloadV11Contract.Source,work:NexusDownloadV11Contract.Work,
                          member:NexusDownloadV11Contract.Member,destination:File,stop:()->Boolean):File{
        require(work.completeInventory&&member in work.members);active(stop)
        if(member.method=="x-segmented")return xSegmented(context,source,work,member,destination,stop)
        // Historical already enrolled TS members retain their exact
        // original type. New observed HLS/DASH uses x-segmented.
        if(member.method=="x-hls")return xHls(context,source,work,member,destination,stop)
        val providerPixiv=pixiv(source)
        if(providerPixiv)require(owner(context)==JSONObject(work.metadata).getString("account")){"Pixiv account changed; previous acquisition retained pending"}
        val allowed=if(providerPixiv) ::pixivCdn else ::xCdn
        var address=urlAddress(member.url,allowed).toString()
        val origin=if(providerPixiv)pixivOrigin else xOrigin
        val part=File(destination.parentFile,destination.name+".part")
        val sidecar=File(destination.parentFile,destination.name+".http-resume")
        val received=File(destination.parentFile,destination.name+".http-received")
        destination.parentFile?.mkdirs()
        require(listOf(destination,part,sidecar,received).all{it.canonicalFile==it.absoluteFile})
        val binding=digest(JSONObject().put("source",source.id).put("work",work.id).put("edition",work.edition)
            .put("member",member.id).put("url",member.url).put("method",member.method).put("metadata",member.metadata)
            .put("mime",member.mime).put("bytes",member.bytes?:JSONObject.NULL).put("sha256",member.sha256?:JSONObject.NULL)
            .put("account",if(providerPixiv)JSONObject(work.metadata).getString("account")else JSONObject.NULL).toString())
        val declaredSha=GalleryV11RangePolicy.digest(member.sha256)
        val declaredBytes=member.bytes?.takeIf{it>0}
        val wholeSha=declaredSha?.takeIf{declaredBytes!=null}
        fun read(file:File)=runCatching{JSONObject(android.util.AtomicFile(file).readFully().toString(Charsets.UTF_8))}.getOrNull()
        fun write(file:File,row:JSONObject){
            val atomic=android.util.AtomicFile(file);val out=atomic.startWrite()
            try{out.write(row.toString().toByteArray(Charsets.UTF_8));atomic.finishWrite(out)}
            catch(e:Throwable){atomic.failWrite(out);throw e}
        }
        fun writePin(pin:GalleryV11RangePin,sha:String){
            write(sidecar,JSONObject().put("schema","nexus-artwork-range/2").put("binding",binding)
                .put("offset",pin.offset).put("total",pin.total).put("urlHash",pin.urlHash)
                .put("etag",pin.etag?:JSONObject.NULL).put("wholeSha256",pin.wholeSha256?:JSONObject.NULL).put("sha256",sha))
        }
        fun readPrefix(file:File,extent:Long):MessageDigest{
            require(extent>=0&&extent<=file.length())
            val md=MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use{input->
                val buffer=ByteArray(256*1024);var remaining=extent
                while(remaining>0){
                    active(stop);val n=input.read(buffer,0,minOf(buffer.size.toLong(),remaining).toInt())
                    if(n<=0)throw IOException("Artwork prefix changed during verification")
                    md.update(buffer,0,n);remaining-=n
                }
            }
            return md
        }
        fun cloneHash(md:MessageDigest):String?=runCatching{p.hex((md.clone() as MessageDigest).digest())}.getOrNull()
        fun currentOwner(){
            active(stop)
            if(providerPixiv)require(owner(context)==JSONObject(work.metadata).getString("account")){"Pixiv account changed; acquisition retained pending"}
        }
        fun verified(file:File,sha:String):File{
            require(file.isFile&&file.length()>0)
            member.bytes?.let{require(it==file.length()){"Artwork original differs from selected extent"}}
            if(member.sha256!=null&&!member.sha256.equals(sha,true)){
                // The provider's declared complete digest is authoritative.
                // Only disposable private transfer bytes may be discarded.
                if(file==part){
                    android.util.AtomicFile(sidecar).delete();android.util.AtomicFile(received).delete();part.delete()
                }
                throw IOException("Artwork original differs from selected checksum")
            }
            validate(file,member.mime,stop)
            if(member.method=="pixiv-ugoira")validateAnimation(file,JSONObject(member.metadata).getJSONArray("frames"),stop)
            currentOwner()
            if(file==part){
                require(!destination.exists()){"Existing destination is not a writable transfer stage"}
                // Receipt survives rename and later runtime staging. A crash
                // after HTTP EOF or after this move never repeats delivery.
                write(received,JSONObject().put("binding",binding).put("bytes",part.length()).put("sha256",sha))
                java.nio.file.Files.move(part.toPath(),destination.toPath())
            }
            android.util.AtomicFile(sidecar).delete()
            return destination
        }
        // Completed body/move receipt binds the exact acquisition and SHA.
        // Old size-only receipts never become complete originals by assertion.
        val completed=read(received)
        val complete=if(destination.isFile)destination else part.takeIf{it.isFile}
        if(complete!=null){
            val receiptSha=completed?.takeIf{it.optString("binding")==binding&&it.optLong("bytes")==complete.length()}
                ?.optString("sha256")?.let(GalleryV11RangePolicy::digest)
            val exact=wholeSha?.takeIf{declaredBytes==complete.length()}
            if(receiptSha!=null||exact!=null){
                val sha=fileDigest(complete,stop)
                if(exact!=null&&sha==exact||exact==null&&receiptSha!=null&&sha==receiptSha)return verified(complete,sha)
            }
            if(complete==destination)throw IOException("Existing artwork destination lacks exact completion evidence")
        }
        android.util.AtomicFile(received).delete()
        val route=NetworkRoute.bindAcquisition(context,origin,address)
        val saved=read(sidecar)
        var rolling:MessageDigest?=null
        var prefixSeal:String?=null
        var pin=saved?.takeIf{part.isFile&&it.optString("schema")=="nexus-artwork-range/2"&&it.optString("binding")==binding&&
            it.optLong("offset") in 1L..part.length()}?.let{row->
            val tag=row.optString("etag").takeUnless{row.isNull("etag")||it.isBlank()}
            val sha=GalleryV11RangePolicy.digest(row.optString("wholeSha256").takeUnless{row.isNull("wholeSha256")})
            val retained=GalleryV11RangePin(row.optLong("offset"),row.optLong("total"),tag,row.optString("urlHash"),sha)
            if(!GalleryV11RangePolicy.valid(retained)||retained.offset<=0||
                (declaredBytes!=null&&retained.total!=declaredBytes)||(sha!=null&&sha!=wholeSha))null
            else{
                val md=readPrefix(part,retained.offset)
                val cloned=cloneHash(md)
                val observed=cloned?:p.hex(md.digest())
                if(observed!=row.optString("sha256"))null else{
                    rolling=if(cloned!=null)md else readPrefix(part,retained.offset)
                    prefixSeal=observed
                    RandomAccessFile(part,"rw").use{out->out.setLength(retained.offset);out.fd.sync()}
                    retained
                }
            }
        }
        // Each independently authorized range progresses as its own HTTP
        // request. The redirect bound is per request, not a file-size cap.
        var redirects=0
        var restarted=false
        while(true){
            currentOwner();route.requireSameRoute(address)
            val requested=GalleryV11RangePolicy.atTarget(pin,address)
            val connection=route.open(address)
            try{
                connection.instanceFollowRedirects=false;connection.connectTimeout=15000;connection.readTimeout=30000
                connection.setRequestProperty("Referer",JSONObject(work.metadata).getString("url"))
                connection.setRequestProperty("User-Agent","Asterion Nexus")
                connection.setRequestProperty("Accept-Encoding","identity")
                if(requested!=null){
                    connection.setRequestProperty("Range","bytes=${requested.offset}-")
                    requested.etag?.let{connection.setRequestProperty("If-Range",it)}
                }
                val status=connection.responseCode;currentOwner()
                if(status in 300..399){
                    require(++redirects<=8){"Original media redirect loop"}
                    address=urlAddress(URI(address).resolve(connection.getHeaderField("Location")?:throw IOException("Missing media redirect")).toString(),allowed).toString()
                    continue
                }
                val range=connection.getHeaderField("Content-Range")
                val encoding=connection.getHeaderField("Content-Encoding")
                require(GalleryRangePolicy.identityEncoding(encoding)){"Artwork original response is not identity encoded"}
                val length=connection.getHeaderFieldLong("Content-Length",-1L)
                val tag=connection.getHeaderField("ETag")
                val window=requested?.let{GalleryV11RangePolicy.window(it,status,tag,address,range,length,encoding)}
                if(requested!=null&&!restarted&&(status==416||status==206&&window==null)){
                    restarted=true;pin=null;rolling=null;prefixSeal=null
                    android.util.AtomicFile(sidecar).delete()
                    continue
                }
                if(status!=200&&window==null)throw IOException("Artwork original HTTP $status or unproved range")
                val append=window!=null
                if(status==200&&range!=null)throw IOException("Full artwork unexpectedly carries a partial range")
                val total=if(append)checkNotNull(requested).total else declaredBytes?:length.takeIf{it>0}
                if(total!=null&&length>=0&&status==200)require(length==total)
                val begin=window?.begin?:0L
                val end=window?.endExclusive?:total
                val validator=if(append)requested else total?.let{extent->
                    val strong=tag?.takeIf(GalleryRangePolicy::strong)
                    val exact=wholeSha?.takeIf{declaredBytes==extent}
                    GalleryV11RangePin(0L,extent,strong,GalleryRangePolicy.hash(address),exact).takeIf{
                        GalleryV11RangePolicy.valid(it)&&(exact!=null||length==extent)
                    }
                }
                if(total!=null)GalleryRangePolicy.requireSpace(part.parentFile!!.usableSpace,total-begin,if(append)0L else part.length())
                connection.inputStream.buffered().use{input->
                    if(!append){
                        // A server ignoring Range must prove a real
                        // replacement before discarding old staged bytes.
                        val kind=when{
                            member.mime.startsWith("image/")->MediaKind.IMAGE
                            member.mime.startsWith("video/")->MediaKind.VIDEO
                            member.mime=="application/zip"->MediaKind.ARCHIVE
                            else->throw IOException("Unsupported direct artwork original format")
                        }
                        GalleryRangePolicy.replacementPrefix(input,total?:-1L,kind,null){currentOwner();route.checkCurrent()}
                        android.util.AtomicFile(sidecar).delete()
                    }
                    RandomAccessFile(part,"rw").use{out->
                        if(!append)out.setLength(0)
                        out.seek(begin)
                        val running=if(append)checkNotNull(rolling)else MessageDigest.getInstance("SHA-256")
                        val initialSeal=if(append)checkNotNull(prefixSeal)else null
                        var bytes=begin;var sealed=begin;var checkpointedSha=initialSeal;var malformed=false
                        fun checkpoint(completeWindow:Boolean=false){
                            val v=validator?:return
                            if(bytes<=sealed||bytes>=v.total)return
                            val hash=cloneHash(running)?:if(completeWindow){
                                out.fd.sync();p.hex(readPrefix(part,bytes).digest())
                            }else return
                            out.fd.sync();writePin(v.copy(offset=bytes),hash);sealed=bytes;checkpointedSha=hash
                        }
                        fun reject(message:String):Nothing{
                            malformed=true
                            if(append){
                                out.setLength(begin);out.fd.sync()
                                writePin(checkNotNull(requested),checkNotNull(initialSeal))
                            }else android.util.AtomicFile(sidecar).delete()
                            throw IOException(message)
                        }
                        try{
                            val buffer=ByteArray(256*1024)
                            while(true){
                                currentOwner();route.checkCurrent()
                                val n=input.read(buffer);if(n<0)break;if(n==0)continue
                                if(NexusPhoneBudget.spendable(part.parentFile?:error("Missing temporary folder"))<n)
                                    throw IOException("Insufficient private staging space")
                                val next=Math.addExact(bytes,n.toLong())
                                if(end!=null&&next>end)reject("Artwork exceeds its proven HTTP interval")
                                out.write(buffer,0,n);running.update(buffer,0,n);bytes=next
                                if(bytes-sealed>=8L*1024*1024)checkpoint()
                            }
                            out.fd.sync()
                            if(bytes<=begin||end!=null&&bytes!=end)reject("Artwork ended before its proven HTTP interval")
                            if(total!=null&&bytes<total){
                                require(append&&validator!=null)
                                checkpoint(completeWindow=true)
                                require(sealed==bytes){"Bounded artwork range could not be sealed"}
                                pin=checkNotNull(validator).copy(offset=bytes);rolling=running;prefixSeal=checkNotNull(checkpointedSha)
                                redirects=0
                            }else{
                                val sha=p.hex(running.digest());sealed=bytes
                                write(received,JSONObject().put("binding",binding).put("bytes",bytes).put("sha256",sha))
                                currentOwner();route.checkCurrent()
                                return verified(part,sha)
                            }
                        }catch(e:java.net.ProtocolException){
                            if(!stop()&&!Thread.currentThread().isInterrupted)reject("Artwork violated its proven HTTP interval")
                            throw e
                        }finally{if(!malformed)checkpoint()}
                    }
                }
            }finally{connection.disconnect()}
        }
    }

    override fun requiresCompleteAssembly(work:NexusDownloadV11Contract.Work)=
        work.kind=="pixiv-manga-post"||work.members.any{it.method=="pixiv-ugoira"}

    override fun outputs(context:Context,source:NexusDownloadV11Contract.Source,work:NexusDownloadV11Contract.Work,files:Map<String,File>,
                         directory:File,stop:()->Boolean):List<NexusDownloadV11Contract.Output>{
        require(work.completeInventory&&work.members.all{files[it.id]?.isFile==true})
        if(work.kind=="pixiv-manga-post"){
            val name="Pixiv-"+JSONObject(work.metadata).getString("postId")+".zip";val packaged=File(directory,name)
            ZipOutputStream(FileOutputStream(packaged)).use{zip->
                for(member in work.members){active(stop);zip.putNextEntry(ZipEntry(member.name));files.getValue(member.id).inputStream().use{input->val buffer=ByteArray(131072);while(true){active(stop);val n=input.read(buffer);if(n<0)break;zip.write(buffer,0,n)}};zip.closeEntry()}
            }
            return listOf(NexusDownloadV11Contract.Output(packaged,name,"application/zip","Books",work.members.map{it.id}))
        }
        val animation=work.members.singleOrNull()?.takeIf{it.method=="pixiv-ugoira"}
        if(animation!=null){
            val original=files.getValue(animation.id);val manifest=JSONObject(animation.metadata)
            validateAnimation(original,manifest.getJSONArray("frames"),stop)
            val packaged=File(directory,animation.name)
            ZipOutputStream(FileOutputStream(packaged)).use{zip->
                // Retain original archive bytes exactly, alongside the
                // actual ordered timing manifest; neither a preview nor
                // a recompressed animation is presented as the original.
                zip.putNextEntry(ZipEntry("original.zip"));original.inputStream().use{input->val bytes=ByteArray(131072);while(true){active(stop);val n=input.read(bytes);if(n<0)break;zip.write(bytes,0,n)}};zip.closeEntry()
                zip.putNextEntry(ZipEntry("timing.json"));zip.write(manifest.put("schema","nexus.pixiv-ugoira/1")
                    .put("originalSha256",fileDigest(original,stop)).put("originalBytes",original.length()).toString().toByteArray(Charsets.UTF_8));zip.closeEntry()
            }
            return listOf(NexusDownloadV11Contract.Output(packaged,animation.name,"application/zip","Artworks",listOf(animation.id)))
        }
        return super.outputs(context,source,work,files,directory,stop)+work.members.mapNotNull{member->
            if(member.method!="x-segmented")null else NexusDownloadV11Segmented.subtitle(files.getValue(member.id),stop)?.let{subtitle->
                val name=member.name.substringBeforeLast('.')+".en.vtt"
                NexusDownloadV11Contract.Output(subtitle,name,"text/vtt",member.destinationModule?:work.module,listOf(member.id),name)
            }
        }
    }

    /** Called only by the common engine after durable verified ownership of
     * the COMPLETE work. Idempotent marker reconciliation, separate from
     * ownership and retry state. Never writes likes or X bookmarks. */
    fun afterOwned(context:Context,source:NexusDownloadV11Contract.Source,work:NexusDownloadV11Contract.Work,stop:()->Boolean):Boolean{
        if(!pixiv(source))return true
        val metadata=JSONObject(work.metadata)
        val account=metadata.getString("account")
        if(owner(context)!=account||stop())return false
        val api=api(context,account);val id=metadata.getString("postId")
        val detail=api.artworkDetail(id)
        require(detail.id==id)
        if(detail.isBookmarked)return true
        active(stop);api.bookmark(id)
        // Do not infer completion from a successful POST; reconcile the
        // actual external marker separately and never download again.
        return api.artworkDetail(id).isBookmarked
    }
}
