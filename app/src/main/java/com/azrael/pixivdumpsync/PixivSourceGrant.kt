package com.azrael.pixivdumpsync

/** Recorded from the actual discovery/request lane, never inferred for legacy work. */
internal enum class PixivSourceOrigin { DIRECT, LIVE, SELECTED_LIVE, FOLLOWING, BACKFILL, SELECTED_BACKFILL }
internal data class PixivSourceGrant(val creator:String,val origin:PixivSourceOrigin,
                                    val pixivAccount:String,val automatic:Boolean)
internal object PixivSourcePolicy {
    fun allows(origin:PixivSourceOrigin,accountAuthorized:Boolean,automatic:Boolean,autoEnabled:Boolean,
               artistPresent:Boolean,selected:Boolean,live:Boolean,removed:Boolean,feed:Boolean):Boolean{
        if(!accountAuthorized||automatic&&!autoEnabled)return false
        return when(origin){
            PixivSourceOrigin.DIRECT->!automatic
            PixivSourceOrigin.LIVE->artistPresent&&live&&!removed
            PixivSourceOrigin.SELECTED_LIVE->artistPresent&&selected&&live&&!removed
            PixivSourceOrigin.FOLLOWING->feed&&!removed&&(!artistPresent||live)
            PixivSourceOrigin.BACKFILL->artistPresent&&!removed
            PixivSourceOrigin.SELECTED_BACKFILL->artistPresent&&selected&&!removed
        }
    }
}
