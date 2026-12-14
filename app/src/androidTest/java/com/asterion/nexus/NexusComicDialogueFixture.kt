package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase

internal object NexusComicDialogueFixture {
    fun checkHistory(){
        SQLiteDatabase.create(null).use{db->
            db.execSQL("""CREATE TABLE jobs(sha TEXT,language TEXT,output TEXT,model TEXT,state TEXT,
                next INTEGER,total INTEGER,run_token TEXT,error TEXT,updated INTEGER)""")
            NexusComicDialogueHistory.install(db)
            val source="1".repeat(64);val draft="2".repeat(64)
            val keys=listOf("a".repeat(64),"b".repeat(64))
            db.execSQL("INSERT INTO jobs VALUES(?,'ja',?,'version','draft_verified',9,9,null,null,0)",arrayOf(source,draft))
            fun write(rows:List<String>?,commit:Boolean=true){
                db.beginTransaction()
                try{
                    NexusComicDialogueHistory.record(db,source,draft,"version",4L,7L,2,"ja",keys,rows)
                    if(commit)db.setTransactionSuccessful()
                }finally{db.endTransaction()}
            }
            fun epoch()=NexusComicDialogueHistory.epoch(db,source,"ja")
            write(keys.reversed(),false)
            check(epoch()==0L)
            check(runCatching{write(listOf(keys[0],keys[0]))}.isFailure)
            write(keys.reversed())
            val event=epoch()
            check(event>0 && NexusComicDialogueHistory.epoch(db,source,"ko")==0L)
            check(NexusComicDialogueHistory.read(db,source,"ja",2,event)?.keys==keys.reversed())
            check(NexusComicDialogueHistory.read(db,source,"ja",1,event)==null)
            check(runCatching{write(keys)}.isFailure)
            db.execSQL("UPDATE jobs SET model='version',state='draft_verified'")
            write(null)
            check(epoch()>event && NexusComicDialogueHistory.read(db,source,"ja",2,epoch())==null)
            check(NexusComicDialogueHistory.read(db,source,"ja",2,event)?.keys==keys.reversed())
        }
    }
}
