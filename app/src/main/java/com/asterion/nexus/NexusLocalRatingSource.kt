package com.asterion.nexus

import java.io.InputStream
import java.io.InterruptedIOException
import java.security.MessageDigest

/** The rating key is always the content SHA. A retained SAF revision is an
 * additional guard, never a substitute for that key. No read is performed
 * when merely opening the book or showing its metadata. */
internal object NexusLocalRatingSource {
    fun digest(opened:NexusDeviceRevision?, current:()->NexusDeviceRevision?, open:()->InputStream?):String {
        fun verifySelection(){
            if(opened!=null)check(opened==current()){
                "The open document changed or lost access. Reopen it before rating."
            }
        }
        verifySelection()
        val digest=MessageDigest.getInstance("SHA-256")
        val input=open()?:error("File cannot be read")
        input.use{
            val buf=ByteArray(131072)
            var total=0L
            var emptyReads=0
            while(true){
                if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Rating read cancelled")
                val n=it.read(buf)
                if(n<0)break
                if(n==0){
                    check(++emptyReads<=8){"Rating source stopped responding. Retry."}
                    continue
                }
                emptyReads=0
                if(opened!=null)check(n.toLong()<=opened.size()-total){"Selected document grew. Reopen it."}
                total+=n
                digest.update(buf,0,n)
            }
            check(total>0){"Empty original"}
            if(opened!=null)check(total==opened.size()){"Incomplete document. Reopen it."}
        }
        verifySelection()
        return digest.digest().joinToString(""){ "%02x".format(it.toInt() and 255) }
    }
}
