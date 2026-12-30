package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException

/** Filename-search playback uses the same relevance order and exact selected
 * revision as the visible search. Build the whole applicable indexed queue
 * from retained metadata, not just the loaded page and never from originals.
 * SQLite owns sorting/ordinals; a paged list feeds the ordinary durable ledger.
 */
internal object NexusSearchPlayback {
    data class Ready(val item:NexusFileOpen.PlaybackItem,val token:String)
    private fun active(){if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Search playback queue cancelled")}
    fun prepare(c:Context,selected:FolderMatch,exact:Uri,query:NexusCloudFilenameQuery,displayed:List<FolderMatch>):Ready {
        val scope=selected.account.scope
        val family=selected.mime.substringBefore('/')
        require(family in setOf("audio","video")&&!selected.directory&&query.matches(selected.name))
        val chosenRevision=checkNotNull(FgTeraboxDocumentsProvider.revisionForUri(exact)){"The selected media revision is unavailable"}
        val chosen=NexusCloudPlaybackCursor.playbackItem(scope,chosenRevision.path,selected.name,chosenRevision.size,
            chosenRevision.modified,chosenRevision.objectId.toString(),chosenRevision.md5)
        val directory=File(c.cacheDir,"search-playback-work").apply{mkdirs()}
        val temp=File.createTempFile("queue-",".sqlite",directory)
        try{
            SQLiteDatabase.openOrCreateDatabase(temp,null).use{db->
                db.execSQL("CREATE TABLE roster(path TEXT PRIMARY KEY, rank INTEGER, folded TEXT, uri TEXT, mime TEXT, name TEXT, identity TEXT)")
                fun insert(path:String,name:String,item:NexusFileOpen.PlaybackItem){
                    if(!NexusPlaybackQueueStore.valid(item)||!item.mime().startsWith("$family/"))return
                    val rank=query.rank(name);if(rank<0)return
                    db.execSQL("INSERT OR IGNORE INTO roster VALUES(?,?,?,?,?,?,?)",arrayOf(path,rank,name.lowercase(java.util.Locale.ROOT),item.uri().toString(),item.mime(),item.name(),item.identity()))
                }
                val client=FgTeraboxClient.forScope(c,scope)
                FgTeraboxSearchIndex(c,client,scope,null).use{index->
                    val frontier=index.previewFrontier()
                    if(frontier.generation<=0)throw IOException("The search inventory is not ready")
                    var after=""
                    do{
                        active()
                        val page=index.retainedGalleryRows("/",after,256,frontier.generation,frontier.revision,true,query.term)
                        db.beginTransaction()
                        try{
                            for(row in page.rows){
                                active()
                                if(row.kind=="folder"||row.size<0||!FgTeraboxClient.mime(row.name).startsWith("$family/"))continue
                                if(row.objectId.toLongOrNull()?.let{it>0}!=true||FgCloudRevision.canonicalMillis(row.modified)<=0)continue
                                insert(row.path,row.name,NexusCloudPlaybackCursor.playbackItem(scope,row.path,row.name,row.size,row.modified,row.objectId,row.checksum))
                            }
                            db.setTransactionSuccessful()
                        }finally{db.endTransaction()}
                        if(NexusPhoneBudget.spendable(directory)<temp.length())throw IOException("Insufficient space for complete search playback queue metadata")
                        after=page.nextAfter.orEmpty()
                    }while(after.isNotEmpty())
                }
                db.beginTransaction()
                try{
                    // A browse observation may lead its account's incremental
                    // index. Admit those exact visible rows too, but never
                    // overwrite a conflicting retained row merely by path.
                    for(row in displayed){
                        if(row.account.scope!=scope||row.directory||row.size<0||!row.mime.startsWith("$family/")||
                            row.objectId.toLongOrNull()?.let{it>0}!=true||FgCloudRevision.canonicalMillis(row.modified)<=0)continue
                        insert(row.path,row.name,NexusCloudPlaybackCursor.playbackItem(scope,row.path,row.name,row.size,row.modified,row.objectId,row.checksum))
                    }
                    // The owner actually opened this exact pinned rendition.
                    // Replace its old location row with the verified selection;
                    // no other row is resolved by this user's single choice.
                    db.delete("roster","path=?",arrayOf(selected.path))
                    insert(selected.path,selected.name,chosen)
                    db.execSQL("CREATE TABLE sequence(position INTEGER PRIMARY KEY,path TEXT UNIQUE NOT NULL)")
                    db.execSQL("INSERT INTO sequence(path) SELECT path FROM roster ORDER BY rank,folded,path")
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
                val count=db.rawQuery("SELECT COUNT(*) FROM sequence",null).use{it.moveToFirst();Math.toIntExact(it.getLong(0))}
                val anchor=db.rawQuery("SELECT position FROM sequence WHERE path=?",arrayOf(selected.path)).use{
                    if(!it.moveToFirst())throw IOException("Selected search original is no longer available")
                    Math.toIntExact(it.getLong(0)-1)
                }
                val queue=object:AbstractList<NexusFileOpen.PlaybackItem>(){
                    override val size:Int get()=count
                    private var windowStart=-1
                    private var window=emptyList<NexusFileOpen.PlaybackItem>()
                    override fun get(index:Int):NexusFileOpen.PlaybackItem{
                        require(index in 0 until count);active()
                        if(index<windowStart||index>=windowStart+window.size){
                            windowStart=index
                            window=db.rawQuery("SELECT r.uri,r.mime,r.name,r.identity FROM sequence s JOIN roster r USING(path) WHERE s.position>? ORDER BY s.position LIMIT 256",arrayOf(index.toString())).use{rows->
                                buildList{while(rows.moveToNext())add(NexusFileOpen.PlaybackItem(Uri.parse(rows.getString(0)),rows.getString(1),rows.getString(2),rows.getString(3)))}}
                        }
                        return window[index-windowStart]
                    }
                }
                check(queue[anchor]==chosen){"The selected search playback identity changed"}
                client.requireScope(scope)
                val token=NexusPlaybackQueueStore.writeSnapshot(c,queue,anchor,null)
                client.requireScope(scope)
                return Ready(chosen,token)
            }
        }finally{SQLiteDatabase.deleteDatabase(temp)}
    }
}
