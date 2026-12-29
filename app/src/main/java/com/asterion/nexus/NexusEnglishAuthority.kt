package com.asterion.nexus

import org.json.JSONObject

/**
 * Language provenance, NOT a Latin-script classifier. The native JA/KO
 * translators have an actual English-target contract; neither their
 * tokenizer nor E07's unlabelled writing representations identify an
 * arbitrary Latin-language passage. Exact source attestations remain useful
 * and must not be discarded solely for that missing independent capability.
 */
internal object NexusEnglishAuthority {
    const val POLICY="source-attested-or-native-english-target/1"

    data class Counts(val attested:Long=0,val ownerTargets:Long=0,val labels:Long=0) {
        operator fun plus(other:Counts)=Counts(Math.addExact(attested,other.attested),
            Math.addExact(ownerTargets,other.ownerTargets),Math.addExact(labels,other.labels))
        operator fun minus(other:Counts)=Counts(attested-other.attested,ownerTargets-other.ownerTargets,labels-other.labels)
        fun json()=JSONObject().put("sourceAttestedOccurrences",attested)
            .put("exactApprovedTargetOccurrences",ownerTargets).put("languageIndeterminateLabels",labels)
        companion object{
            fun read(row:JSONObject)=Counts(row.getLong("sourceAttestedOccurrences"),
                row.getLong("exactApprovedTargetOccurrences"),row.getLong("languageIndeterminateLabels")).also{
                require(it.attested>=0&&it.ownerTargets>=0&&it.labels>=0)
            }
        }
    }

    private fun latin(text:String)=text.codePoints().anyMatch{Character.UnicodeScript.of(it)==Character.UnicodeScript.LATIN&&Character.isLetter(it)}
    /** An isolated atom is not language evidence (a name, identifier,
     * technical token or a word in another language may look identical).
     * Explicit labels retain their name/heading role, never establish prose
     * language. Ordinary substantive text must have a positive authority. */
    fun label(text:String,structuralLabel:Boolean):Boolean{
        val value=text.trim()
        if(value.isEmpty())return true
        if(structuralLabel)return true
        return value.none{it.isWhitespace()||it in ".!?;:…。！？"}
    }

    class Ledger(val approved:Set<String> = emptySet()){
        var counts=Counts();private set
        fun merge(other:Counts){counts+=other}
        fun observe(text:String,inline:String?,edition:String?,structuralLabel:Boolean=false,isolatedAtom:Boolean=false){
            if(!latin(text))return
            val literal=text.trim()
            val explicit=NexusBookEnglishStaging.language(inline.orEmpty())
            val authority=explicit?:edition
            if(literal in approved){counts+=Counts(ownerTargets=1);return}
            if(authority=="en"){counts+=Counts(attested=1);return}
            // A genuinely typed name/title/heading is not automatically
            // foreign prose. An explicitly foreign-language body utterance,
            // however short, has positive contrary source evidence.
            if(structuralLabel||isolatedAtom&&label(literal,false)&&(explicit==null||explicit==edition||edition!="en")){
                counts+=Counts(labels=1);return
            }
            throw NexusBookEnglishStaging.Incomplete(if(authority!=null)
                "Readable Latin-script wording is attested as '$authority', not English; no compatible Latin-language translation verifier is available"
                else "Readable Latin-script wording has no exact English language attestation or supported native translation")
        }
        fun receipt(nativeTargets:Long=0,approvedTranslations:Long=0)=counts.json()
            .put("policy",POLICY).put("nativeEnglishTargetOccurrences",nativeTargets)
            .put("approvedTranslationOccurrences",approvedTranslations)
            .put("independentLatinLanguageVerification",false)
            .put("qualifiedSourceOrTargetAuthority",counts.attested>0||nativeTargets>0||counts.ownerTargets>0||approvedTranslations>0)
            .put("languageConclusion",when{
                counts.attested>0&&nativeTargets>0->"source-attested-English-and-native-English-target"
                nativeTargets>0->"native-English-target"
                counts.attested>0->"source-attested-English"
                counts.ownerTargets+approvedTranslations>0->"exact-owner-approved-target-wording"
                else->"language-indeterminate-labels-only"
            })
    }
}
