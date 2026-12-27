package com.ailm.android.runtime

import android.content.Context
import android.net.Uri
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgPermanentStorage
import java.io.InputStream
import java.io.IOException
import org.json.JSONObject

/** Core uses the exact same scoped reader and checked file operations as
 * Library. Old open:// paths carry no scope, so require a matching provider
 * user_id from the former integration before interpreting one. */
internal class TeraBoxClient(private val app:Context){
    private fun owner()=FgPermanentStorage.checked(app)?:throw IOException("Library unavailable")
    private fun cloud()=FgTeraboxClient.forScope(app,owner().browser)
    fun connectionStatus()=mapOf("connected" to (FgPermanentStorage.checked(app)?.expired==false))
    fun uri(path:String)=TeraBoxUris.fromPath(path,owner().browser)
    fun path(uri:String):String?{
        val parsed=Uri.parse(uri)
        if(parsed.authority!="open")return null
        val scope=parsed.getQueryParameter("scope")
        if(scope==null){
            val old=app.getSharedPreferences("asterion_terabox_secure",0).getString("user_id",null)
            if(old==null||!cloud().matchesHistoricalUser(old))throw IOException("Unverified historical Library path")
        }else if(scope!=owner().browser)throw IOException("Library scope changed")
        return TeraBoxUris.path(uri)?.takeIf{it.startsWith("/")&&it.split('/').none{part->part=="."||part==".."}}
    }
    fun list(path:String):List<TeraBoxRemoteNode>{
        val client=cloud()
        val seen=hashSetOf<String>()
        val rows=mutableListOf<TeraBoxRemoteNode>()
        var page=1
        while(true){
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
            val reply=client.listPage(path,page++)
            for(i in 0 until reply.length()){
                val item=reply.getJSONObject(i)
                val child=item.getString("path")
                if(child.substringBeforeLast('/').ifEmpty{"/"}!=path||child==path||!seen.add(child))
                    throw IOException("Folder changed during listing")
                rows+=TeraBoxRemoteNode(child,child.substringAfterLast('/'),item.getInt("isdir")==1,
                    item.optLong("size"),FgCloudRevision.fromProviderSeconds(item.optLong("server_mtime")),item.getString("fs_id"))
            }
            if(reply.length()<FgTeraboxClient.pageSize())return rows
        }
    }
    private fun selection(path:String,row:JSONObject)=FgCloudRevision.Selection(path,row.getLong("fs_id"),
        row.getLong("size"),FgCloudRevision.fromProviderSeconds(row.getLong("server_mtime")),
        FgCloudRevision.checksum(row.optString("md5")).takeIf{!it.isNullOrEmpty()}).also{it.requireDetails(row)}
    fun openDownloadStream(path:String):InputStream{
        val client=cloud()
        val exact=selection(path,client.selectedFileDetails(path))
        return client.openRangeStream(path,0,exact.size,exact)
    }
    private fun transfer(path:String,destination:String,name:String,copy:Boolean):Map<String,Any>{
        val client=cloud()
        val scope=client.metadataScope()
        val row=client.fileDetails(path)
        val folder=row.getInt("isdir")==1
        val exact=if(folder)null else selection(path,row)
        client.transferSelectedCloud(scope,path,row.getLong("fs_id"),folder,exact?.size?:0L,exact?.modified?:0L,
            exact?.md5,destination,client.directoryIdentity(scope,destination),name,copy)
        return mapOf("ok" to true)
    }
    fun rename(path:String,name:String)=transfer(path,path.substringBeforeLast('/').ifEmpty{"/"},name,false)
    fun move(path:String,destination:String,name:String)=transfer(path,destination,name,false)
    fun copy(path:String,destination:String,name:String)=transfer(path,destination,name,true)
    fun delete(path:String):Map<String,Any>{
        val client=cloud()
        val exact=selection(path,client.selectedFileDetails(path))
        client.deleteSelectedCloud(client.metadataScope(),exact,exact.md5)
        return mapOf("ok" to true)
    }
    fun create(parent:String,name:String):String{
        val client=cloud()
        val scope=client.metadataScope()
        client.createDirectorySelected(scope,parent,client.directoryIdentity(scope,parent),name)
        return uri(parent.trimEnd('/')+"/"+name)
    }
}

