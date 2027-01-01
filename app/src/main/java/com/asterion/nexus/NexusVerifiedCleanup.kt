package com.asterion.nexus

import android.content.Context
import com.ailm.android.runtime.StandaloneRuntime
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex

/** Only independently verified, exact source custody is admitted. Cleanup
 * carries its own reason and never becomes owner feedback. The remote
 * operation journal supplies durable cause and recovery. */
internal object NexusVerifiedCleanup {
    private fun pin(r:NexusCloudOperations.Remote,modified:Long)=FgCloudRevision.Selection(r.path,r.fsId,r.bytes,modified,r.md5)
    private fun uri(r:NexusCloudOperations.Remote,modified:Long)=FgTeraboxDocumentsProvider.uriForAccountSelection(r.account,pin(r,modified))
    private fun retained(c:Context,r:NexusCloudOperations.Remote,sha:String,donor:Boolean):Boolean{
        val registry=NexusRegistry(c);val row=registry.remote(r.account,r.fsId)?:return false
        return row.sha256==sha&&row.path==r.path&&row.length==r.bytes&&row.md5==r.md5&&(!donor||!row.pinned)&&
            registry.hasVerifiedCloudLocation(row)&&!NexusAsterionPackage.supports(r.path,null)
    }
    private fun protected(c:Context,r:NexusCloudOperations.Remote,sha:String,proof:NexusCloudOperations.Cleanup):Boolean{
        if(!FgTeraboxClient.scopeActive(c,r.account)||!retained(c,r,sha,true))return true
        if(NexusRegistry(c).retainedResultIndex().use{h->h.readableDatabase.rawQuery("SELECT 1 FROM publication_staging WHERE sha256=?",arrayOf(sha)).use{it.moveToFirst()}})return true
        return !NexusDownloadV11Store(c).use{
            if(proof.reason=="media-duplicate")it.equivalentMediaCleanupAllowed(r.account,r.fsId,sha,r.bytes,r.md5,
                checkNotNull(proof.survivor),checkNotNull(proof.survivorSha))
            else it.duplicateCleanupAllowed(r.account,r.fsId,sha,r.bytes,r.md5,proof.reason=="duplicate")
        }
    }
    /** Exact duplicate comparison is stronger than visual similarity. If two
     * independent accepted Core descriptions conflict, retain both for the
     * actual discrepancy rather than discarding an owner correction. */
    private fun coreCompatible(c:Context,old:NexusCloudOperations.Remote,oldRev:FgCloudRevision.Selection,
        next:NexusCloudOperations.Remote,newRev:FgCloudRevision.Selection):Boolean{
        fun facts(r:NexusCloudOperations.Remote,rev:FgCloudRevision.Selection):StandaloneRuntime.GalleryFacts?{
            if(!FgTeraboxClient.mime(r.path).startsWith("image/"))return null
            val bound=NexusCloudIdentity.boundArtwork(c,FgTeraboxDocumentsProvider.uriForAccountSelection(r.account,rev),r)?:return null
            return StandaloneRuntime.nexusGalleryFacts(c,bound.imageId,bound.uri)
                ?:error("Current Core metadata unavailable")
        }
        val a=facts(old,oldRev)?:return true
        if(a.tags.isEmpty()&&a.memberships.isEmpty()&&!a.currentlyAnalysed)return true
        val b=facts(next,newRev)?:return false
        return b.characters.containsAll(a.characters)&&b.series.containsAll(a.series)&&b.tags.containsAll(a.tags)&&
            b.memberships.containsAll(a.memberships)&&a.subjectTags.all{it in b.subjectTags}
    }

