package com.asterion.nexus

import com.ailm.android.runtime.CoreOwnerArtworkAnalysis.ConceptSnapshot
import org.json.JSONArray
import org.json.JSONObject

/** Owner teaching belongs to the exact K07 meaning seen at Review. A new
 * taxonomy revision is not by itself an invalidation: rebind only the
 * actually taught term. Changed/retired meanings remain retained history,
 * not numerical examples for a different current concept. No canonical or
 * filing state is written and no new visual decoding/training is required
 * when the same meaning survives an unrelated catalog change. */
internal object NexusE08TaxonomyReviewScope {
    private val p=NexusCorpusProtocol
    internal data class Head(val namespace:String,val revision:String,val sha:String)
    private data class Cached(val head:Head,val original:String,val projected:String,val digest:String,val identityProjection:Boolean,val identityContext:String)
    @Volatile private var cached:Cached?=null

    /** Exclude maintenance, display aliases and broader retrieval edges.
     * A real definition identifies the meaning even after a display rename;
     * without a definition the exact canonical label is meaningful. */
    fun semanticDigest(term:JSONObject):String{
        val definition=term.opt("definition")?.takeUnless{it==JSONObject.NULL||it is String&&it.isBlank()}
        return p.digest(JSONObject().put("schema","nexus.k07-reviewed-term-meaning/1")
            .put("family",term.getString("canonicalNamespace")).put("term",term.getString("canonicalId"))
            .put("scope",term.getString("taxonomyScope")).put("meaning",definition?:term.getString("canonicalName"))
            .put("explicitDefinition",definition!=null))
    }
    private fun exact(row:JSONObject?,term:String,family:String,scope:String):JSONObject?=row?.takeIf{
        it.optString("canonicalNamespace")==family&&it.optString("canonicalId")==term&&it.optString("lifecycle")=="active"&&
            it.optString("taxonomyScope")==scope&&p.sha.matches(it.optString("entryDigest"))&&it.optString("canonicalName").isNotBlank()
    }
    internal fun compatible(pin:JSONObject,head:Head,term:String,scope:String,current:JSONObject?,historical:()->JSONObject?):Boolean{
        val family=pin.optString("family")
        if(scope !in setOf("subject","image")||pin.optString("schema")!="nexus.signed-k07-$scope-term/1"||pin.optString("namespace")!=head.namespace||pin.optString("scope")!=scope||
            pin.opt("canonicalWrite")!=false||pin.optString("term")!=term||!term.startsWith(family)||family.isBlank()||
            !listOf("revision","sha256","entryDigest").all{p.sha.matches(pin.optString(it))})return false
        if(pin.getString("revision")==head.revision&&pin.getString("sha256")!=head.sha)return false
        val entry=exact(current,term,family,scope)?:return false
        if(pin.getString("entryDigest")==entry.getString("entryDigest")){
            // A current semantic witness may additionally cover effective
            // live term definitions; a changed one must not learn stale meaning.
            if(!pin.has("semanticDigest"))return true
            return p.sha.matches(pin.optString("semanticDigest"))&&pin.getString("semanticDigest")==semanticDigest(entry)
        }
        if(pin.has("semanticDigest"))return p.sha.matches(pin.optString("semanticDigest"))&&pin.getString("semanticDigest")==semanticDigest(entry)
        // Legacy pins can be rebound from the exact retained historical
        // source, never by guessing what its old display label meant.
        val old=exact(historical(),term,family,scope)?:return false
        return old.getString("entryDigest")==pin.getString("entryDigest")&&semanticDigest(old)==semanticDigest(entry)
    }
    @Synchronized fun project(snapshot:ConceptSnapshot,head:Head,current:(String,String)->JSONObject?,historical:(JSONObject)->JSONObject?,check:()->Unit={},identity:(String)->JSONObject?={null},identityProjection:Boolean=false,identityContext:String=""):ConceptSnapshot{
        check()
        cached?.takeIf{it.head==head&&it.original==snapshot.reviewedRows&&it.identityProjection==identityProjection&&it.identityContext==identityContext}?.let{return ConceptSnapshot(it.projected,it.digest,snapshot.population)}
        val rows=JSONArray(snapshot.reviewedRows);val result=JSONArray();val live=hashMapOf<Pair<String,String>,JSONObject?>();val history=hashMapOf<String,JSONObject?>()
        val identities=hashMapOf<String,JSONObject?>();var changed=false
        for(i in 0 until rows.length()){
            check();val row=rows.getJSONObject(i);val pin=row.optJSONObject("taxonomyTermPin")
            // Preexisting review contracts without an explicit taxonomy
            // pin retain their incumbent exact scope. Do not manufacture
            // a historical meaning for them.
            if(pin==null){
                // Existing explicit reviewed CH teaching is enough for the
                // new transfer route when the current signed K07 still has
                // that canonical identity. No manual pixel annotation or
                // automatic predicted label is imported. A missing K01 does
                // not retroactively invalidate an owner-reviewed identity.
                val term=row.getString("term")
                if(identityProjection&&row.optString("scope")=="subject"&&row.optBoolean("positive")&&term.matches(Regex("CH[0-9]+"))){
                    if(!identities.containsKey(term))identities[term]=identity(term)
                    identities[term]?.let{liveIdentity->
                        result.put(p.copy(row).put("identityTransferScope",liveIdentity));changed=true
                    }?:result.put(row)
                }else result.put(row)
                continue
            }
            val term=row.getString("term");val family=pin.optString("family");val scope=row.getString("scope")
            val key=family to term
            if(!live.containsKey(key))live[key]=if(family.matches(Regex("[A-Za-z]+"))&&family !in setOf("CH","SE")&&term.startsWith(family)&&scope in setOf("subject","image")&&pin.optString("schema")=="nexus.signed-k07-$scope-term/1"&&pin.optString("namespace")==head.namespace)current(family,term) else null
            if(compatible(pin,head,term,scope,live[key]){
                val k=p.canonical(pin);if(!history.containsKey(k))history[k]=historical(pin);history[k]
            })result.put(row)
        }
        // Unchanged rows are deliberately byte-identical to the existing
        // fit input, so the model group reuse does not rerun acquisition.
        val projected=if(!changed&&result.length()==rows.length())snapshot.reviewedRows else result.toString()
        val digest=if(projected==snapshot.reviewedRows)snapshot.reviewDigest else p.digest(projected)
        cached=Cached(head,snapshot.reviewedRows,projected,digest,identityProjection,identityContext)
        return ConceptSnapshot(projected,digest,snapshot.population)
    }
}
