package com.asterion.nexus

import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.concurrent.Executor

/** Stream an actual provider original with bounded memory. The consumer gets
 * a reliable pipe, not a local copy. No SHA calculation is implicit for a
 * normal Library read. A verified snapshot can additionally require its SHA. */
internal object NexusSequentialSource {
    private val P=NexusCorpusProtocol
    internal class Extent(private val expected:Long){
        var count=0L
            private set
        init{P.require(expected>=-1,"SCHEMA","Invalid source extent")}
        fun add(bytes:Int){
            P.require(bytes>0&&count<=Long.MAX_VALUE-bytes,"INTEGRITY","Invalid original stream progress")
            count+=bytes.toLong()
            P.require(expected<0||count<=expected,"INTEGRITY","Original exceeded declared extent")
        }
        fun complete(){P.require(expected<0||count==expected,"INTEGRITY","Original stream truncated")}
    }
    private fun waitFor(fd:java.io.FileDescriptor,event:Int,check:()->Unit){
        val row=StructPollfd().apply{this.fd=fd;events=event.toShort()}
        while(true){
            check();row.revents=0
            val ready=try{Os.poll(arrayOf(row),100)}catch(e:ErrnoException){
                if(e.errno==OsConstants.EINTR)continue
                throw e
            }
            if(ready==0)continue
            val flags=row.revents.toInt()
            P.require(flags and (OsConstants.POLLERR or OsConstants.POLLNVAL)==0,
                "UNAVAILABLE","Original stream descriptor failed")
            P.require(flags and (event or OsConstants.POLLHUP)!=0,"UNAVAILABLE","Unexpected stream readiness")
            return
        }
    }

    // A consumer can abandon a stalled source before the next write.
    // POLLERR/HUP are reported even without requesting write readiness.
    private fun ensureConsumer(fd:java.io.FileDescriptor){
        val row=StructPollfd().apply{this.fd=fd;events=0}
        while(true){
            try{
                Os.poll(arrayOf(row),0)
                if(row.revents.toInt() and (OsConstants.POLLERR or OsConstants.POLLHUP or OsConstants.POLLNVAL)!=0)
                    throw InterruptedIOException("Original consumer disconnected")
                return
            }catch(e:ErrnoException){if(e.errno!=OsConstants.EINTR)throw e}
        }
    }

    /** Source ownership transfers only once the worker has been submitted.
     * Permit release is paired with all worker exits, including cancellation,
     * reader disconnect, short reads, and reliable-pipe errors. */
    fun open(executor:Executor,source:ParcelFileDescriptor,extent:Long,expectedSha:String?,
             signal:CancellationSignal?,live:()->Unit,revision:()->Unit,release:()->Unit):ParcelFileDescriptor=
        openVerified(executor,source,extent,expectedSha,null,signal,live,revision,release)

    fun openVerified(executor:Executor,source:ParcelFileDescriptor,extent:Long,expectedSha:String?,expectedMd5:String?,
             signal:CancellationSignal?,live:()->Unit,revision:()->Unit,release:()->Unit):ParcelFileDescriptor{
        val ends=ParcelFileDescriptor.createReliablePipe()
        val reader=ends[0];val writer=ends[1]
        try{
            // A stalled native decoder must not hold a worker forever after
            // revocation. Nonblocking writes plus bounded poll permit checks.
            val fd=writer.fileDescriptor
            val flags=Os.fcntlInt(fd,OsConstants.F_GETFL,0)
            Os.fcntlInt(fd,OsConstants.F_SETFL,flags or OsConstants.O_NONBLOCK)
            executor.execute{
                var failure:String?=null
                try{
                    val input=source.fileDescriptor
                    val mode=Os.fstat(input).st_mode
                    val pollInput=OsConstants.S_ISFIFO(mode)||OsConstants.S_ISSOCK(mode)
                    val progress=Extent(extent)
                    val digest=expectedSha?.let{MessageDigest.getInstance("SHA-256")}
                    val md5=expectedMd5?.let{MessageDigest.getInstance("MD5")}
                    val bytes=ByteArray(256*1024)
                    var lastRevision=0L
                    var checkedAt=0L
                    fun check(){
                        signal?.throwIfCanceled()
                        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Original read cancelled")
                        ensureConsumer(fd)
                        live()
                    }
                    fun current(force:Boolean=false){
                        check()
                        val now=android.os.SystemClock.elapsedRealtime()
                        if(force||now-checkedAt>=1000||progress.count-lastRevision>=2L*1024*1024){
                            revision();checkedAt=now;lastRevision=progress.count
                        }
                    }
                    current(true)
                    while(true){
                        current()
                        if(pollInput)waitFor(input,OsConstants.POLLIN){current()}
                        val n=try{Os.read(input,bytes,0,bytes.size)}catch(e:ErrnoException){
                            if(e.errno==OsConstants.EINTR||e.errno==OsConstants.EAGAIN)continue
                            throw e
                        }
                        if(n==0){source.checkError();break}
                        progress.add(n);digest?.update(bytes,0,n);md5?.update(bytes,0,n)
                        current()
                        var written=0
                        while(written<n){
                            waitFor(fd,OsConstants.POLLOUT){current()}
                            val k=try{Os.write(fd,bytes,written,n-written)}catch(e:ErrnoException){
                                if(e.errno==OsConstants.EINTR||e.errno==OsConstants.EAGAIN)continue
                                throw e
                            }
                            P.require(k>0&&k<=n-written,"UNAVAILABLE","Original stream made no write progress")
                            written+=k
                        }
                    }
                    current(true);progress.complete()
                    if(expectedSha!=null)P.require(P.hex(checkNotNull(digest).digest())==expectedSha,
                        "INTEGRITY","Original stream digest changed")
                    if(expectedMd5!=null)P.require(P.hex(checkNotNull(md5).digest())==expectedMd5,
                        "INTEGRITY","Original provider checksum changed")
                }catch(e:Exception){
                    failure=if(e is NexusCorpusProtocol.Denied)e.code
                        else if(signal?.isCanceled==true||e is InterruptedIOException)"CANCELLED" else "UNAVAILABLE"
                }finally{
                    try{if(failure==null)writer.close()else writer.closeWithError(failure)}catch(_:Exception){}
                    try{source.close()}catch(_:Exception){}
                    release()
                }
            }
            return reader
        }catch(e:Exception){
            try{reader.close()}catch(close:Exception){e.addSuppressed(close)}
            try{writer.close()}catch(close:Exception){e.addSuppressed(close)}
            throw e
        }
    }
}
