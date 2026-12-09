package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import com.ailm.android.runtime.NexusCorpusFusion
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.io.InterruptedIOException

/** Actual live read access to observed originals. A prior full download or
 * SHA registration is not a requirement. Unknown evidence stays unknown.
 * Nothing here can mutate, classify or reorganize the media. */
internal object NexusObservedLibrary{
    private val P=NexusCorpusProtocol
    data class Live(val uri:Uri,val bytes:Long,val cloud:FgTeraboxClient?,val details:JSONObject?)
    fun check(c:Context,selected:NexusCorpusInventory.Observed):Live{
        val e=selected.entry
        val s=NexusCorpusConsent.requireScope(c,NexusPartnerBridge.embeddedOwner(c),selected.scope.id)
        P.require(selected.expires>System.currentTimeMillis(),"EXPIRED","Renew original read handle")
        if(s.kind=="device-tree"){
            val actual=NexusCorpusDevice.stat(c,s.root,e.path)
            P.require(!actual.directory&&NexusCorpusDevice.revision(s.root,actual)==e.revision,
                "STALE","Device source changed; refresh the Library observation")
            return Live(NexusCorpusDevice.document(c,s.root,e.path),actual.bytes,null,null)
        }
        return cloud(c,s,e,false)
    }
    /** The inventory worker is authorized through the original inventory
     * lease. Reuse its exact metadata checks without creating a live handle. */
    fun cloud(c:Context,s:NexusCorpusConsent.Scope,e:NexusCorpusInventory.Entry,verification:Boolean):Live{
        P.require(s.kind=="terabox"&&P.inside(s.root,e.path),"PERMISSION","Source is outside Nexus Library")
        val client=FgTeraboxClient.forScope(c,s.account)
        client.requireScope(s.account)
        val details=client.fileDetails(e.path)
        NexusCloudObservation.requireExact(e,details,verification)
        client.requireScope(s.account)
        return Live(FgTeraboxDocumentsProvider.uriForAccount(s.account,e.path,e.bytes),e.bytes,client,details)
    }
    /** For device providers, preserve their native descriptor/stream even
     * when no size/mtime or seekable fd is available. Android's existing
     * persisted grant is the authority. Cloud reads use the private proxy. */
    fun openDevice(c:Context,selected:NexusCorpusInventory.Observed,signal:CancellationSignal?):ParcelFileDescriptor{
        val source=check(c,selected)
        P.require(source.cloud==null,"SCHEMA","Expected device source")
        return c.contentResolver.openFileDescriptor(source.uri,"r",signal)
            ?:throw NexusCorpusProtocol.Denied("UNAVAILABLE","Provider original cannot be opened")
    }
    private fun knownDigest(c:Context,selected:NexusCorpusInventory.Observed,source:Live):String?{
        val e=selected.entry;val s=selected.scope
        val registry=NexusRegistry(c)
        if(source.cloud!=null){
            if(e.md5.isEmpty())return null
            return registry.corpusReadDatabase().use{db->
                db.rawQuery("SELECT r.sha256 FROM remote_locations r JOIN remote_content_proofs p ON "+
                    "p.account=r.account AND p.fs_id=r.fs_id AND p.sha256=r.sha256 AND p.bytes=r.bytes AND p.md5=r.remote_md5 "+
                    "WHERE r.account=? AND r.fs_id=? AND r.path=? AND r.bytes=? AND r.remote_md5=?",
                    arrayOf(s.account,e.fsId.toString(),e.path,e.bytes.toString(),e.md5)).use{
                        if(it.moveToFirst())it.getString(0)else null
                    }
            }
        }
        if(e.bytes<=0||e.modified<=0)return null
        return registry.corpusReadDatabase().use{h->
            h.rawQuery("SELECT sha256 FROM device_content_proofs WHERE tree_uri=? AND document_id=? AND bytes=? AND modified=? AND mime=?",
                arrayOf(s.root,e.path,e.bytes.toString(),e.modified.toString(),e.mime)).use{if(it.moveToFirst())it.getString(0) else null}
        }
    }
    private fun digest(c:Context,selected:NexusCorpusInventory.Observed,source:Live):String{
        val md=MessageDigest.getInstance("SHA-256")
        val providerMd=if(selected.entry.md5.isNotEmpty())MessageDigest.getInstance("MD5")else null
        var count=0L
        c.contentResolver.openInputStream(source.uri)?.use{input->
            val buf=ByteArray(256*1024);var empty=0
            while(true){
                if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Original read cancelled")
                val n=input.read(buf)
                if(n<0)break
                if(n==0){if(++empty>8)throw InterruptedIOException("Original stream made no progress");continue}
                empty=0;count=Math.addExact(count,n.toLong())
                P.require(source.bytes<0||count<=source.bytes,"STALE","Original length changed")
                md.update(buf,0,n);providerMd?.update(buf,0,n)
            }
        }?:throw NexusCorpusProtocol.Denied("UNAVAILABLE","Original stream unavailable")
        P.require(source.bytes<0||source.bytes==count,"STALE","Original length changed")
        if(providerMd!=null)P.require(P.hex(providerMd.digest())==selected.entry.md5,"STALE","Original checksum changed")
        check(c,selected)
        return P.hex(md.digest())
    }
    /** Metadata for a registered original without a full-corpus snapshot. */
    fun registeredMetadata(c:Context,item:NexusRegistry.Item,collection:String,legacy:Boolean=false):JSONObject{
        val sha=item.sha256;val registry=NexusRegistry(c)
        val ratings=JSONArray();var generic:JSONObject?=null
        registry.corpusReadDatabase().use{h->
            h.rawQuery("SELECT score,updated_at FROM file_ratings WHERE sha256=?",arrayOf(sha)).use{
                if(it.moveToFirst())generic=JSONObject().put("score",it.getInt(0)).put("updatedAtEpochMs",it.getLong(1))
                    .put("source","NexusRegistry.file_ratings").put("kind","owner")
            }
        }
        var evidence:JSONObject?=null
        val dbFile=c.getDatabasePath("ailm_android.sqlite")
        if(item.mime.startsWith("image/")&&dbFile.isFile){
            SQLiteDatabase.openDatabase(dbFile.path,null,SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use{db->
                val projection=NexusCorpusFusion(db)
                val exact=projection.imageEvidence("",0,"","",NexusLibraryProvider.uriForItem(c,item).toString(),sha,item.length)
                evidence=if(exact.optString("knowledgeStatus")=="unindexed-or-unverified-binding")
                    projection.imageEvidence("",0,"","",NexusLibraryProvider.uriFor(c,sha).toString(),sha,item.length)
                else exact
            }
        }
        val artwork=evidence?.optBoolean("artworkRatingAuthority")==true
        val core=evidence?.optJSONObject("ownerRating")
        generic?.let{ratings.put(if(artwork)it.put("kind","saved-content-rating")else it)}
        if(core!=null)ratings.put(core)
        val effective=if(artwork)core?.getInt("score")else generic?.getInt("score")
        val out=NexusRegisteredSource.pin(collection,item.locationId,sha,item.length,item.displayName,item.mime,item.sourceKind,legacy)
            .put("verificationStatus","registered-byte-verified")
            .put("ratings",ratings).put("effectiveOwnerRating",effective?:JSONObject.NULL)
            .put("ratingStatus",when{effective!=null->"owner-rated";artwork||!item.mime.startsWith("image/")->"unrated";!dbFile.isFile->"legacy-rating-unavailable";else->"no-bound-artwork-rating"})
            .put("canonicalAssociations",evidence?.optJSONArray("canonicalAssociations")?:JSONArray())
            .put("observations",evidence?.optJSONArray("observations")?:JSONArray())
            .put("corrections",evidence?.optJSONArray("corrections")?:JSONArray())
        evidence?.optJSONObject("fingerprintMetadata")?.let{out.put("fingerprintMetadata",it)}
        val revision=out.getString("assetRevision")
        NexusCorpusEvidence.Reader(c).use{NexusCorpusEvidence.append(it,out,out.getString("assetId"),revision,sha)}
        registry.corpusReadDatabase().use{db->
            val relations=NexusCorpusEvidence.relations(db,sha)
            if(relations.length()>0)out.put("contentRelations",relations)
            NexusNativeReviewEvidence.Reader(db).append(out,NexusNativeReviewEvidence.registered(item.locationId),sha,item.length)
        }
        out.put("metadataRevision",P.digest(out))
        return out
    }
    fun metadata(c:Context,selected:NexusCorpusInventory.Observed,resolveContentRating:Boolean):JSONObject{
        val source=check(c,selected);val s=selected.scope;val e=selected.entry
        val reviewLocation=NexusNativeReviewEvidence.observed(s,e)
        val reviewedRevision=reviewLocation.revision(e.bytes,e.mime,e.modified,e.md5,e.path)
        var sha=knownDigest(c,selected,source)
        val reviewed=NexusRegistry(c).corpusReadDatabase().use{NexusNativeReviewEvidence.Reader(it).retainedDigest(reviewLocation,reviewedRevision,e.bytes)}
        if(reviewed!=null){
            P.require(sha==null||sha==reviewed,"STALE","Conflicting retained exact-source original proofs")
            sha=reviewed
        }
        val file=c.getDatabasePath("ailm_android.sqlite")
        var evidence:JSONObject?=null
        val hashedNow=sha==null&&resolveContentRating
        if(hashedNow)sha=digest(c,selected,source)
        if(file.isFile&&e.mime.startsWith("image/")){
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use{db->
                val projection=NexusCorpusFusion(db)
                if(sha==null&&source.cloud!=null&&e.md5.isNotEmpty())
                    sha=projection.exactCloudDigest(s.account,e.fsId,e.path,e.md5,e.bytes)
                val exact=sha
                if(exact!=null)evidence=projection.imageEvidence(if(source.cloud!=null)s.account else "",
                    e.fsId,e.path,e.md5,if(source.cloud==null)source.uri.toString() else "",exact,e.bytes)
            }
        }
        val ratings=JSONArray()
        val generic=sha?.let{hash->NexusRegistry(c).corpusReadDatabase().use{h->
            h.rawQuery("SELECT score,updated_at FROM file_ratings WHERE sha256=?",arrayOf(hash)).use{
                if(it.moveToFirst())JSONObject().put("score",it.getInt(0)).put("updatedAtEpochMs",it.getLong(1))
                    .put("source","NexusRegistry.file_ratings").put("kind","owner") else null
            }
        }}
        val core=evidence?.optJSONObject("ownerRating")
        val artwork=evidence?.optBoolean("artworkRatingAuthority")==true
        if(generic!=null)ratings.put(if(artwork)generic.put("kind","saved-content-rating")else generic)
        if(core!=null)ratings.put(core)
        val effective=if(artwork)core?.getInt("score") else generic?.getInt("score")
        val out=NexusCorpusInventory.asset(e,s)
            .put("originalSha256",sha?:JSONObject.NULL)
            .put("verificationStatus",if(sha==null)"observed-not-byte-verified" else if(hashedNow)"content-identity-resolved" else "retained-source-bound-digest")
            .put("ratings",ratings).put("effectiveOwnerRating",effective?:JSONObject.NULL)
            .put("ratingStatus",when{effective!=null->"owner-rated";sha==null->"content-identity-unresolved";artwork||!e.mime.startsWith("image/")->"unrated";!file.isFile->"legacy-rating-unavailable";else->"no-bound-artwork-rating"})
            .put("canonicalAssociations",evidence?.optJSONArray("canonicalAssociations")?:JSONArray())
            .put("observations",evidence?.optJSONArray("observations")?:JSONArray())
            .put("corrections",evidence?.optJSONArray("corrections")?:JSONArray())
        evidence?.optJSONObject("fingerprintMetadata")?.let{out.put("fingerprintMetadata",it)}
        // Provider metadata allowlist: never disclose download URLs, cookies,
        // bearer credentials or raw response envelopes.
        source.details?.let{d->
            val meta=JSONObject()
            for(key in listOf("fs_id","path","server_filename","size","server_mtime","server_ctime","local_mtime","local_ctime","md5","category","width","height","duration"))
                if(d.has(key))meta.put(key,d.get(key))
            out.put("providerMetadata",meta)
        }
        check(c,selected)
        if(sha!=null&&e.bytes>0){
            val exact=sha!!
            val revision=P.digest(e.id+":"+exact+":"+e.bytes+":"+e.md5+(if(s.kind=="device-tree")":"+e.modified else ""))
            out.put("assetRevision",revision)
            NexusCorpusEvidence.Reader(c).use{NexusCorpusEvidence.append(it,out,e.id,revision,exact)}
            NexusRegistry(c).corpusReadDatabase().use{db->
                val relations=NexusCorpusEvidence.relations(db,exact)
                if(relations.length()>0)out.put("contentRelations",relations)
                NexusNativeReviewEvidence.Reader(db).append(out,reviewLocation,exact,e.bytes)
            }
        }
        check(c,selected)
        out.put("metadataRevision",P.digest(out))
        return out
    }
}
