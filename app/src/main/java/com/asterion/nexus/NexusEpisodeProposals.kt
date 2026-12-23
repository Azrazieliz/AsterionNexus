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
    private val changes=kotlinx.coroutines.flow.MutableStateFlow(0L)
    val version:kotlinx.coroutines.flow.StateFlow<Long> get()=changes
    @Synchronized private fun changed(){changes.value=changes.value+1L}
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
    data class Proposal(val scope:String,val parent:String,val title:String,val sources:List<Source>,val generation:Int,
                        val episodeCount:Int=sources.size,val extending:Boolean=false){
        val fingerprint get()=NexusOriginalStore.sourceKey(
            org.json.JSONArray(listOf(scope,parent,title,sources.map{listOf(it.path,it.revision)})).toString())
    }
    /** Called from the existing inventory worker, on its retained metadata
     * frontier. A process death resumes at the committed local keyset. */
    fun capture(c:Context,scope:String,index:FgTeraboxSearchIndex,stop:()->Boolean):Boolean{
        val frontier=index.previewFrontier()
        if(frontier.generation<=0||stop())return false
        data class Output(val path:String,val id:Long,val size:Long,val md5:String)
        val outputs=NexusRegistry(c).retainedResultIndex().use{helper->
            helper.readableDatabase.rawQuery("""SELECT DISTINCT r.path,r.fs_id,r.bytes,r.remote_md5 FROM remote_locations r
                JOIN locations l ON l.sha256=r.sha256 AND l.account_key='device'
                WHERE r.account=? AND r.verified_at>0 AND l.source_kind IN ('nexus-assembly','nexus-video-edit')""",
                arrayOf(scope)).use{r->buildSet{
                while(r.moveToNext())add(Output(r.getString(0),r.getLong(1),r.getLong(2),r.getString(3)))
            }}
        }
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
                    if(Output(m.path,m.objectId.toLongOrNull()?:-1L,m.size,m.checksum.orEmpty()) in outputs)continue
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
            if(page.isNotEmpty())changed()
            return page.size==128
        }
    }

    private data class Prior(val selected:Source,val membership:NexusEpisodeMembership.Assembly)
    /** Rejoin a previously published output by its exact remote proof, not
     * just a shared filename. No new provider listing or content is opened. */
    private fun prior(c:Context,scope:String,parent:String,title:String,generation:Int):Prior?{
        val path=parent.trimEnd('/')+"/"+title+".mp4"
        val registry=NexusRegistry(c)
        data class Row(val location:Long,val sha:String,val objectId:Long,val size:Long,val md5:String)
        val rows=registry.retainedResultIndex().use{helper->
            helper.readableDatabase.rawQuery("""SELECT l.id,l.sha256,r.fs_id,r.bytes,r.remote_md5 FROM remote_locations r
                JOIN locations l ON l.sha256=r.sha256 AND l.account_key='device'
                WHERE r.account=? AND r.path=? AND r.verified_at>0 AND l.source_kind IN ('nexus-assembly','nexus-video-edit')
                ORDER BY l.id DESC""",arrayOf(scope,path)).use{r->buildList{
                while(r.moveToNext())add(Row(r.getLong(0),r.getString(1),r.getLong(2),r.getLong(3),r.getString(4)))
            }}
        }
        if(rows.isEmpty()||rows.map{it.sha}.distinct().size!=1)return null
        val memberships=rows.mapNotNull{r->registry.findLocation(r.location,r.sha)?.let{NexusEpisodeMembership.read(c,it)}}.distinct()
        val membership=memberships.singleOrNull()?:return null
        if(membership.title!=title)return null
        val row=rows.first()
        val client=FgTeraboxClient.forScope(c,scope)
        val selected=FgTeraboxSearchIndex(c,client,scope,null).use{index->index.previewExact(generation,path)}?:return null
        val media=selected.media
        if(media.kind!="video"||media.objectId.toLongOrNull()!=row.objectId||media.size!=row.size||
            media.checksum!=row.md5)return null
        return Prior(Source(media.path,media.name,selected.revision),membership)
    }

    fun list(c:Context):List<Proposal>{
        val connected=FgTeraboxClient.accounts(c).map{it.scope}.toSet()
        // Single numbered videos can extend an existing output, but do
        // not issue a Registry lookup for every unrelated singleton group.
        val existingOutputs=NexusRegistry(c).retainedResultIndex().use{helper->
            helper.readableDatabase.rawQuery("""SELECT DISTINCT r.account,r.path FROM remote_locations r
                JOIN locations l ON l.sha256=r.sha256 AND l.account_key='device'
                WHERE r.verified_at>0 AND l.source_kind IN ('nexus-assembly','nexus-video-edit')""",null).use{r->
                buildSet{while(r.moveToNext())add(r.getString(0) to r.getString(1))}
            }
        }
        DB(c).use{helper->
            val db=helper.readableDatabase
            val result=ArrayList<Proposal>()
            // Candidate groups are exact names and parents, not a fuzzy match
            // that might merge different series or alternate cuts.
            db.rawQuery("""SELECT e.scope,e.parent,e.title,f.generation,COUNT(*)
                FROM episodes e JOIN frontier f ON f.scope=e.scope
                GROUP BY e.scope,e.parent,e.title HAVING COUNT(*) BETWEEN 1 AND 100
                ORDER BY MAX(e.revision) DESC""",null).use{groups->
                while(groups.moveToNext()&&result.size<8){
                    val scope=groups.getString(0);if(scope !in connected)continue
                    val parent=groups.getString(1);val title=groups.getString(2)
                    val knownOutput=(scope to (parent.trimEnd('/')+"/"+title+".mp4")) in existingOutputs
                    if(groups.getInt(4)<2&&!knownOutput)continue
                    val rows=db.rawQuery("""SELECT path,name,revision FROM episodes
                        WHERE scope=? AND parent=? AND title=? ORDER BY season,number,path""",
                        arrayOf(scope,parent,title)).use{r->buildList{
                        while(r.moveToNext())add(Source(r.getString(0),r.getString(1),r.getLong(2)))
                    }}
                    val generation=groups.getInt(3)
                    val previous=if(knownOutput)runCatching{prior(c,scope,parent,title,generation)}.getOrNull()else null
                    val proposal=if(previous!=null){
                        val members=previous.membership.members
                        val known=members.map{it.season to it.number}.toSet()
                        val arrivals=rows.filter{candidate->
                            val episode=NexusEpisodeOrder.episode(candidate.name)
                            episode!=null&&(episode.season to episode.number) !in known
                        }
                        if(arrivals.isEmpty())continue
                        val ordering=NexusEpisodeOrder.plan(members.map{it.name}+arrivals.map{it.name})
                        if(!ordering.recognized||ordering.outputTitle!=title)continue
                        if(ordering.indices.take(members.size)==members.indices.toList()){
                            if(arrivals.size>=100)continue
                            Proposal(scope,parent,title,listOf(previous.selected)+ordering.indices.drop(members.size)
                                .map{arrivals[it-members.size]},generation,members.size+arrivals.size,true)
                        }else{
                            // A missing middle episode needs all old originals
                            // to rebuild in order; never falsely append it.
                            val all=NexusEpisodeOrder.plan(rows.map{it.name})
                            val available=rows.mapNotNull{NexusEpisodeOrder.episode(it.name)?.let{e->e.season to e.number}}.toSet()
                            if(!all.recognized||!available.containsAll(known))continue
                            Proposal(scope,parent,title,all.indices.map{rows[it]},generation,rows.size,true)
                        }
                    }else{
                        val plan=NexusEpisodeOrder.plan(rows.map{it.name})
                        if(!plan.recognized||plan.outputTitle==null)continue
                        Proposal(scope,parent,plan.outputTitle!!,plan.indices.map{rows[it]},generation)
                    }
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
        changed()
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
