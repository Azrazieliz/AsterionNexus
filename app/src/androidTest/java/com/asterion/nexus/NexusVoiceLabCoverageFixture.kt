package com.asterion.nexus

import android.content.Context
import java.util.UUID

/** Device fixture uses isolated campaign IDs and unique synthetic digests.
 * Rejected originals are consumed only in the current campaign. */
internal object NexusVoiceLabCoverageFixture{
    fun verify(context:Context){
        val first=UUID.randomUUID().toString()
        val second=UUID.randomUUID().toString()
        val root=NexusCorpusProtocol.digest(first+"/test")
        val unrelated=NexusCorpusProtocol.digest(second+"/other")
        NexusSelfTrainingCoverage(context).use{coverage->
            try{
                check(!coverage.excluded(first,root))
                coverage.mark(first,listOf(root),false)
                check(coverage.excluded(first,root))
                check(!coverage.excluded(second,root))
                check(!coverage.excluded(first,unrelated))
                coverage.finish(first)
                check(!coverage.excluded(first,root))
            }finally{coverage.finish(first);coverage.finish(second)}
        }
    }
}
