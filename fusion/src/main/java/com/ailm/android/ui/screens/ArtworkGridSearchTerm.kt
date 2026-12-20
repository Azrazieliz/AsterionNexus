package com.ailm.android.ui.screens

/** Names and tags can be all digits (including provider-generated filenames).
 * Only the documented # prefix is authority to interpret digits as a row ID. */
internal fun artworkGridSearchTerm(raw:String):Pair<String,Any> {
    val value=raw.trim()
    val digits=value.removePrefix("#")
    return if(value.startsWith('#')&&digits.isNotEmpty()&&digits.all(Char::isDigit)){
        // An explicitly invalid ID is a miss, never a broader name search.
        "image_id" to (digits.toIntOrNull()?.takeIf{it>0}?:-1)
    }else "query" to value
}
