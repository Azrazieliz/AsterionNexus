package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import com.asterion.nexus.NexusDownloadV11Contract.Source
import com.asterion.nexus.NexusDownloadV11Contract.Work
import com.asterion.nexus.NexusDownloadV11Contract.Member
import com.asterion.nexus.NexusDownloadV11Contract.Page
import com.asterion.nexus.NexusDownloadV11Contract.Scope
import com.asterion.nexus.NexusDownloadV11Contract.Receipt

/** Catalogue, immutable verified-object evidence, logical membership and
 * short claim transactions shared by all agents. No network or file transfer
 * belongs inside a transaction. Expired tokens never authorize a commit. */
internal class NexusDownloadV11Store(context: Context): SQLiteOpenHelper(
    context.applicationContext,"nexus-download-revision11.db",null,31) {

    data class Position(val cursor:String?,val complete:Boolean,val updated:Long=0,val generation:Long=0)
    data class Status(val state:String,val total:Int,val verified:Int,val error:String?=null,
                      val retryAt:Long=0,val stagedBytes:Long=0,val inventoryComplete:Boolean=false,
                      val selectedTotal:Int=0,val selectedVerified:Int=0,val selectionComplete:Boolean=false)
    data class Claim(val work:Work,val source:Source,val token:String,val expires:Long,val referenceOnly:Boolean=false,val controlOnly:Boolean=false,
                     val userTransfer:String?=null)
    data class UserTransfer(val workId:String,val nonce:String,val jobId:Int,val revision:String,val account:String,val module:String,val held:Boolean=false,val created:Long=0L)
    enum class UserTransferState { READY, COMPLETE, HELD }
    data class Objective(val id:String,val module:String,val subject:String,val aliases:List<String>,
                         val scope:String,val action:String,val metadata:String="{}",val enabled:Boolean=true)
    data class Stage(val path:String,val bytes:Long,val sha256:String)
    data class Published(val memberIds:List<String>,val receipt:Receipt,val metadata:String="{}")
    data class EntryModule(val name:String,val description:String,val policy:String)
    /** Coverage counts independently evidenced identities and complete byte
     * rosters separately; unknown/partial listings are never proof of distinct works. */
    data class SiteCoverage(val siteUrl:String,val sourceIds:List<String>,val canonicalWorks:Int,
                            val hashRosters:Int,val knownComplete:Int,val unknown:Int,val available:Int,val verifiedHashRosters:Int,
                            val verifiedAvailable:Int,val qualityPixels:Long?,val qualityBitrate:Long?,
                            val qualitySamples:Int,val observedAt:Long,val completeUnresolved:Int=0)
    enum class CoverageContribution { EQUIVALENT, NEW_EXACT_EVIDENCE, UNRESOLVED }
    data class ReclaimableStage(val workId:String,val memberId:String,val version:String,val path:String,val bytes:Long,val sha256:String)
    data class StorageDecision(val acceptable:Boolean,val evidence:String,val generation:Long,val updated:Long,val account:String="")
    data class WorkContext(val module:String,val title:String,val metadata:String,val cohort:String?=null)
    private val app=context.applicationContext
    data class StorageEstimate(val totalKnownBytes:Long,val unknownMembers:Int,val unknownIdentityMembers:Int,
                               val ownedKnownBytes:Long,val marginalKnownBytes:Long,val moduleOwnedBytes:Long,
                               val uniqueMembers:Int,val completeInventory:Boolean)

    init { setWriteAheadLoggingEnabled(true) }
    override fun onConfigure(db:SQLiteDatabase){db.setForeignKeyConstraintsEnabled(true)}
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE modules(name TEXT PRIMARY KEY,description TEXT NOT NULL DEFAULT '',policy TEXT NOT NULL DEFAULT 'selection')""")
        db.execSQL("""CREATE TABLE sources(id TEXT NOT NULL,module TEXT NOT NULL,url TEXT NOT NULL,title TEXT NOT NULL,
            method TEXT NOT NULL,metadata TEXT NOT NULL,enabled INTEGER NOT NULL,PRIMARY KEY(id,module))""")
        db.execSQL("""CREATE TABLE positions(source_id TEXT NOT NULL,module TEXT NOT NULL,scope TEXT NOT NULL,query TEXT NOT NULL,
            cursor TEXT,complete INTEGER NOT NULL,updated INTEGER NOT NULL,PRIMARY KEY(source_id,module,scope,query))""")
        db.execSQL("""CREATE TABLE works(id TEXT PRIMARY KEY,source_id TEXT NOT NULL,module TEXT NOT NULL,title TEXT NOT NULL,
            identity TEXT NOT NULL,edition TEXT NOT NULL,inventory INTEGER NOT NULL,metadata TEXT NOT NULL,kind TEXT NOT NULL,
            score INTEGER,explicit INTEGER NOT NULL,followed INTEGER NOT NULL,required INTEGER NOT NULL,
            revision TEXT NOT NULL,changed INTEGER NOT NULL,retry_at INTEGER NOT NULL DEFAULT 0,error TEXT,
            removed INTEGER NOT NULL DEFAULT 0,auto_allowed INTEGER NOT NULL DEFAULT 1)""")
        db.execSQL("""CREATE INDEX works_catalog ON works(module,source_id,changed DESC,id)""")
        db.execSQL("""CREATE INDEX works_selection ON works(module,removed,retry_at,explicit DESC,changed,id)""")
        db.execSQL("""CREATE INDEX works_identity ON works(identity,edition,module)""")
        db.execSQL("""CREATE TABLE members(work_id TEXT NOT NULL,id TEXT NOT NULL,url TEXT NOT NULL,name TEXT NOT NULL,
            mime TEXT NOT NULL,bytes INTEGER,sha TEXT,method TEXT NOT NULL,metadata TEXT NOT NULL,relative_path TEXT NOT NULL,
            destination TEXT,ordinal INTEGER NOT NULL,version TEXT NOT NULL,active INTEGER NOT NULL DEFAULT 1,
            explicit INTEGER NOT NULL DEFAULT 0,removed INTEGER NOT NULL DEFAULT 0,eligible_auto INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(work_id,id),FOREIGN KEY(work_id) REFERENCES works(id))""")
        db.execSQL("""CREATE INDEX members_hash ON members(sha,bytes,active)""")
        db.execSQL("""CREATE INDEX members_claim ON members(work_id,active,removed,eligible_auto,explicit)""")
        db.execSQL("""CREATE TABLE objects(id INTEGER PRIMARY KEY,account TEXT NOT NULL,path TEXT NOT NULL,remote_id INTEGER NOT NULL,
            bytes INTEGER NOT NULL,sha TEXT NOT NULL,checksum TEXT NOT NULL,module TEXT NOT NULL,verified_at INTEGER NOT NULL,
            valid INTEGER NOT NULL DEFAULT 1,UNIQUE(account,remote_id,sha,bytes))""")
        db.execSQL("""CREATE INDEX objects_exact ON objects(sha,bytes,module,valid)""")
        db.execSQL("""CREATE TABLE object_modules(object_id INTEGER NOT NULL,module TEXT NOT NULL,
            PRIMARY KEY(object_id,module),FOREIGN KEY(object_id) REFERENCES objects(id))""")
        db.execSQL("""CREATE TABLE bindings(work_id TEXT NOT NULL,member_id TEXT NOT NULL,version TEXT NOT NULL,
            object_id INTEGER NOT NULL,verified_at INTEGER NOT NULL,metadata TEXT NOT NULL DEFAULT '{}',
            PRIMARY KEY(work_id,member_id,version,object_id),FOREIGN KEY(object_id) REFERENCES objects(id))""")
        db.execSQL("""CREATE TABLE stages(work_id TEXT NOT NULL,member_id TEXT NOT NULL,version TEXT NOT NULL,
            path TEXT NOT NULL,bytes INTEGER NOT NULL,sha TEXT NOT NULL,PRIMARY KEY(work_id,member_id,version))""")
        db.execSQL("""CREATE TABLE observed_originals(work_id TEXT NOT NULL,member_id TEXT NOT NULL,version TEXT NOT NULL,
            sha TEXT NOT NULL,bytes INTEGER NOT NULL,PRIMARY KEY(work_id,member_id,version))""")
        db.execSQL("""CREATE TABLE claims(work_id TEXT PRIMARY KEY,token TEXT NOT NULL UNIQUE,worker TEXT NOT NULL,module TEXT NOT NULL,
            revision TEXT NOT NULL,expires INTEGER NOT NULL,identity TEXT NOT NULL,edition TEXT NOT NULL)""")
        db.execSQL("""CREATE INDEX claims_identity ON claims(identity,edition,expires)""")
        db.execSQL("""CREATE TABLE claim_members(token TEXT NOT NULL,member_id TEXT NOT NULL,version TEXT NOT NULL,sha TEXT,bytes INTEGER,
            PRIMARY KEY(token,member_id),FOREIGN KEY(token) REFERENCES claims(token) ON DELETE CASCADE)""")
        db.execSQL("""CREATE INDEX claim_hash ON claim_members(sha,bytes)""")
        db.execSQL("""CREATE TABLE objectives(id TEXT PRIMARY KEY,module TEXT NOT NULL,subject TEXT NOT NULL,aliases TEXT NOT NULL,
            scope TEXT NOT NULL,action TEXT NOT NULL,metadata TEXT NOT NULL,enabled INTEGER NOT NULL,updated INTEGER NOT NULL)""")
        db.execSQL("""CREATE INDEX objectives_module ON objectives(module,enabled)""")
        db.execSQL("""CREATE TABLE removed_originals(sha TEXT NOT NULL,bytes INTEGER NOT NULL,created INTEGER NOT NULL,
            PRIMARY KEY(sha,bytes))""")
        db.execSQL("""CREATE TABLE source_markers(source_id TEXT NOT NULL,work_id TEXT NOT NULL,observed TEXT,attempted TEXT,updated INTEGER NOT NULL,
            PRIMARY KEY(source_id,work_id))""")
        db.execSQL("""CREATE TABLE completed_markers(source_id TEXT NOT NULL,work_id TEXT NOT NULL,revision TEXT NOT NULL,
            updated INTEGER NOT NULL,PRIMARY KEY(source_id,work_id,revision))""")
        db.execSQL("""CREATE TABLE migration_records(origin TEXT NOT NULL,record_id TEXT NOT NULL,metadata TEXT NOT NULL,
            PRIMARY KEY(origin,record_id))""")
        db.execSQL("""CREATE TABLE destination_bindings(module TEXT NOT NULL,scope TEXT NOT NULL,account TEXT NOT NULL,path TEXT NOT NULL,
            remote_id INTEGER NOT NULL,PRIMARY KEY(module,scope))""")
        upgradeV2(db)
        upgradeV3(db)
        upgradeV4(db)
        upgradeV5(db)
        upgradeV6(db)
        upgradeV7(db)
        upgradeV8(db)
        upgradeV9(db)
        upgradeV10(db)
        upgradeRetrievalElections(db)
        upgradeEpisodeRetirements(db)
        upgradePreferenceDependencies(db)
        upgradeExplorationChoices(db)
        upgradeCatalogueLedger(db)
        upgradeUserTransfers(db)
        upgradeCustomPolicyGeneration(db)
        upgradeRatingRemoval(db)
        upgradeRatingMemberProvenance(db)
        upgradeRatingPolicyCauses(db)
        upgradeRatingPolicyRestores(db)
        upgradeAcquisitionNaming(db)
        upgradeOwnerAcquisitionChoices(db)
        upgradeMediaSearch(db)
        upgradeQualifiedSearchMembership(db)
        reopenUnqualifiedSearches(db)
        upgradeGalleryGamePathIndex(db)
        upgradeTorrentChoices(db)
        NexusDownloadAliasIndex.install(db,fresh=true)
        db.execSQL(NexusDownloadReviewRows.INDEX)
    }
    /** A local contextual override is not a removal tombstone. Retain the
     * exact immutable descriptor witness independently of its receiving
     * route; rediscovery must preserve the owner's corrected destination. */
    private fun upgradeTorrentChoices(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS torrent_member_choices(work_id TEXT NOT NULL,member_id TEXT NOT NULL,
            witness TEXT NOT NULL,version TEXT NOT NULL,wanted INTEGER NOT NULL,destination TEXT,
            PRIMARY KEY(work_id,member_id,witness))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS torrent_choices_current ON torrent_member_choices(work_id,member_id,version,wanted)")
    }
    private fun upgradeGalleryGamePathIndex(db:SQLiteDatabase){
        // Metadata-only additive index. Existing publications, histories and
        // removal records are neither rewritten nor fetched.
        db.execSQL("""CREATE INDEX IF NOT EXISTS objects_gallery_path
            ON objects(account,path) WHERE valid=1 AND verified_at>0""")
    }
    /** Media discovery indexes semantic fields only. The legacy full-text
     * index remains available to dependency invalidation, never as search
     * admission evidence for opaque locators or transport metadata. */
    private fun upgradeMediaSearch(db:SQLiteDatabase){
        db.execSQL("""CREATE VIRTUAL TABLE works_media_search USING fts4(title,descriptors,tokenize=unicode61)""")
        fun descriptors(row:String):String {
            val safe="CASE WHEN json_valid($row.metadata) THEN $row.metadata ELSE '{}' END"
            val fields=listOf("title","originalTitle","translatedTitle","alternativeTitle","alternativeNames","aliases",
                "searchIdentityAliases","creator","creditedNames","artist","author","authors","performer","performers",
                "character","characterName","series","seriesName","bookTitle","recordingTitle","username","handle","artistId","postId","episode","tags","genre","genres")
            return fields.joinToString(" || ' ' || "){field->
                """COALESCE((SELECT group_concat(value,' ') FROM json_tree($safe,'$.$field')
                    WHERE type='text' AND (parent IS NULL OR typeof(key)='integer' AND substr(path,length('$.$field')+1) NOT LIKE '%.%')
                    AND trim(value) NOT LIKE 'http://%' AND trim(value) NOT LIKE 'https://%' AND trim(value) NOT LIKE 'magnet:%'),'')"""
            }
        }
        db.execSQL("INSERT INTO works_media_search(docid,title,descriptors) SELECT w.rowid,w.title,${descriptors("w")} FROM works w")
        db.execSQL("""CREATE TRIGGER works_media_search_insert AFTER INSERT ON works BEGIN
            INSERT INTO works_media_search(docid,title,descriptors) VALUES(new.rowid,new.title,${descriptors("new")}); END""")
        db.execSQL("""CREATE TRIGGER works_media_search_update AFTER UPDATE OF title,metadata ON works
            WHEN old.title<>new.title OR old.metadata<>new.metadata BEGIN
            DELETE FROM works_media_search WHERE docid=old.rowid;
            INSERT INTO works_media_search(docid,title,descriptors) VALUES(new.rowid,new.title,${descriptors("new")}); END""")
        db.execSQL("""CREATE TRIGGER works_media_search_delete AFTER DELETE ON works BEGIN
            DELETE FROM works_media_search WHERE docid=old.rowid; END""")
    }
    private fun upgradeV2(db:SQLiteDatabase){
        db.execSQL("ALTER TABLE positions ADD COLUMN generation INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE works ADD COLUMN staged_bytes INTEGER NOT NULL DEFAULT 0")
        db.execSQL("""UPDATE works SET staged_bytes=COALESCE((SELECT SUM(s.bytes) FROM stages s JOIN members m
            ON m.work_id=s.work_id AND m.id=s.member_id AND m.version=s.version
            WHERE s.work_id=works.id AND m.active=1),0)""")
        db.execSQL("""CREATE INDEX works_ready_priority ON works(module,removed,explicit DESC,staged_bytes DESC,required DESC,changed,id)""")
        // FTS4 unicode61 is supported by Android SQLite; index the real
        // catalogue text rather than scanning metadata for each typed term.
        db.execSQL("""CREATE VIRTUAL TABLE works_search USING fts4(title,identity,metadata,id,tokenize=unicode61)""")
        db.execSQL("""INSERT INTO works_search(docid,title,identity,metadata,id) SELECT rowid,title,identity,metadata,id FROM works""")
        db.execSQL("""CREATE TRIGGER works_search_insert AFTER INSERT ON works BEGIN
            INSERT INTO works_search(docid,title,identity,metadata,id) VALUES(new.rowid,new.title,new.identity,new.metadata,new.id); END""")
        db.execSQL("""CREATE TRIGGER works_search_update AFTER UPDATE OF title,identity,metadata,id ON works
            WHEN old.title<>new.title OR old.identity<>new.identity OR old.metadata<>new.metadata OR old.id<>new.id BEGIN
            DELETE FROM works_search WHERE docid=old.rowid;
            INSERT INTO works_search(docid,title,identity,metadata,id) VALUES(new.rowid,new.title,new.identity,new.metadata,new.id); END""")
        db.execSQL("""CREATE TRIGGER works_search_delete AFTER DELETE ON works BEGIN
            DELETE FROM works_search WHERE docid=old.rowid; END""")
    }
    private fun upgradeV3(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE objective_works(objective_id TEXT NOT NULL,objective_revision TEXT NOT NULL,work_id TEXT NOT NULL,
            PRIMARY KEY(objective_id,work_id),FOREIGN KEY(work_id) REFERENCES works(id))""")
        db.execSQL("""CREATE INDEX objective_works_by_work ON objective_works(work_id,objective_id)""")
        db.execSQL("""ALTER TABLE objectives ADD COLUMN revision TEXT NOT NULL DEFAULT ''""")
        // Older transient objective work did not retain an authority link.
        // Leave its catalogue and verified outputs intact; let current
        // objective/preference discovery establish the missing authority.
        db.execSQL("""UPDATE works SET auto_allowed=0,required=0 WHERE EXISTS(
            SELECT 1 FROM sources s WHERE s.id=works.source_id AND s.module=works.module
                AND s.metadata LIKE '%"transient":true%' AND s.metadata LIKE '%"autonomous":true%')""")
        db.execSQL("""DELETE FROM claims WHERE work_id IN (SELECT w.id FROM works w
            WHERE w.auto_allowed=0 AND w.explicit=0 AND NOT EXISTS(SELECT 1 FROM members m WHERE m.work_id=w.id AND m.explicit=1))""")
    }
    private fun upgradeV4(db:SQLiteDatabase){
        db.execSQL("""CREATE INDEX observed_original_digest ON observed_originals(sha,bytes,work_id)""")
        db.execSQL("""CREATE TABLE objective_site_observations(objective_id TEXT NOT NULL,objective_revision TEXT NOT NULL,
            site_url TEXT NOT NULL,source_id TEXT NOT NULL,work_id TEXT NOT NULL,source_identity TEXT NOT NULL,canonical_key TEXT,canonical_edition TEXT,
            hash_roster TEXT,hash_verified INTEGER NOT NULL,complete INTEGER NOT NULL,available INTEGER NOT NULL,
            verified_available INTEGER NOT NULL,pixels INTEGER,bitrate INTEGER,observed_at INTEGER NOT NULL,
            PRIMARY KEY(objective_id,objective_revision,site_url,source_id,work_id))""")
        db.execSQL("""CREATE INDEX objective_site_scope ON objective_site_observations(objective_id,objective_revision,site_url)""")
    }
    private fun upgradeV5(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE content_elections(account TEXT NOT NULL,sha TEXT NOT NULL,bytes INTEGER NOT NULL,
            work_id TEXT NOT NULL,token TEXT NOT NULL,started INTEGER NOT NULL DEFAULT 0,verified_object_id INTEGER,
            updated INTEGER NOT NULL,PRIMARY KEY(account,sha,bytes),FOREIGN KEY(verified_object_id) REFERENCES objects(id))""")
        db.execSQL("""CREATE INDEX content_election_owner ON content_elections(work_id,token)""")
        db.execSQL("""CREATE TABLE book_packages(work_id TEXT NOT NULL,object_id INTEGER NOT NULL,metadata TEXT NOT NULL,
            member_ids TEXT NOT NULL,recorded INTEGER NOT NULL,retired_by INTEGER,
            PRIMARY KEY(work_id,object_id),FOREIGN KEY(object_id) REFERENCES objects(id),FOREIGN KEY(retired_by) REFERENCES objects(id))""")
    }
    private fun upgradeV6(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE storage_epochs(source_id TEXT NOT NULL,module TEXT NOT NULL,generation INTEGER NOT NULL,
            PRIMARY KEY(source_id,module))""")
        db.execSQL("""CREATE TABLE storage_decisions(source_id TEXT NOT NULL,module TEXT NOT NULL,acceptable INTEGER NOT NULL,
            evidence TEXT NOT NULL,generation INTEGER NOT NULL,updated INTEGER NOT NULL,account TEXT NOT NULL,PRIMARY KEY(source_id,module))""")
        db.execSQL("""CREATE INDEX bindings_object ON bindings(object_id,work_id)""")
    }
    private fun upgradeV7(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE book_retirement_reservations(object_id INTEGER PRIMARY KEY,work_id TEXT NOT NULL,
            replacement_id INTEGER NOT NULL,started INTEGER NOT NULL DEFAULT 0,created INTEGER NOT NULL,
            FOREIGN KEY(object_id) REFERENCES objects(id),FOREIGN KEY(replacement_id) REFERENCES objects(id))""")
    }
    private fun upgradeV8(db:SQLiteDatabase){
        db.execSQL("ALTER TABLE content_elections ADD COLUMN delivery_key TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE content_elections ADD COLUMN delivery_module TEXT NOT NULL DEFAULT ''")
        db.execSQL("""CREATE INDEX pending_content_delivery ON content_elections(started,updated,work_id)""")
        db.execSQL("""CREATE TABLE delivery_holds(account TEXT PRIMARY KEY,until INTEGER NOT NULL,reason TEXT NOT NULL,updated INTEGER NOT NULL)""")
        db.execSQL("""CREATE TABLE search_results(source_id TEXT NOT NULL,module TEXT NOT NULL,query TEXT NOT NULL,
            work_id TEXT NOT NULL,observed_at INTEGER NOT NULL,PRIMARY KEY(source_id,module,query,work_id))""")
        db.execSQL("""CREATE INDEX search_results_query ON search_results(module,query,work_id)""")
        db.execSQL("""CREATE TABLE media_packages(work_id TEXT NOT NULL,member_id TEXT NOT NULL,object_id INTEGER NOT NULL,
            metadata TEXT NOT NULL,recorded INTEGER NOT NULL,retired_by INTEGER,
            PRIMARY KEY(work_id,member_id,object_id),FOREIGN KEY(object_id) REFERENCES objects(id),FOREIGN KEY(retired_by) REFERENCES objects(id))""")
        db.execSQL("""CREATE INDEX media_packages_object ON media_packages(object_id,work_id,member_id)""")
        db.execSQL("""CREATE TABLE media_retirement_reservations(object_id INTEGER PRIMARY KEY,work_id TEXT NOT NULL,
            member_id TEXT NOT NULL,replacement_id INTEGER NOT NULL,started INTEGER NOT NULL DEFAULT 0,created INTEGER NOT NULL,
            FOREIGN KEY(object_id) REFERENCES objects(id),FOREIGN KEY(replacement_id) REFERENCES objects(id))""")
    }
    private fun upgradeRetrievalElections(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE retrieval_elections(account TEXT NOT NULL,sha TEXT NOT NULL,bytes INTEGER NOT NULL,
            token TEXT NOT NULL,member_id TEXT NOT NULL,PRIMARY KEY(account,sha,bytes),
            FOREIGN KEY(token,member_id) REFERENCES claim_members(token,member_id) ON DELETE CASCADE)""")
        db.execSQL("""CREATE INDEX retrieval_election_claim ON retrieval_elections(token,member_id)""")
    }
    private fun upgradeV9(db:SQLiteDatabase){
        db.execSQL("ALTER TABLE content_elections ADD COLUMN recovery_after INTEGER NOT NULL DEFAULT 0")
        db.execSQL("""CREATE INDEX pending_content_retry ON content_elections(started,recovery_after,updated,work_id)""")
    }
    private fun upgradeV10(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE edition_retirement_outcomes(kind TEXT NOT NULL,work_id TEXT NOT NULL,prior_work_id TEXT NOT NULL,
            prior_object_id INTEGER NOT NULL,replacement_object_id INTEGER NOT NULL,disposition TEXT NOT NULL,path TEXT NOT NULL,observed_at INTEGER NOT NULL,
            PRIMARY KEY(kind,work_id,prior_object_id,replacement_object_id),FOREIGN KEY(prior_object_id) REFERENCES objects(id),FOREIGN KEY(replacement_object_id) REFERENCES objects(id))""")
        db.execSQL("CREATE INDEX edition_retirement_work ON edition_retirement_outcomes(work_id,disposition)")
        db.execSQL("CREATE INDEX edition_retirement_prior_work ON edition_retirement_outcomes(prior_work_id,disposition)")
    }
    private fun upgradeEpisodeRetirements(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE episode_source_retirements(object_id INTEGER PRIMARY KEY,replacement_id INTEGER NOT NULL,certificate TEXT NOT NULL,
            source_location INTEGER NOT NULL,output_location INTEGER NOT NULL,metadata TEXT NOT NULL,started INTEGER NOT NULL DEFAULT 0,
            disposition TEXT,path TEXT,observed_at INTEGER,created INTEGER NOT NULL,FOREIGN KEY(object_id) REFERENCES objects(id),FOREIGN KEY(replacement_id) REFERENCES objects(id))""")
        db.execSQL("CREATE INDEX episode_retirement_replacement ON episode_source_retirements(replacement_id,disposition)")
    }
    private fun upgradePreferenceDependencies(db:SQLiteDatabase){
        // Metadata-only inverted dependency index. Existing catalogue is
        // populated lazily through ordinary observation/maintenance, not a
        // migration-time full scan or original retrieval.
        db.execSQL("""CREATE TABLE preference_dependencies(domain TEXT NOT NULL,term TEXT NOT NULL,work_id TEXT NOT NULL,
            PRIMARY KEY(domain,term,work_id),FOREIGN KEY(work_id) REFERENCES works(id) ON DELETE CASCADE)""")
        db.execSQL("CREATE INDEX preference_dependencies_work ON preference_dependencies(work_id)")
        db.execSQL("""CREATE TABLE preference_indexed(work_id TEXT PRIMARY KEY,FOREIGN KEY(work_id) REFERENCES works(id) ON DELETE CASCADE)""")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
        require(oldVersion in 1..30&&newVersion==31){"Unsupported download store schema migration $oldVersion to $newVersion"}
        if(oldVersion==1)upgradeV2(db)
        if(oldVersion<=2)upgradeV3(db)
        if(oldVersion<=3)upgradeV4(db)
        if(oldVersion<=4)upgradeV5(db)
        if(oldVersion<=5)upgradeV6(db)
        if(oldVersion<=6)upgradeV7(db)
        if(oldVersion<=7)upgradeV8(db)
        if(oldVersion<=8)upgradeV9(db)
        if(oldVersion<=9)upgradeV10(db)
        if(oldVersion<=10)upgradeRetrievalElections(db)
        if(oldVersion<=11)upgradeEpisodeRetirements(db)
        if(oldVersion<=12)upgradePreferenceDependencies(db)
        if(oldVersion<=13)upgradeExplorationChoices(db)
        if(oldVersion<=14)upgradeCatalogueLedger(db)
        if(oldVersion<=15)upgradeUserTransfers(db)
        if(oldVersion<=16)upgradeCustomPolicyGeneration(db)
        if(oldVersion<=17)upgradeRatingRemoval(db)
        if(oldVersion<=18)upgradeRatingMemberProvenance(db)
        if(oldVersion<=19)upgradeRatingPolicyCauses(db)
        if(oldVersion<=20)upgradeRatingPolicyRestores(db)
        if(oldVersion<=21)upgradeAcquisitionNaming(db)
        if(oldVersion<=22)upgradeOwnerAcquisitionChoices(db)
        if(oldVersion in 24..25){
            // Only the private search accelerator is rebuilt; never the
            // Gallery, source inventory, ownership or publication ledger.
            db.execSQL("DROP TRIGGER IF EXISTS works_media_search_insert")
            db.execSQL("DROP TRIGGER IF EXISTS works_media_search_update")
            db.execSQL("DROP TRIGGER IF EXISTS works_media_search_delete")
            db.execSQL("DROP TABLE IF EXISTS works_media_search")
        }
        if(oldVersion<=25)upgradeMediaSearch(db)
        if(oldVersion<=24)upgradeQualifiedSearchMembership(db)
        if(oldVersion<=25)reopenUnqualifiedSearches(db)
        // The former bootstrap could grant an unbounded 3D catalogue from
        // temporary phone space alone. Only invalidate obsolete authority,
        // never inventory, receipts, selections, or existing assets.
        if(oldVersion<=26)db.execSQL("""UPDATE storage_decisions SET acceptable=0 WHERE module='3D Assets' AND acceptable=1 AND
            (NOT json_valid(evidence) OR COALESCE(json_extract(CASE WHEN json_valid(evidence) THEN evidence ELSE '{}' END,'$.marginalBytes'),-1)<0 OR
            COALESCE(json_extract(CASE WHEN json_valid(evidence) THEN evidence ELSE '{}' END,'$.marginalBytes'),-1)>
            COALESCE(NULLIF(json_extract(CASE WHEN json_valid(evidence) THEN evidence ELSE '{}' END,'$.observedMedianPackageBytes'),0),
                json_extract(CASE WHEN json_valid(evidence) THEN evidence ELSE '{}' END,'$.ownerSelectedRetainedBytes'),0))""")
        upgradeGalleryGamePathIndex(db)
        upgradeTorrentChoices(db)
        NexusDownloadAliasIndex.install(db)
        db.execSQL(NexusDownloadReviewRows.INDEX)
    }
    /** Historic observations are preserved as discovery history, but only a
     * current adapter proof may admit them as results. */
    private fun upgradeQualifiedSearchMembership(db:SQLiteDatabase){
        db.execSQL("ALTER TABLE search_results ADD COLUMN qualified INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE INDEX search_results_qualified ON search_results(module,query,qualified,work_id)")
    }
    /** A completed old query must not remain exhausted after its unreliable
     * memberships are withheld. Reopen only affected search frontiers
     * (not HISTORY, RELEASES, OBJECTIVE, or Games). No network work starts
     * until an ordinary search or existing independent objective requests it. */
    private fun reopenUnqualifiedSearches(db:SQLiteDatabase){
        db.execSQL("UPDATE search_results SET qualified=1 WHERE module='Games'")
        val affected="""scope='SEARCH' AND module<>'Games' AND query NOT LIKE 'legacy-catalogue:%'
            AND query IN (SELECT query FROM search_results WHERE qualified=0 AND module<>'Games')"""
        db.execSQL("CREATE TEMP TABLE search_reopen_epochs AS SELECT DISTINCT epoch FROM catalogue_cursor_refs WHERE "+affected)
        db.delete("catalogue_cursor_refs",affected,null)
        db.execSQL("""DELETE FROM catalogue_cursor_rows WHERE epoch IN (SELECT epoch FROM search_reopen_epochs)
            AND NOT EXISTS(SELECT 1 FROM catalogue_cursor_refs r WHERE r.epoch=catalogue_cursor_rows.epoch)""")
        db.execSQL("DROP TABLE search_reopen_epochs")
        db.delete("position_cursor_chunks",affected,null)
        db.execSQL("UPDATE positions SET cursor=NULL,cursor_chunked=0,complete=0,updated=0,generation=generation+1 WHERE "+affected)
    }
    /** Only new deliberate UI selection transactions can create these
     * events. Never backfill from old explicit flags, imported favourites,
     * ownership, automatic acquisition or completed transfers. */
    private fun upgradeOwnerAcquisitionChoices(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE owner_acquisition_choices(event_id TEXT PRIMARY KEY,origin_module TEXT NOT NULL,descriptor TEXT NOT NULL,
            observed_at INTEGER NOT NULL,account TEXT NOT NULL,authority TEXT NOT NULL,delivered INTEGER NOT NULL DEFAULT 0,retry_at INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("CREATE INDEX owner_acquisition_choices_due ON owner_acquisition_choices(origin_module,delivered,retry_at,observed_at,event_id)")
    }
    /** Preserve acquisition order independently of live objects/bindings.
     * Upgrade copies only retained database evidence, never Library originals.
     * Events and allocated ordinals are append-only: deletion, relocation,
     * re-binding and verified edition replacement cannot recycle a number. */
    private fun upgradeAcquisitionNaming(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE naming_acquisitions(id INTEGER PRIMARY KEY AUTOINCREMENT,account TEXT NOT NULL,work TEXT NOT NULL,
            member TEXT NOT NULL,metadata TEXT NOT NULL,acquired INTEGER NOT NULL,sha TEXT NOT NULL,bytes INTEGER NOT NULL)""")
        db.execSQL("CREATE INDEX naming_acquisitions_account ON naming_acquisitions(account,id)")
        db.execSQL("CREATE INDEX naming_acquisitions_member ON naming_acquisitions(account,work,member,id)")
        db.execSQL("""CREATE TABLE naming_ordinals(account TEXT NOT NULL,work TEXT NOT NULL,member TEXT NOT NULL,combination TEXT NOT NULL,
            ordinal INTEGER NOT NULL,event INTEGER NOT NULL,stable INTEGER NOT NULL,PRIMARY KEY(account,work,member,combination))""")
        db.execSQL("CREATE INDEX naming_ordinals_combination ON naming_ordinals(account,combination,ordinal)")
        db.execSQL("""CREATE TABLE naming_exact_content(account TEXT NOT NULL,combination TEXT NOT NULL,sha TEXT NOT NULL,bytes INTEGER NOT NULL,
            ordinal INTEGER NOT NULL,PRIMARY KEY(account,combination,sha,bytes))""")
        db.execSQL("""CREATE TABLE naming_acquisition_frontier(account TEXT PRIMARY KEY,after_event INTEGER NOT NULL)""")
        db.execSQL("""CREATE TABLE naming_identity_conflicts(account TEXT NOT NULL,work TEXT NOT NULL,member TEXT NOT NULL,
            combination TEXT NOT NULL,event INTEGER NOT NULL,PRIMARY KEY(account,work,member,combination))""")
        db.execSQL("""INSERT INTO naming_acquisitions(account,work,member,metadata,acquired,sha,bytes)
            SELECT account,work,member,metadata,acquired,sha,bytes FROM (
                SELECT o.account,b.work_id AS work,b.member_id AS member,b.metadata,b.verified_at AS acquired,o.sha,o.bytes,o.id AS object_id
                FROM bindings b JOIN objects o ON o.id=b.object_id JOIN works w ON w.id=b.work_id JOIN members m ON m.work_id=b.work_id AND m.id=b.member_id
                WHERE COALESCE(m.destination,w.module)='Porn' AND b.verified_at>0 AND o.verified_at>0 AND
                    (lower(o.path) GLOB '*.mp4' OR lower(o.path) GLOB '*.mkv' OR lower(o.path) GLOB '*.webm' OR lower(o.path) GLOB '*.mov' OR
                        lower(o.path) GLOB '*.avi' OR lower(o.path) GLOB '*.m4v' OR lower(o.path) GLOB '*.wmv')
                UNION ALL
                SELECT o.account,p.work_id,p.member_id,p.metadata,p.recorded,o.sha,o.bytes,o.id
                FROM media_packages p JOIN objects o ON o.id=p.object_id JOIN object_modules om ON om.object_id=o.id
                WHERE om.module='Porn' AND p.recorded>0 AND o.verified_at>0 AND
                    (lower(o.path) GLOB '*.mp4' OR lower(o.path) GLOB '*.mkv' OR lower(o.path) GLOB '*.webm' OR lower(o.path) GLOB '*.mov' OR
                        lower(o.path) GLOB '*.avi' OR lower(o.path) GLOB '*.m4v' OR lower(o.path) GLOB '*.wmv')
            ) ORDER BY acquired,object_id,work,member""")
        db.execSQL("""CREATE TRIGGER naming_acquisition_insert AFTER INSERT ON bindings
            WHEN new.verified_at>0 BEGIN
                INSERT INTO naming_acquisitions(account,work,member,metadata,acquired,sha,bytes)
                SELECT o.account,new.work_id,new.member_id,new.metadata,new.verified_at,o.sha,o.bytes FROM objects o
                JOIN works w ON w.id=new.work_id JOIN members m ON m.work_id=w.id AND m.id=new.member_id
                WHERE o.id=new.object_id AND o.verified_at>0 AND COALESCE(m.destination,w.module)='Porn' AND
                    (lower(o.path) GLOB '*.mp4' OR lower(o.path) GLOB '*.mkv' OR lower(o.path) GLOB '*.webm' OR lower(o.path) GLOB '*.mov' OR
                        lower(o.path) GLOB '*.avi' OR lower(o.path) GLOB '*.m4v' OR lower(o.path) GLOB '*.wmv');
            END""")
    }
    internal data class AcquiredNamingBinding(val module:String,val work:String,val member:String,val title:String,
        val metadata:String,val retained:String,val retainedTitle:String,val memberMetadata:String,val completeBook:Boolean,val sha:String,val mime:String)
    /** Read actual currently published member metadata for this exact remote
     * object/revision. Multiple distinct bindings are retained as ambiguity,
     * never guessed from similar filenames or a different remote alias. */
    internal fun acquiredNamingBindings(account:String,id:Long,path:String,bytes:Long,md5:String):List<AcquiredNamingBinding>{
        if(account!=currentBrowser()||id<=0||bytes<=0||!md5.matches(Regex("[a-f0-9]{32}")))return emptyList()
        return query(readableDatabase,"""SELECT COALESCE(m.destination,w.module) AS module,w.id AS work,m.id AS member,w.title,
            w.metadata,m.metadata AS member_metadata,b.metadata AS retained,o.sha,m.mime,w.kind,
            EXISTS(SELECT 1 FROM book_packages p WHERE p.work_id=w.id AND p.object_id=o.id AND p.retired_by IS NULL) AS complete_book
            FROM objects o JOIN bindings b ON b.object_id=o.id JOIN works w ON w.id=b.work_id
            JOIN members m ON m.work_id=b.work_id AND m.id=b.member_id AND m.version=b.version
            WHERE o.account=? AND o.remote_id=? AND o.path=? AND o.bytes=? AND lower(o.checksum)=? AND o.valid=1
            AND o.verified_at>0 AND b.verified_at>0 AND w.inventory=1 AND w.removed=0 AND m.active=1 AND m.removed=0""",
            listOf(account,id.toString(),path,bytes.toString(),md5)){row->
            val torrent=row.s("kind")=="torrent"
            val context=json(row.s("retained")).optJSONObject("preferenceContext")
            val retained=context?.optJSONObject("metadata")?.toString().orEmpty()
            val retainedTitle=context?.optString("title").orEmpty()
            val facts=if(torrent)row.s("member_metadata")else row.s("metadata")
            val title=if(torrent)json(facts).optString("title")else row.s("title")
            AcquiredNamingBinding(row.s("module"),row.s("work"),row.s("member"),title,facts,retained,retainedTitle,row.s("member_metadata"),
                row.n("complete_book")==1L,row.s("sha"),row.s("mime"))
        }.distinct()
    }
    /** Advance in immutable acquisition order using a bounded transactional
     * window. A missing roster cannot allocate a fabricated group. A later
     * event for a previously known work/member reuses its exact allocation. */
    internal data class NamingOrdinal(val number:Long?,val conflict:Boolean=false)
    internal fun acquisitionOrdinal(account:String,work:String,member:String,roster:List<NexusAcquiredNaming.Actress>,
                                    sha:String,bytes:Long):NamingOrdinal=tx{db->
        require(account==currentBrowser()&&sha.matches(Regex("[a-f0-9]{64}"))&&bytes>0)
        val combination=NexusAcquiredNaming.rosterCombination(roster)
        fun existing(w:String,m:String,g:String)=query(db,"SELECT ordinal FROM naming_ordinals WHERE account=? AND work=? AND member=? AND combination=?",
            listOf(account,w,m,g)){it.n("ordinal")}.singleOrNull()
        fun conflictEvent(w:String,m:String,g:String)=query(db,"SELECT event FROM naming_identity_conflicts WHERE account=? AND work=? AND member=? AND combination=?",
            listOf(account,w,m,g)){it.n("event")}.singleOrNull()
        fun conflicted(w:String,m:String,g:String)=conflictEvent(w,m,g)!=null
        existing(work,member,combination)?.let{return@tx NamingOrdinal(it)}
        fun conflict(w:String,m:String,g:String,event:Long){
            db.insertWithOnConflict("naming_identity_conflicts",null,values("account" to account,"work" to w,"member" to m,
                "combination" to g,"event" to event),SQLiteDatabase.CONFLICT_REPLACE)
        }
        fun exact(g:String,hash:String,extent:Long)=query(db,"SELECT ordinal FROM naming_exact_content WHERE account=? AND combination=? AND sha=? AND bytes=?",
            listOf(account,g,hash,extent.toString())){it.n("ordinal")}.singleOrNull()
        fun allocate(w:String,m:String,persons:List<NexusAcquiredNaming.Actress>,hash:String,extent:Long,event:Long,allowNew:Boolean):Long?{
            val group=NexusAcquiredNaming.rosterCombination(persons)
            val stable=persons.any{it.identity!=null}
            if(conflictEvent(w,m,group)?.let{event<=it}==true)return null
            val assigned=existing(w,m,group)
            val alias=exact(group,hash,extent)
            data class Prior(val group:String,val ordinal:Long,val event:Long)
            val provisional=if(stable&&assigned==null)query(db,"SELECT combination,ordinal,event FROM naming_ordinals WHERE account=? AND work=? AND member=? AND stable=0",
                listOf(account,w,m)){Prior(it.s("combination"),it.n("ordinal"),it.n("event"))}else emptyList()
            var continuity:Long?=null
            if(provisional.isNotEmpty()){
                // Same actual published member AND same exact bytes, with
                // all distinct matching old labels and current positive IDs.
                // This transfers only that one historical allocation, never
                // every file sharing a displayed performer name.
                val old=provisional.singleOrNull()
                val oldFacts=old?.let{
                    query(db,"SELECT metadata FROM naming_acquisitions WHERE account=? AND id=? AND work=? AND member=? AND sha=? AND bytes=?",
                        listOf(account,it.event.toString(),w,m,hash,extent.toString())){row->
                        json(row.s("metadata")).optJSONObject("preferenceContext")?.optJSONObject("metadata")
                    }.singleOrNull()?.let(NexusAcquiredNaming::actressRoster)
                }
                if(old==null||oldFacts==null||!NexusAcquiredNaming.retainedContinuity(persons,oldFacts)||
                    exact(old.group,hash,extent)!=old.ordinal||alias!=null&&alias!=old.ordinal||
                    query(db,"SELECT 1 FROM naming_exact_content WHERE account=? AND combination=? AND ordinal=? AND (sha<>? OR bytes<>?)",
                        listOf(account,group,old.ordinal.toString(),hash,extent.toString())){it.getInt(0)}.isNotEmpty()){
                    conflict(w,m,group,event);return null
                }
                continuity=old.ordinal
            }
            val next=assigned?:continuity?:alias?:if(allowNew){
                val high=query(db,"SELECT MAX(ordinal) AS highest FROM naming_ordinals WHERE account=? AND combination=?",
                    listOf(account,group)){it.number("highest")}.singleOrNull()?:0L
                Math.addExact(high,1L)
            }else return null
            if(assigned==null)db.insertOrThrow("naming_ordinals",null,values("account" to account,"work" to w,
                "member" to m,"combination" to group,"ordinal" to next,"event" to event,"stable" to stable))
            if(alias==null)db.insertOrThrow("naming_exact_content",null,values("account" to account,
                "combination" to group,"sha" to hash,"bytes" to extent,"ordinal" to next))
            db.delete("naming_identity_conflicts","account=? AND work=? AND member=? AND combination=?",
                arrayOf(account,w,m,group))
            return next
        }
        val after=query(db,"SELECT after_event FROM naming_acquisition_frontier WHERE account=?",listOf(account)){it.n("after_event")}.singleOrNull()?:0L
        data class Event(val id:Long,val w:String,val m:String,val metadata:String,val sha:String,val bytes:Long)
        val rows=query(db,"SELECT id,work,member,metadata,sha,bytes FROM naming_acquisitions WHERE account=? AND id>? ORDER BY id LIMIT 256",
            listOf(account,after.toString())){Event(it.n("id"),it.s("work"),it.s("member"),it.s("metadata"),it.s("sha"),it.n("bytes"))}
        var cursor=after
        for(event in rows){
            val facts=json(event.metadata).optJSONObject("preferenceContext")?.optJSONObject("metadata")
            val persons=facts?.let(NexusAcquiredNaming::actressRoster)
            if(persons!=null)allocate(event.w,event.m,persons,event.sha,event.bytes,event.id,true)
            cursor=event.id
        }
        if(cursor!=after)db.insertWithOnConflict("naming_acquisition_frontier",null,values("account" to account,"after_event" to cursor),SQLiteDatabase.CONFLICT_REPLACE)
        existing(work,member,combination)?.let{return@tx NamingOrdinal(it)}
        if(conflicted(work,member,combination))return@tx NamingOrdinal(null,true)
        // The current exact publication may have received typed identity
        // evidence after the original name-only receipt. Permit only the
        // individually witnessed historical reservation, with no arbitrary
        // fresh number if the original event is not yet processed.
        val processed=query(db,"SELECT MIN(id) AS first FROM naming_acquisitions WHERE account=? AND work=? AND member=? AND sha=? AND bytes=? AND id<=?",
            listOf(account,work,member,sha,bytes.toString(),cursor.toString())){it.number("first")}.singleOrNull()
        val continued=if(processed!=null)allocate(work,member,roster,sha,bytes,processed,false)else null
        NamingOrdinal(continued,conflicted(work,member,combination))
    }
    private fun upgradeRatingMemberProvenance(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE rating_policy_members(work_id TEXT NOT NULL,member_id TEXT NOT NULL,version TEXT NOT NULL,
            original_sha TEXT NOT NULL,original_bytes INTEGER NOT NULL,rating_proof TEXT NOT NULL,PRIMARY KEY(work_id,member_id,version))""")
        db.execSQL("CREATE INDEX rating_member_original ON rating_policy_members(original_sha,original_bytes)")
    }
    /** One logical member may have several independently removed cloud
     * aliases or output bindings. Preserve separate policy causes while
     * retaining the old receipt's actual completion clock conservatively. */
    private fun upgradeRatingPolicyCauses(db:SQLiteDatabase){
        db.execSQL("ALTER TABLE rating_policy_removals ADD COLUMN authorized_at INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE INDEX rating_policy_receipt_proof ON rating_policy_removals(rating_proof,created)")
        db.execSQL("CREATE INDEX rating_policy_receipt_original ON rating_policy_removals(sha,bytes,authorized_at,created)")
        db.execSQL("DROP INDEX rating_member_original")
        db.execSQL("ALTER TABLE rating_policy_members RENAME TO rating_policy_members_v19")
        db.execSQL("""CREATE TABLE rating_policy_members(work_id TEXT NOT NULL,member_id TEXT NOT NULL,version TEXT NOT NULL,
            original_sha TEXT NOT NULL,original_bytes INTEGER NOT NULL,rating_proof TEXT NOT NULL,decision_at INTEGER NOT NULL,
            PRIMARY KEY(work_id,member_id,version,rating_proof))""")
        db.execSQL("""INSERT INTO rating_policy_members SELECT m.work_id,m.member_id,m.version,m.original_sha,m.original_bytes,m.rating_proof,
            COALESCE((SELECT MAX(r.created) FROM rating_policy_removals r WHERE r.rating_proof=m.rating_proof),
                (SELECT o.created FROM removed_originals o WHERE o.sha=m.original_sha AND o.bytes=m.original_bytes AND o.rating_proof=m.rating_proof),0)
            FROM rating_policy_members_v19 m""")
        db.execSQL("DROP TABLE rating_policy_members_v19")
        db.execSQL("CREATE INDEX rating_member_original ON rating_policy_members(original_sha,original_bytes,decision_at)")
    }
    /** Explicit Restore is a scoped owner Keep exception, not positive
     * preference evidence and not a global content pin. Record actual
     * restored logical membership and exact original bytes separately. */
    private fun upgradeRatingPolicyRestores(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE rating_policy_restores(work_id TEXT NOT NULL,member_id TEXT NOT NULL,version TEXT NOT NULL,
            original_sha TEXT NOT NULL,original_bytes INTEGER NOT NULL,restored_at INTEGER NOT NULL,
            PRIMARY KEY(work_id,member_id,version,original_sha,original_bytes))""")
        db.execSQL("CREATE INDEX rating_restore_original ON rating_policy_restores(original_sha,restored_at)")
    }
    private fun upgradeRatingRemoval(db:SQLiteDatabase){
        db.execSQL("ALTER TABLE removed_originals ADD COLUMN removal_kind TEXT NOT NULL DEFAULT 'owner'")
        db.execSQL("ALTER TABLE removed_originals ADD COLUMN rating_proof TEXT")
        db.execSQL("""CREATE TABLE rating_policy_removals(account TEXT NOT NULL,remote_id INTEGER NOT NULL,bytes INTEGER NOT NULL,
            sha TEXT,rating_proof TEXT NOT NULL,created INTEGER NOT NULL,PRIMARY KEY(account,remote_id,bytes,rating_proof))""")
    }
    private fun upgradeCustomPolicyGeneration(db:SQLiteDatabase){
        db.execSQL("ALTER TABLE modules ADD COLUMN policy_generation INTEGER NOT NULL DEFAULT 1")
        db.execSQL("ALTER TABLE members ADD COLUMN custom_policy_generation INTEGER NOT NULL DEFAULT -1")
        db.execSQL("CREATE INDEX members_destination_policy ON members(destination,custom_policy_generation,work_id)")
        // No migration-time catalogue scan. Current policy gates every
        // candidate immediately; stale preference projections are paged by
        // ordinary independent discovery maintenance.
    }
    private fun upgradeUserTransfers(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE user_transfer_requests(work_id TEXT PRIMARY KEY,nonce TEXT NOT NULL UNIQUE,job_id INTEGER NOT NULL UNIQUE,
            revision TEXT NOT NULL,account TEXT NOT NULL,module TEXT NOT NULL,held INTEGER NOT NULL DEFAULT 0,created INTEGER NOT NULL,
            FOREIGN KEY(work_id) REFERENCES works(id) ON DELETE CASCADE)""")
        db.execSQL("""CREATE TABLE user_transfer_members(nonce TEXT NOT NULL,member_id TEXT NOT NULL,version TEXT NOT NULL,
            PRIMARY KEY(nonce,member_id),FOREIGN KEY(nonce) REFERENCES user_transfer_requests(nonce) ON DELETE CASCADE)""")
    }
    private fun upgradeCatalogueLedger(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE catalogue_cursor_rows(epoch TEXT NOT NULL,kind TEXT NOT NULL,key TEXT NOT NULL,value TEXT NOT NULL,
            sequence INTEGER NOT NULL,available_at INTEGER NOT NULL,PRIMARY KEY(epoch,kind,key)) WITHOUT ROWID""")
        db.execSQL("CREATE INDEX catalogue_cursor_order ON catalogue_cursor_rows(epoch,kind,available_at,sequence,key)")
        db.execSQL("""CREATE TABLE catalogue_cursor_refs(epoch TEXT NOT NULL,source_id TEXT NOT NULL,module TEXT NOT NULL,scope TEXT NOT NULL,
            query TEXT NOT NULL,PRIMARY KEY(epoch,source_id,module,scope,query)) WITHOUT ROWID""")
        db.execSQL("CREATE INDEX catalogue_cursor_position_ref ON catalogue_cursor_refs(source_id,module,scope,query)")
        // Retain every existing cursor exactly, including a historical
        // JSON state larger than Android's CursorWindow. Only legacy/other
        // adapter strings use this chunk transport; the new adaptive ledger
        // uses compact position cursors and independent incremental rows.
        db.execSQL("ALTER TABLE positions ADD COLUMN cursor_chunked INTEGER NOT NULL DEFAULT 0")
        db.execSQL("""CREATE TABLE position_cursor_chunks(source_id TEXT NOT NULL,module TEXT NOT NULL,scope TEXT NOT NULL,
            query TEXT NOT NULL,chunk INTEGER NOT NULL,body TEXT NOT NULL,
            PRIMARY KEY(source_id,module,scope,query,chunk)) WITHOUT ROWID""")
        val large=query(db,"SELECT source_id,module,scope,query,length(cursor) AS extent FROM positions WHERE length(cursor)>32768",emptyList()){
            listOf(it.s("source_id"),it.s("module"),it.s("scope"),it.s("query")) to it.n("extent")
        }
        for((keys,extent) in large){
            var start=1L;var index=0
            while(start<=extent){
                val piece=query(db,"SELECT substr(cursor,?,32768) AS piece FROM positions WHERE source_id=? AND module=? AND scope=? AND query=?",
                    listOf(start.toString())+keys){it.s("piece")}.single()
                db.insertOrThrow("position_cursor_chunks",null,values("source_id" to keys[0],"module" to keys[1],"scope" to keys[2],
                    "query" to keys[3],"chunk" to index++,"body" to piece))
                start+=32768L
            }
            db.update("positions",values("cursor" to null,"cursor_chunked" to true),"source_id=? AND module=? AND scope=? AND query=?",keys.toTypedArray())
        }
    }
    private fun upgradeExplorationChoices(db:SQLiteDatabase){
        // A discovery hit/metadata flag is not an acquisition grant. This
        // table records a local agent's exact, account-bound selection. It
        // never represents a standing objective or owner rating.
        db.execSQL("""CREATE TABLE preference_exploration_selection(work_id TEXT NOT NULL,revision TEXT NOT NULL,account TEXT NOT NULL,
            authority TEXT NOT NULL,evidence_revision INTEGER NOT NULL,selected_at INTEGER NOT NULL,
            PRIMARY KEY(work_id,revision,account,authority),FOREIGN KEY(work_id) REFERENCES works(id) ON DELETE CASCADE) WITHOUT ROWID""")
    }
    private inline fun <T> tx(block:(SQLiteDatabase)->T):T {
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try { val value=block(db);db.setTransactionSuccessful();return value }finally{db.endTransaction()}
    }
    private fun values(vararg fields:Pair<String,Any?>)=ContentValues().apply{
        fields.forEach{(key,value)->when(value){
            null->putNull(key);is String->put(key,value);is Int->put(key,value);is Long->put(key,value)
            is Boolean->put(key,if(value)1 else 0);else->error("Unsupported database field $key")
        }}
    }
    private fun Cursor.s(name:String)=getString(getColumnIndexOrThrow(name))
    private fun Cursor.n(name:String)=getLong(getColumnIndexOrThrow(name))
    private fun Cursor.optional(name:String)=getColumnIndexOrThrow(name).let{if(isNull(it))null else getString(it)}
    private fun Cursor.number(name:String)=getColumnIndexOrThrow(name).let{if(isNull(it))null else getLong(it)}
    private fun Cursor.b(name:String)=n(name)!=0L
    private fun <T> query(db:SQLiteDatabase,sql:String,args:List<String> = emptyList(),read:(Cursor)->T):List<T> =
        db.rawQuery(sql,args.toTypedArray()).use{c->buildList{while(c.moveToNext())add(read(c))}}
    private fun digest(vararg parts:Any?):String=MessageDigest.getInstance("SHA-256")
        .digest(JSONArray(parts.map{it?:JSONObject.NULL}).toString().toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
    private fun json(raw:String)=runCatching{JSONObject(raw)}.getOrDefault(JSONObject())
    private fun sha(value:String?)=value?.lowercase()?.takeIf{it.matches(Regex("[0-9a-f]{64}"))}
    private fun memberVersion(m:Member):String {
        val metadata=json(m.metadata)
        val torrent=m.method.startsWith("torrent",true)
        val sourceRevision=metadata.optString("sourceRevision")
        val version=metadata.optString("version")
        return digest(m.id,if(torrent)null else m.sha256?.lowercase(),m.bytes,sourceRevision,version,
            m.relativePath,m.mime,m.destinationModule,if(!torrent&&m.sha256==null&&sourceRevision.isBlank()&&version.isBlank())m.url else null)
    }
    /** Destination, preference estimates and learned digests can change.
     * The immutable descriptor/member witness must not. */
    internal fun torrentMemberWitness(w:Work,m:Member):String {
        val meta=json(m.metadata)
        return digest(w.identity,w.edition,m.id,meta.optString("infoDigest"),meta.optInt("index",-1),
            meta.optString("path",m.name),m.bytes,m.mime,
            meta.optString("bep52Root"))
    }
    private data class TorrentChoice(val wanted:Boolean,val destination:String?)
    private fun torrentChoice(db:SQLiteDatabase,w:Work,m:Member):TorrentChoice?{
        if(w.module!="Torrents"||!m.method.startsWith("torrent",true))return null
        return query(db,"SELECT wanted,destination FROM torrent_member_choices WHERE work_id=? AND member_id=? AND witness=?",
            listOf(w.id,m.id,torrentMemberWitness(w,m))){TorrentChoice(it.b("wanted"),it.optional("destination"))}.singleOrNull()
    }
    private fun withTorrentDestination(db:SQLiteDatabase,w:Work,m:Member):Member{
        val choice=torrentChoice(db,w,m)?.takeIf{it.wanted}?:return m
        val destination=choice.destination?:return m
        return m.copy(destinationModule=destination,relativePath=if(destination in setOf("Games","3D Assets"))
            json(m.metadata).optString("path",m.relativePath) else m.name)
    }
    private val torrentChoiceAllowedSql="""NOT EXISTS(SELECT 1 FROM torrent_member_choices tc
        WHERE tc.work_id=m.work_id AND tc.member_id=m.id AND tc.version=m.version AND tc.wanted=0)"""
    private fun source(c:Cursor)=Source(c.s("id"),c.s("url"),c.s("title"),c.s("module"),c.s("method"),c.s("metadata"),c.b("enabled"))
    private fun member(c:Cursor)=Member(c.s("id"),c.s("url"),c.s("name"),c.s("mime"),c.number("bytes"),c.optional("sha"),
        c.s("method"),c.s("metadata"),c.s("relative_path"),c.optional("destination"))
    private fun receipt(c:Cursor)=Receipt(c.s("account"),c.s("path"),c.n("remote_id"),c.n("bytes"),c.s("sha"),c.s("checksum"))
    private fun work(db:SQLiteDatabase,c:Cursor):Work {
        val id=c.s("id")
        return Work(id,c.s("source_id"),c.s("module"),c.s("title"),c.s("identity"),c.s("edition"),
            query(db,"SELECT * FROM members WHERE work_id=? AND active=1 ORDER BY ordinal,id",listOf(id),::member),
            c.b("inventory"),c.s("metadata"),c.s("kind"),c.number("score")?.toInt(),c.b("explicit"),
            c.b("followed"),c.b("required"))
    }

    fun modules():List<String> = NexusDownloadV11Contract.modules+
        query(readableDatabase,"SELECT name FROM modules ORDER BY name"){it.s("name")}.filterNot{it in NexusDownloadV11Contract.modules}
    fun putModule(name:String,description:String,policy:String="selection")=tx{db->
        require(name.isNotBlank()&&name!="Unassigned"&&name !in NexusDownloadV11Contract.modules)
        require(policy in setOf("selection","exhaustive","preference","storage-aware"))
        val old=query(db,"SELECT policy,policy_generation FROM modules WHERE name=?",listOf(name)){it.s("policy") to it.n("policy_generation")}.singleOrNull()
        if(old==null){
            db.insertOrThrow("modules",null,values("name" to name,"description" to description,"policy" to policy,"policy_generation" to 1L))
        }else if(old.first!=policy){
            db.update("modules",values("description" to description,"policy" to policy,"policy_generation" to Math.addExact(old.second,1L)),"name=?",arrayOf(name))
            // A previous storage-aware permission is not valid under a
            // different policy or when the policy later changes back.
            db.execSQL("INSERT OR IGNORE INTO storage_epochs(source_id,module,generation) SELECT id,module,0 FROM sources WHERE module=?",arrayOf(name))
            db.execSQL("UPDATE storage_epochs SET generation=generation+1 WHERE module=?",arrayOf(name))
            db.delete("storage_decisions","module=?",arrayOf(name))
            // Only in-flight leases touching this receiving module need
            // immediate fencing; explicit selections and current objectives
            // retain authority. Retain stages, originals and write journals.
            for(id in affectedCustomClaims(db,name))fenceObjectiveClaims(db,id)
        }else db.update("modules",values("description" to description),"name=?",arrayOf(name))
        Unit
    }
    private fun affectedCustomClaims(db:SQLiteDatabase,module:String):List<String> = query(db,
        """SELECT DISTINCT c.work_id FROM claims c JOIN works w ON w.id=c.work_id
            JOIN claim_members cm ON cm.token=c.token JOIN members m ON m.work_id=w.id AND m.id=cm.member_id
            WHERE COALESCE(m.destination,w.module)=?""",listOf(module)){it.s("work_id")}
    private fun policyGeneration(db:SQLiteDatabase,module:String):Long=query(db,
        "SELECT policy_generation FROM modules WHERE name=?",listOf(module)){it.n("policy_generation")}.singleOrNull()?:-1L
    /** Selection/exhaustive policy is live, not a stale member bit.
     * Preference/storage projections must belong to this exact generation.
     * Standard modules retain their existing policy and storage semantics. */
    private val effectiveAutomaticMemberSql="""(
        (m.eligible_auto=1 AND NOT EXISTS(SELECT 1 FROM modules cp WHERE cp.name=COALESCE(m.destination,w.module))) OR
        EXISTS(SELECT 1 FROM modules cp WHERE cp.name=COALESCE(m.destination,w.module)
            AND (cp.policy='exhaustive' OR (cp.policy IN ('preference','storage-aware') AND
                m.custom_policy_generation=cp.policy_generation AND m.eligible_auto=1))) OR
        (COALESCE(m.destination,w.module)=w.module AND
            (w.module='3D Assets' OR EXISTS(SELECT 1 FROM modules sp WHERE sp.name=w.module AND sp.policy='storage-aware')) AND
            EXISTS(SELECT 1 FROM storage_decisions d JOIN storage_epochs e ON e.source_id=d.source_id AND e.module=d.module AND e.generation=d.generation
                WHERE d.source_id=w.source_id AND d.module=w.module AND d.acceptable=1 AND d.account=?)))"""
    /** Reproject a bounded page of previously retained catalogue members
     * only after policy revision. No media retrieval, source reindex or
     * repeated native taste inference. Missing rows remain a durable
     * generation mismatch until this module's own maintenance resumes. */
    fun refreshCustomPolicyProjection(module:String,limit:Int,stop:()->Boolean):Boolean{
        require(limit>0)
        val ids=query(readableDatabase,"""SELECT DISTINCT w.id FROM works w JOIN members m ON m.work_id=w.id
            JOIN modules cp ON cp.name=COALESCE(m.destination,w.module)
            WHERE w.module=? AND w.removed=0 AND w.auto_allowed=1 AND m.active=1 AND m.removed=0
            AND cp.policy IN ('preference','storage-aware') AND m.custom_policy_generation<>cp.policy_generation
            ORDER BY w.id LIMIT ?""",listOf(module,limit.toString())){it.s("id")}
        var changed=false
        for(id in ids){
            if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException()
            if(tx{db->
                val work=query(db,"SELECT * FROM works WHERE id=? AND auto_allowed=1 AND removed=0",listOf(id)){work(db,it)}.singleOrNull()?:return@tx false
                val stale=query(db,"""SELECT m.id,cp.policy_generation FROM members m JOIN works w ON w.id=m.work_id
                    JOIN modules cp ON cp.name=COALESCE(m.destination,w.module)
                    WHERE m.work_id=? AND m.active=1 AND m.removed=0 AND cp.policy IN ('preference','storage-aware')
                    AND m.custom_policy_generation<>cp.policy_generation""",listOf(id)){it.s("id") to it.n("policy_generation")}.toMap()
                if(stale.isEmpty())return@tx false
                for(member in work.members){
                    val generation=stale[member.id]?:continue
                    db.update("members",values("eligible_auto" to eligible(db,work.copy(explicit=false),member,false),
                        "custom_policy_generation" to generation),"work_id=? AND id=? AND active=1",arrayOf(id,member.id))
                }
                fenceObjectiveClaims(db,id)
                true
            })changed=true
        }
        return changed||ids.isNotEmpty()
    }
    fun customModules()=query(readableDatabase,"SELECT * FROM modules ORDER BY name"){EntryModule(it.s("name"),it.s("description"),it.s("policy"))}
    /** A receiving folder/policy change may also release work held by
     * Torrents or another actual source module. Wake just those agents. */
    fun receivingAgents(module:String):List<String> = query(readableDatabase,
        """SELECT DISTINCT w.module FROM members m JOIN works w ON w.id=m.work_id
            WHERE m.destination=? AND w.module<>? AND m.active=1 AND m.removed=0 AND w.removed=0""",
        listOf(module,module)){it.s("module")}

    private val sourceFactsSql="CASE WHEN json_valid(metadata) THEN metadata ELSE '{}' END"
    private val registeredSourceSql="COALESCE(lower(CAST(json_extract($sourceFactsSql,'$.transient') AS TEXT)),'0') NOT IN ('1','true')"
    private val retiredWebsiteSql="COALESCE(lower(CAST(json_extract($sourceFactsSql,'$.ownerRemovedWebsite') AS TEXT)),'0') IN ('1','true')"
    private fun source(db:SQLiteDatabase,id:String,module:String):Source?=
        query(db,"SELECT * FROM sources WHERE id=? AND module=?",listOf(id,module),::source).singleOrNull()
    private fun putSource(db:SQLiteDatabase,source:Source,ownerRestore:Boolean=false){
        require(source.id.isNotBlank()&&source.module.isNotBlank()&&source.url.isNotBlank())
        val prior=this.source(db,source.id,source.module)
        if(prior!=null&&NexusDownloadV11WebsitePolicy.removed(prior)&&!ownerRestore&&!NexusDownloadV11WebsitePolicy.removed(source))return
        db.insertWithOnConflict("sources",null,values("id" to source.id,"module" to source.module,"url" to source.url,
            "title" to source.title,"method" to source.method,"metadata" to source.metadata,"enabled" to source.enabled),SQLiteDatabase.CONFLICT_REPLACE)
        if(prior!=null&&(NexusDownloadV11SourceFrontier.registered(prior)||NexusDownloadV11SourceFrontier.registered(source))){
            val changed=!NexusDownloadV11SourceFrontier.sameDiscovery(prior,source)
            if(changed||prior.enabled!=source.enabled){
                // Atomically fence every previously issued position, including
                // user searches and objectives. Preserve unaffected progress
                // on pause/resume rather than starting the archive again.
                val rows=query(db,"SELECT scope,query FROM positions WHERE source_id=? AND module=?",
                    listOf(source.id,source.module)){c->Scope.valueOf(c.s("scope")) to c.s("query")}
                for((scope,term) in rows){
                    val old=position(db,source.id,source.module,scope,term)
                    val retained=if(!changed||term.startsWith("legacy-catalogue:"))old.cursor
                        else if(scope==Scope.HISTORY&&term.isEmpty())
                            NexusDownloadV11SourceFrontier.retainedHistory(prior,source,old.cursor,old.complete)
                        else null
                    val complete=old.complete&&(!changed||term.startsWith("legacy-catalogue:"))
                    writePosition(db,source.id,source.module,scope,term,
                        Position(retained,complete,System.currentTimeMillis(),Math.addExact(old.generation,1)),old.cursor)
                }
                if(changed)invalidateStorageDecision(db,source.id,source.module)
                if(NexusDownloadV11WebsitePolicy.removed(source)){
                    val affected=query(db,"SELECT w.id FROM claims c JOIN works w ON w.id=c.work_id WHERE w.source_id=? AND w.module=?",
                        listOf(source.id,source.module)){it.s("id")}
                    for(workId in affected)fenceObjectiveClaims(db,workId)
                }
            }
        }
    }
    fun putSource(source:Source)=tx{putSource(it,source)}
    /** Compare and write the roster in the same transaction as its fences.
     * A concurrent registration cannot replace a more recent section. */
    fun replaceSource(expected:Source?,next:Source,ownerRestore:Boolean=false):Boolean=tx{db->
        if(source(db,next.id,next.module)!=expected)return@tx false
        if(expected!=null&&NexusDownloadV11WebsitePolicy.removed(expected)&&!ownerRestore)return@tx false
        if(expected==null&&!ownerRestore&&NexusDownloadV11WebsitePolicy.registered(next)){
            val retained=query(db,"SELECT * FROM sources WHERE module=? AND $registeredSourceSql AND $retiredWebsiteSql",listOf(next.module),::source)
            if(!NexusDownloadV11WebsitePolicy.mayRegisterAutomatically(next.url,retained))return@tx false
        }
        putSource(db,next,ownerRestore);true
    }
    fun removeWebsite(id:String,module:String):Boolean=tx{db->
        val old=source(db,id,module)?:return@tx false
        if(!NexusDownloadV11WebsitePolicy.registered(old))return@tx false
        if(!NexusDownloadV11WebsitePolicy.removed(old))putSource(db,NexusDownloadV11WebsitePolicy.retire(old))
        true
    }
    fun restoreContinuousWebsites()=tx{db->
        // Source rows also include potentially millions of search-only work
        // origins. Avoid materializing them on boot or each roster poll.
        db.execSQL("CREATE INDEX IF NOT EXISTS sources_registered_roster ON sources(module,title,id) WHERE $registeredSourceSql")
        for(old in query(db,"SELECT * FROM sources WHERE $registeredSourceSql",emptyList(),::source)){
            val next=NexusDownloadV11WebsitePolicy.continuous(old)
            if(next!=old)putSource(db,next)
        }
    }
    fun sources(module:String?=null,includeRemoved:Boolean=false):List<Source> = query(readableDatabase,
        "SELECT * FROM sources WHERE $registeredSourceSql"+(if(module==null)""else " AND module=?")+
            (if(includeRemoved)""else " AND NOT ($retiredWebsiteSql)")+" ORDER BY title,id",
        listOfNotNull(module),::source)
    internal data class RatedProvenance(val source:Source,val workIdentity:String,val title:String,val metadata:String)
    internal data class ReviewOriginal(val sha:String,val current:Boolean)
    internal fun reviewOriginals(account:String,after:String,limit:Int):List<ReviewOriginal>{
        require(account.isNotBlank()&&limit>0)
        return query(readableDatabase,NexusDownloadReviewRows.PAGE,listOf(account,after,limit.toString())){
            ReviewOriginal(it.s("sha"),it.b("current_valid"))
        }
    }
    /** A historical binding proves provenance even if a low-rated original
     * was subsequently removed. Disappearance itself supplies no rating. */
    internal fun ratedProvenance(sha:String,account:String):List<RatedProvenance>{
        require(sha.matches(Regex("[0-9a-f]{64}"))&&account.isNotBlank())
        val db=readableDatabase
        return query(db,"""SELECT DISTINCT s.*,w.identity AS work_identity,w.title AS work_title,w.metadata AS work_metadata
            FROM objects o JOIN bindings b ON b.object_id=o.id
            JOIN works w ON w.id=b.work_id JOIN sources s ON s.id=w.source_id AND s.module=w.module
            WHERE o.sha=? AND o.account=? AND o.verified_at>0 AND b.verified_at>0
            ORDER BY s.id,s.module,w.identity""",listOf(sha,account)){
            RatedProvenance(source(it),it.s("work_identity"),it.s("work_title"),it.s("work_metadata"))
        }
    }
    fun source(id:String,module:String):Source?=source(readableDatabase,id,module)
    /** One-time, query-local semantic recovery. Old generic public probes
     * could exhaust their card frontier before seeing profile attribution.
     * Reopen only those private SEARCH positions on a real ordinary search,
     * atomically with a retained migration marker. Qualified works, owned
     * objects, acquisition claims, registered history and other scopes stay
     * untouched. Do not fetch anything during database/application startup. */
    fun recoverCreatorProfileSearch(term:String)=tx{db->
        require(term.isNotBlank())
        val marker="creator-profile-search/1"
        if(query(db,"SELECT 1 AS present FROM migration_records WHERE origin=? AND record_id=?",listOf(marker,term)){it.n("present")}.isNotEmpty())
            return@tx
        val probes=query(db,"""SELECT p.source_id,p.module FROM positions p JOIN sources s
            ON s.id=p.source_id AND s.module=p.module
            WHERE p.scope='SEARCH' AND p.query=? AND instr(s.metadata,'"searchProbe":true')>0
                AND s.method IN ('adaptive','web','gallery','video','legacy-gallery') AND p.module<>'Torrents'""",
            listOf(term)){it.s("source_id") to it.s("module")}
        for((id,module) in probes)resetPosition(db,id,module,Scope.SEARCH,term)
        // If a former index never reached any generic source at all, its
        // old durable terminal result cannot exercise the new mechanism.
        // Reopen only this term's public-index frontiers, not registered
        // websites or any existing autonomous objective.
        if(probes.isEmpty()){
            val indexes=query(db,"""SELECT p.source_id,p.module FROM positions p JOIN sources s
                ON s.id=p.source_id AND s.module=p.module
                WHERE p.scope='SEARCH' AND p.query=? AND p.complete=1
                  AND (s.url='https://www.bing.com/' OR instr(s.metadata,'"searchAlias":true')>0)""",
                listOf(term)){it.s("source_id") to it.s("module")}
            for((id,module) in indexes)resetPosition(db,id,module,Scope.SEARCH,term)
        }
        db.insertOrThrow("migration_records",null,values("origin" to marker,"record_id" to term,"metadata" to "{}"))
        Unit
    }
    /** Private publisher probes preserve their own continuations; unlike
     * registered sources these rows never become automatic acquisition rules. */
    fun pendingSearchProbes(module:String?,term:String,limit:Int,dueOnly:Boolean=true):List<Source>{
        require(limit>0)
        val filter=if(module==null)"" else " AND p.module=?"
        val due=if(dueOnly)" AND p.updated<=?" else ""
        return query(readableDatabase,"""SELECT s.* FROM positions p JOIN sources s
            ON s.id=p.source_id AND s.module=p.module
            WHERE p.scope='SEARCH' AND p.query=? AND p.complete=0
            AND instr(s.metadata,'"searchProbe":true')>0"""+filter+due+
            " ORDER BY p.updated,p.source_id LIMIT ?",listOf(term)+listOfNotNull(module)+
                (if(dueOnly)listOf(System.currentTimeMillis().toString())else emptyList())+limit.toString(),::source)
    }
    /** Aliases have their own Bing positions under the original retained
     * search. A distinct spelling cannot overwrite another frontier. */
    fun searchAliasSources(module:String?,term:String,pendingOnly:Boolean=true,dueOnly:Boolean=true,
                           limit:Int=6,completeOnly:Boolean=false):List<Source>{
        require(limit>0&&! (pendingOnly&&completeOnly))
        val filters=mutableListOf("p.scope='SEARCH'","p.query=?","instr(s.metadata,'\"searchAlias\":true')>0")
        val args=mutableListOf(term)
        if(module!=null){filters.add("p.module=?");args.add(module)}
        if(pendingOnly)filters.add("p.complete=0")
        if(completeOnly)filters.add("p.complete=1")
        if(dueOnly){filters.add("p.updated<=?");args.add(System.currentTimeMillis().toString())}
        return query(readableDatabase,"SELECT s.* FROM positions p JOIN sources s ON s.id=p.source_id AND s.module=p.module WHERE "+
            filters.joinToString(" AND ")+" ORDER BY p.updated,p.source_id LIMIT ?",args+limit.toString(),::source)
    }

    /** SEARCH only: updated is the not-before timestamp of a deferred
     * frontier. Its exact cursor, generation and ledger remain unchanged. */
    fun deferSearch(source:Source,term:String,generation:Long,delayMs:Long)=tx{db->
        require(delayMs>0)
        db.update("positions",values("updated" to Math.addExact(System.currentTimeMillis(),delayMs)),
            "source_id=? AND module=? AND scope='SEARCH' AND query=? AND generation=? AND complete=0",
            arrayOf(source.id,source.module,term,generation.toString()))
    }
    fun retireLegacySearchCandidate(id:String)=tx{db->
        val old=query(db,"SELECT metadata FROM works WHERE id=?",listOf(id)){it.s("metadata")}.singleOrNull()?:return@tx
        val facts=json(old)
        if(facts.optBoolean("searchCandidate"))db.update("works",values("metadata" to facts.put("searchProbeRetired",true).toString()),
            "id=?",arrayOf(id))
        Unit
    }
    fun searchProbeUnseen(source:Source,term:String):Boolean=
        position(source.id,source.module,Scope.SEARCH,term).generation==0L

    /** Recover the former UI's unresolved rows incrementally. Never present
     * them as works; only an independent publisher probe can resolve one. */
    fun legacySearchProbes(module:String?,term:String,limit:Int):List<Work>{
        require(limit>0);val db=readableDatabase
        val filter=if(module==null)"" else " AND w.module=?"
        return query(db,"""SELECT w.* FROM search_results r JOIN works w ON w.id=r.work_id
            JOIN sources old ON old.id=w.source_id AND old.module=w.module
            WHERE r.query=? AND instr(w.metadata,'"searchCandidate":true')>0 AND instr(w.metadata,'"searchProbeRetired":true')=0
            AND NOT EXISTS(SELECT 1 FROM sources s JOIN positions p ON p.source_id=s.id AND p.module=s.module
                WHERE s.url=old.url AND s.module=w.module AND instr(s.metadata,'"searchProbe":true')>0
                AND p.scope='SEARCH' AND p.query=r.query)"""+filter+" ORDER BY w.rowid LIMIT ?",
            listOf(term)+listOfNotNull(module)+limit.toString()){work(db,it)}
    }
    private fun position(db:SQLiteDatabase,sourceId:String,module:String,scope:Scope,term:String?):Position{
        // One SELECT snapshot binds chunk rows to the same position; a
        // concurrent reset cannot mix an old pointer with a new cursor.
        val keys=listOf(sourceId,module,scope.name,term.orEmpty())
        var result:Position?=null
        var fragments:StringBuilder?=null
        var expectedChunk=0
        db.rawQuery("""SELECT p.cursor,p.cursor_chunked,p.complete,p.updated,p.generation,c.chunk,c.body
            FROM positions p LEFT JOIN position_cursor_chunks c ON p.cursor_chunked=1 AND c.source_id=p.source_id AND
                c.module=p.module AND c.scope=p.scope AND c.query=p.query WHERE p.source_id=? AND p.module=? AND p.scope=? AND p.query=?
            ORDER BY c.chunk""", keys.toTypedArray()).use{row->
            while(row.moveToNext()){
                if(result==null)result=Position(row.optional("cursor"),row.b("complete"),row.n("updated"),row.n("generation"))
                if(row.b("cursor_chunked")){
                    if(fragments==null)fragments=StringBuilder()
                    require(!row.isNull(row.getColumnIndexOrThrow("chunk"))&&row.n("chunk")==expectedChunk++.toLong()){"Catalogue cursor chunks are incomplete"}
                    fragments!!.append(row.s("body"))
                }
            }
        }
        val value=result?:return Position(null,false)
        return if(fragments!=null)value.copy(cursor=fragments.toString())else value
    }
    fun position(sourceId:String,module:String,scope:Scope,query:String?=null):Position=
        position(readableDatabase,sourceId,module,scope,query)
    /** Reopen exactly one discovery frontier, preserving catalogue, owned
     * membership, other scopes and all acquisition progress. */
    fun resetPosition(sourceId:String,module:String,scope:Scope,query:String?=null):Position=tx{db->
        resetPosition(db,sourceId,module,scope,query)
    }
    private fun resetPosition(db:SQLiteDatabase,sourceId:String,module:String,scope:Scope,query:String?):Position{
        val old=position(db,sourceId,module,scope,query)
        if(scope==Scope.HISTORY)invalidateStorageDecision(db,sourceId,module)
        val next=Position(null,false,System.currentTimeMillis(),Math.addExact(old.generation,1))
        writePosition(db,sourceId,module,scope,query,next,old.cursor)
        return next
    }
    private fun cursorEpochs(cursor:String?):Set<String>{
        val row=cursor?.let{runCatching{JSONObject(it)}.getOrNull()}?:return emptySet()
        val own=row.optString("ledgerEpoch").takeIf{it.matches(Regex("[0-9a-f]{64}"))}
        val sections=row.optJSONObject("sections")
        return setOfNotNull(own)+(sections?.keys()?.asSequence()?.flatMap{
            val child=sections.optJSONObject(it)
            if(child?.optBoolean("complete")==true)emptySequence()else cursorEpochs(child?.optString("cursor")).asSequence()
        }?.toSet()?:emptySet())
    }
    private fun writePosition(db:SQLiteDatabase,sourceId:String,module:String,scope:Scope,query:String?,next:Position,previous:String?=null){
        val keys=arrayOf(sourceId,module,scope.name,query.orEmpty())
        val where="source_id=? AND module=? AND scope=? AND query=?"
        // Some exact related-work positions have a second durable marker.
        // Never retire an epoch while another position still references it.
        val before=cursorEpochs(previous);val after=cursorEpochs(next.cursor)
        for(epoch in after-before)db.insertWithOnConflict("catalogue_cursor_refs",null,values("epoch" to epoch,
            "source_id" to sourceId,"module" to module,"scope" to scope.name,"query" to query.orEmpty()),SQLiteDatabase.CONFLICT_IGNORE)
        for(epoch in before-after){
            db.delete("catalogue_cursor_refs","epoch=? AND "+where,arrayOf(epoch)+keys)
            db.execSQL("DELETE FROM catalogue_cursor_rows WHERE epoch=? AND NOT EXISTS(SELECT 1 FROM catalogue_cursor_refs WHERE epoch=?)",arrayOf(epoch,epoch))
        }
        if(previous==next.cursor&&this.query(db,"SELECT 1 AS exists_row FROM positions WHERE "+where,keys.toList()){it.n("exists_row")}.isNotEmpty()){
            // A lease re-materialization or pause may only change generation
            // and flags; never rewrite every old cursor chunk for that.
            db.update("positions",values("complete" to next.complete,"updated" to next.updated,"generation" to next.generation),where,keys)
            return
        }
        db.delete("position_cursor_chunks",where,keys)
        val cursor=next.cursor
        var encoded=cursor
        var chunked=false
        if(cursor!=null&&cursor.length>32768){
            var start=0;var index=0
            while(start<cursor.length){
                var end=minOf(cursor.length,start+32768)
                if(end<cursor.length&&Character.isHighSurrogate(cursor[end-1]))end--
                db.insertOrThrow("position_cursor_chunks",null,values("source_id" to sourceId,"module" to module,"scope" to scope.name,
                    "query" to query.orEmpty(),"chunk" to index++,"body" to cursor.substring(start,end)))
                start=end
            }
            encoded=null;chunked=true
        }
        db.insertWithOnConflict("positions",null,values("source_id" to sourceId,"module" to module,"scope" to scope.name,
            "query" to query.orEmpty(),"cursor" to encoded,"cursor_chunked" to chunked,"complete" to next.complete,"updated" to next.updated,
            "generation" to next.generation),SQLiteDatabase.CONFLICT_REPLACE)
    }
    internal fun catalogueRow(epoch:String,kind:String,key:String):NexusDownloadV11Contract.LedgerRow?=query(readableDatabase,
        "SELECT kind,key,value,sequence,available_at FROM catalogue_cursor_rows WHERE epoch=? AND kind=? AND key=?",listOf(epoch,kind,key)){
            NexusDownloadV11Contract.LedgerRow(it.s("kind"),it.s("key"),it.s("value"),it.n("sequence"),it.n("available_at"))
        }.singleOrNull()
    internal fun catalogueRows(epoch:String,kind:String,limit:Int):List<NexusDownloadV11Contract.LedgerRow> = query(readableDatabase,
        "SELECT kind,key,value,sequence,available_at FROM catalogue_cursor_rows WHERE epoch=? AND kind=? AND available_at<=? ORDER BY available_at,sequence,key LIMIT ?",
        listOf(epoch,kind,System.currentTimeMillis().toString(),limit.toString())){NexusDownloadV11Contract.LedgerRow(it.s("kind"),it.s("key"),it.s("value"),it.n("sequence"),it.n("available_at"))}
    private fun applyLedger(db:SQLiteDatabase,page:Page){
        val retained=cursorEpochs(page.nextCursor)
        for(change in page.ledger){
            require(change.epoch.matches(Regex("[0-9a-f]{64}")))
            if(change.epoch !in retained)continue
            for(row in change.removed)db.delete("catalogue_cursor_rows","epoch=? AND kind=? AND key=?",arrayOf(change.epoch,row.kind,row.key))
            for(row in change.rows)db.insertWithOnConflict("catalogue_cursor_rows",null,values("epoch" to change.epoch,"kind" to row.kind,
                "key" to row.key,"value" to row.value,"sequence" to row.sequence,"available_at" to row.availableAt),SQLiteDatabase.CONFLICT_REPLACE)
        }
    }
    /** Snapshot the exact queued registration and position atomically. Even
     * a never-started position is materialized here so a subsequent edit
     * fences its issued generation (including disable/enable cycles). */
    fun beginRegisteredPosition(captured:Source,scope:Scope,query:String?,refreshComplete:Boolean):Position?=tx{db->
        if(!NexusDownloadV11SourceFrontier.current(captured,source(db,captured.id,captured.module)))return@tx null
        val prior=position(db,captured.id,captured.module,scope,query)
        if(prior.complete){
            if(!refreshComplete)return@tx null
            resetPosition(db,captured.id,captured.module,scope,query)
        }else{
            writePosition(db,captured.id,captured.module,scope,query,prior,prior.cursor)
            prior
        }
    }
    fun currentSource(captured:Source):Boolean=
        NexusDownloadV11SourceFrontier.current(captured,source(captured.id,captured.module))
    /** A page may contain a large history. Commit small catalogue batches
     * independently, and advance the cursor only once the final batch is
     * durable. A stopped/restarted page is idempotent and never skips data.
     * Each accepted page advances generation, not merely explicit reset. */
    fun recordPage(source:Source,scope:Scope,query:String?,page:Page,expectedGeneration:Long?=null,
                   objective:Objective?=null,objectiveWorkIds:Set<String> = emptySet(),
                   qualifiedSearchWorkIds:Set<String> = emptySet()){
        require(qualifiedSearchWorkIds.isEmpty()||scope==Scope.SEARCH&&!query.isNullOrBlank())
        require(qualifiedSearchWorkIds.all{id->page.works.any{it.id==id}})
        require(objectiveWorkIds.isEmpty()||objective!=null&&NexusDownloadV11SubjectPolicy.maintainsSelectedBook(objective))
        require(objective==null||scope==Scope.OBJECTIVE&&objective.module==source.module)
        require(objectiveWorkIds.all{id->page.works.any{it.id==id}})
        val generation=expectedGeneration?:position(source.id,source.module,scope,query).generation
        fun current(db:SQLiteDatabase){
            require(position(db,source.id,source.module,scope,query).generation==generation){
                "Discovery frontier changed; reopen the source position"
            }
            val stored=this.source(db,source.id,source.module)
            if(stored!=null&&NexusDownloadV11SourceFrontier.registered(stored)){
                // Legacy catalogue import is non-acquiring evidence and may
                // run for a paused entry, but still needs the exact roster.
                val migration=scope==Scope.SEARCH&&query.orEmpty().startsWith("legacy-catalogue:")
                require(NexusDownloadV11SourceFrontier.sameDiscovery(source,stored)&&
                    (migration||stored.enabled&&source.enabled)){
                    "Discovery source configuration changed; reopen the source position"
                }
            }
            if(objective!=null)requireCurrentObjective(db,objective)
        }
        tx{db->
            current(db)
            // Discovery may finish after the owner paused, edited or registered
            // the website. Never overwrite newer persistent entry choices.
            if(this.query(db,"SELECT id FROM sources WHERE id=? AND module=?",listOf(source.id,source.module)){it.s("id")}.isEmpty())
                putSource(db,source)
        }
        val flags=json(source.metadata)
        val monitoring=objective?.action==NexusDownloadV11SubjectPolicy.MONITOR
        val monitoredReceiving=source.module !in setOf("Artworks","Cosplays","Games","Torrents")&&
            (source.module in NexusDownloadV11Contract.modules||customModules().any{it.name==source.module&&it.policy in setOf("preference","storage-aware")})
        val automatic=(objective==null||monitoring&&monitoredReceiving)&&scope!=Scope.SEARCH&&
            (!flags.optBoolean("transient")||scope==Scope.OBJECTIVE&&flags.optBoolean("autonomous"))
        for(batch in page.works.chunked(32))tx{db->
            current(db)
            batch.forEach{
                require(it.sourceId==source.id)
                val observed=NexusDownloadObservedCatalogue.annotate(it)
                putWork(db,if(objective!=null)observed.copy(required=false) else observed,automatic)
                // Persist the provider's actual search membership alongside
                // the admitted work. A result may not contain the queried
                // term literally (translated titles, tags or recognized
                // aliases). Do not reconstruct query membership from text.
                if(scope==Scope.SEARCH&&!query.isNullOrBlank()&&!query.startsWith("legacy-catalogue:")){
                    val qualified=it.id in qualifiedSearchWorkIds
                    db.insertWithOnConflict("search_results",null,values("source_id" to source.id,
                        "module" to it.module,"query" to query.trim(),"work_id" to it.id,
                        "observed_at" to System.currentTimeMillis(),"qualified" to qualified),
                        if(qualified)SQLiteDatabase.CONFLICT_REPLACE else SQLiteDatabase.CONFLICT_IGNORE)
                }
                if(objective!=null&&it.id in objectiveWorkIds)linkObjective(db,it.id,objective)
            }
        }
        tx{db->
            current(db)
            val previous=position(db,source.id,source.module,scope,query).cursor
            applyLedger(db,page)
            writePosition(db,source.id,source.module,scope,query,
                Position(page.nextCursor,page.complete,System.currentTimeMillis(),Math.addExact(generation,1)),previous)
        }
    }

    private fun refreshStaging(db:SQLiteDatabase,workId:String){
        db.execSQL("""UPDATE works SET staged_bytes=COALESCE((SELECT SUM(s.bytes) FROM stages s JOIN members m
            ON m.work_id=s.work_id AND m.id=s.member_id AND m.version=s.version
            WHERE s.work_id=works.id AND m.active=1),0) WHERE id=?""",arrayOf(workId))
    }
    private fun indexPreference(db:SQLiteDatabase,w:Work){
        val terms=linkedSetOf<Pair<String,String>>()
        var indexed=true
        fun add(module:String,raw:String){
            val arr=json(raw).optJSONArray("preferenceDependencies")
            if(arr==null){indexed=false;return}
            for(i in 0 until arr.length())arr.optString(i).takeIf{it.isNotBlank()}?.let{
                terms.add(module.lowercase(java.util.Locale.ROOT) to it)
            }
        }
        if(w.kind=="torrent"||w.module=="Torrents")w.members.forEach{m->m.destinationModule?.let{add(it,m.metadata)}}
        else add(w.module,w.metadata)
        db.delete("preference_dependencies","work_id=?",arrayOf(w.id))
        for((domain,term)in terms)db.insertWithOnConflict("preference_dependencies",null,
            values("domain" to domain,"term" to term,"work_id" to w.id),SQLiteDatabase.CONFLICT_IGNORE)
        if(indexed)db.insertWithOnConflict("preference_indexed",null,values("work_id" to w.id),SQLiteDatabase.CONFLICT_IGNORE)
        else db.delete("preference_indexed","work_id=?",arrayOf(w.id))
    }
    fun putWork(work:Work)=tx{putWork(it,work,true)}
    private fun putWork(db:SQLiteDatabase,w:Work,autoAllowed:Boolean){
        require(w.id.isNotBlank()&&w.sourceId.isNotBlank()&&w.identity.isNotBlank()&&w.edition.isNotBlank())
        require(w.members.map{it.id}.distinct().size==w.members.size)
        val old=query(db,"SELECT * FROM works WHERE id=?",listOf(w.id)){c->work(db,c)}.singleOrNull()
        require(old==null||old.sourceId==w.sourceId&&old.module==w.module&&old.identity==w.identity&&old.edition==w.edition){
            "A discovery attempted to replace another exact work identity"
        }
        val prior=old?.members.orEmpty().associateBy{it.id}
        // A partial page only adds known members. Only completed source
        // coverage may declare an exact current membership set.
        val next=(if(w.completeInventory)w.members else (prior+w.members.associateBy{it.id}).values.toList())
            .map{withTorrentDestination(db,w,it)}
        // Do not downgrade previously proved total coverage just because
        // a search or feed returned a subset of the same exact members.
        val inventoryComplete=w.completeInventory||old?.completeInventory==true&&
            next.size==prior.size&&next.all{m->prior[m.id]?.let{memberVersion(it)==memberVersion(m)}==true}
        val revision=digest(w.identity,w.edition,inventoryComplete,
            JSONArray(next.map{memberVersion(it)}))
        val now=System.currentTimeMillis()
        val previousRevision=query(db,"SELECT revision FROM works WHERE id=?",listOf(w.id)){it.s("revision")}.singleOrNull()
        val previousAutomatic=query(db,"SELECT auto_allowed FROM works WHERE id=?",listOf(w.id)){it.b("auto_allowed")}.singleOrNull()==true
        // One-off lookup cannot revoke observed following or an existing
        // maintained objective. A later autonomous pass may update those facts.
        val followed=if(autoAllowed)w.followed else w.followed||old?.followed==true
        val required=if(autoAllowed)w.required else w.required||old?.required==true
        // A later search/history visit to the same exact Artwork edition
        // does not erase the fact that its source observed it in a real
        // platform recommendation or Following feed. These are provenance
        // facts only, never preference evidence or external like markers.
        val effectiveMetadata=if(w.module=="Artworks"){
            val incoming=json(w.metadata);val priorMetadata=old?.let{json(it.metadata)}?:JSONObject()
            val provider=incoming.optString("site").ifBlank{priorMetadata.optString("site")}
            if(provider in setOf("Pixiv","X")){
                fun recommended(meta:JSONObject)=meta.optBoolean("observedPlatformRecommendation")||
                    meta.optBoolean("platformRecommendation")||meta.optString("scope")=="recommendation"
                fun followingFeed(meta:JSONObject)=meta.optBoolean("observedFollowingFeed")||meta.optString("scope")=="following"
                incoming.put("observedPlatformRecommendation",recommended(incoming)||recommended(priorMetadata))
                    .put("observedFollowingFeed",followingFeed(incoming)||followingFeed(priorMetadata)).toString()
            }else w.metadata
        }else w.metadata
        val metadata=if(old?.let{json(it.metadata).optBoolean("preferenceExploration")}==true)
            json(effectiveMetadata).put("preferenceExploration",true).toString() else effectiveMetadata
        val effective=w.copy(explicit=false,score=w.score?:old?.score,followed=followed,required=required,metadata=metadata)
        val automatic=autoAllowed||previousAutomatic||
            effective.module=="Games"&&allowGameUpdateSource(db,effective.copy(members=next,completeInventory=inventoryComplete))
        val row=values("auto_allowed" to automatic,"id" to w.id,"source_id" to w.sourceId,"module" to w.module,"title" to w.title,
            "identity" to w.identity,"edition" to w.edition,"inventory" to inventoryComplete,
            "metadata" to metadata,"kind" to w.kind,"score" to (w.score?:old?.score),"explicit" to (w.explicit||old?.explicit==true),
            "followed" to followed,"required" to required,"revision" to revision)
        if(old==null){
            row.put("changed",now);db.insertOrThrow("works",null,row)
        }else{
            if(previousRevision!=revision)row.put("changed",now)
            db.update("works",row,"id=?",arrayOf(w.id))
        }
        if(w.completeInventory)db.update("members",values("active" to false),"work_id=?",arrayOf(w.id))
        val policyGenerations=hashMapOf<String,Long>()
        next.forEachIndexed{ordinal,m->
            require(m.id.isNotBlank()&&(m.bytes==null||m.bytes>=0))
            require(m.sha256==null||sha(m.sha256)!=null)
            val mv=values("url" to m.url,"name" to m.name,"mime" to m.mime,"bytes" to m.bytes,"sha" to sha(m.sha256),
                "method" to m.method,"metadata" to m.metadata,"relative_path" to m.relativePath,"destination" to m.destinationModule,
                "ordinal" to ordinal,"version" to memberVersion(m),"active" to true,"eligible_auto" to (automatic&&eligible(db,effective,m,false)),
                "custom_policy_generation" to policyGenerations.getOrPut(m.destinationModule?:w.module){policyGeneration(db,m.destinationModule?:w.module)})
            if(db.update("members",mv,"work_id=? AND id=?",arrayOf(w.id,m.id))==0){
                mv.put("work_id",w.id);mv.put("id",m.id);db.insertOrThrow("members",null,mv)
            }
            if(w.module=="Torrents"&&m.method.startsWith("torrent",true)){
                val witness=torrentMemberWitness(w,m)
                // Refresh the physical member-version fence while retaining
                // the older immutable choice record and its destination.
                db.update("torrent_member_choices",values("version" to memberVersion(m)),
                    "work_id=? AND member_id=? AND witness=?",arrayOf(w.id,m.id,witness))
            }
        }
        val descriptorChanged=old==null||old.metadata!=metadata||old.members.map{it.id to it.metadata}!=next.map{it.id to it.metadata}
        if(descriptorChanged||
            query(db,"SELECT work_id FROM preference_indexed WHERE work_id=?",listOf(w.id)){it.s("work_id")}.isEmpty())
            indexPreference(db,effective.copy(members=next,completeInventory=inventoryComplete))
        if(old!=null&&(descriptorChanged||old.followed!=followed||old.required!=required||previousAutomatic!=automatic))
            fenceObjectiveClaims(db,w.id)
        // A claim's revision is immutable while retrieving; changed discovery
        // cannot commit over a new source revision. Same-version writes remain.
        if(previousRevision!=revision){
            invalidateStorageDecision(db,w.sourceId,w.module)
            if(previousRevision!=null){db.delete("claims","work_id=?",arrayOf(w.id));refreshStaging(db,w.id)}
        }
    }
    fun works(module:String?=null,sourceId:String?=null,query:String?=null,limit:Int=100,offset:Int=0):List<Work> {
        require(limit>0&&offset>=0)
        val where=ArrayList<String>();val args=ArrayList<String>()
        if(module!=null){where.add("w.module=?");args.add(module)}
        if(sourceId!=null){where.add("w.source_id=?");args.add(sourceId)}
        val hasQuery=!query.isNullOrBlank()
        if(hasQuery){
            // Treat syntax and punctuation as user text, never raw MATCH
            // operators; prefix search on each actual Unicode token.
            val tokens=Regex("[\\p{L}\\p{N}\\p{M}]+").findAll(query.orEmpty()).map{it.value}.toList()
            if(tokens.isEmpty())return emptyList()
            where.add("(w.rowid IN (SELECT docid FROM works_media_search WHERE works_media_search MATCH ?) OR w.rowid IN (SELECT docid FROM works_media_alias_search WHERE works_media_alias_search MATCH ?))")
            val match=tokens.joinToString(" "){ "\"${it}*\"" }
            args.add(match);args.add(match)
        }
        val db=readableDatabase
        return this.query(db,"SELECT w.* FROM works w"+
            (if(where.isEmpty())"" else " WHERE "+where.joinToString(" AND "))+
            " ORDER BY w.changed DESC,w.id LIMIT ? OFFSET ?",args+listOf(limit.toString(),offset.toString())){work(db,it)}
    }
    /** A lightweight, stable catalogue frontier. The window owns only
     * display metadata; exact members are reopened by work(id) on selection.
     * Moving a live source's most recent observations cannot shift every
     * older offset or force the UI to decode its whole member collection. */
    data class CatalogueCursor(val sequence:Long,val id:String,val relevance:Long=0)
    data class CatalogueSlice(val rows:List<Work>,val next:CatalogueCursor?)
    private fun summary(c:Cursor)=Work(c.s("id"),c.s("source_id"),c.s("module"),c.s("title"),c.s("identity"),
        c.s("edition"),emptyList(),c.b("inventory"),c.s("metadata"),c.s("kind"),c.number("score")?.toInt(),
        c.b("explicit"),c.b("followed"),c.b("required"))
    private fun catalogueWhere(module:String?,sourceId:String?,query:String?,observedMatches:Boolean):Pair<List<String>,List<String>>{
        val where=ArrayList<String>();val args=ArrayList<String>()
        where.add("instr(w.metadata,'\"searchCandidate\":true')=0")
        where.add("w.kind NOT IN ('paid-only','access-conflict')")
        if(module!=null){where.add("w.module=?");args.add(module)}
        if(sourceId!=null){where.add("w.source_id=?");args.add(sourceId)}
        if(!query.isNullOrBlank()){
            val tokens=Regex("[\\p{L}\\p{N}\\p{M}]+").findAll(query).map{it.value}.toList()
            val choices=mutableListOf<String>()
            val mediaMatch=if(observedMatches){
                if(NexusDownloadV11WatchPolicy.isResultKey(query))null
                else NexusDownloadSearchRelevance.observedCatalogueFts(query)
            }else tokens.takeIf{it.isNotEmpty()}?.joinToString(" "){ "\"${it}*\"" }
            if(mediaMatch!=null){
                choices.add("w.rowid IN (SELECT docid FROM works_media_search WHERE works_media_search MATCH ?)")
                args.add(mediaMatch)
                choices.add("w.rowid IN (SELECT docid FROM works_media_alias_search WHERE works_media_alias_search MATCH ?)")
                args.add(mediaMatch)
            }
            if(observedMatches){
                choices.add("EXISTS(SELECT 1 FROM search_results sr WHERE sr.work_id=w.id AND sr.qualified=1 AND sr.query=? AND sr.module=w.module AND sr.source_id=w.source_id)")
                args.add(query.trim())
                // Descriptor identities are directly selectable even before
                // the torrent inventory has been resolved. All other
                // public media must possess an actual original roster.
                where.add("(w.inventory=1 AND EXISTS(SELECT 1 FROM members m WHERE m.work_id=w.id AND m.active=1) OR w.module='Torrents' AND w.kind='torrent')")
                where.add("w.kind NOT IN ('preview','trailer','excerpt','paid-only','access-conflict')")
            }
            where.add(if(choices.isEmpty())"0" else choices.joinToString(" OR ","(",")"))
        }
        return where to args
    }
    /** Relevance comes from qualified work evidence. Exact title / identity
     * corresponds more strongly than incidental description or membership;
     * the stable row frontier only breaks ties. */
    private fun catalogueRank(term:String?,observed:Boolean):Pair<String,List<String>>{
        if(term.isNullOrBlank()||!observed||NexusDownloadV11WatchPolicy.isResultKey(term))return "0" to emptyList()
        val q=NexusDownloadSearchRelevance.normalize(term.trim())
        return """(CASE WHEN lower(w.title)=? THEN 120 WHEN instr(lower(w.title),?)>0 THEN 100
            WHEN EXISTS(SELECT 1 FROM search_results sr WHERE sr.work_id=w.id AND sr.qualified=1 AND sr.query=? AND sr.module=w.module AND sr.source_id=w.source_id) THEN 80
            WHEN instr(lower(COALESCE((SELECT descriptors FROM works_media_search WHERE docid=w.rowid),'')),?)>0
              OR instr(lower(COALESCE((SELECT descriptors FROM works_media_alias_search WHERE docid=w.rowid),'')),?)>0 THEN 60 ELSE 20 END
            + CASE WHEN w.module='Games' AND lower(COALESCE(json_extract(CASE WHEN json_valid(w.metadata) THEN w.metadata ELSE '{}' END,'$.language'),'')) IN ('en','eng','english','en-us','en-gb') THEN 5 ELSE 0 END + $currentCutPreferenceRank)""" to listOf(q,q,term.trim(),q,q,currentBrowser())
    }
    fun catalogueSlice(module:String?,sourceId:String?,query:String?,observedMatches:Boolean,
                       after:CatalogueCursor?,limit:Int=80):CatalogueSlice{
        require(limit>0)
        val (where,args)=catalogueWhere(module,sourceId,query,observedMatches)
        val (rank,rankArgs)=catalogueRank(query,observedMatches)
        val db=readableDatabase
        val filters=mutableListOf<String>()
        val cursorArgs=after?.let{
            filters.add("(catalogue_relevance<? OR catalogue_relevance=? AND catalogue_sequence<?)")
            listOf(it.relevance.toString(),it.relevance.toString(),it.sequence.toString())
        }.orEmpty()
        val deduplicate=observedMatches&&!query.isNullOrBlank()
        if(deduplicate)filters.add("equivalent_rank=1")
        val matched="SELECT w.*,w.rowid AS catalogue_sequence,$rank AS catalogue_relevance FROM works w"+
            (if(where.isEmpty())"" else " WHERE "+where.joinToString(" AND "))
        // Only already-established exact identity and edition may collapse.
        // Never translate title similarity into physical duplicate authority.
        val projected=if(deduplicate)"SELECT matched.*,ROW_NUMBER() OVER (PARTITION BY module,COALESCE(NULLIF(CASE WHEN json_valid(metadata) THEN json_extract(metadata,'$.searchPublisherWorkKey') ELSE '' END,''),identity),edition ORDER BY catalogue_relevance DESC,catalogue_sequence DESC) AS equivalent_rank FROM ($matched) matched"
            else matched
        val rows=this.query(db,"SELECT * FROM ($projected)"+(if(filters.isEmpty())"" else " WHERE "+filters.joinToString(" AND "))+
            " ORDER BY catalogue_relevance DESC,catalogue_sequence DESC LIMIT ?",rankArgs+args+cursorArgs+Math.addExact(limit,1).toString()){
            summary(it) to CatalogueCursor(it.n("catalogue_sequence"),it.s("id"),it.n("catalogue_relevance"))
        }
        return CatalogueSlice(rows.take(limit).map{it.first},
            if(rows.size>limit)rows[limit-1].second else null)
    }
    fun searchWorks(module:String?,sourceId:String?,query:String,limit:Int=100,offset:Int=0):List<Work>{
        require(query.isNotBlank()&&limit>0&&offset>=0)
        val (where,args)=catalogueWhere(module,sourceId,query,true)
        val (rank,rankArgs)=catalogueRank(query,true)
        val db=readableDatabase
        val matched="SELECT w.*,w.rowid AS catalogue_sequence,$rank AS relevance FROM works w WHERE "+where.joinToString(" AND ")
        return this.query(db,"SELECT * FROM (SELECT matched.*,ROW_NUMBER() OVER (PARTITION BY module,COALESCE(NULLIF(CASE WHEN json_valid(metadata) THEN json_extract(metadata,'$.searchPublisherWorkKey') ELSE '' END,''),identity),edition ORDER BY relevance DESC,catalogue_sequence DESC) AS equivalent_rank FROM ($matched) matched) WHERE equivalent_rank=1"+
            " ORDER BY relevance DESC,catalogue_sequence DESC LIMIT ? OFFSET ?",rankArgs+args+listOf(limit.toString(),offset.toString())){work(db,it)}
    }
    data class SearchCoverage(val sourceId:String,val module:String,val observedWorks:Int,val complete:Boolean,val updated:Long)
    fun searchCoverage(module:String?,sourceId:String?,query:String):List<SearchCoverage>{
        require(query.isNotBlank())
        val where=mutableListOf("p.scope='SEARCH'","p.query=?")
        val args=mutableListOf(query.trim())
        if(module!=null){where.add("p.module=?");args.add(module)}
        if(sourceId!=null){where.add("p.source_id=?");args.add(sourceId)}
        return this.query(readableDatabase,"""SELECT p.source_id,p.module,p.complete,p.updated,
            (SELECT COUNT(*) FROM search_results r JOIN works w ON w.id=r.work_id
                WHERE r.module=p.module AND r.source_id=p.source_id AND r.query=p.query AND r.qualified=1 AND
                instr(w.metadata,'"searchCandidate":true')=0 AND (w.inventory=1 OR w.module='Torrents' AND w.kind='torrent')) AS observed
            FROM positions p WHERE """+where.joinToString(" AND ")+" ORDER BY p.module,p.source_id",args){
            SearchCoverage(it.s("source_id"),it.s("module"),it.n("observed").coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),it.b("complete"),it.n("updated"))
        }
    }

    fun hasIdentity(identity:String,edition:String,module:String):Boolean=query(readableDatabase,
        "SELECT id FROM works WHERE identity=? AND edition=? AND module=? LIMIT 1",listOf(identity,edition,module)){it.s("id")}.isNotEmpty()
    fun identityWorks(identity:String,edition:String,module:String):List<Work>{
        val db=readableDatabase
        return query(db,"SELECT * FROM works WHERE identity=? AND edition=? AND module=? ORDER BY changed DESC,id",
            listOf(identity,edition,module)){work(db,it)}
    }
    /** Metadata-only pending magnet/descriptor rows, never a byte claim. */
    fun pendingDescriptors(limit:Int):List<Work>{
        require(limit>0);val db=readableDatabase
        return query(db,"SELECT * FROM works WHERE module='Torrents' AND kind='torrent' AND inventory=0 AND removed=0 AND retry_at<=? AND instr(metadata,'\"resolvedTo\"')=0 ORDER BY retry_at,changed,id LIMIT ?",
            listOf(System.currentTimeMillis().toString(),limit.toString())){work(db,it)}.filter{json(it.metadata).optString("resolvedTo").isBlank()}
    }
    /** Descriptor discovery is metadata-only and does not require a
     * permanent destination account. Preserve its own retry frontier. */
    fun nextDescriptorRetryAt():Long?=query(readableDatabase,
        """SELECT MIN(retry_at) AS due FROM works WHERE module='Torrents' AND kind='torrent' AND inventory=0
            AND removed=0 AND retry_at>? AND instr(metadata,'"resolvedTo"')=0""",
        listOf(System.currentTimeMillis().toString())){it.number("due")}.singleOrNull()
    private data class OriginalExtent(val sha:String?,val bytes:Long?,val verified:Boolean)
    private fun originalExtents(db:SQLiteDatabase,w:Work):Map<String,OriginalExtent>{
        val actual=query(db,"""SELECT a.member_id,a.version,a.sha,a.bytes FROM observed_originals a JOIN members m
            ON m.work_id=a.work_id AND m.id=a.member_id AND m.version=a.version WHERE a.work_id=? AND m.active=1""",listOf(w.id)){
            it.s("member_id") to Triple(it.s("version"),it.s("sha"),it.n("bytes"))
        }.toMap()
        return w.members.associate{m->
            val known=actual[m.id]?.takeIf{it.first==memberVersion(m)}
            val declared=sha(m.sha256)
            val compatible=known==null||(declared==null||declared==known.second)&&(m.bytes==null||m.bytes==known.third)
            m.id to if(!compatible)OriginalExtent(null,null,false)else
                OriginalExtent(known?.second?:declared,known?.third?:m.bytes?.takeIf{it>0},known!=null)
        }
    }
    private fun completeWork(w:Work):Boolean=w.completeInventory&&w.members.isNotEmpty()&&
        w.kind.lowercase() !in setOf("preview","trailer","sample","thumbnail","excerpt","clip","unknown","descriptor-pending")
    /** Only adapter-established global identities, not arbitrary title or
     * source-local identifiers, support cross-website equivalence. */
    private fun canonicalWork(w:Work):String?{
        val id=w.identity
        return when{
            id.matches(Regex("pixiv:artwork:[1-9][0-9]*"))&&json(w.metadata).optString("site").equals("Pixiv",true)->id
            id.matches(Regex("x:post:[1-9][0-9]*"))&&w.members.all{it.id.startsWith("x:")}->id
            id.matches(Regex("torrent-v1:[0-9a-f]{40}:[0-9a-f]{64}"))&&json(w.metadata).optString("infoDigest")==id.substringAfterLast(':')->id
            id.matches(Regex("torrent-v2:[0-9a-f]{64}:[0-9a-f]{64}"))&&id.split(':')[1]==id.substringAfterLast(':')&&
                json(w.metadata).optString("infoDigest")==id.substringAfterLast(':')&&json(w.metadata).optString("infohash")==id.substringAfterLast(':')->id
            id.matches(Regex("bepis:[A-Za-z0-9_-]+"))&&json(w.metadata).optString("format")=="koikatsu-card"->id
            id.startsWith("sha256:")&&sha(id.substringAfter(':'))!=null&&w.members.size==1&&
                sha(w.members.single().sha256)==id.substringAfter(':')->id
            else->null
        }
    }
    private data class WorkProof(val canonical:String?,val canonicalEdition:String?,val roster:String?,
                                 val hashes:List<String>,val verifiedHashes:Boolean)
    private fun proof(db:SQLiteDatabase,w:Work):WorkProof{
        if(!completeWork(w))return WorkProof(null,null,null,emptyList(),false)
        val canonical=canonicalWork(w)
        val originals=originalExtents(db,w)
        val members=w.members.map{m->originals.getValue(m.id)}
        val hashes=members.mapNotNull{it.sha}
        // Never hash a partial roster. For independent flat works ordering
        // does not change content membership; for books/packages/artwork
        // preserve sequence and relative layout where it is meaningful.
        val entries=if(hashes.size==w.members.size){
            when(w.module){
                "Cosplays","Porn","Hentai","Audio"->hashes.distinct().sorted()
                "Books","Games","3D Assets"->w.members.map{m->m.relativePath+"\u0000"+originals.getValue(m.id).sha}
                else->hashes
            }
        }else emptyList()
        val roster=if(entries.isNotEmpty())digest(w.module,JSONArray(entries))else null
        return WorkProof(canonical,canonical?.let{digest(it,w.edition)},roster,hashes,
            roster!=null&&members.all{it.verified})
    }
    /** Derived person browsing shares the retained catalogue and existing
     * immutable identity/equivalence evidence. No acquisition authority. */
    internal fun peopleDatabase():SQLiteDatabase=writableDatabase
    internal fun peopleWorkProof(work:Work):Pair<Boolean,String>{
        val retained=proof(readableDatabase,work)
        val cohort=when{
            retained.verifiedHashes&&retained.roster!=null->"roster:"+retained.roster
            retained.canonicalEdition!=null->"canonical:"+retained.canonicalEdition
            else->"work:"+work.id
        }
        return completeWork(work) to cohort
    }

    /** Exact canonical edition or full original digest roster. A source
     * identity collision under different websites, title similarity and
     * matching preview do not suppress a new site's actual coverage. */
    fun hasVerifiedEquivalent(work:Work,excludeSourceId:String?=null):Boolean{
        if(!completeWork(work))return false
        val db=readableDatabase
        val wanted=proof(db,work)
        val same=query(db,"SELECT * FROM works WHERE identity=? AND edition=? AND module=? AND inventory=1",
            listOf(work.identity,work.edition,work.module)){this.work(db,it)}
        if(same.any{candidate->candidate.sourceId!=excludeSourceId&&completeWork(candidate)&&
                (candidate.sourceId==work.sourceId||wanted.canonicalEdition!=null&&proof(db,candidate).canonicalEdition==wanted.canonicalEdition)})return true
        val roster=wanted.roster?:return false
        val first=wanted.hashes.first()
        // Indexed first exact member narrows candidates; the complete
        // ordered/hash roster is still compared, never merely one member.
        val args=listOf(first,work.module,first,work.module)
        val candidates=query(db,"""SELECT DISTINCT w.id FROM members m JOIN works w ON w.id=m.work_id
            WHERE m.sha=? AND m.active=1 AND w.module=? AND w.inventory=1
            UNION SELECT DISTINCT w.id FROM observed_originals a JOIN members m
                ON m.work_id=a.work_id AND m.id=a.member_id AND m.version=a.version JOIN works w ON w.id=m.work_id
                WHERE a.sha=? AND m.active=1 AND w.module=? AND w.inventory=1""",args){it.s("id")}
        return candidates.any{id->this.work(id)?.let{candidate->
            candidate.sourceId!=excludeSourceId&&proof(db,candidate).roster==roster&&
            compatibleExtents(db,work,candidate)
        }==true}
    }
    /** A missing equivalence proof is not proof of novelty. A new complete
     * canonical identity/hash roster may justify further source qualification;
     * a title-only or incomplete listing remains unresolved. */
    fun coverageContribution(work:Work,excludeSourceId:String?=null):CoverageContribution{
        if(hasVerifiedEquivalent(work,excludeSourceId))return CoverageContribution.EQUIVALENT
        val p=proof(readableDatabase,work)
        return if(p.canonicalEdition!=null||p.roster!=null)CoverageContribution.NEW_EXACT_EVIDENCE
        else CoverageContribution.UNRESOLVED
    }
    fun hasExactWorkEvidence(work:Work):Boolean{
        val p=proof(readableDatabase,work)
        return p.canonicalEdition!=null||p.roster!=null
    }
    private fun compatibleExtents(db:SQLiteDatabase,a:Work,b:Work):Boolean{
        val left=originalExtents(db,a).values.groupBy{it.sha}
        val right=originalExtents(db,b).values.groupBy{it.sha}
        return left.keys.intersect(right.keys).all{hash->
            val known=(left.getValue(hash)+right.getValue(hash)).mapNotNull{it.bytes}.distinct()
            known.size<=1
        }
    }
    private fun positiveLong(meta:JSONObject,key:String)=meta.optLong(key).takeIf{it>0}
    private fun declaredPixels(meta:JSONObject):Long?{
        val width=positiveLong(meta,"width")?:return null;val height=positiveLong(meta,"height")?:return null
        return runCatching{Math.multiplyExact(width,height)}.getOrNull()
    }
    private fun siteUrl(source:Source):String{
        val uri=java.net.URI(source.url)
        require(uri.scheme.lowercase() in setOf("https","http")&&uri.userInfo==null&&!uri.host.isNullOrBlank())
        val host=uri.host.lowercase().removePrefix("www.")
        return java.net.URI(uri.scheme.lowercase(),null,host,uri.port,"/",null,null).toASCIIString()
    }
    /** Capture observed coverage for this exact objective revision. Source
     * rows stay independent; no objective metadata is altered by observations. */
    fun observeSiteCoverage(objectiveId:String,source:Source,works:List<Work>){
        val o=objective(readableDatabase,objectiveId)?:return
        if(o.enabled)observeSiteCoverage(o,source,works)
    }
    fun observeSiteCoverage(objective:Objective,source:Source,works:List<Work>){
        require(objective.module==source.module)
        val site=siteUrl(source)
        val revision=objectiveRevision(objective)
        val now=System.currentTimeMillis()
        for(batch in works.chunked(32)){
            val db=readableDatabase
            val rows=batch.map{w->
                require(w.sourceId==source.id&&w.module==objective.module)
                val p=proof(db,w)
                val complete=completeWork(w)
                val metadata=listOf(json(w.metadata))+w.members.map{json(it.metadata)}
                val pixels=metadata.mapNotNull(::declaredPixels).maxOrNull()
                val bitrate=metadata.mapNotNull{positiveLong(it,"bitrate")}.maxOrNull()
                // Presence of a complete source roster is advertised
                // availability, not proof that its originals were retrieved.
                val available=complete&&w.members.all{it.url.isNotBlank()}
                val stored=if(complete)work(w.id)else null
                val held=stored!=null&&stored.sourceId==w.sourceId&&stored.identity==w.identity&&stored.edition==w.edition&&
                    stored.members.map(::memberVersion)==w.members.map(::memberVersion)&&status(w.id).state=="complete"
                values("objective_id" to objective.id,"objective_revision" to revision,"site_url" to site,
                    "source_id" to source.id,"work_id" to w.id,"source_identity" to w.identity,"canonical_key" to p.canonical,
                    "canonical_edition" to p.canonicalEdition,"hash_roster" to p.roster,"hash_verified" to p.verifiedHashes,
                    "complete" to complete,"available" to available,"verified_available" to held,"pixels" to pixels,
                    "bitrate" to bitrate,"observed_at" to now)
            }
            tx{writer->
                requireCurrentObjective(writer,objective)
                rows.forEach{writer.insertWithOnConflict("objective_site_observations",null,it,SQLiteDatabase.CONFLICT_REPLACE)}
            }
        }
    }
    private data class SiteObservation(val site:String,val source:String,val sourceIdentity:String,val canonical:String?,val roster:String?,
                                       val hashVerified:Boolean,val complete:Boolean,val available:Boolean,val held:Boolean,val pixels:Long?,
                                       val bitrate:Long?,val observed:Long)
    /** Compare only the observed evidence. Distinct content digests may
     * describe alternate encodes; canonical work IDs are a separate count. */
    fun siteCoverage(objectiveId:String):List<SiteCoverage>{
        val db=readableDatabase
        val o=objective(db,objectiveId)?.takeIf{it.enabled}?:return emptyList()
        val rows=query(db,"SELECT * FROM objective_site_observations WHERE objective_id=? AND objective_revision=?",
            listOf(objectiveId,objectiveRevision(o))){
            SiteObservation(it.s("site_url"),it.s("source_id"),it.s("source_identity"),it.optional("canonical_key"),it.optional("hash_roster"),
                it.b("hash_verified"),it.b("complete"),it.b("available"),it.b("verified_available"),it.number("pixels"),it.number("bitrate"),it.n("observed_at"))
        }
        return rows.groupBy{it.site}.map{(site,observations)->
            val known=observations.filter{it.complete&&(it.canonical!=null||it.roster!=null)}
            val parent=hashMapOf<String,String>()
            fun find(value:String):String{
                var root=value
                while(parent[root]!=null&&parent[root]!=root)root=parent.getValue(root)
                var cursor=value
                while(parent[cursor]!=null&&parent[cursor]!=root){val next=parent.getValue(cursor);parent[cursor]=root;cursor=next}
                parent[value]=root;return root
            }
            fun keys(r:SiteObservation)=listOfNotNull(r.canonical?.let{"canonical:"+it},r.roster?.let{"roster:"+it},
                // Link revisions of one exact source-local work without
                // treating that local ID as cross-website evidence.
                "source:"+digest(r.source,r.sourceIdentity))
            for(row in known){val ids=keys(row);val first=find(ids.first());ids.drop(1).forEach{v->parent[find(v)]=first}}
            val groups=known.groupBy{find(keys(it).first())}
            fun median(values:List<Long>)=values.sorted().let{it.getOrNull(it.size/2)}
            val pixels=groups.values.mapNotNull{group->group.mapNotNull{it.pixels}.maxOrNull()}
            val bitrate=groups.values.mapNotNull{group->group.mapNotNull{it.bitrate}.maxOrNull()}
            SiteCoverage(site,observations.map{it.source}.distinct().sorted(),known.mapNotNull{it.canonical}.distinct().size,
                known.mapNotNull{it.roster}.distinct().size,groups.size,observations.size-known.size,
                groups.values.count{g->g.any{it.available}},known.filter{it.hashVerified}.mapNotNull{it.roster}.distinct().size,groups.values.count{g->g.any{it.held}},
                median(pixels),median(bitrate),groups.values.count{g->g.any{it.pixels!=null||it.bitrate!=null}},
                observations.maxOf{it.observed},observations.count{it.complete&&it.canonical==null&&it.roster==null})
        }.sortedWith(compareByDescending<SiteCoverage>{it.canonicalWorks}.thenByDescending{it.knownComplete}
            .thenByDescending{it.verifiedAvailable}.thenByDescending{it.available}.thenByDescending{it.qualityPixels?:0L}
            .thenByDescending{it.qualityBitrate?:0L}.thenBy{it.siteUrl})
    }
    fun referenceSite(objectiveId:String):SiteCoverage?=siteCoverage(objectiveId).firstOrNull{it.knownComplete>0}
    /** Estimate actual declared/observed unique original bytes. Unknown
     * extents remain unknown; exact verified equal resources can be reused
     * under their module's path/package compatibility checks. No quota is
     * inferred here, and incomplete history cannot become a complete budget. */
    fun storageEstimate(sourceId:String,module:String="3D Assets"):StorageEstimate{
        val account=currentBrowser()
        val db=readableDatabase
        val current=position(sourceId,module,Scope.HISTORY)
        val unresolved=query(db,"SELECT id FROM works WHERE source_id=? AND module=? AND removed=0 AND auto_allowed=1 AND inventory=0 LIMIT 1",
            listOf(sourceId,module)){it.s("id")}.isNotEmpty()
        val sql="""WITH input AS (
            SELECT m.work_id,m.id,COALESCE(a.sha,m.sha) AS sha,COALESCE(a.bytes,m.bytes) AS bytes,
                CASE WHEN EXISTS(SELECT 1 FROM bindings b JOIN objects o ON o.id=b.object_id
                    WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version AND o.account=?)
                AND NOT EXISTS(SELECT 1 FROM bindings b JOIN objects o ON o.id=b.object_id
                    WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version AND (o.valid=0 OR o.account<>?))
                    THEN 1 ELSE 0 END AS held
            FROM members m JOIN works w ON w.id=m.work_id LEFT JOIN observed_originals a
                ON a.work_id=m.work_id AND a.member_id=m.id AND a.version=m.version
            WHERE w.source_id=? AND w.module=? AND w.removed=0 AND w.auto_allowed=1 AND m.active=1 AND m.removed=0
                AND NOT EXISTS(SELECT 1 FROM removed_originals r WHERE r.sha=COALESCE(a.sha,m.sha) AND r.bytes=COALESCE(a.bytes,m.bytes)))
            SELECT CASE WHEN sha IS NOT NULL AND bytes>0 THEN 'sha:'||sha||':'||bytes ELSE 'member:'||LENGTH(work_id)||':'||work_id||':'||id END AS group_key,
                bytes,MAX(CASE WHEN held=1 OR EXISTS(SELECT 1 FROM objects o JOIN object_modules om ON om.object_id=o.id
                    WHERE o.sha=input.sha AND o.bytes=input.bytes AND o.valid=1 AND o.account=? AND om.module=?
                    AND NOT EXISTS(SELECT 1 FROM book_retirement_reservations r WHERE r.object_id=o.id) AND NOT EXISTS(SELECT 1 FROM media_retirement_reservations r WHERE r.object_id=o.id) AND NOT EXISTS(SELECT 1 FROM episode_source_retirements r WHERE r.object_id=o.id)) THEN 1 ELSE 0 END) AS reusable,
                MAX(CASE WHEN sha IS NULL THEN 1 ELSE 0 END) AS unknown_identity
            FROM input GROUP BY group_key,bytes"""
        var known=0L;var owned=0L;var unknown=0;var identity=0;var members=0
        db.rawQuery(sql,arrayOf(account,account,sourceId,module,account,module)).use{r->while(r.moveToNext()){
            members=Math.addExact(members,1)
            val bytes=r.number("bytes")
            if(r.b("unknown_identity"))identity=Math.addExact(identity,1)
            if(bytes==null||bytes<=0)unknown=Math.addExact(unknown,1)
            else{
                known=Math.addExact(known,bytes)
                if(r.b("reusable"))owned=Math.addExact(owned,bytes)
            }
        }}
        var moduleOwned=0L
        db.rawQuery("""SELECT o.bytes FROM objects o JOIN object_modules om ON om.object_id=o.id
            WHERE om.module=? AND o.valid=1 AND o.account=?""",arrayOf(module,account)).use{r->
            while(r.moveToNext())moduleOwned=Math.addExact(moduleOwned,r.n("bytes"))
        }
        return StorageEstimate(known,unknown,identity,owned,known-owned,moduleOwned,members,current.complete&&!unresolved)
    }
    /** Measured size of actual verified single-work packages, excluding
     * unrelated Gallery bytes and avoiding duplicate resource accounting. */
    fun observedAssetCost(sourceId:String,module:String):Triple<Long?,Int,Long>{
        val db=readableDatabase
        val account=currentBrowser()
        if(account.isBlank())return Triple(null,0,0L)
        val sizes=db.rawQuery("""SELECT SUM(bytes) AS amount FROM (
            SELECT DISTINCT b.work_id,o.id,o.bytes FROM bindings b JOIN objects o ON o.id=b.object_id
            JOIN works w ON w.id=b.work_id WHERE w.module=? AND o.valid=1 AND o.account=?
            AND w.removed=0 AND w.inventory=1) GROUP BY work_id ORDER BY amount""",arrayOf(module,account)).use{r->
                if(r.count==0)null else if(r.moveToPosition((r.count-1)/2))r.getLong(0) else null}
        val works=db.rawQuery("SELECT COUNT(*) FROM works WHERE source_id=? AND module=? AND removed=0 AND auto_allowed=1",arrayOf(sourceId,module))
            .use{r->if(r.moveToFirst())r.getInt(0)else 0}
        val selected=db.rawQuery("""SELECT COALESCE(SUM(bytes),0) FROM (
            SELECT DISTINCT o.id,o.bytes FROM bindings b JOIN objects o ON o.id=b.object_id
            JOIN works w ON w.id=b.work_id JOIN members m ON m.work_id=b.work_id AND m.id=b.member_id AND m.version=b.version
            WHERE w.module=? AND o.valid=1 AND o.account=? AND w.removed=0 AND m.active=1 AND m.removed=0
            AND (w.explicit=1 OR m.explicit=1))""",arrayOf(module,account)).use{r->if(r.moveToFirst())r.getLong(0)else 0L}
        return Triple(sizes,works,selected)
    }
    fun deferPendingDescriptor(workId:String,retryAt:Long)=tx{db->
        db.update("works",values("retry_at" to retryAt),"id=? AND kind='torrent' AND inventory=0",arrayOf(workId));Unit
    }
    private fun currentBrowser():String{
        val upload=com.azrael.pixivdumpsync.NduSettings.currentAccountScope(app)
        return com.azrael.pixivdumpsync.NduSettings.browserForReceipt(app,upload).orEmpty()
    }
    private fun storagePolicy(db:SQLiteDatabase,module:String):Boolean=module=="3D Assets"||
        query(db,"SELECT policy FROM modules WHERE name=?",listOf(module)){it.s("policy")}.singleOrNull()=="storage-aware"
    private fun storageEpoch(db:SQLiteDatabase,sourceId:String,module:String):Long=query(db,
        "SELECT generation FROM storage_epochs WHERE source_id=? AND module=?",listOf(sourceId,module)){it.n("generation")}.singleOrNull()?:0L
    private fun invalidateStorageDecision(db:SQLiteDatabase,sourceId:String,module:String){
        if(!storagePolicy(db,module))return
        db.insertWithOnConflict("storage_epochs",null,values("source_id" to sourceId,"module" to module,"generation" to 0L),SQLiteDatabase.CONFLICT_IGNORE)
        db.execSQL("UPDATE storage_epochs SET generation=generation+1 WHERE source_id=? AND module=?",arrayOf(sourceId,module))
        db.delete("storage_decisions","source_id=? AND module=?",arrayOf(sourceId,module))
    }
    private fun storageDecision(db:SQLiteDatabase,sourceId:String,module:String):StorageDecision?=if(!storagePolicy(db,module))null else query(db,
        """SELECT d.acceptable,d.evidence,d.generation,d.updated,d.account FROM storage_decisions d JOIN storage_epochs e
            ON e.source_id=d.source_id AND e.module=d.module AND e.generation=d.generation
            WHERE d.source_id=? AND d.module=? AND d.account=?""",listOf(sourceId,module,currentBrowser())){
        StorageDecision(it.b("acceptable"),it.s("evidence"),it.n("generation"),it.n("updated"),it.s("account"))
    }.singleOrNull()
    fun storageDecision(sourceId:String,module:String="3D Assets"):StorageDecision?=storageDecision(readableDatabase,sourceId,module)
    /** Source-level effective eligible_auto projection, not a rewrite of
     * per-work author metadata. A changed membership invalidates the grant. */
    fun setStorageDecision(sourceId:String,module:String,acceptable:Boolean,evidence:String):Boolean{
        require(evidence.isNotBlank())
        val db=readableDatabase
        if(!storagePolicy(db,module))return false
        val epoch=storageEpoch(db,sourceId,module);val before=position(sourceId,module,Scope.HISTORY)
        val account=currentBrowser()
        if(acceptable){
            if(account.isBlank())return false
            val estimate=storageEstimate(sourceId,module)
            if(!estimate.completeInventory||estimate.unknownMembers>0||estimate.uniqueMembers==0)return false
        }
        return tx{writer->
            if(currentBrowser()!=account||!storagePolicy(writer,module)||storageEpoch(writer,sourceId,module)!=epoch||position(writer,sourceId,module,Scope.HISTORY,null).generation!=before.generation)
                return@tx false
            writer.insertWithOnConflict("storage_epochs",null,values("source_id" to sourceId,"module" to module,"generation" to epoch),SQLiteDatabase.CONFLICT_IGNORE)
            writer.insertWithOnConflict("storage_decisions",null,values("source_id" to sourceId,"module" to module,
                "generation" to epoch,"acceptable" to acceptable,"evidence" to evidence,"updated" to System.currentTimeMillis(),"account" to account),
                SQLiteDatabase.CONFLICT_REPLACE)
            true
        }
    }
    /** Context for an explicit rating on a verified physical original;
     * callers must not use the ownership count or automatic downloads as
     * preference labels. A multi-member package yields one distinct context. */
    /** Current actual same-source logical member observations are candidate
     * hints for independently proved media equivalence, not deletion proof.
     * No inference from account-wide titles or source names. */
    fun mediaDuplicatePeers(account:String,remoteId:Long,bytes:Long,checksum:String,after:Long,limit:Int):List<Long>{
        return query(readableDatabase,"""SELECT DISTINCT candidate.remote_id AS remote_id
            FROM objects original JOIN bindings b ON b.object_id=original.id
            JOIN works w ON w.id=b.work_id JOIN works w2 ON w2.source_id=w.source_id AND w2.module=w.module
                AND w2.identity=w.identity AND w2.edition=w.edition
            JOIN bindings b2 ON b2.work_id=w2.id AND b2.member_id=b.member_id
            JOIN objects candidate ON candidate.id=b2.object_id AND candidate.account=original.account
            WHERE original.account=? AND original.remote_id=? AND original.bytes=? AND lower(original.checksum)=?
                AND original.valid=1 AND candidate.valid=1 AND candidate.remote_id<>original.remote_id
                AND candidate.remote_id>? AND candidate.sha<>original.sha
            ORDER BY candidate.remote_id LIMIT ?""",listOf(account,remoteId.toString(),bytes.toString(),checksum,after.toString(),limit.toString())){it.n("remote_id")}
    }
    fun workContextsForDigest(sha:String):List<WorkContext>{
        val hash=this.sha(sha)?:return emptyList()
        // Ratings are of exact original bytes. Preserve their historical
        // source context even after a deliberate removal or proven book
        // replacement. An unpublished/staged/unverified claim is not a label.
        val db=readableDatabase
        val rows=query(db,"""SELECT DISTINCT COALESCE(m.destination,w.module) AS module,w.title,w.metadata,w.identity,w.kind,w.module AS source_module,m.id AS member_id,CASE WHEN m.version=b.version THEN m.metadata ELSE '{}' END AS member_metadata,b.metadata AS retained
            FROM objects o JOIN bindings b ON b.object_id=o.id JOIN works w ON w.id=b.work_id JOIN members m
                ON m.work_id=b.work_id AND m.id=b.member_id
            WHERE o.sha=? AND o.verified_at>0 AND b.verified_at>0
            UNION SELECT 'Books',w.title,w.metadata,w.identity,w.kind,w.module,'','{}',p.metadata FROM book_packages p JOIN objects o ON o.id=p.object_id
                JOIN works w ON w.id=p.work_id WHERE o.sha=? AND o.verified_at>0 AND p.recorded>0""",listOf(hash,hash)){
            val historical=json(it.s("retained")).optJSONObject("preferenceContext")
            val module=historical?.optString("module")?.takeIf(String::isNotBlank)?:it.s("module")
            val memberId=it.s("member_id").takeIf{id->id.isNotBlank()&&(it.s("source_module")=="Torrents"||it.s("kind")=="torrent")}
            val memberFacts=it.s("member_metadata")
            // Older torrent output context was stamped with the container
            // title. Prefer exact retained member facts; no filename guess.
            val memberHistorical=historical?.takeIf{memberId==null||it.has("cohort")}
            WorkContext(module,memberHistorical?.takeIf{it.has("title")}?.optString("title")
                ?:if(memberId!=null)json(memberFacts).optString("title")else it.s("title"),
                memberHistorical?.optJSONObject("metadata")?.toString()?:if(memberId!=null)memberFacts else it.s("metadata"),
                memberHistorical?.optString("cohort")?.takeIf(String::isNotBlank)
                    ?:NexusDownloadV11Preference.cohort(module,it.s("identity"),memberId))
        }
        return rows.distinct()
    }
    /** Weak ordinary publication evidence for an independently verified
     * exact original. The retained object/member receipt survives rename,
     * removal, disconnection and source metadata evolution. It is not a
     * signature on a region, an owner vote, or authority to acquire media. */
    private fun ensureOrdinaryEvidenceSchema(db:SQLiteDatabase){
        if(db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='ordinary_e08_history_frontier_v2'",null).use{it.moveToFirst()})return
        db.beginTransactionNonExclusive()
        try{
            db.execSQL("""CREATE TABLE IF NOT EXISTS ordinary_e08_source_changes_v1(
                seq INTEGER PRIMARY KEY AUTOINCREMENT,sha TEXT NOT NULL UNIQUE)""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS ordinary_e08_publications_v1(
                sha TEXT NOT NULL,bytes INTEGER NOT NULL,source TEXT NOT NULL,publisher TEXT NOT NULL,publication TEXT NOT NULL,
                member TEXT NOT NULL,version TEXT NOT NULL,verified_at INTEGER NOT NULL,single_original INTEGER NOT NULL,facts TEXT NOT NULL,
                PRIMARY KEY(sha,bytes,source,publication,member,version)) WITHOUT ROWID""")
            // Upgrade the original module-specific change journal without
            // discarding its history or resetting any semantic consumer.
            db.execSQL("DROP TRIGGER IF EXISTS ordinary_e08_work_metadata_v1")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS ordinary_e08_work_metadata_v2 AFTER UPDATE OF metadata ON works
                WHEN OLD.metadata IS NOT NEW.metadata
                BEGIN INSERT OR REPLACE INTO ordinary_e08_source_changes_v1(sha)
                    SELECT DISTINCT o.sha FROM bindings b JOIN objects o ON o.id=b.object_id
                    WHERE b.work_id=NEW.id AND b.verified_at>0 AND o.verified_at>0; END""")
            for((event,row) in listOf("INSERT" to "NEW","UPDATE" to "NEW","DELETE" to "OLD")){
                db.execSQL("DROP TRIGGER IF EXISTS ordinary_e08_binding_${event.lowercase()}_v1")
                db.execSQL("""CREATE TRIGGER IF NOT EXISTS ordinary_e08_binding_${event.lowercase()}_v2
                    AFTER $event ON bindings BEGIN INSERT OR REPLACE INTO ordinary_e08_source_changes_v1(sha)
                    SELECT o.sha FROM objects o WHERE o.id=$row.object_id AND o.verified_at>0 AND $row.verified_at>0; END""")
            }
            db.execSQL("""CREATE TABLE IF NOT EXISTS ordinary_e08_history_frontier_v2(
                slot INTEGER PRIMARY KEY,after_object INTEGER NOT NULL,finished INTEGER NOT NULL)""")
            db.execSQL("INSERT OR IGNORE INTO ordinary_e08_history_frontier_v2 VALUES(1,0,0)")
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    /** Revisit pre-v2 eligible publication bindings outside the original
     * artwork destinations, one indexed object page at a time. This does
     * not download originals or re-index every raw Library image. A new
     * change arriving behind the frontier is journaled by the triggers. */
    private fun advanceOrdinaryHistory(db:SQLiteDatabase,limit:Int){
        db.beginTransactionNonExclusive()
        try{
            val cursor=db.rawQuery("SELECT after_object,finished FROM ordinary_e08_history_frontier_v2 WHERE slot=1",null).use{r->
                check(r.moveToFirst());r.getLong(0) to (r.getInt(1)!=0)
            }
            if(!cursor.second){
                val page=query(db,"SELECT id,sha,module,verified_at FROM objects WHERE id>? ORDER BY id LIMIT ?",
                    listOf(cursor.first.toString(),limit.toString())){r->
                    Triple(r.n("id"),r.s("sha"),r.n("verified_at")>0&&r.s("module") !in setOf("Artworks","Cosplays"))
                }
                for((_,hash,eligible) in page)if(eligible&&sha(hash)!=null)
                    db.execSQL("INSERT OR REPLACE INTO ordinary_e08_source_changes_v1(sha) VALUES(?)",arrayOf(hash))
                db.execSQL("UPDATE ordinary_e08_history_frontier_v2 SET after_object=?,finished=? WHERE slot=1",
                    arrayOf(page.lastOrNull()?.first?:cursor.first,if(page.size<limit)1 else 0))
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    /** Exact changed source SHA keys, independent of raw projection
     * raster changes. A later update replaces its previous dirty row with
     * a greater sequence; consumers checkpoint their own basis frontier. */
    internal fun ordinaryEvidenceChanges(after:Long,limit:Int):List<Pair<Long,String>>{
        require(after>=0&&limit>0)
        val db=writableDatabase;ensureOrdinaryEvidenceSchema(db)
        advanceOrdinaryHistory(db,limit)
        return query(db,"SELECT seq,sha FROM ordinary_e08_source_changes_v1 WHERE seq>? ORDER BY seq LIMIT ?",
            listOf(after.toString(),limit.toString())){it.n("seq") to it.s("sha")}
    }
    private fun ordinaryVisualMime(mime:String)=NexusE08OrdinarySourceEvidence.isVisualOriginal(mime)
    private fun ordinaryPublisher(url:String,platform:String):String?{
        val value=NexusPublicIdentityLead.publisher(url)?:return null
        return if(platform=="X"&&value in setOf("twitter.com","x.com"))"x.com"else value
    }
    internal data class OrdinaryPublication(
        val facts:JSONObject,val source:String,val publisher:String,val publication:String,
        val member:String,val version:String,val verifiedAt:Long,val singleOriginal:Boolean,
        val current:Boolean)
    internal fun ordinaryArtworkPublications(digest:String,bytes:Long):List<OrdinaryPublication>{
        val hash=sha(digest)?:return emptyList()
        if(bytes<=0)return emptyList()
        val db=writableDatabase;ensureOrdinaryEvidenceSchema(db)
        val live=query(db,"""SELECT w.id,w.source_id,w.metadata AS current_metadata,w.identity,w.module,
            COALESCE(s.url,'') AS source_url,b.metadata AS retained,b.member_id,b.version,b.verified_at,
            CASE WHEN m.version=b.version THEN 1 ELSE 0 END AS current,
            CASE WHEN m.version=b.version THEN m.method ELSE '' END AS current_method,
            CASE WHEN m.version=b.version THEN m.mime ELSE '' END AS current_mime,
            COALESCE(a.sha,CASE WHEN m.version=b.version THEN m.sha END) AS original_sha,
            COALESCE(a.bytes,CASE WHEN m.version=b.version THEN m.bytes END) AS original_bytes,
            (SELECT COUNT(*) FROM members r WHERE r.work_id=w.id AND r.active=1) AS active_members
            FROM objects o JOIN bindings b ON b.object_id=o.id JOIN works w ON w.id=b.work_id
            LEFT JOIN members m ON m.work_id=b.work_id AND m.id=b.member_id
            LEFT JOIN observed_originals a ON a.work_id=b.work_id AND a.member_id=b.member_id AND a.version=b.version
            LEFT JOIN sources s ON s.id=w.source_id
            WHERE o.sha=? AND o.bytes=? AND o.verified_at>0 AND b.verified_at>0
            ORDER BY b.verified_at,w.id,b.member_id,b.version""".trimIndent(),
            listOf(hash,bytes.toString())){r->
            val receiptFacts=json(r.s("retained"))
            val context=receiptFacts.optJSONObject("preferenceContext")?:return@query null
            val retained=context.optJSONObject("metadata")?:return@query null
            val current=json(r.s("current_metadata"))
            val currentMember=r.n("current")==1L
            val retainedOriginal=receiptFacts.optJSONObject("ordinaryMediaOriginal")?:receiptFacts.optJSONObject("ordinaryArtworkOriginal")
            val exactRetained=retainedOriginal?.let{it.optString("schema")=="nexus.publisher-original-binding/1"&&
                it.optString("sha")==hash&&it.optLong("bytes")==bytes&&it.optString("source")==r.s("source_id")&&
                it.optString("member")==r.s("member_id")&&it.optString("version")==r.s("version")&&
                ordinaryVisualMime(it.optString("mime"))}==true
            val exactRecorded=sha(r.optional("original_sha"))==hash&&r.number("original_bytes")==bytes
            val method=r.s("current_method")
            // Existing Pixiv and X exact original-image methods predate
            // digest observation storage. Their current exact member
            // revision and verified binding still prove original custody.
            val directArchiveFree=currentMember&&r.s("current_mime").startsWith("image/")&&method in setOf("pixiv-original","x-original")
            val exactVisualCurrent=currentMember&&ordinaryVisualMime(r.s("current_mime"))
            // Existing art receipts may predate persisted MIME custody.
            // Preserve their original evidence contract after retirement.
            val legacyArtReceipt=r.s("module") in setOf("Artworks","Cosplays")
            if(!exactRetained&&!(exactRecorded&&(exactVisualCurrent||legacyArtReceipt))&&!directArchiveFree)return@query null
            val retainedPage=retained.optString("workUrl")
            val provider=retained.optString("site")
            val publisher=ordinaryPublisher(retainedPage,provider)?:return@query null
            val sourcePublisher=ordinaryPublisher(r.s("source_url"),provider)
            if(sourcePublisher!=null&&sourcePublisher!=publisher)return@query null
            val sourceId=retained.optString("postId")
            val actualProvider=provider in setOf("Pixiv","X")&&sourceId.matches(Regex("[1-9][0-9]*"))&&
                retained.optString("artistId").matches(Regex("[1-9][0-9]*"))&&
                (r.s("identity")==if(provider=="Pixiv")"pixiv:artwork:$sourceId"else "x:post:$sourceId")
            val selectedFacts=if(r.s("module")!="Torrents"&&currentMember&&current.optString("workUrl")==retainedPage&&
                current.optString("site")==provider&&current.optString("postId")==sourceId&&
                current.optString("artistId")==retained.optString("artistId"))current else retained
            // Untyped generic search tags are not a publisher witness. For
            // older platform publications only the actual provider adapter
            // tags at receipt time (or a current exact revision) are used.
            if(!actualProvider&&selectedFacts.optJSONObject("publisherTagEvidence")==null)return@query null
            val stablePublication=if(actualProvider)provider.lowercase(java.util.Locale.ROOT)+":"+sourceId else retainedPage
            val single=when(provider){
                "Pixiv"->selectedFacts.optInt("originalPages",0)==1
                "X"->selectedFacts.optInt("observedAttachmentCount",0)==1
                else->currentMember&&r.n("active_members")==1L
            }
            val facts=JSONObject(selectedFacts.toString()).put("e08ReceivingModule",context.optString("module",r.s("module")))
            OrdinaryPublication(facts,r.s("source_id"),publisher,
                NexusCorpusProtocol.digest("publication:"+stablePublication),r.s("member_id"),r.s("version"),
                r.n("verified_at"),single,selectedFacts===current)
        }.filterNotNull().distinctBy{listOf(it.source,it.publication,it.member,it.version)}
        // Recover old bindings only when their original provenance is
        // independently proved. Preserve this history even if an ordinary
        // publication replacement later retires the mutable binding.
        db.beginTransactionNonExclusive()
        try{
            for(row in live)retainOrdinaryPublication(db,hash,bytes,row)
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        val history=query(db,"""SELECT * FROM ordinary_e08_publications_v1 WHERE sha=? AND bytes=?
            ORDER BY verified_at,source,publication,member,version""",
            listOf(hash,bytes.toString())){r->OrdinaryPublication(json(r.s("facts")),r.s("source"),r.s("publisher"),
                r.s("publication"),r.s("member"),r.s("version"),r.n("verified_at"),r.b("single_original"),false)}
        fun key(row:OrdinaryPublication)=listOf(row.source,row.publication,row.member,row.version)
        val current=live.associateBy(::key)
        return history.map{row->current[key(row)]?.copy(verifiedAt=row.verifiedAt)?:row}
    }
    private fun retainOrdinaryPublication(db:SQLiteDatabase,hash:String,bytes:Long,row:OrdinaryPublication){
        db.execSQL("""INSERT INTO ordinary_e08_publications_v1(sha,bytes,source,publisher,publication,member,version,verified_at,single_original,facts)
            VALUES(?,?,?,?,?,?,?,?,?,?) ON CONFLICT(sha,bytes,source,publication,member,version) DO UPDATE SET
            verified_at=MIN(verified_at,excluded.verified_at),single_original=excluded.single_original,facts=excluded.facts
            WHERE facts IS NOT excluded.facts OR single_original<>excluded.single_original OR verified_at>excluded.verified_at""",
            arrayOf(hash,bytes,row.source,row.publisher,row.publication,row.member,row.version,row.verifiedAt,
                if(row.singleOriginal)1 else 0,row.facts.toString()))
    }

    /** Exact current retained artwork with the same explicit publisher lead at
     * publication and now. No history, removed item, stale version, generated
     * package, gallery-wide attribution or unverified candidate is usable. */
    internal data class PublicIdentityClaim(val pair:NexusPublicIdentityLead.Pairing,val publisher:String,val publication:String,
        val lineage:NexusDepictionIndependence.Lineage?=null)
    private data class ArtworkPublication(val current:JSONObject,val retained:JSONObject,val publisher:String,val publication:String,
        val memberUrl:String,val memberMethod:String,val memberMetadata:JSONObject,val memberSha:String?)
    private fun publicArtworkPublications(sha:String,bytes:Long):List<ArtworkPublication>{
        val hash=this.sha(sha)?:return emptyList();val account=currentBrowser()
        if(bytes<=0||account.isBlank())return emptyList()
        return query(readableDatabase,"""SELECT DISTINCT w.id,w.source_id,w.metadata,s.url,b.metadata AS retained,m.version,
            m.url AS member_url,m.method AS member_method,m.metadata AS member_metadata,m.sha AS member_sha
            FROM objects o JOIN bindings b ON b.object_id=o.id JOIN works w ON w.id=b.work_id JOIN members m
            ON m.work_id=b.work_id AND m.id=b.member_id AND m.version=b.version
            JOIN sources s ON s.id=w.source_id AND s.module=w.module
            WHERE o.sha=? AND o.bytes=? AND o.account=? AND o.valid=1 AND o.verified_at>0 AND b.verified_at>0
            AND w.module='Artworks' AND o.module='Artworks' AND w.inventory=1 AND w.removed=0 AND m.active=1 AND m.removed=0
            AND m.mime LIKE 'image/%' AND s.enabled=1
            AND (SELECT COUNT(*) FROM members r WHERE r.work_id=w.id AND r.active=1)=1""",
            listOf(hash,bytes.toString(),account)){row->
            val current=json(row.s("metadata"));val retained=json(row.s("retained")).optJSONObject("preferenceContext")?.optJSONObject("metadata")
            val publisher=NexusPublicIdentityLead.publisher(row.s("url"));val page=NexusPublicIdentityLead.publisher(current.optString("workUrl"))
            if(retained==null||publisher==null||page!=publisher)null else
                ArtworkPublication(current,retained,publisher,NexusCorpusProtocol.digest(row.s("source_id")+":"+row.s("id")+":"+row.s("version")),
                    row.s("member_url"),row.s("member_method"),json(row.s("member_metadata")),row.optional("member_sha"))
        }.filterNotNull().distinct()
    }
    internal fun publicIdentityClaims(sha:String,bytes:Long):List<PublicIdentityClaim> =
        publicArtworkPublications(sha,bytes).mapNotNull{row->
            val pair=NexusPublicIdentityLead.parse(row.current);val old=NexusPublicIdentityLead.parse(row.retained)
            if(pair==null||old!=pair)null else PublicIdentityClaim(pair,row.publisher,row.publication,
                NexusDepictionIndependence.parse(row.current)?.takeIf{it==NexusDepictionIndependence.parse(row.retained)})
        }.distinct()
    /** Exact source-lineage evidence without any Character label. Held-out
     * independent E08 observations need not have an attributed identity. */
    internal fun publicDepictionLineage(sha:String,bytes:Long):NexusDepictionIndependence.Lineage? =
        publicArtworkPublications(sha,bytes).mapNotNull{row->
            NexusDepictionIndependence.parse(row.current)?.takeIf{it==NexusDepictionIndependence.parse(row.retained)}
        }.distinct().singleOrNull()
    /** Exact already-owned candidates only. Annotation metadata cannot
     * request a transfer, alter acquisition, or stand in for the retained
     * publication receipt. Page by immutable object id; refresh cycles can
     * discover source amendments without ever rescanning image bytes. */
    internal data class NamedRegionOriginal(val id:Long,val sha:String,val bytes:Long)
    internal fun namedRegionOriginals(after:Long,limit:Int):List<NamedRegionOriginal>{
        require(after>=0&&limit>0)
        val account=currentBrowser();if(account.isBlank())return emptyList()
        return query(readableDatabase,"""SELECT DISTINCT o.id,o.sha,o.bytes
            FROM objects o JOIN bindings b ON b.object_id=o.id JOIN works w ON w.id=b.work_id JOIN members m
            ON m.work_id=b.work_id AND m.id=b.member_id AND m.version=b.version JOIN sources s ON s.id=w.source_id AND s.module=w.module
            WHERE o.id>? AND o.valid=1 AND o.verified_at>0 AND b.verified_at>0 AND o.account=?
            AND w.module='Artworks' AND o.module='Artworks' AND w.inventory=1 AND w.removed=0 AND m.active=1 AND m.removed=0
            AND m.mime LIKE 'image/%' AND s.enabled=1 AND instr(w.metadata,?)>0 ORDER BY o.id LIMIT ?""",
            listOf(after.toString(),account,NexusNamedRegionSource.FIELD,limit.toString())){row->
            NamedRegionOriginal(row.s("id").toLong(),row.s("sha"),row.s("bytes").toLong())
        }
    }
    internal data class NamedRegionClaim(val claim:NexusNamedRegionSource.Claim,val publisher:String,val publication:String,
        val lineage:NexusDepictionIndependence.Lineage)
    private fun originallyBoundNamedRegionClaims(sha:String,bytes:Long,trust:JSONObject):List<NamedRegionClaim> =
        publicArtworkPublications(sha,bytes).flatMap{row->
            val actual=row.current.optJSONArray(NexusNamedRegionSource.FIELD)?:return@flatMap emptyList()
            val old=row.retained.optJSONArray(NexusNamedRegionSource.FIELD)?:return@flatMap emptyList()
            val lineage=NexusDepictionIndependence.parse(row.current)?.takeIf{it==NexusDepictionIndependence.parse(row.retained)}
                ?:return@flatMap emptyList()
            val previous=(0 until old.length()).mapNotNull{old.optJSONObject(it)}.map(NexusCorpusProtocol::digest).toSet()
            (0 until actual.length()).mapNotNull{i->
                val envelope=actual.optJSONObject(i)?:return@mapNotNull null
                if(NexusCorpusProtocol.digest(envelope) !in previous)return@mapNotNull null
                val claim=NexusNamedRegionSource.verify(envelope,trust,row.publisher,sha,bytes)?:return@mapNotNull null
                NamedRegionClaim(claim,row.publisher,row.publication,lineage)
            }
        }.distinctBy{it.claim.receipt to it.publication}

    /** Additional independently signed region metadata is useful even if
     * the drawing is already owned through a different route. Keep the
     * publisher observation separate from acquisition/owned bindings. */
    private fun ensureRegionalResearch(db:SQLiteDatabase){
        // Keep any older single-member rows intact. Their exact member can be
        // recovered and revalidated against the previous retained version.
        db.execSQL("""CREATE TABLE IF NOT EXISTS e08_regional_research_members(sha TEXT NOT NULL,bytes INTEGER NOT NULL,
            work_id TEXT NOT NULL,source_id TEXT NOT NULL,query TEXT NOT NULL,member_id TEXT NOT NULL,
            member_version TEXT NOT NULL,facts_digest TEXT NOT NULL,
            PRIMARY KEY(sha,bytes,work_id,query,member_id)) WITHOUT ROWID""")
    }
    private fun regionEvidenceDigest(w:Work,m:Member):String{
        val facts=json(w.metadata)
        return NexusCorpusProtocol.digest(JSONObject().put("page",facts.optString("workUrl")).put("memberUrl",m.url)
            .put("memberVersion",memberVersion(m)).put("lineage",facts.optJSONObject(NexusDepictionIndependence.FIELD))
            .put("annotations",facts.optJSONArray(NexusNamedRegionSource.FIELD)))
    }
    internal data class RegionalMember(val work:Work,val member:Member)
    /** Scan receipts retain every selected raw key even if reconciliation
     * invalidates its member before the Work can be hydrated. A null
     * candidate advances this scan only; no stale evidence is admitted. */
    internal data class RegionalScanRow(val workId:String,val memberId:String,val candidate:RegionalMember?)
    internal fun regionalEvidencePage(sourceId:String,module:String,key:String,after:String,afterMember:String,limit:Int):List<RegionalScanRow>{
        require(module in setOf("Artworks","Cosplays","Books")&&key.startsWith("e08-regional-evidence:")&&limit>0)
        val db=readableDatabase
        val rows=query(db,"""SELECT w.id AS work_id,m.id AS member_id,m.version AS scanned_version FROM search_results r JOIN works w ON w.id=r.work_id
            JOIN members m ON m.work_id=w.id WHERE r.source_id=? AND r.query=? AND r.module=? AND w.source_id=r.source_id
            AND w.module=r.module AND (w.id>? OR (w.id=? AND m.id>?)) AND w.removed=0 AND w.inventory=1
            AND m.active=1 AND m.removed=0 AND m.method='direct' AND m.mime LIKE 'image/%' AND m.sha IS NOT NULL AND m.bytes>0
            AND instr(w.metadata,?)>0 ORDER BY w.id,m.id LIMIT ?""",
            listOf(sourceId,key,module,after,after,afterMember,NexusNamedRegionSource.FIELD,limit.toString())){Triple(it.s("work_id"),it.s("member_id"),it.s("scanned_version"))}
        var previous:Work?=null
        return rows.map{(id,member,version)->
            val w=previous?.takeIf{it.id==id}?:query(db,"SELECT * FROM works WHERE id=? AND removed=0",listOf(id)){work(db,it)}.singleOrNull()
            previous=w
            val candidate=w?.takeIf{it.sourceId==sourceId&&it.module==module&&it.completeInventory}?.let{actual->
                actual.members.firstOrNull{it.id==member&&memberVersion(it)==version}?.let{RegionalMember(actual,it)}
            }
            RegionalScanRow(id,member,candidate)
        }
    }
    private fun exactRegionalResearchClaims(db:SQLiteDatabase,w:Work,member:Member,key:String,hash:String,bytes:Long,trust:JSONObject):List<NamedRegionClaim>{
        if(!key.startsWith("e08-regional-evidence:")||w.module !in setOf("Artworks","Cosplays","Books")||!w.completeInventory||NexusDownloadPublisherAccess.blocks(w))return emptyList()
        val src=source(db,w.sourceId,w.module)?.takeIf{it.enabled&&NexusDownloadV11SourceFrontier.registered(it)}?:return emptyList()
        if(member.method!="direct"||!member.mime.startsWith("image/")||sha(member.sha256)!=hash||member.bytes!=bytes||
            json(member.metadata).optBoolean("refreshLocator"))return emptyList()
        val current=query(db,"""SELECT 1 FROM search_results r JOIN works w ON w.id=r.work_id JOIN members m ON m.work_id=w.id
            WHERE r.query=? AND r.source_id=? AND r.module=? AND r.work_id=? AND w.removed=0 AND m.id=? AND m.version=? AND m.active=1 AND m.removed=0 LIMIT 1""",
            listOf(key,src.id,w.module,w.id,member.id,memberVersion(member))){it.getInt(0)}.isNotEmpty()
        if(!current)return emptyList()
        val facts=json(w.metadata)
        val publisher=NexusPublicIdentityLead.publisher(src.url)?:return emptyList()
        if(NexusPublicIdentityLead.publisher(facts.optString("workUrl"))!=publisher)return emptyList()
        val lineage=NexusDepictionIndependence.parse(facts)?:return emptyList()
        val annotations=facts.optJSONArray(NexusNamedRegionSource.FIELD)?:return emptyList()
        val publication=NexusCorpusProtocol.digest(src.id+":"+w.id+":"+memberVersion(member))
        return (0 until annotations.length()).mapNotNull{index->
            val row=annotations.optJSONObject(index)?:return@mapNotNull null
            val claim=NexusNamedRegionSource.verify(row,trust,publisher,hash,bytes)?:return@mapNotNull null
            NamedRegionClaim(claim,publisher,publication,lineage)
        }.distinctBy{it.claim.receipt to it.publication}
    }
    /** The source declaration and independent signature must both bind the
     * already verified exact original. Searching a concept never downloads
     * the original, creates an ownership receipt or an acquisition grant. */
    internal fun retainRegionalResearch(candidate:RegionalMember,key:String,trust:JSONObject):List<NamedRegionClaim>{
        val (w,member)=candidate
        val hash=sha(member.sha256)?:return emptyList();val bytes=member.bytes?.takeIf{it>0}?:return emptyList()
        val owned=com.ailm.android.runtime.StandaloneRuntime.e08SemanticOriginal(hash,Long.MAX_VALUE)?.takeIf{it.bytes==bytes}
            ?:return emptyList()
        if(!com.ailm.android.runtime.StandaloneRuntime.e08SemanticOriginalCurrent(owned)||isRemovedOriginal(hash,bytes))return emptyList()
        val db=writableDatabase;ensureRegionalResearch(db)
        return tx{d->
            val actual=query(d,"SELECT * FROM works WHERE id=? AND removed=0",listOf(w.id)){work(d,it)}.singleOrNull()?:return@tx emptyList()
            if(actual!=w||!com.ailm.android.runtime.StandaloneRuntime.e08SemanticOriginalCurrent(owned))return@tx emptyList()
            val claims=exactRegionalResearchClaims(d,actual,member,key,hash,bytes,trust)
            if(claims.isNotEmpty())d.execSQL("INSERT OR REPLACE INTO e08_regional_research_members VALUES(?,?,?,?,?,?,?,?)",
                arrayOf(hash,bytes,w.id,w.sourceId,key,member.id,memberVersion(member),regionEvidenceDigest(w,member)))
            claims
        }
    }
    private fun researchedNamedRegionClaims(hash:String,bytes:Long,trust:JSONObject):List<NamedRegionClaim>{
        if(isRemovedOriginal(hash,bytes))return emptyList()
        val db=readableDatabase
        fun exists(table:String)=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",arrayOf(table)).use{it.moveToFirst()}
        fun retained(table:String,explicitMember:Boolean):List<NamedRegionClaim>{
            if(!exists(table))return emptyList()
            val memberColumn=if(explicitMember)"r.member_id AS research_member_id," else "NULL AS research_member_id,"
            return query(db,"""SELECT r.query,r.source_id AS research_source_id,$memberColumn r.member_version,r.facts_digest,w.* FROM $table r
                JOIN works w ON w.id=r.work_id WHERE r.sha=? AND r.bytes=? AND w.removed=0""",listOf(hash,bytes.toString())){row->
                val w=work(db,row)
                val member=w.members.singleOrNull{m->(!explicitMember||m.id==row.s("research_member_id"))&&
                    memberVersion(m)==row.s("member_version")&&regionEvidenceDigest(w,m)==row.s("facts_digest")&&sha(m.sha256)==hash&&m.bytes==bytes}
                if(w.sourceId!=row.s("research_source_id")||member==null)emptyList()
                else exactRegionalResearchClaims(db,w,member,row.s("query"),hash,bytes,trust)
            }.flatten()
        }
        return retained("e08_regional_research",false)+retained("e08_regional_research_members",true)
    }
    internal fun namedRegionClaims(sha:String,bytes:Long,trust:JSONObject):List<NamedRegionClaim> =
        (originallyBoundNamedRegionClaims(sha,bytes,trust)+researchedNamedRegionClaims(sha,bytes,trust))
            .distinctBy{it.claim.receipt to it.publication}

    /** Unsigned source claims are separate from the independent evaluator
     * route. Require exact ordinary direct original locator and current vs
     * publication-time metadata; a mutable signed CDN/refresh page is not
     * a localized source identification. Optional publisher digest must
     * agree but its absence stays explicit in the hypothesis receipt. */
    internal data class PublicLocalRegionClaim(val source:NexusPublicRegionAnnotation.Source,val publisher:String,val publication:String,
        val lineage:NexusDepictionIndependence.Lineage,val publisherDigestBound:Boolean){
        fun wire()=JSONObject().put("annotation",source.wire).put("publisher",publisher).put("publication",publication)
            .put("lineage",lineage.wire()).put("publisherDigestBound",publisherDigestBound)
            .put("attribution","unsigned-publisher-localized-assertion-not-independent-evaluator")
    }
    internal fun publicLocalRegionClaims(sha:String,bytes:Long,extent:JSONArray):List<PublicLocalRegionClaim> =
        publicArtworkPublications(sha,bytes).flatMap{row->
            if(row.memberMethod!="direct"||row.memberMetadata.optBoolean("refreshLocator")||
                row.memberSha?.let{!it.equals(sha,true)}==true)return@flatMap emptyList()
            val actual=row.current.optJSONArray(NexusPublicRegionAnnotation.FIELD)?:return@flatMap emptyList()
            val old=row.retained.optJSONArray(NexusPublicRegionAnnotation.FIELD)?:return@flatMap emptyList()
            val lineage=NexusDepictionIndependence.parse(row.current)?.takeIf{it==NexusDepictionIndependence.parse(row.retained)}
                ?:return@flatMap emptyList()
            val previous=(0 until old.length()).mapNotNull{old.optJSONObject(it)}.map(NexusCorpusProtocol::digest).toSet()
            (0 until actual.length()).mapNotNull{i->
                val annotation=actual.optJSONObject(i)?:return@mapNotNull null
                if(NexusCorpusProtocol.digest(annotation) !in previous)return@mapNotNull null
                val source=NexusPublicRegionAnnotation.parse(annotation,row.publisher,row.memberUrl,sha,extent)?:return@mapNotNull null
                PublicLocalRegionClaim(source,row.publisher,row.publication,lineage,annotation.optString("publisherSha256")==sha||row.memberSha?.equals(sha,true)==true)
            }
        }.distinctBy{it.source.digest to it.publication}

    /** Read actual, already observed catalogue metadata for an exact public
     * suggestion source and work URL. Multiple retained editions or source
     * aliases are unresolved; nothing is registered, acquired, or rated. */
    internal fun suggestionCatalogueFacts(module:String,identity:String,sourceUrl:String):String?=
        query(readableDatabase,"""SELECT w.metadata FROM works w JOIN sources s ON s.id=w.source_id AND s.module=w.module
            WHERE w.identity=? AND w.module=? AND s.url=? AND s.enabled=1 AND w.removed=0 LIMIT 2""",
            listOf(identity,module,sourceUrl)){it.s("metadata")}.singleOrNull()
    fun work(workId:String):Work? = query(readableDatabase,"SELECT * FROM works WHERE id=?",listOf(workId)){work(readableDatabase,it)}.singleOrNull()
    /** Registration removal does not withdraw a separately selected exact
     * original. Check the current retained identity and membership, never a
     * stale Work.explicit flag held by a caller or an unrelated member. */
    fun selectedOriginal(work:Work,member:Member):Boolean = query(readableDatabase,"""SELECT 1
        FROM works w JOIN members m ON m.work_id=w.id
        WHERE w.id=? AND w.source_id=? AND w.module=? AND w.identity=? AND w.edition=? AND w.removed=0
        AND m.id=? AND m.version=? AND m.active=1 AND m.removed=0 AND (w.explicit=1 OR m.explicit=1)
        AND ${torrentChoiceAllowedSql}
        AND NOT EXISTS(SELECT 1 FROM removed_originals r WHERE
            (r.sha=m.sha AND r.bytes=m.bytes) OR EXISTS(SELECT 1 FROM observed_originals a
                WHERE a.work_id=m.work_id AND a.member_id=m.id AND a.version=m.version AND a.sha=r.sha AND a.bytes=r.bytes))
        LIMIT 1""",listOf(work.id,work.sourceId,work.module,work.identity,work.edition,member.id,memberVersion(member))){it.getInt(0)}.isNotEmpty()
    fun select(workId:String,memberIds:List<String>?=null)=tx{db->selectInternal(db,workId,memberIds)}
    /** Separate owner UI admission; ordinary select() is also used by
     * migration and independent agents, so an explicit DB flag alone is
     * never evidence of a deliberate personal choice. */
    private data class OwnerChoiceScope(val account:String,val authority:String)
    private fun ownerChoiceScope():OwnerChoiceScope=OwnerChoiceScope(runCatching{currentBrowser()}.getOrDefault(""),
        runCatching{NexusPersonalUnderstanding.authorityState(app).getString("knowledgeAuthority")}.getOrDefault(""))
    fun selectUserChoice(workId:String,memberIds:List<String>?=null){
        val scope=ownerChoiceScope()
        tx{db->
            selectInternal(db,workId,memberIds)
            val current=query(db,"SELECT * FROM works WHERE id=?",listOf(workId)){work(db,it)}.single()
            captureOwnerAcquisitionChoice(db,current,memberIds,states(db,workId),scope)
        }
    }
    /** Only changed members are overridden. An unchanged default is not an
     * owner selection; verified originals and intentional removals are immutable. */
    fun overrideTorrentChoices(expected:Work,changes:Map<String,String?>):Work{
        val scope=ownerChoiceScope()
        val receiving=modules().minus("Torrents").toSet()
        return tx{db->
            val current=query(db,"SELECT * FROM works WHERE id=? AND removed=0",listOf(expected.id)){work(db,it)}.single()
            require(current.module=="Torrents"&&current.completeInventory&&current.identity==expected.identity&&
                current.edition==expected.edition&&current.sourceId==expected.sourceId&&!NexusDownloadPublisherAccess.blocks(current))
            val old=states(db,current.id)
            val snapshot=expected.members.associateBy(Member::id)
            val members=current.members.associateBy(Member::id)
            val stages=changes.keys.associateWith{staged(current.id,it)}
            for((id,destination) in changes){
                val m=members.getValue(id)
                require(m.method.startsWith("torrent",true)&&torrentMemberWitness(current,m)==
                    torrentMemberWitness(expected,snapshot.getValue(id))){"Descriptor member changed"}
                require(old.getValue(id).let{!it.verified&&!it.removed}){"Previously delivered or removed member cannot be changed"}
                require(destination==null||destination in receiving)
                db.insertWithOnConflict("torrent_member_choices",null,values("work_id" to current.id,"member_id" to id,
                    "witness" to torrentMemberWitness(current,m),"version" to memberVersion(m),"wanted" to (destination!=null),
                    "destination" to destination),SQLiteDatabase.CONFLICT_REPLACE)
            }
            putWork(db,current,false)
            val updated=query(db,"SELECT * FROM works WHERE id=?",listOf(current.id)){work(db,it)}.single()
            for((id,destination) in changes){
                db.update("members",values("explicit" to (destination!=null)),"work_id=? AND id=?",arrayOf(current.id,id))
                val stage=stages[id]
                val new=updated.members.first{it.id==id}
                if(stage!=null&&destination!=null){
                    db.insertWithOnConflict("stages",null,values("work_id" to current.id,"member_id" to id,
                        "version" to memberVersion(new),"path" to stage.path,"bytes" to stage.bytes,"sha" to stage.sha256),
                        SQLiteDatabase.CONFLICT_IGNORE)
                }
            }
            if(changes.isNotEmpty()){
                db.delete("claims","work_id=?",arrayOf(current.id))
                db.update("works",values("retry_at" to 0L,"error" to null),"id=?",arrayOf(current.id))
                refreshStaging(db,current.id)
            }
            val chosen=changes.filterValues{it!=null}.keys.toList()
            if(chosen.isNotEmpty())captureOwnerAcquisitionChoice(db,updated,chosen,states(db,current.id),scope)
            updated
        }
    }
    data class InspectionMember(val member:Member,val receipts:List<Receipt>,val stagedBytes:Long,val wanted:Boolean,val unavailable:Boolean)
    data class Inspection(val work:Work,val status:Status,val members:List<InspectionMember>,val previousBooks:List<Published>)
    fun inspect(id:String):Inspection?{
        val db=readableDatabase
        val w=work(id)?:return null
        val current=states(db,id)
        val account=currentBrowser()
        val receipts=query(db,"""SELECT o.*,m.id AS inspection_member FROM members m JOIN bindings b ON b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version
            JOIN objects o ON o.id=b.object_id WHERE m.work_id=? AND m.active=1 AND m.removed=0 AND o.valid=1 AND o.account=?""",
            listOf(id,account)){it.s("inspection_member") to receipt(it)}.groupBy({it.first},{it.second})
        val stages=query(db,"""SELECT s.member_id,s.bytes FROM stages s JOIN members m ON m.work_id=s.work_id AND m.id=s.member_id AND m.version=s.version
            WHERE m.work_id=? AND m.active=1""",listOf(id)){it.s("member_id") to it.n("bytes")}.toMap()
        val src=source(db,w.sourceId,w.module)
        val flags=json(src?.metadata?:"{}")
        val auto=src?.enabled==true&&(!flags.optBoolean("transient")||flags.optBoolean("autonomous"))&&
            query(db,"SELECT auto_allowed FROM works WHERE id=?",listOf(id)){it.b("auto_allowed")}.singleOrNull()==true
        val objective=src?.enabled==true&&hasActiveObjective(db,id,false)
        val control=controlAuthorized(db,id)
        val storage=auto&&storageDecision(db,w.sourceId,w.module)?.acceptable==true
        val rows=w.members.map{m->
            val state=current[m.id]
            val bound=if(state?.let{it.verified&&!it.removed}==true)receipts[m.id].orEmpty() else emptyList()
            val wanted=state?.let{!it.removed&&!it.torrentDenied&&(m.method!="torrent"||m.destinationModule!=null)&&
                (it.explicit||w.explicit||auto&&(eligible(db,w,m,false)||storage&&(m.destinationModule?:w.module)==w.module)||
                    objective&&(m.destinationModule?:w.module)!="Games"||control&&(m.destinationModule?:w.module)==w.module)}==true
            InspectionMember(m,bound,stages[m.id]?:0L,wanted,state?.removed==true||state?.verified==true&&bound.isEmpty())
        }
        return Inspection(w,status(id),rows,if(w.module=="Books")bookPredecessors(id).filter{it.receipt.account==account} else emptyList())
    }
    fun retryInspectedWork(id:String)=tx{db->
        db.update("works",values("retry_at" to 0L,"error" to null),"id=? AND removed=0",arrayOf(id))
    }
    private fun captureOwnerAcquisitionChoice(db:SQLiteDatabase,w:Work,memberIds:List<String>?,current:Map<String,MemberState>,scope:OwnerChoiceScope){
        if(w.module=="Unassigned"||w.identity.isBlank()||w.edition.isBlank()||w.members.isEmpty())return
        val asked=memberIds?:w.members.map(Member::id)
        if(asked.isEmpty()||asked.distinct().size!=asked.size||asked.any{id->current[id]?.let{!it.removed&&it.explicit}!=true})return
        val torrent=w.module=="Torrents"||w.kind=="torrent"
        if(torrent&&(memberIds==null||!w.completeInventory))return
        val catalogue=w.copy(members=w.members.map{it.copy(sha256=null)})
        // A whole-work choice requires an actual whole-work selection.
        // Every explicit partial roster is member-scoped even outside the
        // torrent receiver. Nonselected siblings remain unknown.
        val selected=if(torrent||memberIds!=null)catalogue.members.filter{it.id in asked&&(!torrent||it.destinationModule!=null)}
            .map{it as Member?}else listOf(null)
        for(member in selected){
            val descriptor=NexusDownloadV11Preference.descriptor(catalogue,member)
            val versions=(if(member==null)asked.sorted()else listOf(member.id)).map{id->id+":"+current.getValue(id).version}
            val payload=JSONObject().put("domain",descriptor.domain).put("identity",descriptor.identity).put("cohort",descriptor.cohort)
                .put("facets",JSONArray(descriptor.facets.sortedWith(compareBy({it.role},{it.key},{it.value})).map{JSONObject().put("role",it.role).put("key",it.key).put("value",it.value)}))
            // Same exact observation, scope and selected members are one
            // event, even after retry. Corrected source facts can be a new
            // explicit observation of the same scoped work (not a new vote).
            val event="acquisition-choice:"+digest("owner-ui-selection/2",scope.account,scope.authority,w.sourceId,w.identity,w.edition,w.module,
                descriptor.domain,descriptor.identity,JSONArray(versions),payload)
            db.insertWithOnConflict("owner_acquisition_choices",null,values("event_id" to event,"origin_module" to w.module,
                "descriptor" to payload.toString(),"observed_at" to System.currentTimeMillis(),"account" to scope.account,
                "authority" to scope.authority),SQLiteDatabase.CONFLICT_IGNORE)
        }
    }
    /** Deliver outside the selection transaction. Process death after
     * native admission simply retries the same immutable event ID. */
    fun drainOwnerAcquisitionChoices(module:String,stop:()->Boolean):Boolean{
        if(query(readableDatabase,"SELECT 1 FROM owner_acquisition_choices WHERE origin_module=? AND delivered=0 AND retry_at<=? AND (authority<>'' OR account<>'') LIMIT 1",
                listOf(module,System.currentTimeMillis().toString())){it.getInt(0)}.isEmpty())return false
        val scope=ownerChoiceScope()
        if(scope.authority.isBlank())return false
        data class Pending(val event:String,val descriptor:JSONObject,val stamp:Long,val account:String,val authority:String)
        val rows=query(readableDatabase,"""SELECT event_id,descriptor,observed_at,account,authority FROM owner_acquisition_choices
            WHERE origin_module=? AND delivered=0 AND retry_at<=? AND (account='' OR account=?) AND
                (authority=? OR (authority='' AND account<>'' AND account=?)) ORDER BY observed_at,event_id LIMIT 32""",
            listOf(module,System.currentTimeMillis().toString(),scope.account,scope.authority,scope.account)){
                Pending(it.s("event_id"),json(it.s("descriptor")),it.n("observed_at"),it.s("account"),it.s("authority"))}
        var completed=false
        for(row in rows){
            if(stop()||Thread.currentThread().isInterrupted)break
            if(row.account.isNotBlank()&&row.account!=currentBrowser())continue
            try{
                // A temporarily unavailable preference authority may bind
                // once, only via the same positively established account.
                // An event with neither account nor authority is retained as
                // unresolved and never silently assigned to another owner.
                if(row.authority.isBlank()){
                    if(row.account.isBlank()||row.account!=scope.account)continue
                    val bound=tx{db->
                        db.update("owner_acquisition_choices",values("authority" to scope.authority),
                            "event_id=? AND authority='' AND account=? AND delivered=0",arrayOf(row.event,row.account))
                        query(db,"SELECT authority FROM owner_acquisition_choices WHERE event_id=? AND delivered=0",listOf(row.event)){it.s("authority")}.singleOrNull()==scope.authority
                    }
                    if(!bound)continue
                }
                if(row.account.isNotBlank()&&row.account!=currentBrowser())continue
                val body=row.descriptor;val facets=body.getJSONArray("facets")
                val descriptor=NexusPersonalUnderstanding.Work(body.getString("domain"),body.getString("identity"),body.getString("cohort"),
                    List(facets.length()){i->facets.getJSONObject(i).let{NexusPersonalUnderstanding.Facet(it.getString("role"),it.getString("key"),it.getString("value"))}})
                NexusPersonalUnderstanding.recordAcquisitionChoice(app,descriptor,row.event,row.stamp,expectedAuthority=scope.authority)
                tx{db->db.update("owner_acquisition_choices",values("delivered" to true),"event_id=? AND authority=? AND account=? AND delivered=0",
                    arrayOf(row.event,scope.authority,row.account))}
                completed=true
            }catch(e:InterruptedException){Thread.currentThread().interrupt();throw e}
            catch(_:Exception){tx{db->db.update("owner_acquisition_choices",values("retry_at" to System.currentTimeMillis()+60_000L),
                "event_id=? AND delivered=0",arrayOf(row.event))}}
        }
        return completed
    }
    private fun selectInternal(db:SQLiteDatabase,workId:String,memberIds:List<String>?){
        val w=query(db,"SELECT * FROM works WHERE id=?",listOf(workId)){work(db,it)}.single()
        require(!NexusDownloadPublisherAccess.blocks(w)){"This source requires payment; use an accessible equivalent"}
        if(memberIds==null){
            db.update("works",values("explicit" to true,"removed" to false,"retry_at" to 0L),"id=?",arrayOf(workId))
            // A direct selection can override a previous work removal, but
            // an independent removed original requires deliberate restore.
            db.update("members",values("explicit" to true),"work_id=? AND active=1",arrayOf(workId))
            if(w.module=="Games")refreshGameMaintenance(db,w.copy(explicit=true))
            if(w.module in setOf("Books","Games")){
                val related=query(db,"SELECT * FROM works WHERE identity=? AND module=? AND id<>? AND auto_allowed=1",
                    listOf(w.identity,w.module,w.id)){work(db,it)}
                for(candidate in related)for(m in candidate.members)
                    db.update("members",values("eligible_auto" to eligible(db,candidate.copy(explicit=false),m,false)),
                        "work_id=? AND id=?",arrayOf(candidate.id,m.id))
            }
        }else{
            require(memberIds.isNotEmpty()&&memberIds.all{id->w.members.any{it.id==id}})
            memberIds.forEach{id->db.update("members",values("explicit" to true),"work_id=? AND id=?",arrayOf(workId,id))}
            db.update("works",values("removed" to false,"retry_at" to 0L),"id=?",arrayOf(workId))
        }
    }
    private fun userTransfer(row:Cursor)=UserTransfer(row.s("work_id"),row.s("nonce"),row.n("job_id").toInt(),
        row.s("revision"),row.s("account"),row.s("module"),row.b("held"),row.n("created"))
    private fun userTransfer(db:SQLiteDatabase,workId:String):UserTransfer?=query(db,
        "SELECT * FROM user_transfer_requests WHERE work_id=?",listOf(workId),::userTransfer).singleOrNull()
    fun userTransfer(workId:String):UserTransfer?=userTransfer(readableDatabase,workId)
    fun selectUserTransfer(workId:String,memberIds:List<String>?=null):UserTransfer?{
        val scope=ownerChoiceScope()
        return tx{db->
        selectInternal(db,workId,memberIds)
        val (w,revision)=query(db,"SELECT * FROM works WHERE id=?",listOf(workId)){work(db,it) to it.s("revision")}.single()
        val actual=states(db,workId)
        val asked=memberIds?:w.members.map(Member::id)
        val selected=asked.filter{actual[it]?.let{s->!s.removed}==true}
        captureOwnerAcquisitionChoice(db,w,memberIds,actual,scope)
        val account=currentBrowser()
        if(!w.completeInventory||w.module=="Torrents"||selected.isEmpty()||selected.size!=asked.size||account.isBlank()||selected.all{actual.getValue(it).verified})return@tx null
        val prior=userTransfer(db,workId)
        val pending=w.members.filter{it.id in selected&&!actual.getValue(it.id).verified}
        if(pending.any{it.method=="torrent"&&it.destinationModule==null})return@tx null
        // Ordinary short known-size requests do not need an extended OS
        // job. Unknown length, resumability or a substantial selection uses
        // the explicit long-transfer route; this only selects scheduling.
        val known=pending.map{it.bytes};val extent=known.filterNotNull().fold(0L){sum,n->if(Long.MAX_VALUE-sum<n)Long.MAX_VALUE else sum+n}
        if(prior==null&&known.none{it==null}&&extent<64L*1024L*1024L&&pending.size==1)return@tx null
        // Re-selecting is a new explicit gesture. Existing ordinary claims
        // finish or stop normally; only the previous exact UIDT claim is fenced.
        if(prior!=null){
            db.delete("claims","work_id=? AND worker=?",arrayOf(workId,"uidt:"+prior.nonce))
            db.delete("user_transfer_requests","work_id=?",arrayOf(workId))
        }
        val nonce=UUID.randomUUID().toString()
        var job=720_000_000+java.util.Random().nextInt(70_000_000)
        while(query(db,"SELECT job_id FROM user_transfer_requests WHERE job_id=?",listOf(job.toString())){it.n("job_id")}.isNotEmpty())
            job=720_000_000+java.util.Random().nextInt(70_000_000)
        val created=System.currentTimeMillis()
        db.insertOrThrow("user_transfer_requests",null,values("work_id" to workId,"nonce" to nonce,"job_id" to job,
            "revision" to revision,"account" to account,"module" to w.module,"created" to created))
        for(id in selected)db.insertOrThrow("user_transfer_members",null,values("nonce" to nonce,"member_id" to id,"version" to actual.getValue(id).version))
        UserTransfer(workId,nonce,job,revision,account,w.module,created=created)
        }
    }
    private fun userMembers(db:SQLiteDatabase,request:UserTransfer):Map<String,String> = query(db,
        "SELECT member_id,version FROM user_transfer_members WHERE nonce=?",listOf(request.nonce)){it.s("member_id") to it.s("version")}.toMap()
    private fun userTransferState(db:SQLiteDatabase,request:UserTransfer):UserTransferState{
        val account=currentBrowser()
        if(userTransfer(db,request.workId)!=request||request.held||account.isNotBlank()&&account!=request.account)return UserTransferState.HELD
        val w=query(db,"SELECT revision,removed FROM works WHERE id=?",listOf(request.workId)){it.s("revision") to it.b("removed")}.singleOrNull()
        if(w==null||w.second||w.first!=request.revision)return UserTransferState.HELD
        val requested=userMembers(db,request);val current=states(db,request.workId)
        if(requested.isEmpty()||requested.any{(id,version)->current[id]?.let{it.version==version&&!it.removed}!=true})return UserTransferState.HELD
        return if(requested.keys.all{current.getValue(it).verified})UserTransferState.COMPLETE else UserTransferState.READY
    }
    fun userTransferState(request:UserTransfer)=userTransferState(readableDatabase,request)
    fun userTransferNetworkEstimate(request:UserTransfer):Pair<Long,Long>?{
        val db=readableDatabase
        if(userTransfer(db,request.workId)!=request)return null
        val requested=userMembers(db,request);val current=states(db,request.workId)
        val work=work(request.workId)?:return null
        val missing=work.members.filter{m->requested[m.id]!=null&&current[m.id]?.let{it.version==requested[m.id]&&!it.verified&&!it.removed}==true}
        if(missing.isEmpty()||missing.any{it.bytes==null||it.bytes<=0L})return null
        val exact=try{missing.fold(0L){sum,m->Math.addExact(sum,checkNotNull(m.bytes))}}catch(_:ArithmeticException){return null}
        // Input source extent is known; transformed book/archives/stream
        // output extent is not. Do not invent a final upload byte count.
        val sameOutput=work.module !in setOf("Books","Cosplays","Games","3D Assets")&&missing.all{it.method=="direct"}
        return exact to if(sameOutput)exact else -1L
    }
    fun userTransferProgress(request:UserTransfer):Pair<Int,Int>?{
        val db=readableDatabase
        if(userTransfer(db,request.workId)!=request)return null
        val requested=userMembers(db,request);val current=states(db,request.workId)
        return requested.values.size to requested.count{(id,version)->current[id]?.let{it.version==version&&it.verified&&!it.removed}==true}
    }
    fun completeUserTransfer(request:UserTransfer)=tx{db->
        if(userTransferState(db,request)==UserTransferState.COMPLETE)db.delete("user_transfer_requests","work_id=? AND nonce=?",arrayOf(request.workId,request.nonce))
        Unit
    }
    fun releaseUserTransferForOrdinary(request:UserTransfer)=tx{db->
        // Only a failed initial platform scheduling request may use this
        // path, never a stopped or retried UIDT.
        db.delete("user_transfer_requests","work_id=? AND nonce=? AND held=0",arrayOf(request.workId,request.nonce));Unit
    }
    fun holdUserTransfer(request:UserTransfer)=tx{db->
        if(db.update("user_transfer_requests",values("held" to true),"work_id=? AND nonce=?",arrayOf(request.workId,request.nonce))==1){
            db.delete("claims","work_id=? AND worker=?",arrayOf(request.workId,"uidt:"+request.nonce))
            db.update("works",values("error" to "Long transfer paused; select this work again to resume"),"id=?",arrayOf(request.workId))
        };Unit
    }
    fun userTransfers():List<UserTransfer> = query(readableDatabase,"SELECT * FROM user_transfer_requests WHERE held=0",emptyList(),::userTransfer)
    fun claimUserTransfer(request:UserTransfer,leaseMs:Long):Claim?=
        tryClaim(request.module,"uidt:"+request.nonce,leaseMs,request.workId,false,emptyList(),request)
    /** Maintenance must be evidence-bound to the same exact previously
     * selected title and a verified compatible subsequent variant. */
    private fun maintained(db:SQLiteDatabase,w:Work):Boolean{
        if(w.module=="Games")return verifiedGameBase(db,w)
        return query(db,"SELECT id FROM works WHERE identity=? AND module=? AND explicit=1 AND removed=0 LIMIT 1",
            listOf(w.identity,w.module)){it.s("id")}.isNotEmpty()
    }
    fun verifiedGameBase(w:Work):Boolean=verifiedGameBase(readableDatabase,w)
    private fun verifiedGameBase(db:SQLiteDatabase,w:Work):Boolean{
        if(w.module!="Games"||!json(w.metadata).optBoolean("compatibleUpdate"))return false
        val account=currentBrowser()
        if(account.isBlank())return false
        val edition=json(w.metadata).optString("baseEdition")
        // Base selection and source ownership are both necessary. Bind to
        // actual verified originals under the current account, not same title
        // or a declared hash with no equivalent retained Library receipt.
        val bases=query(db,"SELECT * FROM works WHERE module='Games' AND edition=? AND explicit=1 AND removed=0 AND inventory=1 AND id<>?",
            listOf(edition,w.id)){work(db,it)}
        return bases.any{base->
            val actual=states(db,base.id)
            if(base.members.any{actual[it.id]?.let{state->!state.removed&&state.verified}!=true})false
            else{
                val hashes=query(db,"""SELECT m.id AS member_id,o.sha FROM members m JOIN bindings b ON b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version
                    JOIN objects o ON o.id=b.object_id WHERE m.work_id=? AND m.active=1 AND m.removed=0 AND o.valid=1 AND o.account=?""",
                    listOf(base.id,account)){it.s("member_id") to it.s("sha")}
                    .groupBy({it.first},{it.second}).mapNotNull{(id,values)->values.distinct().singleOrNull()?.let{id to it}}.toMap()
                NexusDownloadV11Specialist.matchesOwnedBase(w,base,hashes)
            }
        }
    }
    /** A verified base selection grants only exact compatible updates,
     * including independently discovered transient publishers. It never
     * registers a site, revives a disabled registered source or selects a sequel. */
    private fun allowGameUpdateSource(db:SQLiteDatabase,work:Work):Boolean{
        if(!NexusDownloadV11Specialist.gameUpdate(work)||!work.completeInventory||
            NexusDownloadPublisherAccess.blocks(work)||!verifiedGameBase(db,work))return false
        val src=source(db,work.sourceId,"Games")?:return false
        val facts=json(src.metadata)
        if(facts.optBoolean("transient")){
            if(!src.enabled||!facts.optBoolean("autonomous")){
                putSource(db,src.copy(enabled=true,metadata=facts.put("autonomous",true).put("gameMaintenanceOnly",true).toString()))
            }
            return true
        }
        return src.enabled
    }
    private fun selectedGameBaseCurrent(db:SQLiteDatabase,id:String):Boolean{
        val account=currentBrowser()
        if(account.isBlank())return false
        val base=query(db,"SELECT * FROM works WHERE id=? AND module='Games' AND explicit=1 AND inventory=1 AND removed=0",
            listOf(id)){work(db,it)}.singleOrNull()?:return false
        if(base.members.isEmpty()||NexusDownloadV11Specialist.gameUpdate(base))return false
        val owned=query(db,"""SELECT DISTINCT m.id FROM members m JOIN bindings b ON b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version
            JOIN objects o ON o.id=b.object_id WHERE m.work_id=? AND m.active=1 AND m.removed=0 AND o.account=? AND o.valid=1""",listOf(id,account)){it.s("id")}.toSet()
        return base.members.all{it.id in owned}
    }
    fun selectedGameBaseCurrent(id:String):Boolean=selectedGameBaseCurrent(readableDatabase,id)
    private fun deriveGameMaintenance(db:SQLiteDatabase,base:Work){
        if(!selectedGameBaseCurrent(db,base.id))return
        val id="game-maintenance:"+digest(base.id)
        val title=json(base.metadata).optString("gameTitle").ifBlank{base.title}
        if(title.isNotBlank()&&objective(db,id)==null)
            putObjective(db,Objective(id,"Games",title,emptyList(),"past+future",NexusDownloadV11WatchPolicy.ACTION,
                JSONObject().put("gameMaintenanceBase",base.id).toString()))
        // A selected base confers a verified related-title recommendation,
        // never a related-title selection or package acquisition grant.
        for(target in NexusDownloadV11Specialist.relatedTargets(base)){
            val related="game-related:"+digest(base.id,target.relation,target.address)
            if(objective(db,related)==null)
                putObjective(db,Objective(related,"Games",target.title,emptyList(),"past+future","recommend",
                    JSONObject().put("relatedOrigin",base.id).put("relatedAddress",target.address).put("relation",target.relation).toString()))
        }
    }
    fun seedSelectedGameMaintenance(after:Long,limit:Int=32):Long=tx{db->
        require(after>=0&&limit>0)
        val rows=query(db,"SELECT rowid,id FROM works WHERE module='Games' AND explicit=1 AND inventory=1 AND removed=0 AND rowid>? ORDER BY rowid LIMIT ?",
            listOf(after.toString(),limit.toString())){it.n("rowid") to it.s("id")}
        for((_,id) in rows)query(db,"SELECT * FROM works WHERE id=?",listOf(id)){work(db,it)}.singleOrNull()?.let{deriveGameMaintenance(db,it)}
        rows.lastOrNull()?.first?:after
    }
    private fun refreshGameMaintenance(db:SQLiteDatabase,base:Work){
        if(base.module!="Games"||NexusDownloadV11Specialist.gameUpdate(base))return
        deriveGameMaintenance(db,base)
        for(candidate in query(db,"""SELECT * FROM works WHERE module='Games' AND removed=0 AND id<>?
            AND json_valid(metadata) AND json_extract(metadata,'$.baseEdition')=?""",
            listOf(base.id,base.edition)){work(db,it)}){
            if(!NexusDownloadV11Specialist.gameUpdate(candidate))continue
            val allowed=allowGameUpdateSource(db,candidate)
            if(allowed)db.update("works",values("auto_allowed" to true),"id=?",arrayOf(candidate.id))
            db.update("members",values("eligible_auto" to allowed),"work_id=? AND active=1",arrayOf(candidate.id))
        }
    }
    private fun preference(db:SQLiteDatabase,w:Work,member:Member?=null)= json(if((w.kind=="torrent"||w.module=="Torrents")&&member!=null)member.metadata else w.metadata).let{m->
        m.optString("preferenceProjection")==NexusDownloadV11Preference.SCHEMA&&m.optBoolean("preferenceEligible")&&
            (if(m.optString("preferenceDecision")=="EXPLORATORY_ACQUIRE"||m.optBoolean("preferenceExplorationAuthorized"))
                w.module!="Torrents"&&m.optBoolean("preferenceExplorationAuthorized")&&
                    explorationChoiceCurrent(db,w,m.optString("preferenceExplorationAuthority"),currentBrowser()) else true)
    }
    private fun explorationRevision(w:Work)=digest(w.identity,w.edition,w.completeInventory,JSONArray(w.members.map(::memberVersion)))
    private fun explorationChoiceCurrent(db:SQLiteDatabase,w:Work,authority:String,account:String):Boolean{
        if(authority.isBlank()||account.isBlank())return false
        return query(db,"SELECT 1 FROM preference_exploration_selection WHERE work_id=? AND revision=? AND authority=? AND account=? LIMIT 1",
            listOf(w.id,explorationRevision(w),authority,account)){it.getInt(0)}.isNotEmpty()
    }
    private fun discretionaryExploration(db:SQLiteDatabase,w:Work):Boolean{
        if(!completeWork(w)||w.explicit||w.required||w.members.any{it.destinationModule!=null&&it.destinationModule!=w.module||it.method=="torrent"})return false
        val custom=if(w.module in NexusDownloadV11Contract.modules||w.module=="Unassigned")null else
            query(db,"SELECT policy FROM modules WHERE name=?",listOf(w.module)){it.s("policy")}.singleOrNull()
        return NexusDownloadPreferenceChoice.moduleCanExplore(w.module,w.kind,w.members.size,custom)
    }
    /** Choose one actual opportunity from this independent exploration
     * discovery page. All unselected candidates remain in the catalogue. A
     * local receipt binds the complete current roster; preference, cost,
     * source state and genuine owner corrections are rechecked at claim. */
    fun selectExploration(module:String,discovered:Set<String>):Boolean{
        if(discovered.isEmpty())return false
        val account=currentBrowser();if(account.isBlank())return false
        val mind=NexusPersonalUnderstanding.authorityState(app)
        val authority=mind.getString("knowledgeAuthority");val evidenceRevision=mind.getLong("revision")
        data class Candidate(val work:Work,val utility:Double,val choiceCohort:Boolean,val choiceSupport:Int)
        val eligible=discovered.mapNotNull{id->
            val work=work(id)?:return@mapNotNull null
            val db=readableDatabase
            if(work.module!=module||!discretionaryExploration(db,work)||
                explorationChoiceCurrent(db,work,authority,account)||hasActiveObjective(db,work.id,true)||
                !json(work.metadata).optBoolean("preferenceExploration")||states(db,id).values.any{it.removed||it.verified||it.explicit})return@mapNotNull null
            val projected=projectPreference(work);val meta=json(projected.metadata)
            if(meta.optString("preferenceProjection")!=NexusDownloadV11Preference.SCHEMA||meta.optString("preferenceDecision")!="EXPLORE")return@mapNotNull null
            val utility=meta.optDouble("preferenceExplorationPotential",Double.NaN)
            if(!utility.isFinite()||utility<=0)return@mapNotNull null
            val choice=runCatching{NexusPersonalUnderstanding.acquisitionChoiceSupport(app,NexusDownloadV11Preference.descriptor(work))}.getOrNull()
            Candidate(work,utility,choice?.optBoolean("sameSelectionCohort")==true,choice?.optInt("sampledIndependentCohorts",0)?:0)
        }.sortedWith(compareByDescending<Candidate>{it.utility}.thenByDescending{it.choiceCohort}
            .thenByDescending{it.choiceSupport}.thenBy{it.work.id})
        // Comparison-only learning may prioritize among already affordable,
        // eligible choices, but does not estimate an absolute score or add
        // a work to the eligible set. Unrankable candidates keep their
        // ordinary opportunity ordering and all existing receipt checks.
        val byId=eligible.associateBy{it.work.id}
        val order=runCatching{NexusPersonalUnderstanding.ordinalOrdering(app,
            eligible.associate{it.work.id to NexusDownloadV11Preference.descriptor(it.work)})}.getOrElse{eligible.map{it.work.id}}
        val candidates=order.mapNotNull(byId::get)
        val after=NexusPersonalUnderstanding.authorityState(app)
        if(after.getString("knowledgeAuthority")!=authority||after.getLong("revision")!=evidenceRevision||currentBrowser()!=account)return false
        for(candidate in candidates){
            val selected=tx{db->
                val w=query(db,"SELECT * FROM works WHERE id=? AND removed=0 AND auto_allowed=1",listOf(candidate.work.id)){work(db,it)}.singleOrNull()?:return@tx false
                if(w!=candidate.work||!discretionaryExploration(db,w)||!json(w.metadata).optBoolean("preferenceExploration")||
                    hasActiveObjective(db,w.id,true)||states(db,w.id).values.any{it.removed||it.verified||it.explicit}||
                    source(db,w.sourceId,w.module)?.enabled!=true||currentBrowser()!=account)return@tx false
                db.insertWithOnConflict("preference_exploration_selection",null,values("work_id" to w.id,"revision" to explorationRevision(w),
                    "account" to account,"authority" to authority,"evidence_revision" to evidenceRevision,"selected_at" to System.currentTimeMillis()),SQLiteDatabase.CONFLICT_IGNORE)>=0
            }
            if(selected){updatePreference(candidate.work.id);return true}
        }
        return false
    }
    private object CostMemo { val values=mutableMapOf<String,Pair<Long,Long?>>() }
    fun typicalOriginalBytes(module:String,memberOnly:Boolean=false):Long?{
        val account=currentBrowser()
        if(account.isBlank())return null
        val key=account+"\u0000"+module+"\u0000"+memberOnly;val now=System.currentTimeMillis()
        synchronized(CostMemo.values){CostMemo.values[key]?.takeIf{now-it.first<300000}?.let{return it.second}}
        val measured=if(memberOnly)query(readableDatabase,NexusDownloadCostEvidence.VERIFIED_MEMBER_BYTES,listOf(module,account)){it.n("bytes")}
        else query(readableDatabase,NexusDownloadCostEvidence.VERIFIED_WORKS,listOf(module,account)){it.s("id")}.mapNotNull{id->
            // SQLite SUM can overflow. Such a roster cannot establish a
            // representable cost; it is not a cheap or free work.
            runCatching{readableDatabase.rawQuery(NexusDownloadCostEvidence.VERIFIED_WORK_BYTES,arrayOf(account,account,id)).use{r->
                if(r.moveToFirst()&&!r.isNull(0))r.getLong(0)else 0L}}.getOrNull()?.takeIf{it>0}
        }
        // Cold modules can use complete, known publisher-declared catalogue
        // rosters as provisional estimates, never as verified transfer facts.
        // Compare like units even before any original has been acquired.
        val sizes=if(measured.isNotEmpty())measured else if(memberOnly){
            query(readableDatabase,NexusDownloadCostEvidence.DECLARED_MEMBER_BYTES,listOf(module)){it.n("bytes")}
        }else{
            val candidates=query(readableDatabase,"""SELECT w.id FROM works w JOIN sources s ON s.id=w.source_id AND s.module=w.module
                WHERE w.module=? AND w.inventory=1 AND w.removed=0 AND s.enabled=1 AND
                EXISTS(SELECT 1 FROM members m WHERE m.work_id=w.id AND m.active=1 AND m.removed=0) AND
                NOT EXISTS(SELECT 1 FROM members m WHERE m.work_id=w.id AND m.active=1 AND
                    (m.removed=1 OR m.bytes IS NULL OR m.bytes<=0)) ORDER BY w.changed DESC,w.id LIMIT 128""",
                listOf(module)){it.s("id")}
            candidates.mapNotNull{id->
                runCatching{readableDatabase.rawQuery("SELECT SUM(bytes) FROM members WHERE work_id=? AND active=1 AND removed=0",
                    arrayOf(id)).use{r->if(r.moveToFirst()&&!r.isNull(0))r.getLong(0)else 0L}}.getOrNull()?.takeIf{it>0}
            }
        }
        val result=sizes.sorted().let{ordered->ordered.getOrNull(ordered.size/2)}
        synchronized(CostMemo.values){CostMemo.values[key]=now to result}
        return result
    }
    fun projectPreference(w:Work):Work{
        // A retained actual whole work may have a different original SHA
        // from the catalogue's declared source bytes (e.g. assembled book).
        // Prefer only verified publication bindings matching this exact
        // active source member revision and roster.
        val db=readableDatabase
        data class PublishedIdentity(val member:String,val version:String,val digest:String,val receipt:Long)
        val account=currentBrowser()
        val rows=if(account.isBlank())emptyList()else query(db,"""SELECT DISTINCT m.id,m.version,o.sha,o.id AS object_id FROM members m JOIN bindings b ON
            b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version JOIN objects o ON o.id=b.object_id
            WHERE m.work_id=? AND o.account=? AND m.active=1 AND m.removed=0 AND o.valid=1 AND o.verified_at>0 AND b.verified_at>0""",
            listOf(w.id,account)){PublishedIdentity(it.s("id"),it.s("version"),it.s("sha"),it.n("object_id"))}
        val versions=w.members.associate{it.id to memberVersion(it)}
        val current=rows.filter{versions[it.member]==it.version}
        val byMember=current.groupBy{it.member}
        val whole=current.map{it.receipt}.distinct().singleOrNull()?.let{
            current.takeIf{w.completeInventory&&it.map(PublishedIdentity::member).toSet()==versions.keys}
                ?.map{row->row.digest}?.distinct()?.singleOrNull()
        }
        // A monitored subject increases relevance for an independently
        // preference-assessed original, not for uncredited tags or an entire catalogue.
        val receiving=(listOf(w.module)+w.members.mapNotNull{it.destinationModule}).distinct()
        val monitored=receiving.associateWith{module->objectives(module).filter{
            it.enabled&&it.action==NexusDownloadV11SubjectPolicy.MONITOR
        }}
        fun subjectRelevance(m:Member?):Boolean =
            monitored[m?.destinationModule?:w.module].orEmpty().any{o->
                NexusDownloadV11SubjectPolicy.relevance(o,m?.name?:w.title,m?.metadata?:w.metadata)
            }
        val selected=discretionaryExploration(db,w)&&explorationChoiceCurrent(db,w,NexusPersonalUnderstanding.authorityState(app).getString("knowledgeAuthority"),currentBrowser())
        return NexusDownloadV11Preference.projection(app,w,{module->typicalOriginalBytes(module)},::subjectRelevance,selected,
            typicalMember={module->typicalOriginalBytes(module,memberOnly=true)}){m->
            if(m==null)whole else byMember[m.id]?.map{it.digest}?.distinct()?.singleOrNull()
        }
    }
    fun explorationSeeds(module:String,after:String,limit:Int):List<Work>{
        require(limit>0)
        return query(readableDatabase,"""SELECT * FROM works WHERE module=? AND id>? AND removed=0
            AND inventory=1 ORDER BY id LIMIT ?""",listOf(module,after,limit.toString()),::summary)
    }
    /** Predictions run outside the write transaction. Recheck exact work
     * revision prior to committing only preference metadata, not content. */
    fun updatePreference(id:String):Boolean{
        // A concurrent source observation can change factual descriptors
        // during inference without changing its byte roster. Never treat a
        // failed compare-and-write as a current discretionary grant.
        repeat(3){
            val before=work(id)?:return false
            val projected=projectPreference(before)
            val committed=tx{db->
                val row=query(db,"SELECT * FROM works WHERE id=?",listOf(id)){work(db,it) to it.b("auto_allowed")}.singleOrNull()?:return@tx false
                if(row.first!=before)return@tx null
                val metadataChanged=projected!=before
                if(!metadataChanged&&projected.members.none{(it.destinationModule?:projected.module) !in NexusDownloadV11Contract.modules})return@tx false
                var changed=metadataChanged
                if(metadataChanged)db.update("works",values("metadata" to projected.metadata),"id=?",arrayOf(id))
                val flags=query(db,"SELECT id,eligible_auto,custom_policy_generation FROM members WHERE work_id=? AND active=1",listOf(id)){
                    it.s("id") to (it.b("eligible_auto") to it.n("custom_policy_generation"))}.toMap()
                val generations=hashMapOf<String,Long>()
                for(m in projected.members){
                    val module=m.destinationModule?:projected.module
                    val generation=generations.getOrPut(module){policyGeneration(db,module)}
                    val allowed=row.second&&eligible(db,projected.copy(explicit=false),m,false)
                    if(metadataChanged||flags[m.id]!=(allowed to generation)){
                        db.update("members",values("metadata" to m.metadata,"eligible_auto" to allowed,
                            "custom_policy_generation" to generation),"work_id=? AND id=? AND active=1",arrayOf(id,m.id))
                        changed=true
                    }
                }
                if(!changed)return@tx false
                if(metadataChanged)indexPreference(db,projected)
                fenceObjectiveClaims(db,id)
                true
            }
            if(committed!=null)return committed
        }
        throw ConcurrentModificationException("Preference descriptors changed during verification")
    }
    fun repairMediaAliasIndex(limit:Int=512):Boolean=tx{db->NexusDownloadAliasIndex.advance(db,limit)}
    /** Durable bounded catalogue cursor; no scan of Library originals. */
    fun preferenceWindow(module:String,after:String,limit:Int,dependency:String?=null,domain:String=module):List<String>{
        require(limit>0)
        // Search-only rows also carry suggestions and must be reconsidered
        // after owner corrections. Auto authority is not acquired here.
        val db=readableDatabase
        val base="""SELECT w.id FROM works w WHERE w.module=? AND w.id>? AND w.removed=0 AND w.inventory=1"""
        if(dependency==null)return query(db,base+" ORDER BY w.id LIMIT ?",listOf(module,after,limit.toString())){it.s("id")}
        // The compound primary key supports selective dependency+id range
        // reads even with a very large catalogue. No broad metadata scan.
        val range=com.ailm.android.runtime.CorePreferenceEvidence.dependencyRange(dependency)
        val exactMatches=if(range==null)query(db,"""SELECT p.work_id AS id FROM preference_dependencies p JOIN works w ON w.id=p.work_id
            WHERE p.domain=? AND p.term=? AND p.work_id>? AND w.module=? AND w.inventory=1 AND w.removed=0
            ORDER BY p.work_id LIMIT ?""",listOf(domain.lowercase(java.util.Locale.ROOT),dependency,after,module,limit.toString())){it.s("id")}
        else query(db,"""SELECT DISTINCT p.work_id AS id FROM preference_dependencies p JOIN works w ON w.id=p.work_id
            WHERE p.domain=? AND (p.term=? OR (p.term>=? AND p.term<?)) AND p.work_id>? AND w.module=? AND w.inventory=1 AND w.removed=0
            ORDER BY p.work_id LIMIT ?""",listOf(domain.lowercase(java.util.Locale.ROOT),dependency,range.first,range.second,after,module,limit.toString())){it.s("id")}
        // The rolling fallback already projects unindexed catalogue roots;
        // never FTS-match an axis key as if it were the owner's taste.
        if(range!=null)return exactMatches
        // Before all historical entries have been lazily projected, FTS
        // narrows old metadata. Fetch at most the same page width and merge
        // exact and historical keysets without hiding either predecessor.
        val exact=if(dependency.startsWith("work:"))dependency.removePrefix("work:")else dependency.removePrefix("cohort:")
        val legacyArgs=mutableListOf(module,after)
        val unindexed="w.id NOT IN (SELECT work_id FROM preference_indexed)"
        val fallback=if(exact.startsWith("sha:")&&sha(exact.removePrefix("sha:"))!=null){
            val digest=exact.removePrefix("sha:")
            legacyArgs+=listOf(digest,digest)
            """(w.id IN (SELECT work_id FROM members WHERE active=1 AND sha=?) OR
                w.id IN (SELECT a.work_id FROM observed_originals a JOIN members m ON m.work_id=a.work_id
                    AND m.id=a.member_id AND m.version=a.version WHERE m.active=1 AND a.sha=?))"""
        }else{
            val term=if(dependency.startsWith("["))runCatching{JSONArray(dependency).getString(2)}.getOrDefault("")else exact
            val tokens=Regex("[\\p{L}\\p{N}\\p{M}]+").findAll(term).map{it.value}.toList()
            if(tokens.isEmpty())return exactMatches
            legacyArgs+=tokens.joinToString(" "){ "\"$it\"" }
            "w.rowid IN (SELECT docid FROM works_search WHERE works_search MATCH ?)"
        }
        val legacy=query(db,base+" AND "+unindexed+" AND "+fallback+" ORDER BY w.id LIMIT ?",
            legacyArgs+limit.toString()){it.s("id")}
        return (exactMatches+legacy).distinct().sorted().take(limit)
    }
    private fun objectiveRevision(o:Objective)=digest(o.id,o.module,o.subject,JSONArray(o.aliases),o.scope,o.action,o.metadata,o.enabled)
    private fun objective(c:Cursor):Objective{
        val a=JSONArray(c.s("aliases"))
        return Objective(c.s("id"),c.s("module"),c.s("subject"),(0 until a.length()).map(a::getString),
            c.s("scope"),c.s("action"),c.s("metadata"),c.b("enabled"))
    }
    private fun objective(db:SQLiteDatabase,id:String):Objective?=
        query(db,"SELECT * FROM objectives WHERE id=?",listOf(id),::objective).singleOrNull()
    private fun requireCurrentObjective(db:SQLiteDatabase,o:Objective){
        require(o.enabled&&objective(db,o.id)==o){"Acquisition objective was stopped or edited"}
    }
    private fun linkObjective(db:SQLiteDatabase,workId:String,o:Objective,reference:Boolean=false){
        requireCurrentObjective(db,o)
        require((NexusDownloadV11SubjectPolicy.maintainsSelectedBook(o)||reference&&o.action=="current-reference")&&o.module!="Games"||
            o.action==NexusControlDownloadAuthority.ACTION&&workId==NexusControlDownloadAuthority.workId(o.id)&&NexusControlDownloadAuthority.current(app,o))
        require(query(db,"SELECT module FROM works WHERE id=?",listOf(workId)){it.s("module")}.single()==o.module)
        if(NexusDownloadV11SubjectPolicy.legacySelectedBook(o)){
            val exact=query(db,"SELECT identity,metadata FROM works WHERE id=?",listOf(workId)){it.s("identity") to it.s("metadata")}.single()
            require(NexusDownloadV11SubjectPolicy.linkedLegacyBook(app,o,exact.first,exact.second)){"Migrated book requires exact current destination and selected source"}
        }
        val revision=objectiveRevision(o)
        // v2 rows acquire their first exact revision upon a live association.
        db.update("objectives",values("revision" to revision),"id=? AND revision=''",arrayOf(o.id))
        db.insertWithOnConflict("objective_works",null,values("objective_id" to o.id,
            "objective_revision" to revision,"work_id" to workId),SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun attachObjective(workId:String,objective:Objective)=tx{db->linkObjective(db,workId,objective)}
    fun attachObjective(workId:String,objectiveId:String)=tx{db->linkObjective(db,workId,checkNotNull(objective(db,objectiveId)))}
    private fun controlObjective(db:SQLiteDatabase,workId:String):Objective?=query(db,
        """SELECT o.* FROM objective_works a JOIN objectives o ON o.id=a.objective_id AND o.revision=a.objective_revision
            WHERE a.work_id=? AND o.enabled=1 AND o.action='control-exact'""",listOf(workId),::objective).singleOrNull()
    private fun controlAuthorized(db:SQLiteDatabase,workId:String):Boolean=controlObjective(db,workId)?.let{
        NexusControlDownloadAuthority.workId(it.id)==workId&&NexusControlDownloadAuthority.current(app,it)
    }==true
    private fun hasActiveObjective(db:SQLiteDatabase,workId:String,referenceAllowed:Boolean=false)=query(db,
        """SELECT o.* FROM objective_works a JOIN objectives o ON o.id=a.objective_id
            AND o.revision=a.objective_revision WHERE a.work_id=? AND o.enabled=1 AND ((o.action='control-exact' OR o.action='maintain' AND o.module='Books') OR (?='yes' AND o.action='current-reference'))""",
        listOf(workId,if(referenceAllowed)"yes" else "no"),::objective).any{o->
            if(!NexusDownloadV11SubjectPolicy.legacySelectedBook(o))true
            else query(db,"SELECT identity,metadata FROM works WHERE id=?",listOf(workId)){it.s("identity") to it.s("metadata")}
                .singleOrNull()?.let{NexusDownloadV11SubjectPolicy.linkedLegacyBook(app,o,it.first,it.second)}==true
        }
    /** E03's existing native geometry input is an exact raster original,
     * not a package, catalogue preview or arbitrary remote URL. A current
     * owner-signed objective must name every part of this source identity. */
    private fun referenceMember(db:SQLiteDatabase,w:Work,memberId:String,hash:String,bytes:Long):Member?{
        if(w.module !in setOf("Artworks","Cosplays")||!w.completeInventory||w.members.size!=1||
            hash!=sha(hash)||bytes<=0L||isRemovedOriginal(hash,bytes))return null
        val m=w.members.single()
        if(m.id!=memberId||m.sha256?.lowercase()!=hash||m.bytes!=bytes||
            m.mime.lowercase() !in setOf("image/png","image/jpeg","image/webp","image/tiff","image/x-ms-bmp","image/bmp")||
            m.method.startsWith("torrent",true)||(m.destinationModule!=null&&m.destinationModule!=w.module))return null
        val source=source(db,w.sourceId,w.module)?:return null
        if(!source.enabled||states(db,w.id)[m.id]?.removed!=false)return null
        val live=query(db,"SELECT id FROM works WHERE id=? AND removed=0",listOf(w.id)){it.s("id")}.isNotEmpty()
        if(!live)return null
        return m
    }
    fun referenceCatalogueMatches(workId:String,memberId:String,sha256:String,bytes:Long):Boolean{
        val candidate=work(workId)?:return false
        return referenceMember(readableDatabase,candidate,memberId,sha256,bytes)!=null
    }
    /** A proof is scoped to the current account and exact bytes. It is an
     * owned candidate, not a fresh readback or authorization to assume that
     * an unavailable source is missing. */
    fun projectReferenceReceipt(workId:String,memberId:String,sha256:String,bytes:Long):Receipt?{
        val account=currentBrowser()
        if(account.isBlank()||sha(sha256)!=sha256||bytes<=0L||isRemovedOriginal(sha256,bytes))return null
        val registry=NexusRegistry(app)
        // The acquired exact original remains usable by the frozen native
        // project even if the historical catalogue description has changed.
        val known=registry.retainedResultIndex().use{h->
            h.readableDatabase.rawQuery("""SELECT r.account,r.path,r.fs_id,r.bytes,r.sha256,r.remote_md5
                FROM remote_locations r JOIN remote_content_proofs p ON p.account=r.account AND p.fs_id=r.fs_id
                    AND p.sha256=r.sha256 AND p.bytes=r.bytes AND p.md5=r.remote_md5
                WHERE r.account=? AND r.sha256=? AND r.bytes=? AND r.verified_at>0 AND p.verified_at>0
                ORDER BY p.verified_at DESC LIMIT 1""",arrayOf(account,sha256,bytes.toString())).use{c->
                if(c.moveToNext())Receipt(c.getString(0),c.getString(1),c.getLong(2),c.getLong(3),c.getString(4),c.getString(5)) else null
            }
        }
        if(known!=null)return known
        if(!referenceCatalogueMatches(workId,memberId,sha256,bytes))return null
        return lookupReceipts(sha256,bytes).firstOrNull{it.account==account}
    }
    private fun knownOwnedReference(hash:String,bytes:Long,account:String):Boolean{
        require(account.isNotBlank())
        if(lookupReceipts(hash,bytes).any{it.account==account})return true
        // Historic exact registrations or stale proofs are uncertainty about
        // availability, NEVER a reason to redownload. Local and external
        // device sources are checked without network I/O.
        val registry=NexusRegistry(app)
        if(registry.voiceStudySources(hash,account).any{it.length==bytes})return true
        return registry.retainedResultIndex().use{h->
            h.readableDatabase.rawQuery("""SELECT 1 FROM remote_locations WHERE account=? AND sha256=? AND bytes=?
                UNION ALL SELECT 1 FROM device_content_proofs WHERE sha256=? AND bytes=? LIMIT 1""",
                arrayOf(account,hash,bytes.toString(),hash,bytes.toString())).use{it.moveToFirst()}
        }
    }
    /** Bind only the exact frozen current native requirement. No permanent
     * subscription, multi-member acquisition or implicit need expansion. */
    fun requestProjectReference(workId:String,project:String,revision:String,detail:String):Boolean{
        if(listOf(workId,project,revision,detail).any{it.isBlank()})return false
        val account=currentBrowser().takeIf{it.isNotBlank()}?:return false
        val candidate=work(workId)?:return false
        val need=runCatching{referenceNeeded(candidate,project,revision,account)}.getOrNull()?:return false
        return tx{db->
            if(currentBrowser()!=account)return@tx false
            val row=query(db,"SELECT * FROM works WHERE id=? AND removed=0",listOf(workId)){work(db,it)}.singleOrNull()?:return@tx false
            if(row!=candidate||referenceMember(db,row,need.getString("member"),need.getString("sha256"),need.getLong("bytes"))==null)return@tx false
            val manifest=referenceRoster(row)
            val facts=JSONObject().put("project",project).put("projectRevision",revision).put("detail",detail).put("account",account)
                .put("exactWork",workId).put("roster",manifest).put("member",need.getString("member"))
                .put("sha256",need.getString("sha256")).put("bytes",need.getLong("bytes"))
            val o=Objective("reference:"+digest(project,revision,workId),row.module,row.title,emptyList(),
                "current-work","current-reference",facts.toString())
            putObjective(db,o)
            linkObjective(db,row.id,o,true)
            true
        }
    }
    private fun referenceRoster(w:Work)=digest(w.id,w.sourceId,w.identity,w.edition,JSONArray(w.members.map(::memberVersion)))
    private fun referenceNeeded(w:Work,project:String,revision:String,account:String):JSONObject?{
        check(account.isNotBlank()&&currentBrowser()==account){"Current Library account is temporarily unavailable"}
        val required=NexusOriginalInitiative.exactReferenceNeed(app,project,revision,w.id)?:return null
        if(required.optString("work")!=w.id)return null
        val hash=required.optString("sha256")
        val bytes=required.optLong("bytes",-1)
        if(referenceMember(readableDatabase,w,required.optString("member"),hash,bytes)==null)return null
        val owned=knownOwnedReference(hash,bytes,account)
        check(currentBrowser()==account){"Current Library account changed during reference consultation"}
        if(!NexusDownloadPreferenceChoice.projectNeedsOriginal(NexusDownloadPreferenceChoice.ReferenceNeed(
                project,revision,required.optString("member"),w.id,active=true,required=true,ownedAlternative=owned)))return null
        return required
    }
    /** Return the exact checked objective definitions, rather than a work
     * ID authorization bit that could accidentally authorize a different
     * newly registered need for the same work after the check. */
    private fun recheckCurrentReferences(module:String):Map<String,List<Objective>>{
        val allowed=linkedMapOf<String,List<Objective>>()
        val account=currentBrowser()
        val pending=objectives(module).filter{it.enabled&&it.action=="current-reference"}
            .groupBy{json(it.metadata).optString("exactWork")}
        for((id,requirements)in pending){
            val candidate=work(id)
            val justified=mutableListOf<Objective>()
            for(o in requirements){
                val facts=json(o.metadata)
                // A former unbound or differently bound objective remains
                // pending but cannot authorize a transfer for this account.
                if(account.isBlank()||facts.optString("account")!=account)continue
                val valid=runCatching{candidate!=null&&candidate.completeInventory&&facts.optString("detail").isNotBlank()&&
                    referenceRoster(candidate)==facts.optString("roster")&&
                    referenceNeeded(candidate,facts.optString("project"),facts.optString("projectRevision"),account)?.let{need->
                        need.optString("member")==facts.optString("member")&&need.optString("sha256")==facts.optString("sha256")&&
                            need.optLong("bytes",-1)==facts.optLong("bytes",-2)
                    }==true}.getOrNull()
                if(valid==true&&objectiveCurrent(o))justified.add(o)
                else if(valid==false&&currentBrowser()==account)completeObjective(o)
                // Transient authority/readback failure remains a pending
                // need, but cannot independently justify byte acquisition.
            }
            if(justified.isNotEmpty())allowed[id]=justified
            else tx{db->fenceObjectiveClaims(db,id,false)}
        }
        return allowed
    }
    private fun referenceAdmissionCurrent(db:SQLiteDatabase,w:Work,witnesses:List<Objective>):Boolean{
        val account=currentBrowser()
        if(witnesses.isEmpty()||account.isBlank())return false
        val roster=referenceRoster(w)
        return witnesses.any{o->
            val facts=json(o.metadata)
            facts.optString("exactWork")==w.id&&facts.optString("account")==account&&facts.optString("roster")==roster&&
                o.enabled&&o.action=="current-reference"&&objective(db,o.id)==o&&
                query(db,"SELECT work_id FROM objective_works WHERE objective_id=? AND objective_revision=? AND work_id=?",
                    listOf(o.id,objectiveRevision(o),w.id)){it.s("work_id")}.singleOrNull()==w.id
        }
    }
    fun activeObjectives(workId:String):List<String> = query(readableDatabase,
        """SELECT a.objective_id FROM objective_works a JOIN objectives o ON o.id=a.objective_id
            AND o.revision=a.objective_revision WHERE a.work_id=? AND o.enabled=1 ORDER BY a.objective_id""",
        listOf(workId)){it.s("objective_id")}
    private fun eligible(db:SQLiteDatabase,w:Work,m:Member,explicit:Boolean,preferenceCurrent:Boolean=true):Boolean{
        if(NexusDownloadPublisherAccess.blocks(w))return false
        if(torrentChoice(db,w,m)?.wanted==false)return false
        if(m.method=="torrent"&&m.destinationModule==null)return false
        val module=m.destinationModule?:w.module
        if(explicit||w.explicit)return true
        if(w.module in setOf("Porn","Hentai")&&!completeWork(w))return false
        if(module=="Games")return w.module=="Games"&&maintained(db,w)
        return when(module){
            "Artworks"-> w.followed||w.required||json(w.metadata).optBoolean("platformRecommendation")
            "Cosplays"->true
            "Porn","Hentai"->w.required||(preferenceCurrent&&preference(db,w,m))
            "Books"->w.required||maintained(db,w)||(preferenceCurrent&&preference(db,w,m))
            "Audio"->!w.kind.equals("audiobook",true)&&preferenceCurrent&&preference(db,w,m)
            "3D Assets"->preferenceCurrent&&preference(db,w,m) // collection authority is separately revision-bound to actual storageDecision
            "Torrents"->false
            else->when(query(db,"SELECT policy FROM modules WHERE name=?",listOf(module)){it.s("policy")}.singleOrNull()){
                "exhaustive"->true;"preference","storage-aware"->preferenceCurrent&&preference(db,w,m)
                else->false
            }
        }
    }

    private data class MemberState(val id:String,val version:String,val explicit:Boolean,val removed:Boolean,val verified:Boolean,
                                   val torrentDenied:Boolean)
    private fun states(db:SQLiteDatabase,id:String):Map<String,MemberState> = query(db,
        """SELECT m.id,m.version,m.explicit,m.removed,
            CASE WHEN EXISTS(SELECT 1 FROM bindings b WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version)
                AND NOT EXISTS(SELECT 1 FROM bindings b JOIN objects o ON o.id=b.object_id
                    WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version AND o.valid=0)
                THEN 1 ELSE 0 END AS verified,
            CASE WHEN r.sha IS NOT NULL THEN 1 ELSE 0 END AS removed_exact,
            CASE WHEN ${torrentChoiceAllowedSql} THEN 0 ELSE 1 END AS torrent_denied
            FROM members m LEFT JOIN observed_originals a ON a.work_id=m.work_id AND a.member_id=m.id AND a.version=m.version
            LEFT JOIN removed_originals r ON r.sha=COALESCE(m.sha,a.sha) AND r.bytes=COALESCE(m.bytes,a.bytes)
            WHERE m.work_id=? AND m.active=1""",listOf(id)){
        MemberState(it.s("id"),it.s("version"),it.b("explicit"),it.b("removed")||it.b("removed_exact"),it.b("verified"),it.b("torrent_denied"))
    }.associateBy{it.id}
    private data class WorkStatus(val removed:Boolean,val complete:Boolean,val error:String?,val retryAt:Long,val staged:Long,val explicit:Boolean)
    fun status(workId:String):Status{
        val db=readableDatabase
        val w=query(db,"SELECT removed,inventory,error,retry_at,staged_bytes,explicit FROM works WHERE id=?",listOf(workId)){
            WorkStatus(it.b("removed"),it.b("inventory"),it.optional("error"),it.n("retry_at"),it.n("staged_bytes"),it.b("explicit"))
        }.singleOrNull()?:return Status("unknown",0,0)
        val states=states(db,workId)
        val verified=states.values.count{it.verified&&!it.removed}
        val live=query(db,"SELECT token FROM claims WHERE work_id=? AND expires>? ",listOf(workId,System.currentTimeMillis().toString())){it.s("token")}.isNotEmpty()
        val state=when{
            w.removed->"removed"
            live->"in-progress"
            w.complete&&states.isNotEmpty()&&verified==states.size->"complete"
            verified>0->"partial"
            states.values.any{it.removed}->"removed"
            else->"missing"
        }
        val selected=states.values.filter{!it.torrentDenied&&(it.explicit||w.explicit)}
        val selectedVerified=selected.count{it.verified&&!it.removed}
        val outcome=query(db,"""SELECT disposition,path FROM edition_retirement_outcomes WHERE (disposition='location-unavailable-cause-unverified' OR path='')
            AND (work_id=? OR prior_work_id=?) ORDER BY observed_at DESC LIMIT 1""",listOf(workId,workId)){it.s("disposition") to it.s("path")}.singleOrNull()
        val notice=when{outcome?.first=="location-unavailable-cause-unverified"->"Earlier edition unavailable at its verified location; deletion not confirmed. Replacement retained."
            outcome?.second==""->"Earlier edition superseded; its historical deletion location could not be rechecked. Replacement retained."
            else->null}
        return Status(state,states.size,verified,w.error?:notice,w.retryAt,w.staged,w.complete,
            selected.size,selectedVerified,selected.isNotEmpty()&&selectedVerified==selected.size)
    }

    private fun expire(db:SQLiteDatabase,now:Long){db.delete("claims","expires<=?",arrayOf(now.toString()))}
    fun claim(module:String,worker:String,leaseMs:Long):Claim?{
        require(worker.isNotBlank()&&leaseMs>0)
        val currentRefs=recheckCurrentReferences(module)
        val now=System.currentTimeMillis()
        tx{db->expire(db,now)}
        // Discover candidate IDs outside the shared write transaction.
        // Each candidate is then rechecked and claimed by one short CAS.
        val sql="""SELECT w.id FROM works w JOIN sources s ON s.id=w.source_id AND s.module=w.module
            LEFT JOIN claims c ON c.work_id=w.id WHERE w.module=? AND w.removed=0 AND w.retry_at<=? AND c.token IS NULL
            AND NOT EXISTS(SELECT 1 FROM claims cc WHERE cc.identity=w.identity AND cc.edition=w.edition AND cc.module=w.module)
            AND NOT EXISTS(SELECT 1 FROM user_transfer_requests u WHERE u.work_id=w.id)
            AND EXISTS(SELECT 1 FROM members m WHERE m.work_id=w.id AND m.active=1 AND m.removed=0
                AND ${torrentChoiceAllowedSql}
                AND (w.explicit=1 OR m.explicit=1 OR EXISTS(SELECT 1 FROM objective_works ca JOIN objectives co ON co.id=ca.objective_id
                    AND co.revision=ca.objective_revision WHERE ca.work_id=w.id AND co.enabled=1 AND co.action='control-exact') OR (s.enabled=1 AND (
                    (w.auto_allowed=1 AND ${effectiveAutomaticMemberSql})
                    OR (COALESCE(m.destination,w.module)<>'Games' AND EXISTS(
                        SELECT 1 FROM objective_works a JOIN objectives o ON o.id=a.objective_id
                        AND o.revision=a.objective_revision WHERE a.work_id=w.id AND o.enabled=1 AND (o.action='current-reference' OR o.action='maintain' AND o.module='Books'))))))
                AND NOT EXISTS(SELECT 1 FROM removed_originals r WHERE
                    (r.sha=m.sha AND r.bytes=m.bytes) OR EXISTS(SELECT 1 FROM observed_originals a
                      WHERE a.work_id=m.work_id AND a.member_id=m.id AND a.version=m.version AND a.sha=r.sha AND a.bytes=r.bytes))
                AND (NOT EXISTS(SELECT 1 FROM bindings b WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version)
                    OR EXISTS(SELECT 1 FROM bindings b JOIN objects o ON o.id=b.object_id
                        WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version AND o.valid=0)))
            ORDER BY CASE WHEN w.explicit=1 OR EXISTS(SELECT 1 FROM members chosen
                WHERE chosen.work_id=w.id AND chosen.active=1 AND chosen.explicit=1 AND chosen.removed=0)
                THEN 1 ELSE 0 END DESC,
            CASE WHEN EXISTS(SELECT 1 FROM content_elections e WHERE e.work_id=w.id AND e.started=1) THEN 1 ELSE 0 END DESC,
            w.staged_bytes DESC,w.required DESC,w.changed,w.id LIMIT ? OFFSET ?"""
        var offset=0
        while(true){
            val candidates=query(readableDatabase,sql,listOf(module,now.toString(),currentBrowser(),"32",offset.toString())){it.s("id")}
            if(candidates.isEmpty())return null
            var changed=false
            for(id in candidates){
                val projected=runCatching{updatePreference(id)}
                if(projected.getOrDefault(false))changed=true
                val claim=tryClaim(module,worker,leaseMs,id,projected.isSuccess,currentRefs[id].orEmpty())
                if(claim!=null){
                    runCatching{forecastUse(claim,id in currentRefs)}
                    return claim
                }
            }
            if(changed){offset=0;continue}
            if(candidates.size<32)return null
            offset=Math.addExact(offset,candidates.size)
        }
    }
    /** A local-only Books preparation candidate has every current original
     * durably staged. It is never a new retrieval request or a remote
     * publication reservation. An exact complete explicit reservation may
     * lend its existing nonce to the local operation without changing it.
     * Current-reference-only and Control-only requests remain separate. */
    private fun exactStagedBook(db:SQLiteDatabase,id:String):Boolean=query(db,"""SELECT w.id FROM works w
        WHERE w.id=? AND w.module='Books' AND w.inventory=1 AND w.removed=0
        AND EXISTS(SELECT 1 FROM members m WHERE m.work_id=w.id AND m.active=1 AND m.removed=0)
        AND NOT EXISTS(SELECT 1 FROM members m WHERE m.work_id=w.id AND m.active=1 AND
            (m.removed=1 OR NOT EXISTS(SELECT 1 FROM stages s WHERE s.work_id=m.work_id AND s.member_id=m.id AND s.version=m.version
                AND s.bytes>0 AND NOT EXISTS(SELECT 1 FROM removed_originals r WHERE r.sha=s.sha AND r.bytes=s.bytes))))
        AND EXISTS(SELECT 1 FROM members m WHERE m.work_id=w.id AND m.active=1 AND m.removed=0 AND
            NOT EXISTS(SELECT 1 FROM bindings b JOIN objects o ON o.id=b.object_id WHERE b.work_id=m.work_id
                AND b.member_id=m.id AND b.version=m.version AND o.valid=1))""",listOf(id)){it.s("id")}.isNotEmpty()
    private fun stagedBookCandidates(offset:Int,includeDeferred:Boolean):List<String>{
        val now=System.currentTimeMillis()
        val sql="""SELECT w.id FROM works w JOIN sources src ON src.id=w.source_id AND src.module=w.module
            WHERE w.module='Books' AND w.inventory=1 AND w.removed=0
            AND (NOT EXISTS(SELECT 1 FROM user_transfer_requests u WHERE u.work_id=w.id)
                OR EXISTS(SELECT 1 FROM user_transfer_requests u WHERE u.work_id=w.id AND u.held=0
                    AND u.revision=w.revision AND u.account=? AND u.account<>''
                    AND NOT EXISTS(SELECT 1 FROM members m WHERE m.work_id=w.id AND m.active=1 AND
                        NOT EXISTS(SELECT 1 FROM user_transfer_members um WHERE um.nonce=u.nonce
                            AND um.member_id=m.id AND um.version=m.version))
                    AND NOT EXISTS(SELECT 1 FROM user_transfer_members um WHERE um.nonce=u.nonce AND
                        NOT EXISTS(SELECT 1 FROM members m WHERE m.work_id=w.id AND m.active=1 AND m.removed=0
                            AND m.id=um.member_id AND m.version=um.version))))
            AND (w.explicit=1 OR EXISTS(SELECT 1 FROM members m WHERE m.work_id=w.id AND m.active=1 AND m.removed=0 AND m.explicit=1)
                OR (src.enabled=1 AND (w.auto_allowed=1 OR EXISTS(SELECT 1 FROM objective_works a JOIN objectives o ON o.id=a.objective_id
                    AND o.revision=a.objective_revision WHERE a.work_id=w.id AND o.enabled=1 AND o.action='maintain' AND o.module='Books'))))
            AND EXISTS(SELECT 1 FROM members m WHERE m.work_id=w.id AND m.active=1 AND m.removed=0)
            AND NOT EXISTS(SELECT 1 FROM members m WHERE m.work_id=w.id AND m.active=1 AND
                (m.removed=1 OR NOT EXISTS(SELECT 1 FROM stages s WHERE s.work_id=m.work_id AND s.member_id=m.id
                    AND s.version=m.version AND s.bytes>0 AND NOT EXISTS(SELECT 1 FROM removed_originals r WHERE r.sha=s.sha AND r.bytes=s.bytes))))
            AND EXISTS(SELECT 1 FROM members m WHERE m.work_id=w.id AND m.active=1 AND m.removed=0 AND
                NOT EXISTS(SELECT 1 FROM bindings b JOIN objects o ON o.id=b.object_id WHERE b.work_id=m.work_id
                    AND b.member_id=m.id AND b.version=m.version AND o.valid=1))
            AND ((?=1 AND (w.retry_at>? OR EXISTS(SELECT 1 FROM claims c WHERE c.work_id=w.id AND c.expires>?)))
                OR (?=0 AND w.retry_at<=? AND NOT EXISTS(SELECT 1 FROM claims c WHERE c.work_id=w.id AND c.expires>?)))
            ORDER BY w.retry_at,w.changed,w.id LIMIT 32 OFFSET ?"""
        val db=readableDatabase
        val flag=if(includeDeferred)"1"else "0"
        return query(db,sql,listOf(currentBrowser(),flag,now.toString(),now.toString(),flag,now.toString(),now.toString(),offset.toString())){it.s("id")}
    }
    fun stagedBookSources(workId:String):Map<String,Stage> = query(readableDatabase,
        """SELECT s.member_id,s.path,s.bytes,s.sha FROM stages s JOIN members m ON m.work_id=s.work_id
            AND m.id=s.member_id AND m.version=s.version JOIN works w ON w.id=m.work_id
            WHERE w.id=? AND w.module='Books' AND w.inventory=1 AND w.removed=0 AND m.active=1 AND m.removed=0""",
        listOf(workId)){it.s("member_id") to Stage(it.s("path"),it.n("bytes"),it.s("sha"))}.toMap()
    fun hasStagedBookPreparation(skip:(Work)->Boolean,includeReady:Boolean=false):Boolean{
        for(deferred in if(includeReady)listOf(true,false)else listOf(true)){
            var offset=0
            while(true){
                val rows=stagedBookCandidates(offset,deferred)
                if(rows.any{id->work(id)?.let{!skip(it)}==true})return true
                if(rows.size<32)break
                offset=Math.addExact(offset,rows.size)
            }
        }
        return false
    }
    fun claimStagedBookPreparation(worker:String,leaseMs:Long,skip:(Work)->Boolean):Claim?{
        require(worker.isNotBlank()&&leaseMs>0)
        tx{db->expire(db,System.currentTimeMillis())}
        var offset=0
        while(true){
            val rows=stagedBookCandidates(offset,false)
            var changed=false
            for(id in rows){
                val work=work(id)?:continue
                if(skip(work))continue
                val request=userTransfer(work.id)
                // Keep the platform reservation and its cancellation
                // fencing. No ordinary local worker may steal a UIDT,
                // including a held request or a partial selection.
                if(request!=null&&(request.account!=currentBrowser()||
                        userTransferState(request)!=UserTransferState.READY))continue
                val projected=if(request==null)runCatching{updatePreference(work.id)}else Result.success(false)
                if(projected.getOrDefault(false))changed=true
                val claim=tryClaim("Books",if(request==null)worker else "uidt:"+request.nonce,leaseMs,work.id,
                    projected.isSuccess,emptyList(),request,stagedBookOnly=true)
                if(claim!=null)return claim
            }
            if(changed){offset=0;continue}
            if(rows.size<32)return null
            offset=Math.addExact(offset,rows.size)
        }
    }
    private fun forecastUse(claim:Claim,referenceAllowed:Boolean){
        val db=readableDatabase;val w=claim.work;val state=states(db,w.id)
        val objective=hasActiveObjective(db,w.id,referenceAllowed)
        val storage=storageDecision(db,w.sourceId,w.module)?.acceptable==true
        val discretionary=w.members.filter{m->state[m.id]?.let{!it.explicit}==true&&!w.explicit&&
            !objective&&!(storage&&(m.destinationModule?:w.module)==w.module)&&!eligible(db,w,m,false,false)&&preference(db,w,m)}
        if(discretionary.isEmpty())return
        // Ordinary multi-member work has one whole-work judgement. Torrent
        // members have independent receiving scopes and item forecasts.
        if(w.module=="Torrents"||w.kind=="torrent")
            NexusDownloadV11Preference.recordUsed(app,w.copy(members=discretionary))
        else if(discretionary.size==w.members.size)
            NexusDownloadV11Preference.recordUsed(app,w)
    }
    private fun tryClaim(module:String,worker:String,leaseMs:Long,id:String,preferenceCurrent:Boolean,referenceWitnesses:List<Objective>,
                         user:UserTransfer?=null,stagedBookOnly:Boolean=false):Claim?=tx{db->
            if(user==null&&userTransfer(db,id)!=null||user!=null&&userTransferState(db,user)!=UserTransferState.READY)return@tx null
            val now=System.currentTimeMillis()
            expire(db,now)
            val (w,revision)=query(db,"""SELECT w.* FROM works w LEFT JOIN claims c ON c.work_id=w.id
                WHERE w.id=? AND w.module=? AND w.removed=0 AND w.retry_at<=? AND c.token IS NULL""",
                listOf(id,module,now.toString())){work(db,it) to it.s("revision")}.singleOrNull()?:return@tx null
            if(NexusDownloadPublisherAccess.blocks(w))return@tx null
            // Explicit selection does not override package compatibility.
            // Don't retrieve a patch/DLC after its selected exact base was
            // removed, superseded or lost its current account receipt.
            if(w.module=="Games"&&NexusDownloadV11Specialist.gameUpdate(w)&&!verifiedGameBase(db,w))return@tx null
            val referenceAllowed=referenceAdmissionCurrent(db,w,referenceWitnesses)
            val current=states(db,w.id)
            val src=query(db,"SELECT * FROM sources WHERE id=? AND module=?",listOf(w.sourceId,w.module),::source).single()
            val flags=json(src.metadata)
            val auto=src.enabled&&(!flags.optBoolean("transient")||flags.optBoolean("autonomous"))&&
                query(db,"SELECT auto_allowed FROM works WHERE id=?",listOf(w.id)){it.b("auto_allowed")}.single()
            val objectiveActive=src.enabled&&hasActiveObjective(db,w.id,referenceAllowed)
            val control=controlAuthorized(db,w.id)
            val storageAllowed=auto&&storageDecision(db,w.sourceId,w.module)?.acceptable==true
            val requested=user?.let{userMembers(db,it)}
            val allowed=w.members.filter{m->current[m.id]?.let{
                (m.method!="torrent"||m.destinationModule!=null)&&!it.removed&&!it.torrentDenied&&(if(requested!=null)
                    requested[m.id]==it.version&&(it.explicit||w.explicit) else it.explicit||w.explicit||
                    auto&&(eligible(db,w,m,false,preferenceCurrent)||storageAllowed&&(m.destinationModule?:w.module)==w.module)||
                    objectiveActive&&(m.destinationModule?:w.module)!="Games"||control&&(m.destinationModule?:w.module)==w.module)
            }==true}
            val missing=allowed.filter{current.getValue(it.id).verified.not()}
            if(missing.isEmpty())return@tx null
            val joined=query(db,"SELECT token FROM claims WHERE identity=? AND edition=? AND module=?",listOf(w.identity,w.edition,w.module)){it.s("token")}
            if(joined.isNotEmpty())return@tx null
            // Content arbitration occurs only immediately before retrieval,
            // after exact compatible cloud reuse has been attempted. Merely
            // cataloguing a known digest must not hold unrelated members in
            // another work, or block an already-owned placement.
            val claimable=allowed
            // A one-shot current reference must not turn its downstream
            // book relationships into recurring acquisition objectives.
            // Independent approval/maintenance retains its ordinary rules.
            val ordinaryObjective=src.enabled&&hasActiveObjective(db,w.id,false)
            val referenceOnly=referenceAllowed&&missing.any{m->
                !w.explicit&&!current.getValue(m.id).explicit&&
                    !(auto&&(eligible(db,w,m,false,preferenceCurrent)||storageAllowed&&(m.destinationModule?:w.module)==w.module))&&
                    !(ordinaryObjective&&(m.destinationModule?:w.module)!="Games")
            }
            val controlOnly=user==null&&control&&!w.explicit&&claimable.any{!current.getValue(it.id).explicit}
            if(stagedBookOnly&&(referenceOnly||controlOnly||claimable.size!=w.members.size||!exactStagedBook(db,w.id)||
                user!=null&&(user.account!=currentBrowser()||requested?.size!=w.members.size||
                    claimable.any{m->requested?.get(m.id)!=current.getValue(m.id).version})))return@tx null
            val token=UUID.randomUUID().toString();val expiry=Math.addExact(now,leaseMs)
            db.insertOrThrow("claims",null,values("work_id" to w.id,"token" to token,"worker" to worker,
                "module" to module,"revision" to revision,"expires" to expiry,"identity" to w.identity,"edition" to w.edition))
            for(m in claimable){
                db.insertOrThrow("claim_members",null,values("token" to token,"member_id" to m.id,
                    "version" to current.getValue(m.id).version,"sha" to sha(m.sha256),"bytes" to m.bytes))
            }
            Claim(w.copy(members=claimable,completeInventory=w.completeInventory&&claimable.size==w.members.size),src,token,expiry,referenceOnly,controlOnly,user?.nonce)
    }
    private fun isCurrent(db:SQLiteDatabase,c:Claim):Boolean=
        query(db,"""SELECT c.token FROM claims c JOIN works w ON w.id=c.work_id
            WHERE c.work_id=? AND c.token=? AND c.expires>? AND c.revision=w.revision AND w.removed=0""",
            listOf(c.work.id,c.token,System.currentTimeMillis().toString())){it.s("token")}.isNotEmpty()&&
            (c.userTransfer==null||userTransfer(db,c.work.id)?.let{it.nonce==c.userTransfer&&!it.held&&it.account==currentBrowser()}==true)&&
            (!c.controlOnly||controlObjective(db,c.work.id)?.let{NexusControlDownloadAuthority.facts(it).getString("account")==currentBrowser()}==true)
    fun isCurrent(claim:Claim)=isCurrent(readableDatabase,claim)
    fun refreshClaimAuthority(claim:Claim,recheckPreference:Boolean=true):Boolean {
        val projection=runCatching{if(recheckPreference)updatePreference(claim.work.id)else false}
        val references=recheckCurrentReferences(claim.work.module)
        tx{db->
            val current=query(db,"SELECT * FROM works WHERE id=? AND removed=0",listOf(claim.work.id)){work(db,it)}.singleOrNull()
            val referenceAllowed=current?.let{referenceAdmissionCurrent(db,it,references[claim.work.id].orEmpty())}==true
            fenceObjectiveClaims(db,claim.work.id,referenceAllowed)
            if(claim.work.module=="Games"&&NexusDownloadV11Specialist.gameUpdate(claim.work)&&
                (current==null||!verifiedGameBase(db,current)))
                db.delete("claims","token=?",arrayOf(claim.token))
            if(claim.controlOnly&&!controlAuthorized(db,claim.work.id))db.delete("claims","token=?",arrayOf(claim.token))
            if(projection.isFailure&&isCurrent(db,claim)){
                if(current==null)return@tx
                val state=states(db,current.id)
                val objective=hasActiveObjective(db,current.id,referenceAllowed)
                val storage=storageDecision(db,current.sourceId,current.module)?.acceptable==true
                if(claim.work.members.any{m->state[m.id]?.let{!it.explicit}==true&&!current.explicit&&!objective&&
                    !(storage&&(m.destinationModule?:current.module)==current.module)&&!eligible(db,current,m,false,false)})
                    db.delete("claims","token=?",arrayOf(claim.token))
            }
        }
        return isCurrent(claim)
    }
    fun renew(claim:Claim,leaseMs:Long):Boolean=tx{db->
        require(leaseMs>0);if(!isCurrent(db,claim))false else
            db.update("claims",values("expires" to Math.addExact(System.currentTimeMillis(),leaseMs)),"token=?",arrayOf(claim.token))==1
    }
    fun release(claim:Claim,retryAt:Long=0,error:String?=null)=tx{db->
        if(isCurrent(db,claim)){
            db.update("works",values("retry_at" to retryAt,"error" to error),"id=?",arrayOf(claim.work.id))
            db.delete("claims","token=?",arrayOf(claim.token))
        }
        Unit
    }
    fun memberReceipt(workId:String,memberId:String):Receipt?=memberReceipts(workId,memberId).singleOrNull()
    fun memberReceipts(workId:String,memberId:String):List<Receipt> {
        val db=readableDatabase
        if(states(db,workId)[memberId]?.let{it.verified&&!it.removed}!=true)return emptyList()
        return query(db,"""SELECT o.* FROM members m JOIN bindings b ON b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version
            JOIN objects o ON o.id=b.object_id WHERE m.work_id=? AND m.id=? AND m.active=1 AND m.removed=0 AND o.valid=1
            ORDER BY o.id""",listOf(workId,memberId),::receipt)
    }
    fun memberReceiptMetadata(workId:String,memberId:String):String?=query(readableDatabase,
        """SELECT COALESCE(p.metadata,b.metadata) AS metadata FROM members m JOIN bindings b ON b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version
            JOIN objects o ON o.id=b.object_id LEFT JOIN book_packages p ON p.work_id=b.work_id AND p.object_id=b.object_id WHERE m.work_id=? AND m.id=? AND m.active=1 AND m.removed=0 AND o.valid=1""",
        listOf(workId,memberId)){it.s("metadata")}.singleOrNull()
    fun previousMemberReceipt(workId:String,memberId:String):Receipt?=query(readableDatabase,
        """SELECT o.* FROM bindings b JOIN objects o ON o.id=b.object_id
            WHERE b.work_id=? AND b.member_id=? AND o.valid=1 ORDER BY b.verified_at DESC LIMIT 1""",
        listOf(workId,memberId),::receipt).singleOrNull()
    fun previousMemberReceiptMetadata(workId:String,memberId:String):String?=query(readableDatabase,
        """SELECT COALESCE(p.metadata,b.metadata) AS metadata FROM bindings b JOIN objects o ON o.id=b.object_id
            LEFT JOIN book_packages p ON p.work_id=b.work_id AND p.object_id=b.object_id
            WHERE b.work_id=? AND b.member_id=? AND o.valid=1 ORDER BY b.verified_at DESC LIMIT 1""",
        listOf(workId,memberId)){it.s("metadata")}.singleOrNull()
    /** Exact verified physical originals may serve multiple logical modules.
     * Caller still checks current account and destination compatibility. */
    fun lookupReceipts(sha256:String,bytes:Long):List<Receipt>{
        val hash=sha(sha256)?:return emptyList()
        if(isRemovedOriginal(hash,bytes))return emptyList()
        return query(readableDatabase,"SELECT o.* FROM objects o WHERE o.sha=? AND o.bytes=? AND o.valid=1 AND NOT EXISTS(SELECT 1 FROM book_retirement_reservations r WHERE r.object_id=o.id) AND NOT EXISTS(SELECT 1 FROM media_retirement_reservations r WHERE r.object_id=o.id) AND NOT EXISTS(SELECT 1 FROM episode_source_retirements r WHERE r.object_id=o.id) ORDER BY o.verified_at DESC",
            listOf(hash,bytes.toString()),::receipt)
    }
    /** Source-declared or actually observed exact original bytes for this
     * exact live member revision. No filename or incomplete digest guess. */
    fun knownOriginal(claim:Claim,memberId:String):Pair<String,Long>?{
        val db=readableDatabase
        if(!isCurrent(db,claim))return null
        return knownOriginal(db,claim,memberId)
    }
    private fun knownOriginal(db:SQLiteDatabase,claim:Claim,memberId:String):Pair<String,Long>? =
        query(db,"""SELECT COALESCE(a.sha,m.sha) AS sha,COALESCE(a.bytes,m.bytes) AS bytes
            FROM claim_members m JOIN claims c ON c.token=m.token
            LEFT JOIN observed_originals a ON a.work_id=c.work_id AND a.member_id=m.member_id AND a.version=m.version
            WHERE m.token=? AND m.member_id=?""",listOf(claim.token,memberId)){
            val hash=sha(it.optional("sha"));val bytes=it.number("bytes")
            if(hash!=null&&bytes!=null&&bytes>0L)hash to bytes else null
        }.singleOrNull()
    sealed interface RetrievalDecision {
        data object Unidentified:RetrievalDecision
        data object Elected:RetrievalDecision
        data object Pending:RetrievalDecision
        data class VerifiedStage(val stage:Stage):RetrievalDecision
    }
    /** The caller already checked its own verified stage and compatible
     * cloud receipts. Reserve actual known content for a short live work
     * lease, not an entire catalogue work or the downloader as a whole.
     * Same-work staged sources may supply another position only after the
     * caller independently checks the path, digest and extent. */
    fun electRetrieval(claim:Claim,memberId:String,account:String,ignoreSibling:Boolean=false):RetrievalDecision=tx{db->
        require(account.isNotBlank())
        if(!isCurrent(db,claim))return@tx RetrievalDecision.Pending
        require(claim.work.members.any{it.id==memberId})
        val (hash,bytes)=knownOriginal(db,claim,memberId)?:return@tx RetrievalDecision.Unidentified
        if(query(db,"SELECT sha FROM removed_originals WHERE sha=? AND bytes=?",listOf(hash,bytes.toString())){it.s("sha")}.isNotEmpty())
            return@tx RetrievalDecision.Pending
        val sibling=if(ignoreSibling)null else query(db,"""SELECT s.* FROM stages s JOIN members m ON m.work_id=s.work_id AND m.id=s.member_id AND m.version=s.version
            WHERE s.work_id=? AND s.member_id<>? AND s.sha=? AND s.bytes=? AND m.active=1 AND m.removed=0
            ORDER BY s.member_id LIMIT 1""",listOf(claim.work.id,memberId,hash,bytes.toString())){
            Stage(it.s("path"),it.n("bytes"),it.s("sha"))
        }.singleOrNull()
        if(sibling!=null)return@tx RetrievalDecision.VerifiedStage(sibling)
        val now=System.currentTimeMillis()
        val key=contentKey(account,hash,bytes)
        val old=election(db,key)
        if(old!=null&&old.workId!=claim.work.id&&
            (ownerLive(db,old,now)||old.started&&!electionProof(db,old.verified,key)))
            return@tx RetrievalDecision.Pending
        // Cascade deletion releases the reservation on work-lease expiry,
        // revision invalidation, completion or ordinary release.
        expire(db,now)
        val existing=query(db,"SELECT token,member_id FROM retrieval_elections WHERE account=? AND sha=? AND bytes=?",
            key.toList()){it.s("token") to it.s("member_id")}.singleOrNull()
        if(existing!=null)return@tx if(existing==(claim.token to memberId))RetrievalDecision.Elected else RetrievalDecision.Pending
        db.insertOrThrow("retrieval_elections",null,values("account" to account,"sha" to hash,"bytes" to bytes,
            "token" to claim.token,"member_id" to memberId))
        RetrievalDecision.Elected
    }

    private fun contentKey(account:String,sha256:String,bytes:Long):Array<String>{
        require(account.isNotBlank()&&bytes>0)
        return arrayOf(account,checkNotNull(sha(sha256)),bytes.toString())
    }
    data class PendingContentElection(val account:String,val sha256:String,val bytes:Long,
                                      val workId:String,val token:String,val deliveryKey:String,
                                      val module:String,val updated:Long)
    data class DeliveryHold(val until:Long,val reason:String)
    private data class Election(val workId:String,val token:String,val started:Boolean,val verified:Long?,
                                val deliveryKey:String,val module:String,val updated:Long)
    private fun election(db:SQLiteDatabase,key:Array<String>):Election?=query(db,
        """SELECT work_id,token,started,verified_object_id,delivery_key,delivery_module,updated
            FROM content_elections WHERE account=? AND sha=? AND bytes=?""",
        key.toList()){Election(it.s("work_id"),it.s("token"),it.b("started"),it.number("verified_object_id"),
            it.s("delivery_key"),it.s("delivery_module"),it.n("updated"))}.singleOrNull()
    private fun electionProof(db:SQLiteDatabase,id:Long?,key:Array<String>):Boolean=id!=null&&query(db,
        "SELECT id FROM objects WHERE id=? AND account=? AND sha=? AND bytes=? AND valid=1",
        listOf(id.toString())+key.toList()){it.n("id")}.isNotEmpty()
    private fun ownerLive(db:SQLiteDatabase,election:Election,now:Long)=query(db,
        "SELECT token FROM claims WHERE work_id=? AND token=? AND expires>?",
        listOf(election.workId,election.token,now.toString())){it.s("token")}.isNotEmpty()
    /** Exact journal key matters even for the same stable work identity: a
     * changed roster or destination must never start another publication
     * while its predecessor's write is uncertain. Started legacy elections
     * with no key remain held rather than guessing their old journal. */
    fun claimContent(account:String,sha256:String,bytes:Long,claim:Claim,deliveryKey:String="",deliveryModule:String=claim.work.module):Boolean=tx{db->
        if(!isCurrent(db,claim))return@tx false
        require(deliveryKey.isEmpty()||sha(deliveryKey)!=null)
        require(deliveryModule.isNotBlank())
        val key=contentKey(account,sha256,bytes)
        val old=election(db,key)
        val now=System.currentTimeMillis()
        if(old!=null){
            val sameJournal=old.deliveryKey==deliveryKey&&old.module==deliveryModule
            val verified=electionProof(db,old.verified,key)
            if(old.workId==claim.work.id&&sameJournal){
                db.update("content_elections",values("token" to claim.token,"updated" to now,"recovery_after" to 0L),
                    "account=? AND sha=? AND bytes=?",key)
                return@tx true
            }
            if(ownerLive(db,old,now)||old.started&&!verified)return@tx false
            // A stale unstarted reservation or proved physical object does
            // not prevent another exact placement operation.
            db.delete("content_elections","account=? AND sha=? AND bytes=?",key)
        }
        db.insertOrThrow("content_elections",null,values("account" to key[0],"sha" to key[1],"bytes" to bytes,
            "work_id" to claim.work.id,"token" to claim.token,"updated" to now,"delivery_key" to deliveryKey,
            "delivery_module" to deliveryModule))
        true
    }
    /** Must be recorded before the network publisher can start a write. */
    fun markContentPublicationStarted(account:String,sha256:String,bytes:Long,claim:Claim):Boolean=tx{db->
        if(!isCurrent(db,claim))return@tx false
        val key=contentKey(account,sha256,bytes)
        db.update("content_elections",values("started" to true,"verified_object_id" to null,"updated" to System.currentTimeMillis()),
            "account=? AND sha=? AND bytes=? AND work_id=? AND token=?",key+arrayOf(claim.work.id,claim.token))==1
    }
    fun releaseContent(account:String,sha256:String,bytes:Long,claim:Claim):Boolean=tx{db->
        if(!isCurrent(db,claim))return@tx false
        val key=contentKey(account,sha256,bytes)
        val old=election(db,key)?:return@tx false
        if(old.workId!=claim.work.id||old.token!=claim.token||old.started&&!electionProof(db,old.verified,key))return@tx false
        db.delete("content_elections","account=? AND sha=? AND bytes=? AND work_id=? AND token=?",
            key+arrayOf(claim.work.id,claim.token))==1
    }
    /** Ownerless started obligations must be reconciled by their exact
     * publication journal even if an objective has been stopped or edited.
     * Returning a row is never permission to begin a new upload. */
    fun pendingContentElections(limit:Int=32):List<PendingContentElection> = pendingContentElections(null,limit)
    fun pendingContentElections(module:String?,limit:Int=32,account:String?=null):List<PendingContentElection>{
        require(limit>0)
        val now=System.currentTimeMillis()
        return query(readableDatabase,"""SELECT e.* FROM content_elections e JOIN works w ON w.id=e.work_id
            WHERE e.started=1 AND e.delivery_key<>'' AND e.recovery_after<=?
            AND NOT EXISTS(SELECT 1 FROM claims c WHERE c.work_id=e.work_id AND c.expires>?)"""+
            (if(module==null)""else " AND w.module=?")+
            (if(account==null)""else " AND e.account=?")+
            " ORDER BY e.recovery_after,e.updated,e.account,e.sha,e.bytes LIMIT ?",
            listOf(now.toString(),now.toString())+listOfNotNull(module,account)+listOf(limit.toString())){
            PendingContentElection(it.s("account"),it.s("sha"),it.n("bytes"),it.s("work_id"),it.s("token"),
                it.s("delivery_key"),it.s("delivery_module"),it.n("updated"))
        }
    }
    /** A genuinely uncertain older journal must not indefinitely occupy
     * the first recovery window. Deferral is fenced to the same dead
     * owner; a new live claim retains its own retry authority. */
    fun deferContentElection(expected:PendingContentElection,retryAt:Long):Boolean=tx{db->
        val key=contentKey(expected.account,expected.sha256,expected.bytes)
        val old=election(db,key)?:return@tx false
        if(!old.started||old.workId!=expected.workId||old.token!=expected.token||old.deliveryKey!=expected.deliveryKey||
            old.module!=expected.module||old.updated!=expected.updated)return@tx false
        val now=System.currentTimeMillis()
        if(query(db,"SELECT token FROM claims WHERE work_id=? AND expires>?",listOf(old.workId,now.toString())){it.s("token")}.isNotEmpty())
            return@tx false
        db.update("content_elections",values("recovery_after" to maxOf(now,retryAt),
            "updated" to maxOf(now,Math.addExact(old.updated,1L))),
            "account=? AND sha=? AND bytes=? AND token=? AND delivery_key=?",key+arrayOf(old.token,old.deliveryKey))==1
    }
    /** CAS against the exact dead owner and journal after independent
     * read-only reconciliation. Null is allowed only after proven NoWrite
     * from the journal helper, not a transient failure or unknown path. */
    fun settleContentElection(expected:PendingContentElection,receipt:Receipt?,noWrite:Boolean=false):Boolean=tx{db->
        require((receipt!=null)!=noWrite)
        val key=contentKey(expected.account,expected.sha256,expected.bytes)
        val old=election(db,key)?:return@tx false
        if(!old.started||old.workId!=expected.workId||old.token!=expected.token||old.deliveryKey!=expected.deliveryKey||
            old.module!=expected.module||old.updated!=expected.updated)return@tx false
        val active=query(db,"SELECT token FROM claims WHERE work_id=? AND expires>?",
            listOf(old.workId,System.currentTimeMillis().toString())){it.s("token")}.isNotEmpty()
        if(active)return@tx false
        if(receipt!=null){
            require(receipt.account==expected.account&&receipt.sha256.equals(expected.sha256,true)&&receipt.bytes==expected.bytes)
            storeObject(db,receipt,expected.module)
        }
        db.delete("content_elections","account=? AND sha=? AND bytes=? AND token=? AND delivery_key=?",
            key+arrayOf(old.token,old.deliveryKey))==1
    }
    /** Backpressure is scoped to the one actual Library account and survives
     * process death. Source-specific failures must never set this hold. */
    fun rememberDeliveryHold(account:String,until:Long,reason:String)=tx{db->
        require(account.isNotBlank()&&until>System.currentTimeMillis())
        val old=query(db,"SELECT until FROM delivery_holds WHERE account=?",listOf(account)){it.n("until")}.singleOrNull()?:0L
        db.insertWithOnConflict("delivery_holds",null,values("account" to account,"until" to maxOf(old,until),
            "reason" to reason.take(240),"updated" to System.currentTimeMillis()),SQLiteDatabase.CONFLICT_REPLACE)
        Unit
    }
    fun deliveryHold(account:String):DeliveryHold?=query(readableDatabase,
        "SELECT until,reason FROM delivery_holds WHERE account=? AND until>?",listOf(account,System.currentTimeMillis().toString())){
        DeliveryHold(it.n("until"),it.s("reason"))
    }.singleOrNull()
    fun clearDeliveryHold(account:String)=tx{db->db.delete("delivery_holds","account=?",arrayOf(account));Unit}
    /** Earliest retained future retry across ready module scopes, not a
     * request to spin on already-due or paused work. Android still owns the
     * actual wake schedule; callers may use this to avoid a fixed 15-minute
     * sleep after a short isolated backoff. */
    fun nextRetryAt(activeModules:List<String> = modules(),account:String=currentBrowser()):Long?{
        val now=System.currentTimeMillis();val db=readableDatabase
        var next:Long?=null
        fun include(value:Long?){if(value!=null&&value>now)next=next?.let{minOf(it,value)}?:value}
        val active=activeModules.distinct()
        if(account.isBlank()||active.isEmpty())return null
        for(module in active){
            include(query(db,"""SELECT MIN(w.retry_at) AS due FROM works w JOIN sources s ON s.id=w.source_id AND s.module=w.module
                WHERE w.module=? AND w.removed=0 AND w.retry_at>?
                AND NOT EXISTS(SELECT 1 FROM user_transfer_requests u WHERE u.work_id=w.id)
                AND EXISTS(SELECT 1 FROM members m WHERE m.work_id=w.id AND m.active=1 AND m.removed=0
                    AND ${torrentChoiceAllowedSql}
                    AND (m.method<>'torrent' OR m.destination IS NOT NULL)
                    AND (w.explicit=1 OR m.explicit=1 OR EXISTS(SELECT 1 FROM objective_works ca JOIN objectives co ON co.id=ca.objective_id
                    AND co.revision=ca.objective_revision WHERE ca.work_id=w.id AND co.enabled=1 AND co.action='control-exact') OR (s.enabled=1 AND (
                        (w.auto_allowed=1 AND ${effectiveAutomaticMemberSql})
                        OR (COALESCE(m.destination,w.module)<>'Games' AND EXISTS(
                            SELECT 1 FROM objective_works a JOIN objectives o ON o.id=a.objective_id
                            AND o.revision=a.objective_revision WHERE a.work_id=w.id AND o.enabled=1 AND (o.action='current-reference' OR o.action='maintain' AND o.module='Books'))))))
                    AND NOT EXISTS(SELECT 1 FROM removed_originals r WHERE
                        (r.sha=m.sha AND r.bytes=m.bytes) OR EXISTS(SELECT 1 FROM observed_originals a
                            WHERE a.work_id=m.work_id AND a.member_id=m.id AND a.version=m.version AND a.sha=r.sha AND a.bytes=r.bytes))
                    AND (NOT EXISTS(SELECT 1 FROM bindings b WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version)
                        OR EXISTS(SELECT 1 FROM bindings b JOIN objects o ON o.id=b.object_id
                            WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version AND o.valid=0)))""",
                listOf(module,now.toString(),account)){it.number("due")}.singleOrNull())
            include(query(db,"""SELECT MIN(e.recovery_after) AS due FROM content_elections e JOIN works w ON w.id=e.work_id
                WHERE w.module=? AND e.account=? AND e.started=1 AND e.delivery_key<>'' AND e.recovery_after>?
                AND NOT EXISTS(SELECT 1 FROM claims c WHERE c.work_id=e.work_id AND c.expires>?)""",
                listOf(module,account,now.toString(),now.toString())){it.number("due")}.singleOrNull())
        }
        include(query(db,"SELECT until FROM delivery_holds WHERE account=? AND until>?",
            listOf(account,now.toString())){it.n("until")}.singleOrNull())
        return next
    }
    private fun storeObject(db:SQLiteDatabase,receipt:Receipt,module:String):Long{
        require(receipt.account.isNotBlank()&&receipt.remoteId>0&&receipt.path.isNotBlank()&&receipt.bytes>0&&
            sha(receipt.sha256)!=null&&receipt.checksum.isNotBlank()&&module.isNotBlank())
        val hash=receipt.sha256.lowercase();val now=System.currentTimeMillis()
        val key=listOf(receipt.account,receipt.remoteId.toString(),hash,receipt.bytes.toString())
        val found=query(db,"SELECT id FROM objects WHERE account=? AND remote_id=? AND sha=? AND bytes=?",key){it.n("id")}.singleOrNull()
        if(found!=null)require(query(db,"""SELECT object_id FROM book_retirement_reservations WHERE object_id=?
            UNION SELECT object_id FROM media_retirement_reservations WHERE object_id=?
            UNION SELECT object_id FROM book_packages WHERE object_id=? AND retired_by IS NOT NULL
            UNION SELECT object_id FROM media_packages WHERE object_id=? AND retired_by IS NOT NULL
            UNION SELECT object_id FROM episode_source_retirements WHERE object_id=?""",
            List(5){found.toString()}){it.n("object_id")}.isEmpty()){
            "Exact object is reserved or retired by verified edition replacement; reopen reusable content"
        }
        val v=values("account" to receipt.account,"path" to receipt.path,"remote_id" to receipt.remoteId,"bytes" to receipt.bytes,
            "sha" to hash,"checksum" to receipt.checksum,"module" to module,"verified_at" to now,"valid" to true)
        val objectId=if(found==null)db.insertOrThrow("objects",null,v)else{db.update("objects",v,"id=?",arrayOf(found.toString()));found}
        db.insertWithOnConflict("object_modules",null,values("object_id" to objectId,"module" to module),SQLiteDatabase.CONFLICT_IGNORE)
        return objectId
    }
    /** Admit the actual verified physical object before logical completion.
     * A multi-output work can fail on a later publication without making
     * already verified byte custody invisible to other module lanes. */
    fun observePublishedObject(claim:Claim,receipt:Receipt,module:String)=tx{db->
        require(isCurrent(db,claim))
        val id=storeObject(db,receipt,module)
        val key=contentKey(receipt.account,receipt.sha256,receipt.bytes)
        db.update("content_elections",values("verified_object_id" to id,"updated" to System.currentTimeMillis()),
            "account=? AND sha=? AND bytes=? AND work_id=? AND token=? AND delivery_module=?",key+arrayOf(claim.work.id,claim.token,module))
        Unit
    }
    fun lookupReceipt(sha256:String,bytes:Long,module:String):Receipt? {
        val hash=sha(sha256)?:return null
        if(isRemovedOriginal(hash,bytes))return null
        return query(readableDatabase,"SELECT o.* FROM objects o JOIN object_modules om ON om.object_id=o.id WHERE o.sha=? AND o.bytes=? AND om.module=? AND o.valid=1 AND NOT EXISTS(SELECT 1 FROM book_retirement_reservations r WHERE r.object_id=o.id) AND NOT EXISTS(SELECT 1 FROM media_retirement_reservations r WHERE r.object_id=o.id) AND NOT EXISTS(SELECT 1 FROM episode_source_retirements r WHERE r.object_id=o.id) ORDER BY o.verified_at DESC LIMIT 1",
            listOf(hash,bytes.toString(),module),::receipt).singleOrNull()
    }
    fun stage(claim:Claim,memberId:String,path:String,sha:String,bytes:Long)=stage(claim,memberId,Stage(path,bytes,sha))
    fun stage(claim:Claim,memberId:String,stage:Stage)=tx{db->
        require(isCurrent(db,claim)&&stage.bytes>0&&sha(stage.sha256)!=null&&stage.path.isNotBlank())
        val member=claim.work.members.single{it.id==memberId}
        require(member.bytes==null||member.bytes==stage.bytes)
        require(member.sha256==null||member.sha256.equals(stage.sha256,true))
        val version=query(db,"SELECT version FROM claim_members WHERE token=? AND member_id=?",listOf(claim.token,memberId)){it.s("version")}.single()
        observeOriginal(db,claim,memberId,stage.sha256,stage.bytes,version)
        db.insertWithOnConflict("stages",null,values("work_id" to claim.work.id,"member_id" to memberId,"version" to version,
            "path" to stage.path,"bytes" to stage.bytes,"sha" to stage.sha256.lowercase()),SQLiteDatabase.CONFLICT_REPLACE)
        refreshStaging(db,claim.work.id)
        Unit
    }
    /** Record actual verified input identity when an existing direct
     * original is adopted without a fresh temporary copy. Call only after
     * the exact legacy/source receipt has been revalidated. */
    fun observeOriginal(claim:Claim,memberId:String,sha256:String,bytes:Long)=tx{db->
        require(isCurrent(db,claim)&&bytes>0&&sha(sha256)!=null)
        val m=claim.work.members.single{it.id==memberId}
        require(m.bytes==null||m.bytes==bytes)
        require(m.sha256==null||m.sha256.equals(sha256,true))
        val version=query(db,"SELECT version FROM claim_members WHERE token=? AND member_id=?",listOf(claim.token,memberId)){it.s("version")}.single()
        observeOriginal(db,claim,memberId,sha256,bytes,version)
    }
    private fun observeOriginal(db:SQLiteDatabase,claim:Claim,memberId:String,sha256:String,bytes:Long,version:String){
        val observed=values("work_id" to claim.work.id,"member_id" to memberId,"version" to version,
            "sha" to sha256.lowercase(),"bytes" to bytes)
        val old=query(db,"SELECT sha,bytes FROM observed_originals WHERE work_id=? AND member_id=? AND version=?",
            listOf(claim.work.id,memberId,version)){it.s("sha") to it.n("bytes")}.singleOrNull()
        require(old==null||old==(sha256.lowercase() to bytes)){
            "Original bytes changed without a new source revision; reconcile the source inventory first"
        }
        db.insertWithOnConflict("observed_originals",null,observed,SQLiteDatabase.CONFLICT_IGNORE)
        db.update("claim_members",values("sha" to sha256.lowercase(),"bytes" to bytes),
            "token=? AND member_id=?",arrayOf(claim.token,memberId))
    }
    fun staged(workId:String,memberId:String):Stage? = query(readableDatabase,
        """SELECT s.* FROM stages s JOIN members m ON m.work_id=s.work_id AND m.id=s.member_id AND m.version=s.version
            WHERE m.work_id=? AND m.id=? AND m.active=1""",listOf(workId,memberId)){Stage(it.s("path"),it.n("bytes"),it.s("sha"))}.singleOrNull()
    fun clearStage(claim:Claim,memberId:String)=tx{db->
        require(isCurrent(db,claim))
        db.delete("stages","work_id=? AND member_id=?",arrayOf(claim.work.id,memberId))
        refreshStaging(db,claim.work.id)
        Unit
    }
    /** Fully delivered works qualify for crash-after-publication cleanup.
     * A selectively delivered torrent member may also qualify on its own
     * verified binding; unrelated incomplete members are never erased. */
    fun reclaimableStages(module:String,limit:Int):List<ReclaimableStage>{
        require(limit>0)
        return query(readableDatabase,"""SELECT s.work_id,s.member_id,s.version,s.path,s.bytes,s.sha FROM stages s
            JOIN members m ON m.work_id=s.work_id AND m.id=s.member_id AND m.version=s.version JOIN works w ON w.id=s.work_id
            WHERE w.module=? AND m.active=1
            AND NOT EXISTS(SELECT 1 FROM claims c WHERE c.work_id=w.id AND c.expires>?)
            AND (w.removed=1 OR m.removed=1 OR EXISTS(SELECT 1 FROM removed_originals r WHERE r.sha=s.sha AND r.bytes=s.bytes)
              OR ((w.inventory=1 OR w.module='Torrents')
                AND EXISTS(SELECT 1 FROM bindings b WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version)
                AND NOT EXISTS(SELECT 1 FROM bindings b JOIN objects o ON o.id=b.object_id
                    WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version AND o.valid=0)
                AND (w.module='Torrents' OR NOT EXISTS(SELECT 1 FROM members x WHERE x.work_id=w.id AND x.active=1 AND
                    (x.removed=1 OR NOT EXISTS(SELECT 1 FROM bindings b WHERE b.work_id=x.work_id AND b.member_id=x.id AND b.version=x.version)
                     OR EXISTS(SELECT 1 FROM bindings b JOIN objects o ON o.id=b.object_id
                        WHERE b.work_id=x.work_id AND b.member_id=x.id AND b.version=x.version AND o.valid=0))))))
            ORDER BY w.changed,s.work_id,s.member_id LIMIT ?""",
            listOf(module,System.currentTimeMillis().toString(),limit.toString())){
            ReclaimableStage(it.s("work_id"),it.s("member_id"),it.s("version"),it.s("path"),it.n("bytes"),it.s("sha"))
        }
    }
    /** The callback may perform only bounded local path-checked disposal.
     * It runs under this short write transaction so a fresh lane cannot
     * claim/recreate the exact staged path between verification and delete.
     * An explicit removal or exact byte tombstone is also a terminal custody
     * decision. Keep the separately recorded observed original so a mirror
     * never repeatedly retrieves discarded bytes. */
    fun clearVerifiedStage(workId:String,memberId:String,path:String,version:String?=null,remove:()->Boolean):Boolean=tx{db->
        val staged=query(db,"""SELECT s.version,w.module,w.inventory,
            CASE WHEN w.removed=1 OR m.removed=1 OR EXISTS(SELECT 1 FROM removed_originals r WHERE r.sha=s.sha AND r.bytes=s.bytes)
                 THEN 1 ELSE 0 END AS discard FROM stages s JOIN members m ON m.work_id=s.work_id AND m.id=s.member_id AND m.version=s.version
            JOIN works w ON w.id=s.work_id WHERE s.work_id=? AND s.member_id=? AND s.path=? AND m.active=1
            AND NOT EXISTS(SELECT 1 FROM claims c WHERE c.work_id=w.id AND c.expires>?)""",
            listOf(workId,memberId,path,System.currentTimeMillis().toString())){listOf(it.s("version"),it.s("module"),it.b("inventory").toString(),it.b("discard").toString())}.singleOrNull()?:return@tx false
        if(version!=null&&version!=staged[0])return@tx false
        if(staged[3]!="true"){
            if(staged[2]!="true"&&staged[1]!="Torrents")return@tx false
            val current=states(db,workId)
            if(staged[1]=="Torrents"){
                if(current[memberId]?.let{it.verified&&!it.removed}!=true)return@tx false
            }else if(current.isEmpty()||current.values.any{!it.verified||it.removed})return@tx false
        }
        if(!remove())return@tx false
        val deleted=db.delete("stages","work_id=? AND member_id=? AND version=? AND path=?",arrayOf(workId,memberId,staged[0],path))==1
        if(deleted)refreshStaging(db,workId)
        deleted
    }
    private fun retainedPreferenceContext(w:Work,selected:List<Member>,module:String):JSONObject{
        val memberSpecific=(w.kind=="torrent"||w.module=="Torrents")&&selected.size==1
        val member=selected.singleOrNull()?.takeIf{memberSpecific}
        val facts=json(member?.metadata?:w.metadata)
        val title=if(member!=null)facts.optString("title")else w.title
        return JSONObject().put("module",module).put("title",title).put("metadata",facts)
            .put("cohort",NexusDownloadV11Preference.cohort(module,w.identity,member?.id))
    }
    /** Caller must verify the exact remote object and Library admission before
     * invoking. Multiple members may belong to one verified complete package. */
    fun recordReceipt(claim:Claim,memberIds:List<String>,receipt:Receipt,metadata:String="{}")=
        recordOutputs(claim,listOf(Published(memberIds,receipt,metadata)))
    /** Atomically attach every verified output of each represented member.
     * An archive that expands into many outputs is never partially admitted. */
    fun recordOutputs(claim:Claim,outputs:List<Published>){
        ensureOrdinaryEvidenceSchema(writableDatabase)
        tx{db->
        require(isCurrent(db,claim)&&outputs.isNotEmpty())
        if(claim.work.module=="Games"&&NexusDownloadV11Specialist.gameUpdate(claim.work))
            require(verifiedGameBase(db,claim.work)){"Exact compatible selected base changed before admitting the update"}
        if(claim.controlOnly)require(controlAuthorized(db,claim.work.id)&&outputs.all{it.receipt.account==currentBrowser()}){"Control request authority or permanent account changed"}
        if(claim.referenceOnly){
            val expected=claim.work.members.single()
            val output=outputs.single()
            require(output.memberIds==listOf(expected.id)&&output.receipt.sha256.equals(expected.sha256,true)&&
                output.receipt.bytes==expected.bytes&&output.receipt.account==currentBrowser()){"Current project requires the exact original bytes"}
        }
        val current=states(db,claim.work.id)
        val allIds=outputs.flatMap{it.memberIds}.toSet()
        require(allIds.isNotEmpty())
        val versions=allIds.associateWith{id->
            val version=query(db,"SELECT version FROM claim_members WHERE token=? AND member_id=?",listOf(claim.token,id)){it.s("version")}.single()
            require(current[id]?.let{!it.removed&&it.version==version}==true)
            version
        }
        if(outputs.any{json(it.metadata).optBoolean("completePackage")})retainBookPackageBindings(db,claim.work.id)
        val mediaMembers=outputs.filter{json(it.metadata).optBoolean("mediaEditionCandidate")}
            .mapNotNull{it.memberIds.singleOrNull()}.toSet()
        if(mediaMembers.isNotEmpty())retainMediaBindings(db,claim.work,mediaMembers)
        // Replace the previous mapping only after every output has actually
        // been verified by the publication caller. SQL rollback preserves it
        // if any validation or insert fails.
        versions.forEach{(id,version)->db.delete("bindings","work_id=? AND member_id=? AND version=?",arrayOf(claim.work.id,id,version))}
        for(output in outputs){
            val receipt=output.receipt;val memberIds=output.memberIds
            require(memberIds.isNotEmpty()&&memberIds.distinct().size==memberIds.size)
            require(receipt.account.isNotBlank()&&receipt.remoteId>0&&receipt.path.isNotBlank()&&receipt.bytes>0&&
                sha(receipt.sha256)!=null&&receipt.checksum.isNotBlank())
            val selected=memberIds.map{id->claim.work.members.single{it.id==id}}
            val module=selected.map{it.destinationModule?:claim.work.module}.distinct().single()
            val now=System.currentTimeMillis()
            json(output.metadata).optJSONObject("episodeAssemblySupersession")?.let{proof->
                require(module=="Hentai"&&selected.size==1&&!claim.referenceOnly&&!claim.controlOnly)
                val original=knownOriginal(db,claim,selected.single().id)
                val exact=assembledEpisode(db,receipt.account,proof.getString("exactSourceSha"),proof.getLong("exactSourceBytes"))
                require(original==(proof.getString("exactSourceSha") to proof.getLong("exactSourceBytes"))&&
                    exact!=null&&sameReceipt(exact.first,receipt)&&exact.second.toString()==proof.toString()){
                    "Certified assembled ownership changed before binding"}
            }
            val objectId=storeObject(db,receipt,module)
            val context=retainedPreferenceContext(claim.work,selected,module)
            val retainedFacts=json(output.metadata).put("preferenceContext",context)
            if(selected.size==1){
                val original=selected.single()
                val observed=knownOriginal(db,claim,original.id)
                val direct=original.mime.startsWith("image/")&&original.method in setOf("pixiv-original","x-original")
                if(ordinaryVisualMime(original.mime)&&(observed==(receipt.sha256.lowercase() to receipt.bytes)||direct)){
                    retainedFacts.put("ordinaryMediaOriginal",JSONObject().put("schema","nexus.publisher-original-binding/1")
                        .put("sha",receipt.sha256.lowercase()).put("bytes",receipt.bytes).put("source",claim.work.sourceId)
                        .put("member",original.id).put("version",versions.getValue(original.id)).put("mime",original.mime)
                        .put("method",original.method))
                    val facts=JSONObject(context.getJSONObject("metadata").toString()).put("e08ReceivingModule",module)
                    val page=facts.optString("workUrl")
                    val platform=facts.optString("site")
                    val publisher=ordinaryPublisher(page,platform)
                    val post=facts.optString("postId")
                    val platformIdentity=platform in setOf("Pixiv","X")&&post.matches(Regex("[1-9][0-9]*"))&&
                        facts.optString("artistId").matches(Regex("[1-9][0-9]*"))&&
                        claim.work.identity==(if(platform=="Pixiv")"pixiv:artwork:$post" else "x:post:$post")
                    if(publisher!=null&&(platformIdentity||facts.optJSONObject("publisherTagEvidence")!=null)&&
                        ordinaryPublisher(claim.source.url,platform)==publisher){
                        val publication=NexusCorpusProtocol.digest("publication:"+(if(platformIdentity)platform.lowercase()+":"+post else page))
                        val single=when(platform){"Pixiv"->facts.optInt("originalPages",0)==1;"X"->facts.optInt("observedAttachmentCount",0)==1;else->claim.work.members.size==1}
                        retainOrdinaryPublication(db,receipt.sha256.lowercase(),receipt.bytes,OrdinaryPublication(
                            facts,claim.work.sourceId,publisher,publication,original.id,versions.getValue(original.id),now,single,false))
                    }
                }
            }
            val retainedMetadata=retainedFacts.toString()
            if(module=="Books"&&json(output.metadata).optBoolean("completePackage"))
                retainBookPackage(db,claim.work.id,objectId,memberIds,retainedMetadata,now)
            if(memberIds.size==1&&json(output.metadata).optBoolean("mediaEditionCandidate"))
                retainMediaPackage(db,claim.work.id,memberIds.single(),objectId,retainedMetadata,now)
            for(m in selected){
                db.insertWithOnConflict("bindings",null,values("work_id" to claim.work.id,"member_id" to m.id,"version" to versions.getValue(m.id),
                    "object_id" to objectId,"verified_at" to now,"metadata" to (if(module=="Books"&&json(output.metadata).optBoolean("completePackage"))"{}" else retainedMetadata)),SQLiteDatabase.CONFLICT_IGNORE)
            }
        }
        refreshGameMaintenance(db,claim.work)
        Unit
        }
        // Only committed verified Library bindings can enrich exact
        // preference descriptors. This is a dirty observation signal,
        // never a vote or a reason to redownload the original.
        outputs.forEach{output->runCatching{NexusLibraryOrganizationAgenda.reconsider(app,output.receipt.account,output.receipt.path)}}
        outputs.map{it.receipt.sha256}.distinct().forEach{sha->
            runCatching{NexusPreferenceEvidence.markLibraryChanged(app,sha)}
            if(claim.work.module=="Artworks"&&NexusPublicIdentityLead.parse(json(claim.work.metadata))!=null)
                runCatching{NexusUnknownPublicIdentity.sourceChanged(app,sha)}
        }
        outputs.forEach{output->
            val selected=output.memberIds.mapNotNull{id->claim.work.members.singleOrNull{it.id==id}}
            if(selected.size==1&&selected.size==output.memberIds.size&&
                selected.all{(it.destinationModule?:claim.work.module)=="Audio"}){
                val retained=json(output.metadata).put("preferenceContext",retainedPreferenceContext(claim.work,selected,"Audio")).toString()
                runCatching{NexusObservedArtistDiscovery.enroll(app,output.receipt,retained,claim.work.sourceId)}
            }
        }
        runCatching{
            val w=claim.work
            if(w.module=="Torrents"||w.kind=="torrent"){
                outputs.filter{it.memberIds.size==1}.groupBy{it.memberIds.single()}.forEach{(id,results)->
                    val member=w.members.singleOrNull{it.id==id}
                    if(member!=null&&member.destinationModule!=null&&results.size==1)
                        NexusPreferencePredictionJournal.bindVerifiedOriginal(app,NexusDownloadV11Preference.descriptor(w,member),results.single().receipt.sha256)
                }
            }else if(outputs.size==1&&outputs.single().memberIds.toSet()==w.members.map{it.id}.toSet()&&w.completeInventory){
                NexusPreferencePredictionJournal.bindVerifiedOriginal(app,NexusDownloadV11Preference.descriptor(w),outputs.single().receipt.sha256)
            }
        }
    }
    private data class BookPackage(val id:Long,val members:List<String>,val metadata:String,val receipt:Receipt,val retiredBy:Long?)
    private fun retainBookPackage(db:SQLiteDatabase,workId:String,objectId:Long,memberIds:List<String>,metadata:String,at:Long){
        require(memberIds.isNotEmpty()&&json(metadata).optBoolean("completePackage"))
        val old=query(db,"SELECT member_ids,metadata FROM book_packages WHERE work_id=? AND object_id=?",listOf(workId,objectId.toString())){
            it.s("member_ids") to it.s("metadata")
        }.singleOrNull()
        // The same exact physical package may be re-observed, but cannot
        // silently gain unrelated chapter membership. Preserve its original
        // immutable roster; the current bindings are checked independently.
        if(old!=null)return
        db.insertOrThrow("book_packages",null,values("work_id" to workId,"object_id" to objectId,"metadata" to metadata,
            "member_ids" to JSONArray(memberIds.distinct().sorted()).toString(),"recorded" to at))
    }
    /** Lazy recovery for v4 bindings only. Exact work/object rows and
     * complete-package metadata are retained, never title equivalence. */
    private fun retainBookPackageBindings(db:SQLiteDatabase,workId:String){
        data class Row(val objectId:Long,val memberId:String,val metadata:String,val at:Long)
        val rows=query(db,"""SELECT b.object_id,b.member_id,b.metadata,b.verified_at FROM bindings b
            JOIN objects o ON o.id=b.object_id JOIN object_modules om ON om.object_id=o.id
            WHERE b.work_id=? AND o.valid=1 AND om.module='Books'
                AND NOT EXISTS(SELECT 1 FROM book_packages p WHERE p.work_id=b.work_id AND p.object_id=b.object_id)""",
            listOf(workId)){Row(it.n("object_id"),it.s("member_id"),it.s("metadata"),it.n("verified_at"))}
        for((id,group) in rows.groupBy{it.objectId}){
            val metadata=group.map{it.metadata}.distinct().singleOrNull()?.takeIf{json(it).optBoolean("completePackage")}?:continue
            retainBookPackage(db,workId,id,group.map{it.memberId},metadata,group.maxOf{it.at})
        }
    }
    private fun packages(db:SQLiteDatabase,workId:String):List<BookPackage> = query(db,
        """SELECT p.object_id,p.member_ids,p.metadata,p.retired_by,o.* FROM book_packages p
            JOIN objects o ON o.id=p.object_id WHERE p.work_id=? ORDER BY p.recorded DESC,p.object_id""",listOf(workId)){
        val a=JSONArray(it.s("member_ids"))
        BookPackage(it.n("object_id"),(0 until a.length()).map(a::getString),it.s("metadata"),receipt(it),it.number("retired_by"))
    }
    fun bookPredecessors(workId:String):List<Published> = tx{db->
        retainBookPackageBindings(db,workId)
        packages(db,workId).filter{p->p.retiredBy==null&&query(db,"SELECT id FROM objects WHERE id=? AND valid=1",
            listOf(p.id.toString())){it.n("id")}.isNotEmpty()}.map{Published(it.members,it.receipt,it.metadata)}
    }
    private fun sameReceipt(a:Receipt,b:Receipt)=a.account==b.account&&a.remoteId==b.remoteId&&a.bytes==b.bytes&&
        a.sha256.equals(b.sha256,true)&&a.checksum.equals(b.checksum,true)
    private fun retirement(db:SQLiteDatabase,workId:String,old:Receipt,new:Receipt):Pair<BookPackage,BookPackage>?{
        if(old.account!=new.account||old.remoteId==new.remoteId)return null
        val history=packages(db,workId)
        val prior=history.singleOrNull{sameReceipt(it.receipt,old)}?:return null
        val replacement=history.singleOrNull{sameReceipt(it.receipt,new)}?:return null
        if(prior.retiredBy!=null&&prior.retiredBy!=replacement.id)return null
        if(query(db,"SELECT object_id FROM episode_source_retirements WHERE object_id IN (?,?) OR (replacement_id=? AND disposition IS NULL)",listOf(prior.id.toString(),replacement.id.toString(),prior.id.toString())){it.n("object_id")}.isNotEmpty())return null
        if(query(db,"SELECT object_id FROM media_retirement_reservations WHERE object_id IN (?,?)",
            listOf(prior.id.toString(),replacement.id.toString())){it.n("object_id")}.isNotEmpty())return null
        val reservation=query(db,"SELECT work_id,replacement_id FROM book_retirement_reservations WHERE object_id=?",
            listOf(prior.id.toString())){it.s("work_id") to it.n("replacement_id")}.singleOrNull()
        if(reservation!=null&&reservation!=(workId to replacement.id))return null
        if(query(db,"SELECT object_id FROM book_retirement_reservations WHERE object_id=?",listOf(replacement.id.toString())){it.n("object_id")}.isNotEmpty())return null
        if(replacement.retiredBy!=null||query(db,"SELECT id FROM objects WHERE id=? AND valid=1",
                listOf(replacement.id.toString())){it.n("id")}.isEmpty())return null
        val complete=query(db,"SELECT inventory FROM works WHERE id=? AND removed=0",listOf(workId)){it.b("inventory")}.singleOrNull()==true
        if(!complete)return null
        val current=states(db,workId)
        // Do not lose earlier chapters merely because a new source roster
        // dropped them. Every earlier retained member must be represented.
        if(current.isEmpty()||current.values.any{!it.verified||it.removed}||current.keys!=replacement.members.toSet()||
            !replacement.members.containsAll(prior.members))return null
        val notNew=query(db,"""SELECT m.id FROM members m WHERE m.work_id=? AND m.active=1 AND
            (NOT EXISTS(SELECT 1 FROM bindings b WHERE b.work_id=m.work_id AND b.member_id=m.id
                AND b.version=m.version AND b.object_id=?) OR EXISTS(SELECT 1 FROM bindings b
                WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version AND b.object_id<>?)) LIMIT 1""",
            listOf(workId,replacement.id.toString(),replacement.id.toString())){it.s("id")}.isNotEmpty()
        if(notNew)return null
        val used=query(db,"""SELECT b.work_id FROM bindings b JOIN members m ON m.work_id=b.work_id
            AND m.id=b.member_id AND m.version=b.version WHERE b.object_id=? AND m.active=1 LIMIT 1""",
            listOf(prior.id.toString())){it.s("work_id")}.isNotEmpty()
        return if(used)null else prior to replacement
    }
    fun canRetireBookPredecessor(workId:String,old:Receipt,new:Receipt):Boolean =
        retirement(readableDatabase,workId,old,new)!=null
    /** Fence the exact old package against new physical-object reuse.
     * A stale reader cannot attach it after this transaction commits. */
    fun reserveBookRetirement(workId:String,old:Receipt,new:Receipt):Boolean=tx{db->
        val (prior,replacement)=retirement(db,workId,old,new)?:return@tx false
        if(prior.retiredBy==replacement.id)return@tx true
        db.insertWithOnConflict("book_retirement_reservations",null,values("object_id" to prior.id,
            "work_id" to workId,"replacement_id" to replacement.id,"created" to System.currentTimeMillis()),
            SQLiteDatabase.CONFLICT_IGNORE)
        query(db,"SELECT object_id FROM book_retirement_reservations WHERE object_id=? AND work_id=? AND replacement_id=?",
            listOf(prior.id.toString(),workId,replacement.id.toString())){it.n("object_id")}.isNotEmpty()
    }
    fun markBookRetirementStarted(workId:String,old:Receipt,new:Receipt):Boolean=tx{db->
        val (prior,replacement)=retirement(db,workId,old,new)?:return@tx false
        if(prior.retiredBy==replacement.id)return@tx true
        db.update("book_retirement_reservations",values("started" to true),"object_id=? AND work_id=? AND replacement_id=?",
            arrayOf(prior.id.toString(),workId,replacement.id.toString()))==1
    }
    /** An unstarted deletion can release the reservation. A started or
     * uncertain request requires actual journal reconciliation instead. */
    fun releaseBookRetirement(workId:String,old:Receipt,new:Receipt):Boolean=tx{db->
        val history=packages(db,workId)
        val prior=history.singleOrNull{sameReceipt(it.receipt,old)}?:return@tx false
        val replacement=history.singleOrNull{sameReceipt(it.receipt,new)}?:return@tx false
        db.delete("book_retirement_reservations","object_id=? AND work_id=? AND replacement_id=? AND started=0",
            arrayOf(prior.id.toString(),workId,replacement.id.toString()))==1
    }
    /** An immutable outcome survives later source revisions, claim expiry
     * and Registry cleanup. A legacy committed CAS has no outcome row yet;
     * its journal must establish the actual acknowledgment/absence facts. */
    data class CommittedRetirement(val resolution:NexusDownloadV11RetirementRecovery.Resolution?)
    private fun savedRetirement(db:SQLiteDatabase,kind:String,workId:String,oldId:Long,newId:Long)=query(db,
        "SELECT disposition,path,observed_at FROM edition_retirement_outcomes WHERE kind=? AND work_id=? AND prior_object_id=? AND replacement_object_id=?",
        listOf(kind,workId,oldId.toString(),newId.toString())){
        NexusDownloadV11RetirementRecovery.Resolution(NexusDownloadV11RetirementRecovery.cause(it.s("disposition")),it.s("path"),it.n("observed_at"))
    }.singleOrNull()
    private fun retainRetirement(db:SQLiteDatabase,kind:String,workId:String,priorWork:String,oldId:Long,newId:Long,resolution:NexusDownloadV11RetirementRecovery.Resolution){
        require((resolution.path.startsWith('/')||resolution.path.isEmpty())&&resolution.observedAt>0)
        val prior=savedRetirement(db,kind,workId,oldId,newId)
        if(prior!=null){require(prior==resolution){"Exact retirement outcome already committed"};return}
        db.insertOrThrow("edition_retirement_outcomes",null,values("kind" to kind,"work_id" to workId,"prior_work_id" to priorWork,
            "prior_object_id" to oldId,"replacement_object_id" to newId,"disposition" to resolution.cause.code,"path" to resolution.path,"observed_at" to resolution.observedAt))
    }
    private fun committedBook(db:SQLiteDatabase,workId:String,old:Receipt,new:Receipt):Pair<BookPackage,BookPackage>?{
        val history=packages(db,workId);val prior=history.singleOrNull{sameReceipt(it.receipt,old)}?:return null
        val replacement=history.singleOrNull{sameReceipt(it.receipt,new)}?:return null
        return if(prior.retiredBy==replacement.id)prior to replacement else null
    }
    /** A durable reservation was admitted while the old and new exact
     * bindings were current. Catalogue discovery may advance before the
     * provider responds; that may prevent another delete, but cannot undo
     * the obligation to reconcile an already observed absent location. */
    private fun requestedBook(db:SQLiteDatabase,workId:String,old:Receipt,new:Receipt):Pair<BookPackage,BookPackage>?{
        val history=packages(db,workId);val prior=history.singleOrNull{sameReceipt(it.receipt,old)}?:return null
        val replacement=history.singleOrNull{sameReceipt(it.receipt,new)}?:return null
        if(prior.retiredBy!=null||replacement.retiredBy!=null||!replacement.members.containsAll(prior.members))return null
        if(query(db,"SELECT id FROM objects WHERE id=? AND valid=1",listOf(replacement.id.toString())){it.n("id")}.isEmpty())return null
        if(query(db,"SELECT object_id FROM book_retirement_reservations WHERE object_id=? AND work_id=? AND replacement_id=?",
            listOf(prior.id.toString(),workId,replacement.id.toString())){it.n("object_id")}.isEmpty())return null
        return prior to replacement
    }
    fun pendingBookRetirement(workId:String,old:Receipt,new:Receipt)=requestedBook(readableDatabase,workId,old,new)!=null
    private data class ActiveRetirementBinding(val work:String,val member:String,val version:String,val metadata:String)
    private fun activeRetirementBindings(db:SQLiteDatabase,id:Long)=query(db,"""SELECT b.work_id,b.member_id,b.version,b.metadata FROM bindings b
        JOIN members m ON m.work_id=b.work_id AND m.id=b.member_id AND m.version=b.version WHERE b.object_id=? AND m.active=1""",listOf(id.toString())){
        ActiveRetirementBinding(it.s("work_id"),it.s("member_id"),it.s("version"),it.s("metadata"))}
    private fun redirectRetirementBinding(db:SQLiteDatabase,row:ActiveRetirementBinding,oldId:Long,newId:Long,alias:JSONObject){
        val oldArgs=arrayOf(row.work,row.member,row.version,oldId.toString())
        val already=query(db,"SELECT object_id FROM bindings WHERE work_id=? AND member_id=? AND version=? AND object_id=?",
            listOf(row.work,row.member,row.version,newId.toString())){it.n("object_id")}.isNotEmpty()
        if(already)require(db.delete("bindings","work_id=? AND member_id=? AND version=? AND object_id=?",oldArgs)==1)
        else require(db.update("bindings",values("object_id" to newId,"metadata" to alias.toString()),"work_id=? AND member_id=? AND version=? AND object_id=?",oldArgs)==1)
    }
    fun committedBookRetirement(workId:String,old:Receipt,new:Receipt):CommittedRetirement?{
        val db=readableDatabase;val (prior,replacement)=committedBook(db,workId,old,new)?:return null
        return CommittedRetirement(savedRetirement(db,"book",workId,prior.id,replacement.id))
    }
    /** Caller has durably observed the exact target location absent. The
     * provider acknowledgment is an independent outcome, never implied by
     * absence. No user-removal record is created. */
    fun retireBookPredecessor(workId:String,old:Receipt,new:Receipt,resolution:NexusDownloadV11RetirementRecovery.Resolution):Boolean=tx{db->
        committedBook(db,workId,old,new)?.let{(prior,replacement)->retainRetirement(db,"book",workId,workId,prior.id,replacement.id,resolution);return@tx true}
        val (prior,replacement)=retirement(db,workId,old,new)?:requestedBook(db,workId,old,new)?:return@tx false
        val reservation=query(db,"SELECT started FROM book_retirement_reservations WHERE object_id=? AND work_id=? AND replacement_id=?",
            listOf(prior.id.toString(),workId,replacement.id.toString())){it.b("started")}.singleOrNull()
        if(reservation==null||resolution.cause==NexusDownloadV11RetirementRecovery.Cause.ACKNOWLEDGED&&reservation!=true)return@tx false
        // Old exact members may have become current again during source
        // rediscovery. The reviewed append contains them; retain ownership
        // through the verified replacement without rewriting source SHA.
        val active=activeRetirementBindings(db,prior.id)
        if(active.any{it.work!=workId||it.member !in prior.members||it.member !in replacement.members})return@tx false
        for(row in active)redirectRetirementBinding(db,row,prior.id,replacement.id,json(row.metadata).put("equivalentBookAppend",JSONObject()
            .put("oldObject",prior.id).put("oldSha",old.sha256).put("newObject",replacement.id).put("newSha",new.sha256)))
        retainRetirement(db,"book",workId,workId,prior.id,replacement.id,resolution)
        db.update("objects",values("valid" to false),"id=?",arrayOf(prior.id.toString()))
        db.update("book_packages",values("retired_by" to replacement.id),"work_id=? AND object_id=?",arrayOf(workId,prior.id.toString()))
        db.delete("book_retirement_reservations","object_id=? AND work_id=? AND replacement_id=?",
            arrayOf(prior.id.toString(),workId,replacement.id.toString()))
        true
    }
    /** An immutable delivered original is retained before a new revision
     * overwrites its active member binding. A different publisher/work/cut
     * cannot join this history by title or media-resolution similarity. */
    private data class MediaPackage(val work:String,val id:Long,val member:String,val metadata:String,val receipt:Receipt,val retiredBy:Long?)
    private fun retainMediaPackage(db:SQLiteDatabase,work:String,member:String,id:Long,metadata:String,at:Long){
        db.insertWithOnConflict("media_packages",null,values("work_id" to work,"member_id" to member,"object_id" to id,
            "metadata" to metadata,"recorded" to at),SQLiteDatabase.CONFLICT_IGNORE)
    }
    private fun retainMediaBindings(db:SQLiteDatabase,w:Work,selected:Set<String>){
        if(!w.completeInventory||selected.isEmpty())return
        val eligible=w.members.filter{it.id in selected&&(it.method=="pixiv-ugoira"&&it.mime=="application/zip"&&
            w.module=="Artworks"&&w.kind=="animation"&&w.members.size==1&&it.name.endsWith(".ugoira.zip",true)||it.mime.let{mime->mime.startsWith("video/")||mime in
            setOf("image/jpeg","image/png","image/apng","image/webp","image/gif","audio/flac","audio/x-flac","audio/wav","audio/x-wav","audio/wave","audio/vnd.wave","audio/mp4","audio/x-m4a","audio/m4a")})}
        data class Prior(val id:Long,val metadata:String,val at:Long)
        for(member in eligible.map{it.id}){
            for(row in query(db,"""SELECT b.object_id,b.metadata,b.verified_at FROM bindings b JOIN objects o ON o.id=b.object_id
                JOIN object_modules om ON om.object_id=o.id WHERE b.work_id=? AND b.member_id=? AND o.valid=1 AND om.module=?
                AND NOT EXISTS(SELECT 1 FROM media_packages p WHERE p.work_id=b.work_id AND p.member_id=b.member_id AND p.object_id=b.object_id)""",
                listOf(w.id,member,w.module)){Prior(it.n("object_id"),it.s("metadata"),it.n("verified_at"))})
                if(!json(row.metadata).has("episodeAssemblySupersession"))
                    retainMediaPackage(db,w.id,member,row.id,row.metadata,row.at)
        }
    }
    private fun mediaPackages(db:SQLiteDatabase,work:String):List<MediaPackage> = query(db,
        """SELECT p.member_id,p.object_id,p.metadata,p.retired_by,o.* FROM media_packages p JOIN objects o ON o.id=p.object_id
            WHERE p.work_id=? ORDER BY p.recorded DESC,p.object_id""",listOf(work)){
        MediaPackage(work,it.n("object_id"),it.s("member_id"),it.s("metadata"),receipt(it),it.number("retired_by"))
    }
    /** The publisher itself declared a stable work identifier and exact
     * version on this same selected landing URL. Both independent catalogue
     * rows must carry that witness before different edition IDs can join. */
    private fun mediaPublisherWitness(w:Work):JSONObject?{
        val p=json(w.metadata).optJSONObject("publisherMediaEdition")?:return null
        if(p.optString("schema")!="nexus.publisher-media-edition/1"||p.optString("sourceId")!=w.sourceId||
            p.optString("version")!=w.edition||p.optString("publisherIdentity").isBlank()||p.optString("landingUrl").isBlank()||
            w.identity!=w.sourceId+":"+p.optString("landingUrl"))return null
        return p
    }
    fun comparablePublisherMedia(a:Work,b:Work):Boolean{
        if(a.module!=b.module||a.id==b.id||!completeWork(a)||!completeWork(b)||
            a.members.size!=1||b.members.size!=1||a.members.any{!it.mime.startsWith("video/")}||b.members.any{!it.mime.startsWith("video/")})return false
        val x=mediaPublisherWitness(a)?:return false;val y=mediaPublisherWitness(b)?:return false
        val samePublisher=a.sourceId==b.sourceId&&a.identity==b.identity&&a.edition!=b.edition&&
            x.optString("publisherIdentity")==y.optString("publisherIdentity")&&x.optString("landingUrl")==y.optString("landingUrl")
        if(samePublisher)return true
        // A globally identified work can appear at independent mirror URLs.
        // This is only an invitation to compare actual decoded footage and
        // audio, never evidence to retire either file without verification.
        val global=NexusVideoEditionPolicy.globalWorkIdentity(x.optString("publisherIdentity"))?:return false
        return a.sourceId!=b.sourceId&&global==NexusVideoEditionPolicy.globalWorkIdentity(y.optString("publisherIdentity"))
    }
    fun comparablePublisherNonvideo(a:Work,b:Work):Boolean{
        if(a.module!=b.module||a.module !in setOf("Artworks","Cosplays","Audio")||a.id==b.id||
            !completeWork(a)||!completeWork(b)||a.members.size!=1||b.members.size!=1)return false
        val raster=setOf("image/jpeg","image/png","image/apng","image/webp","image/gif")
        val audio=setOf("audio/flac","audio/x-flac","audio/wav","audio/x-wav","audio/wave","audio/vnd.wave","audio/mp4","audio/x-m4a","audio/m4a")
        val admitted=if(a.module=="Audio")audio else raster
        if(a.members.single().mime !in admitted||b.members.single().mime !in admitted)return false
        val x=mediaPublisherWitness(a)?:return false;val y=mediaPublisherWitness(b)?:return false
        return x.optBoolean("directNonvideo")&&y.optBoolean("directNonvideo")&&
            x.optString("publisherIdentity")==y.optString("publisherIdentity")&&x.optString("landingUrl")==y.optString("landingUrl")
    }
    fun mediaPredecessors(w:Work,memberId:String):List<Published> = tx{db->
        if(!w.completeInventory||w.members.count{it.id==memberId}!=1)return@tx emptyList()
        retainMediaBindings(db,w,setOf(memberId))
        val history=mediaPackages(db,w.id).filter{it.member==memberId}.toMutableList()
        if(w.members.size==1&&mediaPublisherWitness(w)!=null){
            val local=query(db,"SELECT * FROM works WHERE source_id=? AND identity=? AND module=? AND id<>? AND inventory=1 AND removed=0",
                listOf(w.sourceId,w.identity,w.module,w.id)){work(db,it)}
            val id=mediaPublisherWitness(w)?.optString("publisherIdentity").orEmpty()
            val global=NexusVideoEditionPolicy.globalWorkIdentity(id)
            val landing=mediaPublisherWitness(w)?.optString("landingUrl").orEmpty()
            val crossTerms=when{
                global!=null&&w.members.single().mime.startsWith("video/")->listOf(id,java.net.URI(global).rawPath)
                mediaPublisherWitness(w)?.optBoolean("directNonvideo")==true&&landing.isNotBlank()->listOf(landing)
                else->emptyList()
            }
            val mirrors=if(crossTerms.isEmpty())emptyList()else
                query(db,"SELECT * FROM works WHERE module=? AND source_id<>? AND inventory=1 AND removed=0 AND ("+
                    crossTerms.joinToString(" OR "){"instr(metadata,?)>0"}+")",listOf(w.module,w.sourceId)+crossTerms){work(db,it)}
            val related=(local+mirrors).distinctBy{it.id}
            for(prior in related.filter{comparablePublisherMedia(it,w)||comparablePublisherNonvideo(it,w)}){
                val member=prior.members.single().id;retainMediaBindings(db,prior,setOf(member))
                history+=mediaPackages(db,prior.id).filter{it.member==member}
            }
        }
        history.filter{p->p.retiredBy==null&&!json(p.metadata).has("episodeAssemblySupersession")&&query(db,"SELECT id FROM objects WHERE id=? AND valid=1",listOf(p.id.toString())){it.n("id")}.isNotEmpty()}
            .distinctBy{it.id}.map{Published(listOf(it.member),it.receipt,json(it.metadata).put("mediaPredecessorWork",it.work).toString())}
    }
    /** A decoded correspondence selects a catalogue rendition while
     * preserving two independently verified remote objects. Never installs
     * ownership aliases or retirement reservations. Current exact receipt
     * and current publisher authority must both survive the transaction. */
    fun recordDecodedCutPreference(a:Work,aMember:String,aReceipt:Receipt,b:Work,bMember:String,bReceipt:Receipt,
                                   cutKey:String,proof:JSONObject):Boolean=tx{db->
        if(a.id==b.id||aReceipt.account!=bReceipt.account||aReceipt.account!=currentBrowser()||aReceipt.remoteId==bReceipt.remoteId||
            proof.optString("schema")!="nexus.decoded-cut-preference/1"||proof.optBoolean("exactEquivalence",true)||
            proof.optBoolean("retirementAuthorized",true)||proof.optInt("preferred",-1) !in 0..1||
            !proof.optString("digest").matches(Regex("[0-9a-f]{64}")))return@tx false
        val currentA=query(db,"SELECT * FROM works WHERE id=? AND removed=0",listOf(a.id)){work(db,it)}.singleOrNull()?:return@tx false
        val currentB=query(db,"SELECT * FROM works WHERE id=? AND removed=0",listOf(b.id)){work(db,it)}.singleOrNull()?:return@tx false
        if(currentA.metadata!=a.metadata||currentB.metadata!=b.metadata||currentA.members.singleOrNull()?.id!=aMember||
            currentB.members.singleOrNull()?.id!=bMember||!comparablePublisherMedia(currentA,currentB))return@tx false
        fun retained(work:String,member:String,receipt:Receipt):MediaPackage?=
            mediaPackages(db,work).singleOrNull{p->p.member==member&&p.retiredBy==null&&sameReceipt(p.receipt,receipt)&&
                query(db,"""SELECT o.id FROM objects o JOIN bindings b ON b.object_id=o.id
                    JOIN members m ON m.work_id=b.work_id AND m.id=b.member_id AND m.version=b.version
                    WHERE o.id=? AND o.valid=1 AND m.work_id=? AND m.id=? AND m.active=1 AND m.removed=0""",
                    listOf(p.id.toString(),work,member)){it.n("id")}.isNotEmpty()}
        val old=retained(a.id,aMember,aReceipt)?:return@tx false
        val fresh=retained(b.id,bMember,bReceipt)?:return@tx false
        // Pair evidence is retained for each exact package. A future
        // independent source comparison must replace it with current proof,
        // never infer that a changed remote object retains its preference.
        val preferred=proof.getInt("preferred")
        fun retain(p:MediaPackage,peer:MediaPackage,index:Int){
            val meta=json(p.metadata).put("mediaCutPreference",JSONObject().put("schema","nexus.decoded-cut-preference-binding/1")
                .put("key",cutKey).put("peerWork",peer.work).put("peerObject",peer.id).put("peerSha",peer.receipt.sha256)
                .put("objectSha",p.receipt.sha256).put("preferred",preferred==index).put("proof",proof))
            require(db.update("media_packages",values("metadata" to meta.toString()),"work_id=? AND member_id=? AND object_id=? AND retired_by IS NULL",
                arrayOf(p.work,p.member,p.id.toString()))==1)
        }
        retain(old,fresh,0);retain(fresh,old,1);true
    }
    private val currentCutPreferenceRank="""CASE WHEN EXISTS(
        SELECT 1 FROM media_packages p JOIN objects o ON o.id=p.object_id
        JOIN media_packages peer ON peer.work_id=json_extract(CASE WHEN json_valid(p.metadata) THEN p.metadata ELSE '{}' END,'$.mediaCutPreference.peerWork') AND
            peer.object_id=json_extract(CASE WHEN json_valid(p.metadata) THEN p.metadata ELSE '{}' END,'$.mediaCutPreference.peerObject')
        JOIN objects other ON other.id=peer.object_id
        WHERE p.work_id=w.id AND w.removed=0 AND p.retired_by IS NULL AND peer.retired_by IS NULL AND o.valid=1 AND other.valid=1 AND o.account=? AND other.account=o.account AND
            EXISTS(SELECT 1 FROM bindings b JOIN members m ON m.work_id=b.work_id AND m.id=b.member_id AND m.version=b.version
                WHERE b.object_id=p.object_id AND m.work_id=p.work_id AND m.id=p.member_id AND m.active=1 AND m.removed=0) AND
            EXISTS(SELECT 1 FROM bindings b JOIN members m ON m.work_id=b.work_id AND m.id=b.member_id AND m.version=b.version
                JOIN works pw ON pw.id=m.work_id WHERE b.object_id=peer.object_id AND m.work_id=peer.work_id AND m.id=peer.member_id
                AND m.active=1 AND m.removed=0 AND pw.removed=0) AND
            json_extract(CASE WHEN json_valid(p.metadata) THEN p.metadata ELSE '{}' END,'$.mediaCutPreference.schema')='nexus.decoded-cut-preference-binding/1' AND
            json_extract(CASE WHEN json_valid(p.metadata) THEN p.metadata ELSE '{}' END,'$.mediaCutPreference.preferred')=1 AND
            json_extract(CASE WHEN json_valid(p.metadata) THEN p.metadata ELSE '{}' END,'$.mediaCutPreference.objectSha')=o.sha AND json_extract(CASE WHEN json_valid(p.metadata) THEN p.metadata ELSE '{}' END,'$.mediaCutPreference.peerSha')=other.sha AND
            json_extract(CASE WHEN json_valid(peer.metadata) THEN peer.metadata ELSE '{}' END,'$.mediaCutPreference.peerObject')=p.object_id AND
            json_extract(CASE WHEN json_valid(peer.metadata) THEN peer.metadata ELSE '{}' END,'$.mediaCutPreference.objectSha')=other.sha AND
            json_extract(CASE WHEN json_valid(peer.metadata) THEN peer.metadata ELSE '{}' END,'$.mediaCutPreference.peerSha')=o.sha AND
            json_extract(CASE WHEN json_valid(peer.metadata) THEN peer.metadata ELSE '{}' END,'$.mediaCutPreference.key')=
                json_extract(CASE WHEN json_valid(p.metadata) THEN p.metadata ELSE '{}' END,'$.mediaCutPreference.key') AND
            json_extract(CASE WHEN json_valid(peer.metadata) THEN peer.metadata ELSE '{}' END,'$.mediaCutPreference.preferred')=0
        ) THEN 1 ELSE 0 END"""
    private fun mediaRetirement(db:SQLiteDatabase,workId:String,memberId:String,old:Receipt,new:Receipt):Pair<MediaPackage,MediaPackage>?{
        if(old.account!=new.account||old.remoteId==new.remoteId)return null
        val replacement=mediaPackages(db,workId).singleOrNull{it.member==memberId&&sameReceipt(it.receipt,new)}?:return null
        val proof=json(replacement.metadata);val oldWork=proof.optString("mediaEarlierWork",workId);val oldMember=proof.optString("mediaEarlierMember",memberId)
        val prior=mediaPackages(db,oldWork).filter{sameReceipt(it.receipt,old)&&it.member==oldMember}.distinctBy{it.id}.singleOrNull()?:return null
        if(!proof.optBoolean("mediaEditionCandidate")||proof.optString("mediaEarlierSha")!=old.sha256||proof.optString("mediaReplacementJournal").isBlank())return null
        val cross=oldWork!=workId
        if(!cross&&oldMember!=memberId)return null
        if(cross){
            val a=query(db,"SELECT * FROM works WHERE id=? AND removed=0",listOf(oldWork)){work(db,it)}.singleOrNull()?:return null
            val b=query(db,"SELECT * FROM works WHERE id=? AND removed=0",listOf(workId)){work(db,it)}.singleOrNull()?:return null
            if(!(comparablePublisherMedia(a,b)||comparablePublisherNonvideo(a,b))||a.members.single().id!=oldMember||b.members.single().id!=memberId)return null
        }
        if(prior.retiredBy!=null&&prior.retiredBy!=replacement.id||replacement.retiredBy!=null)return null
        if(query(db,"SELECT object_id FROM episode_source_retirements WHERE object_id IN (?,?) OR (replacement_id=? AND disposition IS NULL)",listOf(prior.id.toString(),replacement.id.toString(),prior.id.toString())){it.n("object_id")}.isNotEmpty())return null
        val matching=query(db,"SELECT work_id,member_id,replacement_id FROM media_retirement_reservations WHERE object_id=?",listOf(prior.id.toString())){
            Triple(it.s("work_id"),it.s("member_id"),it.n("replacement_id"))}.singleOrNull()
        if(matching!=null&&matching!=Triple(workId,memberId,replacement.id))return null
        if(query(db,"SELECT object_id FROM media_retirement_reservations WHERE object_id=? UNION SELECT object_id FROM book_retirement_reservations WHERE object_id=? OR object_id=?",
            listOf(replacement.id.toString(),prior.id.toString(),replacement.id.toString())){it.n("object_id")}.isNotEmpty())return null
        if(query(db,"SELECT id FROM objects WHERE id=? AND valid=1",listOf(replacement.id.toString())){it.n("id")}.isEmpty())return null
        if(query(db,"SELECT inventory FROM works WHERE id=? AND removed=0",listOf(workId)){it.b("inventory")}.singleOrNull()!=true)return null
        fun exactActiveBinding(work:String,member:String,id:Long):Boolean{
            val current=states(db,work);if(current[member]?.let{it.verified&&!it.removed}!=true)return false
            return query(db,"""SELECT b.object_id FROM bindings b JOIN members m ON m.work_id=b.work_id AND m.id=b.member_id AND m.version=b.version
                WHERE m.work_id=? AND m.id=? AND m.active=1""",listOf(work,member)){it.n("object_id")}==listOf(id)
        }
        if(!exactActiveBinding(workId,memberId,replacement.id))return null
        if(cross&&!exactActiveBinding(oldWork,oldMember,if(prior.retiredBy==replacement.id)replacement.id else prior.id))return null
        val active=query(db,"""SELECT b.work_id,b.member_id FROM bindings b JOIN members m ON m.work_id=b.work_id AND m.id=b.member_id AND m.version=b.version
            WHERE b.object_id=? AND m.active=1""",listOf(prior.id.toString())){it.s("work_id") to it.s("member_id")}
        val allowed=if(cross&&prior.retiredBy==null)setOf(oldWork to oldMember)else emptySet()
        return if(active.toSet()!=allowed)null else prior to replacement
    }
    fun canRetireMediaPredecessor(workId:String,memberId:String,old:Receipt,new:Receipt)=mediaRetirement(readableDatabase,workId,memberId,old,new)!=null
    fun reserveMediaRetirement(workId:String,memberId:String,old:Receipt,new:Receipt):Boolean=tx{db->
        val (prior,replacement)=mediaRetirement(db,workId,memberId,old,new)?:return@tx false
        if(prior.retiredBy==replacement.id)return@tx true
        db.insertWithOnConflict("media_retirement_reservations",null,values("object_id" to prior.id,"work_id" to workId,"member_id" to memberId,
            "replacement_id" to replacement.id,"created" to System.currentTimeMillis()),SQLiteDatabase.CONFLICT_IGNORE)
        query(db,"SELECT object_id FROM media_retirement_reservations WHERE object_id=? AND work_id=? AND member_id=? AND replacement_id=?",
            listOf(prior.id.toString(),workId,memberId,replacement.id.toString())){it.n("object_id")}.isNotEmpty()
    }
    fun markMediaRetirementStarted(workId:String,memberId:String,old:Receipt,new:Receipt):Boolean=tx{db->
        val (prior,replacement)=mediaRetirement(db,workId,memberId,old,new)?:return@tx false
        if(prior.retiredBy==replacement.id)return@tx true
        db.update("media_retirement_reservations",values("started" to true),"object_id=? AND work_id=? AND member_id=? AND replacement_id=?",
            arrayOf(prior.id.toString(),workId,memberId,replacement.id.toString()))==1
    }
    fun releaseMediaRetirement(workId:String,memberId:String,old:Receipt,new:Receipt):Boolean=tx{db->
        val prior=query(db,"SELECT id FROM objects WHERE account=? AND remote_id=? AND sha=? AND bytes=? AND checksum=?",
            listOf(old.account,old.remoteId.toString(),old.sha256,old.bytes.toString(),old.checksum)){it.n("id")}.singleOrNull()?:return@tx false
        val replacement=mediaPackages(db,workId).singleOrNull{it.member==memberId&&sameReceipt(it.receipt,new)}?:return@tx false
        db.delete("media_retirement_reservations","object_id=? AND work_id=? AND member_id=? AND replacement_id=? AND started=0",
            arrayOf(prior.toString(),workId,memberId,replacement.id.toString()))==1
    }
    private fun committedMedia(db:SQLiteDatabase,workId:String,memberId:String,old:Receipt,new:Receipt):Pair<MediaPackage,MediaPackage>?{
        val replacement=mediaPackages(db,workId).singleOrNull{it.member==memberId&&sameReceipt(it.receipt,new)}?:return null
        val proof=json(replacement.metadata);val oldWork=proof.optString("mediaEarlierWork",workId);val oldMember=proof.optString("mediaEarlierMember").takeIf{it.isNotBlank()}
        // Pre-cross-edition metadata omitted the earlier member ID. An
        // exact unique historical receipt and already committed relation
        // can still establish this local-only recovery, never a new delete.
        val prior=mediaPackages(db,oldWork).filter{(oldMember==null||it.member==oldMember)&&sameReceipt(it.receipt,old)}.distinctBy{it.id}.singleOrNull()?:return null
        return if(prior.retiredBy==replacement.id)prior to replacement else null
    }
    private fun requestedMedia(db:SQLiteDatabase,workId:String,memberId:String,old:Receipt,new:Receipt):Pair<MediaPackage,MediaPackage>?{
        val replacement=mediaPackages(db,workId).singleOrNull{it.member==memberId&&sameReceipt(it.receipt,new)}?:return null
        val proof=json(replacement.metadata);val oldWork=proof.optString("mediaEarlierWork",workId);val oldMember=proof.optString("mediaEarlierMember").takeIf{it.isNotBlank()}
        val prior=mediaPackages(db,oldWork).filter{(oldMember==null||it.member==oldMember)&&sameReceipt(it.receipt,old)}.distinctBy{it.id}.singleOrNull()?:return null
        if(prior.retiredBy!=null||replacement.retiredBy!=null||proof.optString("mediaEarlierSha")!=old.sha256||proof.optString("mediaReplacementJournal").isBlank())return null
        if(query(db,"SELECT id FROM objects WHERE id=? AND valid=1",listOf(replacement.id.toString())){it.n("id")}.isEmpty())return null
        if(query(db,"SELECT object_id FROM media_retirement_reservations WHERE object_id=? AND work_id=? AND member_id=? AND replacement_id=?",
            listOf(prior.id.toString(),workId,memberId,replacement.id.toString())){it.n("object_id")}.isEmpty())return null
        return prior to replacement
    }
    fun pendingMediaRetirement(workId:String,memberId:String,old:Receipt,new:Receipt)=requestedMedia(readableDatabase,workId,memberId,old,new)!=null
    fun committedMediaRetirement(workId:String,memberId:String,old:Receipt,new:Receipt):CommittedRetirement?{
        val db=readableDatabase;val (prior,replacement)=committedMedia(db,workId,memberId,old,new)?:return null
        return CommittedRetirement(savedRetirement(db,"media",workId,prior.id,replacement.id))
    }
    fun retireMediaPredecessor(workId:String,memberId:String,old:Receipt,new:Receipt,resolution:NexusDownloadV11RetirementRecovery.Resolution):Boolean=tx{db->
        committedMedia(db,workId,memberId,old,new)?.let{(prior,replacement)->retainRetirement(db,"media",workId,prior.work,prior.id,replacement.id,resolution);return@tx true}
        val (prior,replacement)=mediaRetirement(db,workId,memberId,old,new)?:requestedMedia(db,workId,memberId,old,new)?:return@tx false
        val reservation=query(db,"SELECT started FROM media_retirement_reservations WHERE object_id=? AND work_id=? AND member_id=? AND replacement_id=?",
            listOf(prior.id.toString(),workId,memberId,replacement.id.toString())){it.b("started")}.singleOrNull()
        if(reservation==null||resolution.cause==NexusDownloadV11RetirementRecovery.Cause.ACKNOWLEDGED&&reservation!=true)return@tx false
        // A source revision may change after the deletion request. Only
        // the originally admitted old source member may still refer to the
        // missing exact object; keep its observed SHA/version and explicitly
        // alias that member to the verified superior copy, never a new cut.
        val active=activeRetirementBindings(db,prior.id)
        if(active.any{it.work!=prior.work||it.member!=prior.member})return@tx false
        for(row in active){
            val alias=json(row.metadata).put("equivalentEditionSupersession",JSONObject().put("oldObject",prior.id).put("oldOriginalSha",old.sha256)
                .put("oldOriginalBytes",old.bytes).put("newWork",workId).put("newMember",memberId).put("newObject",replacement.id)
                .put("newSha",new.sha256).put("newBytes",new.bytes).put("journal",json(replacement.metadata).getString("mediaReplacementJournal")))
            redirectRetirementBinding(db,row,prior.id,replacement.id,alias)
        }
        retainRetirement(db,"media",workId,prior.work,prior.id,replacement.id,resolution)
        db.update("objects",values("valid" to false),"id=?",arrayOf(prior.id.toString()))
        db.update("media_packages",values("retired_by" to replacement.id),"work_id=? AND object_id=?",arrayOf(prior.work,prior.id.toString()))
        db.delete("media_retirement_reservations","object_id=? AND work_id=? AND member_id=? AND replacement_id=?",
            arrayOf(prior.id.toString(),workId,memberId,replacement.id.toString()))
        true
    }
    /** Exact certified episode custody. Source aliases are not identical
     * bytes: keep the original input SHA/extent and its assembly ranges. */
    data class EpisodeRetirement(val started:Boolean,val resolution:NexusDownloadV11RetirementRecovery.Resolution?)
    private fun episodeObject(db:SQLiteDatabase,r:Receipt):Long?=query(db,"SELECT id FROM objects WHERE account=? AND remote_id=? AND sha=? AND bytes=? AND checksum=?",
        listOf(r.account,r.remoteId.toString(),r.sha256,r.bytes.toString(),r.checksum)){it.n("id")}.singleOrNull()
    private fun ensureEpisodeObject(db:SQLiteDatabase,r:Receipt,validWhenNew:Boolean):Long{
        require(r.account.isNotBlank()&&r.remoteId>0&&r.bytes>0&&sha(r.sha256)!=null&&r.checksum.matches(Regex("[0-9a-f]{32}")))
        episodeObject(db,r)?.let{return it}
        return db.insertOrThrow("objects",null,values("account" to r.account,"path" to r.path,"remote_id" to r.remoteId,"bytes" to r.bytes,"sha" to r.sha256,
            "checksum" to r.checksum,"module" to "episode-assembly","verified_at" to System.currentTimeMillis(),"valid" to validWhenNew))
    }
    private fun episodeRetirement(db:SQLiteDatabase,oldId:Long,newId:Long,certificate:String):EpisodeRetirement?=query(db,
        "SELECT started,disposition,path,observed_at FROM episode_source_retirements WHERE object_id=? AND replacement_id=? AND certificate=?",listOf(oldId.toString(),newId.toString(),certificate)){
        EpisodeRetirement(it.b("started"),it.optional("disposition")?.let{cause->NexusDownloadV11RetirementRecovery.Resolution(NexusDownloadV11RetirementRecovery.cause(cause),it.s("path"),it.n("observed_at"))})
    }.singleOrNull()
    fun episodeRetirement(old:Receipt,new:Receipt,certificate:String):EpisodeRetirement?{
        val db=readableDatabase;val a=episodeObject(db,old)?:return null;val b=episodeObject(db,new)?:return null
        return episodeRetirement(db,a,b,certificate)
    }
    private fun episodeBindingsEligible(db:SQLiteDatabase,id:Long):Boolean{
        // A game component, archive, non-video asset or a required relative
        // package path cannot be replaced by an episode membership alias.
        return query(db,"""SELECT b.work_id FROM bindings b JOIN members m ON m.work_id=b.work_id AND m.id=b.member_id AND m.version=b.version
            JOIN works w ON w.id=m.work_id WHERE b.object_id=? AND m.active=1 AND
            (m.mime NOT LIKE 'video/%' OR COALESCE(m.destination,w.module) NOT IN ('Artworks','Cosplays','Porn','Hentai') OR m.relative_path LIKE '%/%') LIMIT 1""",
            listOf(id.toString())){it.s("work_id")}.isEmpty()
    }
    fun reserveEpisodeRetirement(old:Receipt,new:Receipt,certificate:String,sourceLocation:Long,outputLocation:Long,metadata:String):Boolean=tx{db->
        require(old.account==new.account&&old.remoteId!=new.remoteId&&old.sha256!=new.sha256&&sha(certificate)!=null&&sourceLocation>0&&outputLocation>0)
        val a=ensureEpisodeObject(db,old,false);val b=ensureEpisodeObject(db,new,true)
        val existing=episodeRetirement(db,a,b,certificate);if(existing!=null)return@tx true
        if(query(db,"SELECT id FROM objects WHERE id=? AND valid=1",listOf(b.toString())){it.n("id")}.isEmpty()||!episodeBindingsEligible(db,a))return@tx false
        if(query(db,"""SELECT object_id FROM episode_source_retirements WHERE object_id IN (?,?) OR (replacement_id=? AND disposition IS NULL)
            UNION SELECT object_id FROM book_retirement_reservations WHERE object_id IN (?,?)
            UNION SELECT object_id FROM media_retirement_reservations WHERE object_id IN (?,?)
            UNION SELECT object_id FROM book_packages WHERE object_id IN (?,?) AND retired_by IS NOT NULL
            UNION SELECT object_id FROM media_packages WHERE object_id IN (?,?) AND retired_by IS NOT NULL""",
            listOf(a.toString(),b.toString(),a.toString())+List(4){listOf(a.toString(),b.toString())}.flatten()){it.n("object_id")}.isNotEmpty())return@tx false
        db.insertOrThrow("episode_source_retirements",null,values("object_id" to a,"replacement_id" to b,"certificate" to certificate,"source_location" to sourceLocation,
            "output_location" to outputLocation,"metadata" to metadata,"created" to System.currentTimeMillis()));true
    }
    /** A later mirror of the exact source bytes is satisfied by the
     * verified assembled result. Do not claim that result has those bytes,
     * and do not infer equivalence from similar episode titles. */
    private fun assembledEpisode(db:SQLiteDatabase,account:String,hash:String,bytes:Long):Pair<Receipt,JSONObject>?{
        if(account.isBlank()||sha(hash)==null||bytes<=0)return null
        val matches=query(db,"""SELECT output.*,source.sha AS source_sha,source.bytes AS source_bytes,
            e.certificate,e.metadata AS incorporation,e.source_location,e.output_location FROM episode_source_retirements e
            JOIN objects source ON source.id=e.object_id JOIN objects output ON output.id=e.replacement_id
            WHERE source.account=? AND source.sha=? AND source.bytes=? AND source.valid=0
            AND output.account=source.account AND output.valid=1 AND e.disposition IS NOT NULL
            AND NOT EXISTS(SELECT 1 FROM episode_source_retirements next WHERE next.object_id=output.id)
            AND NOT EXISTS(SELECT 1 FROM media_retirement_reservations r WHERE r.object_id=output.id)
            AND NOT EXISTS(SELECT 1 FROM book_retirement_reservations r WHERE r.object_id=output.id)""",
            listOf(account,hash,bytes.toString())){r->
                val result=receipt(r)
                result to JSONObject().put("certificate",r.s("certificate")).put("exactSourceSha",r.s("source_sha"))
                    .put("exactSourceBytes",r.n("source_bytes")).put("sourceLocation",r.n("source_location"))
                    .put("assembledSha",result.sha256).put("assembledBytes",result.bytes)
                    .put("assembledLocation",r.n("output_location")).put("incorporation",json(r.s("incorporation")))
                    .put("identicalOriginalBytes",false)}
        // Conflicting independent assemblies are left to ordinary evidence
        // rather than selecting whichever catalogue row happens to be first.
        return matches.singleOrNull()
    }
    fun assembledEpisode(account:String,hash:String,bytes:Long,memberId:String):Published?{
        if(isRemovedOriginal(hash,bytes))return null
        val (receipt,alias)=assembledEpisode(readableDatabase,account,hash,bytes)?:return null
        return Published(listOf(memberId),receipt,JSONObject().put("episodeAssemblySupersession",alias).toString())
    }
    fun markEpisodeRetirementStarted(old:Receipt,new:Receipt,certificate:String):Boolean=tx{db->
        val a=episodeObject(db,old)?:return@tx false;val b=episodeObject(db,new)?:return@tx false
        if(!episodeBindingsEligible(db,a)||query(db,"SELECT id FROM objects WHERE id=? AND valid=1",listOf(b.toString())){it.n("id")}.isEmpty())return@tx false
        db.update("episode_source_retirements",values("started" to true),"object_id=? AND replacement_id=? AND certificate=? AND disposition IS NULL",arrayOf(a.toString(),b.toString(),certificate))==1
    }
    fun releaseEpisodeRetirement(old:Receipt,new:Receipt,certificate:String)=tx{db->
        val a=episodeObject(db,old)?:return@tx false;val b=episodeObject(db,new)?:return@tx false
        db.delete("episode_source_retirements","object_id=? AND replacement_id=? AND certificate=? AND started=0 AND disposition IS NULL",arrayOf(a.toString(),b.toString(),certificate))==1
    }
    fun finishEpisodeRetirement(old:Receipt,new:Receipt,certificate:String,result:NexusDownloadV11RetirementRecovery.Resolution):Boolean=tx{db->
        val a=episodeObject(db,old)?:return@tx false;val b=episodeObject(db,new)?:return@tx false
        val state=episodeRetirement(db,a,b,certificate)?:return@tx false
        if(state.resolution!=null){require(state.resolution==result);return@tx true}
        if(result.cause==NexusDownloadV11RetirementRecovery.Cause.ACKNOWLEDGED&&!state.started)return@tx false
        if(!episodeBindingsEligible(db,a)||query(db,"SELECT id FROM objects WHERE id=? AND valid=1",listOf(b.toString())){it.n("id")}.isEmpty())return@tx false
        val record=query(db,"SELECT metadata,source_location,output_location FROM episode_source_retirements WHERE object_id=?",listOf(a.toString())){
            Triple(it.s("metadata"),it.n("source_location"),it.n("output_location"))}.single()
        for(row in activeRetirementBindings(db,a)){
            val prior=json(row.metadata);val oldAlias=prior.optJSONObject("episodeAssemblySupersession")
            val alias=JSONObject().put("certificate",certificate).put("exactSourceSha",old.sha256).put("exactSourceBytes",old.bytes).put("sourceLocation",record.second)
                .put("assembledSha",new.sha256).put("assembledBytes",new.bytes).put("assembledLocation",record.third)
                .put("incorporation",json(record.first)).put("identicalOriginalBytes",false)
            if(oldAlias!=null)alias.put("previous",oldAlias)
            redirectRetirementBinding(db,row,a,b,prior.put("episodeAssemblySupersession",alias))
        }
        db.execSQL("INSERT OR IGNORE INTO object_modules(object_id,module) SELECT ?,module FROM object_modules WHERE object_id=?",arrayOf(b,a))
        db.update("objects",values("valid" to false),"id=?",arrayOf(a.toString()))
        require(db.update("episode_source_retirements",values("disposition" to result.cause.code,"path" to result.path,"observed_at" to result.observedAt),
            "object_id=? AND certificate=?",arrayOf(a.toString(),certificate))==1);true
    }
    fun finish(claim:Claim):Boolean=tx{db->
        if(!isCurrent(db,claim))return@tx false
        val current=states(db,claim.work.id)
        val all=claim.work.members.all{current[it.id]?.let{s->s.verified&&!s.removed}==true}
        if(all){
            db.update("works",values("error" to null,"retry_at" to 0L),"id=?",arrayOf(claim.work.id))
            db.delete("claims","token=?",arrayOf(claim.token))
        }
        all&&claim.work.completeInventory&&current.values.all{it.verified&&!it.removed}
    }
    fun forgetReceipt(receipt:Receipt)=tx{db->
        // Failed re-verification marks evidence uncertain/missing, not a
        // deliberate owner removal. Never create a reacquisition prohibition.
        val invalidated=db.update("objects",values("valid" to false),"account=? AND remote_id=? AND sha=? AND bytes=? AND valid=1",
            arrayOf(receipt.account,receipt.remoteId.toString(),receipt.sha256.lowercase(),receipt.bytes.toString()))
        if(invalidated>0){
            val affected=query(db,"SELECT source_id,module FROM storage_epochs"){it.s("source_id") to it.s("module")}
            affected.forEach{(source,module)->invalidateStorageDecision(db,source,module)}
        }
        Unit
    }
    fun isRemovedOriginal(sha256:String,bytes:Long):Boolean{
        val hash=sha(sha256)?:return false
        return query(readableDatabase,"SELECT sha FROM removed_originals WHERE sha=? AND bytes=?",
            listOf(hash,bytes.toString())){it.s("sha")}.isNotEmpty()
    }
    fun markRemoved(workId:String,memberId:String?=null)=tx{db->
        if(memberId==null)db.update("works",values("removed" to true),"id=?",arrayOf(workId))
        val filter="work_id=?"+if(memberId==null)""else " AND id=?"
        val args=listOfNotNull(workId,memberId)
        val members=query(db,"""SELECT COALESCE(m.sha,a.sha) AS sha,COALESCE(m.bytes,a.bytes) AS bytes
            FROM members m LEFT JOIN observed_originals a ON a.work_id=m.work_id AND a.member_id=m.id AND a.version=m.version
            WHERE m.$filter""".replace(" AND id="," AND m.id="),args){it.optional("sha") to it.number("bytes")}
        db.update("members",values("removed" to true),filter,args.toTypedArray())
        db.delete("rating_policy_members",filter.replace(" AND id="," AND member_id="),args.toTypedArray())
        db.delete("rating_policy_restores",filter.replace(" AND id="," AND member_id="),args.toTypedArray())
        for((hash,bytes) in members)if(hash!=null&&bytes!=null){
            db.insertWithOnConflict("removed_originals",null,values("sha" to hash,"bytes" to bytes,"created" to System.currentTimeMillis()),SQLiteDatabase.CONFLICT_IGNORE)
            db.update("removed_originals",values("removal_kind" to "owner","rating_proof" to null),"sha=? AND bytes=?",arrayOf(hash,bytes.toString()))
        }
        db.delete("claims","work_id=?",arrayOf(workId))
        Unit
    }
    fun restoreRemoved(workId:String,memberId:String?=null)=tx{db->
        val filter="work_id=?"+if(memberId==null)""else " AND id=?"
        val args=listOfNotNull(workId,memberId)
        val now=System.currentTimeMillis()
        // Scope to the requested work/member and actual current member
        // version. Policy outputs may not equal their constituent member
        // hashes, so retain exact old removed output bindings as well.
        val restored=query(db,"""SELECT m.work_id,m.id,m.version,COALESCE(m.sha,a.sha) AS hash,COALESCE(m.bytes,a.bytes) AS extent
            FROM members m LEFT JOIN observed_originals a ON a.work_id=m.work_id AND a.member_id=m.id AND a.version=m.version
            WHERE m.$filter AND m.active=1 AND (m.removed=1 OR EXISTS(SELECT 1 FROM removed_originals r
                WHERE r.sha=COALESCE(m.sha,a.sha) AND r.bytes=COALESCE(m.bytes,a.bytes)))
            UNION SELECT m.work_id,m.id,m.version,p.original_sha,p.original_bytes FROM rating_policy_members p
                JOIN members m ON m.work_id=p.work_id AND m.id=p.member_id AND m.version=p.version
                WHERE m.$filter AND m.active=1
            UNION SELECT m.work_id,m.id,m.version,o.sha,o.bytes FROM bindings b
                JOIN members m ON m.work_id=b.work_id AND m.id=b.member_id AND m.version=b.version
                JOIN objects o ON o.id=b.object_id WHERE m.$filter AND m.active=1 AND o.valid=0
                AND EXISTS(SELECT 1 FROM removed_originals r WHERE r.sha=o.sha AND r.bytes=o.bytes)""".replace(" AND id="," AND m.id="),args+args+args){
            listOf(it.s("work_id"),it.s("id"),it.s("version"),it.optional("hash"),it.number("extent")?.toString())}
        for(row in restored){
            val hash=row[3]?.takeIf{sha(it)==it}?:continue
            val extent=row[4]?.toLongOrNull()?.takeIf{it>0L}?:continue
            db.insertWithOnConflict("rating_policy_restores",null,values("work_id" to row[0],"member_id" to row[1],
                "version" to row[2],"original_sha" to hash,"original_bytes" to extent,"restored_at" to now),SQLiteDatabase.CONFLICT_REPLACE)
        }
        val removed=query(db,"""SELECT COALESCE(m.sha,a.sha) AS sha,COALESCE(m.bytes,a.bytes) AS bytes
            FROM members m LEFT JOIN observed_originals a ON a.work_id=m.work_id AND a.member_id=m.id AND a.version=m.version
            WHERE m.$filter""".replace(" AND id="," AND m.id="),args){it.optional("sha") to it.number("bytes")}
        for((hash,bytes) in removed)if(hash!=null&&bytes!=null)
            db.delete("removed_originals","sha=? AND bytes=?",arrayOf(hash,bytes.toString()))
        // An explicitly restored work may regenerate a translated, assembled,
        // or otherwise derived output. Release its own exact output tombstone
        // as well; restoring one member must not clear a composite package
        // still representing other, unselected members of the same work.
        val ownerOutputs=query(db,"""SELECT DISTINCT o.sha,o.bytes FROM bindings b JOIN objects o ON o.id=b.object_id
            JOIN members m ON m.work_id=b.work_id AND m.id=b.member_id AND m.version=b.version
            WHERE m.$filter AND m.active=1 AND o.valid=0""".replace(" AND id="," AND m.id=")+
            (if(memberId==null)"" else """ AND NOT EXISTS(SELECT 1 FROM bindings sibling JOIN members other
                ON other.work_id=sibling.work_id AND other.id=sibling.member_id AND other.version=sibling.version
                WHERE sibling.object_id=o.id AND sibling.work_id=b.work_id AND other.active=1 AND other.id<>m.id)"""),args){
            it.s("sha") to it.n("bytes")}
        for((hash,bytes)in ownerOutputs)db.delete("removed_originals","sha=? AND bytes=? AND removal_kind='owner'",arrayOf(hash,bytes.toString()))
        val policyFilter=filter.replace(" AND id="," AND member_id=")
        val policyObjects=query(db,"SELECT DISTINCT original_sha,original_bytes FROM rating_policy_members WHERE $policyFilter",args){
            it.s("original_sha") to it.n("original_bytes")}
        for((hash,bytes)in policyObjects)db.delete("removed_originals","sha=? AND bytes=? AND removal_kind='rating-policy'",arrayOf(hash,bytes.toString()))
        db.delete("rating_policy_members",policyFilter,args.toTypedArray())
        db.update("members",values("removed" to false,"explicit" to true),filter,args.toTypedArray())
        db.update("works",values("removed" to false,"retry_at" to 0L),"id=?",arrayOf(workId))
        Unit
    }
    /** Exact duplicate cleanup keeps Download's logical member/version
     * identity bound to the surviving bytes. A package/assembly reservation
     * is not a disposable file and must finish its own custody route. */
    /** A different encoding may retire a Download package only if its
     * independent publication already represents every active donor member.
     * Actual media equivalence is verified separately, never asserted here. */
    fun equivalentMediaCleanupAllowed(account:String,remoteId:Long,sha256:String,bytes:Long,md5:String,
        keeper:NexusCloudOperations.Remote,keeperSha:String):Boolean{
        if(!ratingDeletionAllowed(account,remoteId,bytes,md5,false)||keeper.account!=account)return false
        val db=readableDatabase
        val ids=query(db,"SELECT id,sha,bytes,checksum FROM objects WHERE account=? AND remote_id=? AND valid=1",
            listOf(account,remoteId.toString())){listOf(it.n("id").toString(),it.s("sha"),it.n("bytes").toString(),it.s("checksum"))}
        if(ids.any{it[1]!=sha256||it[2]!=bytes.toString()||!it[3].equals(md5,true)})return false
        for(row in ids){
            if(query(db,"SELECT 1 FROM book_packages WHERE object_id=? AND retired_by IS NULL LIMIT 1",listOf(row[0])){it.getInt(0)}.isNotEmpty())return false
            if(query(db,"""SELECT 1 FROM media_packages p WHERE p.object_id=? AND p.retired_by IS NULL
                AND NOT EXISTS(SELECT 1 FROM media_packages k JOIN objects x ON x.id=k.object_id
                    WHERE k.work_id=p.work_id AND k.member_id=p.member_id AND k.retired_by IS NULL
                    AND x.account=? AND x.remote_id=? AND x.path=? AND x.sha=? AND x.bytes=? AND lower(x.checksum)=? AND x.valid=1) LIMIT 1""",
                listOf(row[0],account,keeper.fsId.toString(),keeper.path,keeperSha,keeper.bytes.toString(),keeper.md5)){it.getInt(0)}.isNotEmpty())return false
        }
        return true
    }

    fun duplicateCleanupAllowed(account:String,remoteId:Long,sha256:String,bytes:Long,md5:String,allowExactPackages:Boolean=false):Boolean{
        if(!ratingDeletionAllowed(account,remoteId,bytes,md5,false))return false
        val db=readableDatabase
        val ids=query(db,"SELECT id,sha,bytes,checksum FROM objects WHERE account=? AND remote_id=? AND valid=1",
            listOf(account,remoteId.toString())){listOf(it.n("id").toString(),it.s("sha"),it.n("bytes").toString(),it.s("checksum"))}
        if(ids.any{it[1]!=sha256||it[2]!=bytes.toString()||!it[3].equals(md5,true)})return false
        if(allowExactPackages)return true
        return ids.none{row->query(db,"SELECT object_id FROM book_packages WHERE object_id=? UNION SELECT object_id FROM media_packages WHERE object_id=? LIMIT 1",
            listOf(row[0],row[0])){it.n("object_id")}.isNotEmpty()}
    }

    /** Same verified bytes retain every edition's independent metadata.
     * Conflicting logical package records cannot silently be merged. */
    fun exactDuplicatePackageCompatible(account:String,oldRemote:Long,newRemote:Long,hash:String,bytes:Long,md5:String):Boolean{
        val db=readableDatabase
        fun id(remote:Long)=query(db,"SELECT id FROM objects WHERE account=? AND remote_id=? AND sha=? AND bytes=? AND lower(checksum)=? AND valid=1",
            listOf(account,remote.toString(),hash,bytes.toString(),md5)){it.n("id")}.singleOrNull()
        val old=id(oldRemote)?:return true;val next=id(newRemote)?:return true
        val args=listOf(old.toString(),next.toString())
        return query(db,"""SELECT 1 FROM book_packages a JOIN book_packages b ON a.work_id=b.work_id
            WHERE a.object_id=? AND b.object_id=? AND a.retired_by IS NULL
            AND (b.retired_by IS NOT NULL OR a.metadata<>b.metadata OR a.member_ids<>b.member_ids) LIMIT 1""",args){it.getInt(0)}.isEmpty()&&
            query(db,"""SELECT 1 FROM media_packages a JOIN media_packages b ON a.work_id=b.work_id AND a.member_id=b.member_id
            WHERE a.object_id=? AND b.object_id=? AND a.retired_by IS NULL
            AND (b.retired_by IS NOT NULL OR a.metadata<>b.metadata) LIMIT 1""",args){it.getInt(0)}.isEmpty()
    }

    /** Called only after provider-acknowledged, confirmed exact departure.
     * Rebind live logical members to the still independently verified copy.
     * If its custody was subsequently lost, leave members eligible for
     * normal recovery; never create a global owner or rating exclusion. */
    fun markExactDuplicateRemote(account:String,oldId:Long,sha256:String,bytes:Long,md5:String,
        survivor:NexusCloudOperations.Remote?,operation:String,observedAt:Long,survivorSha:String=sha256)=tx{db->
        require(sha(sha256)==sha256&&sha(survivorSha)==survivorSha&&sha(operation)==operation&&bytes>0L&&md5.matches(Regex("[0-9a-f]{32}")))
        val old=query(db,"SELECT id,module,path,verified_at FROM objects WHERE account=? AND remote_id=? AND sha=? AND bytes=? AND lower(checksum)=?",
            listOf(account,oldId.toString(),sha256,bytes.toString(),md5)){listOf(it.n("id"),it.s("module"),it.s("path"),it.n("verified_at"))}
        if(old.any{(it[3] as Long)>observedAt})return@tx
        for(row in old){
            val id=row[0] as Long;val module=row[1] as String
            if(survivor!=null){
                require(survivor.account==account&&survivor.fsId!=oldId&&
                    (survivorSha!=sha256||survivor.bytes==bytes&&survivor.md5==md5))
                db.insertWithOnConflict("objects",null,values("account" to account,"path" to survivor.path,"remote_id" to survivor.fsId,
                    "bytes" to survivor.bytes,"sha" to survivorSha,"checksum" to survivor.md5,"module" to module,"verified_at" to observedAt,"valid" to true),SQLiteDatabase.CONFLICT_IGNORE)
                // The cleanup recovery caller independently verified this
                // exact surviving provider object at its current renamed
                // path. Rebind a stale valid location only; do not revive
                // an invalid or subsequently verified receipt.
                db.update("objects",values("path" to survivor.path),
                    "account=? AND remote_id=? AND sha=? AND bytes=? AND lower(checksum)=? AND valid=1 AND verified_at<=?",
                    arrayOf(account,survivor.fsId.toString(),survivorSha,survivor.bytes.toString(),survivor.md5,observedAt.toString()))
                val keeper=query(db,"SELECT id,path,checksum,valid FROM objects WHERE account=? AND remote_id=? AND sha=? AND bytes=?",
                    listOf(account,survivor.fsId.toString(),survivorSha,survivor.bytes.toString())){listOf(it.n("id"),it.s("path"),it.s("checksum"),it.b("valid"))}.singleOrNull()
                if(keeper!=null&&keeper[1]==survivor.path&&(keeper[2] as String).equals(survivor.md5,true)&&keeper[3]==true){
                    val target=keeper[0] as Long
                    db.execSQL("INSERT OR IGNORE INTO object_modules(object_id,module) SELECT ?,module FROM object_modules WHERE object_id=?",arrayOf(target,id))
                    if(survivorSha==sha256){
                        // Book/video package metadata is bound to the exact
                        // bytes, not this one provider alias. Keep historical
                        // predecessor rows and the distinct work identities.
                        db.execSQL("""INSERT OR IGNORE INTO book_packages(work_id,object_id,metadata,member_ids,recorded)
                            SELECT work_id,?,metadata,member_ids,recorded FROM book_packages WHERE object_id=? AND retired_by IS NULL""",arrayOf(target,id))
                        db.execSQL("""UPDATE book_packages SET retired_by=? WHERE object_id=? AND retired_by IS NULL
                            AND EXISTS(SELECT 1 FROM book_packages k WHERE k.work_id=book_packages.work_id AND k.object_id=? AND k.retired_by IS NULL
                                AND k.metadata=book_packages.metadata AND k.member_ids=book_packages.member_ids)""",arrayOf(target,id,target))
                        db.execSQL("""INSERT OR IGNORE INTO media_packages(work_id,member_id,object_id,metadata,recorded)
                            SELECT work_id,member_id,?,metadata,recorded FROM media_packages WHERE object_id=? AND retired_by IS NULL""",arrayOf(target,id))
                        db.execSQL("""UPDATE media_packages SET retired_by=? WHERE object_id=? AND retired_by IS NULL
                            AND EXISTS(SELECT 1 FROM media_packages k WHERE k.work_id=media_packages.work_id AND k.member_id=media_packages.member_id
                                AND k.object_id=? AND k.retired_by IS NULL AND k.metadata=media_packages.metadata)""",arrayOf(target,id,target))
                        db.execSQL("UPDATE content_elections SET verified_object_id=? WHERE verified_object_id=? AND account=? AND sha=? AND bytes=?",
                            arrayOf(target,id,account,sha256,bytes))
                    }else{
                        // A verified decoded-equivalent successor can replace
                        // only an already independently published same member.
                        db.execSQL("""UPDATE media_packages SET retired_by=? WHERE object_id=? AND retired_by IS NULL
                            AND EXISTS(SELECT 1 FROM media_packages k WHERE k.work_id=media_packages.work_id AND k.member_id=media_packages.member_id
                                AND k.object_id=? AND k.retired_by IS NULL)""",arrayOf(target,id,target))
                    }
                    for(binding in activeRetirementBindings(db,id)){
                        val metadata=json(binding.metadata).put("exactDuplicateCleanup",JSONObject().put("oldObject",id).put("newObject",target).put("oldSha",sha256).put("newSha",survivorSha).put("operation",operation))
                        redirectRetirementBinding(db,binding,id,target,metadata)
                    }
                }
            }
            db.update("objects",values("valid" to false),"id=? AND verified_at<=?",arrayOf(id.toString(),observedAt.toString()))
        }
        Unit
    }

    /** Independently verified Junk cleanup has its own deliberate policy
     * cause, not a low rating or a user dislike. Suppress only these exact
     * bytes to avoid automatic reacquisition; the existing explicit Restore
     * path can release it. Never upgrade another precise cause to owner. */
    fun markVerifiedJunkRemote(account:String,remoteId:Long,sha256:String,bytes:Long,md5:String,proof:String,observedAt:Long)=tx{db->
        require(sha(sha256)==sha256&&sha(proof)==proof&&bytes>0L&&md5.matches(Regex("[0-9a-f]{32}")))
        db.insertWithOnConflict("removed_originals",null,values("sha" to sha256,"bytes" to bytes,"created" to observedAt,
            "removal_kind" to "junk-policy","rating_proof" to proof),SQLiteDatabase.CONFLICT_IGNORE)
        val ids=query(db,"SELECT id FROM objects WHERE account=? AND remote_id=? AND sha=? AND bytes=? AND lower(checksum)=? AND valid=1 AND verified_at<=?",
            listOf(account,remoteId.toString(),sha256,bytes.toString(),md5,observedAt.toString())){it.n("id")}
        for(id in ids){
            val affected=activeRetirementBindings(db,id)
            db.update("objects",values("valid" to false),"id=?",arrayOf(id.toString()))
            for(b in affected){
                db.update("members",values("removed" to true),"work_id=? AND id=? AND version=?",arrayOf(b.work,b.member,b.version))
                db.delete("claims","work_id=?",arrayOf(b.work))
            }
        }
        Unit
    }

    /** Apply only after a deliberate remote removal has been confirmed.
     * Preserve every old binding for provenance, but exclude the deleted
     * object and remember the associated logical original(s). */
    fun markRemovedRemote(account:String,remoteId:Long,sha256:String?=null,bytes:Long?=null)=tx{db->
        recordRemoteRemoval(db,account,remoteId,sha256,bytes,null,null)
    }
    /** An automatic rating deletion is recorded as policy, not an owner
     * preference event, and never conflated with a missing external file.
     * Suppress unnecessary re-acquisition of these exact removed bytes via
     * the existing deliberate Restore path, retaining the separate cause. */
    fun markRatingPolicyRemovedRemote(account:String,remoteId:Long,sha256:String?,bytes:Long,md5:String,ratingProof:String,
                                      authorizedAt:Long?=null):String?=tx{db->
        require(sha(ratingProof)!=null&&bytes>0&&md5.matches(Regex("[0-9a-f]{32}")))
        val now=System.currentTimeMillis()
        val decision=authorizedAt?:now
        require(decision>0L)
        // A direct pre-SHA owner rating can still be linked to independently
        // verified Download object evidence. Ambiguous digest claims cannot
        // be silently merged into one global content-removal policy.
        val known=query(db,"SELECT DISTINCT sha FROM objects WHERE account=? AND remote_id=? AND bytes=? AND lower(checksum)=? AND valid=1",
            listOf(account,remoteId.toString(),bytes.toString(),md5)){it.s("sha")}
        val resolved=sha256?:known.singleOrNull()?.takeIf{sha(it)==it}
        db.insertWithOnConflict("rating_policy_removals",null,values("account" to account,"remote_id" to remoteId,
            "bytes" to bytes,"sha" to resolved,"rating_proof" to ratingProof,"created" to now,
            "authorized_at" to (authorizedAt?:0L)),SQLiteDatabase.CONFLICT_IGNORE)
        // Reconciled retry uses the immutable first receipt's policy time.
        val actual=query(db,"SELECT created,authorized_at,sha FROM rating_policy_removals WHERE account=? AND remote_id=? AND bytes=? AND rating_proof=?",
            listOf(account,remoteId.toString(),bytes.toString(),ratingProof)){Triple(it.n("created"),it.n("authorized_at"),it.optional("sha"))}.single()
        val hash=actual.third?:resolved
        if(hash==null&&known.isNotEmpty())return@tx null
        if(actual.third==null&&hash!=null)db.update("rating_policy_removals",values("sha" to hash),
            "account=? AND remote_id=? AND bytes=? AND rating_proof=? AND sha IS NULL",
            arrayOf(account,remoteId.toString(),bytes.toString(),ratingProof))
        recordRemoteRemoval(db,account,remoteId,hash,bytes,ratingProof,md5,actual.second.takeIf{it>0L}?:actual.first)
        hash
    }
    private fun recordRemoteRemoval(db:SQLiteDatabase,account:String,remoteId:Long,sha256:String?,bytes:Long?,policy:String?,md5:String?,policyAt:Long=0L){
        require(account.isNotBlank()&&remoteId>0&&(sha256==null||sha(sha256)!=null))
        val filter="account=? AND remote_id=? AND valid=1"+(if(sha256!=null)" AND sha=?" else "")+
            (if(bytes!=null)" AND bytes=?" else "")+(if(md5!=null)" AND lower(checksum)=?" else "")
        val args=listOfNotNull(account,remoteId.toString(),sha(sha256),bytes?.toString(),md5)
        // A pre-V11 original may be deliberately removed before its migrated
        // source membership is encountered. Retain the exact proved byte ID.
        fun remember(hash:String,size:Long){
            db.insertWithOnConflict("removed_originals",null,values("sha" to hash.lowercase(),"bytes" to size,
                "created" to if(policy==null)System.currentTimeMillis()else policyAt,"removal_kind" to if(policy==null)"owner"else "rating-policy","rating_proof" to policy),SQLiteDatabase.CONFLICT_IGNORE)
            // Later deliberate owner removal takes precedence over an old
            // automated policy tombstone for the same byte identity.
            if(policy==null)db.update("removed_originals",values("removal_kind" to "owner","rating_proof" to null),
                "sha=? AND bytes=?",arrayOf(hash.lowercase(),size.toString()))
            else db.update("removed_originals",values("created" to policyAt,"rating_proof" to policy),
                "sha=? AND bytes=? AND removal_kind='rating-policy' AND created<?",
                arrayOf(hash.lowercase(),size.toString(),policyAt.toString()))
        }
        if(sha256!=null&&bytes!=null&&bytes>0L)remember(sha256,bytes)
        val ids=query(db,"SELECT id,sha,bytes FROM objects WHERE $filter",args){Triple(it.n("id"),it.s("sha"),it.n("bytes"))}
        for((objectId,objectSha,objectBytes) in ids){
            // The verified delivered object may be a different byte identity
            // from its source members (assembled or translated output). Retain
            // that exact tombstone even if the caller supplied only remote ID.
            remember(objectSha,objectBytes)
            val affected=query(db,"""SELECT DISTINCT m.work_id,m.id,m.version,m.removed,COALESCE(m.sha,a.sha) AS sha,COALESCE(m.bytes,a.bytes) AS bytes FROM bindings b JOIN members m
                ON m.work_id=b.work_id AND m.id=b.member_id AND m.version=b.version
                LEFT JOIN observed_originals a ON a.work_id=m.work_id AND a.member_id=m.id AND a.version=m.version
                WHERE b.object_id=? AND m.active=1""",listOf(objectId.toString())){
                listOf(it.s("work_id"),it.s("id"),it.optional("sha"),it.number("bytes")?.toString(),it.s("version"),it.b("removed").toString())
            }
            db.update("objects",values("valid" to false),"id=?",arrayOf(objectId.toString()))
            for(row in affected){
                val workId=checkNotNull(row[0]);val id=checkNotNull(row[1])
                val version=checkNotNull(row[4]);val previouslyRemoved=row[5]=="true"
                if(policy==null){
                    db.delete("rating_policy_members","work_id=? AND member_id=?",arrayOf(workId,id))
                    db.delete("rating_policy_restores","work_id=? AND member_id=?",arrayOf(workId,id))
                }else if(!previouslyRemoved||query(db,"SELECT 1 FROM rating_policy_members WHERE work_id=? AND member_id=? AND version=? LIMIT 1",
                        listOf(workId,id,version)){it.getInt(0)}.isNotEmpty()){
                    db.insertWithOnConflict("rating_policy_members",null,values("work_id" to workId,"member_id" to id,"version" to version,
                        "original_sha" to objectSha,"original_bytes" to objectBytes,"rating_proof" to policy,"decision_at" to policyAt),SQLiteDatabase.CONFLICT_IGNORE)
                }
                db.update("members",values("removed" to true),"work_id=? AND id=? AND version=?",arrayOf(workId,id,version))
                val hash=row[2];val size=row[3]?.toLongOrNull()
                // Policy applies to the actual deleted object, not unrelated
                // original chapters/segments that happened to compose it.
                if(policy==null&&hash!=null&&size!=null)remember(hash,size)
                db.delete("claims","work_id=?",arrayOf(workId))
            }
        }
    }
    /** A later actual explicit owner judgement may change its mind. Do not
     * permanently turn an earlier inferred policy deletion into an owner
     * removal. Release only the exact policy tombstone and member versions
     * still carrying its own cause; manual removals remain authoritative. */
    fun releaseRatingPolicyForOriginal(sha256:String,observedAt:Long)=tx{db->
        val hash=sha(sha256)?:return@tx
        if(observedAt<=0L)return@tx
        // Independent aliases may have different policy receipts. A global
        // SHA tombstone is only the latest summary, not each member's cause.
        val causes=query(db,"""SELECT m.work_id,m.member_id,m.version,m.rating_proof FROM rating_policy_members m
            WHERE m.original_sha=? AND m.decision_at>0 AND m.decision_at<?
            AND NOT EXISTS(SELECT 1 FROM removed_originals o WHERE o.sha=m.original_sha AND o.bytes=m.original_bytes AND o.removal_kind='owner')""",
            listOf(hash,observedAt.toString())){listOf(it.s("work_id"),it.s("member_id"),it.s("version"),it.s("rating_proof"))}
        for(cause in causes){
            val (work,member,version,proof)=cause
            db.delete("rating_policy_members","work_id=? AND member_id=? AND version=? AND rating_proof=?",arrayOf(work,member,version,proof))
            db.execSQL("""UPDATE members SET removed=0 WHERE work_id=? AND id=? AND version=? AND removed=1
                AND EXISTS(SELECT 1 FROM works w WHERE w.id=members.work_id AND w.removed=0)
                AND NOT EXISTS(SELECT 1 FROM rating_policy_members p WHERE p.work_id=members.work_id AND p.member_id=members.id AND p.version=members.version)
                AND NOT EXISTS(SELECT 1 FROM removed_originals r LEFT JOIN observed_originals a
                    ON a.work_id=members.work_id AND a.member_id=members.id AND a.version=members.version
                    WHERE r.sha=COALESCE(members.sha,a.sha) AND r.bytes=COALESCE(members.bytes,a.bytes) AND r.removal_kind='owner')""",
                arrayOf(work,member,version))
            db.update("works",values("retry_at" to 0L),"id=? AND removed=0",arrayOf(work))
        }
        db.execSQL("""DELETE FROM removed_originals WHERE sha=? AND removal_kind='rating-policy' AND created<?
            AND NOT EXISTS(SELECT 1 FROM rating_policy_members p WHERE p.original_sha=removed_originals.sha
                AND p.original_bytes=removed_originals.bytes AND (p.decision_at=0 OR p.decision_at>=?))
            AND NOT EXISTS(SELECT 1 FROM rating_policy_removals r WHERE r.sha=removed_originals.sha AND r.bytes=removed_originals.bytes
                AND COALESCE(NULLIF(r.authorized_at,0),r.created)>=?)""",arrayOf(hash,observedAt,observedAt,observedAt))
    }
    /** A later genuine whole-work rating or clear replaces the old
     * Restore exception on those exact bytes. No inferred prediction or
     * mere existence of the restored work is an owner judgment. */
    fun releaseRatingRestorationForOriginal(sha256:String,observedAt:Long):Boolean=tx{db->
        val hash=sha(sha256)?:return@tx false
        if(observedAt<=0L)return@tx false
        db.delete("rating_policy_restores","original_sha=? AND restored_at<?",arrayOf(hash,observedAt.toString()))>0
    }
    /** Terminal exception for the exact currently bound restored object.
     * Unlike a temporary use/claim hold, unchanged work need not be retried
     * until a genuine new rating or deliberate removal releases it. */
    private fun ratingRestoreException(db:SQLiteDatabase,account:String,remoteId:Long,bytes:Long,md5:String):Boolean=
        query(db,"""SELECT 1 FROM objects o JOIN bindings b ON b.object_id=o.id
            JOIN members m ON m.work_id=b.work_id AND m.id=b.member_id AND m.version=b.version
            JOIN rating_policy_restores k ON k.work_id=m.work_id AND k.member_id=m.id
                AND k.original_sha=o.sha AND k.original_bytes=o.bytes
            WHERE o.account=? AND o.remote_id=? AND o.bytes=? AND lower(o.checksum)=? AND o.valid=1 AND m.active=1 LIMIT 1""",
            listOf(account,remoteId.toString(),bytes.toString(),md5)){it.getInt(0)}.isNotEmpty()
    fun ratingRestoreException(account:String,remoteId:Long,bytes:Long,md5:String):Boolean{
        require(remoteId>0&&bytes>0&&md5.matches(Regex("[0-9a-f]{32}")))
        return ratingRestoreException(readableDatabase,account,remoteId,bytes,md5)
    }
    fun ratingDeletionAllowed(account:String,remoteId:Long,bytes:Long,md5:String,suggested:Boolean):Boolean{
        require(remoteId>0&&bytes>0&&md5.matches(Regex("[0-9a-f]{32}")))
        val db=readableDatabase
        if(ratingRestoreException(db,account,remoteId,bytes,md5))return false
        val objects=query(db,"SELECT id,bytes,checksum FROM objects WHERE account=? AND remote_id=? AND valid=1",
            listOf(account,remoteId.toString())){Triple(it.n("id"),it.n("bytes"),it.s("checksum"))}
        if(objects.any{it.second!=bytes||!it.third.equals(md5,true)}||
            query(db,"SELECT DISTINCT sha FROM objects WHERE account=? AND remote_id=? AND valid=1",
                listOf(account,remoteId.toString())){it.s("sha")}.size>1)return false
        for((id,_,_)in objects){
            val protected=query(db,"""SELECT 1 FROM bindings b JOIN works w ON w.id=b.work_id
                JOIN members m ON m.work_id=b.work_id AND m.id=b.member_id AND m.version=b.version
                WHERE b.object_id=? AND m.active=1 AND (
                    EXISTS(SELECT 1 FROM claims c WHERE c.work_id=b.work_id AND c.expires>?) OR
                    EXISTS(SELECT 1 FROM user_transfer_requests u WHERE u.work_id=b.work_id) OR
                    EXISTS(SELECT 1 FROM objective_works x JOIN objectives o ON o.id=x.objective_id AND o.revision=x.objective_revision
                        WHERE x.work_id=b.work_id AND o.enabled=1 AND (o.action='current-reference' OR (?='1' AND (o.action='control-exact' OR o.action='maintain' AND o.module='Books')))) OR
                    (?='1' AND (w.explicit=1 OR m.explicit=1))) LIMIT 1""",
                listOf(id.toString(),System.currentTimeMillis().toString(),if(suggested)"1"else "0",if(suggested)"1"else "0")){it.getInt(0)}.isNotEmpty()
            if(protected)return false
            if(query(db,"""SELECT object_id FROM book_retirement_reservations WHERE object_id=? OR replacement_id=?
                UNION SELECT object_id FROM media_retirement_reservations WHERE object_id=? OR replacement_id=?
                UNION SELECT object_id FROM episode_source_retirements WHERE disposition IS NULL AND (object_id=? OR replacement_id=?) LIMIT 1""",
                List(6){id.toString()}){it.getLong(0)}.isNotEmpty())return false
        }
        return true
    }
    /** Exact remote identity remains stable across Library rename and move. */
    fun moved(account:String,remoteId:Long,sha256:String,bytes:Long,path:String)=tx{db->
        require(path.isNotBlank()&&sha(sha256)!=null)
        db.update("objects",values("path" to path),"account=? AND remote_id=? AND sha=? AND bytes=?",
            arrayOf(account,remoteId.toString(),sha256.lowercase(),bytes.toString()))
        Unit
    }
    private fun fenceObjectiveClaims(db:SQLiteDatabase,workId:String,referenceAllowed:Boolean=true){
        val token=query(db,"SELECT token FROM claims WHERE work_id=?",listOf(workId)){it.s("token")}.singleOrNull()?:return
        // Check the persisted member eligibility projection directly. Do
        // not load a potentially enormous complete book/member roster while
        // the owner is trying to stop an objective.
        val unauthorized=query(db,"""SELECT 1 FROM claim_members cm JOIN claims c ON c.token=cm.token
            JOIN works w ON w.id=c.work_id LEFT JOIN sources s ON s.id=w.source_id AND s.module=w.module
            LEFT JOIN members m ON m.work_id=w.id AND m.id=cm.member_id AND m.version=cm.version
            WHERE cm.token=? AND (m.id IS NULL OR m.active=0 OR m.removed=1 OR NOT(${torrentChoiceAllowedSql}) OR NOT(
                w.explicit=1 OR m.explicit=1 OR EXISTS(SELECT 1 FROM objective_works ca JOIN objectives co ON co.id=ca.objective_id
                    AND co.revision=ca.objective_revision WHERE ca.work_id=w.id AND co.enabled=1 AND co.action='control-exact') OR (COALESCE(s.enabled,0)=1 AND (
                    (w.auto_allowed=1 AND ${effectiveAutomaticMemberSql})
                    OR (COALESCE(m.destination,w.module)<>'Games' AND EXISTS(
                        SELECT 1 FROM objective_works a JOIN objectives o ON o.id=a.objective_id
                        AND o.revision=a.objective_revision WHERE a.work_id=w.id AND o.enabled=1 AND (o.action='maintain' AND o.module='Books' OR (?='yes' AND o.action='current-reference'))))))))
            LIMIT 1""",listOf(token,currentBrowser(),if(referenceAllowed)"yes"else "no")){it.getInt(0)}.isNotEmpty()
        if(unauthorized)db.delete("claims","token=?",arrayOf(token))
    }
    /** Exact signed peer requests use a separate objective authority, not
     * the owner's explicit selection bit or a global removal tombstone. */
    /** Diagnostics attest persisted native leases/objectives, not that a
     * worker is actually alive. No provider URLs, paths or account IDs. */
    internal fun controlBridgeEvidence():JSONObject{
        val db=readableDatabase
        val leases=JSONObject();val objectives=JSONObject()
        for((module,count) in query(db,"SELECT module,COUNT(*) AS n FROM claims WHERE expires>? GROUP BY module",listOf(System.currentTimeMillis().toString())){it.s("module") to it.n("n")})leases.put(module,count)
        for((module,count) in query(db,"SELECT module,COUNT(*) AS n FROM objectives WHERE enabled=1 GROUP BY module",emptyList()){it.s("module") to it.n("n")})objectives.put(module,count)
        return JSONObject().put("architecture","native-download-v11").put("durable_leases",leases).put("enabled_objectives",objectives)
            .put("stored_queue_counts_verified",true).put("live_workers_verified",false)
    }
    internal fun controlRequest(id:String):Objective?=objective(readableDatabase,id)?.takeIf{it.action==NexusControlDownloadAuthority.ACTION}
    internal fun controlRequests():List<Objective> = query(readableDatabase,"SELECT * FROM objectives WHERE action='control-exact' AND enabled=1",emptyList(),::objective)
    internal fun registerControlRequest(request:Objective):Objective=tx{db->
        NexusControlDownloadAuthority.facts(request)
        require(request.enabled&&NexusControlDownloadAuthority.bound(app,request)&&request.module in modules())
        val prior=objective(db,request.id)
        if(prior!=null){require(prior.copy(enabled=true)==request){"Signed Control request ID collision"};prior}
        else{putObjective(db,request);request}
    }
    internal fun admitControlWork(request:Objective,source:Source,work:Work)=tx{db->
        requireCurrentObjective(db,request);require(NexusControlDownloadAuthority.current(app,request))
        val authority=NexusControlDownloadAuthority.facts(request)
        require(source.id==NexusControlDownloadAuthority.sourceId(request.id)&&source.module==request.module&&!source.enabled&&
            source.url==authority.getString("exactWorkUrl")&&json(source.metadata).optBoolean("transient")&&
            work.id==NexusControlDownloadAuthority.workId(request.id)&&work.sourceId==source.id&&work.module==request.module&&
            work.completeInventory&&work.members.isNotEmpty()&&!work.explicit&&!work.followed&&!work.required&&
            work.members.all{it.destinationModule==null||it.destinationModule==request.module})
        val previous=this.source(db,source.id,source.module)
        if(previous==null)putSource(db,source)else require(previous==source){"Control source binding changed"}
        val retained=query(db,"SELECT * FROM works WHERE id=?",listOf(work.id)){this.work(db,it)}.singleOrNull()
        require(retained==null||retained.copy(explicit=false,score=work.score)==work){"Exact Control work changed after admission"}
        if(retained==null)putWork(db,work,false)
        linkObjective(db,work.id,request)
    }
    /** Receipt summarizes the exact currently valid, Gallery-admitted publication bindings.
     * Never expose account identifiers, source URLs, remote paths or private files. */
    internal fun controlPublication(request:Objective):JSONObject?=tx{db->
        val authority=NexusControlDownloadAuthority.facts(request)
        val account=authority.getString("account")
        if(currentBrowser()!=account||objective(db,request.id)!=request)return@tx null
        val work=NexusControlDownloadAuthority.workId(request.id)
        val inventory=query(db,"SELECT inventory FROM works WHERE id=? AND module=? AND removed=0",listOf(work,request.module)){it.b("inventory")}.singleOrNull()==true
        if(!inventory)return@tx null
        val count=query(db,"SELECT COUNT(*) AS n FROM members WHERE work_id=? AND active=1",listOf(work)){it.n("n")}.single()
        if(count==0L)return@tx null
        val missing=query(db,"""SELECT 1 FROM members m LEFT JOIN observed_originals a ON a.work_id=m.work_id AND a.member_id=m.id AND a.version=m.version
            LEFT JOIN removed_originals r ON r.sha=COALESCE(m.sha,a.sha) AND r.bytes=COALESCE(m.bytes,a.bytes)
            WHERE m.work_id=? AND m.active=1 AND (m.removed=1 OR r.sha IS NOT NULL OR NOT EXISTS(
            SELECT 1 FROM bindings b JOIN objects o ON o.id=b.object_id WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version AND o.valid=1 AND o.account=?)
            OR EXISTS(SELECT 1 FROM bindings b JOIN objects o ON o.id=b.object_id WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version AND (o.valid=0 OR o.account<>?))) LIMIT 1""",
            listOf(work,account,account)){it.getInt(0)}.isNotEmpty()
        if(missing)return@tx null
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        // Stream the deterministic binding manifest; do not construct JSON for an entire book or collection in Binder memory.
        db.rawQuery("""SELECT m.id AS member,o.remote_id,o.sha,o.bytes,o.checksum FROM members m JOIN bindings b ON b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version
            JOIN objects o ON o.id=b.object_id WHERE m.work_id=? AND m.active=1 AND m.removed=0 AND o.valid=1 AND o.account=? ORDER BY m.id,o.remote_id,o.sha,o.bytes""",arrayOf(work,account)).use{r->
            while(r.moveToNext()){
                val row=JSONArray().put(r.s("member")).put(r.n("remote_id")).put(r.s("sha")).put(r.n("bytes")).put(r.s("checksum"))
                digest.update((row.toString()+"\n").toByteArray(Charsets.UTF_8))
            }
        }
        val totals=query(db,"""SELECT COUNT(*) AS n,COALESCE(SUM(bytes),0) AS bytes FROM objects WHERE id IN(
            SELECT b.object_id FROM members m JOIN bindings b ON b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version
            WHERE m.work_id=? AND m.active=1 AND m.removed=0) AND account=? AND valid=1""",listOf(work,account)){it.n("n") to it.n("bytes")}.single()
        if(totals.first<=0||totals.second<=0)return@tx null
        JSONObject().put("schema","nexus.control.download-publication/1").put("work",work)
            .put("module",request.module).put("members",count).put("outputs",totals.first)
            .put("bytes",totals.second).put("manifestSha256",NexusCorpusProtocol.hex(digest.digest()))
    }
    internal fun stopControlRequest(id:String):Boolean=tx{db->
        val request=objective(db,id)?:return@tx false
        if(request.action!=NexusControlDownloadAuthority.ACTION||!request.enabled)return@tx false
        // Completion and cancellation serialize with publication binding commits.
        val work=NexusControlDownloadAuthority.workId(id)
        val inventory=query(db,"SELECT inventory FROM works WHERE id=? AND removed=0",listOf(work)){it.b("inventory")}.singleOrNull()==true
        val members=states(db,work)
        if(inventory&&members.isNotEmpty()&&members.values.all{it.verified&&!it.removed})return@tx false
        putObjective(db,request.copy(enabled=false));fenceObjectiveClaims(db,work);true
    }
    fun objectiveCurrent(expected:Objective):Boolean = expected.enabled&&objective(readableDatabase,expected.id)==expected
    /** Point consultation for an already registered objective. No new acquisition grant. */
    internal fun objectiveById(id:String):Objective?=objective(readableDatabase,id)
    internal fun objectiveControlSnapshot(id:String):Pair<Objective,Long>?=
        query(readableDatabase,"SELECT * FROM objectives WHERE id=?",listOf(id)){objective(it) to it.n("updated")}.singleOrNull()
    private fun nextObjectiveStamp(previous:Long):Long=maxOf(System.currentTimeMillis(),Math.addExact(previous,1L))
    /** A caller owning a durable explicit pause/resume intent may change only
     * the enabled bit of its exact retained objective. Keep its frontier and
     * working associations instead of rediscovering already known inventory.
     * A signed one-off or current-project reference is never re-enabled by
     * this route: it must establish its normal independent current grant. */
    internal fun setObjectiveEnabled(expected:Objective,enabled:Boolean,expectedUpdated:Long?=null):Boolean=tx{db->
        val actual=query(db,"SELECT * FROM objectives WHERE id=?",listOf(expected.id)){objective(it) to it.n("updated")}.singleOrNull()
            ?:return@tx false
        if(actual.first!=expected||expectedUpdated!=null&&actual.second!=expectedUpdated)return@tx false
        val oneOff=expected.action==NexusControlDownloadAuthority.ACTION||expected.id.startsWith("control-browser:")||expected.action=="current-reference"
        if(enabled&&oneOff)return@tx false
        if(expected.enabled==enabled)return@tx true
        val next=expected.copy(enabled=enabled)
        if(oneOff){putObjective(db,next);return@tx true}
        val priorRevision=objectiveRevision(expected);val revision=objectiveRevision(next)
        val affected=if(!enabled)query(db,"SELECT a.work_id FROM objective_works a JOIN claims c ON c.work_id=a.work_id WHERE a.objective_id=? AND a.objective_revision=?",
            listOf(expected.id,priorRevision)){it.s("work_id")}else emptyList()
        val changed=db.update("objectives",values("enabled" to enabled,"revision" to revision,"updated" to nextObjectiveStamp(actual.second)),
            "id=? AND revision=? AND updated=?",arrayOf(expected.id,priorRevision,actual.second.toString()))
        // An unresolved historical revision cannot be promoted by a pause or
        // resume. The ordinary evidence mechanism must re-establish custody.
        if(changed!=1)return@tx false
        db.update("objective_works",values("objective_revision" to revision),"objective_id=? AND objective_revision=?",arrayOf(expected.id,priorRevision))
        affected.forEach{fenceObjectiveClaims(db,it)}
        true
    }
    /** Internal one-shot recovery may stop its own objective only if the
     * user has not edited/stopped it since the work was started. */
    fun completeObjective(expected:Objective):Boolean=tx{db->
        if(!expected.enabled||objective(db,expected.id)!=expected)false else{
            putObjective(db,expected.copy(enabled=false));true
        }
    }
    /** Repair exact legacy provenance before any agent may claim work.
     * The ordinary objective CAS removes its former links and fences claims
     * that do not have another independent acquisition authorization. */
    fun repairLegacySearchWatches()=tx{db->
        val inherited=query(db,"""SELECT o.*,m.metadata AS migration_meta FROM objectives o
            LEFT JOIN migration_records m ON m.origin='objective' AND m.record_id=o.id
            WHERE o.id LIKE 'search:%' AND o.action='maintain'""",emptyList()){
            objective(it) to it.optional("migration_meta")
        }
        for((old,provenance) in inherited){
            // Without provenance the previously shipped explicit Maintain
            // dialog still leaves its exceptions field. Anything else is
            // an unresolved historical grant, not acquisition authority.
            val repair=if(provenance==null){
                if(json(old.metadata).optJSONArray("exceptions")!=null)NexusDownloadV11WatchPolicy.Repair.NONE
                else NexusDownloadV11WatchPolicy.Repair.HELD_DISCOVERY
            }else NexusDownloadV11WatchPolicy.repair(old.action,old.scope,old.aliases,old.metadata,provenance)
            when(repair){
                NexusDownloadV11WatchPolicy.Repair.NONE->Unit
                NexusDownloadV11WatchPolicy.Repair.DISCOVERY->putObjective(db,old.copy(action=NexusDownloadV11WatchPolicy.ACTION))
                NexusDownloadV11WatchPolicy.Repair.HELD_DISCOVERY->putObjective(db,old.copy(action=NexusDownloadV11WatchPolicy.ACTION,enabled=false))
            }
        }
    }
    /** Revoke obsolete broad subject grants before agents start. Preserve
     * historical observations and verified selections; objective CAS fences
     * only claims that depended on the replaced authority. */
    fun repairSubjectObjectives()=tx{db->
        val candidates=query(db,"SELECT * FROM objectives WHERE action='maintain' AND module<>'Games'",emptyList(),::objective)
        for(old in candidates){
            val normalized=NexusDownloadV11SubjectPolicy.normalizedObjective(old)
            if(normalized!=old)putObjective(db,normalized)
        }
    }
    /** Derived related title discovery must never reactivate a dismissed
     * objective or repeatedly load the entire objective directory. */
    fun putDerivedBookObjectiveIfAbsent(value:Objective):Boolean=tx{db->
        require(value.module=="Books"&&(
            value.action=="related-discovery"&&value.id.startsWith("related-discovery:")||
                value.action=="maintain"&&value.id.startsWith("related:"))&&
            json(value.metadata).optString("relatedOrigin").isNotBlank())
        if(objective(db,value.id)!=null)return@tx false
        putObjective(db,value);true
    }
    /** Bounded keyset sweep of already selected complete books following
     * migration. Every active original has current-account verified custody,
     * and ordinary user selection/maintenance (not a reference-only or
     * Control-only objective) is required before deriving new acquisitions. */
    fun selectedOwnedBookOrigins(after:Long,account:String,limit:Int=32):Pair<Long,List<Work>>{
        require(after>=0&&account.isNotBlank()&&limit>0)
        val db=readableDatabase
        val rows=query(db,"""SELECT w.rowid,w.id FROM works w WHERE w.module='Books'
            AND w.inventory=1 AND w.removed=0 AND w.rowid>? AND (w.explicit=1 OR EXISTS(
                SELECT 1 FROM objective_works a JOIN objectives o ON o.id=a.objective_id
                AND o.revision=a.objective_revision WHERE a.work_id=w.id AND o.enabled=1 AND o.action='maintain'))
            ORDER BY w.rowid LIMIT ?""",listOf(after.toString(),limit.toString())){it.n("rowid") to it.s("id")}
        val selected=rows.mapNotNull{(_,id)->
            val custody=query(db,"""SELECT m.id FROM members m WHERE m.work_id=? AND m.active=1 AND m.removed=0
                AND EXISTS(SELECT 1 FROM bindings b JOIN objects o ON o.id=b.object_id
                    WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version AND o.account=? AND o.valid=1)
                AND NOT EXISTS(SELECT 1 FROM bindings b JOIN objects o ON o.id=b.object_id
                    WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version AND o.valid=0)""",
                listOf(id,account)){it.s("id")}.toSet()
            val active=states(db,id)
            if(active.isEmpty()||active.keys!=custody||active.values.any{it.removed||!it.verified})null else work(id)
        }
        return (rows.lastOrNull()?.first?:after) to selected
    }
    fun putObjective(objective:Objective)=tx{db->
        require(objective.action!="current-reference"||!objective.enabled&&this.objective(db,objective.id)?.action=="current-reference")
        val prior=this.objective(db,objective.id)
        if(objective.action==NexusControlDownloadAuthority.ACTION||objective.id.startsWith("control-browser:")||prior?.action==NexusControlDownloadAuthority.ACTION)
            require(prior!=null&&prior.action==NexusControlDownloadAuthority.ACTION&&objective==prior.copy(enabled=false)){
                "Signed Control download is an immutable one-off request; it may only be stopped"
            }
        putObjective(db,NexusDownloadV11SubjectPolicy.normalizedObjective(objective))
    }
    private fun putObjective(db:SQLiteDatabase,objective:Objective){
        require(objective.id.isNotBlank()&&objective.subject.isNotBlank()&&objective.module.isNotBlank())
        val prior=query(db,"SELECT * FROM objectives WHERE id=?",listOf(objective.id)){this.objective(it) to it.n("updated")}.singleOrNull()
        val old=prior?.first
        val edited=old!=null&&old!=objective
        val affected=if(edited)query(db,"SELECT a.work_id FROM objective_works a JOIN claims c ON c.work_id=a.work_id WHERE a.objective_id=?",listOf(objective.id)){it.s("work_id")}
            else emptyList()
        db.insertWithOnConflict("objectives",null,values("id" to objective.id,"module" to objective.module,
            "subject" to objective.subject,"aliases" to JSONArray(objective.aliases).toString(),"scope" to objective.scope,
            "action" to objective.action,"metadata" to objective.metadata,"enabled" to objective.enabled,
            "revision" to objectiveRevision(objective),"updated" to nextObjectiveStamp(prior?.second?:0L)),SQLiteDatabase.CONFLICT_REPLACE)
        if(edited){
            db.delete("objective_works","objective_id=?",arrayOf(objective.id))
            // The edit also invalidates its old discovery frontier, not the
            // other source schedules or catalogue evidence.
            val reset=query(db,"SELECT source_id,query FROM positions WHERE scope='OBJECTIVE' AND module=? AND (query=? OR query=?)",
                listOf(old!!.module,old.id,old.subject)){it.s("source_id") to it.s("query")}
            for((sourceId,term) in reset)resetPosition(db,sourceId,old.module,Scope.OBJECTIVE,term)
            affected.forEach{fenceObjectiveClaims(db,it)}
        }
    }
    fun objectives(module:String?=null):List<Objective> = query(readableDatabase,"SELECT * FROM objectives"+
        (if(module==null)""else " WHERE module=?")+" ORDER BY updated DESC",listOfNotNull(module),::objective)
    fun recordMarker(sourceId:String,workId:String,observed:String?,attempted:String?)=tx{db->
        if(db.update("source_markers",values("observed" to observed,"attempted" to attempted,"updated" to System.currentTimeMillis()),
                "source_id=? AND work_id=?",arrayOf(sourceId,workId))==0)
            db.insertOrThrow("source_markers",null,values("source_id" to sourceId,"work_id" to workId,"observed" to observed,
                "attempted" to attempted,"updated" to System.currentTimeMillis()))
        Unit
    }
    fun completedMarker(sourceId:String,workId:String):Boolean=query(readableDatabase,
        """SELECT c.work_id FROM completed_markers c JOIN works w ON w.id=c.work_id AND w.revision=c.revision
            WHERE c.source_id=? AND c.work_id=?""",listOf(sourceId,workId)){it.s("work_id")}.singleOrNull()!=null
    /** Call on observed successful external reconciliation, not merely when
     * the local work is complete. A changed inventory has another revision. */
    fun markCompletedMarker(sourceId:String,workId:String)=tx{db->
        val revision=query(db,"SELECT revision FROM works WHERE id=? AND source_id=? AND module='Artworks' AND inventory=1 AND removed=0",
            listOf(workId,sourceId)){it.s("revision")}.single()
        val current=states(db,workId)
        require(current.isNotEmpty()&&current.values.all{it.verified&&!it.removed})
        db.insertWithOnConflict("completed_markers",null,values("source_id" to sourceId,"work_id" to workId,
            "revision" to revision,"updated" to System.currentTimeMillis()),SQLiteDatabase.CONFLICT_IGNORE)
        Unit
    }
    fun completeArtworkMarkers(limit:Int):List<Work>{
        require(limit>0)
        val db=readableDatabase
        return query(db,"""SELECT w.* FROM works w
            WHERE w.module='Artworks' AND w.inventory=1 AND w.removed=0
            AND NOT EXISTS(SELECT 1 FROM completed_markers c WHERE c.work_id=w.id AND c.source_id=w.source_id AND c.revision=w.revision)
            AND EXISTS(SELECT 1 FROM members m WHERE m.work_id=w.id AND m.active=1)
            AND NOT EXISTS(SELECT 1 FROM members m WHERE m.work_id=w.id AND m.active=1 AND
                (m.removed=1 OR EXISTS(SELECT 1 FROM removed_originals r WHERE
                    (r.sha=m.sha AND r.bytes=m.bytes) OR EXISTS(SELECT 1 FROM observed_originals a
                      WHERE a.work_id=m.work_id AND a.member_id=m.id AND a.version=m.version AND a.sha=r.sha AND a.bytes=r.bytes)) OR
                 NOT EXISTS(SELECT 1 FROM bindings b WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version) OR
                 EXISTS(SELECT 1 FROM bindings b JOIN objects o ON o.id=b.object_id
                    WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version AND o.valid=0)))
            ORDER BY w.changed,w.id LIMIT ?""",listOf(limit.toString())){work(db,it)}
    }
    /** Retain legacy records as migration evidence, not proof of owned bytes. */
    fun rememberMigration(origin:String,recordId:String,metadata:String):Boolean =
        writableDatabase.insertWithOnConflict("migration_records",null,values("origin" to origin,"record_id" to recordId,
            "metadata" to metadata),SQLiteDatabase.CONFLICT_IGNORE)!=-1L
    fun migrationRecord(origin:String,recordId:String):String?=query(readableDatabase,
        "SELECT metadata FROM migration_records WHERE origin=? AND record_id=?",listOf(origin,recordId)){it.s("metadata")}.singleOrNull()
    data class Destination(val account:String,val path:String,val remoteId:Long)
    fun putDestination(module:String,scope:String,destination:Destination)=tx{db->
        require(destination.account.isNotBlank()&&destination.path.isNotBlank()&&destination.remoteId>0)
        val old=query(db,"SELECT * FROM destination_bindings WHERE module=? AND scope=?",listOf(module,scope)){
            Destination(it.s("account"),it.s("path"),it.n("remote_id"))}.singleOrNull()
        db.insertWithOnConflict("destination_bindings",null,values("module" to module,"scope" to scope,
            "account" to destination.account,"path" to destination.path,"remote_id" to destination.remoteId),SQLiteDatabase.CONFLICT_REPLACE)
        if(scope=="default"&&module !in NexusDownloadV11Contract.modules&&old!=null&&
            (old.account!=destination.account||old.remoteId!=destination.remoteId)){
            // Stop the obsolete placement lease, not the owner's selected
            // work. Exact pending writes survive for journal reconciliation.
            for(id in affectedCustomClaims(db,module))db.delete("claims","work_id=?",arrayOf(id))
        }
        Unit
    }
    /** A verified provider folder ID follows an owner move/rename; a
     * concurrent explicit rebind must never be overwritten by stale proof. */
    fun relocateDestination(module:String,scope:String,expected:Destination,path:String):Boolean=tx{db->
        require(expected.account.isNotBlank()&&expected.remoteId>0&&path.isNotBlank())
        db.update("destination_bindings",values("path" to path),
            "module=? AND scope=? AND account=? AND path=? AND remote_id=?",
            arrayOf(module,scope,expected.account,expected.path,expected.remoteId.toString()))==1
    }
    fun destination(module:String,scope:String):Destination?=query(readableDatabase,
        "SELECT * FROM destination_bindings WHERE module=? AND scope=?",listOf(module,scope)){Destination(it.s("account"),it.s("path"),it.n("remote_id"))}.singleOrNull()
    /** Only actual retained publication bindings, not the discovery
     * catalogue, contribute to the Games Gallery. Dependencies, patches
     * and DLC remain parts of their package rather than standalone games. */
    internal fun galleryGameWorkIds(account:String,folder:String):List<String>{
        if(account!=currentBrowser()||folder.isBlank()||!folder.startsWith('/'))return emptyList()
        val prefix=folder.trimEnd('/')+"/"
        // Binary lexicographic range: slash is immediately below '0'.
        // '/Games-other' and '/Games2' are outside this exact descendant range.
        val upper=prefix.dropLast(1)+"0"
        return query(readableDatabase,"""SELECT DISTINCT w.id FROM objects o INDEXED BY objects_gallery_path
            JOIN bindings b ON b.object_id=o.id
            JOIN members m ON m.work_id=b.work_id AND m.id=b.member_id AND m.version=b.version
            JOIN works w ON w.id=m.work_id
            WHERE o.account=? AND o.valid=1 AND o.verified_at>0 AND b.verified_at>0
                AND o.path>=? AND o.path<? AND w.inventory=1 AND w.module IN ('Games','Torrents') AND w.removed=0
                AND m.active=1 AND m.removed=0 AND COALESCE(m.destination,w.module)='Games'
            ORDER BY w.id""",listOf(account,prefix,upper)){it.s("id")}
    }

    /** Resolve only verified configured destination roots for an exact
     * account and path from an existing remote-location receipt. A sibling
     * prefix cannot match; nested roots outrank parents, equally specific
     * roots remain ambiguous. Nothing here opens or guesses file contents. */
    /** Exact local route signature for Gallery's pending assessment wake.
     * A corrected owner destination may change an existing file's domain
     * without any new numerical rating. No Download operation is initiated. */
    fun galleryDestinationRevision(account:String):String=JSONArray(query(readableDatabase,
        "SELECT module,path,remote_id FROM destination_bindings WHERE scope='default' AND account=? AND remote_id>0 ORDER BY module,path,remote_id",
        listOf(account)){JSONArray(listOf(it.s("module"),it.s("path"),it.n("remote_id")))}).toString()

    fun destinationDomains(account:String,path:String):List<String>{
        fun clean(value:String):String?{
            if(!value.startsWith('/')||value.contains("//")||value.contains('\\')||value.split('/').any{it=="."||it==".."})return null
            return value.trimEnd('/').ifEmpty{"/"}
        }
        if(account.isBlank())return emptyList()
        val actual=clean(path)?:return emptyList()
        val roots=query(readableDatabase,"""SELECT module,path FROM destination_bindings WHERE account=? AND
            scope='default' AND remote_id>0""",listOf(account)){it.s("module") to it.s("path")}
            .mapNotNull{(module,root)->clean(root)?.let{module to it}}
            .filter{(_,root)->actual!=root&&(root=="/"||actual.startsWith(root+"/"))}
        val strongest=roots.maxOfOrNull{it.second.length}?:return emptyList()
        return roots.filter{it.second.length==strongest}.map{it.first}.distinct().sorted()
    }
}
