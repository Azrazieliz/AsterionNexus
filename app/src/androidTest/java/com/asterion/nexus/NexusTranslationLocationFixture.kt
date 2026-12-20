package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.openlocal.office.core.FgTeraboxDocumentsProvider as TeraBox

internal object NexusTranslationLocationFixture {
    private fun coverage(){
        SQLiteDatabase.create(null).use{db->
            db.execSQL("ATTACH DATABASE ':memory:' AS registry")
            db.setCustomScalarFunction("nexus_fold_name"){com.openlocal.office.core.FgFilenameSearch.fold(it)}
            db.execSQL("CREATE TABLE registry.originals(sha256 TEXT PRIMARY KEY,mime TEXT,byte_length INTEGER)")
            db.execSQL("""CREATE TABLE registry.locations(id INTEGER PRIMARY KEY,sha256 TEXT,display_name TEXT,
                source_kind TEXT DEFAULT 'local',account_key TEXT DEFAULT 'device')""")
            for(key in "abcdefghi"){
                val mime=if(key=='f')"audio/aac" else "text/plain"
                db.execSQL("INSERT INTO registry.originals VALUES(?,?,4096)",arrayOf(key.toString(),mime))
            }
            db.execSQL("""INSERT INTO registry.locations(id,sha256,display_name) VALUES
                (1,'a','Earlier'),(2,'a','Ｔｏｋｙｏ Stories'),(3,'b','Working'),(4,'c','Unrecorded'),
                (5,'d','Lost projection'),(6,'e','Different copy'),(7,'f','Audio'),(8,'g','Twin'),
                (9,'g','Twin'),(10,'h','OCR'),(11,'i','Pending')""")
            db.execSQL("""CREATE TABLE books(sha TEXT PRIMARY KEY,source_location INTEGER,title TEXT,state TEXT,
                next_chapter INTEGER,chapter_count INTEGER)""")
            db.execSQL("""INSERT INTO books VALUES('a',2,'Chosen','complete',1,1),('b',3,'Working','running',1,2),
                ('d',5,'Lost projection','complete',1,1),('e',99,'Original','complete',1,1),
                ('g',NULL,'Twin','complete',1,1),('h',10,'OCR','partial',1,1),('i',11,'Pending','complete',1,1)""")
            db.execSQL("""CREATE TABLE chapters(rowid INTEGER PRIMARY KEY,sha TEXT,chapter INTEGER,coverage TEXT,
                characters INTEGER,cjk_ready INTEGER)""")
            db.execSQL("""INSERT INTO chapters VALUES(1,'a',0,'native_text',5,1),(2,'d',0,'native_text',5,1),
                (3,'i',0,'native_text',5,0)""")
            db.execSQL("CREATE VIRTUAL TABLE book_text USING fts4(body)")
            db.execSQL("INSERT INTO book_text(docid,body) VALUES(1,'ready'),(3,'ready')")
            db.execSQL("CREATE TABLE book_plain_pending(right_id INTEGER PRIMARY KEY)")
            fun page(filter:NexusBookCoverage.Filter=NexusBookCoverage.Filter.ALL,query:String="",
                     key:Long=0L,newer:Boolean=false,limit:Int=12)=
                NexusBookCoverage.page(db,filter,query,key,newer,limit,android.os.CancellationSignal())
            val all=page()
            check(all.totals==NexusBookCoverage.Totals(8,1,2,2,1))
            check(all.rows.size==8&&all.rows.none{it.sha=="f"})
            check(page(query="stories TOKYO").rows.single().location==2L)
            check(page(query="Earlier").rows.isEmpty()&&page(query="Different copy").rows.isEmpty())
            val gaps=page(NexusBookCoverage.Filter.GAPS).rows
            check(gaps.map{it.sha}.toSet()==setOf("c","d","e","g","h"))
            check(gaps.single{it.sha=="d"}.state=="partial")
            check(gaps.filter{it.sha in setOf("g","e")}.all{it.location==0L})
            check(page(NexusBookCoverage.Filter.NOT_QUEUED).rows.single().sha=="c")
            val first=page(limit=2)
            val later=page(key=first.rows.last().key,limit=2)
            check(first.older&&later.newer&&later.rows.none{it in first.rows})
            check(page(key=later.rows.first().key,newer=true,limit=2).rows==first.rows)
        }
    }

