package com.asterion.nexus

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Explicit owner research-original authority. A Library browse grant never
 * becomes research, construction, retention, learning or canonical authority.
 * The owner-facing research screen alone enrolls/revokes these exact grants.
 * No signing secret, original media or replacement intelligence is stored. */
internal object NexusResearchSourceAuthority {
    private val P=NexusCorpusProtocol
    private fun prefs(c:Context)=c.getSharedPreferences("nexus-research-source-authority-v1",Context.MODE_PRIVATE)
    data class Grant(val id:String,val query:JSONObject,val researchReceipt:String,val constructionReceipt:String?,val expires:Long){
        val purposes:JSONArray get()=JSONArray().put("research").apply{if(constructionReceipt!=null)put("construct_owned_file")}
        fun json()=JSONObject().put("id",id).put("query",P.copy(query))
            .put("researchRightsReceipt",researchReceipt).put("constructionRightsReceipt",constructionReceipt?:JSONObject.NULL)
            .put("expiresAtEpochMs",expires)
        fun pin()=JSONObject().put("id",id).put("queryDigest",P.digest(query))
            .put("researchRightsReceipt",researchReceipt).put("constructionRightsReceipt",constructionReceipt?:JSONObject.NULL)
            .put("constructionAuthorized",constructionReceipt!=null).put("expiresAtEpochMs",expires)
    }
    fun parse(row:JSONObject,now:Long=System.currentTimeMillis()):Grant{
        require(row.keys().asSequence().toSet()==setOf("id","query","researchRightsReceipt","constructionRightsReceipt","expiresAtEpochMs"))
        val id=row.getString("id");require(P.uuid.matches(id))
        val query=P.copy(row.getJSONObject("query"))
        require(query.keys().asSequence().all{it in setOf("collectionId","verifiedOnly","mime","minimumRating","maximumRating","canonicalId","tagId","snapshotRequestId")}&&
            P.uuid.matches(query.getString("collectionId"))&&query.opt("verifiedOnly")==true&&query.getString("snapshotRequestId")==id){
            "Research grant must pin an exact verified Library selection and its own unique request ID"
        }
        fun reference(key:String):String=P.text(row,key,8192).also{require(it.none{ch->ch.isISOControl()})}
        val research=reference("researchRightsReceipt")
        val construction=if(row.isNull("constructionRightsReceipt"))null else reference("constructionRightsReceipt")
        val expiry=NexusNativeTaskOptions.positiveInteger(row,"expiresAtEpochMs")
        require(expiry>now&&expiry-now<=P.RETENTION){"Research authority must have a finite current expiry of at most seven days"}
        return Grant(id,query,research,construction,expiry)
    }
    @Synchronized fun authorize(c:Context,grant:Grant){
        val checked=parse(grant.json())
        val scope=NexusCorpusConsent.requireScope(c,NexusPartnerBridge.embeddedOwner(c),checked.query.getString("collectionId"))
        val pref=prefs(c);val key="grant:"+checked.id
        val old=pref.getString(key,null)?.let{JSONObject(it)}
        if(old!=null){
            NexusCorpusConsent.requireConnection(scope,old.optString("connectionEpoch",NexusCorpusConsent.LEGACY_CONNECTION))
            require(!old.getBoolean("revoked")&&P.same(old.getJSONObject("grant"),checked.json())){
                "This exact research authorization was revoked or differs from its retained scope; use a new owner authorization ID"
            }
            return
        }
        require(pref.edit().putString(key,JSONObject().put("grant",checked.json()).put("revoked",false).put("connectionEpoch",scope.connectionEpoch).toString()).commit()){
            "Could not retain owner research authorization"
        }
    }
    fun requireLive(c:Context,p:NexusPartnerBridge.Partner,id:String,query:JSONObject,purposes:JSONArray):Grant{
        P.require(p.pkg==c.packageName&&P.uuid.matches(id),"PERMISSION","Separate research authority is same-APK only")
        NexusPartnerBridge.requireCorpusApproval(c,p)
        val record=prefs(c).getString("grant:"+id,null)?.let{JSONObject(it)}
        P.require(record!=null&&!record.optBoolean("revoked"),"REVOKED","Owner research authorization unavailable or revoked")
        val grant=try{parse(checkNotNull(record).getJSONObject("grant"))}
            catch(e:Exception){throw NexusCorpusProtocol.Denied("REVOKED","Owner research authority expired or invalid")}
        P.require(P.same(grant.query,query)&&P.canonical(grant.purposes)==P.canonical(purposes),
            "PERMISSION","Research request differs from the exact owner-authorized query or purpose")
        val scope=NexusCorpusConsent.requireScope(c,p,grant.query.getString("collectionId"))
        NexusCorpusConsent.requireConnection(scope,checkNotNull(record).optString("connectionEpoch",NexusCorpusConsent.LEGACY_CONNECTION))
        return grant
    }
    @Synchronized fun revoke(c:Context,id:String){
        require(P.uuid.matches(id))
        val pref=prefs(c);val key="grant:"+id
        val row=pref.getString(key,null)?.let{JSONObject(it)}?:return
        check(pref.edit().putString(key,row.put("revoked",true).toString()).commit()){"Could not revoke research grant"}
    }
}
