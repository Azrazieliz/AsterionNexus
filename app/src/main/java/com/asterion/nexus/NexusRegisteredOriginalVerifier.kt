package com.asterion.nexus

import java.io.InputStream
import java.io.InterruptedIOException
import java.security.MessageDigest

/** Fresh, read-only exact verification for a selected registered original.
 * It never creates a second original, changes the registered digest, or
 * turns a provider metadata match into a byte verification. */
internal object NexusRegisteredOriginalVerifier {
    private val P=NexusCorpusProtocol
    fun verify(extent:Long,expectedSha:String,expectedMd5:String?,stop:()->Boolean,
               open:()->InputStream,live:()->Unit,boundary:()->Unit){
        P.require(extent>=0&&P.sha.matches(expectedSha)&&
            (expectedMd5==null||expectedMd5.matches(Regex("^[0-9a-f]{32}$"))),
            "INTEGRITY","Registered byte proof is incomplete")
        fun check(){
            if(stop()||Thread.currentThread().isInterrupted)
                throw InterruptedIOException("Registered original verification stopped")
            live()
        }
        check();boundary();check()
        val sha=MessageDigest.getInstance("SHA-256")
        val md5=expectedMd5?.let{MessageDigest.getInstance("MD5")}
        val buffer=ByteArray(256*1024)
        var count=0L;var empty=0
        open().use{input->
            while(true){
                check()
                val n=input.read(buffer)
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
        P.require(count==extent&&P.hex(sha.digest())==expectedSha,
            "INTEGRITY","Registered original extent or SHA-256 changed")
        if(expectedMd5!=null)P.require(P.hex(checkNotNull(md5).digest())==expectedMd5,
            "INTEGRITY","Registered original provider checksum changed")
        boundary();check()
    }
}
