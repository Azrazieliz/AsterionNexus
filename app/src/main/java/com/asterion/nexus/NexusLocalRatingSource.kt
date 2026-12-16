package com.asterion.nexus

import java.io.InputStream
import java.io.InterruptedIOException
import java.security.MessageDigest

/** The rating key is always the content SHA. A retained SAF revision is an
 * additional guard, never a substitute for that key. No read is performed
 * when merely opening the book or showing its metadata. */
internal object NexusLocalRatingSource {
    /** A gallery row identifies the pixels the owner chose to rate. Never
     * replace that row with the current same-name document at Rate time. */
    fun bind(opened:NexusDeviceRevision?, current:NexusDeviceRevision?, listedBytes:Long?,
             listedModified:Long?):NexusDeviceRevision? {
        if(opened!=null)requireCurrent(opened,current)
        val matches=if(current==null)listedBytes==null||listedModified==null else
            (listedBytes==null||current.size()==listedBytes)&&
                (listedModified==null||current.modified()==listedModified)
        check(matches){
            "The selected picture changed or lost access. Reopen it before rating."
        }
        return opened?:current
    }

    fun requireCurrent(expected:NexusDeviceRevision, current:NexusDeviceRevision?){
        check(expected==current){"The open document changed or lost access. Reopen it before rating."}
    }

    fun digest(opened:NexusDeviceRevision?, current:()->NexusDeviceRevision?,
               active:()->Boolean={true},open:()->InputStream?):String {
        fun checkActive(){
            if(!active()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Rating read cancelled")
        }
        fun verifySelection(){
            checkActive()
            if(opened!=null)requireCurrent(opened,current())
            checkActive()
        }
        verifySelection()
        val digest=MessageDigest.getInstance("SHA-256")
        val input=open()?:error("File cannot be read")
        input.use{
            val buf=ByteArray(131072)
            var total=0L
            var emptyReads=0
            while(true){
                checkActive()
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
