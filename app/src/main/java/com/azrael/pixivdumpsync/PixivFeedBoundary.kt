package com.azrael.pixivdumpsync

import java.io.IOException

/** An incomplete or repeated response must not establish a newer feed
 * cursor. A declared ordered work set is the authority for page coverage. */
internal object PixivFeedBoundary {
    fun order(actual:List<String>,declared:List<String>?):List<String>{
        if(actual.any{!it.matches(Regex("[0-9]+"))}||actual.distinct().size!=actual.size)
            throw IOException("Invalid Pixiv Following artwork identities")
        if(declared==null)return actual
        if(declared.any{!it.matches(Regex("[0-9]+"))}||
            declared.distinct().size!=declared.size||declared.toSet()!=actual.toSet())
            throw IOException("Pixiv Following page does not cover its declared artworks")
        return declared
    }
    fun reachedBoundary(cursor:String?,page:List<String>,last:Boolean,added:Int):Boolean{
        if(page.isEmpty()&&!last)
            throw IOException("Pixiv Following returned an empty nonterminal page")
        if(cursor.isNullOrBlank()||cursor in page||last)return true
        if(added<=0)throw IOException("Pixiv Following repeated a page before its retained cursor")
        return false
    }
}
