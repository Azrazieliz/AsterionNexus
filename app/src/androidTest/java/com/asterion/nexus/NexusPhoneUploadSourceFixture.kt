package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.NexusPublicationIssue

/** Neutral URI/queue fixture. No account, original, provider, upload or
 * application database is opened. Run only in the separately approved phase. */
internal object NexusPhoneUploadSourceFixture {
    fun checkSources(context:Context) {
        val sha="a".repeat(64)
        val generic=NexusLibraryProvider.uriFor(context,sha)
        val exact=NexusLibraryProvider.uriForCollection(context,sha,41L,false)
        check(NexusPhoneUpload.sourceUri(context,generic))
        check(NexusPhoneUpload.sourceUri(context,exact))
        check(exact!=NexusLibraryProvider.uriForCollection(context,sha,42L,false))
        for(uri in listOf(
            exact.buildUpon().appendQueryParameter("location","42").build(),
            exact.buildUpon().appendQueryParameter("localPin","1").build(),
            exact.buildUpon().appendQueryParameter("localReceipt","1").build(),
            exact.buildUpon().fragment("other").build(),
            generic.buildUpon().appendQueryParameter("location","0").build(),
            generic.buildUpon().appendQueryParameter("location","041").build(),
            Uri.parse("content://other.library/original/$sha?location=41"),
            Uri.parse("https://example.invalid/original/$sha?location=41"))) {
            check(!NexusPhoneUpload.sourceUri(context,uri))
        }
        val original=NexusRegistry.Item(41L,sha,"Source.mp4","video/mp4","document","device",3L)
        fun copy(id:Long=41L,name:String="Source.mp4",kind:String="document",account:String="device")=
            NexusRegistry.Item(id,sha,name,"video/mp4",kind,account,3L)
        check(NexusPhoneUpload.sameOriginal(original,copy()))
        check(!NexusPhoneUpload.sameOriginal(original,copy(id=42L)))
        check(!NexusPhoneUpload.sameOriginal(original,copy(name="Renamed.mp4")))
        check(!NexusPhoneUpload.sameOriginal(original,copy(kind="cloud-verified")))
        check(!NexusPhoneUpload.sameOriginal(original,copy(account="another-account")))

        SQLiteDatabase.create(null).use{db->
            db.execSQL("CREATE TABLE jobs(id INTEGER PRIMARY KEY,state TEXT,last_error TEXT)")
            db.execSQL("INSERT INTO jobs VALUES(1,'PENDING',NULL),(2,'VERIFY_PENDING',?),(3,'PENDING',?),(4,'PENDING','Network interrupted')",
                arrayOf(NduCloudQueue.PHONE_SOURCE_HOLD,NduCloudQueue.EDITION_HOLD))
            fun eligible()=db.rawQuery("SELECT id FROM jobs WHERE state IN ('PENDING','VERIFY_PENDING')"+
                NduCloudQueue.ELIGIBLE_EDITION+" ORDER BY id",null).use{row->
                buildList{while(row.moveToNext())add(row.getInt(0))}
            }
            check(eligible()==listOf(1,4))
            // Same-account renewal and ordinary polling must leave the
            // source/edition holds outside the runnable queue.
            db.execSQL("UPDATE jobs SET last_error=NULL WHERE last_error='Network interrupted'")
            check(eligible()==listOf(1,4))
            check(NexusPublicationIssue.explain(NduCloudQueue.PHONE_SOURCE_HOLD).contains("exact local original"))
        }
    }
}