internal data class TeraBoxRemoteNode(
    val path: String,
    val name: String,
    val directory: Boolean,
    val size: Long,
    val modifiedAtMs: Long,
    val fsId: String,
)

internal object TeraBoxUris {
    fun fromPath(path: String,scope:String): String {
        val normalized = if (path.startsWith('/')) path else "/$path"
        return Uri.Builder()
            .scheme("terabox")
            .authority("open")
            .appendQueryParameter("scope",scope)
            .appendQueryParameter("path", normalized)
            .build()
            .toString()
    }

    fun path(uri: String): String? {
        val parsed = Uri.parse(uri)
        if (!parsed.scheme.equals("terabox", ignoreCase = true)) return null
        return parsed.getQueryParameter("path")?.takeIf(String::isNotBlank)
    }

    fun isTeraBox(uri: String): Boolean =
        Uri.parse(uri).scheme.equals("terabox", ignoreCase = true)
}

internal class TeraBoxStorageProvider(
    private val client: TeraBoxClient,
) : StorageProvider {
    override fun walkTree(rootUri: String): Sequence<StorageNode> = sequence {
        val rootPath = client.path(rootUri) ?: return@sequence
        val stack = ArrayDeque<Pair<String, String?>>()
        stack.add(rootPath to null)
        while (stack.isNotEmpty()) {
            val (path, parentUri) = stack.removeLast()
            val name = path.trimEnd('/').substringAfterLast('/').ifBlank { "TeraBox" }
            yield(
                StorageNode(
                    uri = client.uri(path),
                    name = name,
                    isDirectory = true,
                    sizeBytes = null,
                    lastModifiedMs = null,
                    parentUri = parentUri,
                ),
            )
            val children = client.list(path)
            for (child in children.asReversed()) {
                val childUri = client.uri(child.path)
                if (child.directory) {
                    stack.add(child.path to client.uri(path))
                } else {
                    yield(
                        StorageNode(
                            uri = childUri,
                            name = child.name,
                            isDirectory = false,
                            sizeBytes = child.size,
                            lastModifiedMs = child.modifiedAtMs,
                            parentUri = client.uri(path),
                        ),
                    )
                }
            }
        }
    }

    override fun listChildren(folderUri: String): List<StorageNode> {
        val path = client.path(folderUri) ?: return emptyList()
        return client.list(path).map { child ->
            StorageNode(
                uri = client.uri(child.path),
                name = child.name,
                isDirectory = child.directory,
                sizeBytes = if (child.directory) null else child.size,
                lastModifiedMs = child.modifiedAtMs,
                parentUri = folderUri,
            )
        }
    }

    override fun openInputStream(uri: String): InputStream? =
        client.path(uri)?.let(client::openDownloadStream)

    override fun exists(uri: String): Boolean {
        val path = client.path(uri) ?: return false
        if (path == "/") return client.connectionStatus()["connected"] == true
        val parent = path.substringBeforeLast('/', "").ifBlank { "/" }
        return client.list(parent).any { it.path == path }
    }

    override fun rename(uri: String, newName: String, parentUri: String): StorageWriteResult {
        val path = client.path(uri) ?: return StorageWriteResult(false, message = "invalid TeraBox URI")
        val result = client.rename(path, newName)
        val newPath = path.substringBeforeLast('/', "").ifBlank { "" } + "/" + newName
        return StorageWriteResult(
            ok = result["ok"] == true,
            uri = if (result["ok"] == true) client.uri(newPath) else null,
            message = result["message"]?.toString().orEmpty(),
            changed = result["ok"] == true,
        )
    }

    override fun createFolder(parentUri: String, folderName: String): StorageWriteResult {
        val parent=client.path(parentUri)?:return StorageWriteResult(false,message="Invalid folder")
        return StorageWriteResult(ok=true,uri=client.create(parent,folderName),message="",changed=true)
    }

    override fun delete(uri: String): StorageWriteResult {
        val path = client.path(uri) ?: return StorageWriteResult(false, message = "invalid TeraBox URI")
        val result = client.delete(path)
        return StorageWriteResult(
            ok = result["ok"] == true,
            message = result["message"]?.toString().orEmpty(),
            changed = result["ok"] == true,
        )
    }

    override fun copy(sourceUri: String, targetFolderUri: String, preferredName: String?): StorageWriteResult {
        val source = client.path(sourceUri) ?: return StorageWriteResult(false, message = "invalid source TeraBox URI")
        val destination = client.path(targetFolderUri) ?: return StorageWriteResult(false, message = "invalid destination TeraBox URI")
        val name = preferredName?.trim()?.takeIf { it.isNotBlank() } ?: source.substringAfterLast('/')
        val result = client.copy(source, destination, name)
        return StorageWriteResult(
            ok = result["ok"] == true,
            uri = if (result["ok"] == true) client.uri(destination.trimEnd('/') + "/" + name) else null,
            message = result["message"]?.toString().orEmpty(),
            changed = result["ok"] == true,
        )
    }

    override fun move(sourceUri: String, targetFolderUri: String, preferredName: String?): StorageWriteResult {
        val source = client.path(sourceUri) ?: return StorageWriteResult(false, message = "invalid source TeraBox URI")
        val destination = client.path(targetFolderUri) ?: return StorageWriteResult(false, message = "invalid destination TeraBox URI")
        val name = preferredName?.trim()?.takeIf { it.isNotBlank() } ?: source.substringAfterLast('/')
        val result = client.move(source, destination, name)
        return StorageWriteResult(
            ok = result["ok"] == true,
            uri = if (result["ok"] == true) client.uri(destination.trimEnd('/') + "/" + name) else null,
            message = result["message"]?.toString().orEmpty(),
            changed = result["ok"] == true,
        )
    }
}

