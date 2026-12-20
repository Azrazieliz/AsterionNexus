package com.azrael.pixivdumpsync

import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import com.asterion.nexus.NexusLibraryProvider
import com.asterion.nexus.NexusRegistry
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.io.File

/** Real SQLite continuation paging with isolated account metadata fixtures.
 * No provider is contacted and no owner account, progress or original is changed. */
internal object NexusContinuationSimulation {
    private class FixtureContext(base: Context) : ContextWrapper(base) {
        private val prefix="nexus-continuation-test-"+java.util.UUID.randomUUID()+"-"
        private val preferences=mutableSetOf<String>()
        private val databases=mutableSetOf<String>()
        private val root=File(base.cacheDir,prefix).apply{mkdirs()}
        override fun getApplicationContext():Context=this
        override fun getFilesDir():File=File(root,"files").apply{mkdirs()}
        override fun getCacheDir():File=File(root,"cache").apply{mkdirs()}
        override fun getNoBackupFilesDir():File=File(root,"no-backup").apply{mkdirs()}
        override fun getDatabasePath(name:String):File=baseContext.getDatabasePath(prefix+name)
        override fun getSharedPreferences(name:String,mode:Int):SharedPreferences {
            preferences+=prefix+name
            return baseContext.getSharedPreferences(prefix+name,mode)
        }
        override fun openOrCreateDatabase(name:String,mode:Int,factory:SQLiteDatabase.CursorFactory?):SQLiteDatabase {
            databases+=prefix+name
            return baseContext.openOrCreateDatabase(prefix+name,mode,factory)
        }
        override fun openOrCreateDatabase(name:String,mode:Int,factory:SQLiteDatabase.CursorFactory?,errorHandler:DatabaseErrorHandler?):SQLiteDatabase {
            databases+=prefix+name
            return baseContext.openOrCreateDatabase(prefix+name,mode,factory,errorHandler)
        }
        fun dispose(){
            databases.forEach{baseContext.deleteDatabase(it)}
            preferences.forEach{baseContext.deleteSharedPreferences(it)}
            root.deleteRecursively()
        }
    }

