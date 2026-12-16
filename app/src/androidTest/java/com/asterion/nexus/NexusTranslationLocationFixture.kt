package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase

internal object NexusTranslationLocationFixture {
    fun checkAliases(context:Context){
        NexusProcessingScratchFixture.checkLeases(context)
        // Use the upgrade callback only on this private in-memory fixture,
        // never the application's actual translation database.
        SQLiteDatabase.create(null).use{db->
            db.execSQL("CREATE TABLE jobs(sha TEXT PRIMARY KEY,model TEXT,next INTEGER,run_token TEXT)")
            db.execSQL("INSERT INTO jobs VALUES('x','model',9,'worker')")
            NexusTranslationQueue.DB(context).use{helper->helper.onUpgrade(db,14,15)}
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
            db.execSQL("CREATE TABLE locations(id INTEGER PRIMARY KEY,sha256 TEXT,display_name TEXT)")
            db.execSQL("INSERT INTO locations VALUES(1,'x','Earlier'),(2,'x','Chosen'),(3,'y','Legacy')")
            val rows=listOf("x" to 2L,"y" to 0L)
            fun find(query:String)=NexusTranslationBrowser.sourceTitles(db,rows,query)
            check(find("")==mapOf("x" to (2L to "Chosen")))
            check(find("Legacy").isEmpty())
            check(NexusTranslationBrowser.sourceTitles(db,listOf("y" to 0L),"").isEmpty())
            check(find("Earlier").isEmpty())
            check(find("chosen")["x"]==(2L to "Chosen"))
            db.execSQL("INSERT INTO locations VALUES(4,'y','Alternate')")
            check(find("Alternate").isEmpty())
            db.execSQL("UPDATE locations SET display_name='ÉTOILE－２.epub' WHERE id=2")
            check(find("e\u0301toile 2")["x"]?.first==2L)
            check(find("%").isEmpty())
            db.execSQL("DELETE FROM locations WHERE id=2")
            check("x" !in find(""))
            db.execSQL("INSERT INTO locations VALUES(2,'z','Chosen')")
            check("x" !in find("Chosen"))
        }
        SQLiteDatabase.create(null).use{db->
            NexusTranslationQueue.DB(context).use{it.onCreate(db)}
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
            db.execSQL("UPDATE jobs SET received=511")
            check(!allowed())
            db.execSQL("UPDATE jobs SET received=512")
            db.execSQL("INSERT INTO locations VALUES(42,?,'Series.mp4','nexus-assembly','device','project')",
                arrayOf("c".repeat(64)))
            check(!allowed())
            db.execSQL("DELETE FROM locations WHERE id=41")
            check(!allowed())
        }
    }
}
