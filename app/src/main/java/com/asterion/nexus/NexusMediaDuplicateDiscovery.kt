package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import java.io.File
import java.io.FileOutputStream
import java.io.InterruptedIOException
import org.json.JSONObject

/** Full Library media candidate discovery. Titles and same publisher/member
 * bindings are only lookup hints. Actual complete packets, decoded native
 * planes/PCM and independent source custody authorize a specific superior
 * rendition. No title-only, duration-only or perceptual-only removal. */
internal object NexusMediaDuplicateDiscovery {
    data class Slice(val more:Boolean,val retryAt:Long=0)
    private data class Member(val account:String,val path:String,val id:Long,val bytes:Long,val modified:Long,val md5:String,val mime:String){
        val remote get()=NexusCloudOperations.Remote(account,id,path,bytes,md5)
        val uri get()=FgTeraboxDocumentsProvider.uriForAccountVersion(account,path,bytes,id.toString(),modified,md5)
        val stem get()=path.substringAfterLast('/').substringBeforeLast('.').lowercase(java.util.Locale.ROOT)
            .replace(Regex("(?i)[\\[(_ .-]+(?:2160p|1080p|720p|480p|4k|uhd|fhd|hd)[\\])_ .-]*$"),"")
            .trim()
        fun json()=JSONObject().put("account",account).put("path",path).put("id",id).put("bytes",bytes)
            .put("modified",modified).put("md5",md5).put("mime",mime)
        companion object{
            fun row(q:android.database.Cursor)=Member(q.getString(0),q.getString(1),q.getLong(2),q.getLong(3),q.getLong(4),q.getString(5),q.getString(6))
        }
    }
    private val video=setOf("video/mp4")
    private val packetAudio=setOf("audio/mp4","audio/x-m4a","audio/m4a")
    private val flac=setOf("audio/flac","audio/x-flac")
    private val wav=setOf("audio/wav","audio/x-wav","audio/wave","audio/vnd.wave")
    private val mp3=setOf("audio/mpeg","audio/mp3","audio/x-mp3")
    private val supported=video+packetAudio+flac+wav+mp3
    private fun supported(m:Member)=m.mime in supported
    private fun family(m:Member)=if(m.mime in video)"video" else "audio"
    private const val fields="scope,path,id,bytes,modified,md5,mime"
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus_media_duplicate_discovery.sqlite",null,2){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE frontier(scope TEXT PRIMARY KEY,generation INTEGER NOT NULL,revision INTEGER NOT NULL,path TEXT NOT NULL)")
            db.execSQL("""CREATE TABLE members(scope TEXT NOT NULL,id INTEGER NOT NULL,path TEXT NOT NULL,bytes INTEGER NOT NULL,
                modified INTEGER NOT NULL,md5 TEXT NOT NULL,mime TEXT NOT NULL,stem TEXT NOT NULL,family TEXT NOT NULL,
                after_peer INTEGER NOT NULL DEFAULT 0,complete INTEGER NOT NULL DEFAULT 0,retry_at INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(scope,id))""")
            db.execSQL("CREATE INDEX members_stem ON members(scope,family,stem,id)")
            db.execSQL("CREATE INDEX members_due ON members(scope,complete,retry_at,id)")
            db.execSQL("CREATE TABLE pair(key TEXT PRIMARY KEY,state TEXT NOT NULL,proof TEXT)")
            mp3Coverage(db,false)
        }
        private fun mp3Coverage(db:SQLiteDatabase,legacy:Boolean){
            db.execSQL("CREATE TABLE IF NOT EXISTS mp3_coverage(scope TEXT PRIMARY KEY,generation INTEGER NOT NULL,through_revision INTEGER NOT NULL,revision INTEGER NOT NULL DEFAULT -1,path TEXT NOT NULL DEFAULT '')")
            // Existing audio-only indexed backlog previously excluded MP3.
            // Retain every prior proof and the normal catalogue cursor.
            if(legacy)db.execSQL("INSERT OR IGNORE INTO mp3_coverage(scope,generation,through_revision) SELECT scope,generation,revision FROM frontier")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            check(oldVersion==1&&newVersion==2);mp3Coverage(db,true)
        }
    }
    private fun active(current:()->Boolean){if(!current()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Media comparison paused")}
    private fun allowed(m:Member,roots:List<String>)=roots.none{it=="/"||m.path==it||m.path.startsWith(it.trimEnd('/')+"/")}&&
        !m.path.startsWith("/Asterion Learning/")&&m.path.split('/').none{it=="Nexus publishing"}
    private data class Exact(val sha:String,val file:File)
    private fun <T> original(c:Context,m:Member,current:()->Boolean,block:(Exact)->T):T{
        active(current);check(NexusCloudIdentity.selected(c,m.uri)==m.remote)
        val retained=NexusCloudIdentity.verifiedRegistration(c,m.remote)
        if(retained!=null)return NexusCloudRetention.processingFile(c,retained){!current()}.use{block(Exact(retained.sha256,it.file))}
        return NexusProcessingScratch.obtain(c,{!current()}){check(m.bytes<=NexusPhoneBudget.spendable(c.cacheDir))}.use{lease->
            val result=FileOutputStream(lease.file).use{out->NexusCloudIdentity.verifySelectedTo(c,m.uri,m.path.substringAfterLast('/'),m.mime,m.remote,
                out,{!current()}){_,_->}.also{out.fd.sync()}}
            check(result.length==m.bytes&&current());block(Exact(result.sha256,lease.file))
        }
    }
    private data class Proof(val donorFirst:Boolean,val method:String,val durationUs:Long,val evidence:JSONObject)
    private fun <T> available(block:()->T):T?=try{block()}catch(f:IllegalArgumentException){null}
    private const val MP3_METHOD="mp3-exact-elementary-retained-metadata/1"
    private fun mp3Json(s:NexusMp3EditionEvidence.Source)=JSONObject().put("framesSha256",s.digest)
        .put("frames",s.frames).put("samples",s.samples).put("rate",s.rate).put("channels",s.channels)
        .put("id3v2",s.id3v2?:JSONObject.NULL).put("id3v1",s.id3v1?:JSONObject.NULL).put("bytes",s.bytes)
    /** A complete frame proof must also reopen as actual Android playable
     * media. The extractor resolves the usable duration (including gapless
     * declarations) for history migration; no technical duration estimate
     * substitutes for this independent reopen. */
    private fun mp3Duration(file:File,source:NexusMp3EditionEvidence.Source,current:()->Boolean):Long?{
        active(current)
        val extractor=android.media.MediaExtractor()
        try{
            extractor.setDataSource(file.path)
            val audio=(0 until extractor.trackCount).map{it to extractor.getTrackFormat(it)}
                .filter{it.second.getString(android.media.MediaFormat.KEY_MIME)=="audio/mpeg"}
            if(audio.size!=1)return null
            val (track,format)=audio.single()
            if(!format.containsKey(android.media.MediaFormat.KEY_DURATION)||
                format.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE)!=source.rate||
                format.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT)!=source.channels)return null
            val duration=format.getLong(android.media.MediaFormat.KEY_DURATION)
            if(duration<=0)return null
            extractor.selectTrack(track)
            // Confirm the actual first sample, not just container headers.
            if(extractor.sampleTrackIndex!=track||extractor.sampleTime<0L||
                extractor.readSampleData(java.nio.ByteBuffer.allocate(4096),0)<=0)return null
            active(current);return duration
        }catch(e:InterruptedIOException){throw e}
        catch(_:Exception){active(current);return null}
        finally{extractor.release()}
    }
    private fun compareMp3(left:Exact,right:Exact,current:()->Boolean):Proof?{
        val proof=NexusMp3EditionEvidence.compare(left.file,right.file){!current()}?:return null
        val old=if(proof.donorFirst)left else right;val next=if(proof.donorFirst)right else left
        val duration=mp3Duration(old.file,proof.prior,current)?:return null
        val keeperDuration=mp3Duration(next.file,proof.survivor,current)?:return null
        if(kotlin.math.abs(duration-keeperDuration)>1000L)return null
        return Proof(proof.donorFirst,MP3_METHOD,duration,JSONObject().put("prior",mp3Json(proof.prior))
            .put("successor",mp3Json(proof.survivor)).put("priorDurationUs",duration).put("survivorDurationUs",keeperDuration))
    }
    private fun compare(a:Member,b:Member,left:Exact,right:Exact,samePublisherMember:Boolean,current:()->Boolean):Proof?{
        val stop={!current()};active(current)
        if(left.sha==right.sha)return null // existing full SHA cohort owns exact copies
        if(a.mime in mp3&&b.mime in mp3)return compareMp3(left,right,current)
        if(a.mime in video&&b.mime in video){
            val p=available{NexusDownloadV11MediaEvidence.inspect(left.file,stop)}
            val q=available{NexusDownloadV11MediaEvidence.inspect(right.file,stop)}
            if(p!=null&&q!=null){
                val forward=NexusDownloadV11MediaEvidence.improvementKind(p,q,a.bytes,b.bytes)
                val reverse=NexusDownloadV11MediaEvidence.improvementKind(q,p,b.bytes,a.bytes)
                val method=forward?:reverse
                if(method!=null){
                    val old=if(forward!=null)p else q;val next=if(forward!=null)q else p
                    return Proof(forward!=null,method,old.tracks.filter{it.handler in setOf("vide","soun")}.maxOf{it.clockUs},
                        JSONObject().put("prior",old.json()).put("successor",next.json()))
                }
                if(samePublisherMember){
                    val donorFirst=a.bytes>b.bytes
                    val oldFile=if(donorFirst)left.file else right.file
                    val newFile=if(donorFirst)right.file else left.file
                    val old=if(donorFirst)p else q;val next=if(donorFirst)q else p
                    if(available{NexusDownloadV11MediaEvidence.selectedMainImprovement(oldFile,newFile,old,next,stop)}==true)
                        return Proof(donorFirst,"same-member-selected-original-audio-and-all-captions/1",
                            old.tracks.single{it.handler=="vide"}.clockUs,
                            JSONObject().put("prior",old.json()).put("successor",next.json()))
                }
            }
            // Complete native YUV proof of actual larger detail, or exact
            // same-resolution decoded re-encoding with smaller storage.
            fun spatial(x:Exact,y:Exact):NexusVideoSpatialEdition.Proof?=
                if(available{NexusVideoSpatialEdition.mayImprove(x.file,y.file)}==true)
                    available{NexusVideoSpatialEdition.improvement(x.file,y.file,x.sha,y.sha,stop)}
                else null
            val wide=spatial(left,right);if(wide!=null)return Proof(true,"decoded-avc-spatial",wide.durationUs,wide.json())
            val reverseWide=spatial(right,left);if(reverseWide!=null)return Proof(false,"decoded-avc-spatial",reverseWide.durationUs,reverseWide.json())
            val donorFirst=a.bytes>b.bytes
            val old=if(donorFirst)left else right;val next=if(donorFirst)right else left
            val exact=available{NexusVideoSpatialEdition.sameExtentReencoded(old.file,next.file,old.sha,next.sha,stop)}
            if(exact!=null)return Proof(donorFirst,"decoded-avc-same-extent",exact.durationUs,exact.json())
            return null
        }
        if(a.mime in packetAudio&&b.mime in packetAudio){
            val donorFirst=a.bytes>b.bytes
            val old=if(donorFirst)left else right;val next=if(donorFirst)right else left
            val p=available{NexusDownloadV11MediaEvidence.inspectAudioContainer(old.file,stop)}?:return null
            val q=available{NexusDownloadV11MediaEvidence.inspectAudioContainer(next.file,stop)}?:return null
            if(NexusDownloadV11MediaEvidence.audioImprovementKind(p,q,old.file.length(),next.file.length())!=null)
                return Proof(donorFirst,"m4a-exact-packets",p.tracks.maxOf{it.clockUs},JSONObject().put("prior",p.json()).put("successor",q.json()))
            return null
        }
        if(a.mime in flac&&b.mime in flac){
            val donorFirst=a.bytes>b.bytes
            val proof=available{NexusFlacEditionEvidence.improvement(if(donorFirst)left.file else right.file,
                if(donorFirst)right.file else left.file,stop)}?:return null
            return Proof(donorFirst,"flac-exact",proof.durationUs,proof.json())
        }
        if(a.mime in wav&&b.mime in flac||b.mime in wav&&a.mime in flac){
            val donorFirst=a.mime in wav
            val proof=available{NexusFlacEditionEvidence.waveImprovement(if(donorFirst)left.file else right.file,
                if(donorFirst)right.file else left.file,stop)}?:return null
            return Proof(donorFirst,"wav-flac-exact",proof.durationUs,proof.json())
        }
        return null
    }
    private fun evaluate(c:Context,db:SQLiteDatabase,m:Member,n:Member,current:()->Boolean):Boolean{
        val (a,b)=if(m.id<n.id)m to n else n to m
        if(family(a)!=family(b))return true
        val key=NexusCorpusProtocol.digest(JSONObject().put("first",a.json()).put("second",b.json()).put("kind","actual-media-equivalence/2"))
        val row=db.rawQuery("SELECT state,proof FROM pair WHERE key=?",arrayOf(key)).use{q->if(q.moveToFirst())q.getString(0) to q.getString(1)else null}
        if(row?.first in setOf("different","removed"))return true
        val activity=com.ailm.android.runtime.NexusAutomationActivityJournal.begin(c,
            com.ailm.android.runtime.NexusAutomationActivityJournal.Source(a.uri.toString(),a.path,family(a),
                a.account,a.id,a.bytes,a.modified,a.md5),"Duplicates","Comparing actual media originals",
            com.ailm.android.runtime.NexusAutomationActivityJournal.Detail(note=b.path))
        try{
        val evidence=if(row?.first=="proved")JSONObject(row.second)else{
            val samePublisherMember=NexusDownloadV11Store(c).use{
                b.id in it.mediaDuplicatePeers(a.account,a.id,a.bytes,a.md5,b.id-1L,1)
            }
            val observed=original(c,a,current){left->original(c,b,current){right->
                compare(a,b,left,right,samePublisherMember,current)?.let{proof->
                    val donor=if(proof.donorFirst)left else right;val keeper=if(proof.donorFirst)right else left
                    JSONObject().put("schema","asterion.verified-media-duplicate/1").put("donorFirst",proof.donorFirst)
                        .put("donorSha",donor.sha).put("survivorSha",keeper.sha).put("method",proof.method)
                        .put("durationUs",proof.durationUs).put("evidence",proof.evidence)
                        .put("witness",NexusCorpusProtocol.digest(proof.evidence))
                }
            }}
            active(current)
            if(observed==null){db.execSQL("INSERT OR REPLACE INTO pair VALUES(?,'different',NULL)",arrayOf(key))
                activity?.finish("Distinct originals retained");return true}
            observed.also{db.execSQL("INSERT OR REPLACE INTO pair VALUES(?,'proved',?)",arrayOf(key,it.toString()))}
        }
        val drop=if(evidence.getBoolean("donorFirst"))a else b
        val keeper=if(drop==a)b else a
        active(current)
        val proof=NexusCloudOperations.Cleanup("media-duplicate",evidence.getString("donorSha"),keeper.remote,keeper.modified,
            evidence.getString("survivorSha"),evidence.toString())
        val result=NexusCloudOperations.deleteAutomaticallyVerified(c,drop.uri,drop.remote,NexusCorpusProtocol.digest(evidence),proof,{!current()},current)
        if(result.state in setOf("DELETED","RESTORED")){
            db.execSQL("UPDATE pair SET state='removed' WHERE key=?",arrayOf(key))
            activity?.finish(if(result.state=="DELETED")"Verified duplicate decision complete" else "Distinct custody retained");return true
        }
        activity?.finish("Duplicate decision awaiting verification","unresolved")
        return false
        }catch(failure:Exception){
            val interrupted=!current()||Thread.currentThread().isInterrupted
            activity?.finish(if(interrupted)"Comparison interrupted" else "Comparison failed",
                if(interrupted)"interrupted" else "failed",
                com.ailm.android.runtime.NexusAutomationActivityJournal.Detail(note=failure.javaClass.simpleName))
            throw failure
        }finally{activity?.close()}
    }
    private fun admit(db:SQLiteDatabase,account:String,page:List<FgTeraboxSearchIndex.PreviewItem>,roots:List<String>,
                      mp3Only:Boolean,current:()->Boolean){
        for(row in page){
            active(current)
            val media=row.media
            val id=media.objectId.toLongOrNull()?:continue
            val md5=media.checksum?.takeIf{it.matches(Regex("[0-9a-f]{32}"))}?:continue
            val m=Member(account,media.path,id,media.size,FgCloudRevision.canonicalMillis(media.modified),md5,FgTeraboxClient.mime(media.name))
            if(m.bytes<=0||m.id<=0||m.modified<=0||!supported(m)||mp3Only&&m.mime !in mp3||!allowed(m,roots))continue
            db.execSQL("""INSERT INTO members(scope,id,path,bytes,modified,md5,mime,stem,family) VALUES(?,?,?,?,?,?,?,?,?)
                ON CONFLICT(scope,id) DO UPDATE SET path=excluded.path,bytes=excluded.bytes,modified=excluded.modified,
                    md5=excluded.md5,mime=excluded.mime,stem=excluded.stem,family=excluded.family,after_peer=0,complete=0,retry_at=0
                WHERE members.path<>excluded.path OR members.bytes<>excluded.bytes OR members.modified<>excluded.modified
                    OR members.md5<>excluded.md5 OR members.mime<>excluded.mime""",
                arrayOf(account,m.id,m.path,m.bytes,m.modified,m.md5,m.mime,m.stem,family(m)))
        }
    }
    private data class Mp3Cursor(val generation:Int,val through:Long,val revision:Long,val path:String)
    private fun mp3CoveragePage(db:SQLiteDatabase,index:FgTeraboxSearchIndex,account:String,generation:Int,roots:List<String>,current:()->Boolean):Boolean{
        val cursor=db.rawQuery("SELECT generation,through_revision,revision,path FROM mp3_coverage WHERE scope=?",arrayOf(account)).use{
            if(it.moveToFirst())Mp3Cursor(it.getInt(0),it.getLong(1),it.getLong(2),it.getString(3))else null
        }?:return false
        if(cursor.generation!=generation){
            // New catalogue generation has its own ordinary complete frontier.
            db.delete("mp3_coverage","scope=?",arrayOf(account));return false
        }
        val through=cursor.through
        val page=index.audioObservationMetadataPage(generation,cursor.revision,cursor.path,256)
        val selected=page.takeWhile{it.revision<=through}
        db.beginTransactionNonExclusive()
        try{
            admit(db,account,selected,roots,true,current)
            if(selected.size<256)db.delete("mp3_coverage","scope=?",arrayOf(account))
            else selected.last().let{db.execSQL("UPDATE mp3_coverage SET revision=?,path=? WHERE scope=?",
                arrayOf(it.revision,it.media.path,account))}
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return selected.size==256
    }
    @Synchronized fun run(c:Context,accounts:List<String>,keepGoing:()->Boolean,excluded:(String)->List<String>):Slice{
        if(!keepGoing())return Slice(false)
        var more=false;var retryAt=0L
        fun retry(value:Long){if(value>0)retryAt=if(retryAt==0L)value else minOf(retryAt,value)}
        Store(c).use{store->
            val db=store.writableDatabase
            for(account in accounts){
                if(!keepGoing())break
                try{
                    val client=FgTeraboxClient.forScope(c,account);client.requireScope(account)
                    FgTeraboxSearchIndex(c,client,account,null).use{index->
                        val frontier=index.previewFrontier()
                        if(frontier.generation<=0)return@use
                        val prior=db.rawQuery("SELECT generation,revision,path FROM frontier WHERE scope=?",arrayOf(account)).use{q->
                            if(q.moveToFirst()&&q.getInt(0)==frontier.generation)q.getLong(1) to q.getString(2)else -1L to ""}
                        val page=index.galleryAssessmentMetadataPage(frontier.generation,prior.first,prior.second,256)
                        val excludedRoots=excluded(account)
                        db.beginTransactionNonExclusive()
                        try{
                            admit(db,account,page,excludedRoots,false,keepGoing)
                            if(page.isNotEmpty()){
                                val end=page.last()
                                db.execSQL("INSERT OR REPLACE INTO frontier VALUES(?,?,?,?)",arrayOf(account,frontier.generation,end.revision,end.media.path))
                            }
                            db.setTransactionSuccessful()
                        }finally{db.endTransaction()}
                        // Independently catch up the old audio roster; this
                        // call must run even when the ordinary page is full.
                        val mp3More=mp3CoveragePage(db,index,account,frontier.generation,excludedRoots,keepGoing)
                        more=more||page.size==256||mp3More
                        val now=System.currentTimeMillis()
                        val work=db.rawQuery("SELECT $fields,after_peer FROM members WHERE scope=? AND complete=0 AND retry_at<=? ORDER BY retry_at,id LIMIT 1",
                            arrayOf(account,now.toString())).use{q->if(q.moveToFirst())Member.row(q) to q.getLong(7)else null}
                        if(work!=null){
                            val (m,after)=work
                            fun valid(member:Member)=keepGoing()&&allowed(member,excluded(account))&&
                                index.duplicateMemberCurrent(frontier.generation,member.path,member.id,member.bytes,member.modified,member.md5)
                            if(!valid(m)){
                                // A paused switch is not proof of departure.
                                // Preserve the exact pending member and its keyset.
                                if(!keepGoing())return Slice(false)
                                if(frontier.complete)db.delete("members","scope=? AND id=? AND path=?",arrayOf(account,m.id.toString(),m.path))
                                else db.execSQL("UPDATE members SET retry_at=? WHERE scope=? AND id=?",arrayOf(now+15*60_000L,account,m.id))
                            }else{
                                val sameName=db.rawQuery("SELECT id FROM members WHERE scope=? AND family=? AND stem=? AND id>? AND id<>? ORDER BY id LIMIT 64",
                                    arrayOf(account,family(m),m.stem,after.toString(),m.id.toString())).use{q->buildList{while(q.moveToNext())add(q.getLong(0))}}
                                val sameSource=NexusDownloadV11Store(c).use{it.mediaDuplicatePeers(account,m.id,m.bytes,m.md5,after,64)}
                                val next=(sameName+sameSource).distinct().sorted().firstOrNull()
                                if(!keepGoing())return Slice(false)
                                if(next==null)db.execSQL("UPDATE members SET complete=1 WHERE scope=? AND id=?",arrayOf(account,m.id))
                                else{
                                    val other=db.rawQuery("SELECT $fields FROM members WHERE scope=? AND id=?",arrayOf(account,next.toString())).use{q->
                                        if(q.moveToFirst())Member.row(q)else null}
                                    val done=try{other==null||!valid(other)||evaluate(c,db,m,other){valid(m)&&valid(other)}}
                                        catch(failure:Exception){if(!keepGoing()||failure is InterruptedException)throw failure;false}
                                    if(!keepGoing())return Slice(false)
                                    if(done)db.execSQL("UPDATE members SET after_peer=?,retry_at=0 WHERE scope=? AND id=? AND after_peer=?",
                                        arrayOf(next,account,m.id,after))
                                    else db.execSQL("UPDATE members SET retry_at=? WHERE scope=? AND id=?",arrayOf(now+15*60_000L,account,m.id))
                                }
                                more=true
                            }
                        }
                        val due=db.rawQuery("SELECT MIN(retry_at) FROM members WHERE scope=? AND complete=0",arrayOf(account)).use{q->
                            if(q.moveToFirst()&&!q.isNull(0))q.getLong(0)else null}
                        if(due!=null){if(due<=now)more=true else retry(due)}
                    }
                }catch(failure:Exception){if(!keepGoing()||failure is InterruptedException)break;retry(System.currentTimeMillis()+15*60_000L)}
            }
        }
        return Slice(more,retryAt)
    }
}
