package com.azrael.pixivdumpsync

import android.content.Context
import com.asterion.videoflow.NetworkRoute
import com.asterion.videoflow.WebDiscovery
import com.azrael.galleryflow.GalleryOriginalUrl
import com.azrael.galleryflow.HttpClient
import com.azrael.galleryflow.SiteSession
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.CancellationException

/** Source of actual chapter text for the EPUB worker. An index or browser
 * observation can name a chapter but never provide bytes for this path. */
internal class NovelChapterTransport(
    context:Context,private val source:String,private val stopped:()->Boolean
){
    private val app=context.applicationContext
    // Keep the admitted proxy/VPN handle for the job slice, not just the
    // currently available Android default network. Each separately listed
    // publisher alias must still pass the original same-series scope.
    private val routes=mutableMapOf<String,NetworkRoute.AcquisitionBinding>()

    fun requireActive(){
        if(stopped()||Thread.currentThread().isInterrupted)
            throw CancellationException("Novel download paused")
        for(route in routes.values)route.checkCurrent()
    }

    private sealed interface Observation {
        data class Redirect(val target:String):Observation
        data class Chapter(val text:Document):Observation
    }

    fun load(address:String):Document{
        require(NovelEpubParser.chapterAddress(source,address)){
            "The publisher’s link is not a chapter of the selected novel"
        }
        requireActive()
        val site=NetworkRoute.siteKey(address)
        val route=routes.getOrPut(site){NetworkRoute.bindAcquisition(app,source,address)}
        var target=URI(address).toASCIIString()
        val visited=hashSetOf<String>()
        repeat(4){
            check(visited.add(target)){"The publisher repeated this chapter redirect"}
            val received=NovelHttpPacing.serializedRequest(app,target){request(address,target,route)}
            when(received){
                is Observation.Chapter->return received.text
                is Observation.Redirect->target=received.target
            }
        }
        error("Unable to reach the exact chapter. Review the novel’s current publisher link.")
    }

    private fun request(selected:String,target:String,route:NetworkRoute.AcquisitionBinding):Observation{
        requireActive()
        val connection=route.open(target)
        NetworkRequestRegistry.register(connection)
        try{
            connection.instanceFollowRedirects=false
            connection.connectTimeout=24_000
            connection.readTimeout=24_000
            connection.setRequestProperty("User-Agent",HttpClient.USER_AGENT)
            connection.setRequestProperty("Accept","text/html, application/xhtml+xml")
            connection.setRequestProperty("Accept-Encoding","identity")
            // Each exact publisher origin gets only its connected session.
            // Do not forward the first request's cookie on a redirect.
            fun cookie()=if(SiteSession.bound(app,target)&&!SiteSession.explicitlyDisconnected(app,target))
                SiteSession.cookie(app,target) else null
            val session=cookie()
            session?.let{connection.setRequestProperty("Cookie",it)}
            requireActive()
            val status=connection.responseCode
            fun unchanged(){
                requireActive()
                check(connection.url.toString()==target){"The publisher opened a different chapter"}
                if(cookie()!=session)
                    throw IOException("The website session changed; check the connection and retry this novel")
            }
            unchanged()
            val retry=connection.getHeaderField("Retry-After")
            if(status==429||status==503&&retry!=null)
                throw NovelRateLimited(NovelHttpPacing.recordRateLimit(app,target,retry))
            if(status in REDIRECTS){
                val location=GalleryOriginalUrl.redirect(target,headers(connection,"Location"))
                check(location!=null&&NovelEpubParser.sameReaderPage(URI(selected).toASCIIString(),location)&&
                    NetworkRoute.siteKey(location)==NetworkRoute.siteKey(selected)){
                    "The publisher opened a different chapter. Open the selected series and retry."
                }
                return Observation.Redirect(location)
            }
            if(status==401)throw IOException("Novel source HTTP 401; reconnect the website account")
            if(status==402||status==403)throw IOException(ACCESS)
            if(status!=200)throw IOException("Novel chapter HTTP $status; no chapter was saved")
            val types=headers(connection,"Content-Type")
            val type=checkNotNull(types.singleOrNull()?.toMediaTypeOrNull()?.takeIf{
                it.type+"/"+it.subtype in setOf("text/html","application/xhtml+xml")
            }){
                "The publisher didn’t return a readable chapter; no chapter was saved."
            }
            val encodings=headers(connection,"Content-Encoding")
            val lengths=headers(connection,"Content-Length")
            val range=headers(connection,"Content-Range")
            check(lengths.size<=1&&encodings.size<=1&&range.isEmpty()){
                "The publisher returned incomplete chapter bytes; retry this novel."
            }
            if(encodings.any{!it.trim().equals("identity",true)})
                throw IOException("The publisher didn’t return a complete chapter on the saved route; retry this novel.")
            if(lengths.isNotEmpty())
                check((lengths.single().trim().toLongOrNull()?:-1L) in 1L..BODY_LIMIT.toLong()){
                    "The publisher’s chapter extent is invalid or too large; no chapter was saved."
                }
            val bytes=connection.inputStream.use{input->
                val sink=ByteArrayOutputStream()
                val buffer=ByteArray(32768)
                while(true){
                    requireActive()
                    val n=input.read(buffer)
                    if(n<0)break
                    check(n>0&&n<=BODY_LIMIT-sink.size()){
                        "The publisher’s chapter is incomplete or too large; no chapter was saved."
                    }
                    sink.write(buffer,0,n)
                }
                sink.toByteArray()
            }
            unchanged()
            check(DiscoveryPageBody.complete(status,null,lengths.singleOrNull(),encodings.singleOrNull(),
                bytes.size,BODY_LIMIT)){"Incomplete publisher chapter; previous progress was kept."}
            val document=ByteArrayInputStream(bytes).use{Jsoup.parse(it,type.charset()?.name(),target)}
            if(WebDiscovery.accessChallenge(document)||document.title().contains("Access denied",true)||
                document.title().contains("403 Forbidden",true))throw IOException(ACCESS)
            requireActive()
            return Observation.Chapter(document)
        }finally{
            NetworkRequestRegistry.unregister(connection)
            runCatching{connection.disconnect()}
        }
    }

    private fun headers(connection:HttpURLConnection,name:String):List<String> =
        connection.headerFields.entries.filter{name.equals(it.key,true)}.flatMap{it.value}

    companion object{
        internal const val BODY_LIMIT=6_000_000
        private val REDIRECTS=setOf(301,302,303,307,308)
        private const val ACCESS="The publisher blocked this EPUB download. Check website access on the saved route, then retry."
    }
}
