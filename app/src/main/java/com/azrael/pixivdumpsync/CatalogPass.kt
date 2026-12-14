package com.azrael.pixivdumpsync

/**
 * Checking for new items is not a grant to walk older pages. Conversely,
 * an explicit catalogue pass does not enroll a live watch. The first page
 * need only be read once if the two operations legitimately coincide.
 */
internal data class CatalogPass(val head:Boolean,val history:Boolean) {
    companion object {
        fun plan(manual:Boolean,previewOnly:Boolean,sync:Boolean,backfill:Boolean,
                 complete:Boolean,cursor:String?):CatalogPass{
            if(previewOnly)return CatalogPass(head=true,history=false)
            val history=!complete && (manual||backfill)
            val head=if(manual)complete else sync && (!history||cursor!=null)
            return CatalogPass(head,history)
        }
    }
}