    /** Recheck survivor's exact provider selection and both verified SHA
     * receipts under the same ordered folder locks as destructive dispatch. */
    fun current(c:Context,old:NexusCloudOperations.Remote,rev:FgCloudRevision.Selection,proof:NexusCloudOperations.Cleanup):Boolean{
        if(protected(c,old,proof.donorSha,proof))return false
        val survivor=proof.survivor
        if(survivor==null)return proof.reason=="junk"
        val keeperModified=checkNotNull(proof.survivorModified)
        val keeperSha=checkNotNull(proof.survivorSha)
        if(proof.reason=="duplicate"&&NexusLibraryDuplicateDiscovery.ownerKeptPair(c,old,rev.modified,survivor,keeperModified,proof.donorSha))return false
        if(FgTeraboxClient.mime(old.path).startsWith("image/")&&FgTeraboxClient.mime(survivor.path).startsWith("image/")&&
            StandaloneRuntime.immersiveKeptCloudPair(c,old.account,old.fsId,old.path,proof.donorSha,old.bytes,rev.modified,old.md5,
                survivor.fsId,survivor.path,keeperSha,survivor.bytes,keeperModified,survivor.md5))return false
        if(proof.reason in setOf("visual-duplicate","media-duplicate")){
            val details=org.json.JSONObject(checkNotNull(proof.visualEvidence))
            if(details.optString("donorSha")!=proof.donorSha||details.optString("survivorSha")!=proof.survivorSha||
                (if(proof.reason=="visual-duplicate")!details.optString("witness").matches(Regex("[0-9a-f]{64}:[0-9a-f]{64}"))
                 else details.optString("schema")!="asterion.verified-media-duplicate/1"||!details.optString("witness").matches(Regex("[0-9a-f]{64}"))))return false
            // The final custody gate also enforces publication correspondence;
            // recovery or another caller cannot bypass the discovery gate.
            if(proof.reason=="visual-duplicate"&&details.optString("method")=="exact-contained-crop"&&
                !NexusCropPublicationAuthority.proved(c,old,proof.donorSha,survivor,checkNotNull(proof.survivorSha)))return false
            if(proof.reason=="media-duplicate"&&details.optString("method")=="same-member-selected-original-audio-and-all-captions/1"&&
                !NexusDownloadV11Store(c).use{survivor.fsId in it.mediaDuplicatePeers(old.account,old.fsId,old.bytes,old.md5,survivor.fsId-1L,1)})
                return false
            return survivor.account==old.account&&survivor.fsId!=old.fsId&&
                retained(c,survivor,checkNotNull(proof.survivorSha),false)&&
                NexusCloudOperations.inspectSelected(c,uri(survivor,checkNotNull(proof.survivorModified)))==survivor
        }
        if(proof.reason!="duplicate")return false
        val modified=checkNotNull(proof.survivorModified);val sha=checkNotNull(proof.survivorSha)
        return old.account==survivor.account&&old.fsId!=survivor.fsId&&old.bytes==survivor.bytes&&old.md5==survivor.md5&&
            sha==proof.donorSha&&retained(c,survivor,sha,false)&&
            NexusCloudOperations.inspectSelected(c,uri(survivor,modified))==survivor&&
            coreCompatible(c,old,rev,survivor,pin(survivor,modified))&&
            NexusDownloadV11Store(c).use{it.exactDuplicatePackageCompatible(old.account,old.fsId,survivor.fsId,sha,old.bytes,old.md5)}
    }

