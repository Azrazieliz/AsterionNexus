package com.azrael.galleryflow

import android.content.Context
import com.azrael.pixivdumpsync.DiscoveryPageBody
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import com.asterion.videoflow.NetworkRoute
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.DataNode
import org.jsoup.nodes.Document
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

internal object AdaptiveProviderUrl {
    fun parse(address: String): HttpUrl? {
        if (address.length !in 1..8192 || address.any { it <= ' ' || it == '\\' }) return null
        val url = address.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty())
            return null
        val host = url.host
        if (host.endsWith('.') || !host.contains('.') ||
            host.all { it.isDigit() || it == '.' } || host.contains(':') ||
            host.endsWith(".local") || host.endsWith(".localhost") || host.endsWith(".onion"))
            return null
        return url.newBuilder().fragment(null).build()
    }

    fun resolve(page: String, reference: String): String? {
        if (reference.isBlank() || reference.startsWith('#') ||
            reference.any { it <= ' ' || it == '\\' }) return null
        val target = parse(page)?.resolve(reference) ?: return null
        return parse(target.toString())?.toString()
    }

    fun sameProvider(root: String, target: String): Boolean {
        val a = parse(root) ?: return false
        val b = parse(target) ?: return false
        val registered = a.topPrivateDomain()
        return a.host.removePrefix("www.") == b.host.removePrefix("www.") ||
            (registered != null && registered == b.topPrivateDomain())
    }

    /** A related host may carry a file; it isn't a grant to page a sibling feed. */
    fun samePublisher(root:String,target:String):Boolean{
        val source=parse(root)?:return false
        val destination=parse(target)?:return false
        return source.host.removePrefix("www.")==destination.host.removePrefix("www.")
    }

    /** A provider origin is not an item. Only tolerate the canonical www
     * alias and one trailing slash. Query order (including repeated keys)
     * remains part of a selected item; a client-side navigation is not a
     * substitute for the requested resource. */
    fun sameSelection(requested:String,actual:String?):Boolean{
        val left=parse(requested)?:return false
        val right=parse(actual?:return false)?:return false
        return requested.substringAfter('#',"")==actual.substringAfter('#',"")&&
            left.host.removePrefix("www.")==right.host.removePrefix("www.")&&
            left.encodedPath.removeSuffix("/")==right.encodedPath.removeSuffix("/")&&
            left.encodedQuery==right.encodedQuery
    }

    fun isPublicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress) return false
        val bytes = address.address.map { it.toInt() and 255 }
        if (bytes.size == 16)
            return bytes[0] in 32..63 &&
                bytes.take(4) != listOf(32, 1, 13, 184) &&
                bytes.take(2) != listOf(32, 2) &&
                bytes.take(4) != listOf(32, 1, 0, 0)
        val (a, b, c) = bytes
        return a in 1..223 &&
            !(a == 100 && b in 64..127) &&
            !(a == 192 && b == 0 && c in setOf(0, 2)) &&
            !(a == 198 && (b in 18..19 || b == 51 && c == 100)) &&
            !(a == 203 && b == 0 && c == 113)
    }
}

