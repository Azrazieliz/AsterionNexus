package com.asterion.nexus

import com.openlocal.office.core.FgFilenameSearch

/** Display/search only. The trimmed input binds a complete result page,
 * not a file identity or a permission to open an original. */
internal class NexusCloudFilenameQuery(raw:String) {
    val term=raw.trim()
    val eligible=term.isNotEmpty()
    private val filename=FgFilenameSearch.Prepared(term)

    fun accepts(issued:String):Boolean=eligible&&term==issued
    fun rank(name:String):Int=filename.rank(name)
    fun matches(name:String):Boolean=rank(name)>=0
}
