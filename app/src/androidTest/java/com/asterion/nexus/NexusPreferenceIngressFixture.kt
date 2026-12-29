package com.asterion.nexus

import android.content.Context
import com.azrael.pixivdumpsync.AcquisitionRecoverySimulation

/** Actual production registry entrypoints, but only disposable isolated data. */
internal object NexusPreferenceIngressFixture {
    fun verify(context:Context){
        val isolated=AcquisitionRecoverySimulation.IsolatedContext(context)
        try{
            val artwork="a".repeat(64);val knowledge="b".repeat(64);val unknown="c".repeat(64)
            val registry=NexusRegistry(isolated)
            check(registry.fileRating(unknown)==-1)
            registry.setFileRating(artwork,0)
            check(registry.fileRating(artwork)==0)
            registry.setFileRating(artwork,81)
            registry.setFileRating(artwork,-1)
            registry.setKnowledgeRating(knowledge,90)
            check(registry.fileRating(knowledge)==90&&registry.fileRating(artwork)==-1)
            NexusRegistry(isolated).retainedResultIndex().use{h->
                h.readableDatabase.rawQuery("SELECT score FROM preference_owner_events WHERE sha256=? ORDER BY id",arrayOf(artwork)).use{r->
                    check(buildList{while(r.moveToNext())add(r.getInt(0))}==listOf(0,81,-1))
                }
                h.readableDatabase.rawQuery("SELECT COUNT(*) FROM preference_owner_events WHERE sha256 IN (?,?)",arrayOf(knowledge,unknown)).use{r->
                    check(r.moveToFirst()&&r.getInt(0)==0)
                }
                h.readableDatabase.rawQuery("SELECT score FROM preference_rating_clock WHERE sha256=?",arrayOf(artwork)).use{r->
                    check(r.moveToFirst()&&r.getInt(0)==-1)
                }
            }
        }finally{isolated.dispose()}
    }
}
