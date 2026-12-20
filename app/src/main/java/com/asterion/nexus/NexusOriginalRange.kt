package com.asterion.nexus

/** Fill the requested extent even when a seekable provider returns a
 * successful short read. A zero read before the declared end is not EOF
 * success. The caller supplies live authorization and source checks. */
internal object NexusOriginalRange {
    private val P=NexusCorpusProtocol

    /** Descriptor-local byte window. The caller serializes its operations,
     * owns the exact previously pinned remote revision and checks the live
     * account and grant. This window grants no authority to open a source. */
    internal class SnapshotWindow(private val extent:Long,private val maximumBlock:Int) {
        init { require(extent>0L && maximumBlock>0) }
        private var cached:ByteArray?=null
        private var start=-1L
        private var retired=false

        fun clear() { cached=null;start=-1L }

        fun <T> guarded(check:()->T):T {
            P.require(!retired,"STALE","Reopen the original after its signed read boundary changed")
            try { return check() }
            catch(failure:Exception) {
                // A failed boundary invalidates all buffered bytes. A
                // transport outage may retry exact bytes; a proven change
                // of identity or authorization retires this descriptor.
                clear()
                if(failure is SecurityException || failure is NexusCorpusProtocol.Denied &&
                    failure.code in setOf("STALE","REVOKED","EXPIRED","PERMISSION"))retired=true
                throw failure
            }
        }

        fun read(offset:Long,size:Int,data:ByteArray,active:()->Unit,end:()->Unit,
                 fetch:(Long,Int)->ByteArray):Int=guarded {
            active()
            P.require(offset>=0&&size>=0&&size<=data.size,"SCHEMA","Invalid read range")
            if(size==0||offset>=extent)return@guarded 0
            val count=minOf(size.toLong(),extent-offset).toInt()
            var written=0
            while(written<count){
                val position=offset+written
                var block=cached
                if(block==null||position<start||position-start>=block.size){
                    val wanted=minOf(maximumBlock.toLong(),extent-position).toInt()
                    block=fetch(position,wanted)
                    P.require(block.size==wanted,"INTEGRITY","Original range incomplete")
                    start=position
                    cached=block
                }
                val at=(position-start).toInt()
                val part=minOf(count-written,block.size-at)
                System.arraycopy(block,at,data,written,part)
                written+=part
            }
            // The final physical bytes may be entirely inside a previously
            // fetched window. Confirm the same provider revision before
            // returning EOF-bound content, not just on a fresh GET.
            if(offset+written==extent)end()
            active()
            written
        }
    }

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
