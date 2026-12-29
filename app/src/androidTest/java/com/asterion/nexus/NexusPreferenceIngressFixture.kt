package com.asterion.nexus

import android.content.Context
import com.ailm.android.runtime.PersonalRating
import com.azrael.pixivdumpsync.AcquisitionRecoverySimulation

/** Actual production registry entrypoints, but only disposable isolated data. */
internal object NexusPreferenceIngressFixture {
    fun verify(context:Context){
        val isolated=AcquisitionRecoverySimulation.IsolatedContext(context)
        try{
            val artwork="a".repeat(64);val knowledge="b".repeat(64);val unknown="c".repeat(64);val resolvedCloud="d".repeat(64)
            val registry=NexusRegistry(isolated)
            check(registry.fileRating(unknown)==PersonalRating.UNRATED)
            registry.setFileRating(artwork,0)
            check(registry.fileRating(artwork)==0)
            registry.setFileRating(artwork,81)
            registry.setFileRating(artwork,-1)
            check(registry.fileRating(artwork)==-1) // negative one is a real signed score
            registry.setFileRating(artwork,PersonalRating.UNRATED)
            registry.setKnowledgeRating(knowledge,90)
            check(registry.fileRating(knowledge)==90&&registry.fileRating(artwork)==PersonalRating.UNRATED)
            val account="fixture-account";val objectId=73L;val bytes=300L;val modified=100L;val md5="e".repeat(32)
            val sourceKey=NexusRegistry.cloudPreferenceKey(account,objectId,bytes,modified,md5)
            registry.setCloudObjectRating(account,objectId,bytes,modified,md5,0)
            check(registry.cloudObjectRating(account,objectId,bytes,modified,md5)==0)
            check(registry.fileRating(resolvedCloud)==PersonalRating.UNRATED)
            registry.resolveCloudObjectRating(account,objectId,bytes,modified,md5,resolvedCloud)
            check(registry.cloudObjectRating(account,objectId,bytes,modified,md5)==null)
            check(registry.fileRating(resolvedCloud)==0)
            NexusRegistry(isolated).retainedResultIndex().use{h->
                h.readableDatabase.rawQuery("SELECT score FROM preference_owner_events WHERE sha256=? ORDER BY id",arrayOf(artwork)).use{r->
                    check(buildList{while(r.moveToNext())add(r.getInt(0))}==listOf(0,81,-1,PersonalRating.UNRATED))
                }
                h.readableDatabase.rawQuery("SELECT COUNT(*) FROM preference_owner_events WHERE sha256 IN (?,?)",arrayOf(knowledge,unknown)).use{r->
                    check(r.moveToFirst()&&r.getInt(0)==0)
                }
                h.readableDatabase.rawQuery("SELECT score FROM preference_rating_clock WHERE sha256=?",arrayOf(artwork)).use{r->
                    check(r.moveToFirst()&&r.getInt(0)==PersonalRating.UNRATED)
                }
                h.readableDatabase.rawQuery("SELECT sha FROM preference_cloud_resolutions WHERE source_key=?",arrayOf(sourceKey)).use{r->
                    check(r.moveToFirst()&&r.getString(0)==resolvedCloud)
                }
                h.readableDatabase.rawQuery("SELECT score FROM preference_cloud_owner_events WHERE source_key=?",arrayOf(sourceKey)).use{r->
                    check(r.moveToFirst()&&r.getInt(0)==0&&!r.moveToNext())
                }
            }
        }finally{isolated.dispose()}
    }
}
