package com.azrael.pixivdumpsync

import android.content.Context
import com.asterion.videoflow.NetworkRoute
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.nio.charset.StandardCharsets

class PixivApi @JvmOverloads constructor(private val context: Context,expectedAccount:String?=null,private val legacyControl:Boolean=true) {
    companion object {
        const val USER_AGENT = "Kuroha/0.5.2 (Android; personal-use client)"
        internal const val BASE = "https://www.pixiv.net"
        private val ORIGIN=URI(BASE)
        internal fun artworkArtistName(body:JSONObject):String? =
            (body.opt("userName") as? String)?.trim()?.takeIf{it.isNotBlank()&&it!="null"}
    }

    data class UserProfile(
        val userId: String,
        val name: String,
        val imageUrl: String?,
        val previews:List<ArtworkPreview> = emptyList(),
        val socialUrls:List<String> = emptyList()
    )

    data class ArtworkPreview(
        val id: String,
        val userId: String,
        val title: String,
        val thumbnailUrl: String?
    )

    data class UserArtworkSnapshot(
        val ids: List<String>,
        val previews: List<ArtworkPreview>
    )

    data class FollowingFeedPage(
        val items: List<ArtworkPreview>,
        val isLastPage: Boolean
    )

    data class ArtworkDetail(
        val id: String,
        val userId: String,
        val title: String,
        val pageCount: Int,
        val illustType: Int,
        val isBookmarked: Boolean,
        val thumbnailUrl: String?,
        val originalUrl: String?,
        val tags: List<String>,
        // Actual provider-selected post author display name. Numeric
        // userId remains the identity; this is lexical discovery evidence.
        val artistName: String? = null,
        val width: Int? = null,
        val height: Int? = null,
        val publisherTagAliases: List<List<String>> = emptyList(),
        val description: String? = null
    )

    private var csrfToken: String? = null
    private val sessionCookie=SessionStore.verifiedCookie(context)
        ?:throw IOException("Pixiv session is not connected.")
    private val sessionAccount=SessionStore.accountFromCookie(sessionCookie)
    private val requestCookies:PixivCookieHandler
    private val metadata=lazy{NetworkRoute.bindMetadata(context,ORIGIN)}

    init {
        require(expectedAccount==null||sessionAccount==expectedAccount){"Pixiv account changed before opening the request session"}
        requireCurrentSession()
        requestCookies=NetworkCookies.install(context)
    }

    fun userProfile(userId: String): UserProfile {
        require(userId.matches(Regex("[1-9][0-9]*")))
        val root = getJson("$BASE/ajax/user/$userId?full=1&lang=en")
        val body = root.getJSONObject("body")
        if(body.optString("userId","")!=userId)throw IOException("Pixiv returned a different or unidentified artist")
        return UserProfile(
            userId = userId,
            name = body.optString("name", body.optString("userName", "Pixiv user $userId")),
            imageUrl = firstNonBlank(
                body.optString("imageBig", ""),
                body.optString("image", ""),
                body.optString("profileImageUrl", "")
            ),
            socialUrls=buildList{
                // Only creator-declared profile fields are identity
                // evidence. A link mentioned in illustration comments
                // or an unrelated recommendation is not a profile link.
                body.optString("webpage").takeIf{it.startsWith("https://")}?.let(::add)
                body.optJSONObject("social")?.let{links->links.keys().forEach{key->
                    val value=links.opt(key)
                    val url=when(value){is JSONObject->value.optString("url");is String->value;else->""}
                    if(url.startsWith("https://"))add(url)
                }}
            }.distinct()
        )
    }

    /** Read actual relationship state from the connected Pixiv account. */
    internal fun isFollowingExact(userId:String):Boolean {
        require(userId.matches(Regex("[1-9][0-9]*")))
        val body=getJson("$BASE/ajax/user/$userId?full=1&lang=en").getJSONObject("body")
        require(body.getString("userId")==userId&&body.has("isFollowed")){"Pixiv relationship state unavailable"}
        return body.getBoolean("isFollowed")
    }

