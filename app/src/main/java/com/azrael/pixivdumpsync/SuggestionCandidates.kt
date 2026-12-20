package com.azrael.pixivdumpsync

/** A display alias is not permission to open a different original. Check each positive
 * exact row first, then choose the best surviving row for each display identity. */
internal object SuggestionCandidates {
    fun select(rankedUrls:List<String>, displayKey:(String)->String,
               admitted:(Set<String>)->Set<String>):Set<String>{
        if(rankedUrls.isEmpty())return emptySet()
        val current=admitted(rankedUrls.toSet())
        return rankedUrls.asSequence().filter{it in current}.distinctBy(displayKey).toSet()
    }
}
