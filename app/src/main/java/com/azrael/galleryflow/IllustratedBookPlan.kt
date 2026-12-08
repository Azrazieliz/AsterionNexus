package com.azrael.galleryflow

import java.security.MessageDigest

/** Only a complete, verified adaptive comic page selection becomes a single
 * archive job. No page is published as a standalone comic download. */
internal object IllustratedBookPlan {
    fun pack(meta:GalleryMeta,items:List<MediaRef>):List<MediaRef>{
        if(items.none{it.source==SourceId.ADAPTIVE&&it.publicationArea=="COMICS"&&it.kind==MediaKind.IMAGE})
            return items
        require(items.isNotEmpty()&&items.all{it.source==SourceId.ADAPTIVE&&it.publicationArea=="COMICS"&&it.kind==MediaKind.IMAGE&&
            it.galleryStableId==meta.stableId}){"Mixed or incomplete illustrated selection"}
        val ordered=items.sortedBy{it.index}
        require(ordered.map{it.index}==ordered.indices.toList()&&ordered.map{it.stableId}.distinct().size==ordered.size){
            "Illustrated page order or identity is incomplete"
        }
        val manifest=buildString{
            append("illustrated-zip-v1:");append(meta.stableId)
            for(page in ordered){
                append('|');append(page.stableId);append(':');append(page.expectedOriginalBytes?:-1)
                append(':');append(page.expectedOriginalWidth?:-1);append(':');append(page.expectedOriginalHeight?:-1)
            }
        }
        val hash=MessageDigest.getInstance("SHA-256").digest(manifest.toByteArray(Charsets.UTF_8))
            .joinToString(""){"%02x".format(it)}
        return listOf(MediaRef(meta.source,"illustrated-"+hash,meta.stableId,0,meta.canonicalUrl,
            "illustrated-archive:"+hash,meta.canonicalUrl,"application/vnd.comicbook+zip",MediaKind.FILE,
            provider=ordered.first().provider,publicationArea="COMICS",illustratedPages=ordered))
    }
}