    /** Both copies have exactly the same bytes. Retain the newest exact
     * location-specific progress and redirect canonical progress selection
     * without changing any rating event, book mark or content relationship. */
    fun prepare(c:Context,old:NexusCloudOperations.Remote,rev:FgCloudRevision.Selection,
        proof:NexusCloudOperations.Cleanup,operation:String):Boolean{
        if(!current(c,old,rev,proof))return false
        val next=proof.survivor?:return proof.reason=="junk"
        val newRev=pin(next,checkNotNull(proof.survivorModified))
        val registry=NexusRegistry(c);val hash=proof.donorSha
        if(proof.reason=="media-duplicate"){
            val evidence=org.json.JSONObject(checkNotNull(proof.visualEvidence))
            if(NexusCorpusProtocol.digest(evidence)!=operation)return false
            val successor=checkNotNull(proof.survivorSha)
            if(!NexusGalleryEditionFacts.stage(c,old.account,rev,newRev,hash,successor,operation))return false
            val method=evidence.getString("method")
            val lossless=method in setOf("flac-exact","wav-flac-exact")
            val retainedMp3=method=="mp3-exact-elementary-retained-metadata/1"
            val packetAudio=method=="m4a-exact-packets"||retainedMp3
            if(retainedMp3){
                val body=evidence.getJSONObject("evidence")
                val a=body.getJSONObject("prior");val b=body.getJSONObject("successor")
                if(a.getLong("bytes")!=old.bytes||b.getLong("bytes")!=next.bytes||
                    !a.getString("framesSha256").matches(Regex("[0-9a-f]{64}"))||
                    listOf("framesSha256","frames","samples","rate","channels").any{a.get(it).toString()!=b.get(it).toString()}||
                    listOf("id3v2","id3v1").any{!a.isNull(it)&&a.optString(it)!=b.optString(it)}||
                    body.getLong("priorDurationUs")!=evidence.getLong("durationUs")||
                    kotlin.math.abs(body.getLong("priorDurationUs")-body.getLong("survivorDurationUs"))>1000L)return false
            }
            return registry.preserveMediaEditionState(old.account,old.fsId,next.fsId,hash,successor,rev,newRev,
                evidence.getLong("durationUs"),operation,lossless,method=="wav-flac-exact",packetAudio,retainedMp3)
        }
        if(proof.reason=="visual-duplicate"){
            val evidence=org.json.JSONObject(checkNotNull(proof.visualEvidence))
            if(NexusCorpusProtocol.digest(evidence)!=operation)return false
            val successor=checkNotNull(proof.survivorSha)
            if(!NexusGalleryEditionFacts.stage(c,old.account,rev,newRev,hash,successor,operation))return false
            val rated=arrayOf(old.account,old.fsId.toString(),old.bytes.toString(),rev.modified.toString(),old.md5)
            val newRated=arrayOf(next.account,next.fsId.toString(),next.bytes.toString(),newRev.modified.toString(),next.md5)
            return registry.retainedResultIndex().use{h->
                val db=h.writableDatabase;db.beginTransactionNonExclusive()
                try{
                    // A transformed still does not replace a live book,
                    // playback, editable dependency or separately reviewed
                    // original. Exact metadata lineage is preserved.
                    for(table in listOf("reading_progress","playback_progress","reader_bookmarks","native_recognition_reviews"))
                        if(db.rawQuery("SELECT 1 FROM $table WHERE ${if(table=="native_recognition_reviews")"source_sha" else "sha256"}=? LIMIT 1",arrayOf(hash)).use{it.moveToFirst()})
                            return@use false
                    if(db.rawQuery("SELECT 1 FROM content_relations WHERE source_sha=? AND kind<>'media_edition_supersedes' LIMIT 1",arrayOf(hash)).use{it.moveToFirst()})return@use false
                    if(!NexusRegistry.preserveExactRating(db,hash,successor,rated,newRated))return@use false
                    db.execSQL("INSERT OR IGNORE INTO content_relations(output_sha,source_sha,kind,operation,created_at) VALUES(?,?,?,?,?)",
                        arrayOf(successor,hash,"media_edition_supersedes",operation,System.currentTimeMillis()))
                    db.setTransactionSuccessful();true
                }finally{db.endTransaction()}
            }
        }
        val oldItem=registry.findSourceIdentity("cloud-verified",old.account,"terabox:${old.account}:${old.fsId}")?:return false
        val newItem=registry.findSourceIdentity("cloud-verified",next.account,"terabox:${next.account}:${next.fsId}")?:return false
        if(oldItem.sha256!=hash||newItem.sha256!=hash||oldItem.length!=old.bytes||newItem.length!=next.bytes||oldItem.mime!=newItem.mime)return false
        val oldIdentity=NexusPlaybackHistory.cloudIdentity(old.account,old.fsId.toString(),old.bytes,rev.modified/1000L)?:return false
        val newIdentity=NexusPlaybackHistory.cloudIdentity(next.account,next.fsId.toString(),next.bytes,newRev.modified/1000L)?:return false
        val targetUri=uri(next,newRev.modified).toString()
        val rated=arrayOf(old.account,old.fsId.toString(),old.bytes.toString(),rev.modified.toString(),old.md5)
        val newRated=arrayOf(next.account,next.fsId.toString(),next.bytes.toString(),newRev.modified.toString(),next.md5)
        return registry.retainedResultIndex().use{h->
            val db=h.writableDatabase;db.beginTransactionNonExclusive()
            try{
                if(!NexusRegistry.preserveExactRating(db,hash,hash,rated,newRated))return@use false
                for(table in listOf("reading_progress","playback_progress")){
                    if(db.rawQuery("SELECT 1 FROM $table WHERE sha256=? AND selected_location=? AND (local_pin<>0 OR local_receipt<>0)",
                        arrayOf(hash,oldItem.locationId.toString())).use{it.moveToFirst()})return@use false
                }
                // Provider-path-specific explicit track settings are not
                // automatically interchangeable even for equal bytes.
                if(registry.hasExplicitCleanupTrackChoice(hash,old.account,rev))return@use false
                val oldRows=db.rawQuery("SELECT kind,identity,position,total,updated_at,remaining_scroll FROM cloud_progress WHERE scope=? AND identity LIKE ?",
                    arrayOf(old.account,old.account+":"+old.fsId+":%")).use{q->
                    buildList{while(q.moveToNext())add(listOf(q.getString(0),q.getString(1),q.getLong(2),q.getLong(3),q.getLong(4),q.getLong(5)))}}
                for(row in oldRows){
                    val kind=row[0] as String;val id=row[1] as String;val total=row[3] as Long;val updated=row[4] as Long
                    if(!NexusPlaybackHistory.sameCloudRevision(id,oldIdentity))return@use false
                    val existing=db.rawQuery("SELECT total,updated_at,position,remaining_scroll FROM cloud_progress WHERE scope=? AND kind=? AND identity=?",
                        arrayOf(next.account,kind,newIdentity)).use{q->if(q.moveToFirst())List(4){q.getLong(it)} else null}
                    if(existing!=null&&(existing[0]!=total||existing[1]==updated&&(existing[2]!=row[2]||existing[3]!=row[5])))return@use false
                    db.execSQL("""INSERT OR IGNORE INTO cloud_progress(scope,kind,identity,uri,mime,name,position,total,updated_at,source_bytes,source_modified,remaining_scroll)
                        SELECT scope,kind,?,?,mime,?,position,total,updated_at,?,?,remaining_scroll FROM cloud_progress WHERE scope=? AND kind=? AND identity=?""",
                        arrayOf(newIdentity,targetUri,newItem.displayName,next.bytes,newRev.modified,old.account,kind,id))
                    if(existing!=null&&updated>existing[1])
                        db.execSQL("UPDATE cloud_progress SET position=?,total=?,updated_at=?,remaining_scroll=?,uri=?,name=?,source_bytes=?,source_modified=? WHERE scope=? AND kind=? AND identity=? AND updated_at<?",
                            arrayOf(row[2],total,updated,row[5],targetUri,newItem.displayName,next.bytes,newRev.modified,next.account,kind,newIdentity,updated))
                }
                for(table in listOf("reading_progress","playback_progress"))
                    db.execSQL("UPDATE $table SET selected_location=? WHERE sha256=? AND selected_location=? AND local_pin=0 AND local_receipt=0",
                        arrayOf(newItem.locationId,hash,oldItem.locationId))
                db.execSQL("UPDATE collection_members SET selected_location=? WHERE sha256=? AND selected_location=?",
                    arrayOf(newItem.locationId,hash,oldItem.locationId))
                db.setTransactionSuccessful();true
            }finally{db.endTransaction()}
        }
    }

