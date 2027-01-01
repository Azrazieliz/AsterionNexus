package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject

/** A presentation-only index over existing exact catalogue identities.
 * Source mutations dirty bounded work keys in their own transaction.
 * Initial construction checkpoints by persistent rowid; never restarts the
 * catalogue or makes acquisition decisions. */
internal object NexusDownloadPeopleIndex {
    private const val FRONTIER="nexus_people_frontier_v1"
    private const val ENTITIES="nexus_people_entities_v1"
    private const val REFERENCES="nexus_people_refs_v1"
    private const val DIRTY="nexus_people_dirty_v1"
    private const val BATCH=96
    private const val MODULES="('Artworks','Cosplays','Porn','Audio')"
    data class PersonCursor(val name:String,val key:String)
    data class Page(val rows:List<NexusDownloadPerson>,val next:PersonCursor?)
    data class WorkPage(val rows:List<NexusDownloadV11Contract.Work>,val next:Long?)
    data class Counts(val complete:Long,val owned:Long)
    data class Advance(val processed:Int,val more:Boolean)

    private fun install(db:SQLiteDatabase){
        if(db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",arrayOf(FRONTIER)).use{it.moveToFirst()})return
        db.beginTransactionNonExclusive()
        try{
            db.execSQL("CREATE TABLE IF NOT EXISTS $FRONTIER(singleton INTEGER PRIMARY KEY,last_row INTEGER NOT NULL,complete INTEGER NOT NULL)")
            db.execSQL("INSERT OR IGNORE INTO $FRONTIER VALUES(1,0,0)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS $ENTITIES(k TEXT PRIMARY KEY,module TEXT NOT NULL,name TEXT NOT NULL,
                folded TEXT NOT NULL,aliases TEXT NOT NULL,handle TEXT NOT NULL,platform TEXT NOT NULL,
                artist TEXT NOT NULL,bindings TEXT NOT NULL,source TEXT NOT NULL,latest INTEGER NOT NULL)""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nexus_people_order ON $ENTITIES(module,platform,folded,k)")
            db.execSQL("CREATE INDEX IF NOT EXISTS nexus_people_module ON $ENTITIES(module,folded,k)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS $REFERENCES(k TEXT NOT NULL,work TEXT NOT NULL,source TEXT NOT NULL,
                seq INTEGER NOT NULL,cohort TEXT NOT NULL,complete INTEGER NOT NULL,PRIMARY KEY(k,work)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nexus_people_work ON $REFERENCES(work,k)")
            db.execSQL("CREATE INDEX IF NOT EXISTS nexus_people_strip ON $REFERENCES(k,seq DESC,cohort)")
            db.execSQL("CREATE INDEX IF NOT EXISTS nexus_people_website ON $REFERENCES(k,source,seq DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS nexus_people_cohorts ON $REFERENCES(k,cohort,seq DESC)")
            db.execSQL("CREATE TABLE IF NOT EXISTS $DIRTY(seq INTEGER PRIMARY KEY AUTOINCREMENT,work TEXT UNIQUE NOT NULL)")
            fun dirty(row:String,field:String)="INSERT OR REPLACE INTO $DIRTY(work) SELECT $row.$field WHERE EXISTS(SELECT 1 FROM works WHERE id=$row.$field AND module IN $MODULES);"
            db.execSQL("CREATE TRIGGER IF NOT EXISTS nexus_people_work_insert AFTER INSERT ON works WHEN NEW.module IN $MODULES BEGIN "+dirty("NEW","id")+" END")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nexus_people_work_update AFTER UPDATE OF module,source_id,title,metadata,kind,inventory,identity,edition ON works
                WHEN OLD.module IN $MODULES OR NEW.module IN $MODULES BEGIN INSERT OR REPLACE INTO $DIRTY(work) VALUES(NEW.id); END""")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nexus_people_work_delete AFTER DELETE ON works WHEN OLD.module IN $MODULES
                BEGIN INSERT OR REPLACE INTO $DIRTY(work) VALUES(OLD.id); END""")
            for(table in listOf("members","observed_originals")){
                for((event,row) in listOf("INSERT" to "NEW","DELETE" to "OLD")){
                    val label=event.lowercase()
                    db.execSQL("CREATE TRIGGER IF NOT EXISTS nexus_people_${table}_$label AFTER $event ON $table BEGIN "+dirty(row,"work_id")+" END")
                }
                val fields=if(table=="members")"active,version,sha,bytes,removed"else "version,sha,bytes"
                db.execSQL("CREATE TRIGGER IF NOT EXISTS nexus_people_${table}_update AFTER UPDATE OF $fields ON $table BEGIN "+
                    dirty("OLD","work_id")+dirty("NEW","work_id")+" END")
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }

    private fun update(store:NexusDownloadV11Store,db:SQLiteDatabase,id:String){
        val oldKeys=db.rawQuery("SELECT k FROM $REFERENCES WHERE work=?",arrayOf(id)).use{r->buildSet{while(r.moveToNext())add(r.getString(0))}}
        db.delete(REFERENCES,"work=?",arrayOf(id))
        val current=store.work(id)
        val sequence=db.rawQuery("SELECT rowid FROM works WHERE id=?",arrayOf(id)).use{r->if(r.moveToFirst())r.getLong(0)else 0L}
        if(current!=null&&sequence>0L&&current.module in setOf("Artworks","Cosplays","Porn","Audio")&&current.members.isNotEmpty()){
            val meta=runCatching{JSONObject(current.metadata)}.getOrDefault(JSONObject())
            val unusable=meta.optBoolean("searchCandidate")||meta.optString("resolvedTo").isNotBlank()||
                current.kind.lowercase() in setOf("paid-only","access-conflict","preview","trailer","sample","thumbnail","excerpt","clip","unknown","descriptor-pending")
            if(!unusable){
                val persons=NexusDownloadPeopleIdentity.identities(current.module,current.sourceId,current.metadata)
                if(persons.isNotEmpty()){
                    val (complete,cohort)=store.peopleWorkProof(current)
                    for(person in persons){
                        if(current.module=="Porn"&&!complete)continue // a preview is never a complete model work
                        val name=NexusDownloadPeopleIdentity.fold(person.name)
                        val aliases=listOf(person.name,person.handle,person.artistId.orEmpty()).filter{it.isNotBlank()}
                            .map(NexusDownloadPeopleIdentity::fold).distinct().joinToString("\u0001")
                        db.execSQL("""INSERT INTO $ENTITIES VALUES(?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(k) DO UPDATE SET
                            aliases=CASE WHEN instr($ENTITIES.aliases,excluded.aliases)>0 THEN $ENTITIES.aliases ELSE $ENTITIES.aliases||char(1)||excluded.aliases END,
                            name=CASE WHEN excluded.latest>=$ENTITIES.latest THEN excluded.name ELSE $ENTITIES.name END,
                            folded=CASE WHEN excluded.latest>=$ENTITIES.latest THEN excluded.folded ELSE $ENTITIES.folded END,
                            handle=CASE WHEN excluded.latest>=$ENTITIES.latest THEN excluded.handle ELSE $ENTITIES.handle END,
                            source=CASE WHEN excluded.latest>=$ENTITIES.latest THEN excluded.source ELSE $ENTITIES.source END,
                            latest=MAX($ENTITIES.latest,excluded.latest)""",
                            arrayOf(person.key,person.module,person.name,name,aliases,person.handle,person.platform.orEmpty(),
                                person.artistId.orEmpty(),person.bindings?.toString()?:"[]",person.sourceId.orEmpty(),sequence))
                        db.execSQL("INSERT INTO $REFERENCES VALUES(?,?,?,?,?,?)",
                            arrayOf(person.key,id,current.sourceId,sequence,cohort,if(complete)1 else 0))
                    }
                }
            }
        }
        for(k in oldKeys)db.execSQL("DELETE FROM $ENTITIES WHERE k=? AND NOT EXISTS(SELECT 1 FROM $REFERENCES WHERE k=?)",arrayOf(k,k))
    }

    @Synchronized fun advance(context:Context):Advance=NexusDownloadV11Store(context).use{store->
        val db=store.peopleDatabase();install(db)
        db.beginTransactionNonExclusive()
        try{
            val frontier=db.rawQuery("SELECT last_row,complete FROM $FRONTIER WHERE singleton=1",null).use{r->
                check(r.moveToFirst());r.getLong(0) to (r.getInt(1)!=0)}
            val seed=if(frontier.second)emptyList()else db.rawQuery(
                "SELECT rowid,id FROM works WHERE rowid>? AND module IN $MODULES ORDER BY rowid LIMIT ?",
                arrayOf(frontier.first.toString(),(BATCH/2).toString())).use{r->buildList{while(r.moveToNext())add(r.getLong(0) to r.getString(1))}}
            val dirty=db.rawQuery("SELECT work FROM $DIRTY ORDER BY seq LIMIT ?",arrayOf((BATCH-seed.size).toString())).use{r->
                buildList{while(r.moveToNext())add(r.getString(0))}}
            val keys=(seed.map{it.second}+dirty).distinct()
            for(id in keys){
                if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Person catalogue interrupted")
                update(store,db,id)
                db.delete(DIRTY,"work=?",arrayOf(id))
            }
            val complete=frontier.second||seed.size<BATCH/2
            db.execSQL("UPDATE $FRONTIER SET last_row=?,complete=? WHERE singleton=1",
                arrayOf(seed.lastOrNull()?.first?:frontier.first,if(complete)1 else 0))
            val more=!complete||db.rawQuery("SELECT 1 FROM $DIRTY LIMIT 1",null).use{it.moveToFirst()}
            db.setTransactionSuccessful()
            Advance(keys.size,more)
        }finally{db.endTransaction()}
    }

    fun artSource(context:Context,website:String?,platform:String?):NexusDownloadV11Contract.Source?{
        if(platform !in setOf("Pixiv","X"))return null
        return NexusDownloadV11Store(context).use{store->
            store.sources("Artworks").firstOrNull{(website==null||it.id==website)&&NexusDownloadRoutes.sourceView(it)==platform}
        }
    }
    fun rosterPerson(source:NexusDownloadV11Contract.Source,platform:String,row:NexusDownloadV11ArtCatalogue.Artist):NexusDownloadPerson?{
        val display=row.metadata.optString("displayName").ifBlank{row.handle}
        val handle=if(platform=="Pixiv")row.id else row.handle
        return NexusDownloadPeopleIdentity.artist("Artworks",platform,row.id,display,handle,source.id,true,
            row.metadata.optString("image").takeIf{it.isNotBlank()},row.metadata.optJSONArray("verifiedProfileLinks"))
    }
    private fun followed(store:NexusDownloadV11Store,person:NexusDownloadPerson):Boolean{
        if(person.platform in setOf("Pixiv","X")){
            // This branch is supplemented by the complete account roster
            // in the actual screen, never a work's old followed flag.
            return false
        }
        return store.objectives(person.module).any{it.enabled&&it.action==NexusDownloadV11SubjectPolicy.MONITOR&&it.id==person.objectiveId}
    }
    private fun person(row:android.database.Cursor,source:String?):NexusDownloadPerson=
        NexusDownloadPerson(row.getString(1),row.getString(0),row.getString(2),row.getString(3),
            source?:row.getString(7).takeIf{it.isNotBlank()},row.getString(4).takeIf{it.isNotBlank()},
            row.getString(5).takeIf{it.isNotBlank()},runCatching{JSONArray(row.getString(6))}.getOrNull())

    fun page(context:Context,module:String,website:String?,platform:String?,query:String,after:PersonCursor?,limit:Int=40):Page=
        NexusDownloadV11Store(context).use{store->
            val db=store.peopleDatabase();install(db)
            val where=mutableListOf("e.module=?")
            val args=mutableListOf(module)
            if(module=="Artworks"&&!platform.isNullOrBlank()){where+="e.platform=?";args+=platform}
            if(website!=null){where+="EXISTS(SELECT 1 FROM $REFERENCES r WHERE r.k=e.k AND r.source=?)";args+=website}
            val term=NexusDownloadPeopleIdentity.fold(query)
            if(term.isNotBlank()){where+="instr(e.aliases,?)>0";args+=term}
            if(after!=null){where+="(e.folded>? OR e.folded=? AND e.k>?)";args+=listOf(after.name,after.name,after.key)}
            args+=(limit+1).toString()
            val rows=db.rawQuery("SELECT e.k,e.module,e.name,e.handle,e.platform,e.artist,e.bindings,e.source,e.folded FROM $ENTITIES e WHERE "+
                where.joinToString(" AND ")+" ORDER BY e.folded,e.k LIMIT ?",args.toTypedArray()).use{r->
                buildList{while(r.moveToNext())add(person(r,website) to PersonCursor(r.getString(8),r.getString(0)))}}
            val active=store.objectives(module).filter{it.enabled&&it.action==NexusDownloadV11SubjectPolicy.MONITOR}.mapTo(hashSetOf()){it.id}
            Page(rows.take(limit).map{(p,_)->p.copy(followed=p.objectiveId in active)},if(rows.size>limit)rows[limit-1].second else null)
        }

    fun current(context:Context,selected:NexusDownloadPerson,website:String?):NexusDownloadPerson{
        NexusDownloadV11Store(context).use{store->
            val db=store.peopleDatabase();install(db)
            val observed=db.rawQuery("SELECT k,module,name,handle,platform,artist,bindings,source FROM $ENTITIES WHERE k=?",arrayOf(selected.key)).use{r->
                if(r.moveToFirst())person(r,website)else null}
            val retained=(observed?:selected).let{p->if(selected.module=="Artworks"&&selected.sourceId!=null&&website==null)
                p.copy(sourceId=selected.sourceId)else p}
            if(retained.platform in setOf("Pixiv","X")&&retained.artistId!=null){
                val source=artSource(context,retained.sourceId,retained.platform)?:return retained.copy(followed=false)
                val head=NexusDownloadV11Artworks.artistSnapshot(context,source)?:return retained.copy(followed=false)
                val row=NexusDownloadV11ArtCatalogue(context).use{it.artistById(source.id,head.account,head.revision,retained.artistId)}
                if(row!=null)return rosterPerson(source,checkNotNull(retained.platform),row)?:retained.copy(followed=true)
                return retained.copy(followed=false)
            }
            return retained.copy(followed=followed(store,retained))
        }
    }

    fun works(context:Context,person:NexusDownloadPerson,website:String?,after:Long?,limit:Int=20):WorkPage=
        NexusDownloadV11Store(context).use{store->
            val db=store.peopleDatabase();install(db)
            val source=website?.takeIf{it.isNotBlank()}
            val args=mutableListOf(person.key)
            val site=if(source==null)""else " AND r.source=?".also{args+=source}
            // A stable newest representative per proven equivalent full
            // cohort; distinct unresolved works/variants stay independent.
            val sameSite=if(source==null)""else " AND other.source=r.source"
            val cursor=if(after==null)""else " AND r.seq<?".also{args+=after.toString()}
            args+=(limit+1).toString()
            val rows=db.rawQuery("""SELECT r.work,r.seq FROM $REFERENCES r JOIN works w ON w.id=r.work
                WHERE r.k=?$site$cursor AND NOT EXISTS(SELECT 1 FROM $REFERENCES other
                    WHERE other.k=r.k AND other.cohort=r.cohort$sameSite AND other.seq>r.seq)
                ORDER BY r.seq DESC LIMIT ?""".trimIndent(),args.toTypedArray()).use{r->
                buildList{while(r.moveToNext())add(r.getString(0) to r.getLong(1))}}
            WorkPage(rows.take(limit).mapNotNull{(id,_)->store.work(id)},if(rows.size>limit)rows[limit-1].second else null)
        }

    fun unboundMusic(context:Context,website:String?,after:Long?,limit:Int=30):WorkPage=
        NexusDownloadV11Store(context).use{store->
            val db=store.peopleDatabase();install(db)
            val args=mutableListOf<String>()
            val site=if(website.isNullOrBlank())""else " AND w.source_id=?".also{args+=website}
            val cursor=if(after==null)""else " AND w.rowid<?".also{args+=after.toString()}
            args+=(limit+1).toString()
            val rows=db.rawQuery("""SELECT w.id,w.rowid FROM works w WHERE w.module='Audio'$site$cursor
                AND json_extract(CASE WHEN json_valid(w.metadata) THEN w.metadata ELSE '{}' END,'$.audioFormat')='music'
                AND w.kind NOT IN ('paid-only','access-conflict','preview','trailer','sample','thumbnail','excerpt','clip','unknown','descriptor-pending')
                AND NOT EXISTS(SELECT 1 FROM $REFERENCES r WHERE r.work=w.id)
                AND EXISTS(SELECT 1 FROM members m WHERE m.work_id=w.id AND m.active=1)
                ORDER BY w.rowid DESC LIMIT ?""".trimIndent(),args.toTypedArray()).use{r->
                buildList{while(r.moveToNext())add(r.getString(0) to r.getLong(1))}}
            WorkPage(rows.take(limit).mapNotNull{(id,_)->store.work(id)},if(rows.size>limit)rows[limit-1].second else null)
        }

    fun counts(context:Context,person:NexusDownloadPerson,website:String?):Counts=
        NexusDownloadV11Store(context).use{store->
            val db=store.peopleDatabase();install(db)
            val args=mutableListOf(person.key)
            val source=if(website.isNullOrBlank())""else " AND r.source=?".also{args+=website}
            // Same exact member receipt conditions as Store.status. Each
            // matched complete cohort is counted once, including mirrors.
            db.rawQuery("""SELECT COUNT(DISTINCT r.cohort),COUNT(DISTINCT CASE WHEN w.removed=0 AND
                NOT EXISTS(SELECT 1 FROM members m LEFT JOIN observed_originals a ON a.work_id=m.work_id AND a.member_id=m.id AND a.version=m.version
                    LEFT JOIN removed_originals rem ON rem.sha=COALESCE(m.sha,a.sha) AND rem.bytes=COALESCE(m.bytes,a.bytes)
                    WHERE m.work_id=w.id AND m.active=1 AND (m.removed<>0 OR rem.sha IS NOT NULL OR
                        NOT EXISTS(SELECT 1 FROM bindings b WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version) OR
                        EXISTS(SELECT 1 FROM bindings b JOIN objects o ON o.id=b.object_id WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version AND o.valid=0)))
                THEN r.cohort END)
                FROM $REFERENCES r JOIN works w ON w.id=r.work WHERE r.k=?$source AND r.complete=1 AND w.inventory=1
                AND EXISTS(SELECT 1 FROM members m WHERE m.work_id=w.id AND m.active=1)""".trimIndent(),
                args.toTypedArray()).use{r->r.moveToFirst();Counts(r.getLong(0),r.getLong(1))}
        }

    /** Direct navigation from typed work facts may precede the local
     * derived index. Consult exact retained work metadata, never a name
     * or unverified display alias as a person identity. */
    fun find(context:Context,module:String,key:String,name:String):NexusDownloadPerson?=NexusDownloadV11Store(context).use{store->
        if(module !in setOf("Artworks","Cosplays","Porn","Audio"))return@use null
        val normalized=if(key.startsWith("person-profile:")||key.startsWith("publisher-person-id:"))"person:"+module+":"+key else key
        if(!normalized.startsWith("person:"+module+":")&&!normalized.startsWith("artist:"))return@use null
        val db=store.peopleDatabase();install(db)
        val indexed=db.rawQuery("SELECT k,module,name,handle,platform,artist,bindings,source FROM $ENTITIES WHERE k=? AND module=?",
            arrayOf(normalized,module)).use{r->if(r.moveToFirst())person(r,null)else null}
        if(indexed!=null)return@use current(context,indexed,null)
        val fact=normalized.removePrefix("person:"+module+":").takeIf{it.matches(Regex("(?:person-profile|publisher-person-id):[a-f0-9]{64}"))}
        val artist=normalized.takeIf{module=="Artworks"&&it.matches(Regex("artist:(?:Pixiv|X):[1-9][0-9]*"))}
        val where=if(fact!=null)"instr(metadata,?)>0" else if(artist!=null)
            "json_extract(CASE WHEN json_valid(metadata) THEN metadata ELSE '{}' END,'$.artistId')=?" else return@use null
        val needle=fact?:artist!!.substringAfterLast(':')
        db.rawQuery("SELECT source_id,metadata FROM works WHERE module=? AND "+where,arrayOf(module,needle)).use{r->
            while(r.moveToNext()){
                if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Person lookup interrupted")
                val actual=NexusDownloadPeopleIdentity.identities(module,r.getString(0),r.getString(1)).singleOrNull{it.key==normalized}
                if(actual!=null)return@use current(context,actual,null)
            }
            null
        }
    }

    /** Direct media -> exact person is offered only for one unambiguous
     * known identity. Never route a namesake search as the selected profile. */
    fun personForWork(context:Context,workId:String):NexusDownloadPerson?=NexusDownloadV11Store(context).use{store->
        val work=store.work(workId)?:return@use null
        NexusDownloadPeopleIdentity.identities(work.module,work.sourceId,work.metadata).singleOrNull()
    }
}
