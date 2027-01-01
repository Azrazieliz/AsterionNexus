package com.asterion.videoflow

import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Guard the real Android-bound connection (including authenticated POST and
 * proxy transports) during blocked header/body IO. It cannot open its own
 * URL or switch networks. No application-wide process or cookie changes. */
internal class BoundHttpConnection(private val delegate:HttpURLConnection,private val route:()->Unit):HttpURLConnection(delegate.url){
    companion object{
        private val executor=ScheduledThreadPoolExecutor(2){task->Thread(task,"nexus-bound-http-route").apply{isDaemon=true}}
            .apply{removeOnCancelPolicy=true}
    }
    private val failure=AtomicReference<Exception?>()
    @Volatile private var watcher:java.util.concurrent.ScheduledFuture<*>?=null
    @Volatile private var lastChecked=Long.MIN_VALUE
    @Volatile private var closed=false
    private fun watch(){
        current()
        if(watcher!=null)return
        synchronized(this){
            current(true)
            if(watcher==null)watcher=executor.scheduleWithFixedDelay({
                try{current(true)}catch(_:Exception){/* current invalidates exact connection */}
            },1,1,TimeUnit.SECONDS)
        }
    }
    @Synchronized private fun stopWatch(){watcher?.cancel(false);watcher=null}
    private fun current(force:Boolean=false){
        failure.get()?.let{throw it}
        if(closed)throw java.io.IOException("Bound original connection closed")
        val now=System.nanoTime()
        if(!force&&lastChecked!=Long.MIN_VALUE&&now-lastChecked in 0L..250_000_000L)return
        try{route();lastChecked=now}catch(e:Exception){
            if(failure.compareAndSet(null,e)){
                stopWatch();runCatching{delegate.disconnect()}
            }
            throw failure.get()?:e
        }
    }
    private inline fun <T> io(action:()->T):T{
        watch()
        return try{action().also{current()}}catch(problem:Throwable){throw failure.get()?:problem}
    }
    override fun connect(){io{delegate.connect()}}
    override fun disconnect(){closed=true;stopWatch();delegate.disconnect()}
    override fun usingProxy()=delegate.usingProxy()
    override fun getURL():URL=delegate.url
    override fun getResponseCode():Int=io{delegate.responseCode}
    override fun getResponseMessage():String?=io{delegate.responseMessage}
    override fun getHeaderField(name:String?):String?=io{delegate.getHeaderField(name)}
    override fun getHeaderField(n:Int):String?=io{delegate.getHeaderField(n)}
    override fun getHeaderFieldKey(n:Int):String?=io{delegate.getHeaderFieldKey(n)}
    override fun getHeaderFields():Map<String?,List<String>> = io{delegate.headerFields}
    override fun getHeaderFieldInt(name:String?,default:Int):Int=io{delegate.getHeaderFieldInt(name,default)}
    override fun getHeaderFieldLong(name:String?,default:Long):Long=io{delegate.getHeaderFieldLong(name,default)}
    override fun getHeaderFieldDate(name:String?,default:Long):Long=io{delegate.getHeaderFieldDate(name,default)}
    override fun getContentType():String?=io{delegate.contentType}
    override fun getContentEncoding():String?=io{delegate.contentEncoding}
    override fun getContentLength():Int=io{delegate.contentLength}
    override fun getContentLengthLong():Long=io{delegate.contentLengthLong}
    override fun getDate():Long=io{delegate.date}
    override fun getLastModified():Long=io{delegate.lastModified}
    override fun getExpiration():Long=io{delegate.expiration}
    private fun guarded(input:InputStream):InputStream=object:FilterInputStream(input){
        override fun read():Int=io{`in`.read()}.also{if(it<0)stopWatch()}
        override fun read(bytes:ByteArray,off:Int,len:Int):Int=io{`in`.read(bytes,off,len)}.also{if(it<0)stopWatch()}
        override fun skip(n:Long):Long=io{`in`.skip(n)}
        override fun close(){try{super.close()}finally{stopWatch()}}
    }
    override fun getInputStream():InputStream=guarded(io{delegate.inputStream})
    override fun getErrorStream():InputStream?=io{delegate.errorStream}?.let(::guarded)
    override fun getOutputStream():OutputStream=object:FilterOutputStream(io{delegate.outputStream}){
        override fun write(value:Int){io{out.write(value)}}
        override fun write(bytes:ByteArray,off:Int,len:Int){io{out.write(bytes,off,len)}}
        override fun flush(){io{out.flush()}}
    }
    override fun setRequestMethod(method:String){delegate.requestMethod=method}
    override fun getRequestMethod():String=delegate.requestMethod
    override fun setRequestProperty(key:String,value:String?){delegate.setRequestProperty(key,value)}
    override fun addRequestProperty(key:String,value:String?){delegate.addRequestProperty(key,value)}
    override fun getRequestProperty(key:String?):String?=delegate.getRequestProperty(key)
    override fun getRequestProperties():Map<String,List<String>> = delegate.requestProperties
    override fun setInstanceFollowRedirects(follow:Boolean){delegate.instanceFollowRedirects=follow}
    override fun getInstanceFollowRedirects()=delegate.instanceFollowRedirects
    override fun setConnectTimeout(timeout:Int){delegate.connectTimeout=timeout}
    override fun getConnectTimeout()=delegate.connectTimeout
    override fun setReadTimeout(timeout:Int){delegate.readTimeout=timeout}
    override fun getReadTimeout()=delegate.readTimeout
    override fun setDoInput(value:Boolean){delegate.doInput=value}
    override fun getDoInput()=delegate.doInput
    override fun setDoOutput(value:Boolean){delegate.doOutput=value}
    override fun getDoOutput()=delegate.doOutput
    override fun setUseCaches(value:Boolean){delegate.useCaches=value}
    override fun getUseCaches()=delegate.useCaches
    override fun setIfModifiedSince(value:Long){delegate.ifModifiedSince=value}
    override fun getIfModifiedSince()=delegate.ifModifiedSince
    override fun setAllowUserInteraction(value:Boolean){delegate.allowUserInteraction=value}
    override fun getAllowUserInteraction()=delegate.allowUserInteraction
    override fun setFixedLengthStreamingMode(length:Int){delegate.setFixedLengthStreamingMode(length)}
    override fun setFixedLengthStreamingMode(length:Long){delegate.setFixedLengthStreamingMode(length)}
    override fun setChunkedStreamingMode(length:Int){delegate.setChunkedStreamingMode(length)}
    override fun getPermission()=delegate.permission
}
