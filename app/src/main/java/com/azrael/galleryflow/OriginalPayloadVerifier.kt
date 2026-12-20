package com.azrael.galleryflow

/**
 * The publisher may return an HTTP 200 for a login/verification page or a
 * failed CDN proxy. Never count that response as a saved original image,
 * video or archive merely because the URL has a file suffix or the server
 * advertises a content type.
 *
 * This is a lightweight transport signature gate, not a complete decoder.
 * The stored byte count and downstream reader remain separately checked.
 */
internal object OriginalPayloadVerifier {
    internal const val PREFIX_BYTES=512
    private fun byte(data:ByteArray,i:Int):Int = data[i].toInt() and 0xff
    private fun ascii(data:ByteArray,offset:Int,length:Int):String =
        String(data,offset,length,Charsets.US_ASCII)
    private fun starts(data:ByteArray,n:Int,vararg expected:Int):Boolean =
        n>=expected.size && expected.indices.all{byte(data,it)==expected[it]}

    /** ISO BMFF brands are aligned 4-byte values inside the first ftyp box.
     * A later compatible brand is allowed; matching ASCII in a neighbor
     * brand, a later box, or beyond the actual transfer extent is not. */
    internal fun avif(data:ByteArray,available:Int,total:Long):Boolean{
        val n=minOf(available,data.size,PREFIX_BYTES)
        if(n<16||ascii(data,4,4)!="ftyp")return false
        val extent=(0..3).fold(0L){size,i->(size shl 8) or byte(data,i).toLong()}
        if(extent<16L||extent>total||(extent-16L)%4L!=0L)return false
        fun brand(offset:Int):Boolean{val value=ascii(data,offset,4);return value=="avif"||value=="avis"}
        if(brand(8))return true
        val end=minOf(extent,n.toLong()).toInt()
        return (16..(end-4) step 4).any(::brand)
    }

    /** ftyp alone describes a container, not whether it is an image or
     * playable multimedia. Keep known AVIF out of the provisional MP4 path. */
    internal fun bmffSignature(data:ByteArray,available:Int,total:Long):String?{
        val n=minOf(data.size,available)
        if(n<12||ascii(data,4,4)!="ftyp")return null
        if(avif(data,n,total))return "avif"
        return if(ascii(data,8,4) in setOf("avif","avis"))null else "mp4"
    }

    private fun signature(data:ByteArray,n:Int,total:Long):String? {
        if(starts(data,n,0xff,0xd8,0xff))return "jpeg"
        if(starts(data,n,0x89,0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a))return "png"
        if(n>=6 && ascii(data,0,6) in setOf("GIF87a","GIF89a"))return "gif"
        if(n>=12 && ascii(data,0,4)=="RIFF" &&
            ascii(data,8,4)=="WEBP")return "webp"
        if(n>=12 && ascii(data,4,4)=="ftyp")return bmffSignature(data,n,total)
        if(starts(data,n,0x1a,0x45,0xdf,0xa3))return "webm"
        if(n>=4 && ascii(data,0,3)=="FLV")return "flv"
        if(starts(data,n,0x50,0x4b,0x03,0x04) ||
            starts(data,n,0x50,0x4b,0x05,0x06))return "zip"
        if(starts(data,n,0x52,0x61,0x72,0x21,0x1a,0x07))return "rar"
        if(starts(data,n,0x37,0x7a,0xbc,0xaf,0x27,0x1c))return "7z"
        return null
    }

    internal fun detectedMime(data:ByteArray,total:Long=Long.MAX_VALUE):String?=when(signature(data,data.size,total)){
        "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "avif" -> "image/avif"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "flv" -> "video/x-flv"
        "zip" -> "application/zip"
        "rar" -> "application/x-rar-compressed"
        "7z" -> "application/x-7z-compressed"
        else -> null
    }

    internal fun verifyArchiveMember(kind:MediaKind,bytes:Long,declared:Long,
                                     first:ByteArray,firstSize:Int){
        if(declared>=0L && bytes!=declared)
            throw AdapterException("Incomplete archive member: $bytes of $declared bytes")
        verify(kind,bytes,first,firstSize)
    }

    internal fun verify(kind:MediaKind,bytes:Long,first:ByteArray,firstSize:Int){
        if(bytes<=0 || firstSize<=0)throw AdapterException("Empty original response")
        val n=firstSize.coerceIn(0,first.size)
        // Always reject HTML regardless of a forged image/video MIME header.
        val prefix=ascii(first,0,minOf(n,32)).trimStart()
            .lowercase(java.util.Locale.ROOT)
        if(prefix.startsWith("<!doctype") || prefix.startsWith("<html") ||
            prefix.startsWith("<?xml") || prefix.startsWith("{\"error\"") ||
            prefix.startsWith("{\"message\""))
            throw AdapterException("Original URL returned a webpage or error payload")
        val detected=signature(first,n,bytes)
        val allowed=when(kind){
            MediaKind.IMAGE->setOf("jpeg","png","gif","webp","avif")
            MediaKind.VIDEO->setOf("mp4","webm","flv")
            MediaKind.ARCHIVE->setOf("zip","rar","7z")
            MediaKind.FILE->throw AdapterException("Specialist originals require their typed format verifier")
        }
        if(detected !in allowed)
            throw AdapterException("Original payload signature is not valid "+
                kind.name.lowercase(java.util.Locale.ROOT)+" data")
    }
}
