package com.asterion.nexus

import android.content.Context
import com.asterion.videoflow.NetworkRoute
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.AdapterException
import com.azrael.galleryflow.GalleryAccessGate
import com.azrael.galleryflow.HttpClient
import com.azrael.galleryflow.HttpStatusException
import com.azrael.galleryflow.SelectedAlbumScope
import com.azrael.galleryflow.SiteSession
import com.azrael.pixivdumpsync.DiscoveryPageBody
import okhttp3.Cookie
import okhttp3.HttpUrl
import org.jsoup.Jsoup
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit

/** The selected archive resolver used to enter legacy Jsoup/browser networking
 * before the V11 original request acquired its protected route. Reuse its
 * selected-link evidence parser, but all network operations now belong to one
 * pinned current Control epoch. Public share cookies are isolated to the
 * individual resolution; ambient browser cookies need explicit site binding. */
internal class NexusDownloadSelectedArchive(
    private val app:Context,publisher:String,landing:String,private val stop:()->Boolean
):HttpClient(app){
    private val route=NetworkRoute.bindSystemAcquisition(app,publisher,landing)
    private val cookies=mutableListOf<Cookie>()
    private val connectedOrigins=HashMap<String,Boolean>()
    private fun active(){
        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Archive resolution paused")
        route.checkCurrent()
    }
    override fun metadataCheckpoint():Boolean{active();return true}
    override fun metadataMessage(message:String)=Unit
    private fun approvedRedirect(address:String,target:String):Boolean{
        return when{
            SelectedAlbumScope.is4khdBridge(address)->SelectedAlbumScope.same4khdSelection(address,target)||isReal4khdBridge(target)
            SelectedAlbumScope.is4khdAlbum(address)->SelectedAlbumScope.same4khdSelection(address,target)
            isTeraBoxHost(AdaptiveProviderUrl.parse(address)?.host.orEmpty())->isTeraBoxHost(AdaptiveProviderUrl.parse(target)?.host.orEmpty())&&isReal4khdBridge(target)
            else->AdaptiveProviderUrl.sameProvider(address,target)
        }
    }
    private fun cookieHeader(url:HttpUrl):String?{
        val now=System.currentTimeMillis()
        cookies.removeAll{it.expiresAt<=now}
        val own=cookies.filter{it.matches(url)}.map{it.name+"="+it.value}
        val connectedNow=SiteSession.bound(app,url.toString())
        val previous=connectedOrigins.putIfAbsent(url.host,connectedNow)
        if(previous!=null&&previous!=connectedNow||SiteSession.explicitlyDisconnected(app,url.toString()))
            throw NexusDownloadBlocked(NexusDownloadRequirement.ACCOUNT)
        val connected=if(connectedNow)SiteSession.cookie(app,url.toString()) else null
        // New cookies set during this exact resolution override stale copied
        // browser values of the same name without changing the saved account.
        val inherited=connected.orEmpty().split(';').map(String::trim).filter{it.contains('=')}
        val names=own.map{it.substringBefore('=')}.toSet()
        return (own+inherited.filter{it.substringBefore('=') !in names}).joinToString("; ").ifBlank{null}
    }
    private fun capture(url:HttpUrl,headers:okhttp3.Headers){
        for(cookie in Cookie.parseAll(url,headers)){
            cookies.removeAll{it.name==cookie.name&&it.domain==cookie.domain&&it.path==cookie.path}
            if(cookie.expiresAt>System.currentTimeMillis())cookies.add(cookie)
        }
    }
    override fun textResponse(url:String,referer:String?,accept:String,timeoutMs:Int):TextResponse{
        var current=AdaptiveProviderUrl.parse(url)?.toString()?:throw IOException("Selected archive locator is not public HTTPS")
        var from=referer
        val deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong().coerceAtLeast(1L))
        val visited=hashSetOf<String>()
        while(true){
            active();require(visited.add(current)&&visited.size<=16){"Archive redirect loop"}
            val remaining=TimeUnit.NANOSECONDS.toMillis(deadline-System.nanoTime())
            if(remaining<=0)throw java.net.SocketTimeoutException("Archive metadata deadline elapsed")
            val target=checkNotNull(AdaptiveProviderUrl.parse(current))
            val headers=linkedMapOf("User-Agent" to USER_AGENT,"Accept" to accept,"Accept-Encoding" to "identity")
            // Full query strings may contain signed share details. Only
            // forward the literal selected referer to its own host.
            from?.let{previous->AdaptiveProviderUrl.parse(previous)?.let{
                headers["Referer"]=if(it.host==target.host)it.toString() else it.newBuilder().encodedPath("/").query(null).build().toString()
            }}
            cookieHeader(target)?.let{headers["Cookie"]=it}
            route.renderedResource(current,headers,remaining).use{response->
                active();capture(target,response.headers)
                if(response.code in setOf(301,302,303,307,308)){
                    val locations=response.headers.values("Location")
                    val next=locations.singleOrNull()?.let{AdaptiveProviderUrl.resolve(current,it)}
                        ?:throw AdapterException("Publisher redirect did not expose a unique public HTTPS destination")
                    require(approvedRedirect(current,next)){"Publisher redirected outside its selected archive"}
                    if(SelectedAlbumScope.is4khdBridge(current)&&isReal4khdBridge(next)&&!isTeraBoxHost(AdaptiveProviderUrl.parse(next)?.host.orEmpty()))
                        return TextResponse("",next,null)
                    from=current;current=next
                    return@use
                }
                if(response.code!=200)throw HttpStatusException(response.code,"Publisher metadata HTTP "+response.code)
                val body=response.body?:throw IOException("Publisher metadata body absent")
                val bytes=ByteArrayOutputStream()
                body.byteStream().use{input->
                    val buffer=ByteArray(32768)
                    while(true){
                        active();val n=input.read(buffer);if(n<0)break;if(n==0)throw IOException("Metadata read made no progress")
                        require(bytes.size().toLong()+n<=DiscoveryPageBody.PROVIDER){"Publisher metadata response exceeded safe inspection extent"}
                        bytes.write(buffer,0,n)
                    }
                }
                require(DiscoveryPageBody.complete(response.code,response.header("Content-Range"),
                    response.header("Content-Length"),response.header("Content-Encoding"),bytes.size(),DiscoveryPageBody.PROVIDER)){"Incomplete publisher metadata response"}
                val contentType=response.header("Content-Type")
                val raw=bytes.toByteArray()
                val encoding=body.contentType()?.charset()
                val text=if(encoding!=null)String(raw,encoding) else if(contentType.orEmpty().contains("html",true))
                    Jsoup.parse(raw.inputStream(),null,current).outerHtml() else String(raw,Charsets.UTF_8)
                active()
                if(GalleryAccessGate.isMaskedForbidden(current,response.code,text))throw HttpStatusException(403,"Publisher returned an access-denied page")
                return TextResponse(text,current,contentType)
            }
        }
    }
    override fun renderedMetadata(app:Context,url:String,referer:String?):String{
        active()
        // The current V11 read-only renderer delegates admitted HTTPS GETs
        // to bound native sockets, blocks renderer-originated network loads,
        // and does not execute selected-site POST or challenge bypass.
        val document=NexusDownloadV11Rendered.page(app,url,url,{stop()||Thread.currentThread().isInterrupted||runCatching{route.checkCurrent();false}.getOrDefault(true)}){
            if(SelectedAlbumScope.is4khdBridge(url))selectedBridgeTarget(it.outerHtml(),url)!=null
            else it.select("a[download][href], a#downloadButton[href], a#download[href], [data-download-url], [data-original-url]").isNotEmpty()
        }
        active()
        if(document!=null)return document.outerHtml()
        // A selected publisher may require a genuine same-page POST or
        // dynamic account action that the GET-only renderer cannot represent.
        // The retained browser fallback has its own verified-lockdown route
        // guard and never runs on the ordinary path.
        val html=com.azrael.pixivdumpsync.BrowserPageFetch.html(app,url,referer)
        active();return html
    }
}
