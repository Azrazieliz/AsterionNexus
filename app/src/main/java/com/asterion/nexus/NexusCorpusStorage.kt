package com.asterion.nexus

import android.content.Context
import org.asterion.runtime.NexusCorpusStore
import java.io.File

/** The ordinary corpus metadata database scales with actual available local
 * storage. Its native Android pager still reserves the full rollback image.
 * Explicit separately signed research grants retain their original ceilings. */
internal object NexusCorpusStorage {
    internal fun capacity(main:Long,rollback:Long,spendable:Long):Long{
        require(main>=0&&rollback>=0&&spendable>=0)
        return Math.addExact(Math.addExact(main,rollback),spendable)
    }
    fun open(c:Context):NexusCorpusStore{
        val directory=c.filesDir.canonicalFile
        val file=File(directory,"asterion-native-acquisition.sqlite")
        val rollback=File(directory,file.name+"-journal")
        require(file.canonicalFile==file&&rollback.canonicalFile==rollback)
        val maximum=capacity(file.length(),rollback.length(),NexusPhoneBudget.spendable(directory))
        return NexusCorpusStore(c,file,maximum)
    }
}
