package com.ailm.android.runtime

import android.net.Uri

object FolderUriUtils {
    /** Human-readable location, never an encoded document handle. Use the
     * selected file, not the catalogue's broader root, for nested folders. */
    fun artworkFolder(source:String,relative:String="",folder:String=""):String {
        val parsed=Uri.parse(source)
        if(parsed.authority=="com.asterion.nexus.terabox.documents"){
            val document=runCatching{android.provider.DocumentsContract.getDocumentId(parsed)}.getOrNull()
            return document?.let(::cloudParent)?:"TeraBox · folder unavailable"
        }
        if(parsed.authority=="com.asterion.nexus.library")return "Nexus Library"
        if(parsed.authority=="com.android.externalstorage.documents"){
            val id=runCatching{android.provider.DocumentsContract.getDocumentId(parsed)}.getOrNull()
            val path=id?.substringAfter(':',"")?.substringBeforeLast('/',"").orEmpty()
            return if(path.isNotBlank())"Device · /$path" else "Device storage"
        }
        if(relative.startsWith('/')&&relative.length>1)return relative.substringBeforeLast('/').ifBlank{"/"}
        val label=displayName(folder)
        return label.takeUnless{it.isBlank()||it.matches(Regex("[0-9a-fA-F-]{32,36}|[A-Za-z0-9_-]{20,}\\.-?[0-9]+"))}
            ?:"Folder unavailable"
    }

    internal fun cloudParent(id:String):String?=runCatching{
        val path=when{
            id.startsWith("tb:/")->id.removePrefix("tb:")
            id.startsWith("tb3:")||id.startsWith("tb2:")->{
                val data=id.substringAfterLast(':').substringBeforeLast('.')
                String(java.util.Base64.getUrlDecoder().decode(data),Charsets.UTF_8)
            }
            else->return@runCatching null
        }
        val folder=id.startsWith("tb3:")&&id.endsWith(".-1")
        if(folder&&path=="/")return@runCatching "TeraBox · /"
        if(!path.startsWith('/')||path.endsWith('/')||path.any{it.isISOControl()}||
            path.drop(1).split('/').any{it.isEmpty()||it=="."||it==".."})return@runCatching null
        "TeraBox · "+if(folder)path else path.substringBeforeLast('/').ifEmpty{"/"}
    }.getOrNull()

    /** Distinguish two device roots with the same final directory.
     * Do not present an encoded document handle as the folder name. */
    internal fun registeredName(uri:String):String {
        val parsed=Uri.parse(uri)
        if(parsed.authority=="com.android.externalstorage.documents"){
            val id=runCatching{android.provider.DocumentsContract.getDocumentId(parsed)}.getOrNull()
                ?:runCatching{android.provider.DocumentsContract.getTreeDocumentId(parsed)}.getOrNull()
            val path=id?.substringAfter(':',"")?.trim('/')?.takeIf{it.none(Char::isISOControl)}
            if(!path.isNullOrEmpty())return "Device · /$path"
            return "Device storage"
        }
        return displayName(uri).takeUnless{it.isBlank()||it.any(Char::isISOControl)||
            it.matches(Regex("[0-9a-fA-F-]{32,36}|[A-Za-z0-9_-]{20,}[.]-?[0-9]+"))}?:"Artwork folder"
    }

    fun displayName(uri: String): String {
        val normalized = uri.trim().trimEnd('/')
        if (normalized.isBlank()) {
            return ""
        }
        if(normalized.startsWith("content://com.asterion.nexus.terabox.documents/")){
            val id=runCatching{android.provider.DocumentsContract.getDocumentId(Uri.parse(normalized))}.getOrNull()
            return id?.let(::cloudParent)?:"TeraBox folder"
        }
        val decoded = Uri.decode(normalized)
        val segment = decoded.substringAfterLast('/').substringAfterLast(':').substringBefore('?').substringBefore('#').trim()
        return segment.ifBlank { "" }
    }
}