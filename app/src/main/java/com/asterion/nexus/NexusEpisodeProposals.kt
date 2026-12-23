package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex
import java.util.UUID

/** Indexed local proposals: no network enumeration, no original acquisition
 * and no assembly without an owner's approval. Changes to a group create a
 * different proposal fingerprint; a refusal survives process death. */
internal object NexusEpisodeProposals {
    private class DB(c:Context):SQLiteOpenHelper(c,"nexus_episode_proposals.db",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE frontier(scope TEXT PRIMARY KEY,generation INTEGER NOT NULL,revision INTEGER NOT NULL,path TEXT NOT NULL)")
            db.execSQL("CREATE TABLE episodes(scope TEXT NOT NULL,path TEXT NOT NULL,parent TEXT NOT NULL,title TEXT NOT NULL,name TEXT NOT NULL,season INTEGER NOT NULL,number INTEGER NOT NULL,revision INTEGER NOT NULL,PRIMARY KEY(scope,path))")
            db.execSQL("CREATE INDEX episode_groups ON episodes(scope,parent,title,season,number)")
            db.execSQL("CREATE TABLE decisions(fingerprint TEXT PRIMARY KEY,accepted INTEGER NOT NULL)")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int)=Unit
    }
    private data class Cursor(val generation:Int,val revision:Long,val path:String)
    data class Source(val path:String,val name:String,val revision:Long)
    data class Proposal(val scope:String,val parent:String,val title:String,val sources:List<Source>,val generation:Int){
        val fingerprint get()=NexusOriginalStore.sourceKey(
            org.json.JSONArray(listOf(scope,parent,title,sources.map{listOf(it.path,it.revision)})).toString())
    }
    /** Called from the existing inventory worker, on its retained metadata
     * frontier. A process death resumes at the committed local keyset. */
    fun capture(c:Context,scope:String,index:FgTeraboxSearchIndex,stop:()->Boolean):Boolean{
        val frontier=index.previewFrontier()
        if(frontier.generation<=0||stop())return false
        DB(c).use{helper->
            val db=helper.writableDatabase
            val previous=db.rawQuery("SELECT generation,revision,path FROM frontier WHERE scope=?",arrayOf(scope)).use{r->
                if(r.moveToFirst())Cursor(r.getInt(0),r.getLong(1),r.getString(2))else null
            }
            val cursor=previous?.takeIf{it.generation==frontier.generation}?:Cursor(frontier.generation,0L,"")
            val page=index.episodeDeltaPage(cursor.generation,cursor.revision,cursor.path,128)
            if(stop())return false
            db.beginTransaction()
            try{
                if(previous?.generation!=cursor.generation)db.delete("episodes","scope=?",arrayOf(scope))
                for(row in page){
                    if(stop())return false
                    val m=row.media
                    val ep=NexusEpisodeOrder.episode(m.name)
                    db.delete("episodes","scope=? AND path=?",arrayOf(scope,m.path))
                    if(ep==null||ep.number<=0||ep.season==0)continue
                    val fields=ContentValues().apply{
                        put("scope",scope);put("path",m.path);put("parent",m.parent)
                        put("title",ep.title);put("name",m.name);put("season",ep.season?:-1);put("number",ep.number)
                        put("revision",row.revision)
                    }
                    db.insertOrThrow("episodes",null,fields)
                }
                val last=page.lastOrNull()
                val next=ContentValues().apply{
                    put("scope",scope);put("generation",cursor.generation)
                    put("revision",last?.revision?:maxOf(cursor.revision,frontier.revision))
                    put("path",last?.media?.path?:if(cursor.revision>=frontier.revision)cursor.path else "")
                }
                db.insertWithOnConflict("frontier",null,next,SQLiteDatabase.CONFLICT_REPLACE)
                db.setTransactionSuccessful()
            } finally {db.endTransaction()}
            return page.size==128
        }
    }

    fun list(c:Context):List<Proposal>{
        val connected=FgTeraboxClient.accounts(c).map{it.scope}.toSet()
        DB(c).use{helper->
            val db=helper.readableDatabase
            val result=ArrayList<Proposal>()
            // Candidate groups are exact names and parents, not a fuzzy match
            // that might merge different series or alternate cuts.
            db.rawQuery("""SELECT e.scope,e.parent,e.title,f.generation
                FROM episodes e JOIN frontier f ON f.scope=e.scope
                GROUP BY e.scope,e.parent,e.title HAVING COUNT(*) BETWEEN 2 AND 100
                ORDER BY MAX(e.revision) DESC""",null).use{groups->
                while(groups.moveToNext()&&result.size<8){
                    val scope=groups.getString(0);if(scope !in connected)continue
                    val parent=groups.getString(1);val title=groups.getString(2)
                    val rows=db.rawQuery("""SELECT path,name,revision FROM episodes
                        WHERE scope=? AND parent=? AND title=? ORDER BY season,number,path""",
                        arrayOf(scope,parent,title)).use{r->buildList{
                        while(r.moveToNext())add(Source(r.getString(0),r.getString(1),r.getLong(2)))
                    }}
                    val plan=NexusEpisodeOrder.plan(rows.map{it.name})
                    if(!plan.recognized||plan.outputTitle==null)continue
                    val proposal=Proposal(scope,parent,plan.outputTitle!!,plan.indices.map{rows[it]},groups.getInt(3))
                    val decided=db.rawQuery("SELECT 1 FROM decisions WHERE fingerprint=?",arrayOf(proposal.fingerprint)).use{it.moveToFirst()}
                    if(!decided)result.add(proposal)
                }
            }
            return result
        }
    }
    private fun decide(c:Context,proposal:Proposal,accepted:Boolean){
        DB(c).use{helper->
            val values=ContentValues().apply{put("fingerprint",proposal.fingerprint);put("accepted",if(accepted)1 else 0)}
            helper.writableDatabase.insertWithOnConflict("decisions",null,values,SQLiteDatabase.CONFLICT_REPLACE)
        }
    }
    fun refuse(c:Context,proposal:Proposal)=decide(c,proposal,false)
    fun approve(c:Context,proposal:Proposal){
        val client=FgTeraboxClient.forScope(c,proposal.scope)
        val clips=FgTeraboxSearchIndex(c,client,proposal.scope,null).use{index->
            proposal.sources.map{source->
                val row=checkNotNull(index.previewExact(proposal.generation,source.path)){"An episode changed. Wait for the next suggestion."}
                val item=row.media
                check(row.revision==source.revision&&item.name==source.name&&item.parent==proposal.parent&&item.kind=="video"){
                    "An episode changed. Wait for the next suggestion."
                }
                val playback=NexusCloudPlaybackCursor.playbackItem(item.scope,item.path,item.name,item.size,item.modified,item.objectId,item.checksum)
                NexusAssemblyRequest.Remote(playback.uri().toString(),playback.name(),playback.mime(),playback.identity())
            }
        }
        // The worker verifies every exact cloud revision before opening bytes.
        // Mark only after successful admission; a busy assembler is not acceptance.
        NexusEpisodeAssemblyWorker.submit(c,NexusAssemblyRequest(proposal.title,emptyList(),clips),UUID.randomUUID(),true)
        decide(c,proposal,true)
    }
}
