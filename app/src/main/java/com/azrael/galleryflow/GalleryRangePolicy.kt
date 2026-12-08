package com.azrael.galleryflow

import java.security.MessageDigest

internal data class GalleryRangePin(val offset:Long,val total:Long,val etag:String,val urlHash:String)

/** A strong validator is scoped to the exact effective resource, not to an
 * arbitrary CDN or a same-sized file. No weak ETag or Last-Modified fallback. */
internal object GalleryRangePolicy{
    fun strong(value:String?)=value!=null&&value.length in 2..1024&&
        value.first()=='"'&&value.last()=='"'&&value.substring(1,value.length-1)
            .none{it=='"'||it.code<=32||it.code==127}
    fun identityEncoding(value:String?)=value.isNullOrBlank()||value.trim().equals("identity",true)
    fun hash(url:String)=MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
        .joinToString(""){"%02x".format(it)}
    fun newPin(response:GalleryMediaResponse,total:Long):GalleryRangePin?{
        val tag=response.entityTag
        if(total<=GalleryTransferJournal.CHUNK_BYTES||response.statusCode!=200||response.contentRange!=null||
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
