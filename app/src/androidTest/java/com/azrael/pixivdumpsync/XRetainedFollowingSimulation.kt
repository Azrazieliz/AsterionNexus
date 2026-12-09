package com.azrael.pixivdumpsync

import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.util.UUID

/** Isolated fixture only: account observations never imply a public download. */
internal object XRetainedFollowingSimulation{
    fun run(base:Context){
        val root=File(base.cacheDir,"x-follow-test-"+UUID.randomUUID()).apply{check(mkdirs())}
        val context=object:ContextWrapper(base){
            override fun getApplicationContext():Context=this
            override fun getDatabasePath(name:String):File=File(root,name)
            override fun openOrCreateDatabase(name:String,mode:Int,factory:SQLiteDatabase.CursorFactory?):SQLiteDatabase=
                SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name),factory)
            override fun openOrCreateDatabase(name:String,mode:Int,factory:SQLiteDatabase.CursorFactory?,errorHandler:DatabaseErrorHandler?):SQLiteDatabase=
                SQLiteDatabase.openDatabase(getDatabasePath(name).absolutePath,factory,SQLiteDatabase.CREATE_IF_NECESSARY,errorHandler)
        }
        try{
            var captureOwner:String?="101"
            XPhotoQueue(context){captureOwner}.use{db->
                db.commitFollowingPage("101","ownerone","a".repeat(64),"",listOf(XFollowedIdentity("42","sharedartist")),"",true,1)
                db.commitFollowingPage("202","ownertwo","b".repeat(64),"",listOf(XFollowedIdentity("84","otherartist")),"",true,1)
                check(db.retainedFollowingSnapshot("101")!!.members.map{it.userId}==listOf("42"))
                check(db.retainedFollowingSnapshot("202")!!.members.map{it.userId}==listOf("84"))
                check(db.allSources().all{!it.enabled&&!it.liveEnabled&&!it.backfillEnabled})
                check(runCatching{db.preparePublicWatch("101","84")}.isFailure)
                val watch=db.preparePublicWatch("101","42")
                check(!db.sourceAllowsTransfer(watch,false))
                db.removeSource(watch)
                check(db.retainedFollowingSnapshot("101")!!.members.single().localSource==null)
                check(db.preparePublicWatch("101","42")==watch)
                check(!db.sourceAllowsTransfer(watch,false))
                // A new incomplete observation does not become a complete
                // account list or destroy a different owner's receipt.
                db.commitFollowingPage("101","ownerone","c".repeat(64),"",listOf(XFollowedIdentity("43","thirdartist")),"next",false,2)
                check(db.retainedFollowingSnapshot("101")!!.account.inProgress)
                check(!db.retainedFollowingSnapshot("101")!!.account.complete)
                check(db.retainedFollowingSnapshot("202")!!.account.complete)
                // The replaced incomplete frontier remains an independent
                // exact observation, and removed watches stay removed.
                val third=db.preparePublicWatch("101","43")
                db.removeSource(third)
                db.commitFollowingPage("101","ownerone","d".repeat(64),"",listOf(XFollowedIdentity("43","thirdartist")),"",true,1)
                check(db.retainedFollowingSnapshot("101")!!.members.single().localSource==null)
                db.readableDatabase.rawQuery("SELECT m.user_id,r.confirmed FROM following_receipts r JOIN following_receipt_members m ON m.receipt_id=r.receipt_id WHERE r.account='101' AND r.first_digest=?",arrayOf("c".repeat(64))).use{
                    check(it.moveToFirst()&&it.getString(0)=="43"&&it.getInt(1)==0&&!it.moveToNext())
                }
                val original=XOriginalPhotoSelection.original("https://pbs.twimg.com/media/AbC123?format=png&name=small")
                check(original=="https://pbs.twimg.com/media/AbC123?format=png&name=orig")
                check(runCatching{XOriginalPhotoSelection.original("https://pbs.twimg.com/profile_images/123/abc.png")}.isFailure)
                check(runCatching{XOriginalPhotoSelection.original("https://other.example/media/AbC123.png")}.isFailure)
                check(XCaptureSelection.ownerFromCookie("twid=u%3D101; auth_token=synthetic-fixture")=="101")
                check(XCaptureSelection.ownerFromCookie("twid=u%3D101")==null)
                check(XCaptureSelection.route("https://other.example/home")==null)
                check(XCaptureSelection.post("https://x.com/other/status/123")=="https://x.com/other/status/123")
                val before=db.allSources().size
                val capture=XCaptureSelection.Observation("101","https://x.com/home","https://x.com/other/status/123",original)
                check(db.addCapturedPhoto(capture))
                check(!db.addCapturedPhoto(capture))
                check(db.allSources().size==before)
                val captured=checkNotNull(db.next())
                check(captured.photo==original&&captured.source==capture.post)
                check(db.sourceAllowsTransfer(captured.source,false,captured.id))
                captureOwner="202"
                check(db.next()==null&&!db.sourceAllowsTransfer(captured.source,false,captured.id))
                check(runCatching{db.addCapturedPhoto(capture)}.isFailure)
                captureOwner="101"
                check(db.next()?.id==captured.id)
            }
        }finally{root.deleteRecursively()}
    }
}
