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

// V11 permits a bounded suffix response. It can also use publisher-declared
// exact SHA-256 AND total bytes when a server has no strong validator. This
// does not weaken any legacy Gallery resume receipt or authorize a partial
// file as an original. Only the verified full digest may release digest-pinned
// bytes; the effective URL and every returned byte interval remain fenced.
internal data class GalleryV11RangePin(
    val offset:Long,val total:Long,val etag:String?,val urlHash:String,val wholeSha256:String?
)
internal data class GalleryV11RangeWindow(val begin:Long,val endExclusive:Long,val total:Long)
internal object GalleryV11RangePolicy{
    private val digestPattern=Regex("^[a-fA-F0-9]{64}$")
    private val rangePattern=Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)",RegexOption.IGNORE_CASE)
    fun digest(value:String?)=value?.takeIf{digestPattern.matches(it)}?.lowercase(java.util.Locale.ROOT)
    fun valid(pin:GalleryV11RangePin):Boolean=
        pin.total>1L&&pin.offset in 0L until pin.total&&digest(pin.urlHash)!=null&&
            (pin.etag==null||GalleryRangePolicy.strong(pin.etag))&&
            (pin.wholeSha256==null||digest(pin.wholeSha256)==pin.wholeSha256)&&
            (pin.etag!=null||pin.wholeSha256!=null)
    fun atTarget(pin:GalleryV11RangePin?,address:String):GalleryV11RangePin?=pin?.takeIf{
        valid(it)&&it.offset>0L&&it.urlHash==GalleryRangePolicy.hash(address)&&
            '#' !in address&&AdaptiveProviderUrl.parse(address)!=null
    }
    /** Rebind only an already sealed prefix with the same independently
     * declared whole SHA and extent after the selected source has positively
     * resolved the new effective resource. An old entity tag alone is never
     * transferable to another URL; complete digest verification still gates
     * admission. Callers must verify the private prefix before using this. */
    fun rebindVerifiedExact(pin:GalleryV11RangePin,address:String,exactSha:String?,exactBytes:Long?,observedTag:String?):GalleryV11RangePin?{
        if(!valid(pin)||pin.offset<=0||digest(exactSha)!=pin.wholeSha256||pin.wholeSha256==null||exactBytes!=pin.total||
            '#' in address)return null
        val exact=AdaptiveProviderUrl.parse(address)?:return null
        return pin.copy(urlHash=GalleryRangePolicy.hash(exact.toString()),etag=observedTag?.takeIf(GalleryRangePolicy::strong))
    }
    fun newPin(response:GalleryMediaResponse,total:Long,exactSha:String?):GalleryV11RangePin?{
        val sha=digest(exactSha)
        val tag=response.entityTag?.takeIf(GalleryRangePolicy::strong)
        if(total<=1L||response.statusCode!=200||response.contentRange!=null||
            !GalleryRangePolicy.identityEncoding(response.contentEncoding)||
            (response.contentLength>=0&&response.contentLength!=total)||
            (sha==null&&(tag==null||response.contentLength!=total)))return null
        return GalleryV11RangePin(0L,total,tag,GalleryRangePolicy.hash(response.finalUrl),sha)
    }
    fun window(pin:GalleryV11RangePin,response:GalleryMediaResponse):GalleryV11RangeWindow?=
        window(pin,response.statusCode,response.entityTag,response.finalUrl,response.contentRange,
            response.contentLength,response.contentEncoding)
    internal fun window(pin:GalleryV11RangePin,status:Int,tag:String?,url:String,range:String?,length:Long,encoding:String?):GalleryV11RangeWindow?{
        if(status!=206||atTarget(pin,url)==null||pin.etag!=null&&tag!=pin.etag||
            !GalleryRangePolicy.identityEncoding(encoding))return null
        val fields=rangePattern.matchEntire(range.orEmpty())?:return null
        val (first,last,total)=fields.destructured
        val start=first.toLongOrNull()?:return null
        val end=last.toLongOrNull()?:return null
        val extent=total.toLongOrNull()?:return null
        if(start!=pin.offset||extent!=pin.total||end<start||end>=extent)return null
        val endExclusive=end+1
        if(length>=0L&&length!=endExclusive-start)return null
        return GalleryV11RangeWindow(start,endExclusive,extent)
    }
}
