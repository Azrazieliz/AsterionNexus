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
                fun member(account:String)=db.retainedFollowingSnapshot(account)!!.members.single()
                check(runCatching{db.preparePublicWatch(member("101").copy(userId="84"))}.isFailure)
                val first=member("101")
                val watch=db.preparePublicWatch(member("101"))
                check(!db.sourceAllowsTransfer(watch,false))
                db.removeSource(watch)
                check(db.retainedFollowingSnapshot("101")!!.members.single().localSource==null)
                check(runCatching{db.preparePublicWatch(first)}.isFailure)
                check(db.preparePublicWatch(member("101"))==watch)
                check(!db.sourceAllowsTransfer(watch,false))
                // A new incomplete observation does not become a complete
                // account list or destroy a different owner's receipt.
                db.commitFollowingPage("101","ownerone","c".repeat(64),"",listOf(XFollowedIdentity("43","thirdartist")),"next",false,2)
                check(db.retainedFollowingSnapshot("101")!!.account.inProgress)
                check(!db.retainedFollowingSnapshot("101")!!.account.complete)
                check(db.retainedFollowingSnapshot("202")!!.account.complete)
                // The replaced incomplete frontier remains an independent
                // exact observation, and removed watches stay removed.
                val incomplete=member("101")
                val third=db.preparePublicWatch(incomplete)
                db.removeSource(third)
                db.commitFollowingPage("101","ownerone","d".repeat(64),"",listOf(XFollowedIdentity("43","thirdartist")),"",true,1)
                check(db.retainedFollowingSnapshot("101")!!.members.single().localSource==null)
                db.readableDatabase.rawQuery("SELECT m.user_id,r.confirmed FROM following_receipts r JOIN following_receipt_members m ON m.receipt_id=r.receipt_id WHERE r.account='101' AND r.first_digest=?",arrayOf("c".repeat(64))).use{
                    check(it.moveToFirst()&&it.getString(0)=="43"&&it.getInt(1)==0&&!it.moveToNext())
                }
                check(runCatching{db.preparePublicWatch(incomplete)}.isFailure)
                val retained=member("101")
                var checks=0
                check(runCatching{
                    db.commitFollowingPage("101","ownerone","6".repeat(64),"",
                        listOf(XFollowedIdentity("90","anotherartist")),"",true,1){
                        checks++;check(checks<4)
                    }
                }.isFailure)
                check(checks==4&&member("101")==retained&&db.allSources().none{it.userId=="90"})
                check(runCatching{
                    db.commitFollowingPage("101","ownerone","7".repeat(64),"",
                        listOf(XFollowedIdentity("101","ownerone")),"",true,1)
                }.isFailure)
                val handle=checkNotNull(XProfileUrlPolicy.parse("https://x.com/sharedartist"))
                check(runCatching{
                    db.retainVerifiedProfile(handle,XFollowedIdentity("42","unrelated"),true,false)
                }.isFailure)
                check(db.retainVerifiedProfile(handle,XFollowedIdentity("42","sharedartist"),false,false)==watch)
                check(!db.sourceAllowsTransfer(watch,false))
                val another=db.retainVerifiedProfile(handle,XFollowedIdentity("910","sharedartist"),true,false)
                check(another!=watch&&db.identity(another)=="910"&&db.identity(watch)=="42")
                check(!db.sourceAllowsTransfer(watch,false)&&db.liveEnabled(another)&&!db.wantsBackfill(another))
                db.removeSource(another)
                check(db.retainVerifiedProfile(handle,XFollowedIdentity("910","sharedartist"),false,true)==another)
                check(!db.liveEnabled(another)&&db.wantsBackfill(another))
                db.setMode(another,"live_enabled",true)
                db.setEnabled(another,false)
                db.backfill(another)
                check(!db.liveEnabled(another)&&db.wantsBackfill(another))
                db.setMode(another,"live_enabled",true)
                check(db.addPhoto(another,"11","https://pbs.twimg.com/media/live.png",1))
                check(db.addPhoto(another,"12","https://pbs.twimg.com/media/older.png",2))
                val newer=checkNotNull(db.next(another,false,XPhotoRun.LIVE))
                val older=checkNotNull(db.next(another,false,XPhotoRun.HISTORY))
                check(newer.id!=older.id&&newer.updated>0L)
                check(db.next(run=XPhotoRun.retry(older.id))==older)
                check(!db.sourceAllowsTransfer(another,false,older.id,XPhotoRun.LIVE))
                val intent=android.content.Intent()
                XPhotoRun.retry(older.id).write(intent)
                check(XPhotoRun.read(intent)==XPhotoRun.retry(older.id))
                val stored=org.json.JSONObject()
                XPhotoRun.HISTORY.write(stored)
                check(XPhotoRun.read(stored)==XPhotoRun.HISTORY)
                check(db.dismiss(newer.id)&&db.dismiss(older.id))
                val retainedWatches=(1000..1089).map{number->
                    val name="fixture"+number
                    val profile=checkNotNull(XProfileUrlPolicy.parse("https://x.com/"+name))
                    db.retainVerifiedProfile(profile,XFollowedIdentity(number.toString(),name),true,false)
                }
                val all=mutableListOf<String>()
                var frontier=""
                while(true){
                    val batch=db.scanBatch(frontier,null,false,XPhotoRun.LIVE,8)
                    if(batch.isEmpty())break
                    check(batch.size<=8&&batch.all{it.url>frontier})
                    frontier=batch.last().url
                    all+=batch.map{it.url}
                }
                check(all.distinct()==all&&all.containsAll(retainedWatches))
                check(db.scanBatch("",retainedWatches.last(),false,XPhotoRun.LIVE,8).single().url==retainedWatches.last())
                check(db.scanBatch("",retainedWatches.last(),false,XPhotoRun.HISTORY,8).isEmpty())
                check(db.scanBatch("",null,false,XPhotoRun.TRANSFERS,8).isEmpty())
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
