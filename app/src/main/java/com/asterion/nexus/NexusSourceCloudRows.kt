package com.asterion.nexus

import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import org.json.JSONArray
import java.util.Locale

/** Source management must preserve the same file revision on tap, Details,
 * in the thumbnail request and in a later offline download. An invalid
 * sibling is not grounds to hide the rest of the folder or guess identity. */
internal object NexusSourceCloudRows {
    data class Result(val rows:List<NexusUnifiedEntry>,val rejected:Int)

    fun decode(scope:String,label:String,parent:String,page:Int,raw:JSONArray):Result{
        check(raw.length()<=FgTeraboxClient.pageSize())
        val ids=HashSet<Long>()
        val names=HashSet<String>()
        val duplicateIds=HashSet<Long>()
        val duplicatePaths=HashSet<String>()
        val rows=ArrayList<NexusUnifiedEntry>(raw.length())
        for(index in 0 until raw.length()){
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Listing stopped")
            val source=raw.optJSONObject(index)?:continue
            val path=source.opt("path") as? String
            if(path!=null&&!names.add(path))duplicatePaths+=path
            val id=runCatching{NexusOrganizationListing.objectId(source)}.getOrNull()
            if(id!=null&&!ids.add(id))duplicateIds+=id
            if(path==null||id==null||source.opt("server_filename") !is String)continue
            val item=runCatching{
                val child=NexusOrganizationListing.child(parent,source)
                val version=if(child.folder)null else {
                    val md5=if(source.isNull("md5"))null else
                        (source.get("md5") as String).lowercase(Locale.ROOT).takeIf{it.isNotEmpty()}
                    val size=source.optString("size").toLong()
                    val time=FgCloudRevision.fromProviderSeconds(source.optString("server_mtime").toLong())
                    FgCloudRevision.Selection(child.path,child.id,size,time,md5).also{it.requireDetails(source)}
                }
                NexusUnifiedEntry(child.name,if(version==null)"Folder" else "${version.size/1024} KiB",label,
                    uri=version?.let{FgTeraboxDocumentsProvider.uriForAccountSelection(scope,it)},
                    mime=FgTeraboxClient.mime(child.name),path=child.path,size=version?.size?:-1L,folder=child.folder,
                    account=scope,modified=version?.modified?:0L,objectId=child.id.toString(),listingPage=page)
            }.getOrNull()
            if(item!=null)rows+=item
        }
        // A path is also a Compose row key. Reject ALL occurrences of an
        // ambiguous object, including a well-formed half of a malformed pair.
        val accepted=rows.filter{it.path.orEmpty() !in duplicatePaths&&it.objectId.toLong() !in duplicateIds}
        return Result(accepted,raw.length()-accepted.size)
    }
}