    fun userArtworkSnapshot(
        userId: String,
        previewLimit: Int = 5,
        resolveMissingPreviews: Boolean = false
    ): UserArtworkSnapshot {
        val root = getJson("$BASE/ajax/user/$userId/profile/all?lang=en")
        val body = root.getJSONObject("body")
        val previewsById = linkedMapOf<String, ArtworkPreview>()

        for (key in listOf("illusts", "manga")) {
            val raw=body.opt(key)
            // Pixiv uses an empty array for some empty profile categories.
            // An absent or structurally changed field is not an empty archive.
            if(raw is JSONArray&&raw.length()==0)continue
            val obj=raw as? JSONObject?:throw IOException("Pixiv artwork catalogue field unavailable: "+key)
            val iterator = obj.keys()
            while (iterator.hasNext()) {
                val id = iterator.next()
                val item = obj.optJSONObject(id)
                require(id.matches(Regex("[0-9]+"))&&
                    (item?.optString("userId",userId)?:userId)==userId){"Pixiv artwork catalogue identity changed"}
                previewsById[id] = artworkPreview(id, item, userId)
            }
        }

        val ids = previewsById.keys
            .sortedByDescending { it.toLongOrNull() ?: 0L }

        var previews = ids.take(previewLimit.coerceAtLeast(0))
            .mapNotNull { previewsById[it] }

        if (resolveMissingPreviews && previews.any { it.thumbnailUrl.isNullOrBlank() }) {
            val hydrated = runCatching {
                artworkPreviews(userId, previews.map { it.id }).associateBy { it.id }
            }.getOrDefault(emptyMap())

            previews = previews.map { preview ->
                hydrated[preview.id]?.takeIf{
                    !it.thumbnailUrl.isNullOrBlank()
                } ?: preview
            }
        }

        return UserArtworkSnapshot(ids = ids, previews = previews)
    }

    fun userArtworkIds(userId: String): List<String> =
        userArtworkSnapshot(userId, previewLimit = 0).ids

    fun followingFeedPage(page: Int = 1): FollowingFeedPage {
        val root = getJson("$BASE/ajax/follow_latest/illust?p=$page&mode=all&lang=en")
        val body = root.getJSONObject("body")
        val pageInfo = body.optJSONObject("page")?:throw IOException("Pixiv Following page metadata unavailable")
        val last=pageInfo.opt("isLastPage") as? Boolean
            ?:throw IOException("Pixiv Following continuation evidence unavailable")
        val declared=if(pageInfo.has("ids")){
            val ids=pageInfo.optJSONArray("ids")?:throw IOException("Invalid Pixiv Following page identities")
            (0 until ids.length()).map{ids.getString(it)}
        }else null
        val illusts=body.optJSONObject("thumbnails")?.optJSONArray("illust")
            ?:throw IOException("Pixiv Following artwork records unavailable")
        val items=ArrayList<ArtworkPreview>(illusts.length())
        for(i in 0 until illusts.length()){
            val item=illusts.optJSONObject(i)?:throw IOException("Invalid Pixiv Following artwork record")
            val id=item.optString("id")
            val userId=item.optString("userId")
            if(!id.matches(Regex("[0-9]+"))||!userId.matches(Regex("[0-9]+")))
                throw IOException("Pixiv Following artwork identity unavailable")
            items.add(artworkPreview(id,item,userId))
        }
        val ordered=PixivFeedBoundary.order(items.map{it.id},declared)
        PixivFeedBoundary.reachedBoundary(null,ordered,last,ordered.size)
        val byId=items.associateBy{it.id}
        requireCurrentSession()
        return FollowingFeedPage(ordered.map{byId.getValue(it)},last)
    }

    internal data class FollowPage(val profiles:List<UserProfile>,val total:Int)

