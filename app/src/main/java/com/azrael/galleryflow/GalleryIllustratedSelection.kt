package com.azrael.galleryflow

import java.security.MessageDigest

/** A selected comic is one ordered, derived publication, not unrelated
 * image downloads or a guessed publisher ZIP. Existing image IDs remain
 * unchanged; only the composite publication has a new identity. */
internal object GalleryIllustratedSelection {
    fun compose(gallery:GalleryMeta,pages:List<MediaRef>):MediaRef {
        require(gallery.source==SourceId.ADAPTIVE&&pages.isNotEmpty())
        require(pages.all{it.source==gallery.source&&it.galleryStableId==gallery.stableId&&
            it.kind==MediaKind.IMAGE&&it.illustratedPages.isEmpty()&&it.publicationArea=="COMICS"})
        require(pages.map{it.stableId}.distinct().size==pages.size){"Repeated page identity"}
        val digest=MessageDigest.getInstance("SHA-256")
        fun field(value:String){
            val bytes=value.toByteArray(Charsets.UTF_8)
            digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
            digest.update(bytes)
        }
        field("illustrated-zip-v1")
        field(gallery.stableId)
        field(gallery.canonicalUrl)
        pages.forEach{page->
            field(page.stableId);field(page.normalizedUrl)
            field(page.mimeHint.orEmpty());field(page.expectedOriginalWidth?.toString().orEmpty())
            field(page.expectedOriginalHeight?.toString().orEmpty())
            field(page.expectedOriginalBytes?.toString().orEmpty())
        }
        val revision=digest.digest().joinToString(""){"%02x".format(it)}
        return MediaRef(gallery.source,"illustrated-"+revision,gallery.stableId,0,
            gallery.canonicalUrl,"illustrated:"+gallery.canonicalUrl+"#"+revision,
            gallery.canonicalUrl,"application/vnd.comicbook+zip",MediaKind.FILE,
            provider=pages.first().provider,publicationArea="COMICS",illustratedPages=pages.toList())
    }
}