    private fun pauseOwnership(context:Context){
        SQLiteDatabase.create(null).use{db->
            // Exact pre-generation row, including a running part's retained
            // model and lease. The additive upgrade does not disturb them.
            db.execSQL("""CREATE TABLE jobs(sha TEXT PRIMARY KEY,mime TEXT,language TEXT,state TEXT,
                next INTEGER,total INTEGER,model TEXT,output TEXT,updated INTEGER,run_token TEXT,source_location INTEGER,error TEXT)""")
            db.execSQL("INSERT INTO jobs VALUES('book','text/plain','ja','running',1,5,'model',NULL,0,'part-1',4,'Will resume')")
            db.execSQL("INSERT INTO jobs VALUES('sibling','text/plain','ko','queued',0,0,NULL,NULL,0,NULL,5,NULL)")
            NexusTranslationQueue.DB(context).use{it.onUpgrade(db,16,17)}
            fun read(sha:String="book")=checkNotNull(NexusTranslationQueue.cursorState(db,sha))
            val observed=read()
            check(observed.next==1 && observed.model=="model" && observed.lease=="part-1")
            db.execSQL("UPDATE jobs SET state='queued',next=2,run_token=NULL WHERE sha='book'")
            check(read().generation==observed.generation)
            db.execSQL("UPDATE jobs SET state='running',run_token='part-2' WHERE sha='book'")
            check(NexusTranslationQueue.pauseCurrent(db,"book",4L,observed))
            val saved=read()
            check(saved.state=="paused" && saved.next==2 && saved.total==5 &&
                saved.lease==null && saved.model=="model" && read("sibling").state=="queued")
            check(db.rawQuery("SELECT error FROM jobs WHERE sha='book'",null).use{it.moveToFirst() && it.isNull(0)})

            db.execSQL("UPDATE jobs SET state='queued' WHERE sha='book'")
            val resumed=read()
            check(resumed.generation>observed.generation)
            check(!NexusTranslationQueue.pauseCurrent(db,"book",4L,observed))
            db.execSQL("UPDATE jobs SET state='draft_verified',next=5,output='draft' WHERE sha='book'")
            check(!NexusTranslationQueue.pauseCurrent(db,"book",4L,resumed) && read().output=="draft")
            db.execSQL("UPDATE jobs SET state='queued',next=0,total=0,model=NULL,output=NULL WHERE sha='book'")
            check(!NexusTranslationQueue.pauseCurrent(db,"book",4L,resumed))
            db.execSQL("UPDATE jobs SET source_location=6 WHERE sha='book'")
            check(!NexusTranslationQueue.pauseCurrent(db,"book",4L,read().copy(location=4)))

            db.execSQL("INSERT INTO jobs VALUES('legacy','text/plain','ja','queued',0,0,NULL,NULL,0,NULL,NULL,NULL,0)")
            val legacy=read("legacy")
            check(legacy.location==0L)
            check(NexusTranslationQueue.pauseCurrent(db,"legacy",8L,legacy))
            check(read("legacy").location==8L && read("legacy").state=="paused")
            db.execSQL("INSERT INTO jobs VALUES('legacy-bound','text/plain','ko','queued',0,0,NULL,NULL,0,NULL,NULL,NULL,0)")
            val pending=read("legacy-bound")
            db.execSQL("UPDATE jobs SET state='running',run_token='worker',source_location=9 WHERE sha='legacy-bound'")
            check(!NexusTranslationQueue.pauseCurrent(db,"legacy-bound",8L,pending))
            check(NexusTranslationQueue.pauseCurrent(db,"legacy-bound",9L,pending))

            // Cancellation follows a moving part of the same edition, but
            // cannot displace a newly started job or a finished draft.
            db.execSQL("INSERT INTO jobs VALUES('stop','text/plain','ja','running',2,7,'rev-a','prior',1,'lease-a',8,NULL,0)")
            db.execSQL("INSERT INTO jobs VALUES('issued','text/plain','ja','draft_verified',7,7,'rev','draft',2,NULL,7,NULL,0)")
            val issued=read("issued")
            val first=read("stop")
            fun cancel(view:NexusTranslationQueue.CursorState,location:Long=8L,mime:String="text/plain")=
                NexusTranslationQueue.cancelCurrent(db,"stop",location,mime,view)
            check(!cancel(first,9L) && !cancel(first,mime="application/epub+zip"))
            check(!cancel(first.copy(generation=first.generation+1)) && !cancel(first.copy(language="ko")))
            check(!cancel(first.copy(model=null)) && !cancel(first.copy(output=null)) && read("stop")==first)
            db.execSQL("UPDATE jobs SET state='queued',next=3,run_token=NULL WHERE sha='stop'")
            db.execSQL("UPDATE jobs SET state='running',run_token='lease-b' WHERE sha='stop'")
            check(cancel(first))
            val ended=read("stop")
            check(ended==first.copy(state="cancelled",next=3,lease=null))
            check(!NexusTranslationQueue.canCancel(ended) && !cancel(first))
            db.execSQL("UPDATE jobs SET state='queued' WHERE sha='stop' AND state='running' AND run_token='lease-b'")
            check(read("stop")==ended && read("issued")==issued)
            check(!db.rawQuery("SELECT 1 FROM jobs WHERE "+NexusTranslationQueue.RESUME_CURSOR,
                arrayOf("stop","text/plain","ja","3","rev-a","8")).use{it.moveToFirst()})
            db.execSQL("UPDATE jobs SET state='queued' WHERE sha='stop'")
            val fresh=read("stop")
            check(fresh.generation>first.generation && !cancel(first) && read("stop")==fresh)
            db.execSQL("UPDATE jobs SET state='draft_verified',output='new',next=7 WHERE sha='stop'")
            check(!cancel(fresh) && read("stop").output=="new")
            val paused=read("legacy-bound")
            check(NexusTranslationQueue.cancelCurrent(db,"legacy-bound",9L,"text/plain",paused))
            check(read("legacy-bound").state=="cancelled" && read("legacy").state=="paused")
            db.execSQL("UPDATE jobs SET state='waiting_remote' WHERE sha='sibling'")
            check(NexusTranslationQueue.cancelCurrent(db,"sibling",5L,"text/plain",read("sibling")))
            check(read("sibling").state=="cancelled" && read("issued")==issued)

            // An old Resume button must not restart a second pause, even
            // when the book, location, state and saved part are unchanged.
            db.execSQL("INSERT INTO jobs VALUES('resume','text/plain','ja','paused',2,5,'model','prior',1,NULL,4,'Paused',0)")
            val staleResume=read("resume")
            db.execSQL("UPDATE jobs SET state='queued' WHERE sha='resume'")
            db.execSQL("UPDATE jobs SET state='paused' WHERE sha='resume'")
            val allowed=read("resume")
            check(allowed==staleResume.copy(generation=staleResume.generation+1))
            fun resume(view:NexusTranslationQueue.CursorState,location:Long=4L,mime:String="text/plain")=
                NexusTranslationQueue.retryCurrent(db,"resume",location,mime,view)
            check(!resume(staleResume) && !resume(allowed,9L) &&
                !resume(allowed,mime="application/epub+zip") && read("resume")==allowed)
            check(resume(allowed))
            check(read("resume")==allowed.copy(state="queued",generation=allowed.generation+1) && read("issued")==issued)
            check(!resume(allowed))

            db.execSQL("INSERT INTO jobs VALUES('recover','text/plain','ko','waiting_remote',1,3,'model',NULL,2,NULL,NULL,'Offline',0)")
            val unbound=read("recover")
            check(NexusTranslationQueue.retryCurrent(db,"recover",9L,"text/plain",unbound))
            check(read("recover")==unbound.copy(state="queued",location=9L,generation=1L))
            check(!NexusTranslationQueue.retryCurrent(db,"recover",10L,"text/plain",unbound))
        }
    }