    internal fun followingPage(ownId:String,rest:String,offset:Int):FollowPage{
        require(ownId.matches(Regex("[0-9]+"))&&rest in listOf("show","hide")&&offset>=0)
        requireCurrentSession()
        val limit=24
        val body=getJson("$BASE/ajax/user/$ownId/following?offset=$offset&limit=$limit&rest=$rest&lang=en")
            .getJSONObject("body")
        val users=body.optJSONArray("users")?:throw IOException("Following response has no account list")
        val page=buildList{
            for(i in 0 until users.length()){
                val user=users.optJSONObject(i)?:throw IOException("Invalid followed account")
                val id=user.optString("userId","")
                if(!id.matches(Regex("[0-9]+")))throw IOException("Followed account identity unavailable")
                val previews=buildList{
                    val inline=user.optJSONArray("illusts")
                    if(inline!=null)for(j in 0 until inline.length()){
                        val item=inline.optJSONObject(j)?:continue
                        val artworkId=item.optString("id")
                        val artistId=item.optString("userId",id)
                        if(artworkId.matches(Regex("[0-9]+"))&&artistId==id){
                            val preview=artworkPreview(artworkId,item,id)
                            if(!preview.thumbnailUrl.isNullOrBlank())add(preview)
                        }
                    }
                }.distinctBy{it.id}
                add(UserProfile(id,firstNonBlank(user.optString("userName",""),
                    user.optString("name",""),"Pixiv user $id")?:"Pixiv user $id",
                    firstNonBlank(user.optString("profileImageUrl",""),user.optString("profileImageUrlMedium",""),
                        user.optString("profileImageUrlBig","")),previews))
            }
        }
        val total=body.optInt("total",-1)
        // Preserve raw page length. The guarded importer distinguishes
        // repeated rows from genuinely new artists on overlapping pages.
        require(page.size<=limit){"Invalid Following page length"}
        requireCurrentSession()
        return FollowPage(page,total)
    }

    fun followingUsers(): List<UserProfile> = followingUsers({_,_,_,_->}, {false})

    /** Enumerate the actual signed-in account page by page. Callers may
     * commit each complete page before requesting the next one. */
    fun followingUsers(onPage:(List<UserProfile>,String,Int,Int)->Unit,
                       stopped:()->Boolean):List<UserProfile>{
        val ownId=currentUserId()
        val result=linkedMapOf<String,UserProfile>()
        for(rest in listOf("show","hide")){
            var offset=0
            val pages=hashSetOf<List<String>>()
            while(true){
                if(stopped()||Thread.currentThread().isInterrupted)
                    throw java.io.InterruptedIOException("Follow import stopped")
                requireCurrentSession()
                val response=followingPage(ownId,rest,offset)
                val page=response.profiles
                require(page.map{it.userId}.distinct().size==page.size){"Repeated Following identities"}
                val total=response.total
                if(page.isNotEmpty()&&!pages.add(page.map{it.userId}))
                    throw IOException("Pixiv repeated a Following page")
                if(page.isEmpty()&&total>=0&&offset<total)
                    throw IOException("Following list ended before its reported count")
                offset=Math.addExact(offset,page.size)
                requireCurrentSession()
                if(stopped()||Thread.currentThread().isInterrupted)
                    throw java.io.InterruptedIOException("Follow import stopped")
                page.forEach{result[it.userId]=it}
                onPage(page,rest,offset,total)
                if(page.isEmpty()||(total>=0&&offset>=total))break
                Thread.sleep(120L)
            }
        }
        requireCurrentSession()
        return result.values.toList()
    }

    fun currentUserId(): String {
        requireCurrentSession()
        sessionAccount?.let { return it }

        val root = getJson("$BASE/ajax/settings/self?lang=en")
        val body = root.optJSONObject("body") ?: throw IOException("Pixiv account data unavailable.")
        return findString(body, "userId")
            ?: findString(body, "id")
            ?: throw IOException("Could not resolve the signed-in Pixiv user ID.")
    }

