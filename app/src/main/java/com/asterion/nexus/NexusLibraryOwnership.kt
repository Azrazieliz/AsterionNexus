package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.os.CancellationSignal
import com.azrael.pixivdumpsync.SearchRanking
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex
import java.net.URI
import java.util.Locale

/** Shared Library-to-acquisition reconciliation for any original type.
 * Provider identities and verified acquired bytes are authoritative; legacy
 * exact filenames remain distinguishable from original-byte proof. No scan,
 * thumbnail regeneration, cloud file read or download is started here. */
internal object NexusLibraryOwnership {
    enum class State { OWNED, NAME_MATCH, MISSING, UNKNOWN, UNIDENTIFIED }
    data class Request(val area:String,val address:String,val name:String,val title:String)
    private fun keys(address:String):List<String>{
        if(!SearchRanking.validUrl(address))return emptyList()
        return listOf(address.trim(),SearchRanking.discoveryKey(address))
            .distinct().map(NexusOriginalStore::sourceKey)
    }
    private fun leaf(raw:String):String?{
        val name=raw.trim()
        if(name.isBlank()||name.length>200||name.any{it=='/'||it=='\\'||it.isISOControl()}||
            !name.substringAfterLast('.', "").matches(Regex("[A-Za-z0-9]{1,16}"))||
            '.' !in name)return null
        // Do not infer identity from frequently reused attachment names.
        if(name.substringBeforeLast('.').matches(Regex("(?i)(?:image|img|photo|page|file|download|original|model|archive|video|audio|cover|preview)[ _-]*[0-9]*")))return null
        return name
    }
    private fun names(r:Request)=listOfNotNull(leaf(r.name),
        runCatching{URI(r.address).path?.substringAfterLast('/')?.let(::leaf)}.getOrNull(),
        leaf(r.title)).distinct()
    /** The source key is opaque. Never retain signed URLs, tokens or headers
     * in the Library. Bind only the exact registered acquisition location. */
    fun record(c:Context,address:String,item:NexusRegistry.Item){
        val sourceKeys=keys(address)
        if(sourceKeys.isEmpty())return
        val registry=NexusRegistry(c)
        check(registry.findLocation(item.locationId,item.sha256)?.length==item.length)
        registry.retainedResultIndex().use{helper->
            val db=helper.writableDatabase
            db.beginTransactionNonExclusive()
            try{
                for(key in sourceKeys)db.insertWithOnConflict("acquisition_sources",null,ContentValues().apply{
                    put("source_key",key);put("location_id",item.locationId);put("sha256",item.sha256)
                },android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE)
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    private data class Location(val id:Long,val sha:String)
    fun states(c:Context,requests:List<Request>,signal:CancellationSignal?=null):Map<Request,State>{
        val distinct=requests.distinct()
        if(distinct.isEmpty())return emptyMap()
        fun current(){
            signal?.throwIfCanceled()
            if(Thread.currentThread().isInterrupted)throw InterruptedException("Library lookup stopped")
        }
        val registry=NexusRegistry(c)
        val candidates=hashMapOf<Request,List<NexusRegistry.Item>>()
        val known=hashSetOf<Request>()
        val nameMatches=hashSetOf<Request>()
        val expectedNames=distinct.associateWith(::names)
        registry.retainedResultIndex().use{helper->
            val db=helper.readableDatabase
            for(request in distinct){
                current()
                val addresses=keys(request.address)
                if(addresses.isEmpty())continue
                val refs=linkedSetOf<Location>()
                for(key in addresses){
                    db.rawQuery("""SELECT l.id,l.sha256 FROM acquisition_sources s JOIN locations l
                        ON l.id=s.location_id AND l.sha256=s.sha256 WHERE s.source_key=?
                        UNION SELECT id,sha256 FROM locations WHERE origin_key=? AND source_kind LIKE 'downloader/%'""",
                        arrayOf(key,key)).use{r->while(r.moveToNext())refs.add(Location(r.getLong(0),r.getString(1)))}
                }
                val items=refs.mapNotNull{registry.findLocation(it.id,it.sha)}
                if(items.any{registry.localPresent(it)&&runCatching{registry.original(it).length()==it.length}.getOrDefault(false)})
                    known.add(request)
                else if(items.isNotEmpty())candidates[request]=items
            }
        }
        val books=distinct.map{NexusBookOwnership.Request(it.area,it.name,it.title)}
        val ownedBooks=NexusBookOwnership.ownedBatch(c,books,signal)
        known.addAll(distinct.filter{NexusBookOwnership.Request(it.area,it.name,it.title) in ownedBooks})
        val accounts=runCatching{FgTeraboxClient.accounts(c)}.getOrDefault(emptyList())
        var complete=accounts.isNotEmpty()
        for(account in accounts){
            current()
            try{
                FgTeraboxSearchIndex(c,FgTeraboxClient.forScope(c,account.scope),account.scope,null).use{index->
                    val frontier=index.previewFrontier()
                    val matches=index.retainedExactNames(expectedNames.values.flatten().distinct())
                        .groupBy{it.name.lowercase(Locale.ROOT)}
                    val positives=hashSetOf<Request>()
                    val named=hashSetOf<Request>()
                    val upload=com.azrael.pixivdumpsync.NduSettings.uploadAccount(c,account.scope)
                    com.azrael.pixivdumpsync.TeraBoxRemoteQueue(c).use{imports->
                    for(request in distinct){
                        current()
                        if(request in known)continue
                        if(expectedNames.getValue(request).any{matches[it.lowercase(Locale.ROOT)].orEmpty().isNotEmpty()})
                            named.add(request)
                        val found=candidates[request].orEmpty().any{item->
                            registry.verifiedCloudLocations(item.sha256).any receipt@{proof->
                                if(proof.account!=account.scope)return@receipt false
                                val selected=index.previewExact(frontier.generation,proof.path)?.media?:return@receipt false
                                selected.objectId.toLongOrNull()==proof.fsId&&selected.size==proof.length&&
                                    selected.checksum.equals(proof.md5,true)
                            }
                        }
                        if(found||(upload!=null&&imports.retainedLibraryMatch(request.address,upload,
                                index,frontier.generation)))positives.add(request)
                    }
                    }
                    val after=index.previewFrontier()
                    val stable=after.generation==frontier.generation&&after.revision==frontier.revision
                    if(stable){known.addAll(positives);nameMatches.addAll(named)}
                    complete=complete&&stable&&frontier.complete&&after.complete
                }
            }catch(cancelled:InterruptedException){throw cancelled}
            catch(cancelled:android.os.OperationCanceledException){throw cancelled}
            catch(_:Exception){current();complete=false}
        }
        return distinct.associateWith{request->when{
            request in known->State.OWNED
            request in nameMatches->State.NAME_MATCH
            expectedNames.getValue(request).isEmpty()&&candidates[request].isNullOrEmpty()->State.UNIDENTIFIED
            !complete->State.UNKNOWN
            else->State.MISSING
        }}
    }
    fun state(c:Context,request:Request)=states(c,listOf(request)).getValue(request)
}
