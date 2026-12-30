package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import com.azrael.pixivdumpsync.NduSettings
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.ailm.android.runtime.CoreOwnerArtworkAnalysis
import com.ailm.android.runtime.StandaloneRuntime
import com.ailm.android.runtime.LocalDatabase
import com.ailm.android.runtime.exactReviewSourceRevision
import org.json.JSONArray
import org.json.JSONObject

/** A recurring unknown can discover an actual public roster item even when
 * neither the series nor the Character is in signed K07 yet. Only fixed,
 * independently linked public IDs are sent to the already approved structured
 * provider. This never registers a pictured identity: K01 construction and
 * independent E08 recognition are the existing downstream authorities. */
internal object NexusUnknownPublicIdentity {
    private val p=NexusCorpusProtocol
    private const val PAGE=12
    private fun install(db:SQLiteDatabase){
        if(db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_unknown_public_eligibility'",null).use{it.moveToFirst()})return
        db.beginTransactionNonExclusive();try{
            db.execSQL("CREATE TABLE IF NOT EXISTS nx_unknown_public_eligibility(group_id TEXT PRIMARY KEY,due INTEGER NOT NULL DEFAULT 0,token TEXT NOT NULL DEFAULT '',after_image INTEGER NOT NULL DEFAULT 0,complete INTEGER NOT NULL DEFAULT 0) WITHOUT ROWID")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_unknown_public_due ON nx_unknown_public_eligibility(due,group_id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_unknown_public_member_sha ON nx_unknown_group_member(sha)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_unknown_public_claim(group_id TEXT NOT NULL,image INTEGER NOT NULL,proof TEXT NOT NULL,
                work TEXT NOT NULL,character TEXT NOT NULL,publisher TEXT NOT NULL,publication TEXT NOT NULL,sha TEXT NOT NULL,raster TEXT NOT NULL,
                PRIMARY KEY(group_id,image,publisher,publication,work,character)) WITHOUT ROWID""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_unknown_public_attempt(writer TEXT NOT NULL,work TEXT NOT NULL,character TEXT NOT NULL,
                witness TEXT NOT NULL,next_retry INTEGER NOT NULL,state TEXT NOT NULL,PRIMARY KEY(writer,work,character)) WITHOUT ROWID""")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_unknown_public_grow AFTER UPDATE OF member_count ON nx_unknown_group
                WHEN NEW.member_count>=3 BEGIN
                DELETE FROM nx_unknown_public_claim WHERE group_id=NEW.id;
                INSERT OR REPLACE INTO nx_unknown_public_eligibility(group_id,due,token) VALUES(NEW.id,0,hex(randomblob(16))); END""")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_unknown_public_shrink AFTER UPDATE OF member_count ON nx_unknown_group
                WHEN NEW.member_count<3 BEGIN DELETE FROM nx_unknown_public_eligibility WHERE group_id=NEW.id;
                DELETE FROM nx_unknown_public_claim WHERE group_id=NEW.id; END""")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_unknown_public_lost AFTER DELETE ON nx_unknown_group BEGIN
                DELETE FROM nx_unknown_public_eligibility WHERE group_id=OLD.id;
                DELETE FROM nx_unknown_public_claim WHERE group_id=OLD.id; END""")
            // One-time migration of the existing grouped index (not the Library).
            db.execSQL("INSERT OR IGNORE INTO nx_unknown_public_eligibility(group_id,token) SELECT id,hex(randomblob(16)) FROM nx_unknown_group WHERE member_count>=3")
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    private data class Witness(val image:Int,val proof:String,val sha:String,val raster:String,val revision:String,val evidence:JSONObject,val nativeWitness:JSONObject)
    private data class Cursor(val group:String,val token:String,val after:Int,val complete:Boolean)
    private data class Stored(val image:Int,val proof:String,val claim:NexusPublicIdentityLead.Claim)
    private data class Lead(val pairing:NexusPublicIdentityLead.Pairing,val proof:String,val supporting:List<Stored>)
    private fun witnesses(db:SQLiteDatabase,id:String,ref:CoreOwnerArtworkAnalysis.Ref,after:Int,exact:Int?=null):List<Witness>{
        val predicate=if(exact==null)"m.image>?" else "m.image=?"
        return db.rawQuery("""SELECT m.image,m.proof,m.sha,m.raster,n.source_revision,n.evidence,v.witness
            FROM nx_unknown_group g JOIN nx_unknown_group_member m ON m.group_id=g.id
            JOIN nx_unknown_view v ON v.image=m.image AND v.proof=m.proof AND v.sha=m.sha AND v.raster=m.raster AND v.scope=g.scope
            JOIN fusion_native_recognition_evidence n ON n.image_id=v.image AND n.proof=v.proof AND n.edition=? AND n.authority=?
            JOIN images i ON i.image_id=v.image AND i.active=1
            WHERE g.id=? AND g.member_count>=3 AND $predicate ORDER BY m.image LIMIT $PAGE""",
            arrayOf(ref.edition,ref.authority.toString(),id,(exact?:after).toString())).use{r->buildList{
                while(r.moveToNext())add(Witness(r.getInt(0),r.getString(1),r.getString(2),r.getString(3),r.getString(4),
                    runCatching{JSONObject(r.getString(5))}.getOrDefault(JSONObject()),
                    runCatching{JSONObject(r.getString(6))}.getOrDefault(JSONObject())))
            }}
    }
    private fun observe(c:Context,catalogue:NexusDownloadV11Store,row:Witness,s:CancellationSignal):List<Stored>{
        s.throwIfCanceled()
        if(!NexusUnknownSubjectDiscovery.candidateUnknown(row.evidence)||p.digest(row.evidence)!=row.proof||
            row.evidence.optJSONObject("original")?.optString("sha256")!=row.sha||row.nativeWitness.optString("proof")!=row.proof)return emptyList()
        val actualTaxonomy=NexusUnknownSubjectDiscovery.studyTaxonomy(row.evidence,row.nativeWitness.optJSONObject("openSetStudy"))?:return emptyList()
        val witnessed=NexusUnknownSubjectDiscovery.witnessTaxonomy(row.nativeWitness)?:return emptyList()
        if(!p.same(actualTaxonomy,witnessed)||!NexusUnknownSubjectDiscovery.taxonomyCurrent(c,witnessed,s))return emptyList()
        val source=StandaloneRuntime.e08SemanticOriginal(row.sha,Long.MAX_VALUE)?:return emptyList()
        if(source.imageId!=row.image||!StandaloneRuntime.e08SemanticOriginalCurrent(source)||
            exactReviewSourceRevision(row.image,StandaloneRuntime.nexusRatingSource(row.image))!=row.revision)return emptyList()
        return catalogue.publicIdentityClaims(row.sha,source.bytes).map{link->
            val claim=NexusPublicIdentityLead.Claim(link.pair,link.publisher,link.publication,row.sha,row.raster)
            Stored(row.image,p.digest(JSONObject().put("visualProof",row.proof).put("sourceRevision",row.revision)
                .put("publication",link.publication).put("pair",link.pair.json())),claim)
        }.distinct()
    }
    private fun cursorCurrent(db:SQLiteDatabase,cursor:Cursor)=db.rawQuery("SELECT 1 FROM nx_unknown_public_eligibility WHERE group_id=? AND token=?",arrayOf(cursor.group,cursor.token)).use{it.moveToFirst()}
    private fun advance(c:Context,db:SQLiteDatabase,cursor:Cursor,ref:CoreOwnerArtworkAnalysis.Ref,s:CancellationSignal):Boolean{
        val rows=witnesses(db,cursor.group,ref,cursor.after)
        val claims=NexusDownloadV11Store(c).use{catalogue->rows.flatMap{observe(c,catalogue,it,s)}}
        db.beginTransactionNonExclusive();try{
            if(!cursorCurrent(db,cursor))return false
            for(value in claims){val x=value.claim
                db.execSQL("INSERT OR REPLACE INTO nx_unknown_public_claim VALUES(?,?,?,?,?,?,?,?,?)",arrayOf<Any?>(cursor.group,value.image,value.proof,x.pair.work,x.pair.character,x.publisher,x.publication,x.original,x.raster))
            }
            db.execSQL("UPDATE nx_unknown_public_eligibility SET after_image=?,complete=? WHERE group_id=? AND token=?",
                arrayOf<Any?>(rows.lastOrNull()?.image?:cursor.after,if(rows.size<PAGE)1 else 0,cursor.group,cursor.token))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
    }
    private fun lead(db:SQLiteDatabase,group:String,s:CancellationSignal):Lead?{
        val pairs=db.rawQuery("SELECT DISTINCT work,character FROM nx_unknown_public_claim WHERE group_id=? LIMIT 2",arrayOf(group)).use{r->buildList{
            while(r.moveToNext())add(NexusPublicIdentityLead.Pairing(r.getString(0),r.getString(1)))
        }}
        val pair=pairs.singleOrNull()?:return null
        var offset=0
        var supporting:List<Stored>?=null
        while(supporting==null){
            s.throwIfCanceled()
            val candidates=db.rawQuery("""SELECT a.image,a.proof,a.publisher,a.publication,a.sha,a.raster,b.image,b.proof,b.publisher,b.publication,b.sha,b.raster
                FROM nx_unknown_public_claim a JOIN nx_unknown_public_claim b ON b.group_id=a.group_id AND b.image>a.image
                WHERE a.group_id=? AND a.publisher<>b.publisher AND a.publication<>b.publication AND a.sha<>b.sha AND a.raster<>b.raster
                ORDER BY a.image,b.image,a.publisher,b.publisher,a.publication,b.publication LIMIT 32 OFFSET ?""",arrayOf(group,offset.toString())).use{r->buildList{
                    while(r.moveToNext())add(listOf(0,6).map{i->Stored(r.getInt(i),r.getString(i+1),NexusPublicIdentityLead.Claim(pair,r.getString(i+2),r.getString(i+3),r.getString(i+4),r.getString(i+5)))})
                }}
            if(candidates.isEmpty())return null
            offset+=candidates.size
            supporting=candidates.firstOrNull{rows->s.throwIfCanceled();rows.map{StandaloneRuntime.e08ReviewSourceFamily(it.claim.original)}.distinct().size==rows.size}
        }
        val exact=checkNotNull(supporting)
        return Lead(pair,p.digest(p.canonical(JSONArray(exact.map{it.proof}))),exact)
    }
    private fun stillCurrent(c:Context,db:SQLiteDatabase,cursor:Cursor,ref:CoreOwnerArtworkAnalysis.Ref,lead:Lead,s:CancellationSignal):Boolean{
        if(!cursorCurrent(db,cursor)||lead.supporting.map{StandaloneRuntime.e08ReviewSourceFamily(it.claim.original)}.distinct().size!=lead.supporting.size)return false
        return NexusDownloadV11Store(c).use{catalogue->lead.supporting.all{stored->
            val witness=witnesses(db,cursor.group,ref,0,stored.image).singleOrNull()?:return@all false
            stored in observe(c,catalogue,witness,s)
        }}
    }
    /** New exact verified publication may add a second provider to an
     * existing cohort after its first study. Wake just the indexed group. */
    fun sourceChanged(c:Context,sha:String){
        if(!p.sha.matches(sha))return
        LocalDatabase(c).use{local->val db=local.writableDatabase
            if(!db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_unknown_public_eligibility'",null).use{it.moveToFirst()})return@use
            db.beginTransactionNonExclusive();try{
                db.execSQL("DELETE FROM nx_unknown_public_claim WHERE group_id IN(SELECT group_id FROM nx_unknown_group_member WHERE sha=?)",arrayOf(sha))
                db.execSQL("""INSERT OR REPLACE INTO nx_unknown_public_eligibility(group_id,due,token)
                    SELECT g.id,0,hex(randomblob(16)) FROM nx_unknown_group_member m JOIN nx_unknown_group g ON g.id=m.group_id
                    WHERE m.sha=? AND g.member_count>=3""",arrayOf(sha))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    private fun automatic(c:Context):Boolean{
        val intake=NexusK07IntakeQueue.current(c)?:return false
        val writer=NexusK07LivingIndex.retained(c)?:return false
        return NexusK07RosterWatch.automatic(c)&&intake.optBoolean("enabled")&&!StandaloneRuntime.automationPauseRequested()&&
            listOf("namespace","baseline","grantHash","file").all{key->writer.optString(key).isNotBlank()&&writer.optString(key)==intake.optString(key)}
    }
    private fun paused(c:Context,writer:String,work:String,series:String?=null)=NexusK07RosterWatch.rows(c).any{
        it.optString("writer")==writer&&!it.optBoolean("enabled")&&
            (it.optString("sourceItem")==work||series!=null&&it.optString("canonicalSeries")==series)
    }
    /** Obtain original locators from the already verified current Library,
     * never from the provider metadata or a generated link. The exact
     * attributed pair is used only for a working K01; no recognition record
     * or canonical Character assignment is made for either image. */
    private fun constructOwned(c:Context,db:SQLiteDatabase,cursor:Cursor,ref:CoreOwnerArtworkAnalysis.Ref,
                               candidate:Lead,binding:NexusPublicCharacterEvidence.Binding,watch:JSONObject,
                               public:NexusK07Wikidata.PinnedCharacter,signal:CancellationSignal,current:()->Unit,
                               indexed:JSONObject):String{
        current()
        val plan=NexusDirectReferenceCreator.PublicRosterPlan(binding,watch.getString("id"),watch.getString("writer"),
            watch.optString("locale").ifBlank{"en"})
        if(NexusKnowledgeAutonomy.existing(c,binding.name,binding.character,binding.seriesName,signal)!=null){
            NexusKnowledgeAutonomy.rosterRegistered(c,listOf(binding.series to binding.character))
            return "existing-character"
        }
        val roots=linkedMapOf<Uri,String>();val sources=JSONArray()
        for(stored in candidate.supporting){
            val witness=witnesses(db,cursor.group,ref,0,stored.image).singleOrNull()?:return "owned-original-unavailable"
            val pin=StandaloneRuntime.nexusRatingSource(stored.image)?:return "owned-original-unavailable"
            val sha=stored.claim.original
            val lineage=NexusDownloadV11Store(c).use{catalogue->catalogue.publicIdentityClaims(sha,checkNotNull(pin.bytes))
                .singleOrNull{it.pair==stored.claim.pair&&it.publisher==stored.claim.publisher&&it.publication==stored.claim.publication}?.lineage}
                ?:return "source-lineage-unresolved"
            val qualified=NexusCoreRecognitionNative(c).verifyTaxonomyStudySource(ref,witness.proof,witness.evidence,signal,current)
            require(qualified.getString("proof")==witness.proof&&qualified.getString("raster")==stored.claim.raster&&
                qualified.getJSONObject("source").getString("sha256")==sha){"Exact retained native original study changed"}
            if(pin.sha256!=sha||exactReviewSourceRevision(stored.image,pin)!=witness.revision)return "owned-original-unavailable"
            val uri=if(pin.account==null)Uri.parse(pin.uri).takeUnless{it.authority==FgTeraboxDocumentsProvider.AUTHORITY}
                ?:return "owned-original-unavailable"
                else {
                    val account=checkNotNull(pin.account);if(!NduSettings.hasAccount(c,account))return "owned-original-unavailable"
                    FgTeraboxDocumentsProvider.uriForAccountVersion(account,checkNotNull(pin.path),checkNotNull(pin.bytes),
                        checkNotNull(pin.remoteId).toString(),checkNotNull(pin.modified),checkNotNull(pin.checksum))
                }
            if(roots.put(uri,sha)!=null)return "owned-original-unavailable"
            sources.put(JSONObject().put("kind","independently-attributed-library-original")
                .put("imageId",stored.image).put("sha256",sha).put("raster",stored.claim.raster)
                .put("publisher",stored.claim.publisher).put("publication",stored.claim.publication)
                .put("work",binding.work).put("providerCharacter",binding.external)
                .put("sourceRevision",witness.revision).put("nativeUnknownProof",witness.proof)
                .put("nativeStudy",qualified).put("lineage",lineage.wire()).put("attributionProof",stored.proof).put("ownerConfirmed",false).put("independentlyAccepted",false))
        }
        val proof=plan.proof().put("referenceRoute","independent-publisher-library").put("sources",sources)
        if(!NexusPublicCharacterEvidence.attributedLibraryPair(proof)||
            NexusUnknownSubjectReconsideration.knownSharedSource(db,ref,roots.values.first(),roots.values.last(),signal))
            return "shared-or-unresolved-source-lineage"
        fun exact(){
            current()
            require(NexusK07RosterWatch.read(c,plan.watch)?.let{it.optBoolean("enabled")&&it.optString("writer")==plan.writer&&
                it.optString("sourceItem")==binding.work&&it.optString("canonicalSeries")==binding.series}==true)
            val actual=NexusK07Transfer.characterLookup(c,binding.character,binding.series,signal,exactIds=true).singleOrNull()
            require(actual?.let(NexusPublicCharacterEvidence::binding)==binding){"Current signed Character or association changed"}
        }
        val member=NexusDirectCharacterLookup.Member(binding.name,binding.seriesName,binding.character,null,indexed=indexed)
        exact()
        val row=NexusDirectReferenceCreator.run(c,"K01",binding.name,
            "Current missing Character: construct working Knowledge from independently attributed exact Library references.",
            binding.seriesName,binding.character,roots.keys.toList(),member,null,
            "autonomous-public-library:"+binding.series+":"+binding.character,signal,
            libraryRoots=roots,publicRoster=plan,attributedLibraryRoster=proof,pinnedRosterEvidence=public,recheck=::exact)
        require(row.optString("profile")=="K01"&&row.optString("directReferenceIdentity")==binding.character&&
            row.optBoolean("autonomousPublicRosterSource")&&!row.optBoolean("independentCreatorAdmitted"))
        NexusKnowledgeAutonomy.rosterRegistered(c,listOf(binding.series to binding.character))
        return "working-owned-character"
    }
    private fun register(c:Context,db:SQLiteDatabase,cursor:Cursor,ref:CoreOwnerArtworkAnalysis.Ref,opening:NexusK07LivingIndex.Opening,
                         candidate:Lead,s:CancellationSignal,current:()->Unit):String{
        val pair=candidate.pairing
        current()
        val public=NexusK07Wikidata.pinnedCharacter(c,pair.work,pair.character,"en",s)?:return "public-membership-unconfirmed"
        if(!NexusK07Wikidata.fictionalCharacter(public))return "public-fictional-type-unconfirmed"
        val work=public.work;val member=public.member
        require(work.id==pair.work&&member.id==pair.character)
        fun request(action:JSONObject):JSONObject{current();return NexusK07LivingIndex.request(c,opening,action,s)}
        // An existing exact public watch survives display-name changes. For
        // a genuinely new public work the native strict add resolves every
        // current alias transactionally before creating a canonical entry.
        val watched=NexusK07RosterWatch.rows(c).filter{it.optString("writer")==opening.identity&&it.optString("sourceItem")==work.id}
        if(watched.size>1)return "series-source-conflict"
        val exact=watched.singleOrNull()?.optString("canonicalSeries")?.takeIf{it.matches(Regex("SE[0-9]+(?:-[0-9]+)?"))}
        val code=exact?:request(JSONObject().put("operation","add-series").put("name",work.name).put("aliases",JSONArray(work.aliases))
            .put("source",work.evidence).put("requireExactProviderIdentity",true)).let{answer->
            val result=answer.optJSONObject("canonicalMaintenance")?:answer
            result.optString("canonicalId").takeIf{it.matches(Regex("SE[0-9]+(?:-[0-9]+)?"))}
        }?:return "series-source-conflict"
        val matches=request(JSONObject().put("operation","resolve-series").put("series",code)).getJSONArray("entries")
        val series=matches.optJSONObject(0)?.takeIf{matches.length()==1&&it.optString("lifecycle")=="active"&&NexusK07Wikidata.signedWork(it)==work.id}
            ?:return "series-source-conflict"
        val sid=series.getString("canonicalId")
        if(paused(c,opening.identity,work.id,sid))return "watch-paused"
        // Only the existing automatic public writer's ordinary watch may
        // authorize future public source acquisition; never revive a pause.
        NexusK07RosterWatch.registered(c,opening.grant.namespace,opening.grant.baseline,sid,work.name,work.id)
        val watch=NexusK07RosterWatch.rows(c).singleOrNull{it.optString("writer")==opening.identity&&it.optBoolean("enabled")&&
            it.optString("canonicalSeries")==sid&&it.optString("sourceItem")==work.id}?:return "watch-not-current"
        current();require(NexusK07RosterWatch.read(c,watch.getString("id"))?.optBoolean("enabled")==true)
        val reply=request(JSONObject().put("operation","register-character").put("series",sid).put("name",member.name)
            .put("aliases",JSONArray(member.aliases)).put("source",member.source).put("requireExactProviderIdentity",true))
        val result=reply.optJSONObject("canonicalMaintenance")?:reply
        val id=result.optString("canonicalId")
        if(result.optString("state") !in setOf("added","existing","update")||!id.matches(Regex("CH[0-9]+(?:-[0-9]+)?")))return "character-source-conflict"
        // Reopen actual exact signed binding before scheduling working K01.
        val match=NexusK07Transfer.characterLookup(c,id,sid,s,exactIds=true).singleOrNull()?:return "character-binding-unavailable"
        val binding=NexusPublicCharacterEvidence.binding(match)
        if(binding!=null&&binding.work==pair.work&&binding.external==pair.character){
            NexusKnowledgeAutonomy.rosterRegistered(c,listOf(binding.series to binding.character))
            return "canonical-roster-reference-requested"
        }
        // Existing associated K01 is never rebuilt/overwritten by this lead.
        val existing=match.getJSONObject("character")
        val source=existing.optJSONObject("sourceRecord")
        return if(existing.optJSONObject("character")!=null&&source?.optString("work")==pair.work&&source?.optString("character")==pair.character)
            "existing-character" else "character-binding-unavailable"
    }
    fun runSlice(c:Context,db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,s:CancellationSignal):Boolean{
        if(!automatic(c))return false
        install(db)
        val now=System.currentTimeMillis()
        val cursor=db.rawQuery("SELECT group_id,token,after_image,complete FROM nx_unknown_public_eligibility WHERE due<=? ORDER BY due,group_id LIMIT 1",
            arrayOf(now.toString())).use{if(it.moveToFirst())Cursor(it.getString(0),it.getString(1),it.getInt(2),it.getInt(3)!=0)else null}?:return false
        val group=cursor.group
        fun consume(){db.beginTransactionNonExclusive();try{
            if(cursorCurrent(db,cursor)){db.delete("nx_unknown_public_claim","group_id=?",arrayOf(group));db.delete("nx_unknown_public_eligibility","group_id=? AND token=?",arrayOf(group,cursor.token))}
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}}
        fun defer(delay:Long){db.execSQL("UPDATE nx_unknown_public_eligibility SET due=? WHERE group_id=? AND token=?",arrayOf<Any?>(System.currentTimeMillis()+delay,group,cursor.token))}
        try{
            if(!cursor.complete)return advance(c,db,cursor,ref,s)
            val candidate=lead(db,group,s)?:run{consume();return true}
            if(!stillCurrent(c,db,cursor,ref,candidate,s)){consume();return true}
            val opening=NexusK07LivingIndex.opening(c,s);val pair=candidate.pairing
            if(paused(c,opening.identity,pair.work)){defer(24L*60*60*1000);return false}
            val previous=db.rawQuery("SELECT witness,next_retry,state FROM nx_unknown_public_attempt WHERE writer=? AND work=? AND character=?",
                arrayOf(opening.identity,pair.work,pair.character)).use{r->if(r.moveToFirst())Triple(r.getString(0),r.getLong(1),r.getString(2))else null}
            if(previous?.third in setOf("working-owned-character","existing-character")){consume();return true}
            if(previous!=null&&previous.first==candidate.proof&&previous.second>now){defer(previous.second-now);return false}
            fun current(){
                s.throwIfCanceled();require(automatic(c)&&!paused(c,opening.identity,pair.work)&&
                    NexusCoreRecognitionNative(c).selection()==CoreOwnerArtworkAnalysis.Selection.Selected(ref))
                require(NexusK07LivingIndex.opening(c,s).identity==opening.identity&&stillCurrent(c,db,cursor,ref,candidate,s)){"Public identity lead changed"}
            }
            val state=register(c,db,cursor,ref,opening,candidate,s,::current)
            db.execSQL("INSERT OR REPLACE INTO nx_unknown_public_attempt VALUES(?,?,?,?,?,?)",arrayOf<Any?>(opening.identity,pair.work,pair.character,
                candidate.proof,now+24L*60*60*1000,state))
            if(state in setOf("working-owned-character","existing-character")){consume();return true}
            defer(24L*60*60*1000);return true
        }catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){s.throwIfCanceled();defer(30L*60*1000);return false}
    }
}
