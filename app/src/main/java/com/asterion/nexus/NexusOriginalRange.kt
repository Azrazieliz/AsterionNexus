package com.asterion.nexus

/** Fill the requested extent even when a seekable provider returns a
 * successful short read. A zero read before the declared end is not EOF
 * success. The caller supplies live authorization and source checks. */
internal object NexusOriginalRange {
    private val P=NexusCorpusProtocol
    fun readFully(offset:Long,count:Int,size:Int,check:()->Unit,read:(Int,Int,Long)->Int):Int{
        P.require(offset>=0&&count>=0&&count<=size&&offset<=Long.MAX_VALUE-count.toLong(),
            "SCHEMA","Invalid original range")
        var done=0
        while(done<count){
            check()
            val n=read(done,count-done,offset+done)
            P.require(n>0&&n<=count-done,"INTEGRITY","Original range incomplete")
            done+=n
        }
        check()
        return done
    }
}
