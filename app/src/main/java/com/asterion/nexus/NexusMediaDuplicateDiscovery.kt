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
            .put("modified",FgCloudRevision.canonicalMillis(modified)).put("md5",md5).put("mime",mime)
        companion object{
            fun row(q:android.database.Cursor)=Member(q.getString(0),q.getString(1),q.getLong(2),q.getLong(3),q.getLong(4),q.getString(5),q.getString(6))
        }
    }
    private val video=setOf("video/mp4")
    private val packetAudio=setOf("audio/mp4","audio/x-m4a","audio/m4a")
    private val flac=setOf("audio/flac","audio/x-flac")
    private val wav=setOf("audio/wav","audio/x-wav","audio/wave","audio/vnd.wave")
    private val mp3=setOf("audio/mpeg","audio/mp3","audio/x-mp3")
    private fun supported(m:Member)=m.mime.startsWith("audio/")||m.mime.startsWith("video/")
    private fun family(m:Member)=if(m.mime.startsWith("video/"))"video" else "audio"
    private const val fields="scope,path,id,bytes,modified,md5,mime"
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus_media_duplicate_discovery.sqlite",null,4){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE frontier(scope TEXT PRIMARY KEY,generation INTEGER NOT NULL,revision INTEGER NOT NULL,path TEXT NOT NULL)")
            db.execSQL("""CREATE TABLE members(scope TEXT NOT NULL,id INTEGER NOT NULL,path TEXT NOT NULL,bytes INTEGER NOT NULL,
                modified INTEGER NOT NULL,md5 TEXT NOT NULL,mime TEXT NOT NULL,stem TEXT NOT NULL,family TEXT NOT NULL,
                after_peer INTEGER NOT NULL DEFAULT 0,complete INTEGER NOT NULL DEFAULT 0,retry_at INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(scope,id))""")
            db.execSQL("CREATE INDEX members_stem ON members(scope,family,stem,id)")
            db.execSQL("CREATE INDEX members_due ON members(scope,complete,retry_at,id)")
            db.execSQL("CREATE TABLE pair(key TEXT PRIMARY KEY,state TEXT NOT NULL,proof TEXT)")
            mp3Coverage(db,false)
            reviewSchema(db,false)
            discoverySchema(db)
        }
        private fun mp3Coverage(db:SQLiteDatabase,legacy:Boolean){
            db.execSQL("CREATE TABLE IF NOT EXISTS mp3_coverage(scope TEXT PRIMARY KEY,generation INTEGER NOT NULL,through_revision INTEGER NOT NULL,revision INTEGER NOT NULL DEFAULT -1,path TEXT NOT NULL DEFAULT '')")
            // Existing audio-only indexed backlog previously excluded MP3.
            // Retain every prior proof and the normal catalogue cursor.
            if(legacy)db.execSQL("INSERT OR IGNORE INTO mp3_coverage(scope,generation,through_revision) SELECT scope,generation,revision FROM frontier")
        }
        private fun reviewSchema(db:SQLiteDatabase,legacy:Boolean){
            db.execSQL("CREATE TABLE IF NOT EXISTS decoded_review(key TEXT PRIMARY KEY,scope TEXT NOT NULL,body TEXT NOT NULL,state TEXT NOT NULL,updated INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS decoded_review_queue ON decoded_review(state,scope,updated,key)")
            db.execSQL("CREATE INDEX IF NOT EXISTS decoded_review_reconcile ON decoded_review(scope,key) WHERE state='pending'")
            db.execSQL("CREATE TABLE IF NOT EXISTS decoded_review_cursor(scope TEXT PRIMARY KEY,after_key TEXT NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS decoded_coverage(scope TEXT NOT NULL,kind TEXT NOT NULL,generation INTEGER NOT NULL,through_revision INTEGER NOT NULL,revision INTEGER NOT NULL DEFAULT -1,path TEXT NOT NULL DEFAULT '',PRIMARY KEY(scope,kind))")
            if(legacy)for(kind in listOf("audio","video"))db.execSQL("INSERT OR IGNORE INTO decoded_coverage(scope,kind,generation,through_revision) SELECT scope,?,generation,revision FROM frontier",arrayOf(kind))
        }
        private fun discoverySchema(db:SQLiteDatabase){
            db.execSQL("ALTER TABLE members ADD COLUMN probe_complete INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE members ADD COLUMN probe_retry_at INTEGER NOT NULL DEFAULT 0")
            db.execSQL("CREATE INDEX members_probe_due ON members(scope,probe_complete,probe_retry_at,id)")
            db.execSQL("""CREATE TABLE discovery_keys(scope TEXT NOT NULL,id INTEGER NOT NULL,key TEXT NOT NULL,
                duration INTEGER NOT NULL, PRIMARY KEY(scope,id,key))""")
            db.execSQL("CREATE INDEX discovery_by_content ON discovery_keys(scope,key,duration,id)")
            db.execSQL("CREATE INDEX discovery_by_member ON discovery_keys(scope,id,key,duration)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            check(oldVersion in 1..3&&newVersion==4)
            if(oldVersion<2)mp3Coverage(db,true)
            if(oldVersion<3)reviewSchema(db,true)
            discoverySchema(db)
        }
    }
    private fun clocks(m:Member)=listOf(m.modified,m.modified/1000L,FgCloudRevision.canonicalMillis(m.modified))
        .distinct().filter{it>0&&FgCloudRevision.canonicalMillis(it)==FgCloudRevision.canonicalMillis(m.modified)}
    private fun indexedCurrent(index:FgTeraboxSearchIndex,generation:Int,m:Member)=clocks(m).any{
        index.duplicateMemberCurrent(generation,m.path,m.id,m.bytes,it,m.md5)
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
    data class ReviewCase(val key:String,val account:String,val firstUri:android.net.Uri,val firstName:String,
                          val secondUri:android.net.Uri,val secondName:String,val witness:JSONObject,val state:String,val updated:Long,val available:Boolean)
    private fun member(o:JSONObject)=Member(o.getString("account"),o.getString("path"),o.getLong("id"),o.getLong("bytes"),
        o.getLong("modified"),o.getString("md5"),o.getString("mime"))
    private fun reviewCase(c:Context,key:String,body:String,state:String,updated:Long):ReviewCase?{
        val value=JSONObject(body);val left=member(value.getJSONObject("first"));val right=member(value.getJSONObject("second"))
        fun retained(m:Member,sha:String):Boolean{
            val row=NexusRegistry(c).remote(m.account,m.id)?:return false
            val indexed=FgTeraboxSearchIndex.cachedPreviewMetadata(c,m.account,m.path,m.bytes)?:return false
            return indexed.objectId==m.id.toString()&&indexed.checksum==m.md5&&FgCloudRevision.canonicalMillis(indexed.modified)==FgCloudRevision.canonicalMillis(m.modified)&&
                row.path==m.path&&row.length==m.bytes&&row.md5==m.md5&&row.sha256==sha&&
                NexusRegistry(c).hasVerifiedCloudLocation(row)&&com.openlocal.office.core.FgTeraboxClient.retainedScopeActive(c,m.account)
        }
        val available=retained(left,value.getString("firstSha"))&&retained(right,value.getString("secondSha"))
        return ReviewCase(key,left.account,left.uri,left.path.substringAfterLast('/'),right.uri,right.path.substringAfterLast('/'),
            value.getJSONObject("witness"),state,updated,available)
    }
    private fun reviewQuery(c:Context,accounts:Set<String>,state:String,offset:Long,limit:Int,key:String?=null):List<ReviewCase>{
        if(accounts.isEmpty())return emptyList()
        return Store(c).use{h->
            val args=accounts.toList()+state+(if(key!=null)listOf(key)else emptyList())+listOf(limit.toString(),offset.toString())
            h.readableDatabase.rawQuery("SELECT key,body,state,updated FROM decoded_review WHERE scope IN ("+accounts.joinToString(","){"?"}+") AND state=?"+
                (if(key!=null)" AND key=?" else "")+(if(state=="pending")" ORDER BY updated,key" else " ORDER BY updated DESC,key")+" LIMIT ? OFFSET ?",args.toTypedArray()).use{q->
                buildList{while(q.moveToNext())reviewCase(c,q.getString(0),q.getString(1),q.getString(2),q.getLong(3))?.let(::add)}
            }
        }
    }
    fun reviewCount(c:Context,accounts:Set<String>):Long{
        if(accounts.isEmpty())return 0L
        return Store(c).use{h->h.readableDatabase.rawQuery("SELECT COUNT(*) FROM decoded_review WHERE state='pending' AND scope IN ("+accounts.joinToString(","){"?"}+")",
            accounts.toTypedArray()).use{q->q.moveToFirst();q.getLong(0)}}
    }
    fun reviewAt(c:Context,accounts:Set<String>,offset:Long)=reviewQuery(c,accounts,"pending",offset,1).firstOrNull()
    fun reviewAnchor(c:Context,accounts:Set<String>,key:String):Pair<Long,ReviewCase>?{
        val row=reviewQuery(c,accounts,"pending",0,1,key).firstOrNull()?:return null
        val rank=Store(c).use{h->h.readableDatabase.rawQuery("SELECT COUNT(*) FROM decoded_review WHERE state='pending' AND scope IN ("+accounts.joinToString(","){"?"}+") AND (updated<? OR (updated=? AND key<?))",
            (accounts.toList()+listOf(row.updated.toString(),row.updated.toString(),row.key)).toTypedArray()).use{it.moveToFirst();it.getLong(0)}}
        return rank to row
    }
    fun reviewHistory(c:Context,accounts:Set<String>)=(reviewQuery(c,accounts,"kept",0,50)+reviewQuery(c,accounts,"related",0,50)).sortedByDescending{it.updated}
    fun decideReview(c:Context,row:ReviewCase,decision:String):Boolean{
        if(decision !in setOf("kept","related","pending"))return false
        if(decision=="pending"&&row.state=="pending"||decision!="pending"&&row.state!="pending")return false
        return Store(c).use{h->
            val current=h.readableDatabase.rawQuery("SELECT body FROM decoded_review WHERE key=? AND state=? AND updated=?",arrayOf(row.key,row.state,row.updated.toString())).use{if(it.moveToFirst())it.getString(0)else null}?:return@use false
            val exact=reviewCase(c,row.key,current,row.state,row.updated)?:return@use false
            if(!exact.available||exact.firstUri!=row.firstUri||exact.secondUri!=row.secondUri)return@use false
            val stored=JSONObject(current)
            val a=member(stored.getJSONObject("first"));val b=member(stored.getJSONObject("second"))
            if(!runCatching{NexusCloudIdentity.selected(c,exact.firstUri)==a.remote&&NexusCloudIdentity.selected(c,exact.secondUri)==b.remote}.getOrDefault(false))return@use false
            val values=android.content.ContentValues().apply{put("state",decision);put("updated",System.currentTimeMillis())}
            h.writableDatabase.update("decoded_review",values,"key=? AND state=? AND updated=?",arrayOf(row.key,row.state,row.updated.toString()))==1
        }
    }
    private fun offerReview(db:SQLiteDatabase,key:String,a:Member,b:Member,left:Exact,right:Exact,current:()->Boolean):Boolean{
        // Unsupported or interrupted decoding remains retryable; only an
        // actual completed negative comparison may close this candidate.
        val witness=NexusMediaReviewAgreement.compare(left.file,right.file){!current()}?:return false
        active(current)
        val body=JSONObject().put("first",a.json()).put("second",b.json()).put("firstSha",left.sha).put("secondSha",right.sha)
            .put("witness",witness)
        fun identity(m:Member,sha:String)=JSONObject().put("id",m.id).put("bytes",m.bytes).put("md5",m.md5).put("sha",sha)
        val stable=NexusCorpusProtocol.digest(JSONObject().put("scope",a.account).put("first",identity(a,left.sha)).put("second",identity(b,right.sha)))
        db.beginTransactionNonExclusive()
        try{
            db.execSQL("""INSERT INTO decoded_review VALUES(?,?,?,'pending',?)
                ON CONFLICT(key) DO UPDATE SET body=excluded.body,state=CASE WHEN decoded_review.state='superseded' THEN 'pending' ELSE decoded_review.state END
                WHERE decoded_review.body<>excluded.body""",
                arrayOf(stable,a.account,body.toString(),System.currentTimeMillis()))
            db.execSQL("INSERT OR REPLACE INTO pair VALUES(?,'review',NULL)",arrayOf(key))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
    }
    private fun evaluate(c:Context,db:SQLiteDatabase,m:Member,n:Member,current:()->Boolean):Boolean{
        val (a,b)=if(m.id<n.id)m to n else n to m
        if(family(a)!=family(b))return true
        val key=NexusCorpusProtocol.digest(JSONObject().put("first",a.json()).put("second",b.json()).put("kind","actual-media-equivalence/2"))
        val row=db.rawQuery("SELECT state,proof FROM pair WHERE key=?",arrayOf(key)).use{q->if(q.moveToFirst())q.getString(0) to q.getString(1)else null}
        if(row?.first in setOf("distinct-checked","removed","review"))return true
        val activity=com.ailm.android.runtime.NexusAutomationActivityJournal.begin(c,
            com.ailm.android.runtime.NexusAutomationActivityJournal.Source(a.uri.toString(),a.path,family(a),
                a.account,a.id,a.bytes,a.modified,a.md5),"Duplicates","Comparing actual media originals",
            com.ailm.android.runtime.NexusAutomationActivityJournal.Detail(note=b.path))
        try{
        val evidence=if(row?.first=="proved")JSONObject(row.second)else{
            val samePublisherMember=NexusDownloadV11Store(c).use{
                b.id in it.mediaDuplicatePeers(a.account,a.id,a.bytes,a.md5,b.id-1L,1)
            }
            var offered=false
            val observed=original(c,a,current){left->original(c,b,current){right->
                val proof=if(row?.first=="different")null else compare(a,b,left,right,samePublisherMember,current)
                if(proof==null&&left.sha!=right.sha)offered=offerReview(db,key,a,b,left,right,current)
                proof?.let{
                    val donor=if(proof.donorFirst)left else right;val keeper=if(proof.donorFirst)right else left
                    JSONObject().put("schema","asterion.verified-media-duplicate/1").put("donorFirst",proof.donorFirst)
                        .put("donorSha",donor.sha).put("survivorSha",keeper.sha).put("method",proof.method)
                        .put("durationUs",proof.durationUs).put("evidence",proof.evidence)
                        .put("witness",NexusCorpusProtocol.digest(proof.evidence))
                }
            }}
            active(current)
            if(observed==null){
                if(!offered)db.execSQL("INSERT OR REPLACE INTO pair VALUES(?,'distinct-checked',NULL)",arrayOf(key))
                activity?.finish(if(offered)"Decoded similarity requires review" else "No equivalent rendition established",if(offered)"unresolved" else "complete")
                return true
            }
            observed.also{db.execSQL("INSERT OR REPLACE INTO pair VALUES(?,'proved',?)",arrayOf(key,it.toString()))}
        }
        val drop=if(evidence.getBoolean("donorFirst"))a else b
        val keeper=if(drop==a)b else a
        active(current)
        val proof=NexusCloudOperations.Cleanup("media-duplicate",evidence.getString("donorSha"),keeper.remote,FgCloudRevision.canonicalMillis(keeper.modified),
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
            val m=Member(account,media.path,id,media.size,media.modified,md5,FgTeraboxClient.mime(media.name))
            if(m.bytes<=0||m.id<=0||m.modified<=0||!supported(m)||mp3Only&&m.mime !in mp3||!allowed(m,roots))continue
            // A new physical path or modified timestamp invalidates the
            // comparison cursor, but already measured content keys remain
            // reusable only when byte identity and the admitted media type
            // still match. No stale key survives a changed original.
            db.execSQL("""DELETE FROM discovery_keys WHERE scope=? AND id=? AND EXISTS(
                SELECT 1 FROM members WHERE scope=? AND id=? AND (bytes<>? OR md5<>? OR mime<>?))""",
                arrayOf(account,m.id,account,m.id,m.bytes,m.md5,m.mime))
            db.execSQL("""INSERT INTO members(scope,id,path,bytes,modified,md5,mime,stem,family) VALUES(?,?,?,?,?,?,?,?,?)
                ON CONFLICT(scope,id) DO UPDATE SET path=excluded.path,bytes=excluded.bytes,modified=excluded.modified,
                    md5=excluded.md5,mime=excluded.mime,stem=excluded.stem,family=excluded.family,after_peer=0,complete=0,retry_at=0,
                    probe_complete=CASE WHEN members.bytes=excluded.bytes AND members.md5=excluded.md5 AND members.mime=excluded.mime THEN members.probe_complete ELSE 0 END,
                    probe_retry_at=0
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
    private fun reconcileReviewPage(db:SQLiteDatabase,index:FgTeraboxSearchIndex,account:String,generation:Int,current:()->Boolean):Boolean{
        val after=db.rawQuery("SELECT after_key FROM decoded_review_cursor WHERE scope=?",arrayOf(account)).use{
            if(it.moveToFirst())it.getString(0)else ""
        }
        val page=db.rawQuery("SELECT key,body FROM decoded_review WHERE scope=? AND state='pending' AND key>? ORDER BY key LIMIT 32",arrayOf(account,after)).use{
            q->buildList{while(q.moveToNext())add(q.getString(0) to q.getString(1))}
        }
        fun gone(m:Member)=!indexedCurrent(index,generation,m)&&clocks(m).any{
            index.duplicateMemberSuperseded(generation,m.path,m.id,m.bytes,it,m.md5)
        }
        for((key,body) in page){
            active(current)
            val pair=JSONObject(body)
            if(gone(member(pair.getJSONObject("first")))||gone(member(pair.getJSONObject("second"))))
                db.execSQL("UPDATE decoded_review SET state='superseded' WHERE key=? AND state='pending' AND body=?",arrayOf(key,body))
            db.execSQL("INSERT OR REPLACE INTO decoded_review_cursor VALUES(?,?)",arrayOf(account,key))
        }
        if(page.size<32)db.execSQL("INSERT OR REPLACE INTO decoded_review_cursor VALUES(?, '')",arrayOf(account))
        return page.size==32
    }
    private fun decodedCoveragePage(db:SQLiteDatabase,index:FgTeraboxSearchIndex,account:String,generation:Int,roots:List<String>,current:()->Boolean):Boolean{
        val cursor=db.rawQuery("SELECT kind,generation,through_revision,revision,path FROM decoded_coverage WHERE scope=? ORDER BY kind LIMIT 1",arrayOf(account)).use{
            if(it.moveToFirst())it.getString(0) to Mp3Cursor(it.getInt(1),it.getLong(2),it.getLong(3),it.getString(4))else null
        }?:return false
        val (kind,position)=cursor
        if(position.generation!=generation){db.delete("decoded_coverage","scope=? AND kind=?",arrayOf(account,kind));return true}
        val page=if(kind=="audio")index.audioObservationMetadataPage(generation,position.revision,position.path,256)
            else index.videoObservationMetadataPage(generation,position.revision,position.path,256)
        val selected=page.takeWhile{it.revision<=position.through}
        db.beginTransactionNonExclusive()
        try{
            admit(db,account,selected,roots,false,current)
            for(row in selected){
                active(current)
                // Revisit previous exact-only candidate pairs once for this
                // new evidence method; earlier resolved proofs remain intact.
                val id=row.media.objectId.toLongOrNull()?:continue
                db.execSQL("UPDATE members SET complete=0,after_peer=0 WHERE scope=? AND id=? AND complete=1",arrayOf(account,id))
            }
            if(selected.size<256)db.delete("decoded_coverage","scope=? AND kind=?",arrayOf(account,kind))
            else selected.last().let{db.execSQL("UPDATE decoded_coverage SET revision=?,path=? WHERE scope=? AND kind=?",
                arrayOf(it.revision,it.media.path,account,kind))}
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
    }
    /** Exact provider revision binding precedes content-only candidate
     * indexing through the existing cancellable range source. Full-byte
     * source verification is reserved for actual candidate comparisons.
     * A failed decode leaves this independent frontier pending. On a new
     * success, reset its peer cursor so earlier lower-id works are searched
     * too. Existing pair proofs remain valid and are not recalculated. */
    private fun probe(c:Context,db:SQLiteDatabase,m:Member,current:()->Boolean):Boolean{
        active(current)
        val provider=FgTeraboxClient.forScope(c,m.account);provider.requireScope(m.account)
        val pin=FgCloudRevision.Selection(m.path,m.id,m.bytes,m.modified,m.md5)
        pin.requireDetails(provider.selectedFileMetadata(m.path))
        val measured=com.openlocal.office.core.FgRounderVideoPreviews.originalMetadataSource(provider,pin){!current()}.use{source->
            NexusMediaReviewAgreement.discovery(source){!current()}
        }
        active(current);provider.requireScope(m.account);pin.requireDetails(provider.selectedFileMetadata(m.path))
        db.beginTransactionNonExclusive()
        try{
            check(current())
            val exact=arrayOf(m.account,m.id.toString(),m.path,m.bytes.toString(),m.modified.toString(),m.md5,m.mime)
            check(db.rawQuery("SELECT 1 FROM members WHERE scope=? AND id=? AND path=? AND bytes=? AND modified=? AND md5=? AND mime=? AND probe_complete=0",exact).use{it.moveToFirst()})
            db.delete("discovery_keys","scope=? AND id=?",arrayOf(m.account,m.id.toString()))
            for(key in measured.keys){
                active(current)
                db.execSQL("INSERT INTO discovery_keys VALUES(?,?,?,?)",arrayOf(m.account,m.id,key,measured.durationMs))
            }
            db.execSQL("UPDATE members SET probe_complete=1,probe_retry_at=0,after_peer=0,complete=0,retry_at=0 WHERE scope=? AND id=?",arrayOf(m.account,m.id))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
    }
    private fun contentPeers(db:SQLiteDatabase,m:Member,after:Long):List<Long> =
        db.rawQuery("""SELECT k.id FROM discovery_keys a INDEXED BY discovery_by_member CROSS JOIN discovery_keys k INDEXED BY discovery_by_content
            ON k.scope=a.scope AND k.key=a.key AND k.duration BETWEEN a.duration-max(100,a.duration/100) AND a.duration+max(100,a.duration/100)
            JOIN members peer ON peer.scope=k.scope AND peer.id=k.id AND peer.family=?
            WHERE a.scope=? AND a.id=? AND k.id>? AND k.id<>a.id
            GROUP BY k.id HAVING COUNT(*)>=2 ORDER BY k.id LIMIT 64""",
            arrayOf(family(m),m.account,m.id.toString(),after.toString())).use{q->buildList{while(q.moveToNext())add(q.getLong(0))}}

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
                        val reviewMore=decodedCoveragePage(db,index,account,frontier.generation,excludedRoots,keepGoing)
                        more=more||page.size==256||mp3More||reviewMore
                        if(frontier.complete){val pendingReviewSweep=reconcileReviewPage(db,index,account,frontier.generation,keepGoing);more=more||pendingReviewSweep}
                        val now=System.currentTimeMillis()
                        fun valid(member:Member)=keepGoing()&&allowed(member,excluded(account))&&indexedCurrent(index,frontier.generation,member)
                        // Independent keyset-free pending queue, including
                        // migration of every preexisting media member.
                        // Process one probe and one existing pair per
                        // cooperative slice; neither blocks the other.
                        val candidate=db.rawQuery("SELECT $fields FROM members WHERE scope=? AND probe_complete=0 AND probe_retry_at<=? ORDER BY probe_retry_at,id LIMIT 1",
                            arrayOf(account,now.toString())).use{q->if(q.moveToFirst())Member.row(q)else null}
                        if(candidate!=null){
                            if(!valid(candidate)){
                                if(!keepGoing())return Slice(false)
                                if(frontier.complete){
                                    db.beginTransactionNonExclusive()
                                    try{
                                        db.delete("discovery_keys","scope=? AND id=?",arrayOf(account,candidate.id.toString()))
                                        db.delete("members","scope=? AND id=? AND path=?",arrayOf(account,candidate.id.toString(),candidate.path))
                                        db.setTransactionSuccessful()
                                    }finally{db.endTransaction()}
                                }else db.execSQL("UPDATE members SET probe_retry_at=? WHERE scope=? AND id=?",arrayOf(now+15*60_000L,account,candidate.id))
                            }else try{probe(c,db,candidate){valid(candidate)}}catch(failure:Exception){
                                if(!keepGoing()||failure is InterruptedException)throw failure
                                db.execSQL("UPDATE members SET probe_retry_at=? WHERE scope=? AND id=?",arrayOf(now+15*60_000L,account,candidate.id))
                            }
                            more=true
                        }
                        val probeDue=db.rawQuery("SELECT MIN(probe_retry_at) FROM members WHERE scope=? AND probe_complete=0",arrayOf(account)).use{q->
                            if(q.moveToFirst()&&!q.isNull(0))q.getLong(0)else null}
                        if(probeDue!=null){if(probeDue<=now)more=true else retry(probeDue)}
                        val work=db.rawQuery("SELECT $fields,after_peer FROM members WHERE scope=? AND complete=0 AND retry_at<=? ORDER BY retry_at,id LIMIT 1",
                            arrayOf(account,now.toString())).use{q->if(q.moveToFirst())Member.row(q) to q.getLong(7)else null}
                        if(work!=null){
                            val (m,after)=work
                            if(!valid(m)){
                                // A paused switch is not proof of departure.
                                // Preserve the exact pending member and its keyset.
                                if(!keepGoing())return Slice(false)
                                if(frontier.complete){
                                    db.beginTransactionNonExclusive()
                                    try{
                                        db.delete("discovery_keys","scope=? AND id=?",arrayOf(account,m.id.toString()))
                                        db.delete("members","scope=? AND id=? AND path=?",arrayOf(account,m.id.toString(),m.path))
                                        db.setTransactionSuccessful()
                                    }finally{db.endTransaction()}
                                }else db.execSQL("UPDATE members SET retry_at=? WHERE scope=? AND id=?",arrayOf(now+15*60_000L,account,m.id))
                            }else{
                                val sameName=db.rawQuery("SELECT id FROM members WHERE scope=? AND family=? AND stem=? AND id>? AND id<>? ORDER BY id LIMIT 64",
                                    arrayOf(account,family(m),m.stem,after.toString(),m.id.toString())).use{q->buildList{while(q.moveToNext())add(q.getLong(0))}}
                                val sameSource=NexusDownloadV11Store(c).use{it.mediaDuplicatePeers(account,m.id,m.bytes,m.md5,after,64)}
                                val sameContent=contentPeers(db,m,after)
                                val next=(sameName+sameSource+sameContent).distinct().sorted().firstOrNull()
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
