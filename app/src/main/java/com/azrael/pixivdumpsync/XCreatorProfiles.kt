package com.azrael.pixivdumpsync

import android.app.Activity
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URLEncoder

/** Cached per-creator X avatars and latest photo thumbnails.
 * Only public FxEmbed profile/media metadata is retrieved; X downloader remains authoritative.
 */
object XCreatorProfiles {
    data class Profile(val name:String,val avatar:String?,val photos:List<String>,
                       val fetched:Long,val error:String?,val userId:String?=null,val handle:String?=null)
    private const val PREF="asterion_x_creator_profiles_v2"
    private const val DAY=24L*60L*60L*1000L
    private val executor=PreviewLoadExecutor.create(2).apply{
        rejectedExecutionHandler=java.util.concurrent.ThreadPoolExecutor.AbortPolicy()
    }
    private val inflight=PreviewSubscribers<Profile?>()
    private fun key(handle:String)=handle.trim().removePrefix("@").lowercase()
    private fun cacheKey(handle:String,identity:String?)=identity?.let{"id:"+it}?:"handle:"+key(handle)
    fun cached(c:Context,handle:String,identity:String?=null):Profile?=runCatching{
        val s=c.getSharedPreferences(PREF,0).getString(cacheKey(handle,identity),null)?:return null
        val o=JSONObject(s)
        val id=o.optString("user_id").takeIf{XFollowIdentityStore.validId(it)}?:return null
        if(identity!=null&&id!=identity)return null
        val a=o.optJSONArray("photos")
        Profile(o.optString("name").ifBlank{handle},o.optString("avatar").takeIf{it.startsWith("https://")},
            (0 until minOf(6,a?.length()?:0)).mapNotNull{i->
                a?.optString(i)?.takeIf{it.startsWith("https://pbs.twimg.com/media/")}
            },o.optLong("fetched"),o.optString("error").takeIf{it.isNotBlank()},id,o.optString("handle").takeIf{it.isNotBlank()})
    }.getOrNull()
    private fun fetch(url:String):JSONObject{
        val response=Jsoup.connect(url).ignoreHttpErrors(true).ignoreContentType(true)
            .userAgent("Mozilla/5.0 (Linux; Android 17) AsterionDownloader/1.3")
            .timeout(18000).maxBodySize(2_000_000).execute()
        require(response.statusCode() in 200..299){"Profile HTTP "+response.statusCode()}
        val data=JSONObject(response.body())
        require(data.optInt("code",200) in 200..299){"Profile not available"}
        return data
    }
    internal fun parseProfile(profile:JSONObject,timeline:JSONObject,handle:String,
                              stamp:Long=System.currentTimeMillis(),expectedId:String?=null):Profile {
        val user=profile.optJSONObject("user")?:profile.optJSONObject("profile")
            ?:profile.optJSONObject("author")
        val id=user?.optString("id").orEmpty()
        val actual=user?.optString("screen_name").orEmpty()
        require(XFollowIdentityStore.validId(id)&&XFollowingImportPolicy.isFollowedAccount(actual,true)&&
            (if(expectedId!=null)expectedId==id else actual.equals(handle,true))){"X profile identity unavailable or changed"}
        val name=user?.optString("name").orEmpty().ifBlank{"@"+actual}
        val avatar=user?.optString("avatar_url").orEmpty().takeIf{
            it.startsWith("https://") && SearchRanking.validUrl(it)
        }
        val images=LinkedHashSet<String>()
        fun media(post:JSONObject){
            if(post.optJSONObject("author")?.optString("id")!=id)return
            val photos=post.optJSONObject("media")?.optJSONArray("photos")
            for(i in 0 until minOf(photos?.length()?:0,9)){
                val url=photos?.optJSONObject(i)?.optString("url").orEmpty()
                if(url.startsWith("https://pbs.twimg.com/media/"))images+=url
                if(images.size>=5)return
            }
        }
        val timelineItems=timeline.optJSONArray("results")
        for(i in 0 until minOf(timelineItems?.length()?:0,35)){
            timelineItems?.optJSONObject(i)?.let(::media)
            if(images.size>=5)break
        }
        return Profile(name,avatar,images.take(5),stamp,null,id,actual)
    }
    fun load(a:Activity,handle:String,onReady:(Profile)->Unit)=load(a,handle,null,onReady)
    fun load(a:Activity,handle:String,identity:String?,onReady:(Profile)->Unit){
        if(!NocturneDesign.showPreviews(a))return
        val normalized=key(handle)
        if(!normalized.matches(Regex("[a-z0-9_]{1,15}"))||
            (identity!=null&&!XFollowIdentityStore.validId(identity)))return
        val cache=cacheKey(normalized,identity)
        val current=cached(a,normalized,identity)
        current?.let(onReady)
        val age=System.currentTimeMillis()-(current?.fetched?:0L)
        if(current!=null && age<(if(current.error==null)DAY else 2*60*60_000L))return
        val app=a.applicationContext
        if(!inflight.subscribe(cache,a){value->
            if(value!=null&&NocturneDesign.showPreviews(app))onReady(value)
        })return
        try{executor.execute{
            // A hidden preference is not a failed source. Do not overwrite
            // retained, owner-bound metadata or create a failure cooldown.
            fun visibleFetch(url:String):JSONObject{
                if(!NocturneDesign.showPreviews(app))throw java.util.concurrent.CancellationException()
                return fetch(url)
            }
            val saved=runCatching{
                val route=identity?.let{"id:"+it}?:URLEncoder.encode(normalized,"UTF-8")
                val root=visibleFetch("https://api.fxtwitter.com/2/profile/"+route)
                val user=parseProfile(root,JSONObject(),normalized,expectedId=identity)
                val endpoint="https://api.fxtwitter.com/2/profile/id:"+checkNotNull(user.userId)
                val media=runCatching{visibleFetch(endpoint+"/media?count=30")}
                    .recoverCatching{
                        if(it is java.util.concurrent.CancellationException)throw it
                        visibleFetch(endpoint+"/statuses?count=30")
                    }.getOrThrow()
                parseProfile(root,media,normalized,expectedId=user.userId)
            }.getOrElse{e->
                if(e is java.util.concurrent.CancellationException || !NocturneDesign.showPreviews(app)){
                    inflight.complete(cache,null)
                    return@execute
                }
                val previous=identity?.let{cached(app,normalized,it)}
                // Never display another account's mutable-handle cache after
                // a lookup failure. Only an independently bound identity can
                // reuse previously attributed artwork.
                Profile(previous?.name?:("@"+normalized),previous?.avatar,
                    previous?.photos.orEmpty(),System.currentTimeMillis(),
                    (e.message?:"Metadata unavailable").take(120),previous?.userId,previous?.handle)
            }
            if(!NocturneDesign.showPreviews(app)){
                inflight.complete(cache,null)
                return@execute
            }
            val json=JSONObject().apply{
                put("name",saved.name);put("avatar",saved.avatar?:"")
                put("photos",JSONArray(saved.photos));put("fetched",saved.fetched)
                put("error",saved.error?:"");put("user_id",saved.userId?:"");put("handle",saved.handle?:"")
            }
            try{
                if(saved.userId!=null)app.getSharedPreferences(PREF,0).edit().putString(cache,json.toString()).apply()
            }finally{inflight.complete(cache,saved)}
        }}catch(_:java.util.concurrent.RejectedExecutionException){
            inflight.complete(cache,current?:Profile("@"+normalized,null,emptyList(),
                System.currentTimeMillis(),"Preview queue busy; retry"))
        }
    }
}
