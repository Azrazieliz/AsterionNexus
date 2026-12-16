package com.asterion.nexus

/** Catalogue categories and actual following stores are not interchangeable. */
internal object NexusCatalogScope {
    // SourceIndex accepts 180 UTF-16 units. Never change a pasted query
    // into a shorter different search or save a signed link as the filter.
    fun queryProblem(raw:String):String?=when{
        raw.length>180->"Use a shorter search (maximum 180 characters). Nothing was cut."
        !Charsets.UTF_8.newEncoder().canEncode(raw)||
            !com.azrael.pixivdumpsync.AsterionSearchHub.publicDraft(raw)->
            "Use plain search terms here. Open Add a link for an address."
        else->null
    }
    // A soft reread of the same view keeps visible rows; a module, query,
    // source or data revision change must never inherit them or their cursor.
    data class FeedKey(val area:String,val query:String,val source:String?,
                       val discovery:Boolean,val suggestions:Boolean,val revision:Int,
                       val preferenceRevision:Int=0)

    fun emptyHeading(failed:Boolean,updating:Boolean,more:Boolean,hasSources:Boolean,
                     filtered:Boolean,hasQuery:Boolean):String=when{
        updating->"Updating search…"
        failed->"Catalogue read failed"
        more->"No matches in the scanned portion; more indexed records remain"
        !hasSources&&filtered->"The selected registration is no longer in this module"
        !hasSources->"No registered sources in this scope"
        hasQuery->"No files in the indexed catalogue match this query"
        else->"No indexed files in this scope"
    }

    fun followingArea(area:String):String?=when(area){
        "ALL","ARTWORK","X","COSPLAY","COMICS","PERFORMERS","KOIKATSU"->area
        "CREATORS"->"ALL"
        "BOOKS"->"COMICS"
        "ASSETS"->"KOIKATSU"
        "ADULT"->"PERFORMERS"
        else->null
    }
}
