package com.azrael.galleryflow

import java.security.MessageDigest

internal data class GalleryRangePin(val offset:Long,val total:Long,val etag:String,val urlHash:String)

/** A strong validator is scoped to the exact effective resource, not to an
 * arbitrary CDN or a same-sized file. No weak ETag or Last-Modified fallback. */
internal object GalleryRangePolicy{
    private const val ORIGINAL_RESERVE=512L*1024*1024

    /** Only an already rehashed private prefix of the file about to be
     * truncated can be reclaimed. An actual append needs just its suffix. */
    fun requireSpace(usable:Long,needed:Long,reclaimable:Long=0L){
        if(usable<=0L||needed<=0L||reclaimable<0L)
            throw java.io.IOException("Insufficient temporary original storage")
        val projected=usable+minOf(reclaimable,Long.MAX_VALUE-usable)
        val free=minOf(projected-ORIGINAL_RESERVE,
            com.asterion.nexus.NexusPhoneBudget.spendableFrom(projected))
        if(needed>free)throw java.io.IOException("Insufficient temporary original storage")
    }

    /** HTTP 200 after a saved Range is a replacement, never an append.
     * Reject empty, truncated and unrecognised responses before discarding
     * the previous receipt. Replay the bounded observation into the same
     * transfer; the complete file still needs the ordinary verifier. */
    fun replacementPrefix(input:java.io.BufferedInputStream,total:Long,kind:MediaKind,
                          format:AdaptiveFileFormat?,active:()->Unit):Int{
        val window=AdaptiveProviderTransport.PROBE_BYTES
        val target=if(total in 1L until window.toLong())total.toInt()+1 else window
        val bytes=ByteArray(target)
        input.mark(target+1)
        var count=0
        while(count<target){
            active()
            val n=input.read(bytes,count,target-count)
            if(n<0)break
            if(n==0)throw java.io.IOException("Original did not advance")
            count+=n
        }
        if(count==0||total>=0L&&count.toLong()!=minOf(total,window.toLong()))
            throw java.io.IOException("Incomplete or changed original extent")
        if(kind==MediaKind.FILE){
            if(count<32||format==null||!format.matchesPrefix(if(count==target)bytes else bytes.copyOf(count)))
                throw AdapterException("Original does not match the selected format")
        }else OriginalPayloadVerifier.verify(kind,total.takeIf{it>0}?:count.toLong(),bytes,
            minOf(OriginalPayloadVerifier.PREFIX_BYTES,count))
        input.reset()
        active()
        return count
    }

    fun strong(value:String?)=value!=null&&value.length in 2..1024&&
        value.first()=='"'&&value.last()=='"'&&value.substring(1,value.length-1)
            .none{it=='"'||it.code<=32||it.code==127}
    fun identityEncoding(value:String?)=value.isNullOrBlank()||value.trim().equals("identity",true)
    fun hash(url:String)=MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
        .joinToString(""){"%02x".format(it)}
    /** Check before sending either header, not just after the response.
     * A publisher landing page and another URL on the same CDN are not the
     * effective resource that issued this validator. */
    fun atTarget(pin:GalleryRangePin?,address:String):GalleryRangePin?=pin?.takeIf{
        it.offset>0L&&it.offset<it.total&&strong(it.etag)&&it.urlHash==hash(address)&&
            '#' !in address&&AdaptiveProviderUrl.parse(address)!=null
    }
    fun newPin(response:GalleryMediaResponse,total:Long):GalleryRangePin?{
        val tag=response.entityTag
        if(total<=1L||response.statusCode!=200||response.contentRange!=null||
            response.contentLength!=total||!strong(tag)||!identityEncoding(response.contentEncoding))return null
        return GalleryRangePin(0,total,checkNotNull(tag),hash(response.finalUrl))
    }
    fun matches(pin:GalleryRangePin,response:GalleryMediaResponse):Boolean=
        matches(pin,response.statusCode,response.entityTag,response.finalUrl,response.contentRange,
            response.contentLength,response.contentEncoding)
    internal fun matches(pin:GalleryRangePin,status:Int,tag:String?,url:String,range:String?,length:Long,encoding:String?):Boolean{
        if(status!=206||pin.offset<=0||pin.offset>=pin.total||!strong(pin.etag)||tag!=pin.etag||
            hash(url)!=pin.urlHash||!identityEncoding(encoding))return false
        val fields=Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)",RegexOption.IGNORE_CASE)
            .matchEntire(range.orEmpty())?:return false
        val (first,last,total)=fields.destructured
        return first.toLongOrNull()==pin.offset&&last.toLongOrNull()==pin.total-1&&
            total.toLongOrNull()==pin.total&&(length<0||length==pin.total-pin.offset)
    }
}