internal class AdaptiveProviderTransport(
    private val context: Context,
    private val provider: String,
    private val checkpoint: () -> Boolean,
    private val watch:com.asterion.videoflow.DirectRequestWatch?=null,
    private val admitUrl:(String)->Boolean={true},
    private val readOnlyCatalogue:Boolean=false,
    /** Explicit ordinary V11 source authority only. Legacy retired feeds
     * retain their existing block; the callback cannot bypass route or
     * public-origin constraints. */
    private val allowRetiredOriginal:(String)->Boolean={false}
) : AdaptiveEvidence {
    private var requests = 0
    override fun remainingRequests():Int=(MAX_REQUESTS-requests).coerceAtLeast(0)
    private var routedNetwork:android.net.Network?=null
    private var routedEpoch:String?=null
    private var routedInspection:OkHttpClient?=null
    private var routedTransfer:OkHttpClient?=null
    private fun routedClient(network:android.net.Network,transfer:Boolean):OkHttpClient{
        val epoch=NetworkRoute.ownerEpoch(context,network)
        if(routedNetwork!=network||routedEpoch!=epoch||routedInspection==null){
            routedInspection?.connectionPool?.evictAll()
            routedNetwork=network;routedEpoch=epoch
            val client=inspectionClient.newBuilder().socketFactory(network.socketFactory)
                .connectionPool(okhttp3.ConnectionPool())
                .dns(object:Dns{
                    override fun lookup(hostname:String):List<InetAddress>{
                        return NetworkRoute.resolvePublicHost(context,network,epoch,hostname)
                    }
                }).build()
            routedInspection=client
            routedTransfer=client.newBuilder().callTimeout(0,TimeUnit.SECONDS).readTimeout(45,TimeUnit.SECONDS).build()
        }
        return checkNotNull(if(transfer)routedTransfer else routedInspection)
    }

    override fun page(address: String): Document = pageWithOversized(address,null)

    internal fun pageWithOversized(address:String,oversized:((File,String?,String)->Nothing)?):Document =
        request(address, address, page = true).read { response ->
            val doc = checkedDocument(response,context.cacheDir,checkpoint,oversized)
            if(!checkpoint())throw SyncCancelledException()
            if (com.asterion.videoflow.WebDiscovery.accessChallenge(doc))
                throw AdapterException("The website requires verification in its own browser session")
            doc
        }

    override fun rendered(address: String): Document? {
        if(readOnlyCatalogue)return com.asterion.nexus.NexusDownloadV11Rendered.page(context,provider,address,{!checkpoint()})
        if (!AdaptiveProviderUrl.sameProvider(provider, address) || !SiteSession.bound(context, address))
            return null
        val observed = linkedSetOf<String>()
        val content = com.azrael.pixivdumpsync.BrowserPageFetch.html(context, address, null, observed)
        if (content.length > MAX_HTML) throw AdapterException("Rendered page exceeded the inspection size limit")
        val doc = Jsoup.parse(content, address)
        if (com.asterion.videoflow.WebDiscovery.accessChallenge(doc))
            throw AdapterException("The website is still waiting for session verification")
        val api = synchronized(observed) { observed.toList() }
        for (endpoint in api) {
            val json = try {
                request(endpoint, address, page = true, json = true).read {
                    if (it.header("Content-Type").orEmpty().contains("json", true)) boundedBody(it, 200_000).string()
                    else null
                }
            } catch (e: HttpStatusException) {
                if (e.code == 429) throw e
                null
            }
            if(!checkpoint())throw SyncCancelledException()
            if (json != null)
                doc.head().appendElement("script").attr("type", "application/ld+json")
                    .appendChild(DataNode(json))
        }
        return doc
    }

    /** Preview transport uses the exact same public-DNS, HTTPS, redirect,
     * session and network-route checks as inspection. Never publish these
     * derived bytes as an acquired original. */
    fun copyPreview(address: String, referer: String, destination: File) {
        request(address, referer).read { response ->
            val body = response.body ?: throw AdapterException("Preview has no body")
            val limit = 24L * 1024L * 1024L
            if (response.code != 200 || !response.header("Content-Type").orEmpty().startsWith("image/", true) ||
                body.contentLength() > limit) throw AdapterException("Invalid or oversized preview response")
            val received = destination.outputStream().buffered().use { output ->
                body.byteStream().use { input ->
                    com.azrael.pixivdumpsync.ThumbnailPayloadLimit.copy(input, output, limit)
                }
            }
            com.azrael.pixivdumpsync.ThumbnailPayloadLimit.requireComplete(response.code, body.contentLength(), received)
        }
    }

    override fun verify(candidate: AdaptiveCandidate): AdaptiveOriginal? =
        if(readOnlyCatalogue)verifyV11(candidate) else request(candidate.url, candidate.page, range = true).read { response ->
            val body = response.body ?: return null
            if (!identityEncoding(response.header("Content-Encoding"))) return null
            val type = response.header("Content-Type").orEmpty().substringBefore(';').lowercase()
            // Typed text/JSON model originals are valid, but never let
            // an HTML/XML access page pass the specialist payload gate.
            if(type.contains("html")||type.contains("xml")||
                candidate.kind!=MediaKind.FILE&&(type.startsWith("text/")||type.contains("json")))return null
            val source = body.source()
            source.request(PROBE_BYTES.toLong())
            val size = minOf(source.buffer.size, PROBE_BYTES.toLong())
            val bytes = source.readByteArray(size)
            val total = if (response.code == 206) {
                val value = RANGE.matchEntire(response.header("Content-Range").orEmpty()) ?: return null
                val end = value.groupValues[1].toLongOrNull() ?: return null
                val length = value.groupValues[2].toLongOrNull() ?: return null
                if (!validProbeRange(end, length, size, body.contentLength(), PROBE_BYTES.toLong())) return null
                // A 206 response must end exactly at the claimed boundary.
                if (source.request(1L)) return null
                length
            } else {
                if (response.header("Content-Range") != null) return null
                val declared = body.contentLength()
                if (declared >= 0L && (size != minOf(declared, PROBE_BYTES.toLong()) || declared == 0L)) return null
                declared.takeIf { it > 0 }
            }
            val tag=response.header("ETag")?.takeIf{GalleryRangePolicy.strong(it)}
            val name=com.azrael.pixivdumpsync.AuthorizedEndpointInspector.filename(
                response.header("Content-Disposition"),response.request.url.toString())
            verifyPrefix(candidate,type,name,bytes,total,tag)
        }

    private fun verifyPrefix(candidate:AdaptiveCandidate,type:String,name:String?,bytes:ByteArray,total:Long?,tag:String?):AdaptiveOriginal?{
        val size=bytes.size.toLong()
        if(candidate.kind==MediaKind.FILE){
            val format=AdaptiveFileFormat.evidenceFormat(candidate.fileFormat,type,name,bytes)?:return null
            return AdaptiveOriginal(candidate.copy(fileFormat=format),format.mime,expectedBytes=total,observedTag=tag)
        }
        if(!runCatching{OriginalPayloadVerifier.verify(candidate.kind,total?:size,bytes,bytes.size)}.isSuccess)return null
        val detected=OriginalPayloadVerifier.detectedMime(bytes,total?:size)?:return null
        val declaredFamily=type.substringBefore('/')
        if(declaredFamily in setOf("image","video")&&declaredFamily!=detected.substringBefore('/'))return null
        if(candidate.kind==MediaKind.IMAGE){
            val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
            val width=bounds.outWidth;val height=bounds.outHeight
            if(width<=0||height<=0||candidate.responsive&&(minOf(width,height)<320||maxOf(width,height)<800)||
                (candidate.advertisedWidth?:0)>width)return null
            return AdaptiveOriginal(candidate,bounds.outMimeType?:detected,width,height,total,tag)
        }
        return AdaptiveOriginal(candidate,detected,expectedBytes=total,observedTag=tag)
    }

    /** A publisher can serve a shorter valid byte window than the requested
     * inspection prefix. If it is insufficient for actual format/dimensions,
     * extend only an exact strong-validator prefix through bounded positive
     * intervals. The ordinary whole-file transfer still independently
     * verifies all bytes; no probe becomes a whole original receipt. */
    fun verifyV11(candidate:AdaptiveCandidate):AdaptiveOriginal?{
        data class Prefix(val bytes:ByteArray,val total:Long?,val tag:String?,val address:String,
                          val type:String,val name:String?)
        fun readPrefix(response:Response,pin:GalleryV11RangePin?):Prefix?{
            val body=response.body?:return null
            if(response.headers("Content-Range").size>1||response.headers("Content-Length").size>1||
                response.headers("ETag").size>1||response.headers("Content-Encoding").any{!identityEncoding(it)})return null
            val type=response.header("Content-Type").orEmpty().substringBefore(';').lowercase()
            if(type.contains("html")||type.contains("xml")||
                candidate.kind!=MediaKind.FILE&&(type.startsWith("text/")||type.contains("json")))return null
            val tag=response.header("ETag")?.takeIf(GalleryRangePolicy::strong)
            val address=response.request.url.toString()
            val name=com.azrael.pixivdumpsync.AuthorizedEndpointInspector.filename(response.header("Content-Disposition"),address)
            val source=body.source()
            if(pin!=null){
                val window=GalleryV11RangePolicy.window(pin,response.code,tag,address,response.header("Content-Range"),
                    body.contentLength(),response.header("Content-Encoding"))?:return null
                // The range was explicitly bounded to the remaining
                // inspection extent; do not buffer a whole oversized body.
                val requested=minOf(PROBE_BYTES.toLong(),pin.total)
                if(window.endExclusive>requested)return null
                val length=window.endExclusive-window.begin
                if(!source.request(length))return null
                val bytes=source.readByteArray(length)
                if(source.request(1L))return null
                return Prefix(bytes,pin.total,tag,address,type,name)
            }
            source.request(PROBE_BYTES.toLong())
            val size=minOf(source.buffer.size,PROBE_BYTES.toLong())
            val bytes=source.readByteArray(size)
            val total=if(response.code==206){
                val match=RANGE.matchEntire(response.header("Content-Range").orEmpty())?:return null
                val end=match.groupValues[1].toLongOrNull()?:return null
                val extent=match.groupValues[2].toLongOrNull()?:return null
                if(!validProbeRange(end,extent,size,body.contentLength(),PROBE_BYTES.toLong())||source.request(1L))return null
                extent
            }else{
                if(response.header("Content-Range")!=null)return null
                val declared=body.contentLength()
                if(declared>=0&&(declared==0L||size!=minOf(declared,PROBE_BYTES.toLong())))return null
                declared.takeIf{it>0}
            }
            return Prefix(bytes,total,tag,address,type,name)
        }
        val initial=request(candidate.url,candidate.page,range=true).read{readPrefix(it,null)}?:return null
        if(initial.bytes.isEmpty())return null
        verifyPrefix(candidate,initial.type,initial.name,initial.bytes,initial.total,initial.tag)?.let{return it.copy(effectiveAddress=initial.address)}
        val total=initial.total?:return null
        val tag=initial.tag?:return null
        val target=minOf(PROBE_BYTES.toLong(),total).toInt()
        if(initial.bytes.size>=target)return null
        val prefix=ByteArray(target)
        initial.bytes.copyInto(prefix);var received=initial.bytes.size
        // Avoid quadratic prefix copying and repeated image decoding if a
        // publisher advances in unusually small byte windows.
        var inspectAt=minOf(target,maxOf(received*2,received+256))
        while(received<target){
            if(!checkpoint()||Thread.currentThread().isInterrupted)throw SyncCancelledException()
            val pin=GalleryV11RangePin(received.toLong(),total,tag,GalleryRangePolicy.hash(initial.address),null)
            val following=request(candidate.url,candidate.page,range=true,probePin=pin).read{readPrefix(it,pin)}
                ?:return null
            if(following.type!=initial.type||following.bytes.isEmpty()||following.bytes.size>target-received)return null
            following.bytes.copyInto(prefix,destinationOffset=received);received+=following.bytes.size
            if(received>=inspectAt||received==target){
                verifyPrefix(candidate,initial.type,initial.name,prefix.copyOf(received),total,tag)?.let{return it.copy(effectiveAddress=initial.address)}
                inspectAt=minOf(target,maxOf(received*2,received+256))
            }
        }
        return null
    }

    fun open(media:MediaRef,resume:GalleryRangePin?=null):GalleryMediaResponse=
        openMedia(media,resume,null,false)
    fun openV11(media:MediaRef,resume:GalleryV11RangePin?=null):GalleryMediaResponse=
        openMedia(media,null,resume,true)
    private fun openMedia(media:MediaRef,resume:GalleryRangePin?,v11Resume:GalleryV11RangePin?,v11Transfer:Boolean):GalleryMediaResponse{
        val opened=request(media.url,media.referer,transfer=true,resume=resume,v11Resume=v11Resume,v11Transfer=v11Transfer)
        val response=opened.response
        try {
            val body = response.body ?: throw AdapterException("Original body is missing")
            if(media.observedTag!=null&&response.header("ETag")!=media.observedTag)
                throw AdapterException("Selected original revision changed")
            if(!identityEncoding(response.header("Content-Encoding")))
                throw AdapterException("Original response is not identity-encoded")
            val size=body.contentLength()
            if(response.code==200){
                if(response.header("Content-Range")!=null)
                    throw AdapterException("Full original unexpectedly carries a partial range")
                if(media.expectedOriginalBytes!=null&&size>=0L&&size!=media.expectedOriginalBytes)
                    throw AdapterException("Original length changed after provider verification")
            }else if(response.code!=206||(resume==null&&v11Resume==null))
                throw AdapterException("Unrequested partial original")
            return object : GalleryMediaResponse {
                override val input = BufferedInputStream(body.byteStream())
                override val contentType = response.header("Content-Type")?.substringBefore(';')
                // The selected extent is checked independently by intake.
                // It cannot manufacture a transport length for a range pin.
                override val contentLength=size
                override val statusCode=response.code
                override val entityTag=response.header("ETag")
                override val contentRange=response.header("Content-Range")
                override val contentEncoding=response.header("Content-Encoding")
                override val contentDisposition = response.header("Content-Disposition")
                override val finalUrl = response.request.url.toString()
                override fun close() { opened.close() }
            }
        } catch (e: Throwable) {
            opened.close()
            throw e
        }
    }

    // OkHttp execute returns at headers. Keep this exact call cancellable
    // through the body read; redirects detach before binding the next call.
    private class Observed(val response:Response,private val lease:java.io.Closeable?):java.io.Closeable{
        override fun close(){try{response.close()}finally{lease?.close()}}
        inline fun <T> read(block:(Response)->T):T=use{block(it.response)}
    }

    private fun request(
        address: String,
        referer: String,
        page: Boolean = false,
        json: Boolean = false,
        range: Boolean = false,
        transfer:Boolean=false,
        resume:GalleryRangePin?=null,
        v11Resume:GalleryV11RangePin?=null,
        v11Transfer:Boolean=false,
        probePin:GalleryV11RangePin?=null
    ):Observed{
        if(v11Transfer)check(transfer&&!page&&!range&&resume==null)
        if(probePin!=null)check(range&&!transfer&&!page&&GalleryV11RangePolicy.valid(probePin)&&probePin.etag!=null&&
            probePin.offset in 1L until minOf(PROBE_BYTES.toLong(),probePin.total))
        val initial = AdaptiveProviderUrl.parse(address) ?: throw AdapterException("Invalid publisher HTTPS URL")
        if(!admitUrl(initial.toString()))throw AdapterException("Selected original lies outside the admitted resource origin")
        val selected = AdaptiveProviderUrl.parse(referer) ?: throw AdapterException("Invalid selection source")
        if (!AdaptiveProviderUrl.sameProvider(provider, selected.toString()))
            throw AdapterException("Selection is outside the registered provider")
        var current = initial
        val visited=hashSetOf<String>()
        val binding=NetworkRoute.bindSystemAcquisition(context,provider,initial.toString())
        val pinnedNetwork=binding.systemNetwork()
        repeat(5) {
            if (!checkpoint()) throw SyncCancelledException()
            if(!admitUrl(current.toString()))throw AdapterException("Original redirect lies outside the admitted resource origin")
            // The V11 whole-original caller can send another request
            // only after a positively advancing exact interval (or its
            // single checked replacement retry). The inspection budget
            // remains for discovery/legacy routes, but must not turn a
            // provider's small bounded range size into a file-size limit.
            // Each V11 open still has its own bounded redirect chain,
            // live cancellation, admission, network and origin checks.
            // A V11 probe continuation is also a bounded, positively
            // advancing interval, never another inferred discovery URL.
            if(!v11Transfer&&probePin==null&&++requests>MAX_REQUESTS)throw AdaptiveInspectionLimit()
            if(transfer&&(!visited.add(current.toString())||
                com.azrael.pixivdumpsync.ProviderRetirement.isRetired(current.toString())&&!allowRetiredOriginal(current.toString())))
                throw AdapterException("Original destination repeated or no longer supported")
            val inProvider = AdaptiveProviderUrl.sameProvider(provider, current.toString())
            if (page && !inProvider || !page && current.host != initial.host && !(inProvider &&
                    AdaptiveProviderUrl.sameProvider(provider, initial.toString())))
                throw AdapterException("Provider redirected to an unverified origin")
            val request = Request.Builder().url(current)
                .header("User-Agent", HttpClient.USER_AGENT)
                .header("Accept-Encoding", "identity")
            if (json) request.header("Accept", "application/json,application/ld+json")
            if(range){
                val prefix=GalleryV11RangePolicy.atTarget(probePin,current.toString())
                if(prefix==null)request.header("Range","bytes=0-${PROBE_BYTES-1}")
                else request.header("Range","bytes=${prefix.offset}-${minOf(PROBE_BYTES.toLong(),prefix.total)-1}")
                    .header("If-Range",checkNotNull(prefix.etag))
            }
            if(resume!=null||v11Resume!=null)check(transfer&&!range&&!page&&(resume==null||v11Resume==null))
            val suffix=GalleryRangePolicy.atTarget(resume,current.toString())
            val v11Suffix=GalleryV11RangePolicy.atTarget(v11Resume,current.toString())
            if(suffix!=null){
                request.header("Range","bytes="+suffix.offset+"-").header("If-Range",suffix.etag)
            }else if(v11Suffix!=null){
                request.header("Range","bytes="+v11Suffix.offset+"-")
                // An exact independently declared digest can authenticate the
                // completed reconstruction; it is never an HTTP If-Range.
                v11Suffix.etag?.let{request.header("If-Range",it)}
            }
            if (!page) {
                // A third-party CDN gets only the publisher's origin.
                val origin = selected.newBuilder().encodedPath("/").query(null).build().toString()
                request.header("Referer", if (selected.host == current.host&&(!transfer||current==initial))
                    selected.toString() else origin)
            }
            if (inProvider&&(!transfer||current.host==initial.host)&&SiteSession.bound(context,current.toString()))
                SiteSession.cookie(context, current.toString())?.let { request.header("Cookie", it) }
            val opened = try {
                binding.checkCurrent()
                if(current!=initial)binding.requireSameRoute(current.toString())
                if(!checkpoint())throw SyncCancelledException()
                val call=routedClient(pinnedNetwork,transfer||readOnlyCatalogue&&page)
                    .newCall(request.build())
                val lease=watch?.invoke{call.cancel()}
                try{
                    if(watch!=null&&!checkpoint())throw SyncCancelledException()
                    Observed(com.asterion.videoflow.PublicVideoConnection.guardedResource(call){binding.checkCurrent();if(!checkpoint())throw SyncCancelledException()},lease)
                }catch(failure:Throwable){
                    lease?.close()
                    throw failure
                }
            } catch (e: IOException) {
                throw AdapterException("Connection to ${current.host} failed (${e.javaClass.simpleName})", e)
            }
            val response=opened.response
            if (response.code in REDIRECTS) {
                val next = opened.read {
                    if(transfer)GalleryOriginalUrl.redirect(current.toString(),it.headers("Location"))
                    else AdaptiveProviderUrl.resolve(current.toString(), it.header("Location").orEmpty())
                } ?: throw AdapterException("Provider returned an invalid redirect")
                current = requireNotNull(AdaptiveProviderUrl.parse(next))
            } else if (response.code == 200 || (range||suffix!=null||v11Suffix!=null) && response.code == 206) return opened
            else {
                val code = response.code
                opened.close()
                val purpose = if (page) "provider page" else "media file"
                throw HttpStatusException(code, "HTTP $code for $purpose at ${current.host}")
            }
        }
        throw AdapterException("Provider redirect limit reached")
    }

    companion object {
        internal const val PROBE_BYTES = 192 * 1024
        private const val MAX_HTML = 2 * 1024 * 1024
        internal const val MAX_REQUESTS = 220
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)
        private val RANGE = Regex("""bytes 0-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)
        private val inspectionClient = OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).callTimeout(15, TimeUnit.SECONDS).build()

        // A 200 carrying Content-Range, an empty body or a short page
        // cannot prove there were no more cards, pages or originals. Inspect
        // the complete bounded buffer before handing any bytes to a parser.
        private fun boundedBody(response:Response,limit:Int):okhttp3.ResponseBody {
            val body=response.body?:throw AdapterException("Provider returned an empty page")
            if(response.code!=200||response.header("Content-Range")!=null||
                response.headers("Content-Length").size>1||
                response.headers("Content-Encoding").any{!identityEncoding(it)})
                throw AdapterException("Incomplete publisher page")
            val source=body.source()
            val extent=body.contentLength()
            if(extent>limit||source.request(limit.toLong()+1L))
                throw AdapterException("Provider page exceeded the inspection size limit")
            val received=source.buffer.size
            if(extent>=0L&&received!=extent||!DiscoveryPageBody.complete(
                    response.code,null,response.header("Content-Length"),null,received.toInt(),limit))
                throw AdapterException("Incomplete publisher page")
            return body
        }

        internal fun checkedDocument(response:Response,privateDirectory:File?=null,checkpoint:()->Boolean={true}):Document = checkedDocument(response,privateDirectory,checkpoint,null)

        private fun checkedDocument(response:Response,privateDirectory:File?,checkpoint:()->Boolean,
                                    oversized:((File,String?,String)->Nothing)?):Document {
            val type=response.header("Content-Type").orEmpty().lowercase()
            if(type.isNotEmpty()&&!type.contains("html"))
                throw AdapterException("Expected a complete HTML page at ${response.request.url.host}")
            val body=response.body?:throw AdapterException("Provider returned an empty page")
            if(response.code!=200||response.header("Content-Range")!=null||
                response.headers("Content-Length").size>1||response.headers("Content-Encoding").any{!identityEncoding(it)})
                throw AdapterException("Incomplete publisher page")
            val lengthHeader=response.header("Content-Length")
            val declared=lengthHeader?.trim()?.toLongOrNull()
            val extent=body.contentLength()
            if(lengthHeader!=null&&(declared==null||declared<=0L)||extent==0L||declared!=null&&extent>=0L&&declared!=extent)
                throw AdapterException("Incomplete publisher extent")
            // Acquire the exact response incrementally into private staging,
            // without a giant Okio body buffer, declared-size allocation,
            // or a fixed metadata page-size ceiling. A complete DOM still
            // needs actual working memory; admit conservatively from
            // observed bytes/tag density and current heap resources.
            val stage=File.createTempFile("publisher-page-",".html",privateDirectory)
            try{
                var received=0L;var tags=0L
                val buffer=ByteArray(64*1024)
                body.byteStream().use{input->stage.outputStream().buffered().use{out->
                    while(true){
                        if(!checkpoint()||Thread.currentThread().isInterrupted)throw SyncCancelledException()
                        val n=input.read(buffer);if(n<0)break;if(n==0)continue
                        received=Math.addExact(received,n.toLong())
                        if(extent>=0L&&received>extent||declared!=null&&received>declared)
                            throw AdapterException("Publisher extent changed")
                        for(i in 0 until n)if(buffer[i]==60.toByte())tags++
                        if(oversized==null)AdaptiveCatalogueResources.check(received,tags)
                        if(n.toLong()>stage.parentFile!!.usableSpace)throw AdapterException("Not enough temporary storage for publisher metadata")
                        out.write(buffer,0,n)
                    }
                }}
                if(received<=0L||extent>=0L&&received!=extent||declared!=null&&received!=declared||stage.length()!=received)
                    throw AdapterException("Incomplete publisher page")
                if(!checkpoint())throw SyncCancelledException()
                if(oversized!=null){
                    try{AdaptiveCatalogueResources.check(received,tags)}catch(e:AdapterException){
                        oversized(stage,body.contentType()?.charset()?.name(),response.request.url.toString())
                    }
                }
                return AdaptiveCatalogueResources.withAdmission(received,tags){
                    // Keep the header charset or allow BOM/meta detection.
                    // Parse only after the actual source reaches exact EOF.
                    Jsoup.parse(stage,body.contentType()?.charset()?.name(),response.request.url.toString())
                }.also{if(!checkpoint())throw SyncCancelledException()}
            }finally{stage.delete()}
        }

        internal fun identityEncoding(value: String?): Boolean =
            value.isNullOrBlank() || value.trim().equals("identity", true)

        internal fun validProbeRange(end: Long, total: Long, received: Long, declared: Long, requested: Long): Boolean =
            requested > 0 && total > 0 && received > 0 && received <= requested &&
                end == received - 1 && end < total &&
                received <= minOf(total, requested) && (declared < 0 || declared == received)

        fun verifyFile(file: File, media: MediaRef) {
            if (file.length() <= 0L || media.expectedOriginalBytes?.let { it != file.length() } == true)
                throw AdapterException("Original length changed or payload is empty")
            when (media.kind) {
                MediaKind.IMAGE -> {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(file.path, bounds)
                    if (bounds.outWidth != media.expectedOriginalWidth || bounds.outHeight != media.expectedOriginalHeight)
                        throw AdapterException("Image dimensions changed after provider verification")
                    val sample = Integer.highestOneBit((maxOf(bounds.outWidth, bounds.outHeight) / 512).coerceAtLeast(1))
                    try {
                        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, _, _ ->
                            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                            decoder.setTargetSampleSize(sample)
                            decoder.setOnPartialImageListener { false }
                        }.recycle()
                    } catch (e: IOException) {
                        throw AdapterException("Original image payload is incomplete or cannot be decoded", e)
                    }
                }
                MediaKind.VIDEO -> {
                    val mediaInfo = android.media.MediaMetadataRetriever()
                    try {
                        mediaInfo.setDataSource(file.path)
                        val duration = mediaInfo.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
                            ?.toLongOrNull() ?: 0
                        val width = mediaInfo.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                            ?.toIntOrNull() ?: 0
                        if (duration <= 0 || width <= 0) throw AdapterException("Original video has no playable video track")
                    } finally {
                        mediaInfo.release()
                    }
                }
                MediaKind.ARCHIVE -> AdaptiveArchiveIntegrity.verify(file)
                MediaKind.FILE -> {
                    val format=AdaptiveFileFormat.fromMime(media.mimeHint)
                        ?:throw AdapterException("Missing specialist file format")
                    if(media.expectedOriginalBytes!=null&&file.length()!=media.expectedOriginalBytes)
                        throw AdapterException("Specialist original length changed")
                    format.verifyFile(file)
                }
            }
        }
    }
}
