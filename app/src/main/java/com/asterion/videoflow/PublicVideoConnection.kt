package com.asterion.videoflow

import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.util.concurrent.TimeUnit

/** Minimal adapter for the existing verified-byte reader. This client has
 * no process-wide URLConnection cookie jar, authenticator, ambient proxy,
 * automatic redirect, or fallback route. */
internal class PublicVideoConnection(private val client:OkHttpClient,url:URL,
    private val routeCheck:(()->Unit)?=null):HttpURLConnection(url){
    private val request=Request.Builder().url(url)
    private var call:Call?=null
    private var response:Response?=null
    private var closed=false
    private var lastRouteCheck=Long.MIN_VALUE

    companion object{
        private val headers=setOf("accept","accept-encoding","user-agent","range","if-range")
        internal fun maySetHeader(name:String)=name.lowercase(java.util.Locale.ROOT) in headers
        internal fun samePublicOrigin(original:String,selected:String):Boolean{
            val left=runCatching{URI(original)}.getOrNull()?:return false
            val right=runCatching{URI(selected)}.getOrNull()?:return false
            return NetworkRoute.exactMetadataOrigin(left,right)&&
                com.azrael.galleryflow.AdaptiveProviderUrl.parse(selected)?.toString()==selected
        }
        internal fun builder()=OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES).authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
            .proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).connectTimeout(15,TimeUnit.SECONDS).readTimeout(30,TimeUnit.SECONDS)
        fun onNetwork(network:android.net.Network)=builder().socketFactory(network.socketFactory)
            .dns(object:Dns{
                override fun lookup(hostname:String):List<java.net.InetAddress>{
                    val addresses=network.getAllByName(hostname).toList()
                    if(addresses.isEmpty()||addresses.any{!com.azrael.galleryflow.AdaptiveProviderUrl.isPublicAddress(it)})
                        throw java.net.UnknownHostException("Selected public video resolved outside public addresses")
                    return addresses
                }
            }).build()
    }

    override fun setRequestProperty(key:String,value:String){
        synchronized(this){
            check(call==null&&!closed&&maySetHeader(key)){"Unexpected public video request header"}
            request.header(key,value)
        }
    }

    private fun checkRoute(force:Boolean=false){
        if(routeCheck==null)return
        val now=android.os.SystemClock.elapsedRealtime()
        if(!force&&lastRouteCheck!=Long.MIN_VALUE&&now-lastRouteCheck<1000L)return
        try{
            routeCheck.invoke()
            lastRouteCheck=now
        }catch(failure:Throwable){
            disconnect()
            throw failure
        }
    }

    private fun readResponse():Response{
        checkRoute()
        val pending=synchronized(this){
            if(closed)throw IOException("Public video request closed")
            response?.let{return it}
            check(call==null){"Public video request already executing"}
            client.newCall(request.build()).also{call=it}
        }
        checkRoute(true)
        val opened=pending.execute()
        try{checkRoute(true)}catch(failure:Throwable){opened.close();throw failure}
        return synchronized(this){
            if(closed){opened.close();throw IOException("Public video request closed")}
            opened.also{response=it}
        }
    }

    override fun connect(){readResponse()}
    override fun getResponseCode():Int=readResponse().code
    override fun getHeaderField(name:String?):String?=name?.let{readResponse().header(it)}
    override fun getContentType():String?=getHeaderField("Content-Type")
    override fun getContentEncoding():String?=getHeaderField("Content-Encoding")
    override fun getContentLengthLong():Long=getHeaderField("Content-Length")?.toLongOrNull()?:-1L
    override fun getInputStream():InputStream{
        val stream=checkNotNull(readResponse().body).byteStream()
        if(routeCheck==null)return stream
        return object:java.io.FilterInputStream(stream){
            override fun read():Int{
                checkRoute()
                return super.read().also{checkRoute()}
            }
            override fun read(bytes:ByteArray,offset:Int,length:Int):Int{
                checkRoute()
                return super.read(bytes,offset,length).also{checkRoute()}
            }
            override fun skip(count:Long):Long{
                checkRoute()
                return super.skip(count).also{checkRoute()}
            }
        }
    }
    override fun usingProxy()=false
    override fun disconnect(){
        synchronized(this){
            closed=true
            call?.cancel()
            response?.close()
        }
    }
}
