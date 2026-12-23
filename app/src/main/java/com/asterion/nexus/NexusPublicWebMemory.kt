package com.asterion.nexus

import androidx.lifecycle.ViewModel
import com.azrael.pixivdumpsync.AsterionSearchHub
import com.azrael.pixivdumpsync.KeywordSources
import com.azrael.pixivdumpsync.PublicWebProblem

internal data class NexusPublicWebAction(
    val query:String,val generation:Int,val first:Long=1L,val retry:Boolean=false,
    val provider:String="bing"
){
    fun matches(draft:String,mode:Int,currentGeneration:Int)=
        mode==8&&generation==currentGeneration&&draft.trim()==query

    companion object{
        private val previewPart=Regex("""(?i)(?:^|[/_.-])(?:thumb(?:nail)?s?|previews?|posters?|samples?)(?:[/_.-]|$)""")
        private val transforms=setOf("w","h","width","height","resize","crop","thumbnail","thumb","fit")
        /** Explicit action on the organic link itself, never a search thumbnail
         * or signed/derived substitute. Existing acquisition owns byte checks,
         * account binding, destination, idempotency and publication. */
        fun linkedFile(row:NexusUnifiedEntry):NexusUnifiedEntry?{
            val url=row.web?:return null
            if(row.area!="WEB"||row.kind!="public_web"||KeywordSources.generalPublisherUrl(url)!=url||
                !AsterionSearchHub.stablePublicLink(url)||
                !com.azrael.pixivdumpsync.TeraBoxRemoteOriginals.verifiedPublicFileLink(url))return null
            val uri=java.net.URI(url)
            val name=runCatching{com.azrael.pixivdumpsync.TeraBoxRemoteOriginals.safeName(url)}.getOrNull()?:return null
            if(previewPart.containsMatchIn(uri.path)||uri.query.orEmpty().split('&',';').any{
                    it.substringBefore('=').lowercase(java.util.Locale.ROOT) in transforms})return null
            val (area,kind)=when(name.substringAfterLast('.',"").lowercase(java.util.Locale.ROOT)){
                "jpg","jpeg","png","webp","avif","gif"->"ARTWORK" to "image"
                "mp4","m4v","mov","mkv","webm"->"VIDEOS" to "video"
                else->return null
            }
            if(!com.azrael.pixivdumpsync.RegistrationMedia.mayUseModule(url,area))return null
            return NexusUnifiedEntry(row.title,row.detail,row.source,web=url,filename=name,
                area=area,kind=kind,sources=row.sources)
        }
    }

    fun after(page:KeywordSources.GeneralWebPage):NexusPublicWebAction? {
        val next=page.nextFirst
        return when{
            page.incomplete->copy(retry=true,provider=page.provider)
            next==null->null
            else->copy(first=next,retry=false,provider=page.provider)
        }
    }

    fun merge(previous:List<NexusUnifiedEntry>,page:KeywordSources.GeneralWebPage):List<NexusUnifiedEntry>{
        val incoming=page.hits.map{NexusUnifiedEntry(it.title,it.description,it.source,
            web=it.url,area="WEB",kind="public_web",sources=listOf(it.source))}
        return (previous+incoming).distinctBy{KeywordSources.publicPageKey(it.web.orEmpty())}
    }
}

/** One exact public search in the Activity's memory only. Neither result
 * URLs nor a pending request are placed in saved-instance state or on disk. */
internal class NexusPublicWebMemory:ViewModel(){
    data class Snapshot(val query:String,val rows:List<NexusUnifiedEntry>,val next:NexusPublicWebAction?,
                        val problem:PublicWebProblem?,val status:String,val responders:Int,val failed:Boolean)
    private var retained:Snapshot?=null

    fun save(snapshot:Snapshot){
        require(AsterionSearchHub.publicWebQuery(snapshot.query)&&
            (snapshot.next==null||snapshot.next.query==snapshot.query)&&
            snapshot.rows.all{it.area=="WEB"&&it.kind=="public_web"&&it.web!=null})
        retained=snapshot.copy(rows=snapshot.rows.toList())
    }

    fun restore(draft:String,mode:Int,generation:Int):Snapshot? = retained?.takeIf{
        mode==8&&it.query==draft.trim()
    }?.let{it.copy(next=it.next?.copy(generation=generation))}

    fun clear(){retained=null}
}
