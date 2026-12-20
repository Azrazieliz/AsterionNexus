package com.azrael.galleryflow

/**
 * A verified transport receipt is local evidence, not publication. Only
 * the miss branch may open a publisher or verify a live cloud folder.
 * A validation or cancellation exception is not a cache miss.
 */
internal object GalleryReceiptRecovery {
    inline fun <T : Any> resume(recover: () -> T?, beforeFetch: () -> Unit, fetch: () -> T): T {
        val retained = recover()
        if (retained != null) return retained
        beforeFetch()
        return fetch()
    }

    /** A retained receipt may be verified by cloud even when the stale
     * staging inode still exists. Do not select the read route by existence. */
    inline fun <T> openRetainedArchive(local:java.io.File?,hasReservation:Boolean,
                                      openLocal:(java.io.File)->T,openCloud:()->T):T{
        if(local!=null)return openLocal(local)
        if(!hasReservation)throw java.io.IOException("No exact retained Gallery archive is available")
        return openCloud()
    }

    internal data class IllustratedArchive(val selection:String,val binding:String?,
                                           val pages:Int,val bytes:Long,val sha256:String)

    /** Reopen only the exact composed edition. A missing, changed or old
     * unbound proof for validator-pinned pages is not a completed archive. */
    internal fun reopenIllustrated(receipt:IllustratedArchive?,selection:String,binding:String,
                                   pages:Int,allowLegacy:Boolean,actualBytes:Long?,sha:()->String):String? {
        if(receipt==null||receipt.selection!=selection||receipt.pages!=pages||
            (receipt.binding!=binding&&!(receipt.binding==null&&allowLegacy))||
            actualBytes==null||actualBytes<=0L||receipt.bytes!=actualBytes||
            !receipt.sha256.matches(Regex("[0-9a-f]{64}")))return null
        return sha().takeIf{it==receipt.sha256}
    }

    /** The fully verified archive may still be under its staging name
     * after interruption. Never adopt an unbound legacy pending file. */
    internal fun reopenIllustratedStage(receipt:IllustratedArchive?,selection:String,binding:String,
            pages:Int,allowLegacy:Boolean,archive:java.io.File,pending:java.io.File,
            sha:(java.io.File)->String,promote:()->Unit):String?{
        fun length(file:java.io.File):Long?=try{
            java.nio.file.Files.readAttributes(file.toPath(),java.nio.file.attribute.BasicFileAttributes::class.java,
                java.nio.file.LinkOption.NOFOLLOW_LINKS).takeIf{it.isRegularFile}?.size()
        }catch(_:java.nio.file.NoSuchFileException){null}
        reopenIllustrated(receipt,selection,binding,pages,allowLegacy,length(archive),{sha(archive)})?.let{return it}
        val exact=reopenIllustrated(receipt,selection,binding,pages,false,length(pending),{sha(pending)})?:return null
        promote()
        return exact
    }
}
