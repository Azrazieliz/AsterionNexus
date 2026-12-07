package com.asterion.nexus

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import com.openlocal.office.core.FgTeraboxClient

/** Local owner control only. No exported call can create or widen a grant. */
internal object NexusCorpusConsent {
    data class Scope(val id:String,val pkg:String,val signer:String,val kind:String,
                     val account:String,val root:String,val purposes:List<String>,
                     val canonicalRead:Boolean,val expires:Long) {
        fun json()=JSONObject().put("id",id).put("package",pkg).put("signer",signer)
            .put("kind",kind).put("account",account).put("root",root)
            .put("purposes",JSONArray(purposes)).put("canonicalRead",canonicalRead).put("expires",expires)
        fun publicJson()=JSONObject().put("collectionId",id).put("kind",kind)
            .put("root",root).put("purposes",JSONArray(purposes))
            .put("canonicalRead",canonicalRead).put("expiresAtEpochMs",expires)
            .put("coverage","registered-verified-originals")
    }
    private fun prefs(c:Context)=c.getSharedPreferences("nexus_corpus_consent_v1",Context.MODE_PRIVATE)
    private fun parse(raw:String):Scope{
        val j=JSONObject(raw)
        return Scope(j.getString("id"),j.getString("package"),j.getString("signer"),j.getString("kind"),
            j.getString("account"),j.getString("root"),NexusCorpusProtocol.purposes(j.getJSONArray("purposes")),
            j.getBoolean("canonicalRead"),j.getLong("expires"))
    }
    @Synchronized fun epoch(c:Context):String{
        val p=prefs(c)
        p.getString("authority_epoch",null)?.let{return it}
        val id=UUID.randomUUID().toString()
        check(p.edit().putString("authority_epoch",id).commit()){"Authority epoch could not be retained"}
        return id
    }
    fun scopes(c:Context,p:NexusPartnerBridge.Partner):List<Scope> =
        prefs(c).all.entries.asSequence().filter { it.key.startsWith("scope:") }
            .mapNotNull{(_,v)->runCatching{parse(v as String)}.getOrNull()}
            .filter{it.pkg==p.pkg&&it.signer==p.signer&&it.expires>System.currentTimeMillis()&&p.approved}
            .sortedBy{it.root}.toList()
    fun requireScope(c:Context,p:NexusPartnerBridge.Partner,id:String):Scope{
        NexusCorpusProtocol.require(NexusCorpusProtocol.uuid.matches(id),"PERMISSION","Unknown collection grant")
        val raw=prefs(c).getString("scope:"+id,null)
        NexusCorpusProtocol.require(raw!=null,"REVOKED","Collection permission is unavailable or revoked")
        val s=parse(raw!!)
        NexusCorpusProtocol.require(s.pkg==p.pkg&&s.signer==p.signer&&p.approved&&
            s.expires>System.currentTimeMillis(),"REVOKED","Collection permission expired or changed")
        if(s.kind=="terabox") {
            NexusCorpusProtocol.require(FgTeraboxClient.accounts(c).any{it.scope==s.account},
                "UNAVAILABLE","Authorized provider account is not connected")
        }
        return s
    }
    /** The caller is the foreground Nexus UI, not the partner. */
    @Synchronized fun authorize(c:Context,p:NexusPartnerBridge.Partner,kind:String,account:String,root:String,
                                purposes:List<String>,canonicalRead:Boolean):Scope{
        NexusPartnerBridge.requireCorpusApproval(c,p)
        NexusCorpusProtocol.purposes(JSONArray(purposes))
        when(kind){
            "terabox" -> {
                NexusCorpusProtocol.root(root)
                NexusCorpusProtocol.require(FgTeraboxClient.accounts(c).any{it.scope==account},
                    "PERMISSION","Select an existing connected TeraBox account")
            }
            "registry-collection" -> {
                NexusCorpusProtocol.require(account.isEmpty()&&NexusRegistry(c).corpusCollectionIds().contains(root),
                    "PERMISSION","Select an existing registry collection")
            }
            else -> throw NexusCorpusProtocol.Denied("UNSUPPORTED","Unsupported collection kind")
        }
        NexusCorpusProtocol.require(scopes(c,p).size<32,"RESOURCE","Revoke an older collection permission first")
        val scope=Scope(UUID.randomUUID().toString(),p.pkg,p.signer,kind,account,root,purposes,
            canonicalRead,System.currentTimeMillis()+NexusCorpusProtocol.MAX_SCOPE_AGE)
        check(prefs(c).edit().putString("scope:"+scope.id,scope.json().toString()).commit()){"Permission was not saved"}
        return scope
    }
    @Synchronized fun revoke(c:Context,p:NexusPartnerBridge.Partner,id:String){
        val raw=prefs(c).getString("scope:"+id,null)?:return
        val s=parse(raw)
        check(s.pkg==p.pkg&&s.signer==p.signer)
        check(prefs(c).edit().remove("scope:"+id).commit()){"Permission could not be revoked"}
    }
    private fun writeKey(p:NexusPartnerBridge.Partner)="canonical-write:"+p.pkg
    /** Only the foreground owner can issue a write grant. The presently
     * implemented write surface is limited to Fusion tag names and aliases. */
    @Synchronized fun approveCanonicalTags(c:Context,p:NexusPartnerBridge.Partner):String{
        NexusPartnerBridge.requireCorpusApproval(c,p)
        val token=UUID.randomUUID().toString()+UUID.randomUUID().toString()
        val data=JSONObject().put("signer",p.signer).put("token",token)
            .put("expires",System.currentTimeMillis()+MAX_WRITE_AGE)
        check(prefs(c).edit().putString(writeKey(p),data.toString()).commit())
        return token
    }
    fun canonicalTagToken(c:Context,p:NexusPartnerBridge.Partner):String?{
        NexusPartnerBridge.requireCorpusApproval(c,p)
        val raw=prefs(c).getString(writeKey(p),null)?:return null
        val data=JSONObject(raw)
        if(data.getString("signer")!=p.signer||data.getLong("expires")<=System.currentTimeMillis())return null
        return data.getString("token")
    }
    fun requireCanonicalTags(c:Context,p:NexusPartnerBridge.Partner,token:String){
        val actual=canonicalTagToken(c,p)
        NexusCorpusProtocol.require(actual!=null&&NexusCorpusProtocol.equalSecret(actual,token),
            "PERMISSION","Separate owner-approved canonical tag authority required")
    }
    @Synchronized fun revokeCanonicalTags(c:Context,p:NexusPartnerBridge.Partner){
        check(prefs(c).edit().remove(writeKey(p)).commit())
    }
    private const val MAX_WRITE_AGE=24L*60*60*1000
    @Synchronized fun revokePartner(c:Context,pkg:String){
        val edit=prefs(c).edit().remove("canonical-write:"+pkg)
        prefs(c).all.entries.filter{it.key.startsWith("scope:")}.forEach{(key,value)->
            if(runCatching{parse(value as String).pkg==pkg}.getOrDefault(false))edit.remove(key)
        }
        check(edit.commit()){"Collection permission revocation was not saved"}
    }
}