internal class RoutingStorageProvider(
    private val saf: StorageProvider,
    private val teraBox: StorageProvider,
) : StorageProvider {
    private fun provider(uri: String): StorageProvider =
        if (TeraBoxUris.isTeraBox(uri)) teraBox else saf

    override fun walkTree(rootUri: String): Sequence<StorageNode> = provider(rootUri).walkTree(rootUri)
    override fun listChildren(folderUri: String): List<StorageNode> = provider(folderUri).listChildren(folderUri)
    override fun findDirectory(folderUri: String, name: String): StorageNode? =
        provider(folderUri).findDirectory(folderUri, name)
    override fun openInputStream(uri: String): InputStream? = provider(uri).openInputStream(uri)
    override fun exists(uri: String): Boolean = provider(uri).exists(uri)
    override fun rename(uri: String, newName: String, parentUri: String): StorageWriteResult =
        provider(uri).rename(uri, newName, parentUri)
    override fun createFolder(parentUri: String, folderName: String): StorageWriteResult =
        provider(parentUri).createFolder(parentUri, folderName)
    override fun delete(uri: String): StorageWriteResult = provider(uri).delete(uri)

    override fun copy(sourceUri: String, targetFolderUri: String, preferredName: String?): StorageWriteResult {
        val sourceProvider = provider(sourceUri)
        val targetProvider = provider(targetFolderUri)
        if (sourceProvider === targetProvider) return sourceProvider.copy(sourceUri, targetFolderUri, preferredName)
        return StorageWriteResult(false, message = "Cross-provider copy is not enabled yet.")
    }

    override fun move(sourceUri: String, targetFolderUri: String, preferredName: String?): StorageWriteResult {
        val sourceProvider = provider(sourceUri)
        val targetProvider = provider(targetFolderUri)
        if (sourceProvider === targetProvider) return sourceProvider.move(sourceUri, targetFolderUri, preferredName)
        return StorageWriteResult(false, message = "Cross-provider move is not enabled yet.")
    }
}
