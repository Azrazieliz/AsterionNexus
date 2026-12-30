package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest

/** Exact EPUB output proof, not another reading or acceptance model.
 * A certificate refers to a content-addressed, complete, privately retained
 * index of every independently reopened archive member and Reader chapter.
 * The archive itself is never retained here. Old inline maps remain readable.
 */
internal object NexusEnglishMemberProofs {
    private const val SCHEMA="nexus.english-member-proof-index/1"
    private val sha=Regex("[0-9a-f]{64}")
    private val p=NexusCorpusProtocol
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("English proof readback paused")}
    private fun home(c:Context):File{
        val dir=File(c.filesDir,"english-member-proofs")
        if(!dir.isDirectory&&!dir.mkdirs()&&!dir.isDirectory)throw IOException("Cannot retain English provenance")
        return dir.canonicalFile
    }
    private fun file(c:Context,digest:String):File{
        require(sha.matches(digest))
        val dir=home(c);val f=File(dir,digest+".sqlite").canonicalFile
        require(f.parentFile==dir);return f
    }
    private fun initialize(db:SQLiteDatabase){
        db.rawQuery("PRAGMA journal_mode=DELETE",null).use{require(it.moveToFirst()&&it.getString(0).equals("delete",true))}
        db.execSQL("CREATE TABLE IF NOT EXISTS binding (id INTEGER PRIMARY KEY CHECK(id=1), value TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS members (ordinal INTEGER PRIMARY KEY, source TEXT NOT NULL UNIQUE, target TEXT NOT NULL UNIQUE, proof TEXT NOT NULL, checksum TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS reader (ordinal INTEGER PRIMARY KEY, proof TEXT NOT NULL, checksum TEXT NOT NULL)")
    }
    private fun storedBinding(db:SQLiteDatabase)=db.rawQuery("SELECT value FROM binding WHERE id=1",null).use{if(it.moveToFirst())it.getString(0)else null}
    private fun checkRow(row:JSONObject){
        val source=row.getString("sourcePath");val target=row.getString("outputPath")
        val a=row.getString("sourceSha256");val b=row.getString("outputSha256")
        val x=row.getLong("sourceBytes");val y=row.getLong("outputBytes")
        require(source.isNotEmpty()&&target.isNotEmpty()&&sha.matches(a)&&sha.matches(b)&&x>=0&&y>=0&&
            row.getBoolean("changed")==(a!=b||source!=target)&&(a!=b||x==y))
    }
    private fun checkReader(row:JSONObject){
        require(row.getString("member").isNotEmpty()&&row.getLong("bytes")>=0&&row.has("title"))
        row.getString("title")
    }
    private fun rowChecksum(bindingDigest:String,table:String,ordinal:Int,raw:String)=p.digest(bindingDigest+"\n"+table+"\n"+ordinal+"\n"+raw)
    private fun hashRows(db:SQLiteDatabase,binding:JSONObject,stop:()->Boolean):String{
        require(storedBinding(db)==p.canonical(binding))
        val bindingDigest=p.digest(binding)
        val md=MessageDigest.getInstance("SHA-256")
        fun add(s:String){
            val bytes=p.utf8(s)
            md.update(java.nio.ByteBuffer.allocate(8).putLong(bytes.size.toLong()).array())
            md.update(bytes)
        }
        add(SCHEMA);add(p.canonical(binding))
        fun scan(table:String,count:Int){
            add(table);var next=0
            val sql=if(table=="members")"SELECT ordinal,proof,checksum,source,target FROM members ORDER BY ordinal" else "SELECT ordinal,proof,checksum FROM reader ORDER BY ordinal"
            db.rawQuery(sql,null).use{cursor->
                while(cursor.moveToNext()){
                    active(stop);require(cursor.getInt(0)==next&&next<count)
                    val raw=cursor.getString(1);val row=JSONObject(raw)
                    require(raw==p.canonical(row)&&cursor.getString(2)==rowChecksum(bindingDigest,table,next,raw))
                    if(table=="members"){
                        checkRow(row)
                        require(row.getString("sourcePath")==cursor.getString(3)&&row.getString("outputPath")==cursor.getString(4))
                    }else checkReader(row)
                    add(next.toString());add(raw);next++
                }
            }
            require(next==count){"English provenance has incomplete coverage"}
        }
        scan("members",binding.getInt("memberCount"))
        scan("reader",binding.getInt("readerCount"))
        return p.hex(md.digest())
    }
    private fun descriptor(binding:JSONObject,digest:String)=JSONObject().put("schema",SCHEMA).put("binding",binding).put("digest",digest)
    private fun bindingOf(index:JSONObject):JSONObject{
        require(index.getString("schema")==SCHEMA&&sha.matches(index.getString("digest")))
        return index.getJSONObject("binding").also{b->
            require(b.getString("schema")==SCHEMA&&sha.matches(b.getString("sourceSha256"))&&sha.matches(b.getString("archiveSha256"))&&
                sha.matches(b.getString("outputSha256"))&&b.getLong("outputBytes")>0&&b.getInt("memberCount")>0&&
                b.getInt("readerCount")>0&&b.getString("terms").isNotEmpty()&&b.getString("revision").isNotEmpty())
        }
    }
    /** The stage journal is usable only for the exact complete source and
     * output hashes, terms, implementation revision and actual roster sizes.
     * Restarting with altered output invalidates all old progress. A row is
     * inserted only after the independent decoding/Reader check succeeds. */
    class Stage(private val c:Context,work:File,sourceSha:String,archiveSha:String,
                outputSha:String,outputBytes:Long,terms:String,revision:String,
                members:Int,reader:Int,private val stop:()->Boolean):Closeable{
        private val stage=File(work,"english-member-readback.sqlite")
        private val binding=JSONObject().put("schema",SCHEMA).put("sourceSha256",sourceSha).put("archiveSha256",archiveSha)
            .put("outputSha256",outputSha).put("outputBytes",outputBytes).put("terms",terms).put("revision",revision)
            .put("memberCount",members).put("readerCount",reader)
        private val bindingDigest=p.digest(binding)
        private var remaining=0L
        private var db:SQLiteDatabase?=null
        private fun open():SQLiteDatabase{
            val d=SQLiteDatabase.openOrCreateDatabase(stage,null)
            try{initialize(d);return d}catch(e:Throwable){d.close();throw e}
        }
        init{
            active(stop);require(members>0&&reader>0&&outputBytes>0)
            val first=try{open()}catch(e:android.database.sqlite.SQLiteDatabaseCorruptException){SQLiteDatabase.deleteDatabase(stage);open()}
            try{
                if(storedBinding(first)!=p.canonical(binding)){
                    first.beginTransaction()
                    try{
                        first.execSQL("DELETE FROM members");first.execSQL("DELETE FROM reader")
                        first.execSQL("INSERT OR REPLACE INTO binding(id,value) VALUES(1,?)",arrayOf(p.canonical(binding)))
                        first.setTransactionSuccessful()
                    }finally{first.endTransaction()}
                }
                db=first
            }catch(e:Throwable){first.close();throw e}
        }
        fun member(ordinal:Int):JSONObject?{
            active(stop)
            return checkNotNull(db).rawQuery("SELECT proof,source,target,checksum FROM members WHERE ordinal=?",arrayOf(ordinal.toString())).use{
                if(!it.moveToFirst())null else try{
                    val raw=it.getString(0);val row=JSONObject(raw);checkRow(row)
                    require(raw==p.canonical(row)&&it.getString(3)==rowChecksum(bindingDigest,"members",ordinal,raw))
                    require(row.getString("sourcePath")==it.getString(1)&&row.getString("outputPath")==it.getString(2));row
                }catch(_:Exception){null}
            }
        }
        private fun room(raw:String){
            val bytes=Math.addExact(p.utf8(raw).size.toLong(),16384L)
            if(bytes>remaining)remaining=minOf(maxOf(bytes,2L*1024*1024),NexusPhoneBudget.spendable(stage.parentFile!!))
            if(bytes>remaining)throw InterruptedIOException("Waiting for English proof working storage")
            remaining-=bytes
        }
        fun rememberMember(ordinal:Int,row:JSONObject){
            active(stop);require(ordinal in 0 until binding.getInt("memberCount"));checkRow(row)
            val d=checkNotNull(db)
            // Replacing a given ordinal must not silently displace another
            // source/target proof. UNIQUE conflicts fail rather than lose rows.
            val raw=p.canonical(row);room(raw)
            val checksum=rowChecksum(bindingDigest,"members",ordinal,raw)
            // UPDATE cannot displace a different ordinal. INSERT is used
            // only if this ordinal does not already exist.
            val updated=d.compileStatement("UPDATE members SET source=?,target=?,proof=?,checksum=? WHERE ordinal=?").use{q->
                q.bindString(1,row.getString("sourcePath"));q.bindString(2,row.getString("outputPath"));q.bindString(3,raw)
                q.bindString(4,checksum);q.bindLong(5,ordinal.toLong());q.executeUpdateDelete()
            }
            if(updated==0)d.execSQL("INSERT INTO members(ordinal,source,target,proof,checksum) VALUES(?,?,?,?,?)",
                arrayOf(ordinal,row.getString("sourcePath"),row.getString("outputPath"),raw,checksum))
        }
        fun reader(ordinal:Int,row:JSONObject):Boolean{
            active(stop);checkReader(row)
            return checkNotNull(db).rawQuery("SELECT proof,checksum FROM reader WHERE ordinal=?",arrayOf(ordinal.toString())).use{
                it.moveToFirst()&&it.getString(0)==p.canonical(row)&&it.getString(1)==rowChecksum(bindingDigest,"reader",ordinal,it.getString(0))
            }
        }
        fun rememberReader(ordinal:Int,row:JSONObject){
            active(stop);require(ordinal in 0 until binding.getInt("readerCount"));checkReader(row)
            val raw=p.canonical(row);room(raw)
            checkNotNull(db).execSQL("INSERT OR REPLACE INTO reader(ordinal,proof,checksum) VALUES(?,?,?)",arrayOf(ordinal,raw,rowChecksum(bindingDigest,"reader",ordinal,raw)))
        }
        /** Inline legacy-compatible certificates can independently verify
         * complete coverage without publishing a redundant second index.
         * Every row still undergoes exact binding/checksum/ordinal validation. */
        fun completeDigest():String=hashRows(checkNotNull(db),binding,stop)
        fun seal():JSONObject{
            active(stop)
            val digest=completeDigest()
            val index=descriptor(binding,digest)
            close()
            val destination=file(c,digest)
            if(destination.isFile){
                try{openIndex(c,index,stop).close();return index}
                catch(e:InterruptedIOException){throw e}
                catch(e:InterruptedException){throw e}
                catch(_:Exception){active(stop)}
            }
            if(stage.length()>NexusPhoneBudget.spendable(destination.parentFile!!))
                throw InterruptedIOException("Waiting for exact English provenance storage")
            val tmp=File.createTempFile("member-proof-",".sqlite",destination.parentFile)
            try{
                stage.inputStream().use{input->FileOutputStream(tmp).use{out->
                    val block=ByteArray(65536)
                    while(true){active(stop);val n=input.read(block);if(n<0)break;if(n==0)throw IOException("English proof made no progress");out.write(block,0,n)}
                    out.fd.sync()
                }}
                SQLiteDatabase.openDatabase(tmp.path,null,SQLiteDatabase.OPEN_READONLY).use{copied->
                    require(hashRows(copied,binding,stop)==digest){"Copied English proof changed"}
                }
                // The name is content-addressed. A concurrent identical
                // publisher may have issued the same verified index already.
                if(!tmp.renameTo(destination))throw IOException("Cannot publish complete English member proof")
                openIndex(c,index,stop).close()
                return index
            }finally{tmp.delete()}
        }
        override fun close(){db?.close();db=null}
    }
    class Index internal constructor(private val db:SQLiteDatabase,val count:Int):Closeable{
        fun find(source:String):JSONObject?=db.rawQuery("SELECT proof FROM members WHERE source=?",arrayOf(source)).use{
            if(it.moveToFirst())JSONObject(it.getString(0))else null
        }
        override fun close(){db.close()}
    }
    private fun openIndex(c:Context,index:JSONObject,stop:()->Boolean):Index{
        val b=bindingOf(index);val digest=index.getString("digest");val f=file(c,digest)
        if(!f.isFile)throw IOException("Complete English member proof is unavailable")
        val db=SQLiteDatabase.openDatabase(f.path,null,SQLiteDatabase.OPEN_READONLY)
        try{
            require(hashRows(db,b,stop)==digest){"Complete English member proof changed"}
            return Index(db,b.getInt("memberCount"))
        }catch(e:Throwable){db.close();throw e}
    }
    fun open(c:Context,certificate:JSONObject,stop:()->Boolean):Index{
        val index=certificate.getJSONObject("memberMapIndex");val b=bindingOf(index)
        require(!certificate.has("memberMap")&&certificate.getString("sourceSha256")==b.getString("sourceSha256")&&
            certificate.getString("outputSha256")==b.getString("outputSha256")&&certificate.getLong("outputBytes")==b.getLong("outputBytes")&&
            certificate.getInt("readerUnits")==b.getInt("readerCount")&&certificate.getString("terms")==b.getString("terms")&&
            (certificate.optJSONObject("standaloneSourceProjection")?.optString("sourceProjectionSha256")?:certificate.getString("sourceSha256"))==b.getString("archiveSha256"))
        return openIndex(c,index,stop)
    }
}
