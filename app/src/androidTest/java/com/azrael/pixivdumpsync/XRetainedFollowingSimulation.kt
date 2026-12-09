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
            XPhotoQueue(context).use{db->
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
            }
        }finally{root.deleteRecursively()}
    }
}
