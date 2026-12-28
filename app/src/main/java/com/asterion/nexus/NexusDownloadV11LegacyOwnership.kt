package com.asterion.nexus

import android.content.Context
import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.NduSettings
import com.azrael.pixivdumpsync.PixivOriginalSelection
import com.azrael.pixivdumpsync.XOriginalPhotoSelection
import com.asterion.nexus.NexusDownloadV11Contract.Member
import com.asterion.nexus.NexusDownloadV11Contract.Receipt

/** Read-only bridge to old, byte-verified acquisition evidence. No external
 * calls, filename matching, bookmarks, previews or metadata-only cloud rows
 * are admitted. The common publisher must still verify the current account,
 * object and destination before this evidence becomes V11 ownership. */
internal object NexusDownloadV11LegacyOwnership {
    private val hash=Regex("[0-9a-f]{64}")
    private val md5=Regex("[0-9a-f]{32}")
    private val pixivPage=Regex("pixiv:([1-9][0-9]*):p([0-9]+)")
    private data class Original(val locationId:Long,val sha:String,val bytes:Long,
                                val account:String,val name:String)

    private fun exactArtworkCategory(member:Member):String?{
        if(member.method=="pixiv-original"&&member.mime.startsWith("image/")){
            val match=pixivPage.matchEntire(member.id)?:return null
            val page=match.groupValues[2].toIntOrNull()?:return null
            if(PixivOriginalSelection.isOriginal(member.url,match.groupValues[1],page))return "kuroha"
        }
        if(member.method=="x-original"&&member.mime.startsWith("image/")&&member.id.startsWith("x:")&&
            runCatching{XOriginalPhotoSelection.original(member.url)==member.url}.getOrDefault(false))return "x"
        return null
    }

    /** Source keys use the exact provider original address used at ingestion,
     * not the older discovery alias. Provider-specific immutable photo
     * identity is the only supported source-only path without a known SHA.
     * Mutable generic URLs cannot establish a current edition by themselves. */
    private fun scopedOriginals(c:Context,registry:NexusRegistry,member:Member,category:String,upload:String):List<Original>{
        val origin=NexusOriginalStore.sourceKey(member.url)
        val found=registry.retainedResultIndex().use{helper->helper.readableDatabase.rawQuery(
            """SELECT l.id,l.sha256,o.byte_length,l.account_key,l.display_name FROM locations l
                JOIN originals o ON o.sha256=l.sha256 WHERE l.source_kind=? AND l.origin_key=?
                AND l.account_key IN (?,'device')""",arrayOf("downloader/"+category,origin,upload)).use{r->
                buildList{while(r.moveToNext())add(Original(r.getLong(0),r.getString(1),r.getLong(2),r.getString(3),r.getString(4)))}
            }}
        return found.filter{item->
            if(!hash.matches(item.sha)||item.bytes<=0||member.bytes?.let{it!=item.bytes}==true||
                member.sha256?.let{!it.equals(item.sha,true)}==true)return@filter false
            if(item.account==upload)return@filter true
            // Historical device-scope ingestion must carry an independently
            // verified full readback receipt for this exact upload account.
            // Its old path is not a constraint: E08 may have moved the file.
            val uri=NexusLibraryProvider.uriFor(c,item.sha).toString()
            val donor=NduCloudQueue(c).use{it.receiptForPublication(uri,upload,category,item.name)}
            donor?.fullReadbackVerified==true&&donor.size==item.bytes&&donor.readbackSha256==item.sha
        }
    }

    private fun verified(c:Context,registry:NexusRegistry,account:String,sha:String,bytes:Long):List<Receipt>{
        if(!hash.matches(sha)||bytes<=0)return emptyList()
        return registry.retainedResultIndex().use{helper->helper.readableDatabase.rawQuery(
            """SELECT r.account,r.path,r.fs_id,r.bytes,r.sha256,r.remote_md5 FROM remote_locations r
                JOIN remote_content_proofs p ON p.account=r.account AND p.fs_id=r.fs_id
                    AND p.sha256=r.sha256 AND p.bytes=r.bytes AND p.md5=r.remote_md5
                WHERE r.account=? AND r.sha256=? AND r.bytes=? AND p.verified_at>0 ORDER BY p.verified_at DESC""",
            arrayOf(account,sha,bytes.toString())).use{r->
                buildList{while(r.moveToNext()){
                    val checksum=r.getString(5)
                    if(r.getLong(2)>0&&r.getString(1).startsWith("/")&&md5.matches(checksum))
                        add(Receipt(r.getString(0),r.getString(1),r.getLong(2),r.getLong(3),r.getString(4),checksum))
                }}
            }}
    }

    /** Returns local verified evidence for a DIRECT original only. A ZIP
     * assembly, HLS reconstruction, ugoira or edited derivative must retain
     * its own separately verified output membership. */
    fun candidates(context:Context,member:Member):List<Receipt>{
        val c=context.applicationContext
        val upload=NduSettings.currentAccountScope(c).takeIf{it.isNotBlank()}?:return emptyList()
        val account=NduSettings.browserForReceipt(c,upload)?:return emptyList()
        val registry=NexusRegistry(c)
        val expected=member.sha256?.lowercase()?.takeIf(hash::matches)
        val bytes=member.bytes
        val candidates=when{
            expected!=null&&bytes!=null&&bytes>0L->verified(c,registry,account,expected,bytes)
            else->{
                val category=exactArtworkCategory(member)?:return emptyList()
                val originals=scopedOriginals(c,registry,member,category,upload)
                val identities=originals.map{it.sha to it.bytes}.distinct()
                val (actual,size)=identities.singleOrNull()?:return emptyList()
                verified(c,registry,account,actual,size)
            }
        }
        // Never reinterpret a deliberate removal as an older retained copy.
        if(NduSettings.currentAccountScope(c)!=upload||NduSettings.browserForReceipt(c,upload)!=account)return emptyList()
        return NexusDownloadV11Store(c).use{store->
            candidates.filterNot{store.isRemovedOriginal(it.sha256,it.bytes)}
        }
    }
}
