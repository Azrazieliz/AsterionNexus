package com.asterion.nexus

import java.io.EOFException
import java.io.InputStream
import java.io.InterruptedIOException
import java.security.MessageDigest

/** Fresh, read-only exact verification for a selected registered original.
 * It never creates a second original, changes the registered digest, or
 * turns a provider metadata match into a byte verification. */
internal object NexusRegisteredOriginalVerifier {
    private val P=NexusCorpusProtocol
    fun verify(extent:Long,expectedSha:String,expectedMd5:String?,stop:()->Boolean,
               open:()->InputStream,live:()->Unit,boundary:()->Unit)=
        verifyStream(extent,expectedSha,expectedMd5,stop,open,live,boundary,false)

    /** No partial output leaves the verifier. On a confirmed short provider
     * stream, repeat from byte zero once on the same captured cloud revision.
     * A same-length SHA or MD5 mismatch is not a transport retry. */
    fun verifyCloud(extent:Long,expectedSha:String,expectedMd5:String,stop:()->Boolean,
                    open:(Boolean)->InputStream,live:()->Unit,boundary:()->Unit){
        NexusCloudReadback.retryFresh(true,stop,live){complete->
            verifyStream(extent,expectedSha,expectedMd5,stop,{open(complete)},live,boundary,true)
        }
    }

    private fun verifyStream(extent:Long,expectedSha:String,expectedMd5:String?,stop:()->Boolean,
                             open:()->InputStream,live:()->Unit,boundary:()->Unit,cloud:Boolean){
        P.require(extent>=0&&(!cloud||extent>0)&&P.sha.matches(expectedSha)&&
            (expectedMd5==null||expectedMd5.matches(Regex("^[0-9a-f]{32}$"))),
            "INTEGRITY","Registered byte proof is incomplete")
        fun active(){
            if(stop()||Thread.currentThread().isInterrupted)
                throw InterruptedIOException("Registered original verification stopped")
        }
        fun check(){active();live()}
        check();boundary();check()
        val sha=MessageDigest.getInstance("SHA-256")
        val md5=expectedMd5?.let{MessageDigest.getInstance("MD5")}
        val buffer=ByteArray(256*1024)
        var count=0L;var empty=0
        open().use{input->
            while(true){
                check()
                val n=try{input.read(buffer)}catch(e:EOFException){
                    active()
                    if(cloud&&count<extent)throw NexusCloudReadback.Incomplete(count,extent).also{it.initCause(e)}
                    throw e
                }
                active()
                if(n<0)break
                if(n==0){
                    P.require(++empty<=8,"UNAVAILABLE","Original stream made no progress")
                    continue
                }
                empty=0
                P.require(n<=extent-count,"INTEGRITY","Registered original exceeded declared extent")
                sha.update(buffer,0,n);md5?.update(buffer,0,n);count+=n
            }
        }
        check()
        if(cloud&&count<extent)throw NexusCloudReadback.Incomplete(count,extent)
        P.require(count==extent&&P.hex(sha.digest())==expectedSha,
            "INTEGRITY","Registered original extent or SHA-256 changed")
        if(expectedMd5!=null)P.require(P.hex(checkNotNull(md5).digest())==expectedMd5,
            "INTEGRITY","Registered original provider checksum changed")
        boundary();check()
    }
}
