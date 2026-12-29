package com.asterion.nexus

import org.json.JSONObject
import java.math.BigInteger

/** Exact first-party source bindings for an active roster construction.
 * Distinct observations are a minimum for a working Character, not an
 * independently accepted identification, nor owner appreciation. */
internal object NexusPublicCharacterEvidence {
    private val qid=Regex("Q[1-9][0-9]{0,19}")
    private val digest=Regex("[0-9a-f]{64}")
    private val hex=Regex("[0-9a-f]{40}")
    private val base36=Regex("[0-9a-z]{31}")
    fun validProviderSha1(value:String)=hex.matches(value)||base36.matches(value)
    fun sameSha1(value:String,bytes:ByteArray):Boolean{
        if(bytes.size!=20)return false
        val actual=BigInteger(1,bytes)
        return when {
            hex.matches(value)->actual.toString(16).padStart(40,'0')==value
            base36.matches(value)->actual.toString(36).padStart(31,'0')==value
            else->false
        }
    }
    /** Accept only an actual signed public provider record belonging to the
     * exact signed series. The watch must authorize that same work. */
    data class Binding(val series:String,val character:String,val work:String,val external:String,val name:String,val seriesName:String,
                       val sourceRecordDigest:String,val taxonomyNamespace:String)
    fun binding(match:JSONObject):Binding?{
        val series=match.optJSONObject("series")?:return null
        val character=match.optJSONObject("character")?:return null
        if(series.optString("lifecycle")!="active"||character.optString("lifecycle")!="active"||
            character.optJSONObject("character")!=null||character.optString("associationStatus")=="conflicted"||
            character.optString("status")=="owner-source-correction-unresolved")return null
        val id=character.optString("canonicalId");val sid=series.optString("canonicalId")
        if(!Regex("CH[0-9]+(?:-[0-9]+)?").matches(id)||!Regex("SE[0-9]+(?:-[0-9]+)?").matches(sid))return null
        val work=NexusK07Wikidata.signedWork(series)?:return null
        val source=character.optJSONObject("sourceRecord")
        val external:String
        val sourceDigest:String
        if(source?.optString("provider")=="wikidata"){
            if(source.optString("work")!=work||!qid.matches(source.optString("character"))||
                source.optString("relationship") !in setOf("P674","P1441")||!digest.matches(source.optString("responseSha256"))||
                !digest.matches(source.optString("labelSha256")))return null
            external=source.getString("character");sourceDigest=NexusCorpusProtocol.digest(source)
        }else{
            // Older signed roster merges kept the exact provider key in the
            // canonical evidence ledger, not the original sourceRecord. Use
            // that actual key, never reconstruct a provider record from a
            // name. The current entity route re-verifies membership itself.
            val evidence=character.optJSONArray("evidence")?:return null
            val keys=(0 until evidence.length()).mapNotNull{evidence.optString(it).takeIf{key->key.startsWith("wikidata-roster:")}}
            val scoped=keys.filter{it.startsWith("wikidata-roster:$work:")}.distinct().singleOrNull()?:return null
            external=scoped.substringAfterLast(':')
            if(!qid.matches(external)||keys.any{it.substringAfterLast(':')!=external})return null
            sourceDigest=NexusCorpusProtocol.digest(JSONObject().put("signedRosterEvidenceKey",scoped))
        }
        val name=character.optString("canonicalName").ifBlank{character.optString("name")}
        val seriesName=series.optString("canonicalName").ifBlank{series.optString("name")}
        val ns=match.optString("taxonomyNamespace")
        if(name.isBlank()||seriesName.isBlank()||!NexusCorpusProtocol.uuid.matches(ns))return null
        return Binding(sid,id,work,external,name,seriesName,sourceDigest,ns)
    }
    /** A pair of independently attributed, current Library originals may
     * replace externally retrieved Commons originals as *working* evidence.
     * The retained exact metadata and native unknown receipts are provenance,
     * never an owner judgement, label assignment or visual acceptance. */
    fun attributedLibraryPair(proof:JSONObject):Boolean=runCatching{
        if(proof.optString("referenceRoute")!="independent-publisher-library"||
            proof.optBoolean("independentlyAccepted",true)||proof.optBoolean("personalApproval",true))return@runCatching false
        val pair=NexusPublicIdentityLead.Pairing(proof.getString("work"),proof.getString("providerCharacter"))
        val records=proof.getJSONArray("sources")
        if(records.length()!=2)return@runCatching false
        val seen=hashSetOf<Int>()
        val claims=(0 until records.length()).map{i->
            val row=records.getJSONObject(i)
            val actual=NexusPublicIdentityLead.Pairing(row.getString("work"),row.getString("providerCharacter"))
            val publisher=row.getString("publisher");val publication=row.getString("publication")
            val sha=row.getString("sha256");val raster=row.getString("raster")
            val visual=row.getString("nativeUnknownProof");val source=row.getString("sourceRevision")
            val witness=row.getString("attributionProof")
            val study=row.getJSONObject("nativeStudy")
            val expected=NexusCorpusProtocol.digest(JSONObject().put("visualProof",visual).put("sourceRevision",source)
                .put("publication",publication).put("pair",actual.json()))
            require(row.getString("kind")=="independently-attributed-library-original"&&actual==pair&&
                row.get("ownerConfirmed")==false&&row.get("independentlyAccepted")==false&&
                study.getString("proof")==visual&&study.getString("raster")==raster&&
                study.getJSONObject("source").getString("sha256")==sha&&study.getJSONObject("source").getLong("size")>0&&
                study.has("nativeCheckpoint")&&digest.matches(study.getString("producerRevision"))&&
                row.getInt("imageId")>0&&seen.add(row.getInt("imageId"))&&
                listOf(sha,visual,publication,witness,source).all(digest::matches)&&expected==witness&&
                raster.startsWith("decoded-rgba16/1:")&&digest.matches(raster.substringAfter(':'))&&
                NexusPublicIdentityLead.publisher("https://"+publisher)==publisher)
            NexusPublicIdentityLead.Claim(actual,publisher,publication,sha,raster)
        }
        val origins=(0 until records.length()).map{i->NexusDepictionIndependence.parse(
            JSONObject().put(NexusDepictionIndependence.FIELD,records.getJSONObject(i).optJSONObject("lineage"))) }
        NexusPublicIdentityLead.corroborate(claims)==pair&&NexusDepictionIndependence.different(origins[0],origins[1])
    }.getOrDefault(false)
    fun matchingWatch(binding:Binding,writer:String,rows:List<JSONObject>):String?=rows.filter{r->
        r.optBoolean("enabled")&&r.optString("writer")==writer&&r.optString("canonicalSeries")==binding.series&&
            r.optString("sourceItem")==binding.work&&r.optString("id").matches(digest)
    }.singleOrNull()?.getString("id")
    /** A public source cannot yield a working Character merely by
     * returning a structural native object. Require one actually acquired,
     * complete whole-image interpretation per exact source. */
    fun wholeObservation(report:JSONObject,sha:String,revision:String,width:Int,height:Int):Boolean{
        if(report.optString("schema")!="nexus.creator-acquired-observation/1"||report.optString("sourceSha256")!=sha||
            report.optString("producerRevision")!=revision||report.optString("modality")!="image"||
            report.optBoolean("independentlyAccepted",true)||report.optBoolean("claimsCanonicalTruth",true))return false
        val windows=report.optJSONArray("windows")?:return false
        return (0 until windows.length()).mapNotNull{windows.optJSONObject(it)}.count{row->
            val scope=row.optJSONObject("scope")?:return@count false
            val rect=scope.optJSONArray("encodedRasterRect")?:return@count false
            row.optBoolean("complete")&&row.optString("operation")=="interpret/image"&&
                digest.matches(row.optString("inputSha256"))&&digest.matches(row.optString("outputSha256"))&&
                (row.optJSONArray("alternatives")?.length()?:0)>0&&scope.has("parentRegionId")&&scope.isNull("parentRegionId")&&
                scope.optInt("sourceWidth")==width&&scope.optInt("sourceHeight")==height&&rect.length()==4&&
                rect.optInt(0,-1)==0&&rect.optInt(1,-1)==0&&rect.optInt(2,-1)==width&&rect.optInt(3,-1)==height
        }==1
    }
    /** Use the real decoded 32x32 pixels to exclude nominal re-encodings and
     * near-identical pictures, not to infer the pictured identity. */
    internal fun visualFingerprint(rgba:String):Long{
        require(rgba.length==32*32*8)
        val blocks=DoubleArray(64)
        for(y in 0 until 32)for(x in 0 until 32){
            val at=(y*32+x)*8
            val r=rgba.substring(at,at+2).toInt(16)
            val g=rgba.substring(at+2,at+4).toInt(16)
            val b=rgba.substring(at+4,at+6).toInt(16)
            val a=rgba.substring(at+6,at+8).toInt(16)/255.0
            blocks[(y/4)*8+x/4]+=(0.299*r+0.587*g+0.114*b)*a+255*(1-a)
        }
        val mean=blocks.average();var bits=0L
        for(i in blocks.indices)if(blocks[i]>mean)bits=bits or (1L shl i)
        return bits
    }
    fun distinct(first:String,second:String)=java.lang.Long.bitCount(visualFingerprint(first) xor visualFingerprint(second))>4
}
