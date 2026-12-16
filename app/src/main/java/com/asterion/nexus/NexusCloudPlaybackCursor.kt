package com.asterion.nexus

import android.content.Context
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest

/** Immutable continuation of the exact browsed account, directory and filter.
 * Retained catalogue keysets and provider page numbers are never interchanged. */
data class NexusCloudPlaybackCursor(
    val scope:String,val folder:String,val query:String,val kind:String,
    val page:Int,val generation:Int,val after:String,val boundary:String,
    val directoryOrder:String="",val filterName:String="",val minimum:Long?=null,val maximum:Long?=null,
    val checksumBoundary:Boolean=true,val folderId:Long?=null,val foldedQuery:Boolean=true
){
    private val filter=NexusFolderMetadataFilter(filterName,minimum,maximum)
    private val matcher=com.openlocal.office.core.FgFilenameSearch.Prepared(query)
    init{
        require(scope.isNotBlank()&&folder.startsWith("/")&&folder.length<=4096&&
            folder.none{it=='\\'||it.isISOControl()}&&folder.split('/').none{it=="."||it==".."})
        require(kind=="video"||kind=="audio")
        require(folderId==null||folderId>0&&folder!="/")
        require(page in 2..100000&&generation>=0)
        if(generation>0){
            require(boundary.isEmpty())
            if(directoryOrder.isEmpty())require(NexusFolderPolicy.directChild(folder,after))
            else{
                require(directoryOrder in NexusFolderViewPolicy.orders&&after.length<=16384)
                require(NexusFolderPolicy.directChild(folder,JSONObject(after).getString("path")))
            }
        }
        else require(directoryOrder.isEmpty()&&after.isEmpty()&&boundary.matches(Regex("[a-f0-9]{64}")))
    }
    data class Page(val items:List<NexusFileOpen.PlaybackItem>,val next:NexusCloudPlaybackCursor?)
    fun encode():String=JSONObject().put("scope",scope).put("folder",folder).put("query",query)
        .put("kind",kind).put("page",page).put("generation",generation).put("after",after)
        .put("boundary",boundary).put("directoryOrder",directoryOrder).put("filterName",filterName)
        .put("minimum",minimum?:JSONObject.NULL).put("maximum",maximum?:JSONObject.NULL)
        .put("checksumBoundary",checksumBoundary).put("folderId",folderId?.toString())
        .put("foldedQuery",foldedQuery).toString()
    private fun nextPage(more:Boolean,after:String,boundary:String):NexusCloudPlaybackCursor?{
        if(!more)return null
        if(page==100000)throw IOException("Folder enumeration exceeded the provider page range")
        return copy(page=page+1,after=after,boundary=boundary,checksumBoundary=true)
    }
    fun read(context:Context):Page{
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Folder continuation cancelled")
        val client=FgTeraboxClient.forScope(context,scope)
        client.requireScope(scope)
        val result=if(generation>0){
            FgTeraboxSearchIndex(context,client,scope,null).use{index->
                folderId?.let{index.requireCompatibleFolder(folder,it)}
                val retained=(if(directoryOrder.isEmpty())index.retainedDirectoryPage(folder,after,FgTeraboxClient.pageSize(),generation)
                    else index.retainedDirectoryView(folder,after,FgTeraboxClient.pageSize(),generation,directoryOrder,filterName,minimum,maximum))
                    ?:throw IOException("Retained directory no longer available")
                val rows=retained.rows.mapNotNull{row->
                    require(row.scope==scope&&NexusFolderPolicy.directChild(folder,row.path)){"Directory source changed"}
                    if(row.kind=="folder"||row.size<0)null
                    else matching(row.path,row.name,row.size,row.modified,row.objectId,row.checksum)
                }
                val next=retained.nextAfter
                if(next!=null&&(if(directoryOrder.isEmpty())next<=after else next==after))throw IOException("Retained folder cursor did not advance")
                Page(rows,nextPage(next!=null,next.orEmpty(),""))
            }
        }else{
            // An unversioned provider offset is not a retained catalogue
            // generation. Check the actual previous boundary even when a
            // stale page exists on disk, then read the current continuation.
            val previous=client.refreshDirectoryPage(folder,page-1)
            // Older queues did not include available checksums. Compare
            // their stored shape once; the next boundary uses all evidence.
            if(providerFingerprint(folder,previous,checksumBoundary)!=boundary)
                throw IOException("Folder contents changed; reopen the folder to continue in the new order")
            val rows=client.refreshDirectoryPage(folder,page)
            if(folderId!=null&&client.directoryIdentity(scope,folder)!=folderId)
                throw IOException("The selected playback folder changed. Reopen it from its parent.")
            val fingerprint=providerFingerprint(folder,rows)
            val items=buildList{
                for(i in 0 until rows.length()){
                    val row=rows.getJSONObject(i)
                    val type=FgCloudRevision.number(row,"isdir",-1L)
                    if(type==1L)continue
                    if(type!=0L)throw IOException("Folder entry type unavailable")
                    val path=row.getString("path")
                    val size=FgCloudRevision.number(row,"size",-1L)
                    if(size<0)continue
                    matching(path,row.optString("server_filename",path.substringAfterLast('/')),
                        size,FgCloudRevision.fromProviderSeconds(FgCloudRevision.number(row,"server_mtime",0L)),
                        row.optString("fs_id"),FgCloudRevision.checksum(row.opt("md5") as? String))?.let(::add)
                }
            }
            if(rows.length()>0&&(fingerprint==boundary||!checksumBoundary&&providerFingerprint(folder,rows,false)==boundary))
                throw IOException("Provider returned the same directory page")
            Page(items,nextPage(rows.length()>=FgTeraboxClient.pageSize(),"",fingerprint))
        }
        client.requireScope(scope)
        return result
    }
    private fun matching(path:String,name:String,size:Long,modified:Long,objectId:String,checksum:String?):NexusFileOpen.PlaybackItem?{
        if(!FgTeraboxClient.mime(name).startsWith("$kind/")||!matchesName(name)||
            !filter.accepts(name,size,false))return null
        return playbackItem(scope,path,name,size,modified,objectId,checksum)
    }
    // Preserve the exact predicate originally used for an older queue.
    internal fun matchesName(name:String)=if(foldedQuery)matcher.rank(name)>=0 else name.contains(query,ignoreCase=true)
    companion object{
        @JvmStatic fun pathKey(uri:android.net.Uri):String{
            if(uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY)return uri.toString()
            val file=FgTeraboxDocumentsProvider.scopedFile(uri)
            return file.scope+"\n"+file.path
        }
        @JvmStatic fun decode(encoded:String):NexusCloudPlaybackCursor{
            val row=JSONObject(encoded)
            return NexusCloudPlaybackCursor(row.getString("scope"),row.getString("folder"),row.getString("query"),
                row.getString("kind"),row.getInt("page"),row.getInt("generation"),row.getString("after"),row.getString("boundary"),
                row.optString("directoryOrder"),row.optString("filterName"),
                if(row.has("minimum")&&!row.isNull("minimum"))row.getLong("minimum")else null,
                if(row.has("maximum")&&!row.isNull("maximum"))row.getLong("maximum")else null,
                row.optBoolean("checksumBoundary",false),
                if(row.has("folderId"))FgCloudRevision.number(row,"folderId",-1L) else null,
                row.optBoolean("foldedQuery",false))
        }
        @JvmStatic @JvmOverloads fun playbackItem(scope:String,path:String,name:String,size:Long,modified:Long,
            objectId:String,checksum:String?=null):NexusFileOpen.PlaybackItem{
            val uri=FgTeraboxDocumentsProvider.uriForAccountVersion(scope,path,size,objectId,modified,checksum)
            return NexusFileOpen.PlaybackItem(uri,FgTeraboxClient.mime(name),name,
                objectId.takeIf{it.isNotBlank()}?.let{"$scope:$it:$size:$modified"}?:uri.toString())
        }
        @JvmStatic @JvmOverloads fun providerFingerprint(folder:String,rows:JSONArray,includeChecksum:Boolean=true):String{
            val stable=JSONArray()
            val paths=hashSetOf<String>()
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i)
                val path=row.getString("path")
                if(!NexusFolderPolicy.directChild(folder,path)||!paths.add(path))
                    throw IOException("Provider directory page is inconsistent")
                val facts=JSONArray().put(path).put(row.optString("server_filename"))
                    .put(FgCloudRevision.number(row,"size",-1L)).put(FgCloudRevision.number(row,"server_mtime",0L))
                    .put(row.optString("fs_id")).put(row.optInt("isdir"))
                if(includeChecksum)FgCloudRevision.checksum(row.opt("md5") as? String)?.let{facts.put(it)}
                stable.put(facts)
            }
            return MessageDigest.getInstance("SHA-256").digest(stable.toString().toByteArray(Charsets.UTF_8))
                .joinToString(""){"%02x".format(it.toInt() and 255)}
        }
    }
}