    fun artworkDetail(id: String): ArtworkDetail {
        val root = getJson("$BASE/ajax/illust/$id?lang=en")
        val body = root.getJSONObject("body")
        val urls = body.optJSONObject("urls")
        if(!legacyControl)require(body.has("pageCount")&&body.getInt("pageCount")>0&&body.has("illustType")&&body.getInt("illustType") in 0..2){"Exact Pixiv original roster metadata unavailable"}
        return ArtworkDetail(
            id = body.getString("id"),
            userId = body.getString("userId"),
            title = body.optString("title", ""),
            pageCount = body.optInt("pageCount", 1),
            illustType = body.optInt("illustType", 0),
            isBookmarked = !body.isNull("bookmarkData"),
            thumbnailUrl = firstNonBlank(
                urls?.optString("small", "") ?: "",
                urls?.optString("regular", "") ?: "",
                body.optString("url", "")
            ),
            originalUrl = firstNonBlank(
                urls?.optString("original", "") ?: "",
                body.optString("original", "")
            ),
            tags = buildList {
                val entries = body.optJSONObject("tags")?.optJSONArray("tags") ?: JSONArray()
                for (index in 0 until entries.length()) {
                    val entry = entries.optJSONObject(index) ?: continue
                    val raw = entry.optString("tag", "").trim()
                    if (raw.isNotEmpty()) add(raw)
                    val translation = entry.optJSONObject("translation")
                    val translated = translation?.optString("en", "")?.trim().orEmpty()
                    if (translated.isNotEmpty()) add(translated)
                }
            },
            artistName=artworkArtistName(body),
            width=body.optInt("width",0).takeIf{it>0},
            height=body.optInt("height",0).takeIf{it>0},
            publisherTagAliases=buildList {
                val entries=body.optJSONObject("tags")?.optJSONArray("tags")?:JSONArray()
                for(i in 0 until entries.length()){
                    val tag=entries.optJSONObject(i)?:continue
                    val raw=tag.optString("tag").trim()
                    if(raw.isBlank())continue
                    val aliases=linkedSetOf(raw)
                    tag.optJSONObject("translation")?.let{translations->
                        for(key in translations.keys())translations.optString(key).trim().takeIf{it.isNotBlank()}?.let(aliases::add)
                    }
                    add(aliases.toList())
                }
            },
            description=body.optString("description").takeIf{it.isNotBlank()}
        )
    }

    fun pageOriginalUrls(id: String): List<String> {
        val root = getJson("$BASE/ajax/illust/$id/pages?lang=en")
        val body: JSONArray = root.getJSONArray("body")
        return buildList {
            for (i in 0 until body.length()) {
                add(body.getJSONObject(i).getJSONObject("urls").getString("original"))
            }
        }
    }

    /** Catalogue-only methods for the shared acquisition agent. No legacy
     * scheduling, exclusion settings, bookmarks or publication are involved. */
    data class UgoiraFrame(val file:String,val delay:Int)
    data class Ugoira(val originalZip:String,val mime:String,val frames:List<UgoiraFrame>)
    fun ugoira(id:String):Ugoira{
        require(id.matches(Regex("[1-9][0-9]*")))
        val body=getJson("$BASE/ajax/illust/$id/ugoira_meta?lang=en").getJSONObject("body")
        val original=body.getString("originalSrc")
        val mime=body.optString("mime_type","application/zip")
        val frames=body.getJSONArray("frames")
        val result=(0 until frames.length()).map{i->frames.getJSONObject(i).let{
            UgoiraFrame(it.getString("file"),it.getInt("delay"))
        }}
        require(result.isNotEmpty()&&result.map{it.file}.distinct().size==result.size&&result.all{
            it.file.matches(Regex("[A-Za-z0-9_.-]+"))&&it.file !in setOf(".","..")&&it.delay>0
        }){"Invalid Pixiv animation frame roster"}
        requireCurrentRequest()
        return Ugoira(original,mime,result)
    }
    private fun observedArtworks(rows:JSONArray):List<ArtworkPreview> = (0 until rows.length()).mapNotNull{i->
        val row=rows.getJSONObject(i)
        if(row.optBoolean("isAd")||row.has("adContainerId")&&!row.isNull("adContainerId")&&row.optString("adContainerId").isNotBlank())return@mapNotNull null
        val id=row.optString("id");val owner=row.optString("userId")
        require(id.matches(Regex("[1-9][0-9]*"))&&owner.matches(Regex("[1-9][0-9]*"))){"Pixiv artwork identity unavailable"}
        artworkPreview(id,row,owner)
    }.distinctBy{it.id}
    fun recommendationArtworks():List<ArtworkPreview>{
        val body=getJson("$BASE/ajax/discovery/artworks?mode=all&limit=100&lang=en").getJSONObject("body")
        // The site's observed recommendation roster, not a local model or
        // a fabricated feed; this endpoint provides a fresh bounded batch.
        val rows=body.optJSONObject("thumbnails")?.optJSONArray("illust")
            ?:throw IOException("Pixiv native discovery roster unavailable")
        return observedArtworks(rows).also{requireCurrentRequest()}
    }
    fun searchArtworks(term:String,page:Int):FollowingFeedPage{
        require(term.isNotBlank()&&page>0)
        val encoded=java.net.URLEncoder.encode(term,"UTF-8").replace("+","%20")
        val body=getJson("$BASE/ajax/search/artworks/$encoded?word=$encoded&p=$page&s_mode=s_tag_full&lang=en").getJSONObject("body")
        val results=body.getJSONObject("illustManga")
        val rows=results.getJSONArray("data")
        val total=results.getInt("total")
        require(total>=0)
        val artworks=observedArtworks(rows)
        // Explicit provider terminal page when supplied; otherwise an
        // actual empty source page is the boundary. Never guess a fixed
        // native page width or stop on a filtered preview count.
        val last=results.optInt("lastPage",-1)
        return FollowingFeedPage(artworks,rows.length()==0||last>=0&&page>=last)
    }
    fun bookmark(id: String) {
        val token = csrfToken ?: fetchCsrfToken().also { csrfToken = it }
        val payload = JSONObject()
            .put("illust_id", id)
            .put("restrict", 0)
            .put("comment", "")
            .put("tags", JSONArray())
            .toString()

        try {
            postJson("$BASE/ajax/illusts/bookmarks/add", payload, token)
        } catch (e: HttpStatusException) {
            if (e.code == 403) {
                val fresh = fetchCsrfToken().also { csrfToken = it }
                postJson("$BASE/ajax/illusts/bookmarks/add", payload, fresh)
            } else {
                throw e
            }
        }
    }

