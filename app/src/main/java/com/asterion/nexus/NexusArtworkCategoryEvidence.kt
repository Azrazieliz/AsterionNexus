package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import com.ailm.android.runtime.StandaloneRuntime
import org.json.JSONObject
import java.io.File

/** Owner-reviewed media category is descriptive evidence for the exact
 * original. It is not a content rating, folder-derived training label or
 * visual style guess. Exact duplicate bytes within the same owner account
 * can carry that content classification after a verified physical move. */
internal object NexusArtworkCategoryEvidence{
    private const val SCHEMA="nexus.artwork-owner-category/1"
    private val p=NexusCorpusProtocol
    private val values=setOf("artwork","cosplay")
    internal fun scope(pin:StandaloneRuntime.NexusRatingSource):JSONObject?{
        val account=pin.account?.takeIf{it.isNotBlank()}?:return null
        val sha=pin.sha256?.takeIf(p.sha::matches)?:return null
        val bytes=pin.bytes?.takeIf{it>0}?:return null
        if(pin.remoteId==null||pin.path.isNullOrBlank()||pin.checksum.isNullOrBlank())return null
        return JSONObject().put("account",account).put("sha256",sha).put("bytes",bytes)
    }
    internal fun file(c:Context,scope:JSONObject,create:Boolean):AtomicFile{
        val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-artwork-owner-category")
        require(dir.canonicalFile==dir)
        if(create)require(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        return AtomicFile(File(dir,p.digest(scope)+".signed"))
    }
    @Synchronized internal fun reviewed(c:Context,scope:JSONObject):String?{
        val row=NexusPhoneReview.load(file(c,scope,false))?:return null
        require(row.getString("schema")==SCHEMA&&p.same(scope,row.getJSONObject("scope"))&&
            row.getString("authority")=="explicit-owner-review"&&row.getLong("reviewedAt")>0)
        if(row.isNull("category"))return null
        return row.getString("category").also{require(it in values)}
    }
    /** Call only with an exact current Core verified source pin. Missing
     * source SHA, unsigned data, ambiguous labels or absent evidence abstain. */
    @Synchronized fun category(c:Context,pin:StandaloneRuntime.NexusRatingSource):String?{
        val scope=scope(pin)?:return null
        return reviewed(c,scope)
    }
    /** Explicit review action only: obtains the actual original fingerprint
     * when absent and binds the label to the same selected revision. Merely
     * displaying Metadata or classifying via E08 must never call this. */
    fun correct(c:Context,imageId:Int,expected:StandaloneRuntime.NexusRatingSource,value:String?):String?{
        require(value==null||value in values)
        require(expected.account!=null&&expected.remoteId!=null&&!expected.checksum.isNullOrBlank())
        val pin=checkNotNull(StandaloneRuntime.nexusPrepareComparisonFingerprint(imageId,expected)){"Original verification unavailable; no category was changed."}
        check(expected.matchesRevision(pin)&&StandaloneRuntime.nexusRatingSource(imageId)==pin){"Original changed; reopen review."}
        val scope=checkNotNull(scope(pin)){"Exact verified original required."}
        val account=checkNotNull(pin.account);val path=checkNotNull(pin.path)
        val cloud=com.openlocal.office.core.FgTeraboxClient.forScope(c,account)
        val live=NexusCloudOperations.exactFileDetails(cloud,account,path)
        check(live.optString("path")==path&&live.optInt("isdir",-1)==0&&
            NexusOrganizationListing.objectId(live)==pin.remoteId&&live.getString("size").toLong()==pin.bytes&&
            live.optString("md5").equals(pin.checksum,true)&&
            com.openlocal.office.core.FgCloudRevision.fromProviderSeconds(
                com.openlocal.office.core.FgCloudRevision.number(live,"server_mtime",0L))==com.openlocal.office.core.FgCloudRevision.canonicalMillis(pin.modified?:0L)){
            "Cloud original changed; reopen review."
        }
        val source=JSONObject().put("uri",pin.uri).put("path",pin.path).put("remoteId",pin.remoteId)
            .put("checksum",pin.checksum).put("modified",pin.modified)
        val row=JSONObject().put("schema",SCHEMA).put("scope",scope).put("sourceAtReview",source)
            .put("authority","explicit-owner-review").put("reviewedAt",System.currentTimeMillis())
            .put("imageId",imageId).put("category",value?:JSONObject.NULL)
        // Do not hold the evidence monitor while acquiring the Core image
        // gate above: automation checks categories while holding that gate.
        val retained=synchronized(this){
            check(!Thread.currentThread().isInterrupted&&StandaloneRuntime.nexusRatingSource(imageId)==pin){"Original changed; reopen review."}
            NexusPhoneReview.save(file(c,scope,true),row)
            check(category(c,pin)==value){"Category review could not be retained."}
            value
        }
        NexusE08CategoryReadout.invalidate()
        // The signed choice is already durable. Reuse an existing retained
        // E08 result when available, otherwise ordinary analysis enrols it.
        if(value!=null){
            try{
                StandaloneRuntime.nexusRetainedArtworkCategoryFeatures(imageId,pin)?.let{(ref,evidence)->
                    NexusE08CategoryReadout.observe(c,pin,ref,evidence)
                }
            }catch(_:Exception){/* Optional learning must not undo the saved owner correction. */}
        }
        try{StandaloneRuntime.ownerArtworkCategoryChanged(imageId,pin)}
        catch(_:Exception){/* Normal subsequent analysis still sees the signed correction. */}
        return retained
    }
}
