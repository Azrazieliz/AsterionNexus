package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import com.ailm.android.runtime.CorePreferenceEvidence
import com.ailm.android.runtime.PersonalRating
import com.ailm.android.runtime.StandaloneRuntime
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import org.json.JSONObject

/** Ordinary Review for exact retained works not already covered by native
 * artwork Review. Indexed raw predictions are only candidate locators: current
 * explicit ratings (including clears), source custody, model dependency and
 * calibrated uncertainty are checked again. Nothing here deletes, moves,
 * labels Junk or records appreciation. */
internal object NexusFilePreferenceReview {
    private class Decisions(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-file-preference-review.db",null,2){
        private fun createUndoQueue(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE IF NOT EXISTS undo_pending(sequence INTEGER PRIMARY KEY AUTOINCREMENT,
                k TEXT NOT NULL,witness TEXT NOT NULL,sha TEXT,account TEXT,object_id INTEGER,
                bytes INTEGER,modified INTEGER,md5 TEXT,UNIQUE(k,witness))""")
        }
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE dismissals(k TEXT PRIMARY KEY,witness TEXT NOT NULL)")
            createUndoQueue(db)
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            require(oldVersion==1&&newVersion==2)
            createUndoQueue(db)
        }
    }
    data class Source(val sha:String?,val uri:Uri,val mime:String,val name:String,val account:String?=null,
                      val cloud: FgCloudRevision.Selection?=null,val location:Long?=null)
    data class Row(val key:String,val source:Source,val score:Int,val manual:Boolean,val confidence:Double?,val witness:String,
                   val manualAt:Long?=null,val kept: NexusRatingKeepBinding.Proof?=null)
    data class Page(val rows:List<Row>,val next:String?,val scanned:Int,val awaitingSources:List<String> = emptyList(),val awaitingCloud:List<CloudWait> = emptyList())
    data class CloudWait(val account:String,val id:Long,val bytes:Long,val modified:Long,val md5:String)
    data class AutomaticCandidate(val row:Row?,val awaiting:Boolean)
    data class AutomaticAliasPage(val targets:List<CloudWait>,val afterAccount:String,val afterId:Long,
                                  val complete:Boolean,val awaiting:Boolean)
    private val shaPattern=Regex("[0-9a-f]{64}")
    private fun nonCore(c:Context,s:Source):Boolean{
        val cloud=s.cloud;val account=s.account
        if(cloud!=null&&account!=null&&cloud.md5!=null){
            // Exact current Core ownership/Keep has precedence regardless
            // of a filename-derived MIME, including extensionless or
            // mislabeled originals before independent SHA registration.
            // If the binding database is temporarily unavailable the
            // caller retains this exact pending work, not a false non-Core
            // authorization or a false completed assessment.
            return !StandaloneRuntime.hasExactCoreCloudRatingBinding(c,account,cloud.objectId,cloud.path,cloud.size,cloud.modified,checkNotNull(cloud.md5))&&
                (s.sha==null||!StandaloneRuntime.hasExactCoreRatingSource(c,s.sha,account,cloud.objectId,cloud.path,cloud.size,cloud.modified,checkNotNull(cloud.md5)))
        }
        return s.sha==null||StandaloneRuntime.retainedPreferenceWork(c,s.sha)==null
    }
    private fun cloudSource(c:Context,account:String,objectId:Long,bytes:Long,md5:String,expectedModified:Long?=null,
                            sha:String?=null,mime:String?=null,liveFallback:Boolean=false,knownPath:String?=null):Source?{
        val selected=FgTeraboxSearchIndex.currentExactObjectLocation(c,account,objectId,bytes,md5)?:run{
            if(!liveFallback)return null
            val candidate=FgTeraboxSearchIndex.ratingRevalidationCandidate(c,account,objectId,bytes,md5)
            val path=candidate?.path?:knownPath?:return null
            val client=FgTeraboxClient.forScope(c,account)
            val actual=try{NexusCloudOperations.exactFileDetails(client,account,path)}catch(e:Exception){
                if(Thread.currentThread().isInterrupted)throw e
                return null
            }
            val modified=FgCloudRevision.fromProviderSeconds(FgCloudRevision.number(actual,"server_mtime",-1))
            if(actual.optString("path")!=path||FgCloudRevision.number(actual,"isdir",-1)!=0L||
                FgCloudRevision.number(actual,"fs_id",-1)!=objectId||FgCloudRevision.number(actual,"size",-1)!=bytes||modified<=0L||
                FgCloudRevision.checksum(actual.optString("md5"))!=md5)return null
            client.requireScope(account)
            FgCloudRevision.Selection(path,objectId,bytes,modified,md5)
        }
        if(expectedModified!=null&&selected.modified!=FgCloudRevision.canonicalMillis(expectedModified))return null
        val name=selected.path.substringAfterLast('/')
        return Source(sha,FgTeraboxDocumentsProvider.uriForAccountSelection(account,selected),
            mime?:FgTeraboxClient.mime(name),name,account,selected)
    }
    private fun sourceForSha(c:Context,registry:NexusRegistry,db:SQLiteDatabase,sha:String,scopes:Set<String>,signal:CancellationSignal,automatic:Boolean=false):Source?{
        db.rawQuery("""SELECT r.account,r.fs_id,r.path,r.bytes,r.remote_md5,o.mime FROM remote_locations r
            JOIN remote_content_proofs p ON p.account=r.account AND p.fs_id=r.fs_id AND p.sha256=r.sha256
                AND p.bytes=r.bytes AND p.md5=r.remote_md5 JOIN originals o ON o.sha256=r.sha256
            WHERE r.sha256=? ORDER BY r.account,r.fs_id""",arrayOf(sha),signal).use{q->
            while(q.moveToNext()){
                signal.throwIfCanceled()
                val account=q.getString(0);val id=q.getLong(1);val bytes=q.getLong(3);val md5=q.getString(4)
                if(account !in scopes||automatic&&registry.remote(account,id)?.pinned==true)continue
                // A private temporary upload source is not a Library location.
                val item=registry.findSourceIdentity("cloud-verified",account,"terabox:$account:$id")?:continue
                if(item.sha256!=sha||item.length!=bytes)continue
                val selected=cloudSource(c,account,id,bytes,md5,sha=sha,mime=q.getString(5),liveFallback=automatic,knownPath=q.getString(2))
                if(selected!=null)return selected
            }
        }
        if(automatic)return null
        db.rawQuery("""SELECT l.id FROM locations l JOIN originals o ON o.sha256=l.sha256
            WHERE l.sha256=? AND l.source_kind<>'cloud-verified'
              AND NOT EXISTS(SELECT 1 FROM publication_staging p WHERE p.sha256=l.sha256)
              AND NOT EXISTS(SELECT 1 FROM local_evictions e WHERE e.sha256=l.sha256) ORDER BY l.id""",arrayOf(sha),signal).use{q->
            while(q.moveToNext()){
                val item=registry.findLocation(q.getLong(0),sha)?:continue
                if(!registry.localPresent(item))continue
                // Use the exact registered location, never a bare SHA URI
                // which could resolve to a different equal-content copy.
                return Source(sha,NexusLibraryProvider.uriForItem(c,item),item.mime,item.displayName,location=item.locationId)
            }
        }
        db.rawQuery("""SELECT tree_uri,document_id,bytes,modified,mime,display_name FROM device_content_proofs
            WHERE sha256=? ORDER BY verified_at DESC,tree_uri,document_id""",arrayOf(sha),signal).use{q->
            while(q.moveToNext()){
                signal.throwIfCanceled()
                val tree=Uri.parse(q.getString(0))
                val uri=runCatching{DocumentsContract.buildDocumentUriUsingTree(tree,q.getString(1))}.getOrNull()?:continue
                val current=NexusDeviceRevision.read(c,uri)?:continue
                if(current.size()==q.getLong(2)&&current.modified()==q.getLong(3))
                    return Source(sha,uri,q.getString(4),q.getString(5))
            }
        }
        return null
    }
    /** Exact, retained Library custody for optional preference inspection.
     * Does not consult low-rating review, policy thresholds or suggestions. */
    fun currentSourceForSha(c:Context,sha:String,signal:CancellationSignal=CancellationSignal()):Source?{
        if(!shaPattern.matches(sha))return null
        return currentSourcesForShas(c,listOf(sha),signal).singleOrNull()
    }
    /** A bounded caller-controlled page shares the retained exact-custody
     * query and current account scope. Empty pages are not search exhaustion. */
    fun currentSourcesForShas(c:Context,shas:Collection<String>,signal:CancellationSignal=CancellationSignal()):List<Source>{
        val scopes=FgTeraboxClient.accounts(c).map{it.scope}
            .filter{FgTeraboxClient.retainedScopeActive(c,it)}.toSet()
        val registry=NexusRegistry(c)
        return registry.retainedResultIndex().use{h->
            val db=h.readableDatabase
            shas.distinct().filter(shaPattern::matches).mapNotNull{sha->
                signal.throwIfCanceled()
                if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Preference source lookup cancelled")
                sourceForSha(c,registry,db,sha,scopes,signal)
            }
        }
    }
    private fun assess(c:Context,registry:NexusRegistry,s:Source,threshold:Int,automatic:Boolean=false,includeCoreKeep:Boolean=false):Row?{
        val cloud=s.cloud
        val core=if(!nonCore(c,s)){
            // Gallery already displays the shared current exact-work
            // forecast when native Core has no estimate. An automatic policy
            // must use that same supported result, without bypassing Keep or
            // an existing native score. Ordinary Review remains nonduplicated.
            if((!automatic&&!includeCoreKeep)||cloud==null||s.account==null||cloud.md5==null||s.sha==null)return null
            val remote=NexusCloudOperations.Remote(s.account,cloud.objectId,cloud.path,cloud.size,checkNotNull(cloud.md5))
            val bound=NexusCloudIdentity.boundArtwork(c,s.uri,remote)?:return null
            if(automatic&&!StandaloneRuntime.nexusSharedRatingFallbackAllowed(c,bound.imageId,bound.uri))return null
            bound
        }else null
        val decisions=registry.galleryRatingDecisions(s.sha,s.account,cloud?.objectId?:0L,
            cloud?.size?:0L,cloud?.modified?:0L,cloud?.md5).map{PersonalRating.Decision(it.score,it.observedAt)}.toMutableList()
        s.sha?.let{NexusGalleryEditionFacts.retained(c,it)?.decision}?.let{decisions+=it}
        core?.decision?.let{decisions+=it}
        s.sha?.let{hash->CorePreferenceEvidence.port?.ownerJudgement(hash)?.let{
            decisions+=PersonalRating.Decision(it.score?:PersonalRating.UNRATED,it.observedAt)
        }}
        val latest=decisions.maxOfOrNull{it.observedAt}
        val scores=decisions.filter{it.observedAt==latest}.map{it.score}.distinct()
        if(scores.size>1)return null
        val explicit=scores.singleOrNull()?.takeIf(PersonalRating::isScore)
        val key=s.sha?.let{"sha:$it"}?:checkNotNull(cloud).let{v->checkNotNull(s.account)+":"+v.objectId+":"+v.size+":"+v.modified+":"+v.md5}
        if(explicit!=null){
            if(explicit>=threshold)return null
            val observedAt=checkNotNull(latest)
            val witness=NexusRatingKeepBinding.manual(key,explicit,observedAt).witness
            return Row(key,s,explicit,true,null,witness,observedAt)
        }
        if(includeCoreKeep&&core!=null)return null
        val hash=s.sha?:return null
        val work=NexusPreferenceEvidence.verifiedLibraryDescriptor(c,hash,requireCurrent=true)?:return null
        val dependency=NexusPersonalUnderstanding.dependencyRevision(c,work)
        val estimate=NexusLibraryPreferenceProjection.estimate(c,work)?:return null
        if(estimate.family.isNullOrBlank()||estimate.family==NexusPersonalUnderstanding.PROVISIONAL_FAMILY||
            !PersonalRating.isScore(estimate.rating)||estimate.rating>=threshold||estimate.support<=0||
            !estimate.confidence.isFinite()||estimate.confidence !in 0.5..1.0)return null
        val revision=NexusPreferencePredictionJournal.revision(c,work.domain)
        val calibration=NexusPreferencePredictionJournal.attenuation(c,work.domain,estimate,revision,work)
        val confidence=estimate.confidence*(calibration?.factor?:1.0)
        if(!confidence.isFinite()||confidence !in 0.5..1.0||NexusPersonalUnderstanding.dependencyRevision(c,work)!=dependency||
            NexusPreferencePredictionJournal.revision(c,work.domain)!=revision)return null
        val witness=NexusCorpusProtocol.digest(JSONObject().put("key",key).put("score",estimate.rating).put("dependency",dependency)
            .put("model",NexusPersonalUnderstanding.PREDICTION_GENERATION).put("family",estimate.family)
            .put("confidence",confidence).put("manualClearAt",latest?:JSONObject.NULL))
        return Row(key,s,estimate.rating,false,confidence,witness)
    }
    private fun keepProofs(row:Row):List<NexusRatingKeepBinding.Proof>{
        val exact=NexusRatingKeepBinding.Proof(row.key,row.witness)
        val stamp=row.manualAt?:return listOf(exact)
        val cloud=row.source.cloud
        return (listOf(exact)+NexusRatingKeepBinding.explicit(row.source.sha,row.source.account,cloud?.objectId?:0L,
            cloud?.size?:0L,cloud?.modified?:0L,cloud?.md5,row.score,stamp)).distinct()
    }
    private fun hasKeep(db:SQLiteDatabase,proof:NexusRatingKeepBinding.Proof)=db.rawQuery(
        "SELECT 1 FROM dismissals WHERE k=? AND witness=?",arrayOf(proof.key,proof.witness)).use{it.moveToFirst()}
    private fun visible(row:Row,db:SQLiteDatabase)=keepProofs(row).none{hasKeep(db,it)}
    // The verified Core cleanup route can inherit a manually kept original
    // that was originally reviewed before the native Core binding existed.
    fun hasExactManualKeep(c:Context,sha:String?,account:String,id:Long,bytes:Long,modified:Long,md5:String,
                           score:Int,observedAt:Long):Boolean{
        val proofs=NexusRatingKeepBinding.explicit(sha,account,id,bytes,modified,md5,score,observedAt)
        return Decisions(c).use{h->proofs.any{hasKeep(h.readableDatabase,it)}}
    }
    private fun awaitingCloudProof(c:Context,registry:NexusRegistry,db:SQLiteDatabase,sha:String,scopes:Set<String>,threshold:Int):Boolean{
        val decisions=registry.selectedRatingDecisions(sha,null,0L,0L,0L,null).map{PersonalRating.Decision(it.score,it.observedAt)}.toMutableList()
        CorePreferenceEvidence.port?.ownerJudgement(sha)?.let{decisions+=PersonalRating.Decision(it.score?:PersonalRating.UNRATED,it.observedAt)}
        val latest=decisions.maxOfOrNull{it.observedAt}
        val scores=decisions.filter{it.observedAt==latest}.map{it.score}.distinct()
        if(scores.size>1)return false
        val score=scores.singleOrNull()?.takeIf(PersonalRating::isScore)
        if(score!=null&&score>=threshold)return false
        if(score==null&&!db.rawQuery("SELECT 1 FROM preference_library_candidates WHERE sha=? AND score BETWEEN -100 AND ?",
                arrayOf(sha,(threshold-1).toString())).use{it.moveToFirst()}&&
            !StandaloneRuntime.coreRatingPolicyPotential(c,sha,threshold))return false
        return db.rawQuery("""SELECT r.account,r.pinned FROM remote_locations r JOIN remote_content_proofs p
            ON p.account=r.account AND p.fs_id=r.fs_id AND p.sha256=r.sha256 AND p.bytes=r.bytes AND p.md5=r.remote_md5
            WHERE r.sha256=?""",arrayOf(sha)).use{q->
            var found=false
            while(q.moveToNext())if(q.getString(0) in scopes&&q.getInt(1)==0){found=true;break}
            found
        }
    }
    fun page(c:Context,scopes:Set<String>,threshold:Int,after:String?,signal:CancellationSignal,automatic:Boolean=false):Page{
        require(PersonalRating.isScore(threshold))
        val registry=NexusRegistry(c);val rows=mutableListOf<Row>();val awaiting=mutableListOf<String>();val cloudWait=mutableListOf<CloudWait>();var scanned=0
        Decisions(c).use{dismissed->registry.retainedResultIndex().use{h->
            val db=h.readableDatabase;val d=dismissed.readableDatabase
            fun add(source:Source?){
                if(source==null)return
                val row=try{assess(c,registry,source,threshold,automatic)}catch(cancel:android.os.OperationCanceledException){throw cancel}
                    catch(_:Exception){
                        signal.throwIfCanceled()
                        if(automatic)source.sha?.let{awaiting+=it}?:source.cloud?.let{cloud->
                            source.account?.let{account->cloud.md5?.takeIf{it.matches(Regex("[0-9a-f]{32}"))}?.let{md5->
                                cloudWait+=CloudWait(account,cloud.objectId,cloud.size,cloud.modified,md5)
                            }}
                        }
                        null
                    }?:return
                if(visible(row,d)&&rows.none{it.key==row.key})rows+=row
            }
            if(after==null||after.startsWith("s:")){
                val cursor=after?.removePrefix("s:").orEmpty()
                val ceiling=(threshold-1).toString()
                // Merge bounded keysets, never materialize the complete
                // Library's low-score population just to display one page.
                val keys=db.rawQuery("""SELECT sha FROM (
                    SELECT sha FROM (SELECT sha FROM preference_library_candidates WHERE sha>? AND score BETWEEN -100 AND ? ORDER BY sha LIMIT 64)
                    UNION SELECT sha FROM (SELECT sha256 AS sha FROM preference_rating_clock WHERE sha256>? AND score BETWEEN -100 AND ? ORDER BY sha256 LIMIT 64)
                    UNION SELECT sha FROM (SELECT sha256 AS sha FROM file_ratings WHERE sha256>? AND score BETWEEN -100 AND ? ORDER BY sha256 LIMIT 64))
                    ORDER BY sha LIMIT 64""",arrayOf(cursor,ceiling,cursor,ceiling,cursor,ceiling),signal).use{q->
                    buildList{while(q.moveToNext())add(q.getString(0))}}
                for((index,sha) in keys.withIndex()){
                    signal.throwIfCanceled();scanned++
                    if(shaPattern.matches(sha)){
                        // Automatic history schedules the entire SHA alias
                        // roster. A first pinned or differently rated alias
                        // cannot hide the remaining independently eligible
                        // exact objects, and history itself performs no I/O.
                        if(automatic)awaiting+=sha
                        else add(sourceForSha(c,registry,db,sha,scopes,signal))
                    }
                    if(rows.size>=12)return Page(rows,if(index+1<keys.size||keys.size==64)"s:$sha"else "c:0",scanned,awaiting,cloudWait)
                }
                if(keys.size==64)return Page(rows,"s:"+keys.last(),scanned,awaiting,cloudWait)
                // Do not add another full scan window to an already long
                // page. Empty partial pages retain their exact next cursor.
                if(automatic)return Page(rows,"v:",scanned,awaiting,cloudWait)
                if(keys.isNotEmpty())return Page(rows,"c:0",scanned,awaiting,cloudWait)
            }
            if(automatic&&after?.startsWith("v:")==true){
                val hashes=StandaloneRuntime.coreRatingPolicyHashes(c,after.removePrefix("v:"),threshold,64)
                return Page(emptyList(),if(hashes.size==64)"v:"+hashes.last() else "c:0",hashes.size,
                    hashes.filter(shaPattern::matches),emptyList())
            }
            // An explicit cloud-object rating can precede its independent SHA
            // proof. It is still a genuine rating of the exact revision.
            val cursor=after?.takeIf{it.startsWith("c:")}?.removePrefix("c:")?.toLongOrNull()?:0L
            db.rawQuery("""SELECT rowid,account,fs_id,bytes,modified,md5 FROM cloud_object_ratings
                WHERE rowid>? AND score BETWEEN -100 AND ? ORDER BY rowid LIMIT 64""",arrayOf(cursor.toString(),(threshold-1).toString()),signal).use{q->
                var last=cursor;var seen=0
                while(q.moveToNext()){
                    signal.throwIfCanceled();seen++;scanned++;last=q.getLong(0)
                    val account=q.getString(1);if(account !in scopes)continue
                    if(automatic){
                        val checksum=q.getString(5)
                        if(checksum.matches(Regex("[0-9a-f]{32}"))&&
                            !NexusCloudOperations.confirmedRatingDeparture(c,account,q.getLong(2),q.getLong(3),checksum,q.getLong(4)))
                            cloudWait+=CloudWait(account,q.getLong(2),q.getLong(3),q.getLong(4),checksum)
                        continue
                    }
                    val remote=registry.remote(account,q.getLong(2))
                    val exactSha=remote?.takeIf{it.length==q.getLong(3)&&it.md5==q.getString(5)&&registry.hasVerifiedCloudLocation(it)}?.sha256
                    val source=cloudSource(c,account,q.getLong(2),q.getLong(3),q.getString(5),q.getLong(4),exactSha,liveFallback=automatic,knownPath=remote?.path)
                    // The SHA phase owns byte-verified works, except where
                    // the exact cloud-revision judgement has not yet joined
                    // the content authority. Its current decision is still
                    // presented on the cloud phase without pretending migration.
                    val inShaPhase=exactSha!=null&&db.rawQuery("""SELECT 1 FROM (
                        SELECT sha FROM preference_library_candidates WHERE sha=? AND score BETWEEN -100 AND ?
                        UNION SELECT sha256 FROM preference_rating_clock WHERE sha256=? AND score BETWEEN -100 AND ?
                        UNION SELECT sha256 FROM file_ratings WHERE sha256=? AND score BETWEEN -100 AND ?) LIMIT 1""",
                        arrayOf(exactSha,(threshold-1).toString(),exactSha,(threshold-1).toString(),exactSha,(threshold-1).toString())).use{it.moveToFirst()}
                    if(automatic&&source==null&&q.getString(5).matches(Regex("[0-9a-f]{32}"))&&
                        !NexusCloudOperations.confirmedRatingDeparture(c,account,q.getLong(2),q.getLong(3),q.getString(5),q.getLong(4)))
                        cloudWait+=CloudWait(account,q.getLong(2),q.getLong(3),q.getLong(4),q.getString(5))
                    else if(!inShaPhase||exactSha!=null&&source!=null&&sourceForSha(c,registry,db,exactSha,scopes,signal,automatic)?.uri!=source.uri)add(source)
                    if(rows.size>=12)return Page(rows,"c:$last",scanned,awaiting,cloudWait)
                }
                return Page(rows,if(seen==64)"c:$last"else null,scanned,awaiting,cloudWait)
            }
        }}
    }
    /** Same exact common decision resolver as ordinary Review. The
     * background route cannot reuse a stale display-only suggestion or
     * a dismissed exact decision. */
    /** One stable page of verified aliases. Only scheduling hints leave
     * this lookup; the exact selected object is resolved and assessed again
     * immediately before any actual dispatch. */
    fun automaticAliasPage(c:Context,sha:String,scopes:Set<String>,threshold:Int,afterAccount:String,afterId:Long,
                           signal:CancellationSignal):AutomaticAliasPage{
        require(shaPattern.matches(sha)&&PersonalRating.isScore(threshold)&&afterId>=0)
        val registry=NexusRegistry(c);val targets=mutableListOf<CloudWait>()
        var accountCursor=afterAccount;var idCursor=afterId;var count=0;var awaiting=false
        Decisions(c).use{dismissed->registry.retainedResultIndex().use{h->
            val db=h.readableDatabase
            db.rawQuery("""SELECT r.account,r.fs_id,r.path,r.bytes,r.remote_md5,o.mime,r.pinned FROM remote_locations r
                JOIN remote_content_proofs p ON p.account=r.account AND p.fs_id=r.fs_id AND p.sha256=r.sha256
                    AND p.bytes=r.bytes AND p.md5=r.remote_md5 JOIN originals o ON o.sha256=r.sha256
                WHERE r.sha256=? AND (r.account>? OR (r.account=? AND r.fs_id>?))
                ORDER BY r.account,r.fs_id LIMIT 12""",arrayOf(sha,afterAccount,afterAccount,afterId.toString()),signal).use{q->
                while(q.moveToNext()){
                    signal.throwIfCanceled();count++;accountCursor=q.getString(0);idCursor=q.getLong(1)
                    val bytes=q.getLong(3);val md5=q.getString(4)
                    if(accountCursor !in scopes||q.getInt(6)!=0){
                        awaiting=true;continue
                    }
                    try{
                        val item=registry.findSourceIdentity("cloud-verified",accountCursor,"terabox:$accountCursor:$idCursor")
                        if(item==null||item.sha256!=sha||item.length!=bytes){awaiting=true;continue}
                        val source=cloudSource(c,accountCursor,idCursor,bytes,md5,sha=sha,mime=q.getString(5),
                            liveFallback=true,knownPath=q.getString(2))
                        if(source==null){awaiting=true;continue}
                        val row=assess(c,registry,source,threshold,true)
                        if(row!=null&&visible(row,dismissed.readableDatabase)){
                            val revision=checkNotNull(source.cloud)
                            targets+=CloudWait(accountCursor,idCursor,bytes,revision.modified,md5)
                        }
                    }catch(cancel:android.os.OperationCanceledException){throw cancel}
                    catch(_:Exception){
                        signal.throwIfCanceled()
                        // One unavailable exact alias remains pending while
                        // independently resolved neighbors continue.
                        awaiting=true
                    }
                }
            }
        }}
        return AutomaticAliasPage(targets,accountCursor,idCursor,count<12,awaiting)
    }
    fun automaticCloudCandidate(c:Context,work:CloudWait,scopes:Set<String>,threshold:Int):AutomaticCandidate{
        if(work.account !in scopes)return AutomaticCandidate(null,true)
        if(!work.md5.matches(Regex("[0-9a-f]{32}")))return AutomaticCandidate(null,false)
        val registry=NexusRegistry(c)
        val retained=registry.remote(work.account,work.id)?.takeIf{it.length==work.bytes&&it.md5==work.md5&&registry.hasVerifiedCloudLocation(it)}
        val source=cloudSource(c,work.account,work.id,work.bytes,work.md5,work.modified,retained?.sha256,
            liveFallback=true,knownPath=retained?.path)
        if(source==null){
            if(NexusCloudOperations.confirmedRatingDeparture(c,work.account,work.id,work.bytes,work.md5,work.modified))
                return AutomaticCandidate(null,false)
            val recorded=registry.selectedRatingDecisions(retained?.sha256,work.account,work.id,work.bytes,work.modified,work.md5)
            val latest=recorded.maxOfOrNull{it.observedAt}
            val scores=recorded.filter{it.observedAt==latest}.map{it.score}.distinct()
            if(scores.size>1)return AutomaticCandidate(null,false)
            val explicit=scores.singleOrNull()?.takeIf(PersonalRating::isScore)
            val pending=if(explicit!=null)explicit<threshold else retained?.sha256?.let{sha->
                registry.retainedResultIndex().use{h->awaitingCloudProof(c,registry,h.readableDatabase,sha,scopes,threshold)}
            }==true
            return AutomaticCandidate(null,pending)
        }
        val row=assess(c,registry,source,threshold,true)?:return AutomaticCandidate(null,false)
        return AutomaticCandidate(Decisions(c).use{h->row.takeIf{visible(row,h.readableDatabase)}},false)
    }
    fun checked(c:Context,row:Row,threshold:Int,scopes:Set<String>,signal:CancellationSignal,live:Boolean,respectDismissal:Boolean=false):Source{
        val registry=NexusRegistry(c)
        val source=registry.retainedResultIndex().use{h->
            val old=row.source
            if(old.cloud!=null&&old.account!=null&&old.account in scopes){
                val account=checkNotNull(old.account);val cloud=old.cloud
                if(old.sha!=null){
                    val remote=registry.remote(account,cloud.objectId)
                    require(remote!=null&&remote.sha256==old.sha&&remote.length==cloud.size&&remote.md5==cloud.md5&&
                        registry.hasVerifiedCloudLocation(remote)){"The exact original receipt changed"}
                }
                cloudSource(c,account,cloud.objectId,cloud.size,checkNotNull(cloud.md5),cloud.modified,old.sha,old.mime,
                    liveFallback=live,knownPath=cloud.path)?:old.takeIf{respectDismissal&&!live}
            }else if(old.cloud==null&&old.sha!=null)sourceForSha(c,registry,h.readableDatabase,old.sha,scopes,signal)else null
        }?:error("The selected original is no longer available")
        require(source.uri==row.source.uri&&source.sha==row.source.sha&&source.mime==row.source.mime){"The selected original changed"}
        val current=assess(c,registry,source,threshold,respectDismissal,includeCoreKeep=row.kept!=null)
        require(current!=null&&current.key==row.key&&current.witness==row.witness){"The rating or its supporting evidence changed; refresh Review"}
        if(respectDismissal)require(Decisions(c).use{visible(row,it.readableDatabase)}){"This exact suggestion was dismissed"}
        if(live&&source.cloud!=null){
            val account=checkNotNull(source.account)
            val client=FgTeraboxClient.forScope(c,account)
            source.cloud.requireDetails(NexusCloudOperations.exactFileDetails(client,account,source.cloud.path))
            client.requireScope(account)
        }
        return source
    }
    fun dismiss(c:Context,row:Row,threshold:Int,scopes:Set<String>,signal:CancellationSignal){
        checked(c,row,threshold,scopes,signal,false)
        Decisions(c).use{h->h.writableDatabase.execSQL("INSERT OR REPLACE INTO dismissals(k,witness) VALUES(?,?)",arrayOf(row.key,row.witness))}
    }
    /** Kept exceptions are read from their own indexed ledger, not the
     * complete Library. Only a still-identical effective rating and witness
     * can be undone. This view does not change automatic deletion policy. */
    fun keptPage(c:Context,scopes:Set<String>,after:String?,signal:CancellationSignal):Page {
        val registry=NexusRegistry(c);val result=mutableListOf<Row>()
        var cursor=after.orEmpty();var scanned=0
        Decisions(c).use{keeps->registry.retainedResultIndex().use{h->
            val db=h.readableDatabase
            keeps.readableDatabase.rawQuery("SELECT k,witness FROM dismissals WHERE k>? ORDER BY k LIMIT 64",
                arrayOf(cursor),signal).use{q->
                while(q.moveToNext()){
                    signal.throwIfCanceled();scanned++;cursor=q.getString(0);val witness=q.getString(1)
                    val selected=if(cursor.startsWith("sha:")){
                        val sha=cursor.removePrefix("sha:")
                        if(shaPattern.matches(sha))sourceForSha(c,registry,db,sha,scopes,signal)else null
                    }else{
                        val parts=cursor.split(':')
                        val account=parts.dropLast(4).joinToString(":")
                        val id=parts.getOrNull(parts.size-4)?.toLongOrNull()
                        val size=parts.getOrNull(parts.size-3)?.toLongOrNull()
                        val modified=parts.getOrNull(parts.size-2)?.toLongOrNull()
                        val md5=parts.lastOrNull()
                        if(account in scopes&&id!=null&&size!=null&&modified!=null&&md5?.matches(Regex("[0-9a-f]{32}"))==true){
                            val remote=registry.remote(account,id)
                            val sha=remote?.takeIf{it.length==size&&it.md5==md5&&registry.hasVerifiedCloudLocation(it)}?.sha256
                            cloudSource(c,account,id,size,checkNotNull(md5),modified,sha=sha)
                        }else null
                    }
                    val row=selected?.let{assess(c,registry,it,PersonalRating.MAX,includeCoreKeep=true)}
                    val matched=row?.let{keepProofs(it).firstOrNull{p->p.key==cursor&&p.witness==witness}}
                    if(row!=null&&matched!=null)result+=row.copy(kept=matched)
                    if(result.size>=12)return Page(result,cursor,scanned)
                }
            }
        }}
        return Page(result,if(scanned==64)cursor else null,scanned)
    }
    fun undoDismissal(c:Context,row:Row,scopes:Set<String>,signal:CancellationSignal){
        val source=checked(c,row,PersonalRating.MAX,scopes,signal,false)
        val proof=checkNotNull(row.kept){"Select the exact retained Keep"}
        require(proof in keepProofs(row))
        Decisions(c).use{h->
            val db=h.writableDatabase;db.beginTransactionNonExclusive()
            try{
                require(db.delete("dismissals","k=? AND witness=?",arrayOf(proof.key,proof.witness))==1){"The exact Keep decision changed"}
                val cloud=source.cloud
                // Queue the decision in the same transaction. A restart
                // between Undo and policy wake must not strand the change.
                db.execSQL("""INSERT OR IGNORE INTO undo_pending(k,witness,sha,account,object_id,bytes,modified,md5)
                    VALUES(?,?,?,?,?,?,?,?)""",arrayOf<Any?>(proof.key,proof.witness,
                    source.sha?.takeIf{proof.key.startsWith("sha:")},source.account,cloud?.objectId,cloud?.size,cloud?.modified,cloud?.md5))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        NexusAutomaticRatingDeletion.nudge(c)
    }
    data class UndoPending(val sequence:Long,val sha:String?,val cloud:CloudWait?)
    fun undoPending(c:Context):List<UndoPending> = Decisions(c).use{h->
        h.readableDatabase.rawQuery("SELECT sequence,sha,account,object_id,bytes,modified,md5 FROM undo_pending ORDER BY sequence LIMIT 64",null).use{q->
            buildList{while(q.moveToNext()){
                val cloud=if(!q.isNull(2)&&!q.isNull(3)&&!q.isNull(4)&&!q.isNull(5)&&!q.isNull(6))
                    CloudWait(q.getString(2),q.getLong(3),q.getLong(4),q.getLong(5),q.getString(6)) else null
                add(UndoPending(q.getLong(0),q.getString(1),cloud))
            }}
        }
    }
    fun ackUndoPending(c:Context,sequence:Long){Decisions(c).use{h->
        h.writableDatabase.delete("undo_pending","sequence=?",arrayOf(sequence.toString()))
    }}
}