    private fun artworkPreviews(
        userId: String,
        ids: List<String>
    ): List<ArtworkPreview> {
        if (ids.isEmpty()) return emptyList()

        val idQuery = ids.distinct().joinToString("&") { "ids%5B%5D=$it" }
        val root = getJson(
            "$BASE/ajax/user/$userId/profile/illusts?" +
                "$idQuery&work_category=illustManga&is_first_page=1&lang=en"
        )
        val body = root.optJSONObject("body") ?: return emptyList()
        val works = body.optJSONObject("works") ?: body
        val out = mutableListOf<ArtworkPreview>()

        for (id in ids) {
            val item = works.optJSONObject(id) ?: continue
            out += artworkPreview(id, item, userId)
        }
        return out
    }

    private fun artworkPreview(
        id: String,
        item: JSONObject?,
        fallbackUserId: String
    ): ArtworkPreview {
        val urls = item?.optJSONObject("urls")
        return ArtworkPreview(
            id = id,
            userId = item?.optString("userId", fallbackUserId)?.takeIf { it.isNotBlank() }
                ?: fallbackUserId,
            title = item?.optString("title", "") ?: "",
            thumbnailUrl = firstNonBlank(
                item?.optString("url", "") ?: "",
                urls?.optString("small", "") ?: "",
                urls?.optString("regular", "") ?: "",
                urls?.optString("thumb_mini", "") ?: ""
            )
        )
    }

    private fun firstNonBlank(vararg values: String): String? =
        values.firstOrNull { it.isNotBlank() }

    private fun findString(obj: JSONObject, key: String): String? {
        if (obj.has(key)) {
            val value = obj.optString(key, "")
            if (value.isNotBlank()) return value
        }

        val keys = obj.keys()
        while (keys.hasNext()) {
            val next = keys.next()
            when (val value = obj.opt(next)) {
                is JSONObject -> findString(value, key)?.let { return it }
                is JSONArray -> {
                    for (i in 0 until value.length()) {
                        val child = value.optJSONObject(i) ?: continue
                        findString(child, key)?.let { return it }
                    }
                }
            }
        }
        return null
    }

    private fun fetchCsrfToken(): String {
        val html = requestText("$BASE/", "GET", null, null)
        return PixivCsrf.extract(html)?:throw PixivAccountRequestException(PixivAccountIssue.ACCOUNT)
    }