    fun run(instrumentation:Instrumentation,status:(String)->Unit){
        val context=FixtureContext(instrumentation.targetContext)
        try{
            val registry=NexusRegistry(context)
            fun original(name:String)=instrumentation.context.assets.open("nexus-fixtures/"+name).use{
                registry.ingest(it,name,"video/mp4","ci-continuation-fixture","fixture",name,-1,null)
            }
            val first=original("clip-a.mp4")
            val second=original("clip-b.mp4")
            val alternate=instrumentation.context.assets.open("nexus-fixtures/clip-a.mp4").use{
                registry.ingest(it,"Selected alias.mp4","video/mp4","ci-continuation-fixture","fixture","alias",-1,null)
            }
            check(alternate.sha256==first.sha256&&alternate.locationId!=first.locationId)
            com.asterion.nexus.NexusPlaybackQueueSimulation.collection(context,first,alternate,second)
            val firstUri=NexusLibraryProvider.uriForItem(context,alternate)
            val secondUri=NexusLibraryProvider.uriForItem(context,second)
            registry.notePlaybackProgress(first.sha256,100,2000,firstUri)
            registry.notePlaybackProgress(second.sha256,200,2000)
            val scopes=listOf("82c81c8b-0000-4000-8000-000000000001","82c81c8b-0000-4000-8000-000000000002")
            // These deliberately non-credential values exist only in the
            // prefixed test store; the test exercises catalogue account scope.
            for(scope in scopes){
                context.getSharedPreferences("fg_terabox_account_slots",0).edit().putString(scope,"Fixture").commit()
                context.getSharedPreferences("fg_terabox_secure_"+scope,0).edit()
                    .putString("preview_scope",scope).putString("ndus","fixture").putString("iv","fixture").commit()
            }
            val expected=mutableSetOf(firstUri,secondUri)
            val identities=mutableMapOf(firstUri to (firstUri.toString() to 100L),secondUri to (secondUri.toString() to 200L))
            for((account,scope) in scopes.withIndex())repeat(if(account==0)70 else 3){index->
                val uri=FgTeraboxDocumentsProvider.uriForAccount(scope,"/Clips/$index.mp4",4096)
                registry.noteCloudProgress(uri,"video/mp4","Clip $index","$scope:$index:4096:1",true,300+index.toLong(),2000)
                expected+=uri
                identities[uri]="$scope:$index:4096:1" to (300+index.toLong())
            }
            val disconnected=FgTeraboxDocumentsProvider.uriForAccount("82c81c8b-0000-4000-8000-000000000003","/Clips/0.mp4",4096)
            registry.noteCloudProgress(disconnected,"video/mp4","Disconnected","disconnected",true,100,2000)
            SQLiteDatabase.openDatabase(context.getDatabasePath("nexus_registry_v1.sqlite").path,null,SQLiteDatabase.OPEN_READWRITE).use{
                it.execSQL("UPDATE playback_progress SET updated_at=1000")
                it.execSQL("UPDATE cloud_progress SET updated_at=1000")
            }
            val found=mutableListOf<android.net.Uri>()
            var after=Long.MAX_VALUE
            var key=""
            var pages=0
            while(true){
                val page=registry.continuationPage(true,after,key,11)
                check(page.items().size<=11)
                for(item in page.items())check(identities[item.uri()]==(item.identity() to item.position())){
                    "A continuation inherited another original's identity or position"
                }
                found+=page.items().map{it.uri()}
                pages++
                check(pages<20){"Continuation cursor did not terminate"}
                if(!page.hasMore())break
                check(page.nextUpdatedAt()<after||page.nextKey()>key){"Continuation cursor did not advance"}
                after=page.nextUpdatedAt();key=page.nextKey()
            }
            check(found.size==75&&found.toSet()==expected){"Equal-time or cloud-only continuation records were skipped or duplicated"}
            check(disconnected !in found)
            context.getSharedPreferences("fg_terabox_secure_"+scopes[0],0).edit().clear().commit()
            check(registry.recentContinuation(true,100).size==5){"Disconnected account history crossed catalogue scope"}
            val book=FgTeraboxDocumentsProvider.uriForAccount(scopes[1],"/Books/Title.cbz",8192)
            registry.noteCloudProgress(book,"application/vnd.comicbook+zip","Title.cbz","${scopes[1]}:1:8192:1",false,2,10)
            check(registry.recentContinuation(false,100).single().uri()==book)
            registry.noteCloudProgress(book,"application/vnd.comicbook+zip","Title.cbz","${scopes[1]}:1:8192:2",false,9,10)
            check(registry.recentContinuation(false,100).isEmpty()){"A completed current book exposed obsolete progress"}
            val volume="One section. ".repeat(1200).byteInputStream().use{
                registry.ingest(it,"Single.txt","text/plain","ci-continuation-fixture","fixture","single",-1,null)
            }
            val exact=NexusLibraryProvider.uriForItem(context,volume)
            registry.noteReadingProgress(volume.sha256,0,1,exact,true)
            registry.noteCloudProgress(book,"application/vnd.comicbook+zip","Title.cbz","${scopes[1]}:1:8192:2",false,9,10,true)
            val finalPages=registry.recentContinuation(false,100)
            check(finalPages.associate{it.uri() to (it.position() to it.total())}==mapOf(exact to (0L to 1L),book to (9L to 10L)))
            val view=com.ailm.android.runtime.FusionCollectionOrder.View()
            check(registry.continuationViewPage(false,view,"",10).items().map{it.uri()}.toSet()==setOf(exact,book))

            val localReceipt=firstUri.buildUpon().appendQueryParameter("localReceipt","1").build()
            registry.notePlaybackProgress(first.sha256,123,2000,localReceipt)
            for(items in listOf(registry.recentContinuation(true,100),registry.continuationViewPage(true,view,"",10).items())){
                val chosen=items.single{it.uri().lastPathSegment==first.sha256}
                check(chosen.uri()==localReceipt&&chosen.identity()==localReceipt.toString()&&chosen.position()==123L)
            }
            // Even another verified copy in a connected account cannot turn
            // this local-only continuation into remote access after eviction.
            val remoteMd5="c".repeat(32)
            val account=scopes[1]
            SQLiteDatabase.openDatabase(context.getDatabasePath("nexus_registry_v1.sqlite").path,null,SQLiteDatabase.OPEN_READWRITE).use{
                it.execSQL("INSERT INTO remote_locations VALUES(?,701,'/alternate.mp4',?,?,?,0,1)",
                    arrayOf(account,first.length,remoteMd5,first.sha256))
                it.execSQL("INSERT INTO remote_content_proofs VALUES(?,701,?,?,?,1)",
                    arrayOf(account,first.sha256,first.length,remoteMd5))
                it.execSQL("INSERT INTO local_evictions VALUES(?, ?,701,?,?,1,'EVICTED')",
                    arrayOf(first.sha256,account,remoteMd5,first.length))
            }
            check(registry.recentContinuation(true,100).none{it.uri().lastPathSegment==first.sha256})
            check(registry.continuationViewPage(true,view,"",10).items().none{it.uri().lastPathSegment==first.sha256})
            registry.noteReadingProgress(volume.sha256,0,1,exact,false)
            registry.noteCloudProgress(book,"application/vnd.comicbook+zip","Title.cbz","${scopes[1]}:1:8192:2",false,9,10,false)
            check(registry.recentContinuation(false,100).isEmpty()){"Completed final sections remained on Continue reading"}
            status("CONTINUATION_PAGING_OK 75 equal-time local/cloud records, account isolation, exact identities, pagination and completed-book replacement")
        }finally{context.dispose()}
    }
}