    private fun cloudBookSelection(){
        val scope="11223344-5566-7788-99aa-bbccddeeff00"
        val path="/Books/Original.epub"
        val checksum="a".repeat(32)
        val clock=1_755_123_456L
        fun revision(uri:android.net.Uri)=NexusCloudActions.selectedBookRevision(uri)
        check(revision(TeraBox.uriForAccount(scope,path,4096L))==null)
        check(revision(TeraBox.uriForAccountVersion(scope,path,4096L,"51",0L,checksum))==null)
        check(revision(TeraBox.uriForAccountVersion(scope,path,0L,"51",clock,checksum))==null)
        check(revision(TeraBox.folderUriForAccount(scope,"/Books"))==null)
        val selected=checkNotNull(revision(TeraBox.uriForAccountVersion(scope,path,4096L,"51",clock,checksum)))
        check(selected.path==path&&selected.objectId==51L&&selected.size==4096L&&
            selected.modified==clock*1000L&&selected.md5==checksum)
        val metadata=org.json.JSONObject().put("path",path).put("isdir",0).put("fs_id","51")
            .put("size",4096L).put("server_mtime",clock).put("md5",checksum)
        selected.requireDetails(metadata)
        // The size and path did not change; neither object replacement nor
        // a different checksum may be accepted for this selected book.
        metadata.put("fs_id","52")
        check(runCatching{selected.requireDetails(metadata)}.isFailure)
        metadata.put("fs_id","51").put("md5","b".repeat(32))
        check(runCatching{selected.requireDetails(metadata)}.isFailure)
    }