    private fun getJson(url: String): JSONObject {
        val root = JSONObject(requestText(url, "GET", null, null))
        if (root.optBoolean("error", false))throw PixivAccountRequestException(PixivAccountIssue.RESPONSE)
        return root
    }

    private fun postJson(url: String, body: String, csrf: String): JSONObject {
        val root = JSONObject(requestText(url, "POST", body, csrf))
        if (root.optBoolean("error", false))throw PixivAccountRequestException(PixivAccountIssue.RESPONSE)
        return root
    }

    private fun requestText(
        urlString: String,
        method: String,
        body: String?,
        csrf: String?
    ): String {
        requireCurrentSession()
        return requestCookies.withExplicitSession(sessionCookie){
            val route=metadata.value
            requestTextForSession(route,URI(urlString),method,body,csrf).also{requireCurrentRequest()}
        }
    }
    internal fun requireCurrentRequest(){
        requireCurrentSession()
        if(metadata.isInitialized())metadata.value.checkCurrent()
        if(legacyControl&&SyncControl.isStopping()||Thread.currentThread().isInterrupted)throw SyncCancelledException()
    }

    private fun requireCurrentSession(){
        if(SessionStore.verifiedCookie(context)!=sessionCookie)
            throw PixivAccountRequestException(PixivAccountIssue.ACCOUNT)
    }

    private fun requestTextForSession(route:NetworkRoute.MetadataBinding,selected:URI,
                                      method:String,body:String?,csrf:String?):String{
        var address=selected
        val visited=hashSetOf<URI>()
        repeat(3){
            requireCurrentRequest()
            if(!visited.add(address))throw PixivAccountRequestException(PixivAccountIssue.RESPONSE)
            val conn=route.open(address)
            if(legacyControl)NetworkRequestRegistry.register(conn)
            try{
                conn.requestMethod=method
                conn.instanceFollowRedirects=false
                conn.connectTimeout=12_000
                conn.readTimeout=30_000
                conn.setRequestProperty("User-Agent",if(legacyControl)USER_AGENT else "Asterion Nexus (Android; personal-use client)")
                conn.setRequestProperty("Accept","application/json,text/html;q=0.9,*/*;q=0.8")
                conn.setRequestProperty("Accept-Language","en-US,en;q=0.8")
                conn.setRequestProperty("Referer","$BASE/")
                conn.setRequestProperty("Cookie",sessionCookie)
                if(!csrf.isNullOrBlank())conn.setRequestProperty("X-CSRF-TOKEN",csrf)
                if(body!=null){
                    conn.doOutput=true
                    conn.setRequestProperty("Content-Type","application/json; charset=utf-8")
                    conn.outputStream.use{it.write(body.toByteArray(StandardCharsets.UTF_8))}
                }
                val code=conn.responseCode
                requireCurrentRequest()
                if(code in 300..399){
                    val location=conn.getHeaderField("Location")
                    val next=runCatching{address.resolve(requireNotNull(location))}.getOrNull()
                    if(next?.let(PixivAccountPolicy::loginRedirect)==true)
                        throw PixivAccountRequestException(PixivAccountIssue.ACCOUNT)
                    // Only the root HTML page used for CSRF may localize.
                    // An API redirect must not change the account, offset
                    // or requested endpoint, and a POST is never replayed.
                    if(method!="GET"||!PixivAccountPolicy.landing(selected,next))
                        throw PixivAccountRequestException(PixivAccountIssue.RESPONSE)
                    address=checkNotNull(next)
                }else{
                    if(code !in 200..299)throw HttpStatusException(code,"HTTP $code from Pixiv")
                    return conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use{it.readText()}
                }
            }catch(problem:Exception){
                if(legacyControl&&SyncControl.isStopping()||Thread.currentThread().isInterrupted)throw SyncCancelledException()
                throw problem
            }finally{
                if(legacyControl)NetworkRequestRegistry.unregister(conn)
                runCatching{conn.disconnect()}
            }
        }
        throw PixivAccountRequestException(PixivAccountIssue.RESPONSE)
    }

}

class HttpStatusException(val code: Int, message: String) : IOException(message)
