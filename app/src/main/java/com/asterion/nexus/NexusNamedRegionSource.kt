package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/**
 * Independently authored visual concept assertions, not owner ratings,
 * automatic tags or Nexus-generated evidence. The existing publication
 * machinery retains these only from an actual typed image's own source
 * metadata. The owner-approved independent E08 evaluator keys authorize
 * which independent annotators can contribute evidence; the source itself
 * cannot enroll a key. This contract does not confer any canonical authority.
 */
internal object NexusNamedRegionSource {
    const val FIELD="attributedNamedRegions"
    const val SCHEMA="asterion.independent-visual-region-assertion/1"
    private val p=NexusCorpusProtocol
    private val fields=setOf("schema","issuer","epoch","annotation","concept","name","definition","scope",
        "originalSha256","originalBytes","extent","bounds","positive","observation")
    private fun rows(v:Any?):List<JSONObject> = when(v){
        is JSONObject->listOf(v)
        is JSONArray->(0 until v.length()).mapNotNull{v.optJSONObject(it)}
        else->emptyList()
    }
    private fun https(s:String):Boolean=runCatching{
        val u=URI(s);u.isAbsolute&&u.scheme=="https"&&u.host!=null&&u.userInfo==null&&u.port in setOf(-1,443)&&
            u.rawPath?.isNotEmpty()==true&&s.none(Char::isISOControl)
    }.getOrDefault(false)
    private fun label(s:String)=s.isNotBlank()&&s.none(Char::isISOControl)
    private fun nn(a:JSONArray,index:Int):Long{
        val n=a.get(index) as? Number?:error("Exact original coordinate required")
        return n.toLong().also{require(it>=0&&it.toDouble()==n.toDouble())}
    }
    private fun hex(s:String)=ByteArray(s.length/2){i->s.substring(i*2,i*2+2).toInt(16).toByte()}
    data class Claim(val envelope:JSONObject,val assertion:JSONObject,val publicKey:String){
        val sha get()=assertion.getString("originalSha256")
        val bytes get()=assertion.getLong("originalBytes")
        val concept get()=assertion.getString("concept")
        val name get()=assertion.getString("name")
        val definition get()=assertion.getString("definition")
        val positive get()=assertion.getBoolean("positive")
        val annotation get()=assertion.getString("annotation")
        val extent get()=assertion.getJSONArray("extent")
        val bounds get()=assertion.getJSONArray("bounds")
        val receipt get()=p.digest(envelope)
        // URI, not label spelling, is the source semantic identity.
        val key get()=p.digest(concept)
        // An internal opaque key never goes into the canonical K07 namespace.
        val term get()="OPEN0"+key
        // Independent signatures/publications are provenance, not extra
        // examples. Compare the exact interpretation of one original.
        // Distinct bounds or polarity stay inconclusive, never a vote.
        fun agreesWith(other:Claim):Boolean =
            sha==other.sha&&bytes==other.bytes&&concept==other.concept&&name==other.name&&
                definition==other.definition&&positive==other.positive&&
                extent.length()==other.extent.length()&&
                (0 until extent.length()).all{extent.getLong(it)==other.extent.getLong(it)}&&
                bounds.length()==other.bounds.length()&&
                (0 until bounds.length()).all{bounds.getLong(it)==other.bounds.getLong(it)}
    }

    /** Retain only source-attached envelopes from one selected image. No
     * independent evidence is inferred from ordinary names, tags, or publisher
     * text. Signature/authority/original verification happens later. */
    fun extract(selected:List<JSONObject>):JSONArray?{
        val images=selected.filter{r->
            val t=r.opt("@type")
            (if(t is JSONArray)(0 until t.length()).map{t.optString(it)}else listOf(t as? String?: ""))
                .any{it.substringAfterLast('/').substringAfterLast('#')=="ImageObject"}
        }
        val image=images.singleOrNull()?:return null
        val found=rows(image.opt("subjectOf")).filter{
            it.optJSONObject("signed")?.optString("schema")==SCHEMA&&it.optString("signature").matches(Regex("[a-f0-9]{128}"))
        }
        return JSONArray(found.map(p::copy).distinctBy(p::digest)).takeIf{it.length()>0}
    }

    /** An assertion is authored outside Nexus, from an already approved
     * issuer key in the selected trust roots. Verify signed UTF-8 bytes
     * defined by existing canonical JSON, with explicit semantic identity,
     * polarity and source-pixel bounds. A missing label is never negative. */
    fun verify(envelope:JSONObject,trust:JSONObject,publisher:String,sha:String,bytes:Long):Claim?=runCatching{
        require(envelope.keys().asSequence().toSet()==setOf("signed","publicKey","signature"))
        val a=envelope.getJSONObject("signed")
        require(a.keys().asSequence().toSet()==fields&&a.getString("schema")==SCHEMA&&
            a.getString("scope")=="subject"&&a.getString("observation")=="direct-independent-region-annotation")
        require(a.getString("originalSha256")==sha&&p.sha.matches(sha)&&bytes>0&&
            a.get("originalBytes") is Number&&a.getLong("originalBytes")==bytes&&a.getDouble("originalBytes")==bytes.toDouble())
        val annotation=a.getString("annotation");val concept=a.getString("concept")
        require(https(annotation)&&https(concept)&&NexusPublicIdentityLead.publisher(annotation)==publisher&&
            label(a.getString("name"))&&label(a.getString("definition"))&&a.get("positive") is Boolean)
        val extent=a.getJSONArray("extent");val bounds=a.getJSONArray("bounds")
        require(extent.length()==2&&bounds.length()==4)
        val h=nn(extent,0);val w=nn(extent,1);val x=nn(bounds,0);val y=nn(bounds,1);val rw=nn(bounds,2);val rh=nn(bounds,3)
        require(h>0&&w>0&&rw>0&&rh>0&&x<=w-rw&&y<=h-rh&& !(x==0L&&y==0L&&rw==w&&rh==h))
        val issuer=a.getString("issuer");val key=envelope.getString("publicKey");val sig=envelope.getString("signature")
        require(p.uuid.matches(issuer)&&p.sha.matches(key)&&sig.matches(Regex("[a-f0-9]{128}")))
        val epoch=a.get("epoch") as? Number?:error("Exact attestation epoch required")
        require(epoch.toLong()>=0&&epoch.toLong().toDouble()==epoch.toDouble()&&
            epoch.toLong()>=(trust.optJSONObject("minimumEpochs")?.optLong(issuer)?:0L))
        val allowed=trust.getJSONObject("trustedKeys").getJSONArray(issuer)
        val revoked=trust.optJSONArray("revokedKeys")?:JSONArray()
        require((0 until allowed.length()).any{allowed.getString(it).equals(key,true)}&&
            (0 until revoked.length()).none{revoked.getString(it).equals(key,true)})
        val public=KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(hex("302a300506032b6570032100")+hex(key)))
        val verified=Signature.getInstance("Ed25519").run{
            initVerify(public);update(p.utf8(SCHEMA+"\u0000"+p.canonical(a)));verify(hex(sig))
        }
        require(verified)
        Claim(p.copy(envelope),p.copy(a),key)
    }.getOrNull()
}
