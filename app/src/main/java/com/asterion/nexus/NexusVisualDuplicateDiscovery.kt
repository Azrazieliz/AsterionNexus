package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.ailm.android.runtime.StandaloneRuntime
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.io.File
import java.io.FileOutputStream
import java.io.InterruptedIOException
import org.json.JSONObject

/** Ordinary E08 fingerprint candidates have no destructive authority.
 * Independently verify the full two source objects, compare original pixels,
 * persist exact pair outcome and only dispatch an actually proved rendition
 * cleanup. Failed/uncertain comparisons never become a dislike or label. */
internal object NexusVisualDuplicateDiscovery {
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus_visual_duplicate_proofs.sqlite",null,1){
        override fun onCreate(db:SQLiteDatabase){db.execSQL("CREATE TABLE pair(key TEXT PRIMARY KEY,state TEXT NOT NULL,proof TEXT)")}
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unknown visual duplicate proof schema")
    }
    private data class Source(val remote:NexusCloudOperations.Remote,val modified:Long,val sha:String){
        val uri get()=FgTeraboxDocumentsProvider.uriForAccountVersion(remote.account,remote.path,remote.bytes,remote.fsId.toString(),modified,remote.md5)
        val mime get()=FgTeraboxClient.mime(remote.path)
        fun json()=JSONObject().put("account",remote.account).put("id",remote.fsId).put("path",remote.path).put("bytes",remote.bytes)
            .put("md5",remote.md5).put("modified",modified).put("sha",sha)
    }
    private fun source(s:StandaloneRuntime.NexusRatingSource):Source?{
        val account=s.account?:return null;val path=s.path?:return null;val id=s.remoteId?:return null
        val bytes=s.bytes?:return null;val modified=s.modified?:return null;val sha=s.sha256?:return null
        val md5=s.checksum?.lowercase(java.util.Locale.ROOT)?:return null
        if(id<=0||bytes<=0||modified<=0||!sha.matches(Regex("[0-9a-f]{64}"))||!md5.matches(Regex("[0-9a-f]{32}")))return null
        if(FgTeraboxClient.mime(path) !in setOf("image/jpeg","image/png","image/webp"))return null
        return Source(NexusCloudOperations.Remote(account,id,path,bytes,md5),FgCloudRevision.canonicalMillis(modified),sha)
    }
    private fun <T> withOriginal(c:Context,s:Source,current:()->Boolean,block:(File)->T):T{
        if(!current())throw InterruptedIOException("Visual comparison paused")
        check(NexusCloudIdentity.selected(c,s.uri)==s.remote)
        val known=NexusCloudIdentity.verifiedRegistration(c,s.remote)
        if(known!=null){
            check(known.sha256==s.sha)
            return NexusCloudRetention.processingFile(c,known){!current()}.use{block(it.file)}
        }
        return NexusProcessingScratch.obtain(c,{!current()}){check(s.remote.bytes<=NexusPhoneBudget.spendable(c.cacheDir))}.use{lease->
            val result=FileOutputStream(lease.file).use{out->NexusCloudIdentity.verifySelectedTo(c,s.uri,s.remote.path.substringAfterLast('/'),s.mime,
                s.remote,out,{!current()}){_,_->}.also{out.fd.sync()}}
            check(result.sha256==s.sha&&result.length==s.remote.bytes&&current())
            block(lease.file)
        }
    }
    private fun pairKey(a:Source,b:Source)=NexusCorpusProtocol.digest(JSONObject().put("first",a.json()).put("second",b.json()).put("algorithm","complete-raster-variant/2"))
    /** A successful worker slice means a comparison finished, not that a
     * duplicate was removed. Interactive Review advances only on the exact
     * persisted verified-cleanup departure. */
    fun compareForReview(c:Context,first:StandaloneRuntime.NexusRatingSource,second:StandaloneRuntime.NexusRatingSource,current:()->Boolean):Boolean{
        val one=source(first)?:return false;val two=source(second)?:return false
        if(one.remote.account!=two.remote.account||one.remote.fsId==two.remote.fsId||one.sha==two.sha)return false
        val (a,b)=if(one.remote.fsId<two.remote.fsId)one to two else two to one
        if(!compare(c,first,second,current))return false
        return Store(c).use{h->h.readableDatabase.rawQuery("SELECT proof FROM pair WHERE key=? AND state='removed'",arrayOf(pairKey(a,b))).use{q->
            if(!q.moveToFirst()||q.isNull(0))return@use false
            val evidence=JSONObject(q.getString(0))
            val donor=if(evidence.optString("donorSha")==a.sha)a else b
            NexusCloudOperations.confirmedVerifiedCleanupDeparture(c,donor.remote.account,donor.remote.fsId,
                NexusCorpusProtocol.digest(evidence),"visual-duplicate")
        }}
    }
    fun compare(c:Context,first:StandaloneRuntime.NexusRatingSource,second:StandaloneRuntime.NexusRatingSource,current:()->Boolean):Boolean{
        val one=source(first)?:return true;val two=source(second)?:return true
        if(one.remote.account!=two.remote.account||one.remote.fsId==two.remote.fsId||one.sha==two.sha)return true
        val (a,b)=if(one.remote.fsId<two.remote.fsId)one to two else two to one
        val key=pairKey(a,b)
        fun cropAuthority():Boolean=current()&&NexusCropPublicationAuthority.proved(c,a.remote,a.sha,b.remote,b.sha)
        return Store(c).use{h->
            val db=h.writableDatabase
            val row=db.rawQuery("SELECT state,proof FROM pair WHERE key=?",arrayOf(key)).use{q->
                if(q.moveToFirst())q.getString(0) to q.getString(1)else null}
            if(row?.first in setOf("different","removed"))return@use true
            val activity=com.ailm.android.runtime.NexusAutomationActivityJournal.begin(c,
                com.ailm.android.runtime.NexusAutomationActivityJournal.Source(a.uri.toString(),a.remote.path,"image",
                    a.remote.account,a.remote.fsId,a.remote.bytes,a.modified,a.remote.md5),
                "Duplicates","Comparing exact visual originals",
                com.ailm.android.runtime.NexusAutomationActivityJournal.Detail(note=b.remote.path))
            try{
            val evidence=if(row?.first in setOf("proved","crop-authority"))JSONObject(checkNotNull(row?.second))else{
                val proof=withOriginal(c,a,current){left->withOriginal(c,b,current){right->NexusRasterVariantProof.compare(left,a.mime,right,b.mime){!current()}}}
                if(!current())return@use false
                if(proof==null){db.execSQL("INSERT OR REPLACE INTO pair VALUES(?,'different',NULL)",arrayOf(key))
                    activity?.finish("Distinct originals retained");return@use true}
                val donor=if(proof.donorFirst)a else b;val keeper=if(proof.donorFirst)b else a
                JSONObject().put("schema","asterion.verified-visual-duplicate/1").put("donor",donor.json()).put("survivor",keeper.json())
                    .put("donorSha",donor.sha).put("survivorSha",keeper.sha).put("method",proof.method).put("transform",proof.transform)
                    .put("cropX",proof.x).put("cropY",proof.y).put("donorWidth",proof.donorWidth).put("donorHeight",proof.donorHeight)
                    .put("survivorWidth",proof.survivorWidth).put("survivorHeight",proof.survivorHeight).put("witness",proof.witness)
                    .also{db.execSQL("INSERT OR REPLACE INTO pair VALUES(?,'proved',?)",arrayOf(key,it.toString()))}
            }
            if(!current())return@use false
            // Exact containment alone may be an independently authored
            // emblem reused in a new composition. Preserve the actual pixel
            // witness while awaiting contextual corroboration. A retry or
            // later publication reconciliation does not reopen either original.
            val crop=evidence.getString("method")=="exact-contained-crop"
            if(crop&&!cropAuthority()){
                db.execSQL("UPDATE pair SET state='crop-authority' WHERE key=?",arrayOf(key))
                activity?.finish("Crop correspondence requires more evidence","unresolved")
                return@use false
            }
            if(row?.first=="crop-authority")db.execSQL("UPDATE pair SET state='proved' WHERE key=?",arrayOf(key))
            val donor=if(evidence.getString("donorSha")==a.sha)a else b
            val keeper=if(donor==a)b else a
            val cleanup=NexusCloudOperations.Cleanup("visual-duplicate",donor.sha,keeper.remote,keeper.modified,keeper.sha,evidence.toString())
            val result=NexusCloudOperations.deleteAutomaticallyVerified(c,donor.uri,donor.remote,NexusCorpusProtocol.digest(evidence),cleanup,
                {!current()},{current()&&(!crop||cropAuthority())})
            if(result.state=="DELETED"||result.state=="RESTORED"){
                db.execSQL("UPDATE pair SET state='removed' WHERE key=?",arrayOf(key))
                activity?.finish(if(result.state=="DELETED")"Verified duplicate decision complete" else "Distinct custody retained")
                true
            }else{
                activity?.finish("Duplicate decision awaiting verification","unresolved");false
            }
            }catch(failure:Exception){
                val interrupted=!current()||Thread.currentThread().isInterrupted
                activity?.finish(if(interrupted)"Comparison interrupted" else "Comparison failed",
                    if(interrupted)"interrupted" else "failed",
                    com.ailm.android.runtime.NexusAutomationActivityJournal.Detail(note=failure.javaClass.simpleName))
                throw failure
            }finally{activity?.close()}
        }
    }
}