    /** Only after acknowledged remote disappearance. Keep every original
     * content record/owner rating and separate cause; never call markRemovedRemote.
     * If the survivor later disappeared, ordinary acquisition can repair it. */
    fun finish(c:Context,entry:NexusCloudOperations.Move,absentAt:Long):Boolean{
        val old=entry.original;val cleanup=checkNotNull(entry.cleanup)
        val modified=checkNotNull(entry.selectedModified);val registry=NexusRegistry(c)
        val client=FgTeraboxClient.forScope(c,old.account)
        // A temporary network error is not disappearance. Reconcile
        // successor custody before mutating local donor state, so a restart
        // cannot discard live work bindings merely due to an expired link.
        val keeper=cleanup.survivor?.let{r->
            try{
                if(NexusCloudOperations.inspectSelected(c,uri(r,checkNotNull(cleanup.survivorModified)))!=r)return false
                if(!retained(c,r,checkNotNull(cleanup.survivorSha),false))return false
                r
            }catch(e:Exception){
                if(Thread.currentThread().isInterrupted)throw e
                if(client.confirmedPathAbsent(r.account,r.path))null
                else {
                    val current=runCatching{NexusCloudOperations.inspect(c,r.account,r.path)}.getOrNull()
                    if(current!=null&&current!=r)null else return false
                }
            }
        }
        val exact=FgTeraboxSearchIndex(c,client,old.account,null).use{
            it.noteFileDepartureRevision(old.account,old.path,old.fsId,old.bytes,old.md5,modified)
        }
        if(!exact)return true // positively newer identity remains untouched
        if(!registry.retireRatingPolicyRemoteProof(old.account,old.fsId,old.path,old.bytes,old.md5,cleanup.donorSha,absentAt))return false
        StandaloneRuntime.completeVerifiedArtworkCleanup(c,old.account,old.fsId,old.path,old.bytes,old.md5,modified,
            cleanup.donorSha,cleanup.reason,checkNotNull(entry.ratingProof),absentAt)
        StandaloneRuntime.retireRatingPolicyArtwork(c,old.account,old.fsId,old.path,old.bytes,old.md5,modified,absentAt)
        NexusDownloadV11Store(c).use{store->
            if(cleanup.reason=="junk")store.markVerifiedJunkRemote(old.account,old.fsId,cleanup.donorSha,old.bytes,old.md5,checkNotNull(entry.ratingProof),absentAt)
            else store.markExactDuplicateRemote(old.account,old.fsId,cleanup.donorSha,old.bytes,old.md5,
                keeper,checkNotNull(entry.ratingProof),absentAt,cleanup.survivorSha?:cleanup.donorSha)
        }
        registry.retainedResultIndex().use{h->
            val db=h.writableDatabase;db.beginTransactionNonExclusive()
            try{
                val identity=NexusPlaybackHistory.cloudIdentity(old.account,old.fsId.toString(),old.bytes,modified/1000L)
                if(keeper!=null&&identity!=null){
                    db.execSQL("CREATE TABLE IF NOT EXISTS duplicate_retired_cloud_progress AS SELECT * FROM cloud_progress WHERE 0")
                    db.execSQL("INSERT INTO duplicate_retired_cloud_progress SELECT * FROM cloud_progress WHERE scope=? AND identity=?",
                        arrayOf(old.account,identity))
                    db.delete("cloud_progress","scope=? AND identity=?",arrayOf(old.account,identity))
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        registry.resolveOrganizationReview(old.account,old.path,old.fsId)
        return true
    }
}
