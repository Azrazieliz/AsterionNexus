package com.asterion.nexus

import android.content.Context
import com.azrael.pixivdumpsync.AsterionPeerTrust
import com.azrael.pixivdumpsync.SearchRanking
import com.openlocal.office.core.FgPermanentStorage
import org.json.JSONObject
import java.net.URI

/** A Control browser request owns one exact native objective/work, never
 * a new provider subscription, global explicit selection or removal marker. */
internal object NexusControlDownloadAuthority {
    const val ACTION="control-exact"
    const val PACKAGE="com.asterion.control"
    private val requestPattern=Regex("browser-[a-f0-9-]{36}")
    private val p=NexusCorpusProtocol
    fun id(request:String):String{require(requestPattern.matches(request));return "control-browser:$request"}
    fun sourceId(objective:String)=p.digest("control-exact-source\u0000$objective")
    fun workId(objective:String)=p.digest("control-exact-work\u0000$objective")
    fun publicExact(url:String):Boolean=runCatching{
        val u=URI(url);url.length<=3500&&u.scheme=="https"&&u.userInfo==null&&u.rawFragment==null&&u.rawQuery==null&&SearchRanking.validUrl(url)
    }.getOrDefault(false)
    // URL-only legacy callers have no authority to choose between artwork,
    // cosplay or the several video receivers. Truly unambiguous supported
    // formats can retain the historical one-off behavior without guessing.
    fun infer(url:String):String?=runCatching{when(URI(url).path.orEmpty().substringAfterLast('.',"").lowercase(java.util.Locale.ROOT)){
        "epub"->"Books";"apk","apks","xapk"->"Games";"wav","flac","ogg","m4a","mp3","aac"->"Audio"
        "glb","gltf","fbx","obj","blend","pmx","pmd"->"3D Assets";else->null
    }}.getOrNull()
    fun objective(request:String,url:String,module:String,signer:String,account:String):NexusDownloadV11Store.Objective{
        require(publicExact(url)&&p.sha.matches(signer)&&account.isNotBlank()&&module.isNotBlank()&&module!="Torrents")
        val meta=JSONObject().put("request",request).put("caller",PACKAGE).put("signer",signer).put("account",account)
            .put("exactWorkUrl",url).put("workId",workId(id(request))).put("urlSha256",p.digest(url))
        return NexusDownloadV11Store.Objective(id(request),module,"Selected Control original",emptyList(),"once",ACTION,meta.toString(),true)
    }
    fun facts(o:NexusDownloadV11Store.Objective):JSONObject=JSONObject(o.metadata).also{m->
        require(o.action==ACTION&&o.scope=="once"&&o.aliases.isEmpty()&&id(m.getString("request"))==o.id&&m.getString("caller")==PACKAGE&&
            p.sha.matches(m.getString("signer"))&&m.getString("account").isNotBlank()&&m.getString("workId")==workId(o.id)&&
            publicExact(m.getString("exactWorkUrl"))&&p.digest(m.getString("exactWorkUrl"))==m.getString("urlSha256")&&o.module!="Torrents")
    }
    fun bound(c:Context,o:NexusDownloadV11Store.Objective):Boolean=runCatching{
        val m=facts(o);val account=FgPermanentStorage.current(c)
        o.enabled&&account!=null&&account.browser==m.getString("account")&&AsterionPeerTrust.currentApproved(c,PACKAGE,m.getString("signer"))
    }.getOrDefault(false)
    fun current(c:Context,o:NexusDownloadV11Store.Objective):Boolean=runCatching{
        val m=facts(o);val account=FgPermanentStorage.current(c)
        o.enabled&&account!=null&&account.browser==m.getString("account")&&!account.expired&&!account.paused&&AsterionPeerTrust.currentApproved(c,PACKAGE,m.getString("signer"))
    }.getOrDefault(false)
    fun sameExact(address:String,url:String):Boolean=runCatching{
        if(!publicExact(address)||!publicExact(url))return@runCatching false
        val a=URI(address);val b=URI(url)
        a.host.equals(b.host,true)&&(if(a.port<0)443 else a.port)==(if(b.port<0)443 else b.port)&&a.rawPath.orEmpty()==b.rawPath.orEmpty()
    }.getOrDefault(false)
    private fun state(c:Context)=c.getSharedPreferences("nexus_control_native_download_state_v1",Context.MODE_PRIVATE)
    fun note(c:Context,id:String,reason:String){require(reason in setOf("selection_required","exact_original_unresolved","resolving","cancelled","original_removed"));state(c).edit().putString(id,reason).commit()}
    fun note(c:Context,id:String):String?=state(c).getString(id,null)
}