    fun checkAliases(context:Context){
        cloudBookSelection()
        NexusProcessingScratchFixture.checkLeases(context)
        pauseOwnership(context)
        coverage()
        // Use the upgrade callback only on this private in-memory fixture,
        // never the application's actual translation database.
        SQLiteDatabase.create(null).use{db->
            NexusProseReview.install(db)
            db.execSQL("INSERT INTO prose_segments VALUES('r',0,0,'word/document.xml','old','雨','Rain')")
            db.execSQL("INSERT INTO prose_decisions(run,draft,address,decision,created) VALUES('r','d','old','reviewed',1)")
            NexusTranslationQueue.DB(context).use{it.onUpgrade(db,15,16)}
            db.rawQuery("""SELECT word_block,word_extent,english,decision FROM prose_segments
                JOIN prose_decisions USING(run,address)""",null).use{
                check(it.moveToFirst()&&it.isNull(0)&&it.isNull(1)&&it.getString(2)=="Rain"&&it.getString(3)=="reviewed")
            }
            db.execSQL("INSERT INTO prose_segments VALUES('r',0,1,'word/document.xml','new','雨','Rain',36,37)")
            db.rawQuery("""SELECT address FROM prose_segments WHERE run='r' AND word_extent=37
                AND word_block>=36 AND word_block<37""",null).use{
                check(it.moveToFirst()&&it.getString(0)=="new"&&!it.moveToNext())
            }
            check(runCatching{db.execSQL("UPDATE prose_segments SET word_block=37 WHERE address='new'")}.isFailure)
            check(runCatching{db.execSQL("UPDATE prose_segments SET member='word/comments.xml' WHERE address='new'")}.isFailure)
        }
        SQLiteDatabase.create(null).use{db->
            db.execSQL("CREATE TABLE jobs(sha TEXT PRIMARY KEY,model TEXT,next INTEGER,run_token TEXT)")
            db.execSQL("INSERT INTO jobs VALUES('x','model',9,'worker')")
            NexusProseReview.install(db)
            NexusTranslationQueue.DB(context).use{helper->helper.onUpgrade(db,14,16)}
            db.rawQuery("SELECT source_location,next,run_token,model FROM jobs WHERE sha='x'",null).use{
                check(it.moveToFirst() && it.isNull(0) && it.getInt(1)==9 &&
                    it.getString(2)=="worker" && it.getString(3)=="model")
            }
            check(runCatching{db.execSQL("UPDATE jobs SET source_location=0")}.isFailure)
            db.beginTransactionNonExclusive()
            try{
                val issued=NexusTranslationQueue.Locations(2,7)
                NexusTranslationQueue.retainLocations(db,"x","rev","draft",issued)
                NexusTranslationQueue.retainLocations(db,"x","rev","draft",issued)
                check(runCatching{NexusTranslationQueue.retainLocations(db,"x","rev","draft",issued.copy(source=1))}.isFailure)
                check(NexusTranslationQueue.locations(db,"x","rev","draft")==issued)
                check(NexusTranslationQueue.locations(db,"x","older","draft")==null)
            }finally{db.endTransaction()}
            check(NexusTranslationQueue.locations(db,"x","rev","draft")==null)
            db.setCustomScalarFunction("nexus_fold_name"){com.openlocal.office.core.FgFilenameSearch.fold(it)}
            db.execSQL("CREATE TABLE locations(id INTEGER PRIMARY KEY,sha256 TEXT,display_name TEXT,"+
                "source_kind TEXT DEFAULT 'local',account_key TEXT DEFAULT 'device')")
            db.execSQL("INSERT INTO locations(id,sha256,display_name) VALUES(1,'x','Earlier'),(2,'x','Chosen'),(3,'y','Legacy')")
            check(NexusBookIndex.legacySource(db,"x","unknown")==0L)
            check(NexusBookIndex.legacySource(db,"x","Chosen")==2L)
            check(NexusBookIndex.legacySource(db,"y","unknown")==3L)
            val rows=listOf("x" to 2L,"y" to 0L)
            fun find(query:String)=NexusTranslationBrowser.sourceTitles(db,rows,query)
            check(find("")==mapOf("x" to (2L to "Chosen"),"y" to (3L to "Legacy")))
            check(find("Earlier").isEmpty())
            check(find("chosen")["x"]==(2L to "Chosen"))
            check(NexusTranslationCopies.soleId(db,"x")==0L && NexusTranslationCopies.soleId(db,"y")==3L)
            db.execSQL("INSERT INTO locations(id,sha256,display_name) VALUES(4,'y','Alternate')")
            check(find("Alternate").isEmpty() && find("Legacy").isEmpty() && "y" !in find(""))
            check(NexusTranslationCopies.soleId(db,"y")==0L)
            repeat(16){db.execSQL("INSERT INTO locations(id,sha256,display_name) VALUES(?,'y','Copy')",arrayOf(10L+it))}
            val first=NexusTranslationCopies.choices(db,"y",0L)
            val second=NexusTranslationCopies.choices(db,"y",first[11].id)
            check(first.size==13 && second.size==6 && first.last().id==second.first().id)
            check(NexusTranslationCopies.choices(db,"y",-second.first().id).reversed()==first.take(12))
            db.execSQL("UPDATE locations SET display_name='ÉTOILE－２.epub' WHERE id=2")
            check(find("e\u0301toile 2")["x"]?.first==2L)
            check(find("%").isEmpty())
            db.execSQL("DELETE FROM locations WHERE id=2")
            check("x" !in find(""))
            db.execSQL("INSERT INTO locations(id,sha256,display_name) VALUES(2,'z','Chosen')")
            check("x" !in find("Chosen"))
        }
        SQLiteDatabase.create(null).use{db->
            NexusTranslationQueue.DB(context).use{it.onCreate(db)}
            db.beginTransaction()
            try{
                db.execSQL("INSERT INTO jobs(sha,mime,language,state,updated) VALUES('legacy','text/plain','ko','queued',3)")
                NexusTranslationCopies.retain(db,"legacy",8L)
                NexusTranslationCopies.retain(db,"legacy",8L)
                check(runCatching{NexusTranslationCopies.retain(db,"legacy",9L)}.isFailure)
                check(db.rawQuery("SELECT source_location,state FROM jobs WHERE sha='legacy'",null).use{
                    it.moveToFirst() && it.getLong(0)==8L && it.getString(1)=="queued"
                })
            }finally{db.endTransaction()}
            db.execSQL("""INSERT INTO jobs(sha,mime,language,state,next,total,model,output,updated,source_location)
                VALUES('book','text/plain','ja','draft_verified',1,1,'rev','draft',1,4)""")
            db.execSQL("INSERT INTO translation_locations VALUES('book','rev','draft',4,8)")
            fun state()=db.rawQuery("SELECT "+NexusTranslationQueue.REVIEW_DECISION+" FROM jobs j",null).use{
                check(it.moveToFirst());it.getString(0)
            }
            check(state()=="review")
            db.execSQL("INSERT INTO prose_editions VALUES('run','draft','book','rev','ja','text/plain','rules',1,1,1)")
            fun accepted(draft:String="draft",location:String="8")=db.rawQuery(
                NexusMediaEditionUpload.ACCEPTED_WORDING,arrayOf(draft,location)).use{it.moveToFirst()}
            db.execSQL("INSERT INTO prose_decisions VALUES(1,'run','draft','one passage','accepted',1)")
            check(state()=="review" && !accepted())
            db.execSQL("INSERT INTO prose_decisions VALUES(2,'run','draft','','accepted',2)")
            check(state()=="wording" && accepted() && !accepted(location="7"))
            db.execSQL("UPDATE jobs SET source_location=5")
            check(state()=="review" && !accepted())
            db.execSQL("UPDATE jobs SET source_location=4")
            db.execSQL("INSERT INTO prose_decisions VALUES(3,'run','draft','','reopened',3)")
            check(state()=="review" && !accepted())
            db.execSQL("UPDATE jobs SET mime='application/vnd.comicbook+zip',output='comic'")
            db.execSQL("INSERT INTO translation_locations VALUES('book','rev','comic',4,9)")
            fun event(id:Int,kind:String,location:Long){
                db.execSQL("INSERT INTO comic_acceptance VALUES(?,'book','comic','rev',-1,?,'chain',1,4,?,1,1)",
                    arrayOf(id,kind,location))
            }
            fun lettered()=db.rawQuery(NexusComicRelease.APPROVED,arrayOf("comic")).use{it.moveToFirst()}
            event(1,"accepted",8L)
            check(state()=="review" && !lettered())
            event(2,"accepted",9L)
            check(state()=="lettering" && !accepted("comic","9") && lettered())
            db.execSQL("UPDATE jobs SET run_token='different'")
            check(!lettered())
            db.execSQL("UPDATE jobs SET run_token=NULL")
            event(3,"reopened",9L)
            check(state()=="review" && !lettered())
            db.execSQL("UPDATE jobs SET state='queued'")
            check(state()=="")
            fun exact()=db.rawQuery("SELECT 1 FROM jobs WHERE "+NexusTranslationQueue.RESUME_CURSOR,
                arrayOf("book","application/vnd.comicbook+zip","ja","1","rev","4")).use{it.moveToFirst()}
            check(exact())
            db.execSQL("UPDATE jobs SET state='paused'")
            check(!exact())
            db.execSQL("UPDATE jobs SET state='queued',run_token='lease'")
            check(!exact())
            db.execSQL("UPDATE jobs SET run_token=NULL,source_location=5")
            check(!exact())
            db.execSQL("UPDATE jobs SET source_location=4,model='new'")
            check(!exact())
            db.execSQL("UPDATE jobs SET model='rev',next=0")
            check(!exact())
        }
        SQLiteDatabase.create(null).use{db->
            db.execSQL("CREATE TABLE originals(sha256 TEXT,byte_length INTEGER,mime TEXT)")
            db.execSQL("CREATE TABLE locations(id INTEGER,sha256 TEXT,display_name TEXT,source_kind TEXT,account_key TEXT,origin_key TEXT)")
            db.execSQL("CREATE TABLE jobs(job_key TEXT,stage TEXT,received INTEGER,error_code TEXT)")
            db.execSQL("CREATE TABLE content_relations(output_sha TEXT,source_sha TEXT,kind TEXT,operation TEXT)")
            val alias="d".repeat(64)
            db.execSQL("INSERT INTO locations VALUES(21,?,'ordinary.txt','device-direct','device','alias')",arrayOf(alias))
            check(NexusRegistry.publicationEdition(db,alias)==0L)
            db.execSQL("INSERT INTO locations VALUES(22,?,'restricted.txt','nexus-translation','device','draft')",arrayOf(alias))
            db.execSQL("INSERT INTO content_relations VALUES(?,?,'translated_from','review')",arrayOf(alias,"e".repeat(64)))
            check(NexusRegistry.publicationEdition(db,alias)==22L)
            db.execSQL("DELETE FROM locations WHERE id=22")
            check(NexusRegistry.publicationEdition(db,alias)==-1L)
            val item=NexusRegistry.Item(41L,"a".repeat(64),"Series.mp4","video/mp4","nexus-assembly","device",512L)
            fun allowed()=NexusMediaEditionUpload.indexedVideo(db,item)
            db.execSQL("INSERT INTO originals VALUES(?,512,'video/mp4')",arrayOf(item.sha256))
            db.execSQL("INSERT INTO locations VALUES(41,?,'Series.mp4','nexus-assembly','device','project')",arrayOf(item.sha256))
            db.execSQL("INSERT INTO jobs VALUES('project','VERIFIED',512,'')")
            db.execSQL("INSERT INTO content_relations VALUES(?,?,'assembled_from',?)",
                arrayOf(item.sha256,"b".repeat(64),NexusOriginalStore.sourceKey("exact-packet-assembly")))
            check(!allowed())
            db.execSQL("UPDATE jobs SET stage='INDEXED'")
            check(allowed())
            db.setCustomScalarFunction("nexus_fold_name"){com.openlocal.office.core.FgFilenameSearch.fold(it)}
            fun history(cursor:Long=0L,query:String="")=NexusSavedEpisodes.page(db,query,cursor,1)
                .map{it.item.locationId}
            check(history()==listOf(41L))
            db.execSQL("INSERT INTO originals VALUES(?,512,'video/mp4')",arrayOf("e".repeat(64)))
            db.execSQL("INSERT INTO locations VALUES(43,?,'Ｆilm.mp4','nexus-video-edit','device','other')",
                arrayOf("e".repeat(64)))
            db.execSQL("INSERT INTO jobs VALUES('other','INDEXED',512,'')")
            db.execSQL("INSERT INTO content_relations VALUES(?,?,'derived_from',?)",
                arrayOf("e".repeat(64),"b".repeat(64),NexusOriginalStore.sourceKey("timeline-export")))
            check(history()==listOf(43L) && history(43L)==listOf(41L) && history(-41L)==listOf(43L))
            val edit=NexusSavedEpisodes.page(db,"film",0L,1).single()
            val one=setOf("b".repeat(64))
            val both=one+"f".repeat(64)
            NexusSavedEpisodes.current(db,edit,one)
            check(runCatching{NexusSavedEpisodes.current(db,edit,both)}.isFailure)
            check(runCatching{NexusSavedEpisodes.current(db,edit,setOf("f".repeat(64)))}.isFailure)
            db.execSQL("UPDATE content_relations SET kind='assembled_from' WHERE output_sha=?",
                arrayOf(edit.item.sha256))
            check(runCatching{NexusSavedEpisodes.current(db,edit,one)}.isFailure)
            check(runCatching{NexusSavedEpisodes.current(db,edit,both)}.isFailure)
            db.execSQL("INSERT INTO content_relations VALUES(?,?,'assembled_from',?)",
                arrayOf(edit.item.sha256,"f".repeat(64),NexusOriginalStore.sourceKey("timeline-export")))
            NexusSavedEpisodes.current(db,edit,both)
            check(history(query="series")==listOf(41L) && history(query="film")==listOf(43L))
            check(history()==listOf(43L) && history(43L)==listOf(41L) && history(-41L)==listOf(43L))
            db.execSQL("UPDATE jobs SET received=511")
            check(!allowed() && history().isEmpty())
            db.execSQL("UPDATE jobs SET received=512")
            db.execSQL("INSERT INTO locations VALUES(42,?,'Series.mp4','nexus-assembly','device','project')",
                arrayOf("c".repeat(64)))
            check(!allowed() && history(query="series").isEmpty())
            db.execSQL("DELETE FROM locations WHERE id=41")
            check(!allowed())
        }
    }
}
