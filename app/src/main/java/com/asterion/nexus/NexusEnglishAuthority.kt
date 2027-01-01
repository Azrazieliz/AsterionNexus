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
    const val POLICY="source-attested-or-native-english-target/2"

    data class Counts(val attested:Long=0,val ownerTargets:Long=0,val labels:Long=0,val nativeLatin:Long=0,
                      val nativeLatinWindows:Long=0) {
        operator fun plus(other:Counts)=Counts(Math.addExact(attested,other.attested),
            Math.addExact(ownerTargets,other.ownerTargets),Math.addExact(labels,other.labels),
            Math.addExact(nativeLatin,other.nativeLatin),Math.addExact(nativeLatinWindows,other.nativeLatinWindows))
        operator fun minus(other:Counts)=Counts(attested-other.attested,ownerTargets-other.ownerTargets,labels-other.labels,
            nativeLatin-other.nativeLatin,nativeLatinWindows-other.nativeLatinWindows)
        fun json()=JSONObject().put("sourceAttestedOccurrences",attested)
            .put("exactApprovedTargetOccurrences",ownerTargets).put("languageIndeterminateLabels",labels)
            .put("nativeQualifiedLatinEnglishOccurrences",nativeLatin).put("nativeQualifiedLatinEnglishWindows",nativeLatinWindows)
        companion object{
            fun read(row:JSONObject)=Counts(row.getLong("sourceAttestedOccurrences"),
                row.getLong("exactApprovedTargetOccurrences"),row.getLong("languageIndeterminateLabels"),
                row.optLong("nativeQualifiedLatinEnglishOccurrences"),row.optLong("nativeQualifiedLatinEnglishWindows")).also{
                require(it.attested>=0&&it.ownerTargets>=0&&it.labels>=0&&it.nativeLatin>=0&&it.nativeLatinWindows>=0)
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

    class Ledger(val approved:Set<String> = emptySet(),val verifier:NexusLatinLanguageLearning.Verifier?=null){
        var counts=Counts();private set
        fun merge(other:Counts){counts+=other}
        private fun declaredTag(raw:String?)=NexusBookEnglishStaging.language(raw.orEmpty())?.takeUnless{it=="mul"}
        fun independentLatin(text:String,inline:String?,edition:String?):NexusMixedReadablePassages.LatinDecision{
            val literal=text.trim()
            val exact=declaredTag(inline)
            val attested=exact?:declaredTag(edition)
            if(literal in approved)return NexusMixedReadablePassages.LatinDecision.PRESERVE
            val inferred=verifier?.identify(literal)
            if(inferred!=null&&inferred.observedLanguages.any{it!="en"})return NexusMixedReadablePassages.LatinDecision.CONTRADICTED
            if(exact!=null&&exact!="en"&&inferred?.language=="en")return NexusMixedReadablePassages.LatinDecision.CONTRADICTED
            return when{
                inferred?.language=="en"&&(exact==null||exact=="en")->NexusMixedReadablePassages.LatinDecision.PRESERVE
                attested=="en"->NexusMixedReadablePassages.LatinDecision.ATTESTED
                else->NexusMixedReadablePassages.LatinDecision.UNKNOWN
            }
        }
        fun observe(text:String,inline:String?,edition:String?,structuralLabel:Boolean=false,isolatedAtom:Boolean=false,independentScope:Boolean=false){
            if(!latin(text))return
            val literal=text.trim()
            val explicit=declaredTag(inline)
            val authority=explicit?:declaredTag(edition)
            if(literal in approved){counts+=Counts(ownerTargets=1);return}
            // A qualified locally acquired classifier may contradict an
            // attestation only on actual supported-length passage windows.
            // Short names, labels and unknown/ambiguous windows abstain.
            val inferred=if(!independentScope&&(structuralLabel||isolatedAtom&&label(literal,false)))null else verifier?.identify(literal)
            if(inferred!=null&&inferred.observedLanguages.any{it!="en"})
                throw NexusBookEnglishStaging.Incomplete("Independently held-out qualified native language evidence contradicts English in this readable passage")
            if(inferred?.language=="en"&&(authority==null||authority=="en"||independentScope&&explicit==null)){
                counts+=Counts(nativeLatin=1,nativeLatinWindows=inferred.qualified.toLong())
                if(authority=="en")counts+=Counts(attested=1)
                return
            }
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
        /** Whole ordinary text resource, with the same exact owner target
         * and complete qualified Latin consensus as observe(). Unlike a
         * line-by-line heuristic this never accepts an unexamined remainder
         * or treats a short foreign fragment as an isolated label. */
        fun observeStream(visit:((Int)->Unit)->Unit,inline:String?,edition:String?){
            var candidates:List<String>?=null
            var position=0L;var started=false;var matchedAtLastContent=false;var hasLatin=false
            var calls=0
            val stream:((Int)->Unit)->Unit={consumer->
                val first=calls++==0
                visit{cp->
                    if(first){
                        if(Character.isLetter(cp)&&Character.UnicodeScript.of(cp)==Character.UnicodeScript.LATIN)hasLatin=true
                        val space=Character.isWhitespace(cp)||Character.isSpaceChar(cp)
                        if(started||!space){
                            started=true
                            val width=Character.charCount(cp)
                            val after=Math.addExact(position,width.toLong())
                            // Retain only actual approved candidates still
                            // matching the exact UTF-16 prefix, never a copy
                            // of an arbitrarily long source or its whitespace.
                            val pool=candidates?:approved
                            if(pool.isNotEmpty()){
                                candidates=pool.filter{value->
                                    after<=value.length.toLong()&&value.codePointAt(position.toInt())==cp
                                }
                            }else candidates=emptyList()
                            position=after
                            if(!space)matchedAtLastContent=candidates?.any{it.length.toLong()==position}==true
                        }
                    }
                    consumer(cp)
                }
            }
            val inferred=verifier?.identifyStreaming(stream)?:run{if(calls==0)stream{};null}
            if(!hasLatin)return
            if(matchedAtLastContent){counts+=Counts(ownerTargets=1);return}
            val authority=declaredTag(inline)?:declaredTag(edition)
            if(inferred!=null&&inferred.observedLanguages.any{it!="en"})
                throw NexusBookEnglishStaging.Incomplete("Independently held-out qualified native language evidence contradicts English in this readable resource")
            if(inferred?.language=="en"&&(authority==null||authority=="en")){
                counts+=Counts(nativeLatin=1,nativeLatinWindows=inferred.qualified.toLong())
                if(authority=="en")counts+=Counts(attested=1)
                return
            }
            if(authority=="en"){counts+=Counts(attested=1);return}
            throw NexusBookEnglishStaging.Incomplete(if(authority!=null)
                "Readable Latin-script wording is attested as '$authority', not English; no compatible Latin-language translation verifier is available"
                else "Readable Latin-script wording has no exact English language attestation or supported native translation")
        }
        fun nativeTarget(text:String,retain:Boolean){
            val result=verifier?.identify(text)?:return
            if(result.observedLanguages.any{it!="en"})
                throw NexusBookEnglishStaging.Incomplete("Native English-target wording contradicts an independently qualified local language representation")
            if(retain&&result.language=="en")
                counts+=Counts(nativeLatin=1,nativeLatinWindows=result.qualified.toLong())
        }
        fun receipt(nativeTargets:Long=0,approvedTranslations:Long=0)=counts.json()
            .put("policy",POLICY).put("nativeEnglishTargetOccurrences",nativeTargets)
            .put("approvedTranslationOccurrences",approvedTranslations)
            .put("independentLatinLanguageVerification",false)
            .put("nativeQualifiedLatinInferenceUsed",counts.nativeLatin>0)
            .put("nativeLatinModelRevision",verifier?.revision?:JSONObject.NULL)
            .put("nativeLatinInferenceScope","complete-passage-window-consensus-when-qualified")
            .put("qualifiedSourceOrTargetAuthority",counts.attested>0||nativeTargets>0||counts.ownerTargets>0||approvedTranslations>0||counts.nativeLatin>0)
            .put("languageConclusion",when{
                counts.nativeLatin>0->"heldout-qualified-native-Latin-English-evidence-with-scoped-source-or-target-authority"
                counts.attested>0&&nativeTargets>0->"source-attested-English-and-native-English-target"
                nativeTargets>0->"native-English-target"
                counts.attested>0->"source-attested-English"
                counts.ownerTargets+approvedTranslations>0->"exact-owner-approved-target-wording"
                else->"language-indeterminate-labels-only"
            })
    }
}
