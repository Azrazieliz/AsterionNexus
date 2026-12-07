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
    val page:Int,val generation:Int,val after:String,val boundary:String
){
    init{
        require(scope.isNotBlank()&&folder.startsWith("/")&&folder.length<=4096&&
            folder.none{it=='\\'||it.isISOControl()}&&folder.split('/').none{it=="."||it==".."})
        require(kind=="video"||kind=="audio")
        require(page in 2..100000&&generation>=0)
        if(generation>0)require(NexusFolderPolicy.directChild(folder,after)&&boundary.isEmpty())
        else require(after.isEmpty()&&boundary.matches(Regex("[a-f0-9]{64}")))
    }
    data class Page(val items:List<NexusFileOpen.PlaybackItem>,val next:NexusCloudPlaybackCursor?)
    fun encode():String=JSONObject().put("scope",scope).put("folder",folder).put("query",query)
        .put("kind",kind).put("page",page).put("generation",generation).put("after",after)
        .put("boundary",boundary).toString()
    private fun nextPage(more:Boolean,after:String,boundary:String):NexusCloudPlaybackCursor?{
        if(!more)return null
        if(page==100000)throw IOException("Folder enumeration exceeded the provider page range")
        return copy(page=page+1,after=after,boundary=boundary)
    }
    fun read(context:Context):Page{
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Folder continuation cancelled")
        val client=FgTeraboxClient.forScope(context,scope)
        client.requireScope(scope)
        val result=if(generation>0){
            FgTeraboxSearchIndex(context,client,scope,null).use{index->
                val retained=index.retainedDirectoryPage(folder,after,FgTeraboxClient.pageSize(),generation)
                    ?:throw IOException("Retained directory no longer available")
                val rows=retained.rows.mapNotNull{row->
                    require(row.scope==scope&&NexusFolderPolicy.directChild(folder,row.path)){"Directory source changed"}
                    if(row.kind=="folder"||row.size<0)null
                    else matching(row.path,row.name,row.size,row.modified,row.objectId)
                }
                val next=retained.nextAfter
                if(next!=null&&next<=after)throw IOException("Retained folder cursor did not advance")
                Page(rows,nextPage(next!=null,next.orEmpty(),""))
            }
        }else{
            // A cached boundary is sufficient for a fully retained continuation.
            // Crossing from retained offsets to fresh provider offsets requires
            // rechecking the real boundary against the selected browsing window.
            val cachedPrevious=client.cachedDirectoryPage(folder,page-1,true)
            var raw=client.cachedDirectoryPage(folder,page,true)
            if(cachedPrevious==null||providerFingerprint(folder,cachedPrevious)!=boundary||raw==null){
                val previous=client.refreshDirectoryPage(folder,page-1)
                if(providerFingerprint(folder,previous)!=boundary)
                    throw IOException("Folder contents changed; reopen the folder to continue in the new order")
                raw=client.refreshDirectoryPage(folder,page)
            }
            val rows=checkNotNull(raw)
            val fingerprint=providerFingerprint(folder,rows)
            val items=buildList{
                for(i in 0 until rows.length()){
                    val row=rows.getJSONObject(i)
                    if(row.optInt("isdir")==1)continue
                    val path=row.getString("path")
                    val size=row.optLong("size",-1L)
                    if(size<0)continue
                    matching(path,row.optString("server_filename",path.substringAfterLast('/')),
                        size,FgCloudRevision.fromProviderSeconds(row.optLong("server_mtime")),row.optString("fs_id"))?.let(::add)
                }
            }
            if(fingerprint==boundary&&rows.length()>0)throw IOException("Provider returned the same directory page")
            Page(items,nextPage(rows.length()>=FgTeraboxClient.pageSize(),"",fingerprint))
        }
        client.requireScope(scope)
        return result
    }
    private fun matching(path:String,name:String,size:Long,modified:Long,objectId:String):NexusFileOpen.PlaybackItem?{
        if(!FgTeraboxClient.mime(name).startsWith("$kind/")||!name.contains(query,ignoreCase=true))return null
        return playbackItem(scope,path,name,size,modified,objectId)
    }
    companion object{
        @JvmStatic fun pathKey(uri:android.net.Uri):String{
            if(uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY)return uri.toString()
            val file=FgTeraboxDocumentsProvider.scopedFile(uri)
            return file.scope+"\n"+file.path
        }
        @JvmStatic fun decode(encoded:String):NexusCloudPlaybackCursor{
            val row=JSONObject(encoded)
            return NexusCloudPlaybackCursor(row.getString("scope"),row.getString("folder"),row.getString("query"),
                row.getString("kind"),row.getInt("page"),row.getInt("generation"),row.getString("after"),row.getString("boundary"))
        }
        @JvmStatic fun playbackItem(scope:String,path:String,name:String,size:Long,modified:Long,objectId:String):NexusFileOpen.PlaybackItem{
            val uri=FgTeraboxDocumentsProvider.uriForAccount(scope,path,size)
            return NexusFileOpen.PlaybackItem(uri,FgTeraboxClient.mime(name),name,
                objectId.takeIf{it.isNotBlank()}?.let{"$scope:$it:$size:$modified"}?:uri.toString())
        }
        @JvmStatic fun providerFingerprint(folder:String,rows:JSONArray):String{
            val stable=JSONArray()
            val paths=hashSetOf<String>()
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i)
                val path=row.getString("path")
                if(!NexusFolderPolicy.directChild(folder,path)||!paths.add(path))
                    throw IOException("Provider directory page is inconsistent")
                stable.put(JSONArray().put(path).put(row.optString("server_filename"))
                    .put(row.optLong("size",-1L)).put(row.optLong("server_mtime"))
                    .put(row.optString("fs_id")).put(row.optInt("isdir")))
            }
            return MessageDigest.getInstance("SHA-256").digest(stable.toString().toByteArray(Charsets.UTF_8))
                .joinToString(""){"%02x".format(it.toInt() and 255)}
        }
    }
}
