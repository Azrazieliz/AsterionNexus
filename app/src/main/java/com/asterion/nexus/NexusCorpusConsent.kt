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
                     val canonicalRead:Boolean,val expires:Long,val inherited:Boolean=false) {
        fun allowsPurpose(purpose:String)=inherited||purpose in purposes
        fun allowsCanonicalRead()=canonicalRead||inherited
        fun json()=JSONObject().put("id",id).put("package",pkg).put("signer",signer)
            .put("kind",kind).put("account",account).put("root",root)
            .put("purposes",JSONArray(purposes)).put("canonicalRead",canonicalRead).put("expires",expires)
        fun publicJson()=JSONObject().put("collectionId",id).put("kind",kind)
            .put("root",root).put("purposes",JSONArray(purposes))
            .put("canonicalRead",allowsCanonicalRead()).put("expiresAtEpochMs",expires)
            .put("inheritedLibraryRead",inherited)
            .put("coverage",if(kind in setOf("terabox","device-tree"))"provider-inventory-and-verified-receipts" else "all-registered-local-originals")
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
    /** Read authority is inherited from the actual Nexus library. No
     * per-file, purpose, collection or time-limited owner reapproval. Stable
     * derived IDs identify source roots, not another stored permission list. */
    internal fun inheritedId(kind:String,account:String,root:String):String =
        UUID.nameUUIDFromBytes(NexusCorpusProtocol.utf8(NexusCorpusProtocol.canonical(JSONArray()
            .put("nexus-library-read/1").put(kind).put(account).put(root)))).toString()
    private fun inherited(c:Context,p:NexusPartnerBridge.Partner):List<Scope>{
        NexusPartnerBridge.requireCorpusApproval(c,p)
        NexusCorpusProtocol.require(p.pkg==c.packageName,"PERMISSION","Library inheritance is same-app only")
        fun source(kind:String,account:String,root:String)=Scope(inheritedId(kind,account,root),
            p.pkg,p.signer,kind,account,root,listOf("library_read"),true,Long.MAX_VALUE,true)
        return buildList{
            add(source("registry-all","","*"))
            FgTeraboxClient.accounts(c).distinctBy{it.scope}.forEach{add(source("terabox",it.scope,"/"))}
            NexusCorpusDevice.trees(c).forEach{add(source("device-tree","",it.toString()))}
        }
    }
    fun scopes(c:Context,p:NexusPartnerBridge.Partner):List<Scope> = inherited(c,p)
    fun requireScope(c:Context,p:NexusPartnerBridge.Partner,id:String):Scope{
        NexusCorpusProtocol.require(NexusCorpusProtocol.uuid.matches(id),"PERMISSION","Unknown library source")
        val sources=inherited(c,p)
        sources.firstOrNull{it.id==id}?.let{return it}
        // Retain already-issued historical pins, but never let a historical
        // per-collection grant override current Nexus source access.
        val raw=prefs(c).getString("scope:"+id,null)
        NexusCorpusProtocol.require(raw!=null,"REVOKED","Library source is no longer connected")
        val s=parse(raw!!)
        NexusCorpusProtocol.require(s.pkg==p.pkg&&s.signer==p.signer&&p.approved&&
            s.expires>System.currentTimeMillis(),"REVOKED","Historical source lease ended")
        NexusCorpusProtocol.require(when(s.kind){
            "terabox"->sources.any{it.kind=="terabox"&&it.account==s.account}
            "device-tree"->sources.any{it.kind=="device-tree"&&it.root==s.root}
            "registry-collection"->NexusRegistry(c).corpusCollectionIds().contains(s.root)
            else->false
        },"REVOKED","Historical source no longer belongs to Nexus")
        return s
    }
    /** The caller is the foreground Nexus UI, not the partner. */
    @Synchronized fun authorize(c:Context,p:NexusPartnerBridge.Partner,kind:String,account:String,root:String,
                                purposes:List<String>,canonicalRead:Boolean):Scope{
        NexusPartnerBridge.requireCorpusApproval(c,p)
        NexusCorpusProtocol.require(p.pkg==c.packageName,"PERMISSION","Collection grants belong to the embedded runtime")
        NexusCorpusProtocol.purposes(JSONArray(purposes))
        when(kind){
            "terabox" -> {
                NexusCorpusProtocol.root(root)
                NexusCorpusProtocol.require(FgTeraboxClient.accounts(c).any{it.scope==account},
                    "PERMISSION","Select an existing connected TeraBox account")
            }
            "device-tree" -> {
                NexusCorpusProtocol.require(account.isEmpty(),"SCHEMA","Device scope has no cloud account")
                NexusCorpusDevice.requireTree(c,root)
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
    @Synchronized fun revokePartner(c:Context,pkg:String){
        val edit=prefs(c).edit().remove("canonical-write:"+pkg)
        prefs(c).all.entries.filter{it.key.startsWith("scope:")}.forEach{(key,value)->
            if(runCatching{parse(value as String).pkg==pkg}.getOrDefault(false))edit.remove(key)
        }
        check(edit.commit()){"Collection permission revocation was not saved"}
    }
}
