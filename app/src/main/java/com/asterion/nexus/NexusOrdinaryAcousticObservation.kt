package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import kotlin.math.*

/** Ordinary exact recording descriptions, not voice identification, genre,
 * owner appreciation or a reproduction. The common acoustic texture is
 * commutative/coarse and contains no pitch, notes, waveform, ordered
 * envelope, timestamps of events, transcript or identified speaker. */
internal object NexusOrdinaryAcousticObservation {
    private val p=NexusCorpusProtocol
    private const val SCHEMA="nexus.ordinary-acoustic-description/1"
    private const val SPACE="shared-coarse-acoustic-texture/1"
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus-ordinary-acoustic.sqlite",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE description(sha TEXT PRIMARY KEY,bytes INTEGER NOT NULL,receipt TEXT NOT NULL,body TEXT NOT NULL)")
            db.execSQL("CREATE TABLE bucket(sha TEXT NOT NULL,axis INTEGER NOT NULL,cell INTEGER NOT NULL,PRIMARY KEY(sha,axis)) WITHOUT ROWID")
            db.execSQL("CREATE INDEX bucket_cells ON bucket(axis,cell,sha)")
            db.execSQL("CREATE TABLE bucket_population(axis INTEGER NOT NULL,cell INTEGER NOT NULL,n INTEGER NOT NULL,PRIMARY KEY(axis,cell)) WITHOUT ROWID")
            db.execSQL("CREATE TABLE frontier(account TEXT PRIMARY KEY,generation INTEGER NOT NULL,revision INTEGER NOT NULL,path TEXT NOT NULL,policy TEXT NOT NULL)")
            db.execSQL("CREATE TABLE work(account TEXT NOT NULL,fs_id INTEGER NOT NULL,member TEXT NOT NULL,state TEXT NOT NULL,due INTEGER NOT NULL DEFAULT 0,sha TEXT,PRIMARY KEY(account,fs_id))")
            db.execSQL("CREATE INDEX work_due ON work(account,state,due,fs_id)")
            db.execSQL("CREATE TABLE local_cursor(slot INTEGER PRIMARY KEY CHECK(slot=1),id INTEGER NOT NULL)")
            db.execSQL("INSERT INTO local_cursor VALUES(1,0)")
            db.execSQL("CREATE TABLE local_retry(id INTEGER PRIMARY KEY,sha TEXT NOT NULL,due INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX local_retry_due ON local_retry(due,id)")
        }
        override fun onUpgrade(db:SQLiteDatabase,a:Int,b:Int)=error("Unknown acoustic observation schema")
        override fun onOpen(db:SQLiteDatabase){super.onOpen(db);if(!db.isReadOnly)db.execSQL(
            "CREATE INDEX IF NOT EXISTS acoustic_work_sha_state ON work(sha,state,fs_id)")}
        fun description(sha:String,bytes:Long):JSONObject?=readableDatabase.rawQuery("SELECT body FROM description WHERE sha=? AND bytes=?",
            arrayOf(sha,bytes.toString())).use{if(it.moveToFirst())JSONObject(it.getString(0))else null}
        fun store(sha:String,bytes:Long,body:JSONObject){
            val db=writableDatabase;db.beginTransaction()
            try{
                if(description(sha,bytes)==null){
                    val receipt=p.digest(body)
                    db.execSQL("INSERT INTO description VALUES(?,?,?,?)",arrayOf<Any>(sha,bytes,receipt,p.canonical(body)))
                    for((axis,v) in texture(body).withIndex()){
                        val bin=cell(v)
                        db.execSQL("INSERT INTO bucket VALUES(?,?,?)",arrayOf<Any>(sha,axis,bin))
                        db.execSQL("INSERT OR IGNORE INTO bucket_population VALUES(?,?,0)",arrayOf<Any>(axis,bin))
                        db.execSQL("UPDATE bucket_population SET n=n+1 WHERE axis=? AND cell=?",arrayOf<Any>(axis,bin))
                    }
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun rareCells(sha:String):List<Pair<Int,Int>> = readableDatabase.rawQuery(
            """SELECT q.axis,q.cell FROM bucket q JOIN bucket_population n ON n.axis=q.axis AND n.cell BETWEEN q.cell-1 AND q.cell+1
                WHERE q.sha=? GROUP BY q.axis,q.cell ORDER BY SUM(n.n),q.axis LIMIT 4""",arrayOf(sha)).use{r->
                buildList{while(r.moveToNext())add(r.getInt(0) to r.getInt(1))}}
        fun candidatePage(sha:String,cells:List<Pair<Int,Int>>,after:String,limit:Int):List<JSONObject>{
            if(cells.isEmpty())return emptyList()
            val values=cells.joinToString(","){"(?,?)"}
            val args=cells.flatMap{listOf(it.first.toString(),it.second.toString())}+listOf(sha,after,limit.toString())
            return readableDatabase.rawQuery("""WITH rare(axis,cell) AS (VALUES $values)
                SELECT d.body FROM rare q JOIN bucket b ON b.axis=q.axis AND b.cell BETWEEN q.cell-1 AND q.cell+1 AND b.sha<>? AND b.sha>?
                JOIN description d ON d.sha=b.sha GROUP BY b.sha ORDER BY b.sha LIMIT ?""",args.toTypedArray()).use{r->
                buildList{while(r.moveToNext())add(JSONObject(r.getString(0)))}}
        }
        fun edge(account:String,generation:Int,policy:String):Pair<Long,String> = readableDatabase.rawQuery(
            "SELECT revision,path FROM frontier WHERE account=? AND generation=? AND policy=?",arrayOf(account,generation.toString(),policy)).use{
            if(it.moveToFirst())it.getLong(0) to it.getString(1)else 0L to ""
        }
        fun advance(account:String,generation:Int,policy:String,revision:Long,path:String,members:List<Member>){
            val db=writableDatabase;db.beginTransaction()
            try{
                for(m in members){
                    val prior=db.rawQuery("SELECT member,state FROM work WHERE account=? AND fs_id=?",arrayOf(account,m.id.toString())).use{if(it.moveToFirst())it.getString(0) to it.getString(1)else null}
                    if(prior?.first!=m.wire()||prior?.second=="retired"){
                        db.execSQL("INSERT OR REPLACE INTO work VALUES(?,?,?,'pending',0,NULL)",arrayOf<Any>(account,m.id,m.wire()))
                    }
                }
                db.execSQL("INSERT OR REPLACE INTO frontier VALUES(?,?,?,?,?)",arrayOf<Any>(account,generation,revision,path,policy))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun next(account:String):Member?=readableDatabase.rawQuery("SELECT member FROM work WHERE account=? AND state='pending' AND due<=? ORDER BY due,fs_id LIMIT 1",
            arrayOf(account,System.currentTimeMillis().toString())).use{if(it.moveToFirst())Member.read(JSONObject(it.getString(0)))else null}
        fun finish(account:String,m:Member,state:String,sha:String?=null,due:Long=0){
            val values=ContentValues().apply{put("state",state);put("due",due);if(sha==null)putNull("sha")else put("sha",sha)}
            check(writableDatabase.update("work",values,"account=? AND fs_id=? AND member=?",arrayOf(account,m.id.toString(),m.wire()))==1)
        }
        fun earliest(account:String):Long?=readableDatabase.rawQuery("SELECT MIN(due) FROM work WHERE account=? AND state='pending'",arrayOf(account)).use{
            if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else null}
        fun linkCurrent(account:String,m:Member,sha:String){
            writableDatabase.execSQL("INSERT OR REPLACE INTO work VALUES(?,?,?,'observed',0,?)",arrayOf<Any>(account,m.id,m.wire(),sha))
        }
        fun anyCloudMember(sha:String,accept:(String,Member)->Boolean):Boolean = readableDatabase.rawQuery(
            "SELECT account,member FROM work WHERE sha=? AND state='observed'",arrayOf(sha)).use{r->
            while(r.moveToNext())if(accept(r.getString(0),Member.read(JSONObject(r.getString(1)))))return@use true
            false
        }
        fun localCursor():Long=readableDatabase.rawQuery("SELECT id FROM local_cursor WHERE slot=1",null).use{it.moveToFirst();it.getLong(0)}
        fun advanceLocal(id:Long){writableDatabase.execSQL("UPDATE local_cursor SET id=? WHERE slot=1",arrayOf(id))}
        fun localRetry():Pair<Long,String>?=readableDatabase.rawQuery("SELECT id,sha FROM local_retry WHERE due<=? ORDER BY due,id LIMIT 1",arrayOf(System.currentTimeMillis().toString())).use{
            if(it.moveToFirst())it.getLong(0) to it.getString(1)else null}
        fun finishLocal(id:Long,sha:String,retry:Boolean){
            if(retry)writableDatabase.execSQL("INSERT OR REPLACE INTO local_retry VALUES(?,?,?)",arrayOf<Any>(id,sha,System.currentTimeMillis()+15*60_000L))
            else writableDatabase.delete("local_retry","id=?",arrayOf(id.toString()))
        }
    }
    private data class Member(val path:String,val id:Long,val bytes:Long,val modified:Long,val md5:String){
        fun wire()=p.canonical(JSONObject().put("path",path).put("id",id).put("bytes",bytes).put("modified",modified).put("md5",md5))
        fun uri(account:String)=FgTeraboxDocumentsProvider.uriForAccountVersion(account,path,bytes,id.toString(),modified,md5)
        fun remote(account:String)=NexusCloudOperations.Remote(account,id,path,bytes,md5)
        companion object{
            fun read(j:JSONObject)=Member(j.getString("path"),j.getLong("id"),j.getLong("bytes"),j.getLong("modified"),j.getString("md5"))
            fun read(x:FgTeraboxSearchIndex.HomeMedia)=Member(x.path,x.objectId.toLong(),x.size,x.modified,x.checksum)
        }
    }
    private fun cell(v:Double)=(v*8).toInt().coerceIn(0,8)
    private fun texture(body:JSONObject):List<Double>{
        val row=body.getJSONArray("texture");require(row.length()==15)
        return List(15){row.getDouble(it).also{v->require(v.isFinite()&&v in 0.0..1.0)}}
    }
    private fun allowed(c:Context,sha:String)=runCatching{
        NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha,requireCurrent=true)?.domain?.equals("Audio",true)==true
    }.getOrDefault(false)
    private fun allowedPath(path:String,roots:List<String>)=roots.none{it=="/"||path==it||path.startsWith(it.trimEnd('/')+"/")}&&
        !path.startsWith("/Asterion Learning/")&&path.split('/').none{it=="Nexus publishing"}
    private fun body(sha:String,bytes:Long,texture:List<Double>,authority:JSONObject):JSONObject=
        JSONObject().put("schema",SCHEMA).put("space",SPACE).put("originalSha256",sha).put("originalBytes",bytes)
            .put("texture",JSONArray(texture)).put("authority",authority)
            .put("musicOrVoiceClassAccepted",false).put("performerIdentityAccepted",false)
            .put("ownerAppreciationInferred",false).put("deletionAuthority",false).also{this.texture(it)}
    /** Existing authorized source observation is folded into the ordinary
     * bank before any preference qualification, without retaining its
     * interval series, opening samples or recurrence event positions. */
    fun retainMeasured(c:Context,sha:String,bytes:Long,observation:JSONObject,sourceReceipt:String,texture:List<Double>):Boolean{
        if(!allowed(c,sha))return false
        require(p.sha.matches(sha)&&bytes>0&&sourceReceipt.isNotBlank())
        val aggregate=NexusPersonalAcousticSummary.summarize(observation)
        val authority=JSONObject().put("kind","existing-complete-acoustic-observation").put("sourceReceipt",sourceReceipt)
            .put("sampleRate",observation.getInt("sampleRate")).put("channels",observation.getInt("channels")).put("frames",observation.getLong("frames"))
            .put("aggregate",JSONArray(aggregate)).put("completeSourceMeasured",true)
        Store(c).use{it.store(sha,bytes,body(sha,bytes,texture,authority))}
        return true
    }
    private fun recoverMeasured(c:Context,store:Store,sha:String,bytes:Long):Boolean{
        if(store.description(sha,bytes)!=null)return true
        if(!allowed(c,sha))return false
        val retained=NexusPersonalUnderstanding.retainedMeasuredRepresentation(c,sha,NexusPersonalAcousticPreference.SPACE,NexusPersonalAcousticPreference.REVISION)?:return false
        // Existing exact aggregate layout: 15 summary + 15 texture.
        if(retained.values.size!=30)return false
        val authority=JSONObject().put("kind","previously-retained-complete-acoustic-vector")
            .put("sourceReceipt",retained.receipt).put("revision",retained.revision).put("aggregate",JSONArray(retained.values.take(15))).put("completeSourceMeasured",true)
        store.store(sha,bytes,body(sha,bytes,retained.values.takeLast(15),authority));return true
    }
    private fun measure(c:Context,store:Store,source:File,sha:String,bytes:Long,signal:CancellationSignal,current:()->Boolean):Boolean{
        if(!allowed(c,sha))return false
        if(recoverMeasured(c,store,sha,bytes))return true
        require(source.length()==bytes&&current())
        val nativePcm=runCatching{RandomAccessFile(source,"r").use{NexusPcmEdit.inspect(it)}}.isSuccess
        if(nativePcm){
            var measured:List<Double>?=null
            val observation=NexusDirectReferenceCreator.acoustic(source,signal,retainOpeningSamples=false,personalTexture={measured=it})
            require(current())
            return retainMeasured(c,sha,bytes,observation,p.digest(listOf("exact-native-pcm",sha,bytes).joinToString(":")),checkNotNull(measured))
        }
        val ex=MediaExtractor()
        val track=try{
            ex.setDataSource(source.path)
            val audio=(0 until ex.trackCount).filter{ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")}
            val video=(0 until ex.trackCount).any{ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")}
            if(video||audio.size!=1)return false
            val selected=audio.single()
            val format=ex.getTrackFormat(selected)
            if(android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format)==null)return false
            selected
        }finally{ex.release()}
        val observation=try{NexusVideoAudioStudy.observe(source,sha,track,signal,recordingOnly=true)}
            catch(unsupported:IllegalArgumentException){signal.throwIfCanceled();return false}
        require(current()&&observation.getString("originalSha256")==sha&&observation.getLong("originalBytes")==bytes)
        if(!observation.getBoolean("continuousDecodedClock")||!observation.getBoolean("inputAndOutputEos")||
            !observation.getBoolean("declaredDurationAgreement"))return false
        val authority=p.copy(observation).also{it.remove("texture")}
        store.store(sha,bytes,body(sha,bytes,texture(observation),authority));return true
    }
    private fun liveSource(c:Context,store:Store,sha:String,bytes:Long):Boolean{
        if(!allowed(c,sha))return false
        val registry=NexusRegistry(c);val item=registry.find(sha)
        if(item!=null&&item.length==bytes&&registry.preferenceLocalOriginalAvailable(item))return true
        return store.anyCloudMember(sha){account,m->
            if(m.bytes!=bytes)return@anyCloudMember false
            val roots=com.ailm.android.runtime.StandaloneRuntime.nexusArtworkCatalogStore().duplicateExcludedPaths(account)
            if(!allowedPath(m.path,roots))return@anyCloudMember false
            try{
                val provider=FgTeraboxClient.forScope(c,account);provider.requireScope(account)
                FgTeraboxSearchIndex(c,provider,account,null).use{index->
                    val generation=index.artworkIntakeFrontier().generation
                    index.duplicateMemberCurrent(generation,m.path,m.id,m.bytes,m.modified,m.md5)&&
                        NexusCloudIdentity.verifiedRegistration(c,m.remote(account))?.sha256==sha
                }
            }catch(_:Exception){false}
        }
    }
    fun retainedForSelected(c:Context,account:String,pin:com.openlocal.office.core.FgCloudRevision.Selection):JSONObject?{
        val md5=pin.md5?:return null
        val m=Member(pin.path,pin.objectId,pin.size,pin.modified,md5)
        val sha=NexusCloudIdentity.verifiedRegistration(c,m.remote(account))?.sha256?:return null
        if(!allowed(c,sha))return null
        val roots=com.ailm.android.runtime.StandaloneRuntime.nexusArtworkCatalogStore().duplicateExcludedPaths(account)
        if(!allowedPath(m.path,roots))return null
        return Store(c).use{store->
            if(!recoverMeasured(c,store,sha,m.bytes))return@use null
            val provider=FgTeraboxClient.forScope(c,account)
            FgTeraboxSearchIndex(c,provider,account,null).use{index->
                if(!index.duplicateMemberCurrent(index.artworkIntakeFrontier().generation,m.path,m.id,m.bytes,m.modified,m.md5))return@use null
                store.linkCurrent(account,m,sha)
                store.description(sha,m.bytes)
            }
        }
    }
    fun retained(c:Context,sha:String,bytes:Long):JSONObject?=Store(c).use{store->
        if(!liveSource(c,store,sha,bytes))return@use null
        recoverMeasured(c,store,sha,bytes)
        store.description(sha,bytes)
    }
    /** Coarse physical related-recording candidates only. Exact source hashes
     * and current custody survive ranking; shared timbre is not identity. */
    fun related(c:Context,sha:String,bytes:Long,limit:Int):JSONArray=Store(c).use{store->
        require(limit>0)
        if(!liveSource(c,store,sha,bytes))return@use JSONArray()
        val query=store.description(sha,bytes)?:return@use JSONArray()
        val values=texture(query)
        val runtime=Runtime.getRuntime();val available=runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())
        require(Math.multiplyExact(limit.toLong(),2048L)<=available.coerceAtLeast(0L)/8){"Insufficient current acoustic ranking workspace"}
        val order=compareBy<JSONObject>{it.getDouble("coarseAcousticDistance")}.thenBy{it.getString("source")}
        val best=java.util.PriorityQueue<JSONObject>(order.reversed())
        val cells=store.rareCells(sha);var after=""
        // Complete the actual admitted rare-cell candidate population; the
        // former first-48 ranking was neither exact nor a resource window.
        // This remains approximate locality retrieval, not whole-library
        // sonic identity or a calibrated character/performer comparison.
        while(true){
            if(Thread.currentThread().isInterrupted)throw OperationCanceledException()
            val page=store.candidatePage(sha,cells,after,64);if(page.isEmpty())break
            for(candidate in page){
                if(Thread.currentThread().isInterrupted)throw OperationCanceledException()
                val source=candidate.getString("originalSha256");after=source
                val n=candidate.getLong("originalBytes");val actual=texture(candidate)
                if(values[10]<=0.0||actual[10]<=0.0)continue
                val distance=sqrt(values.zip(actual).sumOf{(a,b)->(a-b)*(a-b)}/values.size)
                val match=JSONObject().put("source",source).put("bytes",n).put("coarseAcousticDistance",distance)
                    .put("descriptorReceipt",p.digest(candidate)).put("performerIdentityAccepted",false)
                    .put("sameRecordingAccepted",false).put("musicOrSpeechClassAccepted",false)
                if(best.size>=limit&&order.compare(match,best.peek())>=0)continue
                if(!liveSource(c,store,source,n))continue
                if(best.size>=limit)best.remove()
                best.add(match)
            }
        }
        JSONArray(best.sortedWith(order).filter{liveSource(c,store,it.getString("source"),it.getLong("bytes"))})
    }
    fun noticeLocal(c:Context,item:NexusRegistry.Item){
        if(!item.mime.startsWith("audio/")||!NexusRegistry(c).preferenceLocalOriginalAvailable(item))return
        Store(c).use{store->
            if(!recoverMeasured(c,store,item.sha256,item.length))store.writableDatabase.execSQL(
                "INSERT OR REPLACE INTO local_retry VALUES(?,?,0)",arrayOf<Any>(item.locationId,item.sha256))
        }
    }
    data class Slice(val more:Boolean,val retryAt:Long=0)
    /** Core's ordinary current catalogue; one authorized exact original
     * study at a time under existing pause/resource policy. No bytes are kept
     * after the processing lease. The model never reads an external URL. */
    fun run(c:Context,accounts:List<String>,keepGoing:()->Boolean,excluded:(String)->List<String>):Slice{
        val signal=CancellationSignal();val thread=Thread.currentThread()
        val ticket=com.azrael.pixivdumpsync.AppPower.ticket(c)
        fun active()=!signal.isCanceled&&!thread.isInterrupted&&keepGoing()&&com.azrael.pixivdumpsync.AppPower.current(c,ticket)
        val watcher=kotlin.concurrent.thread(isDaemon=true,name="ordinary-audio-stop"){
            while(!Thread.currentThread().isInterrupted){if(!runCatching{active()}.getOrDefault(false)){signal.cancel();break}
                try{Thread.sleep(150)}catch(_:InterruptedException){break}}
        }
        var more=false;var retryAt=0L
        fun retry(time:Long){retryAt=if(retryAt==0L)time else minOf(retryAt,time)}
        try{Store(c).use{store->
            val registry=NexusRegistry(c)
            for(account in accounts){
                if(!active())break
                try{
                    val provider=FgTeraboxClient.forScope(c,account);provider.requireScope(account)
                    FgTeraboxSearchIndex(c,provider,account,null).use{index->
                        val frontier=index.artworkIntakeFrontier();if(frontier.generation<=0)return@use
                        val roots=excluded(account);val policy=JSONArray(roots).toString()
                        var member=store.next(account)
                        if(member==null){
                            val edge=store.edge(account,frontier.generation,policy)
                            val page=index.audioObservationMetadataPage(frontier.generation,edge.first,edge.second,64)
                            if(page.isNotEmpty()){
                                val end=page.last();store.advance(account,frontier.generation,policy,end.revision,end.media.path,
                                    page.map{Member.read(it.media)}.filter{allowedPath(it.path,roots)})
                                more=more||page.size==64
                            }
                            member=store.next(account)
                        }
                        if(member!=null&&active()){
                            val m=member
                            fun current()=active()&&allowedPath(m.path,excluded(account))&&
                                index.duplicateMemberCurrent(frontier.generation,m.path,m.id,m.bytes,m.modified,m.md5)
                            if(!current()){store.finish(account,m,if(frontier.complete)"retired"else "pending",due=System.currentTimeMillis()+15*60_000L)}
                            else try{
                                val remote=NexusCloudIdentity.selected(c,m.uri(account));check(remote==m.remote(account))
                                val registered=NexusCloudIdentity.verifiedRegistration(c,remote)
                                fun observe(file:File,item:NexusRegistry.Item):Boolean{
                                    check(item.length==m.bytes&&current()&&NexusCloudIdentity.verifiedRegistration(c,remote)?.sha256==item.sha256)
                                    return measure(c,store,file,item.sha256,item.length,signal,::current)
                                }
                                if(registered!=null&&!allowed(c,registered.sha256)){
                                    store.finish(account,m,"pending",registered.sha256,System.currentTimeMillis()+60*60_000L)
                                }else if(registered!=null&&recoverMeasured(c,store,registered.sha256,registered.length)){
                                    check(current());store.finish(account,m,"observed",registered.sha256)
                                    runCatching{NexusPreferenceEvidence.noticeOrdinaryAcoustic(c,registered.sha256)}
                                }else NexusPhoneBudget.exclusive(c,signal){
                                    if(registered!=null){
                                        NexusCloudRetention.processingFile(c,registered){!active()}.use{source->
                                            val done=observe(source.file,registered);store.finish(account,m,if(done)"observed"else "unresolved",registered.sha256)
                                            if(done)runCatching{NexusPreferenceEvidence.noticeOrdinaryAcoustic(c,registered.sha256)}
                                        }
                                    }else{
                                        NexusProcessingScratch.obtain(c,{!active()}){require(m.bytes<=NexusPhoneBudget.spendable(c.cacheDir)/3)}.use{lease->
                                            val item=FileOutputStream(lease.file).use{out->NexusCloudIdentity.verifySelectedTo(c,m.uri(account),m.path.substringAfterLast('/'),
                                                FgTeraboxClient.mime(m.path),remote,out,{!active()}){_,_->}.also{out.fd.sync()}}
                                            if(!allowed(c,item.sha256))store.finish(account,m,"pending",item.sha256,System.currentTimeMillis()+60*60_000L)
                                            else{val done=observe(lease.file,item);store.finish(account,m,if(done)"observed"else "unresolved",item.sha256)
                                                if(done)runCatching{NexusPreferenceEvidence.noticeOrdinaryAcoustic(c,item.sha256)}}
                                        }
                                    }
                                }
                            }catch(failure:Exception){
                                if(!active()||failure is OperationCanceledException||failure is InterruptedException)throw failure
                                store.finish(account,m,"pending",due=System.currentTimeMillis()+15*60_000L)
                            }
                        }
                        store.earliest(account)?.let{if(it<=System.currentTimeMillis())more=true else retry(it)}
                    }
                }catch(failure:Exception){if(!active()||failure is OperationCanceledException)break;retry(System.currentTimeMillis()+15*60_000L)}
            }
            // Existing local registry originals only. Never hydrate an
            // unavailable cloud item through this independent cursor.
            if(active()){
                val queued=store.localRetry()
                val cursor=store.localCursor()
                val rows=if(queued!=null)listOf(queued)else registry.retainedResultIndex().use{h->h.readableDatabase.rawQuery(
                    "SELECT l.id,l.sha256 FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE l.id>? AND o.mime LIKE 'audio/%' ORDER BY l.id LIMIT 8",
                    arrayOf(cursor.toString())).use{r->buildList{while(r.moveToNext())add(r.getLong(0) to r.getString(1))}}}
                for((id,sha) in rows){
                    if(!active())break
                    var decoded=false
                    val item=registry.findLocation(id,sha)
                    if(item!=null&&registry.preferenceLocalOriginalAvailable(item)&&allowed(c,sha)&&!recoverMeasured(c,store,sha,item.length)){
                        try{
                            decoded=true
                            NexusPhoneBudget.exclusive(c,signal){
                                val original=registry.original(item)
                                fun current()=active()&&registry.findLocation(id,sha)!=null&&registry.preferenceLocalOriginalAvailable(item)&&
                                    NexusOriginalStore.matches(original,item.length,sha){signal.throwIfCanceled()}
                                if(current()){
                                    val measured=measure(c,store,original,sha,item.length,signal,::current)
                                    store.finishLocal(id,sha,false)
                                    if(measured)runCatching{NexusPreferenceEvidence.noticeOrdinaryAcoustic(c,sha)}
                                }else store.finishLocal(id,sha,false)
                            }
                        }catch(failure:Exception){
                            if(!active()||failure is OperationCanceledException)throw failure
                            store.finishLocal(id,sha,true);retry(System.currentTimeMillis()+15*60_000L)
                        }
                    }else{
                        store.finishLocal(id,sha,false)
                        if(item!=null&&registry.preferenceLocalOriginalAvailable(item)&&allowed(c,sha)&&store.description(sha,item.length)!=null)
                            runCatching{NexusPreferenceEvidence.noticeOrdinaryAcoustic(c,sha)}
                    }
                    if(queued==null)store.advanceLocal(id)
                    if(decoded){more=more||rows.last().first!=id;break}
                }
                if(rows.size==8)more=true
                store.readableDatabase.rawQuery("SELECT MIN(due) FROM local_retry",null).use{r->if(r.moveToFirst()&&!r.isNull(0)){
                    val next=r.getLong(0);if(next<=System.currentTimeMillis())more=true else retry(next)
                }}
            }
        }}catch(cancel:OperationCanceledException){return Slice(false)}finally{watcher.interrupt()}
        return Slice(active()&&more,if(active())retryAt else 0)
    }
}
