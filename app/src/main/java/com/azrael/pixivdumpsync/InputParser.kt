package com.azrael.pixivdumpsync

import java.net.URI

object InputParser {
    private val digits = Regex("[1-9][0-9]*")
    private val path = Regex("/(?:[a-z]{2}(?:-[a-z]{2})?/)?users/([1-9][0-9]*)/?", RegexOption.IGNORE_CASE)

    /** Reject the entire pasted set rather than silently making a partial
     * follow decision. A matching substring in a referrer is not a profile. */
    fun parseUserIds(input: String): List<String> {
        val ids=linkedSetOf<String>()
        for(token in input.trim().split(Regex("[\\s,;]+"))){
            if(token.isBlank())continue
            if(digits.matches(token)){ids+=token;continue}
            val uri=runCatching{URI(if("://" in token)token else "https://$token")}.getOrNull()?:return emptyList()
            val defaultPort=when(uri.scheme?.lowercase()){
                "https"->443
                "http"->80
                else->return emptyList()
            }
            if(uri.rawUserInfo!=null||uri.port !in setOf(-1,defaultPort)||
                uri.host?.lowercase() !in setOf("pixiv.net","www.pixiv.net"))return emptyList()
            val id=path.matchEntire(uri.rawPath.orEmpty())?.groupValues?.get(1)?:return emptyList()
            ids+=id
        }
        return ids.toList()
    }
}
