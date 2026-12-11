package com.asterion.nexus

/** Rebase a view only when its own counted membership deletions explain the
 * complete source change. Concurrent edits require a fresh view instead. */
internal object NexusCollectionEdit {
    fun canRebase(expected:String,before:String,after:String,removed:Int):Boolean{
        if(expected!=before||removed<0)return false
        val a=before.split(':');val b=after.split(':')
        if(a.size!=2||b.size!=2||a[0]!=b[0]||!Regex("[0-9a-f]{32}").matches(a[0]))return false
        val previous=a[1].toLongOrNull()?:return false
        val current=b[1].toLongOrNull()?:return false
        return previous>=0&&runCatching{Math.addExact(previous,removed.toLong())==current}.getOrDefault(false)
    }
}
